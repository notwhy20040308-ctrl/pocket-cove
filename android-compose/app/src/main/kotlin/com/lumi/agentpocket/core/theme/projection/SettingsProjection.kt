package com.lumi.agentpocket

internal class SettingsProjection(
    val appUpdate: AppUpdater.AppUpdateUiState,
    val connMeta: ConnectionProjection,
    val demoTools: Boolean,
    val developerArchitecture: Boolean,
    val fixtureScenario: WorkbenchModels.FixtureScenario,
    val nightMode: Boolean,
    val paperJournal: Boolean,
    val activeSkinId: String = if (paperJournal) "paper_journal" else "liquid_glass",
    val availableSkins: List<NativeSkinMeta> = resolveAvailableSkinMetas(),
    val rttMs: Long,
    val streamPacePreset: StreamingRenderPacer.PacePreset,
    val themePalette: String,
    val uiConfig: UiRemoteConfig,
    val uiRelease: UiReleaseUiState = UiReleaseUiState(activeConfig = uiConfig),
    val releaseChannel: ReleaseChannel = ReleaseChannel.REL,
    val devChannelNotice: String = "",
    val richMediaCacheQuotaMb: Int = RichMediaCacheQuota.DEFAULT.mb,
    val richMediaCacheUsedBytes: Long = 0L,
    val sessionCacheRetentionDays: Int = SessionCacheRetention.DEFAULT.days,
    val edgeHandleLeft: Boolean = false,
    val offlineDemoMode: Boolean = false,
) {
    private val online = connMeta.online && !connMeta.stale

    val connectionStatus: String
        get() {
            val transport = when (connMeta.via) {
                "relay" -> "云中继"
                "direct_mtls" -> "公网直连"
                "lan" -> "局域网"
                else -> "网关"
            }
            val status = when {
                online -> "在线"
                connMeta.stale -> "离线缓存"
                else -> "未连接"
            }
            return "$transport · $status"
        }

    val versionStatus: String
        get() {
            val available = appUpdate.availableRelease
            return when {
                appUpdate.checking -> "正在检查"
                available != null && !online -> "缓存新版 v${available.versionName}"
                available != null -> "有新版 v${available.versionName}"
                appUpdate.errorMessage.isNotBlank() -> "检查失败"
                appUpdate.currentVersionName.isBlank() -> "读取版本中"
                uiConfig.revision > 0L -> "v${appUpdate.currentVersionName} · 热配 r${uiConfig.revision}"
                else -> "v${appUpdate.currentVersionName}"
            }
        }

    val linkStatus: String
        get() = if (rttMs > 0) "${rttMs} ms" else ""

    val mainlineAppearanceMode: String
        get() = when (uiRelease.selectionMode) {
            UiSelectionMode.FOLLOW_STABLE -> "跟随主线"
            else -> uiRelease.selectionMode.label
        }

    val mainlineAppearanceNotice: String
        get() = when {
            devChannelNotice.isBlank() -> ""
            online -> "等待主线同步"
            uiConfig.isBuiltin -> "联网后同步"
            else -> "正在使用缓存界面"
        }
}
