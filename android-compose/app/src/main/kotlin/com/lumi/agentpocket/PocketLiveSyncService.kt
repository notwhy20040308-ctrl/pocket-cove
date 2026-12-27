package com.lumi.agentpocket

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
internal data class BackgroundLiveSyncController(
    val enabled: Boolean = true,
    val batteryUnrestricted: Boolean = false,
    val primaryIntervalSec: Int = LiveSyncPolicy.DEFAULT_PRIMARY_POLL_SEC,
    val secondaryIntervalSec: Int = LiveSyncPolicy.DEFAULT_SECONDARY_POLL_SEC,
    val onToggle: (Boolean) -> Unit = {},
    val onSelectPrimaryInterval: (Int) -> Unit = {},
    val onSelectSecondaryInterval: (Int) -> Unit = {},
    val onRequestBatteryUnrestricted: () -> Unit = {}
)

internal val LocalBackgroundLiveSyncController = staticCompositionLocalOf { BackgroundLiveSyncController() }

/**
 * Pure JVM-testable state machine governing on-demand background sync lifetime.
 * Keeps the foreground service active only while PC has active turns or pending approvals/questions,
 * with configurable & dynamic polling cadences and a bounded idle grace window before auto-exiting.
 */
internal object LiveSyncPolicy {
    const val DEFAULT_PRIMARY_POLL_SEC = 30
    const val DEFAULT_SECONDARY_POLL_SEC = 60
    const val MIN_PRIMARY_POLL_SEC = 10
    const val MAX_PRIMARY_POLL_SEC = 300
    const val MIN_SECONDARY_POLL_SEC = 30
    const val MAX_SECONDARY_POLL_SEC = 600
    val PRIMARY_PRESETS_SEC = listOf(15, 30, 60, 120)
    val SECONDARY_PRESETS_SEC = listOf(30, 60, 180, 300)

    const val ACTIVE_POLL_INTERVAL_MS = DEFAULT_PRIMARY_POLL_SEC * 1_000L
    const val SECONDARY_HOST_POLL_INTERVAL_MS = DEFAULT_SECONDARY_POLL_SEC * 1_000L
    const val GRACE_POLL_INTERVAL_MS = 45_000L
    const val ERROR_POLL_INTERVAL_MS = 30_000L
    const val IDLE_GRACE_MS = 180_000L
    const val MAX_CONSECUTIVE_ERRORS = 12

    fun clampPrimarySec(sec: Int): Int = sec.coerceIn(MIN_PRIMARY_POLL_SEC, MAX_PRIMARY_POLL_SEC)
    fun clampSecondarySec(sec: Int): Int = sec.coerceIn(MIN_SECONDARY_POLL_SEC, MAX_SECONDARY_POLL_SEC)

    enum class Mode {
        ACTIVE,
        IDLE_GRACE
    }

    data class LoopState(
        val idleSinceMs: Long? = null,
        val consecutiveErrors: Int = 0,
        val lastActiveCount: Int = 0,
        val lastPendingCount: Int = 0
    )

    sealed class TickDecision {
        data class Continue(
            val nextState: LoopState,
            val nextDelayMs: Long,
            val mode: Mode,
            val activeCount: Int,
            val pendingCount: Int
        ) : TickDecision()

        data class Stop(val reason: String) : TickDecision()
    }

    fun shouldStartOnBackground(
        enabled: Boolean,
        notificationsAllowed: Boolean,
        hasActiveSession: Boolean,
        hasPendingInteractions: Boolean,
        hasRecentSubmission: Boolean,
        offlineDemo: Boolean
    ): Boolean {
        if (!enabled || !notificationsAllowed || offlineDemo) return false
        return hasActiveSession || hasPendingInteractions || hasRecentSubmission
    }

    fun evaluateTick(
        state: LoopState,
        activeCount: Int,
        pendingCount: Int,
        nowMs: Long,
        networkError: Boolean,
        activePollIntervalMs: Long = ACTIVE_POLL_INTERVAL_MS,
        gracePollIntervalMs: Long = GRACE_POLL_INTERVAL_MS
    ): TickDecision {
        val safeActiveInterval = activePollIntervalMs.coerceIn(MIN_PRIMARY_POLL_SEC * 1_000L, MAX_PRIMARY_POLL_SEC * 1_000L)
        val safeGraceInterval = gracePollIntervalMs.coerceAtLeast(safeActiveInterval)
        if (networkError) {
            val errs = state.consecutiveErrors + 1
            if (errs >= MAX_CONSECUTIVE_ERRORS) {
                return TickDecision.Stop("unreachable")
            }
            return TickDecision.Continue(
                nextState = state.copy(consecutiveErrors = errs),
                nextDelayMs = ERROR_POLL_INTERVAL_MS,
                mode = if (state.idleSinceMs != null) Mode.IDLE_GRACE else Mode.ACTIVE,
                activeCount = state.lastActiveCount,
                pendingCount = state.lastPendingCount
            )
        }
        val safeActive = activeCount.coerceAtLeast(0)
        val safePending = pendingCount.coerceAtLeast(0)
        if (safeActive > 0 || safePending > 0) {
            return TickDecision.Continue(
                nextState = LoopState(
                    idleSinceMs = null,
                    consecutiveErrors = 0,
                    lastActiveCount = safeActive,
                    lastPendingCount = safePending
                ),
                nextDelayMs = safeActiveInterval,
                mode = Mode.ACTIVE,
                activeCount = safeActive,
                pendingCount = safePending
            )
        }
        val idleStart = state.idleSinceMs ?: nowMs
        if (nowMs - idleStart >= IDLE_GRACE_MS) {
            return TickDecision.Stop("idle_grace_elapsed")
        }
        return TickDecision.Continue(
            nextState = LoopState(
                idleSinceMs = idleStart,
                consecutiveErrors = 0,
                lastActiveCount = 0,
                lastPendingCount = 0
            ),
            nextDelayMs = safeGraceInterval,
            mode = Mode.IDLE_GRACE,
            activeCount = 0,
            pendingCount = 0
        )
    }
}

internal object PocketLiveSync {
    private const val PREF_KEY = "background_live_sync_enabled"
    private const val PREF_PRIMARY_SEC = "live_sync_primary_poll_sec"
    private const val PREF_SECONDARY_SEC = "live_sync_secondary_poll_sec"
    private const val PREF_REMOTE_PRIMARY_SEC = "live_sync_remote_primary_poll_sec"
    private const val PREF_REMOTE_SECONDARY_SEC = "live_sync_remote_secondary_poll_sec"
    const val ACTION_START = "com.lumi.agentpocket.action.LIVE_SYNC_START"
    const val ACTION_STOP = "com.lumi.agentpocket.action.LIVE_SYNC_STOP"
    const val EXTRA_ACTIVE_COUNT = "extra_active_count"
    const val EXTRA_PENDING_COUNT = "extra_pending_count"

    fun enabled(store: PocketStore): Boolean = store.get(PREF_KEY, "1") != "0"

    fun setEnabled(context: Context, store: PocketStore, enable: Boolean) {
        store.put(PREF_KEY, if (enable) "1" else "0")
        if (!enable) stop(context)
    }

    fun primaryIntervalSec(store: PocketStore): Int {
        val local = store.get(PREF_PRIMARY_SEC, "").toIntOrNull()
        val remote = store.get(PREF_REMOTE_PRIMARY_SEC, "").toIntOrNull()
        return LiveSyncPolicy.clampPrimarySec(local ?: remote ?: LiveSyncPolicy.DEFAULT_PRIMARY_POLL_SEC)
    }

    fun setPrimaryIntervalSec(store: PocketStore, sec: Int) {
        store.put(PREF_PRIMARY_SEC, LiveSyncPolicy.clampPrimarySec(sec).toString())
    }

    fun secondaryIntervalSec(store: PocketStore): Int {
        val local = store.get(PREF_SECONDARY_SEC, "").toIntOrNull()
        val remote = store.get(PREF_REMOTE_SECONDARY_SEC, "").toIntOrNull()
        return LiveSyncPolicy.clampSecondarySec(local ?: remote ?: LiveSyncPolicy.DEFAULT_SECONDARY_POLL_SEC)
    }

    fun setSecondaryIntervalSec(store: PocketStore, sec: Int) {
        store.put(PREF_SECONDARY_SEC, LiveSyncPolicy.clampSecondarySec(sec).toString())
    }

    fun applyRemoteDefaults(store: PocketStore, primarySec: Int?, secondarySec: Int?) {
        if (primarySec != null && primarySec > 0) {
            store.put(PREF_REMOTE_PRIMARY_SEC, LiveSyncPolicy.clampPrimarySec(primarySec).toString())
        }
        if (secondarySec != null && secondarySec > 0) {
            store.put(PREF_REMOTE_SECONDARY_SEC, LiveSyncPolicy.clampSecondarySec(secondarySec).toString())
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(pkgUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(pkgUri)
        )
        for (intent in candidates) {
            if (intent.resolveActivity(context.packageManager) != null) {
                runCatching {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                }
            }
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile
    private var pendingStartRunnable: Runnable? = null
    internal val serviceForegroundReady = AtomicBoolean(false)
    internal val stopPendingBeforeReady = AtomicBoolean(false)

    fun start(context: Context, activeCount: Int, pendingCount: Int) {
        val appCtx = context.applicationContext
        val safeActive = activeCount.coerceAtLeast(0)
        val safePending = pendingCount.coerceAtLeast(0)
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        stopPendingBeforeReady.set(false)
        val task = Runnable {
            pendingStartRunnable = null
            if (TaskNotifications.appInForeground || stopPendingBeforeReady.get()) return@Runnable
            val intent = Intent(appCtx, PocketLiveSyncService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ACTIVE_COUNT, safeActive)
                .putExtra(EXTRA_PENDING_COUNT, safePending)
            runCatching {
                appCtx.startForegroundService(intent)
            }.onFailure { err ->
                AppLogManager.log("live_sync", "startForegroundService failed: ${err.javaClass.simpleName}: ${err.message}")
            }
        }
        pendingStartRunnable = task
        // Debounce transient ON_STOP -> ON_START bounces (screenshots, notification shade, switcher ~400-800ms)
        // so startForegroundService() is never emitted during brief foreground transitions.
        mainHandler.postDelayed(task, 1_500L)
    }

    fun stop(context: Context) {
        pendingStartRunnable?.let {
            mainHandler.removeCallbacks(it)
            pendingStartRunnable = null
        }
        // Never call stopService() while an in-flight startForegroundService() has not yet called startForeground():
        // doing so causes Android 12+ ActivityManagerService to throw ForegroundServiceDidNotStartInTimeException.
        if (!serviceForegroundReady.get()) {
            stopPendingBeforeReady.set(true)
            return
        }
        val appCtx = context.applicationContext
        runCatching {
            appCtx.stopService(Intent(appCtx, PocketLiveSyncService::class.java))
        }
    }
}

class PocketLiveSyncService : Service() {
    private val running = AtomicBoolean(false)
    private val foregroundPromoted = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lastRenderedStatusKey: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Satisfy Android 12-15 startForegroundService() contract immediately inside onCreate()
        // so an early stop request can never trigger ForegroundServiceDidNotStartInTimeException.
        if (promoteToForeground(1, 0, LiveSyncPolicy.Mode.ACTIVE)) {
            foregroundPromoted.set(true)
            PocketLiveSync.serviceForegroundReady.set(true)
        }
        if (PocketLiveSync.stopPendingBeforeReady.getAndSet(false) || TaskNotifications.appInForeground) {
            shutdownService()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PocketLiveSync.ACTION_STOP) {
            if (!foregroundPromoted.get()) {
                if (promoteToForeground(0, 0, LiveSyncPolicy.Mode.IDLE_GRACE)) {
                    foregroundPromoted.set(true)
                    PocketLiveSync.serviceForegroundReady.set(true)
                }
            }
            AppLogManager.log("live_sync", "stopped_by_user_action")
            shutdownService()
            return START_NOT_STICKY
        }
        val initActive = intent?.getIntExtra(PocketLiveSync.EXTRA_ACTIVE_COUNT, 1) ?: 1
        val initPending = intent?.getIntExtra(PocketLiveSync.EXTRA_PENDING_COUNT, 0) ?: 0
        val promoted = promoteToForeground(initActive, initPending, LiveSyncPolicy.Mode.ACTIVE)
        if (!promoted) {
            stopSelf()
            return START_NOT_STICKY
        }
        foregroundPromoted.set(true)
        PocketLiveSync.serviceForegroundReady.set(true)
        if (PocketLiveSync.stopPendingBeforeReady.getAndSet(false) || TaskNotifications.appInForeground) {
            shutdownService()
            return START_NOT_STICKY
        }
        if (running.compareAndSet(false, true)) {
            startSyncLoop(initActive, initPending)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogManager.log("live_sync", "system_timeout fgsType=$fgsType — falling back to JobScheduler")
        runCatching {
            PocketStore(applicationContext).use { store ->
                TaskNotifications.reconcileJob(applicationContext, store)
            }
        }
        shutdownService()
    }

    override fun onDestroy() {
        running.set(false)
        PocketLiveSync.serviceForegroundReady.set(false)
        PocketLiveSync.stopPendingBeforeReady.set(false)
        workerThread?.interrupt()
        workerThread = null
        super.onDestroy()
    }

    private fun shutdownService() {
        running.set(false)
        PocketLiveSync.serviceForegroundReady.set(false)
        workerThread?.interrupt()
        workerThread = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(STATUS_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            STATUS_CHANNEL_ID,
            localizedString(R.string.live_sync_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = localizedString(R.string.live_sync_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ): Notification {
        ensureChannel()
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, PocketLiveSyncService::class.java)
            .setAction(PocketLiveSync.ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when {
            mode == LiveSyncPolicy.Mode.IDLE_GRACE -> localizedString(R.string.live_sync_notif_title_idle)
            pendingCount > 0 && activeCount > 0 -> localizedString(R.string.live_sync_notif_title_both, activeCount, pendingCount)
            pendingCount > 0 -> localizedString(R.string.live_sync_notif_title_pending, pendingCount)
            activeCount > 0 -> localizedString(R.string.live_sync_notif_title_active, activeCount)
            else -> localizedString(R.string.live_sync_notif_title_generic)
        }
        val text = localizedString(
            if (mode == LiveSyncPolicy.Mode.IDLE_GRACE) R.string.live_sync_notif_text_idle
            else R.string.live_sync_notif_text_active
        )
        val stopAction = Notification.Action.Builder(
            null,
            localizedString(R.string.live_sync_notif_action_stop),
            stopPi
        ).build()

        val builder = Notification.Builder(this, STATUS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_agentpocket)
            .setColor(TaskNotifications.BRAND_NOTIFICATION_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openPi)
            .addAction(stopAction)
        TaskNotifications.brandLargeIcon(this)?.let { builder.setLargeIcon(it) }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
        }
        return builder.build()
    }

    private fun promoteToForeground(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ): Boolean {
        return runCatching {
            val notif = buildNotification(activeCount, pendingCount, mode)
            lastRenderedStatusKey = "$mode:$activeCount:$pendingCount"
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(STATUS_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(STATUS_NOTIF_ID, notif)
            }
            true
        }.onFailure { err ->
            AppLogManager.log("live_sync", "startForeground failed: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrDefault(false)
    }

    private fun updateNotificationIfChanged(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ) {
        val key = "$mode:$activeCount:$pendingCount"
        if (key == lastRenderedStatusKey) return
        lastRenderedStatusKey = key
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(STATUS_NOTIF_ID, buildNotification(activeCount, pendingCount, mode))
        }
    }

    private fun startSyncLoop(initActive: Int, initPending: Int) {
        val thread = Thread(
            {
                var loopState = LiveSyncPolicy.LoopState(
                    lastActiveCount = initActive,
                    lastPendingCount = initPending
                )
                data class CachedPendingEndpoint(
                    val endpoint: PendingEndpoint,
                    val physicalNetGen: Long,
                    val activeRouteKey: String,
                )
                val pendingEndpoints = mutableMapOf<String, CachedPendingEndpoint>()
                val lastSecondaryPollMs = mutableMapOf<String, Long>()
                val registry = PairedHostRegistry(applicationContext)
                PocketHttp.initNetworkTracker(applicationContext)
                val pm = getSystemService(PowerManager::class.java)
                val wakeLock = runCatching {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentPocket:LiveSyncTick")?.apply {
                        setReferenceCounted(false)
                    }
                }.getOrNull()

                AppLogManager.log("live_sync", "loop_started initActive=$initActive initPending=$initPending")
                try {
                    PocketStore(applicationContext).use { activeStore ->
                        val activePendingNotif = PendingNotifications(applicationContext, activeStore)
                        while (running.get() && !Thread.currentThread().isInterrupted) {
                            if (TaskNotifications.appInForeground || !PocketLiveSync.enabled(activeStore)) {
                                break
                            }
                            runCatching { wakeLock?.acquire(15_000L) }
                            val tickDecision = try {
                                val hostIdx = registry.index()
                                val watchedHosts = hostIdx.watchedHosts(activeStore.hostId)
                                var totalActive = 0
                                var totalPending = 0
                                var anySuccess = false

                                val primaryIntervalMs = PocketLiveSync.primaryIntervalSec(activeStore) * 1_000L
                                val secondaryIntervalMs = PocketLiveSync.secondaryIntervalSec(activeStore) * 1_000L
                                for (entry in watchedHosts) {
                                    if (!running.get() || TaskNotifications.appInForeground) break
                                    val isPrimary = entry.hostId == activeStore.hostId
                                    val pollHost: (PocketStore, PendingNotifications) -> Unit = { hostStore, hostPendingNotif ->
                                        val sessionSummary = TaskNotifications.pollForLiveSync(
                                            context = applicationContext,
                                            store = hostStore,
                                            lastKnownActiveCount = entry.runningCount,
                                            stillActive = { running.get() && !TaskNotifications.appInForeground }
                                        )
                                        // loopState contains the aggregate, never use it as one PC's fallback.
                                        var hostPendingCount = entry.pendingCount
                                        var pendingError = false
                                        if (running.get() && !TaskNotifications.appInForeground) {
                                            runCatching {
                                                val curGen = LocalWifiTracker.snapshot().physicalNetGeneration
                                                val activeEp = PocketHttp.activeEndpoint(applicationContext, hostStore)
                                                val curRouteKey = activeEp?.let {
                                                    "${it.channel}|${it.baseUrl}|${it.bindingRouteIdentity()}"
                                                }.orEmpty()
                                                val cached = pendingEndpoints[entry.hostId]
                                                val ep = if (cached != null &&
                                                    cached.physicalNetGen == curGen &&
                                                    cached.activeRouteKey == curRouteKey
                                                ) {
                                                    cached.endpoint
                                                } else {
                                                    pendingEndpoints.remove(entry.hostId)
                                                    PhonePendingTransport(applicationContext, hostStore).connect().also {
                                                        val boundEp = PocketHttp.activeEndpoint(applicationContext, hostStore)
                                                        val boundKey = boundEp?.let { e ->
                                                            "${e.channel}|${e.baseUrl}|${e.bindingRouteIdentity()}"
                                                        }.orEmpty()
                                                        pendingEndpoints[entry.hostId] = CachedPendingEndpoint(
                                                            endpoint = it,
                                                            physicalNetGen = LocalWifiTracker.snapshot().physicalNetGeneration,
                                                            activeRouteKey = boundKey,
                                                        )
                                                    }
                                                }
                                                val page = ep.page(null)
                                                val cards = page.rows.associateBy { it.interactionId }
                                                hostPendingCount = cards.size
                                                hostPendingNotif.reconcile(
                                                    PendingInteractionsState(
                                                        scopeId = ep.scopeId,
                                                        data = PendingProjection(
                                                            feedId = page.feed,
                                                            seq = page.seq,
                                                            cards = cards
                                                        ),
                                                        access = ep.access,
                                                        ready = true
                                                    )
                                                )
                                            }.onFailure {
                                                pendingEndpoints.remove(entry.hostId)
                                                pendingError = true
                                            }
                                        }
                                        val hostOk = !sessionSummary.networkError || !pendingError
                                        if (hostOk && !entry.online && watchedHosts.size > 1) {
                                            DeviceSendClient(applicationContext).recoverAll()
                                        }
                                        if (hostOk) anySuccess = true
                                        totalActive += sessionSummary.activeSessions.coerceAtLeast(0)
                                        totalPending += hostPendingCount.coerceAtLeast(0)
                                        registry.observeSummary(
                                            id = entry.hostId,
                                            online = hostOk,
                                            rttMs = sessionSummary.rttMs,
                                            runningCount = sessionSummary.activeSessions,
                                            pendingCount = hostPendingCount
                                        )
                                    }
                                    if (isPrimary) {
                                        pollHost(activeStore, activePendingNotif)
                                    } else {
                                        val nowTick = System.currentTimeMillis()
                                        val prevPoll = lastSecondaryPollMs[entry.hostId] ?: 0L
                                        if (nowTick - prevPoll >= secondaryIntervalMs) {
                                            lastSecondaryPollMs[entry.hostId] = nowTick
                                            runCatching {
                                                PocketStore(applicationContext, entry.hostId).use { secStore ->
                                                    pollHost(secStore, PendingNotifications(applicationContext, secStore))
                                                }
                                            }
                                        } else {
                                            // Keep cached secondary host counts between relaxed checks.
                                            if (entry.online) anySuccess = true
                                            totalActive += entry.runningCount.coerceAtLeast(0)
                                            totalPending += entry.pendingCount.coerceAtLeast(0)
                                        }
                                    }
                                }
                                val netErr = !anySuccess
                                LiveSyncPolicy.evaluateTick(
                                    state = loopState,
                                    activeCount = totalActive,
                                    pendingCount = totalPending,
                                    nowMs = System.currentTimeMillis(),
                                    networkError = netErr,
                                    activePollIntervalMs = primaryIntervalMs,
                                    gracePollIntervalMs = maxOf(primaryIntervalMs, LiveSyncPolicy.GRACE_POLL_INTERVAL_MS)
                                )
                            } finally {
                                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                            }

                            when (tickDecision) {
                                is LiveSyncPolicy.TickDecision.Stop -> {
                                    AppLogManager.log("live_sync", "loop_stop reason=${tickDecision.reason}")
                                    TaskNotifications.reconcileJob(applicationContext, activeStore)
                                    break
                                }
                                is LiveSyncPolicy.TickDecision.Continue -> {
                                    loopState = tickDecision.nextState
                                    updateNotificationIfChanged(
                                        tickDecision.activeCount,
                                        tickDecision.pendingCount,
                                        tickDecision.mode
                                    )
                                    try {
                                        Thread.sleep(tickDecision.nextDelayMs)
                                    } catch (_: InterruptedException) {
                                        break
                                    }
                                }
                            }
                        }
                    }
                } catch (err: Exception) {
                    AppLogManager.log("live_sync", "loop_error: ${err.javaClass.simpleName}: ${err.message}")
                } finally {
                    runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                    shutdownService()
                }
            },
            "PocketLiveSyncWorker"
        )
        thread.isDaemon = true
        workerThread = thread
        thread.start()
    }

    private companion object {
        const val STATUS_CHANNEL_ID = "live_sync_status_v1"
        const val STATUS_NOTIF_ID = 4208
        const val REQ_OPEN = 42081
        const val REQ_STOP = 42082
    }
}
