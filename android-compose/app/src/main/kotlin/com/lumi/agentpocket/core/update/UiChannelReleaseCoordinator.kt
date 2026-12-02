package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single focused collaborator owning:
 * - Active `rel`/`dev` [ReleaseChannel] state (shared across UI fetch, APK check, SSE, and late-response rejection)
 * - Scoped [UiReleaseManager] lifecycle (`gatewayId + trustRoot + channel`)
 * - Offline/missing-`dev` fallback that preserves the currently displayed `rel` UI with a clear notice
 * - Applying, mounting, and rolling back signed UI config snapshots
 */
internal class UiChannelReleaseCoordinator(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit,
    private val hostVersionCodeProvider: () -> Long
) {
    private val uiConfigFetching = AtomicBoolean(false)
    private var releaseManager: UiReleaseManager? = null
    private var releaseManagerGatewayId: String = ""
    private var releaseManagerChannel: ReleaseChannel? = null

    @Volatile
    var currentChannel: ReleaseChannel = ReleaseChannel.REL
        private set

    @Volatile
    private var devAwaitingRemoteFallback: Boolean = false

    @Volatile
    private var devChannelNotice: String = ""

    private val _themeDocument = MutableStateFlow<ThemeDocument?>(null)
    val themeDocument: StateFlow<ThemeDocument?> = _themeDocument.asStateFlow()

    private val themeFiles: ThemeFileCoordinator<ThemeDocument> by lazy {
        ThemeFileCoordinator(
            store = ThemeFileStore(appContext.filesDir, kvStore()),
            scope = scope,
            parser = ThemeDocument::parse,
            fetcher = { _, path, etag, maxBytes ->
                val res = PocketHttp.requestBytesWithEtag(appContext, store, path, etag, maxBytes)
                if (res.notModified) ThemeFetchResponse.NotModified(res.etag)
                else ThemeFetchResponse.Content(res.etag, res.body ?: ByteArray(0))
            },
            onDocumentChanged = { doc -> _themeDocument.value = doc }
        )
    }

    data class InitialUiChannelState(
        val releaseChannel: ReleaseChannel,
        val devChannelNotice: String,
        val uiConfig: UiRemoteConfig,
        val uiRelease: UiReleaseUiState
    )

    data class ChannelSwitchResult(
        val changed: Boolean,
        val keepExistingUi: Boolean,
        val devChannelNotice: String,
        val uiRelease: UiReleaseUiState
    )

    private fun resolveGatewayIdentity(): String = UiReleaseManager.normalizeGatewayIdentity(
        runCatching { PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store)) }.getOrNull()
    )

    private fun resolveTrustRootFingerprint(): String {
        val rootKey = runCatching { UiConfigStore.readEmbeddedRootKey(appContext) }.getOrDefault("")
        return if (rootKey.isBlank()) "no-root" else UiConfigStore.rootKeyFingerprint(rootKey)
    }

    fun markThemeDisplayed(document: ThemeDocument) {
        themeFiles.markDisplayed(document)
    }

    private fun kvStore(): UiReleaseKeyValueStore = object : UiReleaseKeyValueStore {
        override fun getString(key: String, default: String): String = store.get(key, default)
        override fun putString(key: String, value: String) {
            store.put(key, value)
        }
    }

    @Synchronized
    private fun ensureReleaseManager(channel: ReleaseChannel = currentChannel): UiReleaseManager? {
        val gwId = resolveGatewayIdentity()
        val existing = releaseManager
        if (existing != null && releaseManagerGatewayId == gwId && releaseManagerChannel == channel) return existing
        val rootKey = runCatching { UiConfigStore.readEmbeddedRootKey(appContext) }.getOrDefault("")
        if (rootKey.isBlank()) return null
        val mgr = UiReleaseManager(
            store = kvStore(),
            rootPublicKey = rootKey,
            gatewayIdentity = gwId,
            channel = channel.wire
        )
        mgr.load(
            hostAppVersionCode = hostVersionCodeProvider(),
            legacyEnvelopeRaw = if (channel == ReleaseChannel.REL) store.get("cached_ui_config_envelope", "") else "",
            legacyHighestRev = if (channel == ReleaseChannel.REL) (store.get("highest_ui_config_rev", "0").toLongOrNull() ?: 0L) else 0L
        )
        releaseManager = mgr
        releaseManagerGatewayId = gwId
        releaseManagerChannel = channel
        return mgr
    }

    private fun readRelFallbackConfigIfAny(): UiRemoteConfig? {
        val rootKey = runCatching { UiConfigStore.readEmbeddedRootKey(appContext) }.getOrDefault("")
        if (rootKey.isBlank()) return null
        val relMgr = UiReleaseManager(
            store = kvStore(),
            rootPublicKey = rootKey,
            gatewayIdentity = resolveGatewayIdentity(),
            channel = ReleaseChannel.REL.wire
        )
        val relState = relMgr.load(
            hostAppVersionCode = hostVersionCodeProvider(),
            legacyEnvelopeRaw = store.get("cached_ui_config_envelope", ""),
            legacyHighestRev = store.get("highest_ui_config_rev", "0").toLongOrNull() ?: 0L
        )
        return relState.activeConfig.takeUnless { it.isBuiltin }
    }

    private fun isEmptyUnprimedDevState(uiState: UiReleaseUiState): Boolean =
        uiState.activeConfig.isBuiltin &&
            uiState.highestReceivedRevision == 0L &&
            uiState.selectionMode == UiSelectionMode.FOLLOW_STABLE

    @Synchronized
    fun loadInitialState(): InitialUiChannelState {
        currentChannel = ReleaseChannel.load(store)
        val uiRelState = ensureReleaseManager(currentChannel)?.load(
            hostAppVersionCode = hostVersionCodeProvider(),
            legacyEnvelopeRaw = if (currentChannel == ReleaseChannel.REL) store.get("cached_ui_config_envelope", "") else "",
            legacyHighestRev = if (currentChannel == ReleaseChannel.REL) (store.get("highest_ui_config_rev", "0").toLongOrNull() ?: 0L) else 0L
        ) ?: UiReleaseUiState()

        val initialConfig = if (currentChannel == ReleaseChannel.DEV && isEmptyUnprimedDevState(uiRelState)) {
            devAwaitingRemoteFallback = true
            devChannelNotice = "当前为 dev 频道，本地暂无 dev 快照；暂保留现有界面，联网后自动加载"
            readRelFallbackConfigIfAny() ?: uiRelState.activeConfig
        } else {
            devAwaitingRemoteFallback = false
            devChannelNotice = ""
            uiRelState.activeConfig
        }

        val initialTheme = themeFiles.resolveInitial(
            gatewayIdentity = resolveGatewayIdentity(),
            trustRootFingerprint = resolveTrustRootFingerprint(),
            channel = currentChannel,
            config = initialConfig
        )
        _themeDocument.value = initialTheme

        AppLogManager.log(
            "ui_release",
            "boot channel=${currentChannel.wire} mode=${uiRelState.selectionMode.wireValue} rev=${uiRelState.activeConfig.revision} " +
                "uiVersion=${uiRelState.activeConfig.uiVersion} order=${uiRelState.activeConfig.homeSectionOrder.joinToString(",") { it.wireId }} " +
                "theme=${initialTheme?.id ?: "none"}"
        )

        return InitialUiChannelState(
            releaseChannel = currentChannel,
            devChannelNotice = devChannelNotice,
            uiConfig = initialConfig,
            uiRelease = uiRelState
        )
    }

    private fun clearDevNoticeForMainline() {
        devAwaitingRemoteFallback = false
        devChannelNotice = ""
        state.update { cur ->
            if (cur.releaseChannel == ReleaseChannel.REL && cur.devChannelNotice.isNotEmpty()) {
                cur.copy(devChannelNotice = "")
            } else {
                cur
            }
        }
    }

    @Synchronized
    fun switchChannel(target: ReleaseChannel): ChannelSwitchResult {
        if (target == currentChannel) {
            if (currentChannel == ReleaseChannel.REL) {
                clearDevNoticeForMainline()
            }
            return ChannelSwitchResult(
                changed = false,
                keepExistingUi = false,
                devChannelNotice = if (currentChannel == ReleaseChannel.REL) "" else devChannelNotice,
                uiRelease = state.value.uiRelease
            )
        }
        store.put(ReleaseChannel.STORE_KEY, target.wire)
        currentChannel = target
        releaseManager = null
        releaseManagerChannel = null

        val targetUiState = ensureReleaseManager(target)?.snapshotState() ?: UiReleaseUiState()
        val keepExistingUi = target == ReleaseChannel.DEV && isEmptyUnprimedDevState(targetUiState)

        if (keepExistingUi) {
            devAwaitingRemoteFallback = true
            devChannelNotice = "已切到 dev 频道，正在拉取 dev 快照；离线或暂缺时保留现有界面"
        } else {
            devAwaitingRemoteFallback = false
            devChannelNotice = ""
        }

        val switchedTheme = themeFiles.onChannelSwitched(
            gatewayIdentity = resolveGatewayIdentity(),
            trustRootFingerprint = resolveTrustRootFingerprint(),
            channel = target,
            config = targetUiState.activeConfig,
            keepExistingUi = keepExistingUi
        )

        AppLogManager.log(
            "ui_release",
            "channel_switch channel=${target.wire} keepExisting=$keepExistingUi mode=${targetUiState.selectionMode.wireValue} " +
                "rev=${targetUiState.activeConfig.revision} uiVersion=${targetUiState.activeConfig.uiVersion} " +
                "theme=${switchedTheme?.id ?: "none"}"
        )
        return ChannelSwitchResult(
            changed = true,
            keepExistingUi = keepExistingUi,
            devChannelNotice = devChannelNotice,
            uiRelease = targetUiState
        )
    }

    fun fetchUiConfig(source: String = "home_check", forceIgnoreEtag: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            fetchUiConfigBlocking(source = source, forceIgnoreEtag = forceIgnoreEtag)
        }
    }

    /**
     * Single-flight conditional GET `/api/app/ui-config` (with `?channel=dev` on dev) returning `true`
     * when an applied or channel-target change was observed (so foreground Home backoff can reset cleanly).
     */
    suspend fun fetchUiConfigBlocking(source: String = "home_check", forceIgnoreEtag: Boolean = false): Boolean {
        if (!uiConfigFetching.compareAndSet(false, true)) return false
        val requestedChannel = currentChannel
        return try {
            withContext(Dispatchers.IO) {
                val mgr = ensureReleaseManager(requestedChannel) ?: return@withContext false
                val etag = if (forceIgnoreEtag) "" else mgr.currentEtag()
                val t0 = android.os.SystemClock.elapsedRealtime()
                val res = PocketHttp.requestWithEtag(appContext, store, ReleaseChannel.uiConfigPath(requestedChannel), etag)
                if (currentChannel != requestedChannel) return@withContext false
                val latencyMs = (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                val bodyBytes = if (res.notModified) 0L else res.body?.toString()?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L
                mgr.recordHomeCheckMetric(
                    notModified = res.notModified,
                    bodyBytes = bodyBytes,
                    latencyMs = latencyMs
                )
                AppLogManager.log(
                    "ui_release",
                    "home_check channel=${requestedChannel.wire} source=$source status=${if (res.notModified) 304 else 200} bytes=$bodyBytes latencyMs=$latencyMs " +
                        "totalReq=${mgr.snapshotState().syncMetrics.homeCheckRequests}"
                )
                if (!res.notModified) {
                    if (res.etag.isNotBlank()) mgr.saveEtag(res.etag)
                    val prevRev = state.value.uiRelease.highestReceivedRevision
                    applyIncomingUiConfig(res.body, source = source)
                    state.value.uiRelease.highestReceivedRevision != prevRev
                } else {
                    publishUiReleaseState(mgr.snapshotState())
                    false
                }
            }
        } catch (ae: PocketHttp.ApiError) {
            if (currentChannel == requestedChannel && requestedChannel == ReleaseChannel.DEV && devAwaitingRemoteFallback) {
                val notice = if (ae.status == 404 || ae.code == "UI_CONFIG_NOT_FOUND") {
                    "当前网关尚未发布 dev 界面快照，暂保留现有界面"
                } else {
                    "dev 频道拉取失败（${ae.message ?: "HTTP ${ae.status}"}），暂保留现有界面"
                }
                devChannelNotice = notice
                state.update { if (it.releaseChannel == ReleaseChannel.DEV) it.copy(devChannelNotice = notice) else it }
            } else if (currentChannel == ReleaseChannel.REL) {
                clearDevNoticeForMainline()
            }
            false
        } catch (_: Exception) {
            if (currentChannel == requestedChannel && requestedChannel == ReleaseChannel.DEV && devAwaitingRemoteFallback) {
                val notice = "当前离线，本地暂无 dev 快照，暂保留现有界面；联网后自动更新"
                devChannelNotice = notice
                state.update { if (it.releaseChannel == ReleaseChannel.DEV) it.copy(devChannelNotice = notice) else it }
            } else if (currentChannel == ReleaseChannel.REL) {
                clearDevNoticeForMainline()
            }
            false
        } finally {
            uiConfigFetching.set(false)
        }
    }

    @Synchronized
    fun applyIncomingUiConfig(envelope: JSONObject?, source: String = "remote") {
        if (envelope == null) return
        val activeChannel = currentChannel
        val mgr = ensureReleaseManager(activeChannel) ?: return
        if (source == "chat_sse" || source == "sse") {
            val bytes = envelope.toString().toByteArray(Charsets.UTF_8).size.toLong()
            mgr.recordChatSseMetric(bodyBytes = bytes, latencyMs = 0L)
            AppLogManager.log(
                "ui_release",
                "chat_sse channel=${activeChannel.wire} bytes=$bytes totalEvents=${mgr.snapshotState().syncMetrics.chatSseEvents}"
            )
        }
        val decision = mgr.onIncomingEnvelope(
            envelope = envelope,
            source = source,
            hostAppVersionCode = hostVersionCodeProvider()
        )
        val nextRelease = when (decision) {
            is UiReleaseDecision.Applied -> {
                if (!decision.state.activeConfig.isBuiltin) {
                    devAwaitingRemoteFallback = false
                    devChannelNotice = ""
                }
                if (decision.changed) {
                    AppLogManager.log(
                        "ui_release",
                        "applied channel=${activeChannel.wire} source=$source rev=${decision.state.activeConfig.revision} " +
                            "uiVersion=${decision.state.activeConfig.uiVersion} " +
                            "sha=${decision.state.activeConfig.contentSha256.take(12)} " +
                            "order=${decision.state.activeConfig.homeSectionOrder.joinToString(",") { it.wireId }}"
                    )
                }
                decision.state
            }
            is UiReleaseDecision.Conflict -> {
                AppLogManager.log("ui_release", "conflict channel=${activeChannel.wire} source=$source reason=${decision.reason}")
                decision.state
            }
            is UiReleaseDecision.Ignored -> {
                if (activeChannel == ReleaseChannel.DEV && devAwaitingRemoteFallback &&
                    decision.code in setOf("INCOMPATIBLE_APP_VERSION", "UNSUPPORTED_LAYOUT_SCHEMA", "MISSING_HOST_CAPABILITY", "MISSING_COMPONENT")
                ) {
                    devChannelNotice = "dev 频道快照暂不兼容当前宿主：${decision.reason}，暂保留现有界面"
                }
                if (decision.code != "STALE_REVISION" && decision.code != "LOCAL_SELECTION_PRESERVED") {
                    AppLogManager.log("ui_release", "ignored channel=${activeChannel.wire} source=$source code=${decision.code} reason=${decision.reason}")
                }
                decision.state
            }
        }
        publishUiReleaseState(nextRelease)
    }

    @Synchronized
    fun beginMountAttempt(config: UiRemoteConfig, targetPage: String) {
        ensureReleaseManager(currentChannel)?.beginMountAttempt(config, targetPage)
    }

    @Synchronized
    fun cancelMountAttempt(config: UiRemoteConfig? = null) {
        ensureReleaseManager(currentChannel)?.cancelMountAttempt(config)
    }

    @Synchronized
    fun markDisplayed(config: UiRemoteConfig, targetPage: String = "home") {
        val mgr = ensureReleaseManager(currentChannel) ?: return
        val next = mgr.markDisplayed(config, targetPage = targetPage)
        if (next != state.value.uiRelease) {
            AppLogManager.log(
                "ui_release",
                "displayed channel=${currentChannel.wire} page=$targetPage rev=${config.revision} uiVersion=${config.uiVersion} " +
                    "order=${config.homeSectionOrder.joinToString(",") { it.wireId }}"
            )
            publishUiReleaseState(next)
        }
    }

    @Synchronized
    fun markMountFailed(config: UiRemoteConfig, reason: String) {
        val mgr = ensureReleaseManager(currentChannel) ?: return
        val next = mgr.markMountFailed(config, reason, hostVersionCodeProvider())
        AppLogManager.log("ui_release", "mount_failed channel=${currentChannel.wire} rev=${config.revision} uiVersion=${config.uiVersion} reason=$reason")
        publishUiReleaseState(next)
    }

    @Synchronized
    fun restorePreviousUiVersion() {
        val mgr = ensureReleaseManager(currentChannel) ?: return
        devAwaitingRemoteFallback = false
        devChannelNotice = ""
        val next = mgr.restorePreviousGood(hostVersionCodeProvider())
        AppLogManager.log(
            "ui_release",
            "local_restore_previous channel=${currentChannel.wire} mode=${next.selectionMode.wireValue} rev=${next.activeConfig.revision} " +
                "uiVersion=${next.activeConfig.uiVersion} order=${next.activeConfig.homeSectionOrder.joinToString(",") { it.wireId }}"
        )
        publishUiReleaseState(next)
        showToast(
            if (next.activeConfig.isBuiltin) "已离线恢复 APK 内置界面"
            else "已离线恢复上一版：${next.activeTitle}"
        )
    }

    @Synchronized
    fun restoreBuiltinUiVersion() {
        val mgr = ensureReleaseManager(currentChannel) ?: return
        devAwaitingRemoteFallback = false
        devChannelNotice = ""
        val next = mgr.restoreBuiltin()
        AppLogManager.log("ui_release", "local_restore_builtin channel=${currentChannel.wire} mode=${next.selectionMode.wireValue}")
        publishUiReleaseState(next)
        showToast("已恢复 APK 内置界面，重连前保持本机选择")
    }

    @Synchronized
    fun followCurrentChannelUiVersion() {
        val mgr = ensureReleaseManager(currentChannel) ?: return
        mgr.clearEtag()
        val (next, shouldFetch) = mgr.followStable(hostVersionCodeProvider())
        if (currentChannel == ReleaseChannel.REL || !next.activeConfig.isBuiltin) {
            devAwaitingRemoteFallback = false
            devChannelNotice = ""
        }
        AppLogManager.log(
            "ui_release",
            "follow_channel channel=${currentChannel.wire} rev=${next.activeConfig.revision} uiVersion=${next.activeConfig.uiVersion}"
        )
        publishUiReleaseState(next)
        showToast(
            if (currentChannel == ReleaseChannel.REL) "已切回跟随主线外观"
            else "已切回跟随 ${currentChannel.displayLabel} 频道"
        )
        if (shouldFetch) fetchUiConfig(source = "follow_stable", forceIgnoreEtag = true)
    }

    private fun publishUiReleaseState(next: UiReleaseUiState) {
        if (currentChannel == ReleaseChannel.REL) {
            devAwaitingRemoteFallback = false
            devChannelNotice = ""
        }
        val preserveExisting = currentChannel == ReleaseChannel.DEV && devAwaitingRemoteFallback && next.activeConfig.isBuiltin
        val notice = if (currentChannel == ReleaseChannel.DEV) devChannelNotice else ""
        if (!preserveExisting) {
            themeFiles.onUiConfigUpdated(
                gatewayIdentity = resolveGatewayIdentity(),
                trustRootFingerprint = resolveTrustRootFingerprint(),
                channel = currentChannel,
                config = next.activeConfig,
                source = "ui_release"
            )
        }
        state.update { cur ->
            val targetConfig = if (preserveExisting) cur.uiConfig else next.activeConfig
            if (cur.uiConfig == targetConfig && cur.uiRelease == next && cur.devChannelNotice == notice) cur
            else cur.copy(uiConfig = targetConfig, uiRelease = next, devChannelNotice = notice)
        }
    }
}
