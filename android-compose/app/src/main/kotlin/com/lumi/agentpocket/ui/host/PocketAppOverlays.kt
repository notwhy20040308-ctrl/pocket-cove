package com.lumi.agentpocket

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.EngineeringHubController
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Stable
internal class PadTopologyHostBridge(
    val store: PocketStore,
    val currentSessions: () -> List<PocketModels.SessionItem>,
    val findSession: (String) -> PocketModels.SessionItem?,
    val showToast: (String) -> Unit,
)

internal val LocalPadTopologyHostBridge = staticCompositionLocalOf<PadTopologyHostBridge?> { null }

internal class PocketHostOverlaysState {
    var showTelemetry by mutableStateOf(false)
    var showDeviceHub by mutableStateOf(false)
    var showConnection by mutableStateOf(false)
    var showFixtures by mutableStateOf(false)
    var showAppUpdate by mutableStateOf(false)
    var showQrScanner by mutableStateOf(false)
    var showAntigravityPermissionsSheet by mutableStateOf(false)
    var showArchitecture by mutableStateOf(false)
    var heatmapSheet by mutableStateOf<Pair<Boolean, String?>>(false to null)
    var handoffError by mutableStateOf<String?>(null)
    var createSessionPlatform by mutableStateOf<String?>(null)
    var archiveTarget by mutableStateOf<PocketModels.SessionItem?>(null)
}

internal class PocketHubNavigationState(
    initialTab: Int? = null,
    initialLastTab: Int = 0,
    initialKey: String = "",
    initialProjects: HashMap<String, String> = hashMapOf(),
) {
    var projectHubTab by mutableStateOf(initialTab)
    var lastHubTab by mutableIntStateOf(initialLastTab)
    var hubOpenNonce by mutableIntStateOf(0)
    var hubKey by mutableStateOf(initialKey)
    var hubProjects by mutableStateOf(initialProjects)

    fun openProjectHub(tab: Int, effectiveHubEnabled: Boolean, project: String? = null) {
        if (!effectiveHubEnabled) return
        val visit = UUID.randomUUID().toString()
        if (project != null) hubProjects = HashMap(hubProjects).apply { put(visit, project) }
        hubKey = visit
        lastHubTab = tab
        hubOpenNonce++
        projectHubTab = tab
    }

    fun reopenOrigin(origin: HandoffOrigin) {
        hubKey = origin.hubKey
        lastHubTab = origin.initialTab
        hubOpenNonce++
        projectHubTab = origin.initialTab
    }

    fun currentVisit(retainedVisits: Set<String>): HubOverlayVisit = HubOverlayVisit(
        visible = projectHubTab != null,
        openNonce = hubOpenNonce,
        hubKey = hubKey,
        retainedVisits = retainedVisits,
        initialTab = projectHubTab ?: lastHubTab,
        initialProject = hubProjects[hubKey],
    )

    companion object {
        val Saver = listSaver<PocketHubNavigationState, Any?>(
            save = { listOf(it.projectHubTab, it.lastHubTab, it.hubKey, HashMap(it.hubProjects)) },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                PocketHubNavigationState(
                    initialTab = saved[0] as? Int,
                    initialLastTab = (saved[1] as? Int) ?: 0,
                    initialKey = (saved[2] as? String).orEmpty(),
                    initialProjects = (saved[3] as? HashMap<String, String>) ?: hashMapOf(),
                )
            }
        )
    }
}

@Composable
internal fun rememberPocketHubNavigation(
    handoffDrafts: Map<String, PendingHandoffDraft>,
): Pair<PocketHubNavigationState, State<Set<String>>> {
    val nav = rememberSaveable(saver = PocketHubNavigationState.Saver) { PocketHubNavigationState() }
    val handoffVisits = remember(handoffDrafts) {
        handoffDrafts.values.mapTo(mutableSetOf()) { it.origin.hubKey }
    }
    val retainedVisits = remember(handoffVisits, nav) {
        derivedStateOf { if (nav.projectHubTab == null) handoffVisits else handoffVisits + nav.hubKey }
    }
    LaunchedEffect(retainedVisits, nav) {
        snapshotFlow { retainedVisits.value }.collect { retained ->
            if (nav.hubProjects.keys.any { it !in retained }) {
                nav.hubProjects = HashMap(nav.hubProjects.filterKeys { it in retained })
            }
        }
    }
    return nav to retainedVisits
}

@Composable
internal fun PocketAppMainStage(
    ctx: Context,
    vm: AgentPocketViewModel,
    extensionOverlayOpen: Boolean,
    activeSessionId: String?,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
    overlays: PocketHostOverlaysState,
    homeState: SaveableStateHolder,
    notificationsReady: Boolean,
    showSettings: () -> Boolean,
    onWindowBgChanged: (Int) -> Unit,
    onRestartForHost: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit,
    onLeaveChat: () -> Unit,
    chatRouteProbe: PerformanceScreenProbe,
    settingsProbe: PerformanceScreenProbe,
    overlayContent: @Composable BoxScope.() -> Unit,
) {
    val targetBg = MaterialTheme.colorScheme.background
    val animatedBg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "theme_root_bg"
    )
    LaunchedEffect(animatedBg) {
        onWindowBgChanged(animatedBg.toArgb())
    }

    val shellCallbacks = remember(vm, themeHost, onOpenSession, onLeaveChat) {
        WorkbenchShellCallbacks(
            onSelectSession = { id ->
                if (vm.state.value.activeSession?.id != id) vm.findSessionItem(id)?.let(onOpenSession)
            },
            onLeaveChat = onLeaveChat,
            onOpenSettings = { themeHost.dispatch(PocketIntent.OpenSettings) },
            onCreateSession = { platform -> themeHost.dispatch(PocketIntent.OpenCreateSession(platform)) },
            onArchiveSession = { id -> themeHost.dispatch(PocketIntent.RequestArchiveSession(id)) },
            onLoadMoreSessions = vm::loadMoreSessions,
            onLoadPlatformSessions = vm::loadPlatformSessions,
            onLaunchPlatformBrowserBridge = vm::launchPlatformBrowserBridge,
            onRefreshDirectory = { themeHost.dispatch(PocketIntent.Refresh) },
            onToggleNightMode = { themeHost.dispatch(PocketIntent.ToggleNight) },
            onOpenProjectHub = { tab -> themeHost.dispatch(PocketIntent.OpenProjectHub(tab)) },
            onOpenArchitecture = { themeHost.dispatch(PocketIntent.OpenArchitecture) },
            onOpenHeatmap = { agent -> themeHost.dispatch(PocketIntent.OpenUsageHeatmap(agent)) },
            onSendDraft = { themeHost.continuity.submitComposerDraft?.invoke() },
            onSearchQueryChange = { query -> themeHost.dispatch(PocketIntent.SearchSessions(query)) },
            onSubmitReviewFeedback = { feedback ->
                val ok = themeHost.dispatch(
                    PocketIntent.Send(feedback, WorkbenchModels.SendActionKind.QUEUE.wireMode)
                )
                if (ok) vm.showToast(ctx.getString(R.string.chat_reader_review_sent_toast))
            },
        )
    }

    val topologyHostBridge = remember(vm) {
        PadTopologyHostBridge(
            store = vm.store,
            currentSessions = { vm.state.value.sessions },
            findSession = vm::findSessionItem,
            showToast = vm::showToast,
        )
    }

    var globalTopologyOpen by rememberSaveable { mutableStateOf(false) }
    var globalTopologyFocusId by rememberSaveable { mutableStateOf<String?>(null) }
    val rootTopologyActions = remember(vm, onOpenSession) {
        PadTopologyActions(
            openTopology = { focus ->
                globalTopologyFocusId = focus
                globalTopologyOpen = true
            },
            openInPrimary = { sid ->
                globalTopologyOpen = false
                if (vm.state.value.activeSession?.id != sid) {
                    vm.findSessionItem(sid)?.let(onOpenSession)
                }
            },
            openInSecondarySplit = null,
        )
    }

    val secondaryReading = remember(vm) { mutableMapOf<String, ReadingAnchor>() }
    val hostOverlayOpen = showSettings() || extensionOverlayOpen || globalTopologyOpen ||
        overlays.showQrScanner || overlays.showAntigravityPermissionsSheet
    val settingsClosed = !showSettings()
    if (settingsClosed) SideEffect { settingsProbe.applied(false, "settings_closed") }
    if (activeSessionId == null) SideEffect { chatRouteProbe.applied(null, "home") }
    Box(modifier = Modifier.fillMaxSize().background(animatedBg)
        .then(if (settingsClosed) Modifier.performanceDraw(settingsProbe) else Modifier)
        .then(if (activeSessionId == null) Modifier.performanceDraw(chatRouteProbe) else Modifier)
    ) {
        CompositionLocalProvider(
            LocalPadTopologyHostBridge provides topologyHostBridge,
            LocalPadTopologyActions provides rootTopologyActions,
            LocalSecondaryChatContent provides { session ->
                val remote = LocalSecondaryDeskRow.current
                val pool = LocalDeskPool.current
                val remoteHost = remote?.let { LocalHostHubController.current.index.resolveDeskHost(it.target) }
                if (remote == null || remoteHost?.hostId == vm.store.hostId) {
                    SecondaryChatHost(
                        session, ctx, vm, skin, themeHost, secondaryReading, hostOverlayOpen, showSettings,
                        localSelection = remote?.item,
                    )
                } else if (remoteHost != null && pool != null && remoteHost.hostId != vm.store.hostId) {
                    androidx.compose.runtime.key(remoteHost.hostId) {
                        val other = remember(pool) { pool.runtimeFor(remoteHost.hostId) }
                        SecondaryChatHost(
                            session, ctx, other, skin, themeHost, secondaryReading, hostOverlayOpen,
                            showSettings, remote = remote, primary = vm,
                        )
                    }
                }
            },
        ) {
            WorkbenchShellHost(
                slices = vm.slices,
                continuity = themeHost.continuity,
                hostOverlayOpen = hostOverlayOpen,
                callbacks = shellCallbacks,
                slashMenuOpen = { themeHost.continuity.isSlashMenuOpen?.invoke() == true },
                inspectorTabContent = { tab ->
                    PadDockInspectorTabContent(
                        tab = tab,
                        vm = vm,
                        skin = skin,
                        themeHost = themeHost,
                    )
                },
                phoneHomeContent = {
                    PocketAppCenter(
                        ShellCenter.Home, ctx, vm, skin, themeHost, overlays, homeState, notificationsReady,
                        showSettings, onRestartForHost, onOpenSession,
                    )
                },
                chatContent = {
                    if (activeSessionId != null) {
                        PocketAppCenter(
                            ShellCenter.Chat, ctx, vm, skin, themeHost, overlays, homeState, notificationsReady,
                            showSettings, onRestartForHost, onOpenSession, chatRouteProbe,
                        )
                    }
                },
                overlayContent = overlayContent,
            )

            if (globalTopologyOpen) {
                val chrome = vm.chromeSettingsSlice.collectAsStateWithLifecycle().value
                SessionTopologyModal(
                    visible = true,
                    focusSessionId = globalTopologyFocusId ?: activeSessionId,
                    sessions = vm.state.value.sessions,
                    store = vm.store,
                    night = chrome.nightMode,
                    palette = chrome.themePalette,
                    isLandscapePad = false,
                    onSelectPrimary = rootTopologyActions.openInPrimary,
                    onSelectSecondarySplit = null,
                    onDismiss = { globalTopologyOpen = false },
                )
            }
        }
    }
}

@Composable
internal fun PadDockInspectorTabContent(
    tab: PadInspectorTab,
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
) {
    val activeSessionFlow = remember(vm) {
        vm.chatStreamSlice.map { it.activeSession }.distinctUntilChanged()
    }
    val active = activeSessionFlow.collectAsStateWithLifecycle(vm.chatStreamSlice.value.activeSession).value
    if (active == null) {
        PadInspectorEmptyPlaceholder()
        return
    }
    val chrome = vm.chromeSettingsSlice.collectAsStateWithLifecycle().value
    val continuity = themeHost.continuity
    val night = chrome.nightMode
    val palette = chrome.themePalette
    val resources = themeHost.resources
    val sessionId = active.id
    val subagents = remember(active.activeSubagentCount, active.subagentCount) {
        SubagentCounts(active = active.activeSubagentCount, total = active.subagentCount)
    }
    when (tab) {
        PadInspectorTab.GOAL -> {
            val progress = vm.runProgressSlice.collectAsStateWithLifecycle().value
            val chatStatusFlow = remember(vm) {
                vm.chatStreamSlice.map { it.chatStatus to it.streamCursorNotice }.distinctUntilChanged()
            }
            val (chatStatus, cursorNotice) = chatStatusFlow.collectAsStateWithLifecycle(
                vm.chatStreamSlice.value.chatStatus to vm.chatStreamSlice.value.streamCursorNotice
            ).value
            val queuedCountFlow = remember(vm) {
                vm.composerSlice.map { it.queuedOperations.size }.distinctUntilChanged()
            }
            val queuedCount = queuedCountFlow.collectAsStateWithLifecycle(vm.composerSlice.value.queuedOperations.size).value
            val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
            val goalCardState = resolveGoalTaskCardState(
                sessionId = sessionId,
                chatStatus = chatStatus,
                sessionStatus = active.status,
                streamCursorNotice = cursorNotice,
                runProgress = progress.runProgress,
                planSteps = progress.planSteps,
                receiptGroups = slashReceipts,
                sessionSubagentCounts = subagents,
                sessionGoal = progress.sessionGoal,
                liveTools = progress.liveTools,
                queuedCount = queuedCount,
            )
            val canStopNow = chrome.connMeta.online &&
                (chatStatus in setOf("running", "streaming", "waiting") || progress.runProgress?.status == "running")
            val canClearGoalNow = goalCardState.active
            GoalInspectorContent(
                sessionId = sessionId,
                cardState = goalCardState,
                runProgress = progress.runProgress ?: progress.lastCompletedRunProgress,
                planSteps = progress.planSteps,
                night = night,
                palette = palette,
                pastGoals = progress.sessionPastGoals,
                sessionGoal = progress.sessionGoal,
                onStopGoal = if (canStopNow) { { themeHost.dispatch(PocketIntent.Stop) } } else null,
                canClearGoal = canClearGoalNow,
                clearingGoal = progress.clearingSessionGoal,
                onClearGoal = if (canClearGoalNow) { { themeHost.dispatch(PocketIntent.ClearGoal) } } else null,
                goalStartedAt = progress.sessionGoal?.startedAt?.ifBlank { null } ?: progress.runProgress?.turnStartedAt,
                embeddedInDock = true,
            )
        }
        PadInspectorTab.PROGRESS -> {
            val progress = vm.runProgressSlice.collectAsStateWithLifecycle().value
            val chatStream = vm.chatStreamSlice.collectAsStateWithLifecycle().value
            val chatStatus = chatStream.chatStatus
            val progressSnapshot = progress.runProgress ?: progress.lastCompletedRunProgress
            val progressActive = chatStatus in setOf("running", "waiting", "streaming")
            val turnAnchorMessageId = remember(chatStream.mapData.turns, progressSnapshot?.turnId, progressSnapshot?.platform, progressActive) {
                RunProgressModels.resolveRunProgressTraceMessageId(
                    turns = chatStream.mapData.turns,
                    snapshot = progressSnapshot,
                    active = progressActive
                )
            }
            RunProgressInspectorContent(
                platform = active.agent,
                chatStatus = chatStatus,
                snapshot = progressSnapshot,
                liveTools = progress.liveTools,
                planSteps = progress.planSteps,
                night = night,
                palette = palette,
                onToast = vm::showToast,
                onOpenFileDiff = { activityId, child ->
                    continuity.openedReaderRequest.value = ReaderSheetRequest.ToolChildDiff(
                        sessionId = sessionId,
                        activityId = activityId,
                        childId = child.id,
                        fileName = child.target.orEmpty().ifBlank { child.id },
                        op = child.fileOpWireValue(),
                        added = child.added,
                        removed = child.removed,
                    )
                },
                embeddedInDock = true,
                turnAnchorMessageId = turnAnchorMessageId,
            )
        }
        PadInspectorTab.SUBAGENTS -> {
            if (resources != null) {
                SubagentInspectorContent(
                    parentSessionId = sessionId,
                    resources = resources,
                    night = night,
                    palette = palette,
                    onOpenAsChat = { child -> themeHost.dispatch(PocketIntent.OpenSubagentSession(child.id)) },
                    onToast = vm::showToast,
                    parentActiveSubagentCount = active.activeSubagentCount,
                    parentSubagentCount = active.subagentCount,
                    embeddedInDock = true,
                )
            } else {
                PadInspectorEmptyPlaceholder()
            }
        }
        PadInspectorTab.READER -> {
            val req = continuity.openedReaderRequest.value
            if (req != null) {
                val reviewSentToast = androidx.compose.ui.res.stringResource(R.string.chat_reader_review_sent_toast)
                FileAndDiffReaderContent(
                    request = req,
                    paper = !LocalUiSkinTokens.current.capabilities.floatingChrome,
                    night = night,
                    palette = palette,
                    onToast = vm::showToast,
                    onDismiss = {
                        if (continuity.openedReaderRequest.value == req) continuity.openedReaderRequest.value = null
                    },
                    embeddedInDock = true,
                    onSubmitReviewFeedback = if (req is ReaderSheetRequest.MessageMarkdownDoc && req.sessionId == sessionId) {
                        { feedback ->
                            val ok = themeHost.dispatch(
                                PocketIntent.Send(feedback, WorkbenchModels.SendActionKind.QUEUE.wireMode)
                            )
                            if (ok) vm.showToast(reviewSentToast)
                        }
                    } else {
                        null
                    },
                )
            } else {
                PadInspectorEmptyPlaceholder()
            }
        }
        PadInspectorTab.TELEMETRY -> {
            val progress = vm.runProgressSlice.collectAsStateWithLifecycle().value
            val modals = vm.modalsHubSlice.collectAsStateWithLifecycle().value
            val telemetryProjection = remember(active, progress, modals, chrome) {
                vm.state.value.chatProjection()
            }
            val hasModelSettings = modals.modelSettings != null ||
                "model_settings" in active.capabilities ||
                active.agent.equals("codex", ignoreCase = true)
            SessionTelemetryInspectorContent(
                state = telemetryProjection,
                hasModelSettings = hasModelSettings,
                night = night,
                palette = palette,
                onFetchModelSettings = { themeHost.dispatch(PocketIntent.FetchModelSettings) },
                onSaveModelSettings = { model, effort, done ->
                    themeHost.dispatch(PocketIntent.SaveModelSettings(model, effort, done))
                },
                onRefreshStatus = { themeHost.dispatch(PocketIntent.RefreshStatus) },
                onFetchSessionTelemetry = { scope, force ->
                    themeHost.dispatch(PocketIntent.FetchSessionTelemetry(scope, force))
                },
                onLoadMoreTelemetrySteps = { themeHost.dispatch(PocketIntent.LoadMoreTelemetrySteps) },
                onSelectFixtureScenario = { scenario ->
                    themeHost.dispatch(PocketIntent.SelectFixtureScenario(scenario))
                },
                onToast = vm::showToast,
                embeddedInDock = true,
            )
        }
        PadInspectorTab.OUTLINE -> {
            val stream = vm.chatStreamSlice.collectAsStateWithLifecycle().value
            val modals = vm.modalsHubSlice.collectAsStateWithLifecycle().value
            val outlineProjection = remember(stream.mapData, stream.hasOlderMessages, stream.loadingHistory, modals.remoteOutline, modals.outlineLoading, chrome.nightMode, chrome.themePalette, chrome.connMeta, sessionId) {
                vm.state.value.chatProjection()
            }
            UnifiedOutlineContent(
                state = outlineProjection,
                continuity = continuity,
                onJump = { targetId -> continuity.jumpToMessage?.invoke(targetId) },
                onJumpToUnloadedAnchor = { anchorId, complete ->
                    themeHost.dispatch(PocketIntent.JumpToUnloadedAnchor(anchorId, complete))
                },
                onLoadOlder = { themeHost.dispatch(PocketIntent.LoadOlder) },
                searchHistory = { query -> resources?.searchHistory(query) },
                onToggleMapMode = { themeHost.dispatch(PocketIntent.ToggleMapMode) },
                embeddedInDock = true,
            )
        }
    }
}

@Composable
private fun PocketAppCenter(
    center: ShellCenter,
    ctx: Context,
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
    overlays: PocketHostOverlaysState,
    homeState: SaveableStateHolder,
    notificationsReady: Boolean,
    showSettings: () -> Boolean,
    onRestartForHost: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit,
    chatRouteProbe: PerformanceScreenProbe? = null,
) {
    Box(Modifier.fillMaxSize()) {
        if (center == ShellCenter.Chat) {
            PocketAppChatCenter(
                ctx = ctx,
                vm = vm,
                skin = skin,
                themeHost = themeHost,
                showSettings = showSettings,
                chatRouteProbe = chatRouteProbe,
            )
        } else if (center == ShellCenter.Home) {
            PocketAppHomeCenter(
                vm = vm,
                skin = skin,
                themeHost = themeHost,
                overlays = overlays,
                homeState = homeState,
                notificationsReady = notificationsReady,
                onRestartForHost = onRestartForHost,
                onOpenSession = onOpenSession,
            )
        }
    }
}

private fun buildChatProjectionFromSlices(
    chatStream: ChatStreamSlice,
    composer: ComposerSlice,
    runProgress: RunProgressSlice,
    chrome: ChromeSettingsSlice,
    modals: ModalsHubSlice,
): ChatProjection {
    val active = chatStream.activeSession
    return ChatProjection(
        sendingOperationId = composer.sendingOperationId,
        activeDraft = composer.activeDraft,
        activeSession = active,
        appUpdate = chrome.appUpdate,
        chatLoadedNonce = chatStream.chatLoadedNonce,
        scheduledTasks = runProgress.scheduledTasks?.takeIf { it.sessionId == active?.id }?.let {
            if (chrome.connMeta.online && !chrome.connMeta.stale && !chatStream.streamCursorNotice.requiresAttention) it else it.asStale()
        },
        browserViewport = chatStream.browserViewport?.takeIf { it.sessionId == active?.id && chrome.connMeta.online },
        chatOpenNonce = chatStream.chatOpenNonce,
        turnWriteRevision = chatStream.turnWriteRevision,
        nativeTurnWrites = chatStream.nativeTurnWrites,
        chatStatus = chatStream.chatStatus,
        chatStatusExtra = chatStream.chatStatusExtra,
        connMeta = chrome.connMeta,
        currentTurnId = chatStream.currentTurnId,
        demoTools = chrome.demoTools,
        fixtureScenario = chrome.fixtureScenario,
        hasOlderMessages = chatStream.hasOlderMessages,
        justSentNonce = chatStream.justSentNonce,
        landscapeMap = chatStream.landscapeMap,
        recentCompaction = runProgress.recentCompaction,
    lastCompletedRunProgress = runProgress.lastCompletedRunProgress,
        liveTools = runProgress.liveTools,
        loadingHistory = chatStream.loadingHistory,
        loadingHistoryHint = chatStream.loadingHistoryHint,
        mapData = chatStream.mapData,
        modelSettings = modals.modelSettings,
        modelSettingsConflict = modals.modelSettingsConflict,
        modelSettingsError = modals.modelSettingsError,
        modelSettingsLoading = modals.modelSettingsLoading,
        modelSettingsSaving = modals.modelSettingsSaving,
        nightMode = chrome.nightMode,
        outlineLoading = modals.outlineLoading,
        pendingAttachments = composer.pendingAttachments,
        planSteps = runProgress.planSteps,
        remoteOutline = modals.remoteOutline,
        runProgress = runProgress.runProgress,
        sendControls = composer.sendControls,
        sending = composer.sending,
        sessionContext = runProgress.sessionContext,
        sessionTelemetry = modals.sessionTelemetry,
        sessionTelemetryAgentScope = modals.sessionTelemetryAgentScope,
        sessionTelemetryError = modals.sessionTelemetryError,
        sessionTelemetryLoading = modals.sessionTelemetryLoading,
        sessionTelemetryLoadingMore = modals.sessionTelemetryLoadingMore,
        steerConflict = composer.steerConflict,
        streamCursorStatus = chatStream.streamCursorStatus,
        streamCursorNotice = chatStream.streamCursorNotice,
        streamPacePreset = chrome.streamPacePreset,
        themePalette = chrome.themePalette,
        useMapMode = chatStream.useMapMode,
        xmlTagRules = chrome.xmlTagRules,
        queuedOperations = composer.queuedOperations,
        busyQueuedOperations = composer.busyQueuedOperations,
        edgeHandleLeft = chrome.edgeHandleLeft,
        offlineDemoMode = chrome.offlineDemoMode,
        sessionGoal = runProgress.sessionGoal,
        sessionCanClearGoal = runProgress.sessionCanClearGoal,
        clearingSessionGoal = runProgress.clearingSessionGoal,
        sessionPastGoals = runProgress.sessionPastGoals,
        chatMessageSearch = chatStream.chatMessageSearch,
    )
}

@Composable
internal fun PocketAppChatCenter(
    ctx: Context,
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
    showSettings: () -> Boolean,
    chatRouteProbe: PerformanceScreenProbe? = null,
) {
    // Subscribe strictly to chat-relevant slices so directory refreshes and RTT pings never recompose chat.
    val chatStream = vm.chatStreamSlice.collectAsStateWithLifecycle().value
    val active = chatStream.activeSession ?: return
    val composer = vm.composerSlice.collectAsStateWithLifecycle().value
    val runProgress = vm.runProgressSlice.collectAsStateWithLifecycle().value
    val chrome = vm.chromeSettingsSlice.collectAsStateWithLifecycle().value
    val modals = vm.modalsHubSlice.collectAsStateWithLifecycle().value

    val night = chrome.nightMode
    val palette = chrome.themePalette
    val sessionId = active.id
    val paneFocused = LocalChatPaneFocused.current
    val projection = remember(chatStream, composer, runProgress, chrome, modals) {
        buildChatProjectionFromSlices(chatStream, composer, runProgress, chrome, modals)
    }

    if (chatRouteProbe != null) SideEffect { chatRouteProbe.applied(sessionId, "chat_session") }
    val chat: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalAmbientPulse provides projectAmbientPulse(
                chatStatus = chatStream.chatStatus,
                activeToolCount = runProgress.liveTools.count { it.state == "running" },
                queuedCount = composer.queuedOperations.size,
                charsPerSec = runProgress.lastTelemetry?.optDouble("charsPerSec", 0.0) ?: 0.0
            ),
            LocalSlashHint provides composer.slashHint,
        ) {
            Box(Modifier.fillMaxSize().then(
                if (chatRouteProbe != null) Modifier.performanceDraw(chatRouteProbe) else Modifier
            )) {
                skin.Chat(
                    state = projection,
                    resources = requireNotNull(themeHost.resources),
                    continuity = themeHost.continuity,
                    dispatch = { intent -> vm.chatStreamSlice.value.activeSession?.id == sessionId && themeHost.dispatch(intent) },
                )
            }
            LaunchedEffect(sessionId) {
                if (themeHost.refocusSession == sessionId) {
                    withFrameNanos { }
                    if (paneFocused && !showSettings() && vm.chatStreamSlice.value.activeSession?.id == sessionId) {
                        themeHost.continuity.composerFocus.requestFocus()
                    }
                    themeHost.clearRefocus()
                }
            }
        }
    }

    ProvideTurnActions(
        sessionId,
        remember(vm.store) { TurnActionClient(ctx.applicationContext, vm.store) },
        night,
        palette,
        refreshSignal = projection.turnActionRefreshSignal(requireNotNull(projection.activeSession)),
        readCurrentRefresh = {
            val live = vm.state.value.chatProjection()
            live.activeSession?.takeIf { it.id == sessionId }?.let(live::turnActionRefreshSignal)
        },
        finished = { result ->
            if (vm.chatStreamSlice.value.activeSession?.id == sessionId) {
                val next = result.optJSONObject("session")
                if (next != null) vm.openChat(PocketModels.parseSession(next, vm.store))
                else vm.fetchSessionMapAndLatest(sessionId)
                vm.showToast(ctx.getString(R.string.turn_submitted))
            }
        },
        confirmationState = themeHost.continuity.turnActionConfirmation,
        content = chat
    )

    if (themeHost.processId != null) {
        ProvideTurnProcessReading(sessionId, themeHost.processId) {
            val node = remember(chatStream.mapData, themeHost.processId) {
                chatStream.mapData.turns.find { it.id == themeHost.processId }
            }
            val source = LocalChatPlatformRegistry.current.resolve(active.agent).renderer
            val thoughts = remember(source, node) {
                node?.let { source.presentStreamMessage(it, it.role == "user").thoughts }.orEmpty()
            }
            skin.Process(
                TurnProcessProjection(
                    sessionId, themeHost.processDetail, night, palette, themeHost.processId, thoughts,
                    processEntries = rememberStreamProcessEntries(themeHost.continuity, themeHost.processId),
                    resources = themeHost.resources,
                    renderer = source,
                    xmlTagRules = chrome.xmlTagRules,
                ),
                themeHost.dispatch
            )
        }
    }
}

@Composable
private fun PocketAppHomeCenter(
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
    overlays: PocketHostOverlaysState,
    homeState: SaveableStateHolder,
    notificationsReady: Boolean,
    onRestartForHost: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit,
) {
    val state = vm.homeCenterSlice.collectAsStateWithLifecycle().value
    val night = state.nightMode
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var platformInSubroute by remember { mutableStateOf(false) }
    val showPersistentDock = state.perspective != "platform" || !platformInSubroute

    surfaceProvider.ViewportBackdropHost(
        tokens = skinTokens,
        captureContent = true,
        provideScreenBackdrop = false,
        content = { _ ->
            GroupsHome(
                vm,
                state,
                onRestartForHost,
                { overlays.showQrScanner = true },
                { overlays.showConnection = true }
            ) {
                AnimatedContent(
                    targetState = state.perspective,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                    label = "homePerspectiveSwap"
                ) { targetPerspective ->
                    if (targetPerspective == "platform") {
                        homeState.SaveableStateProvider("platform-workbench") {
                            skin.Directory(
                                state = state.directoryProjection(),
                                notificationsReady = notificationsReady,
                                onSubrouteChanged = { inSub -> platformInSubroute = inSub },
                                bottomNav = {},
                                dispatch = themeHost.dispatch,
                            )
                        }
                    } else {
                        skin.ProjectHome(
                            state = state,
                            onToggleNight = vm::toggleNightMode,
                            onCyclePalette = vm::cycleDayPalette,
                            onQuickJumpPreferred = vm::jumpToPreferredPlatformSession,
                            onToggleList = vm::toggleBubbleCanvas,
                            onPerspectiveChange = vm::setPerspective,
                            onPlatformFilterChange = vm::setPlatformFilter,
                            onOpenFixtureSheet = { overlays.showFixtures = true },
                            onOpenUpdateSheet = { overlays.showAppUpdate = true },
                            onDismissUpdateBanner = vm::dismissUpdateBanner,
                            onRefresh = vm::refreshSessionsAndTimeline,
                            onOpenTelemetry = { overlays.showTelemetry = true },
                            onOpenConnection = { overlays.showConnection = true },
                            onOpenSession = onOpenSession,
                            onSaveHeroId = vm::saveHeroId,
                            onToast = vm::showToast,
                            sessionsForProject = vm::sessionsForProject,
                            notificationsReady = notificationsReady,
                            onOpenCreateSession = { platform -> themeHost.dispatch(PocketIntent.OpenCreateSession(platform)) },
                            onToggleNotifications = { themeHost.dispatch(PocketIntent.ToggleNotifications) },
                            bottomNav = null
                        )
                    }
                }
            }
        },
        overlay = {
            AnimatedVisibility(
                visible = showPersistentDock,
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val phoneExtensionEntries = remember(vm.extensionHost) {
                    vm.extensionHost.homeEntries.filter { it.showInPhoneBottomNav }
                }
                WorkbenchBottomNav(
                    perspective = state.perspective,
                    night = night,
                    palette = state.themePalette,
                    onPerspectiveChange = vm::setPerspective,
                    extensionEntries = phoneExtensionEntries,
                )
            }
        },
    )
}

@Composable
internal fun PocketSettingsOverlayHost(
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    engine: NativeThemeEngine,
    reduceMotion: Boolean,
    appLanguageController: AppLanguageController,
    engineeringHubController: EngineeringHubController,
    backgroundLiveSyncController: BackgroundLiveSyncController,
    reminders: Boolean,
    canNotify: Boolean,
    settingsDestination: SettingsDestination,
    scrollState: ScrollState,
    embedded: Boolean = true,
    onNavigate: (SettingsDestination) -> Unit,
    onPair: (String) -> Unit,
    onDismiss: () -> Unit,
    settingsProbe: PerformanceScreenProbe,
    onDismissStarted: () -> Unit,
    dispatch: (PocketIntent) -> Boolean,
) {
    val state = vm.settingsOverlaySlice.collectAsStateWithLifecycle().value
    val goBack = { onNavigate(SettingsDestination.Overview) }
    val hostSkinTokens = LocalUiSkinTokens.current
    AgentPocketTheme(nightMode = state.nightMode, palette = state.themePalette) {
        CompositionLocalProvider(
            LocalReduceMotion provides reduceMotion,
            LocalAppLanguageController provides appLanguageController,
            LocalEngineeringHubController provides engineeringHubController,
            LocalBackgroundLiveSyncController provides backgroundLiveSyncController,
            LocalOpenAboutLicenses provides { onNavigate(SettingsDestination.About) }
        ) {
            AdaptiveThemeBottomSheet(
                settingsDestination = settingsDestination,
                paper = !hostSkinTokens.capabilities.floatingChrome,
                night = state.nightMode,
                palette = state.themePalette,
                onDismiss = onDismiss,
                onBack = goBack,
                settingsProbe = settingsProbe,
                onDismissStarted = onDismissStarted,
            ) { page ->
                when (page) {
                        SettingsDestination.Overview -> skin.Settings(
                            state = state.settingsProjection(engine.availableMetas, skin),
                            taskNotifications = reminders,
                            systemAllowsNotifications = canNotify,
                            scrollState = scrollState,
                            onDiagnostics = { onNavigate(SettingsDestination.Diagnostics) },
                            dispatch = dispatch
                        )
                        SettingsDestination.Connection -> HostConnectionDialog(
                            onPair = onPair,
                            store = vm.store,
                            appUpdate = state.appUpdate,
                            connection = state.connMeta.forTheme(),
                            onSave = { mode, pub, lan, tailscale, relay, invite, appKey ->
                                vm.saveConnection(mode, pub, lan, relay, invite, appKey, tailscale)
                            },
                            onProbe = vm::probeHealth,
                            onDismiss = goBack,
                            embedded = embedded
                        )
                        SettingsDestination.Update -> SettingsAppUpdatePage(
                            update = state.appUpdate,
                            night = state.nightMode,
                            palette = state.themePalette,
                            onCheck = { vm.checkAppUpdate(manual = true) },
                            onInstall = vm::downloadAndInstallUpdate,
                            onOpenPermissionSettings = vm::openInstallPermissionSettings
                        )
                        SettingsDestination.Telemetry -> {
                            val telemetryState = vm.telemetryDialogSlice.collectAsStateWithLifecycle().value
                            TelemetryDialog(
                                state = telemetryState,
                                store = vm.store,
                                onFetchMetrics = vm::fetchMetrics,
                                onDismiss = goBack,
                                embedded = embedded
                            )
                        }
                        SettingsDestination.Diagnostics -> PocketDiagnosticsSheet(
                            night = state.nightMode,
                            palette = state.themePalette,
                            versionName = state.appUpdate.currentVersionName,
                            versionCode = state.appUpdate.currentVersionCode,
                            store = vm.store,
                        )
                        SettingsDestination.About -> AboutLicenseSheet(
                            night = state.nightMode,
                            palette = state.themePalette,
                            versionName = state.appUpdate.currentVersionName,
                            versionCode = state.appUpdate.currentVersionCode
                        )
                    }
                }
            }
        }
    }

@Composable
internal fun PocketQrScannerOverlayHost(
    visible: Boolean,
    onScannedPairingUri: (String) -> Unit,
    onFallbackPaste: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    PairingQrScannerOverlay(
        onScannedPairingUri = onScannedPairingUri,
        onFallbackPaste = onFallbackPaste,
        onDismiss = onDismiss
    )
}

@Composable
internal fun PocketAntigravityPermissionsHost(
    nightMode: Boolean,
    themePalette: String,
    appLanguageController: AppLanguageController,
    engineeringHubController: EngineeringHubController,
    fullscreenModeController: FullscreenModeController,
    content: @Composable () -> Unit,
) {
    AgentPocketTheme(nightMode = nightMode, palette = themePalette) {
        CompositionLocalProvider(
            LocalAppLanguageController provides appLanguageController,
            LocalEngineeringHubController provides engineeringHubController,
            LocalFullscreenModeController provides fullscreenModeController,
            content = content
        )
    }
}
