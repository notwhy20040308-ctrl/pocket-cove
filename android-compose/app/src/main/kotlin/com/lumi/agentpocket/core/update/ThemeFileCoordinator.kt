package com.lumi.agentpocket

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * First-frame render confirmation hook provided at the host top level and invoked by real `project.ideas`
 * rendering surfaces (`ProjectIdeasEdge`, `IdeasPoolTab`) after the first frame commits, promoting the
 * currently active verified [ThemeDocument] to `lastGood` for offline rollback.
 */
internal val LocalThemeDisplayed = staticCompositionLocalOf<(ThemeDocument) -> Unit> { {} }

internal sealed class ThemeFetchResponse {
    data class NotModified(val etag: String) : ThemeFetchResponse()
    data class Content(val etag: String, val rawBytes: ByteArray) : ThemeFetchResponse()
}

/**
 * Coordinates content-addressed `.theme.json` resolution, bounded ETag fetch, raw-byte verification,
 * persistent caching, atomic swap, `(gateway, trustRootFingerprint, channel)` isolation, and
 * display-confirmed `lastGood` rollback.
 */
internal class ThemeFileCoordinator<T : Any>(
    private val store: ThemeFileStore,
    private val scope: CoroutineScope,
    private val parser: (ByteArray) -> T,
    private val fetcher: suspend (channel: ReleaseChannel, path: String, etag: String, maxBytes: Int) -> ThemeFetchResponse,
    private val onDocumentChanged: (T?) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: (String) -> Unit = { msg -> runCatching { AppLogManager.log("theme_file", msg) } }
) {
    private val generation = AtomicLong(0L)
    private var activeFetchJob: Job? = null

    @Volatile
    var currentDocument: T? = null
        private set

    @Volatile
    private var activeChannel: ReleaseChannel? = null

    @Volatile
    private var activeGatewayId: String = ""

    @Volatile
    private var activeTrustRootFingerprint: String = ""

    @Volatile
    private var activeRef: UiThemeFileRef? = null

    @Synchronized
    fun resolveInitial(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        config: UiRemoteConfig
    ): T? {
        generation.incrementAndGet()
        activeFetchJob?.cancel()
        activeFetchJob = null
        activeGatewayId = gatewayIdentity
        activeTrustRootFingerprint = trustRootFingerprint
        activeChannel = channel

        val ref = config.themeFile
        if (ref == null && !config.hasInvalidThemeFile) {
            activeRef = null
            currentDocument = null
            return null
        }

        if (ref != null) {
            val loaded = tryLoadFromDisk(gatewayIdentity, trustRootFingerprint, channel, ref)
            if (loaded != null) {
                activeRef = ref
                currentDocument = loaded
                logger("boot_cache_hit channel=${channel.wire} sha=${ref.sha256.take(12)} bytes=${ref.bytes}")
                return loaded
            }
        }

        val fallback = loadLastGoodFromDisk(gatewayIdentity, trustRootFingerprint, channel)
        if (fallback != null) {
            activeRef = fallback.first
            currentDocument = fallback.second
            logger("boot_fallback_last_good channel=${channel.wire} sha=${fallback.first.sha256.take(12)}")
            return fallback.second
        }

        activeRef = null
        currentDocument = null
        return null
    }

    @Synchronized
    fun onChannelSwitched(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        config: UiRemoteConfig,
        keepExistingUi: Boolean
    ): T? {
        val gen = generation.incrementAndGet()
        activeFetchJob?.cancel()
        activeFetchJob = null

        if (keepExistingUi) {
            logger("channel_switch_keep_existing target=${channel.wire}")
            return currentDocument
        }

        activeGatewayId = gatewayIdentity
        activeTrustRootFingerprint = trustRootFingerprint
        activeChannel = channel
        val ref = config.themeFile
        if (ref == null && !config.hasInvalidThemeFile) {
            activeRef = null
            currentDocument = null
            onDocumentChanged(null)
            logger("channel_switch_clear target=${channel.wire}")
            return null
        }

        if (ref != null) {
            val cached = tryLoadFromDisk(gatewayIdentity, trustRootFingerprint, channel, ref)
            if (cached != null) {
                activeRef = ref
                currentDocument = cached
                onDocumentChanged(cached)
                logger("channel_switch_cache_hit target=${channel.wire} sha=${ref.sha256.take(12)}")
                return cached
            }
            val fallback = loadLastGoodFromDisk(gatewayIdentity, trustRootFingerprint, channel)
            activeRef = fallback?.first
            currentDocument = fallback?.second
            onDocumentChanged(currentDocument)
            launchFetchLocked(gen, gatewayIdentity, trustRootFingerprint, channel, ref)
            return currentDocument
        }

        val fallback = loadLastGoodFromDisk(gatewayIdentity, trustRootFingerprint, channel)
        activeRef = fallback?.first
        currentDocument = fallback?.second
        onDocumentChanged(currentDocument)
        logger("channel_switch_invalid_ref_fallback target=${channel.wire} hasFallback=${fallback != null}")
        return currentDocument
    }

    @Synchronized
    fun onUiConfigUpdated(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        config: UiRemoteConfig,
        source: String = "ui_config"
    ) {
        val sameScope = activeChannel == channel &&
            activeGatewayId == gatewayIdentity &&
            activeTrustRootFingerprint == trustRootFingerprint
        val ref = config.themeFile

        if (ref == null && !config.hasInvalidThemeFile) {
            generation.incrementAndGet()
            activeFetchJob?.cancel()
            activeFetchJob = null
            activeGatewayId = gatewayIdentity
            activeTrustRootFingerprint = trustRootFingerprint
            activeChannel = channel
            activeRef = null
            store.saveLastGoodRef(gatewayIdentity, trustRootFingerprint, channel, null)
            if (currentDocument != null) {
                currentDocument = null
                onDocumentChanged(null)
                logger("cleared channel=${channel.wire} source=$source")
            }
            return
        }

        if (config.hasInvalidThemeFile || ref == null) {
            logger("invalid_theme_ref_keep_last_good channel=${channel.wire} source=$source")
            if (!sameScope) {
                activeGatewayId = gatewayIdentity
                activeTrustRootFingerprint = trustRootFingerprint
                activeChannel = channel
                val fallback = loadLastGoodFromDisk(gatewayIdentity, trustRootFingerprint, channel)
                activeRef = fallback?.first
                currentDocument = fallback?.second
                onDocumentChanged(currentDocument)
            }
            return
        }

        if (sameScope && activeRef?.sha256 == ref.sha256 && currentDocument != null) {
            return
        }

        val gen = generation.incrementAndGet()
        activeFetchJob?.cancel()
        activeFetchJob = null
        activeGatewayId = gatewayIdentity
        activeTrustRootFingerprint = trustRootFingerprint
        activeChannel = channel

        val cached = tryLoadFromDisk(gatewayIdentity, trustRootFingerprint, channel, ref)
        if (cached != null) {
            activeRef = ref
            currentDocument = cached
            onDocumentChanged(cached)
            logger("applied_from_cache channel=${channel.wire} source=$source sha=${ref.sha256.take(12)} bytes=${ref.bytes}")
            return
        }

        if (!sameScope) {
            val fallback = loadLastGoodFromDisk(gatewayIdentity, trustRootFingerprint, channel)
            activeRef = fallback?.first
            currentDocument = fallback?.second
            onDocumentChanged(currentDocument)
        }
        launchFetchLocked(gen, gatewayIdentity, trustRootFingerprint, channel, ref)
    }

    /**
     * Marks [document] as actually rendered on a real `project.ideas` surface (first frame committed).
     * Only the currently active document for the active `(gateway, trustRootFingerprint, channel)` scope
     * whose verified bytes remain intact on disk can be promoted to `lastGood`.
     */
    @Synchronized
    fun markDisplayed(document: T): Boolean {
        val channel = activeChannel ?: return false
        val ref = activeRef ?: return false
        val current = currentDocument ?: return false
        if (current !== document && current != document) return false
        if (store.readVerifiedBytes(activeGatewayId, activeTrustRootFingerprint, channel, ref) == null) {
            return false
        }
        val existingLastGood = store.readLastGoodRef(activeGatewayId, activeTrustRootFingerprint, channel)
        if (existingLastGood != ref) {
            store.saveLastGoodRef(activeGatewayId, activeTrustRootFingerprint, channel, ref)
            logger("confirmed_displayed_last_good channel=${channel.wire} sha=${ref.sha256.take(12)}")
        }
        return true
    }

    private fun launchFetchLocked(
        gen: Long,
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef
    ) {
        val job = scope.launch(ioDispatcher) {
            fetchAndCommit(gen, gatewayIdentity, trustRootFingerprint, channel, ref)
        }
        activeFetchJob = job
    }

    internal suspend fun awaitCurrentFetchForTest() {
        val job = synchronized(this) { activeFetchJob }
        job?.join()
    }

    private suspend fun fetchAndCommit(
        gen: Long,
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef
    ) {
        val path = ReleaseChannel.themeFilePath(ref.sha256, channel)
        val initialEtag = store.readEtag(gatewayIdentity, trustRootFingerprint, channel, ref.sha256)
        try {
            var response = fetcher(channel, path, initialEtag, UiThemeFileRef.MAX_BYTES)
            if (generation.get() != gen) return

            val rawBytes: ByteArray
            val effectiveEtag: String
            when (response) {
                is ThemeFetchResponse.NotModified -> {
                    val cached = store.readVerifiedBytes(gatewayIdentity, trustRootFingerprint, channel, ref)
                    if (cached != null) {
                        rawBytes = cached
                        effectiveEtag = response.etag.ifBlank { initialEtag }
                    } else {
                        response = fetcher(channel, path, "", UiThemeFileRef.MAX_BYTES)
                        if (generation.get() != gen) return
                        val retryContent = response as? ThemeFetchResponse.Content ?: run {
                            logger("fetch_304_missing_cache channel=${channel.wire} sha=${ref.sha256.take(12)}")
                            return
                        }
                        rawBytes = retryContent.rawBytes
                        effectiveEtag = retryContent.etag
                    }
                }
                is ThemeFetchResponse.Content -> {
                    rawBytes = response.rawBytes
                    effectiveEtag = response.etag
                }
            }

            if (!ThemeFileStore.verifyRawBytes(rawBytes, ref)) {
                val actualSha = runCatching { UiConfigStore.sha256Hex(rawBytes).take(12) }.getOrDefault("err")
                logger(
                    "verify_failed_keep_last_good channel=${channel.wire} expectedSha=${ref.sha256.take(12)} " +
                        "actualSha=$actualSha expectedBytes=${ref.bytes} actualBytes=${rawBytes.size}"
                )
                return
            }

            val parsed = try {
                parser(rawBytes)
            } catch (err: Throwable) {
                logger("parse_failed_keep_last_good channel=${channel.wire} sha=${ref.sha256.take(12)} err=${err.message}")
                return
            }

            if (generation.get() != gen) return

            val saved = store.writeVerifiedBytesAtomic(gatewayIdentity, trustRootFingerprint, channel, ref, rawBytes)
            if (!saved) {
                logger("cache_write_failed_keep_last_good channel=${channel.wire} sha=${ref.sha256.take(12)}")
                return
            }
            if (effectiveEtag.isNotBlank()) {
                store.saveEtag(gatewayIdentity, trustRootFingerprint, channel, ref.sha256, effectiveEtag)
            }

            commitIfCurrent(gen, gatewayIdentity, trustRootFingerprint, channel, ref, parsed)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            logger("fetch_failed_keep_last_good channel=${channel.wire} sha=${ref.sha256.take(12)} err=${err.message}")
        }
    }

    @Synchronized
    private fun commitIfCurrent(
        gen: Long,
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef,
        parsed: T
    ) {
        if (generation.get() != gen ||
            activeChannel != channel ||
            activeGatewayId != gatewayIdentity ||
            activeTrustRootFingerprint != trustRootFingerprint
        ) return
        activeRef = ref
        currentDocument = parsed
        onDocumentChanged(parsed)
        logger("applied_atomic_pending_display channel=${channel.wire} sha=${ref.sha256.take(12)} bytes=${ref.bytes}")
    }

    private fun tryLoadFromDisk(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef
    ): T? {
        val bytes = store.readVerifiedBytes(gatewayIdentity, trustRootFingerprint, channel, ref) ?: return null
        return runCatching { parser(bytes) }.getOrNull()
    }

    private fun loadLastGoodFromDisk(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel
    ): Pair<UiThemeFileRef, T>? {
        val lastRef = store.readLastGoodRef(gatewayIdentity, trustRootFingerprint, channel) ?: return null
        val doc = tryLoadFromDisk(gatewayIdentity, trustRootFingerprint, channel, lastRef) ?: return null
        return lastRef to doc
    }
}
