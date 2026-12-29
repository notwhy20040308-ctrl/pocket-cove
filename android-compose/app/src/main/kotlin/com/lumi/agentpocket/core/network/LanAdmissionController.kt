package com.lumi.agentpocket

import android.content.Context
import android.net.Network
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

enum class LanAdmissionState {
    UNKNOWN,
    PROBING,
    POSITIVE_BYPASS,
    POSITIVE_DEFAULT,
    NEGATIVE_UNREACHABLE,
    NEGATIVE_WRONG_GATEWAY,
    NEGATIVE_AUTH_FAILED,
    NEGATIVE_VPN_BLOCKED,
    NO_TRUSTED_ANCHOR,
}

internal data class LanAdmissionKey(
    val hostId: String,
    val expectedGatewayId: String,
    val pairingVersion: Long,
    val cleanLanUrl: String,
    val physicalNetGeneration: Long,
)

internal data class LanAdmissionOutcome(
    val key: LanAdmissionKey,
    val state: LanAdmissionState,
    val binding: LanPathBinding? = null,
    val hardError: Exception? = null,
    val rttMs: Long = -1L,
    val elapsedMs: Long = 0L,
    val detailCode: String = "",
) {
    fun isPositive(): Boolean =
        (state == LanAdmissionState.POSITIVE_BYPASS || state == LanAdmissionState.POSITIVE_DEFAULT) &&
            binding != null
}

/** Thrown ONLY when a bound Network call fails due to an attributable OS/VPN bind refusal. */
internal class ExplicitBindRefusedException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Thrown BEFORE sending any bytes when a cached LanPathBinding drifted out of generation. */
internal class StaleLanBindingException(
    message: String,
) : IOException(message)

/**
 * Injectable bound connection opener so JVM tests can deterministically exercise
 * WIFI_BYPASS vs DEFAULT_NET network handles, bind refusals, and proxy/network switches
 * without requiring Android runtime Network objects.
 */
internal interface BoundConnectionOpener {
    @Throws(Exception::class)
    fun open(
        url: String,
        mode: LanBindingMode,
        network: Network?,
        networkHandle: Long,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection
}

internal object AndroidBoundConnectionOpener : BoundConnectionOpener {
    override fun open(
        url: String,
        mode: LanBindingMode,
        network: Network?,
        networkHandle: Long,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        val target = network ?: throw ExplicitBindRefusedException("Cannot pin target Network for $mode")
        val conn = try {
            target.openConnection(URL(url), Proxy.NO_PROXY) as HttpURLConnection
        } catch (se: SecurityException) {
            // Narrow attribution strictly to Network.openConnection(URL, Proxy.NO_PROXY) itself.
            throw ExplicitBindRefusedException("Network binding rejected by VPN/system policy", se)
        }
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        return conn
    }
}

/**
 * Single-flight, unified-deadline, sticky private-LAN admission state machine.
 * Enforces the v0.3 frozen invariants:
 * - Zero X-Pocket-App-Key sent to private LAN without an independent trusted expectedGatewayId
 *   AND matching anonymous Step 1 X-Pocket-Gateway-Id header.
 * - Both WIFI_BYPASS and DEFAULT_NET pin an explicit Network instance + Proxy.NO_PROXY.
 * - Triple 6-dimension fence: before Step 2 key send, before every openWire send, before state commit.
 * - Unified sticky negative cache within the same (hostId, expectedGatewayId, pairingVersion, url, physicalNetGen).
 * - Strict separation between anonymous wrong-host skip and authenticated Step 2 hard-stop failures.
 */
internal object LanAdmissionController {
    fun interface PromotionListener {
        fun onLanPromoted(hostId: String, binding: LanPathBinding, rttMs: Long)
    }

    const val TOTAL_PROBE_BUDGET_MS = 1800L
    const val STEP1_STAGE_CAP_MS = 900L
    const val DEFAULT_FALLBACK_MIN_REMAINING_MS = 400L
    const val STEP2_MIN_REMAINING_MS = 300L
    const val SAME_SUBNET_HEAD_START_MS = 350L
    private const val CONSECUTIVE_FAILURE_DEMOTE_THRESHOLD = 2

    private val outcomes = ConcurrentHashMap<LanAdmissionKey, LanAdmissionOutcome>()
    private val inFlight = ConcurrentHashMap<LanAdmissionKey, SingleFlightProbe>()
    private val runtimeFailures = ConcurrentHashMap<LanAdmissionKey, AtomicInteger>()
    private val promotionListeners = java.util.concurrent.CopyOnWriteArrayList<PromotionListener>()

    @JvmStatic
    fun addPromotionListener(listener: PromotionListener) {
        promotionListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun removePromotionListener(listener: PromotionListener) {
        promotionListeners.remove(listener)
    }
    private val executor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "PocketLanAdmission").apply { isDaemon = true }
    }

    @Volatile
    private var clockMs: () -> Long = {
        runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }
    }

    @Volatile
    private var opener: BoundConnectionOpener = AndroidBoundConnectionOpener

    @Volatile
    private var requireNonNullNetworkHandle: Boolean = true

    internal fun configureForTests(
        testClockMs: (() -> Long)? = null,
        testOpener: BoundConnectionOpener? = null,
        requireRealNetwork: Boolean = false,
    ) {
        clockMs = testClockMs ?: { System.nanoTime() / 1_000_000L }
        opener = testOpener ?: AndroidBoundConnectionOpener
        requireNonNullNetworkHandle = requireRealNetwork
    }

    internal fun resetAllForTests() {
        for (job in inFlight.values) job.abortAll()
        inFlight.clear()
        outcomes.clear()
        runtimeFailures.clear()
        clockMs = { runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L } }
        opener = AndroidBoundConnectionOpener
        requireNonNullNetworkHandle = true
    }

    @JvmStatic
    fun buildKey(store: RouteKvStore, cleanLanUrl: String, snapshot: LocalNetworkSnapshot): LanAdmissionKey {
        val hostId = store.hostId()
        val expectedId = PocketHttpRouting.expectedGatewayId(store)
        val pairingVer = PocketHttpRouting.pairingVersion(store)
        return LanAdmissionKey(
            hostId = hostId,
            expectedGatewayId = expectedId,
            pairingVersion = pairingVer,
            cleanLanUrl = cleanLanUrl,
            physicalNetGeneration = snapshot.physicalNetGeneration,
        )
    }

    /**
     * Non-blocking check for a currently admitted, 6-dimension-valid binding.
     */
    @JvmStatic
    fun peekAdmittedBinding(context: Context?, store: RouteKvStore, rawLanUrl: String): LanPathBinding? {
        LocalWifiTracker.ensureRegistered(context)
        val cleanUrl = PocketHttpRouting.cleanUrl(rawLanUrl)
        if (cleanUrl.isEmpty() || !PocketHttpRouting.isPrivateLanUrl(cleanUrl)) return null
        val snap = LocalWifiTracker.snapshot()
        val key = buildKey(store, cleanUrl, snap)
        if (key.expectedGatewayId.isEmpty()) return null
        val outcome = outcomes[key] ?: return null
        val binding = outcome.binding ?: return null
        if (!outcome.isPositive()) return null
        if (!binding.isStillValid(snap, key.expectedGatewayId, key.pairingVersion)) {
            outcomes.remove(key, outcome)
            return null
        }
        return binding
    }

    /**
     * Returns the current sticky outcome (positive or negative) for UI/diagnostics without triggering network I/O.
     */
    @JvmStatic
    fun peekOutcome(context: Context?, store: RouteKvStore, rawLanUrl: String): LanAdmissionOutcome? {
        LocalWifiTracker.ensureRegistered(context)
        val cleanUrl = PocketHttpRouting.cleanUrl(rawLanUrl)
        if (cleanUrl.isEmpty() || !PocketHttpRouting.isPrivateLanUrl(cleanUrl)) return null
        val snap = LocalWifiTracker.snapshot()
        val key = buildKey(store, cleanUrl, snap)
        val outcome = outcomes[key] ?: return null
        val binding = outcome.binding
        if (binding != null && !binding.isStillValid(snap, key.expectedGatewayId, key.pairingVersion)) {
            outcomes.remove(key, outcome)
            return null
        }
        return outcome
    }

    /**
     * Triple-fence check #2: called immediately before openWire sends any private LAN request.
     * Throws StaleLanBindingException (pre-send) if any of the 6 dimensions drifted.
     */
    @JvmStatic
    @Throws(StaleLanBindingException::class)
    fun verifyBindingForSend(binding: LanPathBinding?, store: RouteKvStore, context: Context?) {
        if (binding == null) {
            throw StaleLanBindingException("Private LAN endpoint has no admitted path binding")
        }
        LocalWifiTracker.ensureRegistered(context)
        val snap = LocalWifiTracker.snapshot()
        val currentHost = store.hostId()
        val currentExpectedId = PocketHttpRouting.expectedGatewayId(store)
        val currentPairingVer = PocketHttpRouting.pairingVersion(store)
        if (binding.hostId != currentHost ||
            !binding.isStillValid(snap, currentExpectedId, currentPairingVer)
        ) {
            invalidateBinding(binding)
            throw StaleLanBindingException("Private LAN binding drifted before send")
        }
    }

    /**
     * Opens a pinned HttpURLConnection using the immutable LanPathBinding.
     * Never silently swaps WIFI_BYPASS to DEFAULT_NET or floating default network!
     */
    @JvmStatic
    @Throws(Exception::class)
    fun openBoundConnection(
        binding: LanPathBinding,
        fullUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        if (requireNonNullNetworkHandle && binding.boundNetwork == null) {
            throw StaleLanBindingException("Pinned Network instance missing for ${binding.mode}")
        }
        return opener.open(
            url = fullUrl,
            mode = binding.mode,
            network = binding.boundNetwork,
            networkHandle = binding.boundNetworkHandle,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
    }

    /**
     * Checks whether a connect/header error on a bound WIFI_BYPASS socket is an attributable bind refusal
     * (ExplicitBindRefusedException or EPERM/EACCES ErrnoException).
     * Generic SecurityException from elsewhere is NEVER classified as bind refusal!
     */
    @JvmStatic
    fun isAttributableBindRefusal(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth++ < 16) {
            if (cur is ExplicitBindRefusedException) return true
            if (cur is ErrnoException) {
                if (cur.errno == OsConstants.EPERM || cur.errno == OsConstants.EACCES) return true
            }
            if (cur.cause === cur) break
            cur = cur.cause
        }
        return false
    }

    /**
     * Non-blocking background admission probe (used in auto mode when remote routes are available).
     * Never interferes with an in-flight remote request.
     */
    @JvmStatic
    fun scheduleBackgroundAdmission(context: Context?, store: RouteKvStore, rawLanUrl: String) {
        LocalWifiTracker.ensureRegistered(context)
        val cleanUrl = PocketHttpRouting.cleanUrl(rawLanUrl)
        if (cleanUrl.isEmpty() || !PocketHttpRouting.isPrivateLanUrl(cleanUrl)) return
        val snap = LocalWifiTracker.snapshot()
        if (!snap.hasUsableLocalNetwork()) return
        val key = buildKey(store, cleanUrl, snap)
        if (key.expectedGatewayId.isEmpty()) return
        val existing = outcomes[key]
        if (existing != null) {
            val b = existing.binding
            if (b == null || b.isStillValid(snap, key.expectedGatewayId, key.pairingVersion)) {
                return
            }
            outcomes.remove(key, existing)
        }
        val appKey = resolveActiveAppKey(store)
        if (appKey.isEmpty()) return
        val job = getOrStartSingleFlight(key, store, appKey, backgroundKeepAlive = true)
        job.markBackgroundNeeded()
    }

    /**
     * Foreground await of the shared single-flight admission probe.
     * Used when no remote route exists, in manual "lan" mode, or during manual ConnectionProbe.
     * Cancelling a single waiter only detaches that waiter; the shared probe continues for other
     * waiters/background subscribers unless all callers are gone or generation invalidated.
     */
    @JvmStatic
    @Throws(InterruptedException::class)
    fun awaitAdmission(context: Context?, store: RouteKvStore, rawLanUrl: String): LanAdmissionOutcome {
        LocalWifiTracker.ensureRegistered(context)
        val cleanUrl = PocketHttpRouting.cleanUrl(rawLanUrl)
        val snap = LocalWifiTracker.snapshot()
        val key = buildKey(store, cleanUrl, snap)
        if (cleanUrl.isEmpty() || !PocketHttpRouting.isPrivateLanUrl(cleanUrl)) {
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "NOT_PRIVATE_LAN")
        }
        if (key.expectedGatewayId.isEmpty()) {
            return LanAdmissionOutcome(key, LanAdmissionState.NO_TRUSTED_ANCHOR, detailCode = "MISSING_GATEWAY_ANCHOR")
        }
        if (!snap.hasUsableLocalNetwork()) {
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "NO_LOCAL_WIFI")
        }
        val existing = outcomes[key]
        if (existing != null) {
            val b = existing.binding
            if (b == null || b.isStillValid(snap, key.expectedGatewayId, key.pairingVersion)) {
                return existing
            }
            outcomes.remove(key, existing)
        }
        val appKey = resolveActiveAppKey(store)
        if (appKey.isEmpty()) {
            val err = PocketHttp.ApiError(
                401,
                JSONObject().put("code", "AUTH_REQUIRED").put("message", "缺少配对 App Key"),
                false,
                "lan",
            ).during(PocketHttp.RequestStage.PROBE)
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_AUTH_FAILED, hardError = err, detailCode = "AUTH_REQUIRED")
        }
        val job = getOrStartSingleFlight(key, store, appKey, backgroundKeepAlive = false)
        return job.awaitDetachingOnCancel()
    }

    /**
     * Bounded Happy-Eyeballs head-start await for auto mode when a local Wi-Fi matches the
     * private LAN subnet and Tailscale is the primary remote candidate (e.g. home Wi-Fi with
     * Clash VPN active). Returns the outcome if ready within timeoutMs, or null on timeout
     * while keeping the shared single-flight probe running in background to commit sticky state
     * and fire promotion listeners.
     */
    @JvmStatic
    @Throws(InterruptedException::class)
    fun awaitAdmissionBounded(
        context: Context?,
        store: RouteKvStore,
        rawLanUrl: String,
        timeoutMs: Long,
    ): LanAdmissionOutcome? {
        LocalWifiTracker.ensureRegistered(context)
        val cleanUrl = PocketHttpRouting.cleanUrl(rawLanUrl)
        val snap = LocalWifiTracker.snapshot()
        val key = buildKey(store, cleanUrl, snap)
        if (cleanUrl.isEmpty() || !PocketHttpRouting.isPrivateLanUrl(cleanUrl)) {
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "NOT_PRIVATE_LAN")
        }
        if (key.expectedGatewayId.isEmpty()) {
            return LanAdmissionOutcome(key, LanAdmissionState.NO_TRUSTED_ANCHOR, detailCode = "MISSING_GATEWAY_ANCHOR")
        }
        if (!snap.hasUsableLocalNetwork()) {
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "NO_LOCAL_WIFI")
        }
        val existing = outcomes[key]
        if (existing != null) {
            val b = existing.binding
            if (b == null || b.isStillValid(snap, key.expectedGatewayId, key.pairingVersion)) {
                return existing
            }
            outcomes.remove(key, existing)
        }
        val appKey = resolveActiveAppKey(store)
        if (appKey.isEmpty()) return null
        val job = getOrStartSingleFlight(key, store, appKey, backgroundKeepAlive = true)
        job.markBackgroundNeeded()
        return job.awaitBounded(timeoutMs.coerceAtLeast(1L))
    }

    private fun resolveActiveAppKey(store: RouteKvStore): String =
        if (store is PocketStore) PocketHttp.activeAppKey(store)
        else PocketHttpTls.resolveAppKey(store.get("app_key", ""), BuildConfigLocal.APP_KEY)

    @JvmStatic
    fun invalidateForManualRetry(hostId: String?) {
        val targetHost = hostId ?: "default"
        outcomes.keys.removeIf { it.hostId == targetHost }
        runtimeFailures.keys.removeIf { it.hostId == targetHost }
        for ((k, job) in inFlight.entries) {
            if (k.hostId == targetHost) {
                inFlight.remove(k, job)
                job.abortAll()
            }
        }
    }

    @JvmStatic
    fun invalidateBinding(binding: LanPathBinding?) {
        if (binding == null) return
        val key = LanAdmissionKey(
            hostId = binding.hostId,
            expectedGatewayId = binding.expectedGatewayId,
            pairingVersion = binding.pairingVersion,
            cleanLanUrl = binding.cleanLanUrl,
            physicalNetGeneration = binding.physicalNetGeneration,
        )
        outcomes.remove(key)
        runtimeFailures.remove(key)
        inFlight.remove(key)?.abortAll()
    }

    @JvmStatic
    fun recordBindRefusalDuringSend(binding: LanPathBinding?) {
        if (binding == null) return
        val key = LanAdmissionKey(
            hostId = binding.hostId,
            expectedGatewayId = binding.expectedGatewayId,
            pairingVersion = binding.pairingVersion,
            cleanLanUrl = binding.cleanLanUrl,
            physicalNetGeneration = binding.physicalNetGeneration,
        )
        outcomes.remove(key)
        runtimeFailures.remove(key)
        // Only invalidate the old positive binding; next evaluation can attempt controlled DEFAULT_NET probe if eligible.
    }

    @JvmStatic
    fun recordRuntimeConnectFailure(binding: LanPathBinding?) {
        if (binding == null) return
        val key = LanAdmissionKey(
            hostId = binding.hostId,
            expectedGatewayId = binding.expectedGatewayId,
            pairingVersion = binding.pairingVersion,
            cleanLanUrl = binding.cleanLanUrl,
            physicalNetGeneration = binding.physicalNetGeneration,
        )
        val fails = runtimeFailures.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        if (fails >= CONSECUTIVE_FAILURE_DEMOTE_THRESHOLD) {
            runtimeFailures.remove(key)
            outcomes[key] = LanAdmissionOutcome(
                key = key,
                state = LanAdmissionState.NEGATIVE_UNREACHABLE,
                detailCode = "RUNTIME_DEMOTED",
            )
        }
    }

    @JvmStatic
    fun recordRuntimeSuccess(binding: LanPathBinding?) {
        if (binding == null) return
        val key = LanAdmissionKey(
            hostId = binding.hostId,
            expectedGatewayId = binding.expectedGatewayId,
            pairingVersion = binding.pairingVersion,
            cleanLanUrl = binding.cleanLanUrl,
            physicalNetGeneration = binding.physicalNetGeneration,
        )
        runtimeFailures.remove(key)
    }

    internal fun onTopologyChanged(event: LocalTopologyEvent, snapshot: LocalNetworkSnapshot) {
        when (event) {
            LocalTopologyEvent.LOCAL_CHANGED, LocalTopologyEvent.LOCAL_LOST -> {
                val curGen = snapshot.physicalNetGeneration
                outcomes.keys.removeIf { it.physicalNetGeneration != curGen }
                runtimeFailures.keys.removeIf { it.physicalNetGeneration != curGen }
                for ((k, job) in inFlight.entries) {
                    if (k.physicalNetGeneration != curGen) {
                        inFlight.remove(k, job)
                        job.abortAll()
                    }
                }
            }
            LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED -> {
                // Only invalidate POSITIVE_DEFAULT (if handle/proxy changed) and NEGATIVE_VPN_BLOCKED.
                // NEVER invalidate sticky NEGATIVE_UNREACHABLE or NEGATIVE_WRONG_GATEWAY on company Wi-Fi!
                for ((k, outcome) in outcomes.entries) {
                    val remove = when (outcome.state) {
                        LanAdmissionState.NEGATIVE_VPN_BLOCKED -> true
                        LanAdmissionState.POSITIVE_DEFAULT -> {
                            val b = outcome.binding
                            b == null ||
                                b.defaultNetHandleAtBind != snapshot.defaultNetworkHandle ||
                                b.defaultProxyGenAtBind != snapshot.defaultProxyGeneration
                        }
                        else -> false
                    }
                    if (remove) outcomes.remove(k, outcome)
                }
            }
        }
    }

    private fun getOrStartSingleFlight(
        key: LanAdmissionKey,
        store: RouteKvStore,
        appKey: String,
        backgroundKeepAlive: Boolean,
    ): SingleFlightProbe {
        while (true) {
            val existing = inFlight[key]
            if (existing != null && !existing.isAborted()) {
                if (backgroundKeepAlive) existing.markBackgroundNeeded()
                return existing
            }
            val created = SingleFlightProbe(key, store, appKey, backgroundKeepAlive)
            val raced = inFlight.putIfAbsent(key, created)
            if (raced == null) {
                created.start()
                return created
            }
            if (!raced.isAborted()) {
                if (backgroundKeepAlive) raced.markBackgroundNeeded()
                return raced
            }
            inFlight.remove(key, raced)
        }
    }

    private class SingleFlightProbe(
        private val key: LanAdmissionKey,
        private val store: RouteKvStore,
        private val appKey: String,
        initialBackground: Boolean,
    ) {
        private val future = CompletableFuture<LanAdmissionOutcome>()
        private val waiters = AtomicInteger(0)
        private val backgroundKeepAlive = AtomicBoolean(initialBackground)
        private val aborted = AtomicBoolean(false)
        private val activeConn = AtomicReference<HttpURLConnection?>(null)

        fun markBackgroundNeeded() {
            backgroundKeepAlive.set(true)
        }

        fun isAborted(): Boolean = aborted.get()

        fun start() {
            try {
                executor.execute {
                    val outcome = try {
                        runTwoStepProbe(key, store, appKey, this)
                    } catch (err: Throwable) {
                        val ex = if (err is Exception) err else IOException("LAN probe failed", err)
                        LanAdmissionOutcome(
                            key = key,
                            state = LanAdmissionState.NEGATIVE_UNREACHABLE,
                            hardError = if (ex is SecurityException || ex is SSLException || ex is GeneralSecurityException) ex else null,
                            detailCode = "PROBE_ERROR",
                        )
                    } finally {
                        activeConn.getAndSet(null)?.let { runCatching { it.disconnect() } }
                        inFlight.remove(key, this)
                    }
                    commitIfCurrent(outcome)
                    future.complete(outcome)
                }
            } catch (rejected: Throwable) {
                inFlight.remove(key, this)
                future.complete(LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "REJECTED"))
            }
        }

        fun attachConnection(conn: HttpURLConnection?) {
            activeConn.set(conn)
            if (aborted.get() && conn != null) {
                runCatching { conn.disconnect() }
            }
        }

        fun detachConnection(conn: HttpURLConnection?) {
            if (conn != null) {
                activeConn.compareAndSet(conn, null)
                runCatching { conn.disconnect() }
            }
        }

        fun abortAll() {
            aborted.set(true)
            activeConn.getAndSet(null)?.let { runCatching { it.disconnect() } }
        }

        @Throws(InterruptedException::class)
        fun awaitBounded(timeoutMs: Long): LanAdmissionOutcome? {
            waiters.incrementAndGet()
            var decremented = false
            return try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                null
            } catch (ie: InterruptedException) {
                decremented = true
                if (waiters.decrementAndGet() <= 0 && !backgroundKeepAlive.get()) {
                    abortAll()
                }
                throw ie
            } catch (ee: ExecutionException) {
                decremented = true
                waiters.decrementAndGet()
                val cause = ee.cause
                if (cause is CancellationException) throw InterruptedException("Cancelled")
                LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "EXEC_ERROR")
            } finally {
                if (!decremented) waiters.decrementAndGet()
            }
        }

        @Throws(InterruptedException::class)
        fun awaitDetachingOnCancel(): LanAdmissionOutcome {
            waiters.incrementAndGet()
            var decremented = false
            return try {
                future.get()
            } catch (ie: InterruptedException) {
                decremented = true
                // Single waiter cancel: detach only this waiter; do not abort shared probe if others still need it.
                if (waiters.decrementAndGet() <= 0 && !backgroundKeepAlive.get()) {
                    abortAll()
                }
                throw ie
            } catch (ee: ExecutionException) {
                decremented = true
                waiters.decrementAndGet()
                val cause = ee.cause
                if (cause is CancellationException) throw InterruptedException("Cancelled")
                LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "EXEC_ERROR")
            } finally {
                if (!decremented) waiters.decrementAndGet()
            }
        }

        private fun commitIfCurrent(outcome: LanAdmissionOutcome) {
            if (aborted.get()) return
            // Triple fence #3: re-verify 6 dimensions before committing state or promoting last_good.
            val snap = LocalWifiTracker.snapshot()
            val curExpectedId = PocketHttpRouting.expectedGatewayId(store)
            val curPairingVer = PocketHttpRouting.pairingVersion(store)
            if (snap.physicalNetGeneration != key.physicalNetGeneration ||
                curExpectedId != key.expectedGatewayId ||
                curPairingVer != key.pairingVersion
            ) {
                return
            }
            val binding = outcome.binding
            if (binding != null && !binding.isStillValid(snap, curExpectedId, curPairingVer)) {
                return
            }
            if (outcome.state == LanAdmissionState.UNKNOWN || outcome.state == LanAdmissionState.PROBING) {
                return
            }
            outcomes[key] = outcome
            if (outcome.isPositive() && binding != null) {
                runtimeFailures.remove(key)
                // Auto-promote last_good cleanly only under matching generation and net_mode == "auto".
                PocketHttpRouting.promoteAdmittedLanIfAuto(store, key.cleanLanUrl, binding, outcome.rttMs)
                for (listener in promotionListeners) {
                    runCatching { listener.onLanPromoted(key.hostId, binding, outcome.rttMs) }
                }
            }
        }
    }

    private fun runTwoStepProbe(
        key: LanAdmissionKey,
        store: RouteKvStore,
        appKey: String,
        job: SingleFlightProbe,
    ): LanAdmissionOutcome {
        val startedMs = clockMs()
        val deadlineMs = startedMs + TOTAL_PROBE_BUDGET_MS
        val initialSnap = LocalWifiTracker.snapshot()
        if (initialSnap.physicalNetGeneration != key.physicalNetGeneration) {
            return LanAdmissionOutcome(key, LanAdmissionState.UNKNOWN, detailCode = "STALE_BEFORE_START")
        }
        val localNet = initialSnap.selectLocalNetworkFor(key.cleanLanUrl)
            ?: return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, detailCode = "NO_LOCAL_NETWORK")

        val healthUrl = key.cleanLanUrl + MobileWireRoutes.HEALTH + "?readonly=1"
        PocketHttp.validateEndpointTransportSecurity("lan", healthUrl)

        // ---- STEP 1 (Channel 1): Anonymous identity check on pinned physical local Network ----
        var chosenMode: LanBindingMode? = null
        var chosenNetwork: Network? = null
        var chosenHandle = 0L
        var defaultHandleAtBind = initialSnap.defaultNetworkHandle
        var defaultProxyGenAtBind = initialSnap.defaultProxyGeneration
        var vpnAtBind = initialSnap.vpnActive
        var bindRefused = false

        val step1Rem = remainingMs(deadlineMs)
        if (step1Rem < 100L) {
            return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, elapsedMs = elapsedSince(startedMs), detailCode = "BUDGET_EXHAUSTED")
        }
        val step1Budget = minOf(STEP1_STAGE_CAP_MS, step1Rem).toInt()
        when (val res1 = runAnonymousStep1(healthUrl, LanBindingMode.WIFI_BYPASS, localNet.network, localNet.networkHandle, key.expectedGatewayId, step1Budget, job)) {
            is Step1Result.Matched -> {
                chosenMode = LanBindingMode.WIFI_BYPASS
                chosenNetwork = localNet.network
                chosenHandle = localNet.networkHandle
            }
            is Step1Result.WrongGateway -> {
                return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_WRONG_GATEWAY, elapsedMs = elapsedSince(startedMs), detailCode = "STEP1_WRONG_GATEWAY")
            }
            is Step1Result.BindRefused -> {
                bindRefused = true
            }
            is Step1Result.HardError -> {
                return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, hardError = res1.error, elapsedMs = elapsedSince(startedMs), detailCode = "STEP1_HARD_ERROR")
            }
            is Step1Result.Unreachable -> {
                return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, elapsedMs = elapsedSince(startedMs), detailCode = "STEP1_UNREACHABLE")
            }
        }

        // ---- STEP 1 (Channel 2): Controlled DEFAULT_NET fallback ONLY on attributable bind refusal ----
        if (chosenMode == null && bindRefused) {
            val remForDefault = remainingMs(deadlineMs)
            val curSnap = LocalWifiTracker.snapshot()
            val canPinDefault = curSnap.defaultNetworkHandle != 0L &&
                (!requireNonNullNetworkHandle || curSnap.defaultNetwork != null)
            if (remForDefault < DEFAULT_FALLBACK_MIN_REMAINING_MS || !canPinDefault ||
                curSnap.physicalNetGeneration != key.physicalNetGeneration
            ) {
                return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_VPN_BLOCKED, elapsedMs = elapsedSince(startedMs), detailCode = "VPN_BIND_REFUSED")
            }
            defaultHandleAtBind = curSnap.defaultNetworkHandle
            defaultProxyGenAtBind = curSnap.defaultProxyGeneration
            vpnAtBind = curSnap.vpnActive
            val defaultBudget = minOf(STEP1_STAGE_CAP_MS, remForDefault).toInt()
            when (val res2 = runAnonymousStep1(healthUrl, LanBindingMode.DEFAULT_NET, curSnap.defaultNetwork, curSnap.defaultNetworkHandle, key.expectedGatewayId, defaultBudget, job)) {
                is Step1Result.Matched -> {
                    chosenMode = LanBindingMode.DEFAULT_NET
                    chosenNetwork = curSnap.defaultNetwork
                    chosenHandle = curSnap.defaultNetworkHandle
                }
                is Step1Result.WrongGateway -> {
                    return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_WRONG_GATEWAY, elapsedMs = elapsedSince(startedMs), detailCode = "STEP1_DEFAULT_WRONG_GATEWAY")
                }
                is Step1Result.HardError -> {
                    return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_VPN_BLOCKED, hardError = res2.error, elapsedMs = elapsedSince(startedMs), detailCode = "STEP1_DEFAULT_HARD_ERROR")
                }
                is Step1Result.BindRefused, is Step1Result.Unreachable -> {
                    return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_VPN_BLOCKED, elapsedMs = elapsedSince(startedMs), detailCode = "VPN_BIND_REFUSED_DEFAULT_UNREACHABLE")
                }
            }
        }

        val finalMode = chosenMode
            ?: return LanAdmissionOutcome(key, LanAdmissionState.NEGATIVE_UNREACHABLE, elapsedMs = elapsedSince(startedMs), detailCode = "NO_CHANNEL")

        // ---- TRIPLE FENCE #1: Re-verify all 6 dimensions BEFORE sending X-Pocket-App-Key in Step 2! ----
        val preStep2Snap = LocalWifiTracker.snapshot()
        val preStep2ExpectedId = PocketHttpRouting.expectedGatewayId(store)
        val preStep2PairingVer = PocketHttpRouting.pairingVersion(store)
        val candidateBinding = LanPathBinding(
            hostId = key.hostId,
            expectedGatewayId = key.expectedGatewayId,
            pairingVersion = key.pairingVersion,
            cleanLanUrl = key.cleanLanUrl,
            physicalNetGeneration = key.physicalNetGeneration,
            mode = finalMode,
            boundNetwork = chosenNetwork,
            boundNetworkHandle = chosenHandle,
            defaultNetHandleAtBind = defaultHandleAtBind,
            defaultProxyGenAtBind = defaultProxyGenAtBind,
            vpnActiveAtBind = vpnAtBind,
        )
        if (job.isAborted() || !candidateBinding.isStillValid(preStep2Snap, preStep2ExpectedId, preStep2PairingVer)) {
            return LanAdmissionOutcome(key, LanAdmissionState.UNKNOWN, elapsedMs = elapsedSince(startedMs), detailCode = "DRIFT_BEFORE_STEP2")
        }
        val step2Rem = remainingMs(deadlineMs)
        if (step2Rem < STEP2_MIN_REMAINING_MS) {
            val state = if (finalMode == LanBindingMode.DEFAULT_NET) LanAdmissionState.NEGATIVE_VPN_BLOCKED else LanAdmissionState.NEGATIVE_UNREACHABLE
            return LanAdmissionOutcome(key, state, elapsedMs = elapsedSince(startedMs), detailCode = "STEP2_BUDGET_EXHAUSTED")
        }

        // ---- STEP 2: Authenticated confirmation on the EXACT same pinned Network ----
        val step2Started = clockMs()
        val step2Budget = minOf(STEP1_STAGE_CAP_MS, step2Rem).toInt()
        var conn: HttpURLConnection? = null
        try {
            conn = opener.open(healthUrl, finalMode, chosenNetwork, chosenHandle, step2Budget, step2Budget)
            job.attachConnection(conn)
            conn.requestMethod = "GET"
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")
            conn.setRequestProperty("X-Pocket-App-Key", appKey)
            val status = conn.responseCode
            val rttMs = maxOf(1L, clockMs() - step2Started)
            if (status == 401 || status == 403 || status == 407) {
                val apiErr = PocketHttp.ApiError(
                    status,
                    JSONObject()
                        .put("code", if (status == 403) "FORBIDDEN" else "AUTH_REQUIRED")
                        .put("message", "局域网已找到目标电脑，但 App Key 校验未通过，请核对配对密钥"),
                    false,
                    "lan",
                ).during(PocketHttp.RequestStage.PROBE)
                return LanAdmissionOutcome(
                    key = key,
                    state = LanAdmissionState.NEGATIVE_AUTH_FAILED,
                    hardError = apiErr,
                    elapsedMs = elapsedSince(startedMs),
                    detailCode = "STEP2_HTTP_$status",
                )
            }
            if (status != 200) {
                return LanAdmissionOutcome(
                    key = key,
                    state = LanAdmissionState.NEGATIVE_UNREACHABLE,
                    elapsedMs = elapsedSince(startedMs),
                    detailCode = "STEP2_HTTP_$status",
                )
            }
            val rawHeaderId = PocketHttpRouting.cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"))
            val rawJson = conn.inputStream.use { input: InputStream ->
                JSONObject(String(PocketHttpJsonAndCrypto.readBoundedBytes(input, 32 * 1024), StandardCharsets.UTF_8))
            }
            // Validate RAW header & RAW body BEFORE calling stampGateway (which mutates/backfills body).
            val rawBodyId = PocketHttpRouting.responseGatewayId(null, rawJson)
            val appOk = rawJson.optBoolean("ok", false) && "agent-pocket-gateway" == rawJson.optString("app")
            if (!appOk || rawHeaderId.isEmpty() || rawBodyId.isEmpty() ||
                rawHeaderId != rawBodyId || rawHeaderId != key.expectedGatewayId
            ) {
                val mismatch = PocketHttp.ApiError(
                    403,
                    JSONObject()
                        .put("code", "TRANSPORT_IDENTITY_MISMATCH")
                        .put("message", "连接入口与已配对网关身份不匹配"),
                    false,
                    "lan",
                ).during(PocketHttp.RequestStage.PROBE)
                return LanAdmissionOutcome(
                    key = key,
                    state = LanAdmissionState.NEGATIVE_WRONG_GATEWAY,
                    hardError = mismatch,
                    elapsedMs = elapsedSince(startedMs),
                    detailCode = "STEP2_IDENTITY_MISMATCH",
                )
            }
            // Triple fence #3 check before touching store version/gateway cache.
            val postStep2Snap = LocalWifiTracker.snapshot()
            if (job.isAborted() ||
                !candidateBinding.isStillValid(postStep2Snap, PocketHttpRouting.expectedGatewayId(store), PocketHttpRouting.pairingVersion(store))
            ) {
                return LanAdmissionOutcome(key, LanAdmissionState.UNKNOWN, elapsedMs = elapsedSince(startedMs), detailCode = "DRIFT_AFTER_STEP2")
            }
            if (store is PocketStore) {
                PocketHttpRouting.observeGateway(store, PocketHttp.Endpoint(key.cleanLanUrl, "lan", null, candidateBinding), MobileWireRoutes.HEALTH, conn, rawJson)
            } else {
                PocketHttpRouting.rememberGatewayId(store, PocketHttp.Endpoint(key.cleanLanUrl, "lan", null, candidateBinding), rawHeaderId)
            }
            val positiveState = if (finalMode == LanBindingMode.WIFI_BYPASS) {
                LanAdmissionState.POSITIVE_BYPASS
            } else {
                LanAdmissionState.POSITIVE_DEFAULT
            }
            return LanAdmissionOutcome(
                key = key,
                state = positiveState,
                binding = candidateBinding,
                rttMs = rttMs,
                elapsedMs = elapsedSince(startedMs),
                detailCode = positiveState.name,
            )
        } catch (err: Exception) {
            if (err is SSLException || err is GeneralSecurityException || err is SecurityException) {
                return LanAdmissionOutcome(
                    key = key,
                    state = LanAdmissionState.NEGATIVE_UNREACHABLE,
                    hardError = PocketHttp.RequestNotForwarded(PocketHttp.RequestStage.PROBE, err),
                    elapsedMs = elapsedSince(startedMs),
                    detailCode = "STEP2_HARD_SECURITY_OR_TLS",
                )
            }
            val state = if (finalMode == LanBindingMode.DEFAULT_NET) LanAdmissionState.NEGATIVE_VPN_BLOCKED else LanAdmissionState.NEGATIVE_UNREACHABLE
            return LanAdmissionOutcome(key, state, elapsedMs = elapsedSince(startedMs), detailCode = "STEP2_IO_ERROR")
        } finally {
            job.detachConnection(conn)
        }
    }

    private sealed class Step1Result {
        data object Matched : Step1Result()
        data object WrongGateway : Step1Result()
        data object BindRefused : Step1Result()
        data object Unreachable : Step1Result()
        data class HardError(val error: Exception) : Step1Result()
    }

    private fun runAnonymousStep1(
        healthUrl: String,
        mode: LanBindingMode,
        network: Network?,
        networkHandle: Long,
        expectedGatewayId: String,
        timeoutMs: Int,
        job: SingleFlightProbe,
    ): Step1Result {
        var conn: HttpURLConnection? = null
        return try {
            conn = opener.open(healthUrl, mode, network, networkHandle, timeoutMs, timeoutMs)
            job.attachConnection(conn)
            conn.requestMethod = "GET"
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")
            // Deliberately NO X-Pocket-App-Key header on anonymous Step 1!
            val status = conn.responseCode
            val headerId = PocketHttpRouting.cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"))
            if ((status == 401 || status == 200) && headerId.isNotEmpty() && headerId == expectedGatewayId) {
                Step1Result.Matched
            } else {
                Step1Result.WrongGateway
            }
        } catch (err: Exception) {
            if (mode == LanBindingMode.WIFI_BYPASS && isAttributableBindRefusal(err)) {
                Step1Result.BindRefused
            } else if (err is SSLException || err is GeneralSecurityException || err is SecurityException) {
                // Non-bind-attributed SecurityException or TLS error must propagate as hard error.
                Step1Result.HardError(PocketHttp.RequestNotForwarded(PocketHttp.RequestStage.PROBE, err))
            } else {
                Step1Result.Unreachable
            }
        } finally {
            job.detachConnection(conn)
        }
    }

    private fun remainingMs(deadlineMs: Long): Long = deadlineMs - clockMs()
    private fun elapsedSince(startedMs: Long): Long = maxOf(1L, clockMs() - startedMs)
}
