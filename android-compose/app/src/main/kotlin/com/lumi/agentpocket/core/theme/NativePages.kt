package com.lumi.agentpocket

import androidx.compose.runtime.Composable

internal interface NativePages {
    @Composable
    fun Process(state: TurnProcessProjection, dispatch: PocketDispatch) {
        TurnProcessPage(
            state = state,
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
        ArchipelagoChatScreen(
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

    @Composable
    fun Directory(
        state: DirectoryProjection,
        notificationsReady: Boolean,
        onSubrouteChanged: (Boolean) -> Unit,
        bottomNav: @Composable (androidx.compose.ui.Modifier) -> Unit,
        dispatch: PocketDispatch
    ) {
        PlatformWorkbenchScreen(
            state = state,
            notificationsReady = notificationsReady,
            onSubrouteChanged = onSubrouteChanged,
            bottomNav = bottomNav,
            onOpenSession = { session -> dispatch(PocketIntent.OpenSession(session.id)) },
            onRefresh = { dispatch(PocketIntent.Refresh) },
            onLoadMoreSessions = { dispatch(PocketIntent.LoadMoreSessions) },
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
