package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider

internal interface NativePages {
    @Composable
    fun Process(state: TurnProcessProjection, dispatch: PocketDispatch) {
        val hostTheme = rememberTurnProcessHostTheme(
            night = state.night,
            palette = state.palette,
            surfaceProvider = LocalUiSurfaceProvider.current,
        )
        TurnProcessPage(
            state = state,
            hostTheme = hostTheme,
            onToast = { message -> dispatch(PocketIntent.Toast(message)) },
            onClose = { dispatch(PocketIntent.CloseProcess) }
        )
    }

    @Composable
    fun Chat(
        state: ChatProjection,
        resources: ChatResources,
        continuity: ChatContinuity,
        dispatch: PocketDispatch
    ) {
        NativeChatScreen(state, resources, continuity, dispatch, paper = false)
    }

    @Composable
    fun Directory(
        state: DirectoryProjection,
        notificationsReady: Boolean,
        onSubrouteChanged: (Boolean) -> Unit,
        bottomNav: @Composable (androidx.compose.ui.Modifier) -> Unit,
        dispatch: PocketDispatch
    ) {
        UnifiedHomeScreen(
            state = state,
            notificationsReady = notificationsReady,
            onSubrouteChanged = onSubrouteChanged,
            bottomNav = bottomNav,
            onOpenSession = { session -> dispatch(PocketIntent.OpenSession(session.id)) },
            onRefresh = { dispatch(PocketIntent.Refresh) },
            onLoadMoreSessions = { dispatch(PocketIntent.LoadMoreSessions) },
            onLoadPlatformSessions = { platform, force ->
                dispatch(PocketIntent.LoadPlatformSessions(platform, force))
            },
            onLaunchPlatformBrowserBridge = { platform ->
                dispatch(PocketIntent.LaunchPlatformBrowserBridge(platform))
            },
            onSearchSessions = { query -> dispatch(PocketIntent.SearchSessions(query)) },
            onToggleNight = { dispatch(PocketIntent.ToggleNight) },
            onCyclePalette = { dispatch(PocketIntent.CyclePalette) },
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

    @Composable
    fun ProjectHome(
        state: AgentPocketUiState,
        onToggleNight: () -> Unit,
        onCyclePalette: () -> Unit,
        onQuickJumpPreferred: () -> Unit,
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
        notificationsReady: Boolean = false,
        onOpenCreateSession: (String) -> Unit = {},
        onToggleNotifications: () -> Unit = {},
        bottomNav: (@Composable (androidx.compose.ui.Modifier) -> Unit)? = null
    ) {
        LiquidBubbleDiscoveryScreen(
            state = state,
            onToggleNight = onToggleNight,
            onCyclePalette = onCyclePalette,
            onQuickJumpPreferred = onQuickJumpPreferred,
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

    @Composable
    fun Settings(
        state: SettingsProjection,
        taskNotifications: Boolean,
        systemAllowsNotifications: Boolean,
        scrollState: androidx.compose.foundation.ScrollState,
        onDiagnostics: () -> Unit,
        dispatch: PocketDispatch
    ) {
        PocketSettingsSheet(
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
            onSelectRichMediaVideoCacheQuota = { mb -> dispatch(PocketIntent.SelectRichMediaVideoCacheQuota(mb)) },
            onSelectSessionCacheRetention = { days -> dispatch(PocketIntent.SelectSessionCacheRetention(days)) },
            onClearRichMediaCache = { dispatch(PocketIntent.ClearRichMediaCache) },
            onClearRichMediaImageCache = { dispatch(PocketIntent.ClearRichMediaImageCache) },
            onClearRichMediaVideoCache = { dispatch(PocketIntent.ClearRichMediaVideoCache) },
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
