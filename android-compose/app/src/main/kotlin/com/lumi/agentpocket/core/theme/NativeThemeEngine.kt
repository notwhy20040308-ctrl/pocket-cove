package com.lumi.agentpocket

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class ThemeSurface {
    Recent, Chat, Process, Settings, SessionMenu, SendMode, Composer,
    MessageDetail, DraftEditor, Attachments, Outline, ModelSettings, RunProgress,
    Subagents, Rename, Empty, Loading, Error
}

internal data class NativeSkinMeta(
    val id: String,
    val title: String,
    val subtitle: String,
    val tagline: String = "",
    val badge: String = ""
)

internal fun normalizeSkinPreference(storedSkinId: String?, legacyChatSkin: String?): String {
    val clean = storedSkinId?.trim().orEmpty()
    if (clean.isNotEmpty()) {
        return when (clean) {
            "paper", "paper_journal" -> "paper_journal"
            "glass", "liquid_glass" -> "liquid_glass"
            else -> clean
        }
    }
    return if (legacyChatSkin?.trim() == "paper") "paper_journal" else "liquid_glass"
}

internal open class NativeSkin(
    val id: String,
    val surfaces: Set<ThemeSurface>,
    pages: NativePages,
    val controls: ChatSurfaces = GlassChatSurfaces,
    val meta: NativeSkinMeta = NativeSkinMeta(id = id, title = id, subtitle = "")
) : NativePages by pages {
    val paper get() = id == "paper_journal"
}

// Liquid Glass uses the glass pages; Paper Journal overrides Directory, ProjectHome, Chat, Process and Settings
// with an independent editorial-stationery page architecture.
private object GlassPages : NativePages
private object JournalPages : NativePages {
    @androidx.compose.runtime.Composable
    override fun ProjectHome(
        state: AgentPocketUiState,
        onToggleNight: () -> Unit,
        onCyclePalette: () -> Unit,
        onToggleList: () -> Unit,
        onPerspectiveChange: (String) -> Unit,
        onPlatformFilterChange: (String) -> Unit,
        onOpenFixtureSheet: () -> Unit,
        onOpenUpdateSheet: () -> Unit,
        onDismissUpdateBanner: (Long) -> Unit,
        onRefresh: () -> Unit,
        onOpenTelemetry: () -> Unit,
        onOpenConnection: () -> Unit,
        onOpenSession: (PocketModels.SessionItem) -> Unit,
        onSaveHeroId: (String) -> Unit,
        onToast: (String) -> Unit,
        sessionsForProject: (TimelineModel.ProjectGroup, String?) -> List<PocketModels.SessionItem>,
        notificationsReady: Boolean,
        onOpenCreateSession: (String) -> Unit,
        onToggleNotifications: () -> Unit,
        bottomNav: (@androidx.compose.runtime.Composable (androidx.compose.ui.Modifier) -> Unit)?
    ) {
        JournalProjectHomeScreen(
            state = state,
            onToggleNight = onToggleNight,
            onCyclePalette = onCyclePalette,
            onToggleList = onToggleList,
            onPerspectiveChange = onPerspectiveChange,
            onPlatformFilterChange = onPlatformFilterChange,
            onOpenFixtureSheet = onOpenFixtureSheet,
            onOpenUpdateSheet = onOpenUpdateSheet,
            onDismissUpdateBanner = onDismissUpdateBanner,
            onRefresh = onRefresh,
            onOpenTelemetry = onOpenTelemetry,
            onOpenConnection = onOpenConnection,
            onOpenSession = onOpenSession,
            onSaveHeroId = onSaveHeroId,
            onToast = onToast,
            sessionsForProject = sessionsForProject,
            notificationsReady = notificationsReady,
            onOpenCreateSession = onOpenCreateSession,
            onToggleNotifications = onToggleNotifications,
            bottomNav = bottomNav
        )
    }

    @androidx.compose.runtime.Composable
    override fun Directory(
        state: DirectoryProjection,
        notificationsReady: Boolean,
        onSubrouteChanged: (Boolean) -> Unit,
        bottomNav: @androidx.compose.runtime.Composable (androidx.compose.ui.Modifier) -> Unit,
        dispatch: PocketDispatch
    ) {
        JournalDirectoryScreen(
            state = state,
            notificationsReady = notificationsReady,
            onSubrouteChanged = onSubrouteChanged,
            bottomNav = bottomNav,
            onOpenSession = { session -> dispatch(PocketIntent.OpenSession(session.id)) },
            onRefresh = { dispatch(PocketIntent.Refresh) },
            onLoadMoreSessions = { dispatch(PocketIntent.LoadMoreSessions) },
            onSearchSessions = { query -> dispatch(PocketIntent.SearchSessions(query)) },
            onToggleNight = { dispatch(PocketIntent.ToggleNight) },
            onOpenTelemetry = { dispatch(PocketIntent.OpenTelemetry) },
            onOpenSettings = { dispatch(PocketIntent.OpenSettings) },
            onOpenUpdate = { dispatch(PocketIntent.OpenUpdate) },
            onDismissUpdate = { version -> dispatch(PocketIntent.DismissUpdate(version)) },
            onOpenCreateSession = { platform -> dispatch(PocketIntent.OpenCreateSession(platform)) },
            onRequestArchiveSession = { session -> dispatch(PocketIntent.RequestArchiveSession(session.id)) },
            onOpenUsageHeatmap = { agent -> dispatch(PocketIntent.OpenUsageHeatmap(agent)) },
            onOpenProjectHub = { tab -> dispatch(PocketIntent.OpenProjectHub(tab)) },
            onOpenArchitecture = { dispatch(PocketIntent.OpenArchitecture) },
            onToggleNotifications = { dispatch(PocketIntent.ToggleNotifications) },
            onEnterOfflineDemo = { dispatch(PocketIntent.EnterOfflineDemo) },
            onExitOfflineDemo = { dispatch(PocketIntent.ExitOfflineDemo) },
            onResetOfflineDemo = { dispatch(PocketIntent.ResetOfflineDemo) },
            onOpenConnectionSettings = { dispatch(PocketIntent.OpenConnectionSettings) },
            onScanPairingQr = { dispatch(PocketIntent.OpenQrScanner) }
        )
    }

    @androidx.compose.runtime.Composable
    override fun Chat(
        state: ChatProjection,
        resources: ChatResources,
        continuity: ChatContinuity,
        dispatch: PocketDispatch
    ) {
        JournalChatScreen(
            state = state,
            resources = resources,
            continuity = continuity,
            onBack = { dispatch(PocketIntent.Back) },
            onToggleNight = { dispatch(PocketIntent.ToggleNight) },
            onCyclePalette = { dispatch(PocketIntent.CyclePalette) },
            onCycleStreamPace = { dispatch(PocketIntent.CycleStreamPace) },
            onSelectEdgeHandleSide = { left -> dispatch(PocketIntent.SelectEdgeHandleSide(left)) },
            onToggleMapMode = { dispatch(PocketIntent.ToggleMapMode) },
            onToggleLandscape = { dispatch(PocketIntent.ToggleLandscape) },
            onOpenTelemetry = { dispatch(PocketIntent.OpenTelemetry) },
            onOpenSettings = { dispatch(PocketIntent.OpenSettings) },
            onOpenAppUpdate = { dispatch(PocketIntent.OpenAppUpdate) },
            onStop = { dispatch(PocketIntent.Stop) },
            onRename = { title -> dispatch(PocketIntent.Rename(title)) },
            onPickAttachment = { image -> dispatch(PocketIntent.PickAttachment(image)) },
            onRetryAttachment = { id -> dispatch(PocketIntent.RetryAttachment(id)) },
            onRemoveAttachment = { id -> dispatch(PocketIntent.RemoveAttachment(id)) },
            onSelectSendMode = { dispatch(PocketIntent.SelectSendMode(it)) },
            onSessionMenu = { dispatch(PocketIntent.SessionMenu(it)) },
            onDraftEditor = { dispatch(PocketIntent.DraftEditor(it)) },
            onSend = { text, mode -> dispatch(PocketIntent.Send(text, mode)) },
            onUpdateDraft = { text -> dispatch(PocketIntent.UpdateDraft(text)) },
            onClearSteerConflict = { dispatch(PocketIntent.ClearSteerConflict) },
            onRefreshSession = { dispatch(PocketIntent.RefreshSession) },
            onCancelQueuedOp = { id -> dispatch(PocketIntent.CancelQueuedOp(id)) },
            onPromoteQueued = { item -> dispatch(PocketIntent.PromoteQueuedOp(item)) },
            onCancelQueuedOnly = { item -> dispatch(PocketIntent.CancelQueuedOnly(item)) },
            onPauseAndEditLastInput = { opId, fallback, onRestored ->
                dispatch(PocketIntent.PauseAndEditLastInput(opId, fallback, onRestored))
            },
            onSkipPendingOp = { id -> dispatch(PocketIntent.SkipPendingOp(id)) },
            onEditTurnAndResend = { messageId, text -> dispatch(PocketIntent.EditTurnAndResend(messageId, text)) },
            onFetchOutline = { dispatch(PocketIntent.FetchOutline) },
            onJumpToUnloadedAnchor = { id, complete -> dispatch(PocketIntent.JumpToUnloadedAnchor(id, complete)) },
            onFetchModelSettings = { dispatch(PocketIntent.FetchModelSettings) },
            onSaveModelSettings = { model, effort, complete -> dispatch(PocketIntent.SaveModelSettings(model, effort, complete)) },
            onFetchAiStudioConfig = { dispatch(PocketIntent.FetchAiStudioConfig) },
            onPatchAiStudioConfig = { before, after, onDone -> dispatch(PocketIntent.PatchAiStudioConfig(before, after, onDone)) },
            onPerformAiStudioTurnAction = { action, turnIndex, text, onDone ->
                dispatch(PocketIntent.PerformAiStudioTurnAction(action, turnIndex, text, onDone))
            },
            onSaveXmlTagRules = { rules -> dispatch(PocketIntent.SaveXmlTagRules(rules)) },
            onResetXmlTagRules = { dispatch(PocketIntent.ResetXmlTagRules) },
            onRefreshStatus = { dispatch(PocketIntent.RefreshStatus) },
            onFetchSessionTelemetry = { scope, force -> dispatch(PocketIntent.FetchSessionTelemetry(scope, force)) },
            onLoadMoreTelemetrySteps = { dispatch(PocketIntent.LoadMoreTelemetrySteps) },
            onSelectFixtureScenario = { scenario -> dispatch(PocketIntent.SelectFixtureScenario(scenario)) },
            onLoadOlder = { dispatch(PocketIntent.LoadOlder) },
            onSearchSessionMessages = { query, force -> dispatch(PocketIntent.SearchSessionMessages(query, force)) },
            onPollReceipt = { id -> dispatch(PocketIntent.PollReceipt(id)) },
            onOpenProcess = { id -> dispatch(PocketIntent.OpenProcess(id)) },
            onOpenSubagentSession = { session -> dispatch(PocketIntent.OpenSubagentSession(session.id)) },
            onToast = { message -> dispatch(PocketIntent.Toast(message)) }
        )
    }

    @androidx.compose.runtime.Composable
    override fun Process(state: TurnProcessProjection, dispatch: PocketDispatch) {
        PaperTurnProcessPage(
            state = state,
            onToast = { message -> dispatch(PocketIntent.Toast(message)) },
            onClose = { dispatch(PocketIntent.CloseProcess) }
        )
    }

    @androidx.compose.runtime.Composable
    override fun Settings(
        state: SettingsProjection,
        taskNotifications: Boolean,
        systemAllowsNotifications: Boolean,
        scrollState: androidx.compose.foundation.ScrollState,
        onDiagnostics: () -> Unit,
        dispatch: PocketDispatch
    ) {
        PaperSettingsPage(
            state = state,
            taskNotifications = taskNotifications,
            systemAllowsNotifications = systemAllowsNotifications,
            onTaskNotifications = { enabled -> dispatch(PocketIntent.TaskNotifications(enabled)) },
            onSystemNotifications = { dispatch(PocketIntent.SystemNotifications) },
            onTestNotification = { dispatch(PocketIntent.TestNotification) },
            onConnection = { dispatch(PocketIntent.Connection) },
            onScanPairingQr = { dispatch(PocketIntent.OpenQrScanner) },
            onUpdates = { dispatch(PocketIntent.Updates) },
            onNight = { dispatch(PocketIntent.Night) },
            onPalette = { dispatch(PocketIntent.Palette) },
            onSelectTheme = { night, palette -> dispatch(PocketIntent.SelectTheme(night, palette)) },
            onSelectSkin = { skinId -> dispatch(PocketIntent.SelectSkin(skinId)) },
            onPaperJournal = { enabled -> dispatch(PocketIntent.PaperJournal(enabled)) },
            onSelectStreamPace = { pace -> dispatch(PocketIntent.SelectStreamPace(pace)) },
            onSelectEdgeHandleSide = { left -> dispatch(PocketIntent.SelectEdgeHandleSide(left)) },
            onSelectRichMediaCacheQuota = { mb -> dispatch(PocketIntent.SelectRichMediaCacheQuota(mb)) },
            onSelectSessionCacheRetention = { days -> dispatch(PocketIntent.SelectSessionCacheRetention(days)) },
            onClearRichMediaCache = { dispatch(PocketIntent.ClearRichMediaCache) },
            onRestorePreviousUiVersion = { dispatch(PocketIntent.RestorePreviousUiVersion) },
            onRestoreBuiltinUiVersion = { dispatch(PocketIntent.RestoreBuiltinUiVersion) },
            onFollowStableUiVersion = { dispatch(PocketIntent.FollowStableUiVersion) },
            onSelectReleaseChannel = { channel -> dispatch(PocketIntent.SelectReleaseChannel(channel)) },
            onTelemetry = { dispatch(PocketIntent.Telemetry) },
            onFixtures = { dispatch(PocketIntent.Fixtures) },
            onToggleDeveloperArchitecture = { enabled -> dispatch(PocketIntent.ToggleDeveloperArchitecture(enabled)) },
            onOpenArchitecture = { dispatch(PocketIntent.OpenArchitecture) },
            onAntigravityPermissions = { dispatch(PocketIntent.OpenAntigravityPermissions) },
            onToggleOfflineDemo = {
                dispatch(if (state.offlineDemoMode) PocketIntent.ExitOfflineDemo else PocketIntent.EnterOfflineDemo)
                dispatch(PocketIntent.Dismiss)
            },
            onResetOfflineDemo = {
                dispatch(PocketIntent.ResetOfflineDemo)
                dispatch(PocketIntent.Dismiss)
            },
            scrollState = scrollState,
            onDiagnostics = onDiagnostics,
            onDismiss = { dispatch(PocketIntent.Dismiss) }
        )
    }
}

internal val liquidGlassSkin = NativeSkin(
    id = "liquid_glass",
    surfaces = setOf(
        ThemeSurface.Recent, ThemeSurface.Chat, ThemeSurface.Process, ThemeSurface.Settings,
        ThemeSurface.SessionMenu, ThemeSurface.SendMode, ThemeSurface.Composer,
        ThemeSurface.MessageDetail, ThemeSurface.DraftEditor, ThemeSurface.Attachments,
        ThemeSurface.Outline, ThemeSurface.ModelSettings, ThemeSurface.RunProgress,
        ThemeSurface.Subagents, ThemeSurface.Rename, ThemeSurface.Empty, ThemeSurface.Loading, ThemeSurface.Error
    ),
    pages = GlassPages,
    controls = GlassChatSurfaces,
    meta = NativeSkinMeta(
        id = "liquid_glass",
        title = "液态玻璃",
        subtitle = "通透折光 · 悬浮胶囊",
        tagline = "默认原生",
        badge = "默认"
    )
)

internal val paperJournalSkin = NativeSkin(
    id = "paper_journal",
    surfaces = setOf(
        ThemeSurface.Recent, ThemeSurface.Chat, ThemeSurface.Process, ThemeSurface.Settings,
        ThemeSurface.SessionMenu, ThemeSurface.SendMode, ThemeSurface.Composer,
        ThemeSurface.MessageDetail, ThemeSurface.DraftEditor, ThemeSurface.Attachments,
        ThemeSurface.Outline, ThemeSurface.ModelSettings, ThemeSurface.RunProgress,
        ThemeSurface.Subagents, ThemeSurface.Rename, ThemeSurface.Empty, ThemeSurface.Loading, ThemeSurface.Error
    ),
    pages = JournalPages,
    controls = JournalChatSurfaces,
    meta = NativeSkinMeta(
        id = "paper_journal",
        title = "纸质手账",
        subtitle = "棉纸刊物 · 便签与印章",
        tagline = "独立骨架",
        badge = "手账"
    )
)

internal val builtInSkins: List<NativeSkin> = listOf(liquidGlassSkin, paperJournalSkin)
internal val builtInSkinMetas: List<NativeSkinMeta> = builtInSkins.map { it.meta }

internal class NativeThemeEngine(
    skins: List<NativeSkin> = builtInSkins
) {
    private val registry = skins.associateBy { it.id }
    val availableSkins: List<NativeSkin> = skins.toList()
    val availableMetas: List<NativeSkinMeta> = skins.map { it.meta }
    var handoff: ThemeHandoff? = null
        private set
    private val fallback = registry.getValue("liquid_glass")
    private var lastMounted = fallback
    private var previous = fallback
    var active by mutableStateOf(fallback)
        private set

    init {
        require(registry.size == skins.size && fallback.surfaces.containsAll(ThemeSurface.entries))
    }

    fun hasSkin(id: String): Boolean = registry.containsKey(id)

    fun select(id: String, capture: () -> ThemeHandoff? = { null }): List<String> {
        val next = registry[id] ?: return listOf(id)
        val missing = ThemeSurface.entries.filterNot(next.surfaces::contains)
        if (missing.isNotEmpty()) return missing.map { it.name }
        if (next != active) {
            handoff = capture()
            previous = lastMounted
            active = next
        }
        return emptyList()
    }

    fun mounted(skin: NativeSkin) {
        if (skin == active) lastMounted = skin
    }

    fun failed(skin: NativeSkin, capture: () -> ThemeHandoff? = { null }): Boolean {
        if (skin != active) return false
        val target = previous.takeUnless { it == skin } ?: fallback
        if (target == skin) return false
        handoff = capture() ?: handoff
        active = target
        lastMounted = target
        previous = fallback
        return true
    }
}
