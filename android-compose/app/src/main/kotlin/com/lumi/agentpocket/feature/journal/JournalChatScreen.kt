package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Independent Editorial-Stationery Chat Screen for Paper Journal (Hybrid B+A):
 * - Clean unlined cotton/charcoal paper with procedural fiber grain
 * - Slim editorial masthead + monospace pencil-line telemetry bar (replaces glass pill clusters)
 * - Right-aligned tactile sticky-note cards (with washi tape & folded corner) for USER messages
 *   contrasting against full-width editorial ink prose directly on paper for AI replies
 * - Docked stationery writing desk composer with vermilion seal send stamp
 * - Zero Liquid Glass / GlassProbe calls on every sheet, dialog, pill, and stream control
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun JournalChatScreen(
    state: ChatProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    onBack: () -> Unit,
    onToggleNight: () -> Unit = {},
    onCyclePalette: () -> Unit = {},
    onCycleStreamPace: () -> Unit = {},
    onSelectEdgeHandleSide: (Boolean) -> Unit = {},
    onToggleMapMode: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenTelemetry: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenAppUpdate: () -> Unit,
    onStop: () -> Unit,
    onRename: (String) -> Unit,
    onPickAttachment: (Boolean) -> Unit,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSelectSendMode: (WorkbenchModels.SendActionKind) -> Boolean,
    onSessionMenu: (Boolean) -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    onSend: (String, String) -> Boolean,
    onUpdateDraft: (String) -> Unit,
    onClearSteerConflict: () -> Unit,
    onRefreshSession: () -> Unit,
    onCancelQueuedOp: (String) -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit = { _, _, _ -> },
    onSkipPendingOp: (String) -> Unit = {},
    onEditTurnAndResend: (String, String) -> Boolean,
    onFetchOutline: () -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onFetchAiStudioConfig: () -> Unit = {},
    onPatchAiStudioConfig: (AiStudioConfigState, AiStudioConfigState, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onPerformAiStudioTurnAction: (AiStudioTurnAction, Int, String?, (Boolean) -> Unit) -> Unit = { _, _, _, cb -> cb(false) },
    onSaveXmlTagRules: (List<XmlTagRule>) -> Unit = {},
    onResetXmlTagRules: () -> Unit = {},
    onRefreshStatus: () -> Unit,
    onFetchSessionTelemetry: (String, Boolean) -> Unit = { _, _ -> },
    onLoadMoreTelemetrySteps: () -> Unit = {},
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onLoadOlder: () -> Unit,
    onSearchSessionMessages: (String, Boolean) -> Unit = { _, _ -> },
    onPollReceipt: (String) -> Unit,
    onOpenProcess: (String) -> Unit,
    onOpenSubagentSession: (PocketModels.SessionItem) -> Unit = {},
    onToast: (String) -> Unit
) {
    // Preserve 2D map mode using existing Archipelago canvas when user explicitly toggles map mode
    if (state.useMapMode) {
        ArchipelagoChatScreen(
            state = state,
            resources = resources,
            continuity = continuity,
            onBack = onBack,
            onToggleNight = onToggleNight,
            onCyclePalette = onCyclePalette,
            onCycleStreamPace = onCycleStreamPace,
            onSelectEdgeHandleSide = onSelectEdgeHandleSide,
            onToggleMapMode = onToggleMapMode,
            onToggleLandscape = onToggleLandscape,
            onOpenTelemetry = onOpenTelemetry,
            onOpenSettings = onOpenSettings,
            onOpenAppUpdate = onOpenAppUpdate,
            onStop = onStop,
            onRename = onRename,
            onPickAttachment = onPickAttachment,
            onRetryAttachment = onRetryAttachment,
            onRemoveAttachment = onRemoveAttachment,
            onSelectSendMode = onSelectSendMode,
            onSessionMenu = onSessionMenu,
            onDraftEditor = onDraftEditor,
            onSend = onSend,
            onUpdateDraft = onUpdateDraft,
            onClearSteerConflict = onClearSteerConflict,
            onRefreshSession = onRefreshSession,
            onCancelQueuedOp = onCancelQueuedOp,
            onPromoteQueued = onPromoteQueued,
            onCancelQueuedOnly = onCancelQueuedOnly,
            onPauseAndEditLastInput = onPauseAndEditLastInput,
            onSkipPendingOp = onSkipPendingOp,
            onEditTurnAndResend = onEditTurnAndResend,
            onFetchOutline = onFetchOutline,
            onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onFetchAiStudioConfig = onFetchAiStudioConfig,
            onPatchAiStudioConfig = onPatchAiStudioConfig,
            onPerformAiStudioTurnAction = onPerformAiStudioTurnAction,
            onSaveXmlTagRules = onSaveXmlTagRules,
            onResetXmlTagRules = onResetXmlTagRules,
            onRefreshStatus = onRefreshStatus,
            onFetchSessionTelemetry = onFetchSessionTelemetry,
            onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
            onSelectFixtureScenario = onSelectFixtureScenario,
            onLoadOlder = onLoadOlder,
            onSearchSessionMessages = onSearchSessionMessages,
            onPollReceipt = onPollReceipt,
            onOpenProcess = onOpenProcess,
            onOpenSubagentSession = onOpenSubagentSession,
            onToast = onToast
        )
        return
    }

    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val focusManager = LocalFocusManager.current
    val portActions = remember(
        onSelectSendMode,
        onClearSteerConflict,
        onSend,
        onUpdateDraft,
        onEditTurnAndResend,
        onPollReceipt,
        onRefreshStatus,
        onToast,
    ) {
        ChatPortActions.fromCallbacks(
            onSelectSendMode = onSelectSendMode,
            onClearSteerConflict = onClearSteerConflict,
            onSend = onSend,
            onUpdateDraft = onUpdateDraft,
            onEditTurnAndResend = onEditTurnAndResend,
            onPollReceipt = onPollReceipt,
            onRefreshStatus = onRefreshStatus,
            onToast = onToast,
        )
    }
    val orchestrator = rememberChatPortOrchestrator(
        state = state,
        resources = resources,
        continuity = continuity,
        actions = portActions,
        imeVisible = imeVisible,
        onImeDismissed = {
            if (shouldClearHostFocusOnImeDismiss(continuity.quickCaptureFocused.value)) {
                focusManager.clearFocus(force = false)
            }
        },
    ) ?: return
    val snapshot = orchestrator.snapshot
    val session = snapshot.session
    val chromeState = snapshot.chromeState
    val pureReadingMode = snapshot.pureReadingMode
    val openSubagentDashboard: () -> Unit = { orchestrator.openSubagentDashboard() }
    val selectSendMode: (WorkbenchModels.SendActionKind) -> Unit = { orchestrator.selectSendMode(it) }
    val editResendAppendOnlyToast = stringResource(R.string.chat_turn_edit_resend_append_only_toast)
    val triggerReEdit: (PocketModels.TurnNode, Boolean?) -> Unit = { node, preferInPlace ->
        val transition = if (preferInPlace != null) {
            orchestrator.startReEdit(node, preferInPlace)
        } else {
            orchestrator.startReEdit(node)
        }
        if (transition is ChatReEditTransition.EnterBanner && !transition.banner.inPlace) {
            onToast(editResendAppendOnlyToast)
        }
    }
    val night = state.nightMode
    val palette = state.themePalette
    val ink = JournalPaper.ink(night)
    val seal = JournalPaper.margin(night)
    val modelSettings = state.modelSettings
    val edges = remember(session.id, state.chatOpenNonce) { mutableStateOf(JournalEdgeLevels()) }
    val topChromeController = rememberImmersiveChromeBarController(session.id)
    val bottomChromeController = rememberImmersiveChromeBarController(session.id)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val openExternalLink: (String) -> Unit = remember(ctx, onToast) {
        { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) }
    }
    val inChatSearch = rememberInChatSearchController(
        sessionId = session.id,
        turns = state.mapData.turns,
        continuity = continuity,
        onJumpToMessage = orchestrator::requestJumpToMessage,
        onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
        onSearchRemote = onSearchSessionMessages
    )

    BackHandler(enabled = pureReadingMode || inChatSearch.open) {
        if (inChatSearch.open) inChatSearch.onClose() else orchestrator.setPureReadingMode(false)
    }

    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var composerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topBarPadDp = if (topBarHeightPx > 0) with(density) { topBarHeightPx.toDp() } else statusTopDp + 86.dp
    val composerPadDp = if (composerHeightPx > 0) with(density) { composerHeightPx.toDp() } else navBottomDp + 106.dp
    val reduceMotion = LocalReduceMotion.current
    val animatedTopContentPadding by animateDpAsState(
        targetValue = when {
            pureReadingMode -> statusTopDp + 12.dp
            chromeState.isTopTucked -> statusTopDp + 8.dp
            inChatSearch.open -> topBarPadDp + 64.dp
            else -> topBarPadDp + 10.dp
        },
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "journalStreamTopPad",
    )
    val animatedBottomContentPadding by animateDpAsState(
        targetValue = when {
            pureReadingMode -> navBottomDp + 24.dp
            chromeState.isBottomTucked -> navBottomDp + 12.dp
            else -> composerPadDp + 12.dp
        },
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "journalStreamBottomPad",
    )

    val edgeArcStageProgress by animateFloatAsState(
        targetValue = if (continuity.edgeArcStageEngaged.value) 1f else 0f,
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "journalEdgeArcStageProgress",
    )

    Box(modifier = Modifier.fillMaxSize()) {
        JournalBackdrop(night)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .edgeArcStageBackdrop(edgeArcStageProgress, reduceMotion = reduceMotion)
        ) {
            JournalMessageStream(
                onOpenOutline = { continuity.openOutline(onFetchOutline) },
                continuity = continuity,
                mapData = state.mapData,
                resources = resources,
                agent = session.agent,
                chatActive = state.chatStatus in setOf("running", "streaming"),
                nightMode = night,
                palette = palette,
                hasOlder = state.hasOlderMessages,
                loadingHistory = state.loadingHistory,
                loadingHistoryHint = state.loadingHistoryHint,
                justSentNonce = state.justSentNonce,
                chatOpenNonce = state.chatOpenNonce,
                chatLoadedNonce = state.chatLoadedNonce,
                jumpTargetMessageId = orchestrator.jumpTargetMessageId,
                jumpNonce = orchestrator.jumpNonce,
                activeSearchMatchId = inChatSearch.activeMatchMessageId,
                pureReadingMode = pureReadingMode,
                streamPacePreset = state.streamPacePreset,
                xmlTagRules = state.xmlTagRules,
                onEdgeLevels = { edges.value = it },
                topContentPadding = animatedTopContentPadding,
                bottomContentPadding = animatedBottomContentPadding,
                onLoadOlder = onLoadOlder,
                onTurnTap = { continuity.inspectedTurn.value = it },
                onViewProcess = { onOpenProcess(it.id) },
                onReEditTurn = { if (!continuity.edgeArcActive.value) triggerReEdit(it, null) },
                onQuoteTurn = { if (!continuity.edgeArcActive.value) orchestrator.startQuote(it) },
                onImageTap = { continuity.openedAttachment.value = it },
                onRichMediaTap = { continuity.openedRichMedia.value = it },
                onOpenExternalLink = openExternalLink,
                onOpenMarkdownDoc = { continuity.openedReaderRequest.value = it },
                isSecondarySession = snapshot.isSecondarySession,
                sessionRunning = snapshot.sessionRunning,
                liveProgressTitle = snapshot.subagentLiveTitle,
                liveProgressDetail = snapshot.subagentLiveDetail,
                onOpenSubagents = openSubagentDashboard
            )
        }

        val topChromeBinding = ImmersiveChromeBarBinding(
            side = chromeState.topSide,
            enabled = snapshot.topChromeTuckEnabled,
            controller = topChromeController,
            onSideChange = orchestrator::onTopChromeSideChange,
        )
        val bottomChromeBinding = ImmersiveChromeBarBinding(
            side = chromeState.bottomSide,
            enabled = snapshot.bottomChromeTuckEnabled,
            controller = bottomChromeController,
            onSideChange = orchestrator::onBottomChromeSideChange,
        )

        // Pure-Paper top status-bar fade mask so scrolled text never clashes with status icons
        val paperTopFade = JournalPaper.page(night)
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(statusTopDp + 28.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to paperTopFade,
                        0.65f to paperTopFade,
                        0.85f to paperTopFade.copy(alpha = 0.45f),
                        1.00f to Color.Transparent
                    )
                )
        )

        // Editorial Masthead Top Bar (pinned flat on cotton paper, zero floating capsules)
        AnimatedVisibility(
            visible = !pureReadingMode,
            enter = if (reduceMotion) fadeIn(tween(80)) else fadeIn() + slideInVertically { -it / 2 },
            exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
        ) {
            ImmersiveTuckableChromeBar(binding = topChromeBinding) {
                JournalChatTopBar(
                    edgeLevel = { if (pureReadingMode || chromeState.isTopTucked) 0 else edges.value.top },
                    session = session,
                    chatStatus = state.chatStatus,
                    chatStatusExtra = state.chatStatusExtra,
                    hasLiveTools = state.liveTools.isNotEmpty(),
                    appUpdate = state.appUpdate,
                    streamPacePreset = state.streamPacePreset,
                    edgeHandleLeft = state.edgeHandleLeft,
                    subagents = snapshot.subagents,
                    night = night,
                    palette = palette,
                    showHeaderMenu = continuity.showHeaderMenu.value,
                    onHeightChange = { topBarHeightPx = it },
                    onBack = onBack,
                    onToggleNight = onToggleNight,
                    onEnterReadingMode = { orchestrator.setPureReadingMode(true) },
                    onSessionMenu = onSessionMenu,
                    onOpenAppUpdate = onOpenAppUpdate,
                    onOpenSearch = {
                        if (chromeState.isTopTucked) orchestrator.untuckTop()
                        inChatSearch.onOpen()
                    },
                    onOpenOutline = { continuity.openOutline(onFetchOutline) },
                    onOpenSessionInfo = { orchestrator.showSessionInfoSheet = true },
                    onOpenAiStudio = { onFetchAiStudioConfig(); orchestrator.showAiStudioControlSheet = true },
                    onOpenCodexPermissions = { orchestrator.showCodexPermissionsSheet = true },
                    onOpenAntigravityPermissions = { orchestrator.showAntigravityPermissionsSheet = true },
                    onOpenXmlRules = { orchestrator.showXmlTagRulesSheet = true },
                    onOpenSubagents = openSubagentDashboard,
                    onToggleMapMode = onToggleMapMode,
                    onCyclePalette = onCyclePalette,
                    onCycleStreamPace = onCycleStreamPace,
                    onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                    onRenameRequest = { continuity.showRenameDialog.value = true },
                    onOpenSettings = onOpenSettings,
                    onStop = onStop,
                ) {
                    JournalTelemetryRuleBar(
                        session = session,
                        modelSettings = modelSettings,
                        telemetry = state.sessionTelemetry,
                        sessionContext = state.sessionContext,
                        aiStudioConfig = state.aiStudioConfig,
                        loadingModel = state.modelSettingsLoading || state.aiStudioConfigLoading,
                        isFixture = state.fixtureScenario != WorkbenchModels.FixtureScenario.LIVE,
                        hasModelSettings = snapshot.hasModelSettings,
                        night = night,
                        palette = palette,
                        subagents = snapshot.subagents,
                        onOpenSubagents = openSubagentDashboard,
                        chatStatus = state.chatStatus,
                        runProgress = state.runProgress,
                        sessionGoal = state.sessionGoal,
                        onOpenModelPanel = {
                            if (snapshot.isAiStudioSession) {
                                onFetchAiStudioConfig()
                                orchestrator.showAiStudioControlSheet = true
                            } else if (snapshot.hasModelSettings || modelSettings != null) {
                                if (modelSettings == null) onFetchModelSettings()
                                continuity.showQuickModelSheet.value = true
                            } else {
                                onRefreshStatus()
                                continuity.showModelSettingsSheet.value = true
                            }
                        },
                        onOpenContextPanel = {
                            if (snapshot.hasModelSettings && modelSettings == null) onFetchModelSettings()
                            onRefreshStatus()
                            continuity.showModelSettingsSheet.value = true
                        },
                        online = state.connMeta.online,
                        onOpenPermissions = {
                            when (resolveComposerPermissionPlatform(session.agent, session.id)) {
                                ComposerPermissionPlatform.CODEX -> orchestrator.showCodexPermissionsSheet = true
                                ComposerPermissionPlatform.ANTIGRAVITY -> orchestrator.showAntigravityPermissionsSheet = true
                                null -> {}
                            }
                        },
                        onOpenGoalStatus = {
                            continuity.showGoalInspectorSheet.value = true
                            continuity.goalCardExpandNonce.intValue += 1
                        }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = inChatSearch.open && !pureReadingMode,
            enter = fadeIn(tween(120)) + androidx.compose.animation.expandVertically(),
            exit = fadeOut(tween(100)) + androidx.compose.animation.shrinkVertically(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = if (chromeState.isTopTucked) statusTopDp + 4.dp else topBarPadDp)
        ) {
            ChatInChatSearchBar(
                query = inChatSearch.query,
                localMatchesCount = inChatSearch.localMatches.size,
                activeMatchIndex = inChatSearch.activeMatchIndex,
                remoteSearch = state.chatMessageSearch,
                loadedMessageIds = inChatSearch.loadedMessageIds,
                hasOlderMessages = state.hasOlderMessages,
                offlineDemoMode = state.offlineDemoMode,
                paper = true,
                night = night,
                palette = palette,
                onQueryChange = inChatSearch.onQueryChange,
                onPrevMatch = inChatSearch.onPrev,
                onNextMatch = inChatSearch.onNext,
                onSearchOlderNow = inChatSearch.onSearchOlderNow,
                onSelectRemoteMatch = inChatSearch.onSelectRemoteMatch,
                locatingMessageId = inChatSearch.locatingMessageId,
                onClose = inChatSearch.onClose
            )
        }

        // Pure reading mode exit bookmark tag
        AnimatedVisibility(
            visible = pureReadingMode,
            enter = paperBookmarkEnter(fromTop = true),
            exit = paperBookmarkExit(toTop = true),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 12.dp)
        ) {
            val exitPureDesc = stringResource(R.string.chat_exit_pure_reading_desc)
            Box(
                modifier = Modifier
                    .semantics { contentDescription = exitPureDesc }
                    .journalCard(night = night, cornerRadius = 5.dp, note = true, accentEdge = seal)
                    .paperStampClick(seal, bookmark = true) { orchestrator.setPureReadingMode(false); true }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(stringResource(R.string.chat_exit_pure_reading), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = ink)
            }
        }

        // Docked Stationery Writing Desk Composer
        AnimatedVisibility(
            visible = !pureReadingMode,
            enter = if (reduceMotion) fadeIn(tween(80)) else fadeIn() + slideInVertically { it / 2 },
            exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        ) {
            ImmersiveTuckableChromeBar(binding = bottomChromeBinding) {
                JournalChatComposer(
                    onSlashModel = { continuity.openSlashModel(state, onFetchModelSettings) {
                        onFetchAiStudioConfig()
                        orchestrator.showAiStudioControlSheet = true
                    } },
                    edgeLevel = { if (pureReadingMode || chromeState.isBottomTucked) 0 else edges.value.bottom },
                    state = state,
                    session = session,
                    continuity = continuity,
                    canInPlaceEdit = snapshot.canInPlaceEdit,
                    allowsAttachments = snapshot.allowsAttachments,
                    sendMode = snapshot.effectiveSendMode,
                    onHeightChange = { composerHeightPx = it },
                    onPickSendMode = selectSendMode,
                    onSubmitDraft = orchestrator::submitDraft,
                    onUpdateDraft = onUpdateDraft,
                    onRetryAttachment = onRetryAttachment,
                    onRemoveAttachment = onRemoveAttachment,
                    onPromoteQueued = onPromoteQueued,
                    onCancelQueuedOnly = onCancelQueuedOnly,
                    onPauseAndEditLastInput = onPauseAndEditLastInput,
                    onPollReceipt = onPollReceipt,
                    onStop = onStop,
                    onClearSteerConflict = onClearSteerConflict,
                    onRefreshSession = onRefreshSession,
                    onDraftEditor = onDraftEditor,
                    subagents = snapshot.subagents,
                    onInputFocusChange = orchestrator::setComposerFocused,
                    onToast = onToast,
                )
            }
        }

        ImmersiveChromeEarTab(
            slot = ChromeTuckSlot.TOP,
            side = chromeState.topSide,
            visible = !pureReadingMode,
            paper = true,
            night = night,
            palette = palette,
            controller = topChromeController,
            onRestore = orchestrator::untuckTop,
        )
        ImmersiveChromeEarTab(
            slot = ChromeTuckSlot.BOTTOM,
            side = chromeState.bottomSide,
            visible = !pureReadingMode,
            paper = true,
            night = night,
            palette = palette,
            controller = bottomChromeController,
            onRestore = orchestrator::untuckBottom,
        )
        ProjectIdeasEdge(
            state = state,
            continuity = continuity,
            top = animatedTopContentPadding,
            bottom = animatedBottomContentPadding,
            updateDraft = onUpdateDraft,
            topTuckedSide = chromeState.topSide,
            suppressedByReadingMode = pureReadingMode || state.useMapMode,
        )
    }

    if (continuity.showGoalInspectorSheet.value) {
        val slashController = LocalSlashController.current
        val slashReceipts = slashController?.receipts?.values.orEmpty()
        val goalCardState = resolveGoalTaskCardState(
            sessionId = session.id,
            chatStatus = state.chatStatus,
            sessionStatus = state.activeSession?.status,
            streamCursorNotice = state.streamCursorNotice,
            runProgress = state.runProgress,
            planSteps = state.planSteps,
            receiptGroups = slashReceipts,
            sessionSubagentCounts = snapshot.subagents,
            sessionGoal = state.sessionGoal
        )
        val canStopNow = state.connMeta.online &&
            (state.chatStatus in setOf("running", "streaming", "waiting") || state.runProgress?.status == "running")
        val canPauseEditNow = canStopNow && session.writable
        val canStartGoalNow = state.connMeta.online && session.writable && !state.sending
        val startDisabledReason = when {
            !state.connMeta.online -> GoalStartDisabledReason.OFFLINE
            !session.writable -> GoalStartDisabledReason.READ_ONLY
            else -> GoalStartDisabledReason.NONE
        }
        val latestUserText = remember(state.mapData.turns) {
            state.mapData.turns.lastOrNull { it.role == "user" && it.fullText.isNotBlank() }?.fullText.orEmpty()
        }
        GoalInspectorSheet(
            sessionId = session.id,
            cardState = goalCardState,
            runProgress = state.runProgress ?: state.lastCompletedRunProgress,
            planSteps = state.planSteps,
            night = night,
            palette = palette,
            pastGoals = state.sessionPastGoals,
            sessionGoal = state.sessionGoal,
            canStartGoal = canStartGoalNow,
            startDisabledReason = startDisabledReason,
            onStartGoal = { rawObjective ->
                val objective = extractGoalCommandObjective(rawObjective) ?: return@GoalInspectorSheet false
                val dispatchedViaSlash = slashController?.tryRunGoalCommand(session.id, objective) == true
                if (dispatchedViaSlash) {
                    true
                } else {
                    val cmd = formatGoalSlashCommand(objective) ?: return@GoalInspectorSheet false
                    onSend(cmd, snapshot.effectiveSendMode.wireMode)
                }
            },
            goalStartedAt = state.sessionGoal?.startedAt,
            canStopAndEdit = canPauseEditNow,
            onStopAndEdit = if (canPauseEditNow) {
                {
                    onPauseAndEditLastInput(null, latestUserText) { restoredText ->
                        continuity.composerBanner.value = ComposerBanner(
                            sessionId = session.id,
                            kind = ComposerBannerKind.RE_EDIT,
                            turn = PocketModels.TurnNode().apply {
                                role = "user"
                                fullText = restoredText
                                status = "cancelled"
                            }
                        )
                        onUpdateDraft(restoredText)
                    }
                }
            } else null,
            onStopGoal = if (canStopNow) onStop else null,
            onDismiss = { continuity.showGoalInspectorSheet.value = false }
        )
    }

    JournalRunProgressSheet(
        state = state,
        session = session,
        continuity = continuity,
        onToast = onToast,
    )

    JournalInspectedTurn(
        state = state,
        session = session,
        resources = resources,
        continuity = continuity,
        canInPlaceEdit = snapshot.canInPlaceEdit,
        onQuoteTurn = { orchestrator.startQuote(it) },
        onReEditTurn = { node, preferInPlace -> triggerReEdit(node, preferInPlace) },
        onPerformAiStudioTurnAction = onPerformAiStudioTurnAction,
        onEditAiStudioTurn = { index, node -> orchestrator.editingAiStudioTurn = index to node },
        onDeleteAiStudioTurn = { index, node -> orchestrator.pendingDeleteAiStudioTurn = index to node },
        onOpenProcess = onOpenProcess,
        onPauseAndEditLastInput = onPauseAndEditLastInput,
        onPollReceipt = onPollReceipt,
        onToast = onToast,
    )

    if (continuity.showOutlineSheet.value) {
        JournalOutlineSheet(
            state = state,
            continuity = continuity,
            onJump = orchestrator::requestJumpToMessage,
            onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onLoadOlder = onLoadOlder,
        )
    }

    JournalModelSheets(
        state = state,
        continuity = continuity,
        hasModelSettings = snapshot.hasModelSettings,
        onFetchModelSettings = onFetchModelSettings,
        onSaveModelSettings = onSaveModelSettings,
        onRefreshStatus = onRefreshStatus,
        onFetchSessionTelemetry = onFetchSessionTelemetry,
        onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
        onSelectFixtureScenario = onSelectFixtureScenario,
        onToast = onToast,
    )

    JournalComposerSheets(
        state = state,
        continuity = continuity,
        sendMode = snapshot.effectiveSendMode,
        onPickSendMode = selectSendMode,
        onSubmitDraft = orchestrator::submitDraft,
        allowsAttachments = snapshot.allowsAttachments,
        onUpdateDraft = onUpdateDraft,
        onPickAttachment = onPickAttachment,
        onRetryAttachment = onRetryAttachment,
        onRemoveAttachment = onRemoveAttachment,
        onDraftEditor = onDraftEditor,
    )

    JournalSessionSheets(
        state = state,
        session = session,
        resources = resources,
        continuity = continuity,
        onRename = onRename,
        onOpenSubagentSession = onOpenSubagentSession,
        onToast = onToast,
    )

    JournalAiStudioSettingsSheets(
        state = state,
        showAiStudioControlSheet = orchestrator.showAiStudioControlSheet,
        onShowAiStudioControl = { orchestrator.showAiStudioControlSheet = it },
        showXmlTagRulesSheet = orchestrator.showXmlTagRulesSheet,
        onShowXmlTagRules = { orchestrator.showXmlTagRulesSheet = it },
        onFetchAiStudioConfig = onFetchAiStudioConfig,
        onPatchAiStudioConfig = onPatchAiStudioConfig,
        onSaveXmlTagRules = onSaveXmlTagRules,
        onResetXmlTagRules = onResetXmlTagRules,
    )

    if (orchestrator.showSessionInfoSheet) {
        SessionInfoSheet(
            session = session,
            chatStatus = state.chatStatus,
            subagents = snapshot.subagents,
            environment = state.sessionTelemetry?.environment ?: state.sessionContext?.environment,
            night = night,
            palette = palette,
            onRename = { continuity.showRenameDialog.value = true },
            onOpenCodexPermissions = { orchestrator.showCodexPermissionsSheet = true },
            onOpenAntigravityPermissions = { orchestrator.showAntigravityPermissionsSheet = true },
            onToast = onToast,
            onDismiss = { orchestrator.showSessionInfoSheet = false }
        )
    }

    if (orchestrator.showCodexPermissionsSheet && isCodexSession(session.agent, session.id)) {
        CodexSessionPermissionsSheet(
            sessionId = session.id,
            night = night,
            palette = palette,
            onPermissionsUpdated = {
                onRefreshStatus()
                onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
            },
            onToast = onToast,
            onDismiss = { orchestrator.showCodexPermissionsSheet = false }
        )
    }

    if (orchestrator.showAntigravityPermissionsSheet && isAntigravitySession(session.agent, session.id)) {
        AntigravityPermissionsSheet(
            night = night,
            palette = palette,
            onPermissionsUpdated = {
                onRefreshStatus()
                onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
            },
            onToast = onToast,
            onDismiss = { orchestrator.showAntigravityPermissionsSheet = false }
        )
    }

    JournalAiStudioTurnDialogs(
        sessionId = session.id,
        night = night,
        palette = palette,
        editingAiStudioTurn = orchestrator.editingAiStudioTurn,
        onCloseEdit = { orchestrator.editingAiStudioTurn = null },
        pendingDeleteAiStudioTurn = orchestrator.pendingDeleteAiStudioTurn,
        onCloseDelete = { orchestrator.pendingDeleteAiStudioTurn = null },
        onPerformAiStudioTurnAction = onPerformAiStudioTurnAction,
    )

    continuity.openedAttachment.value?.let { AttachmentPreview(it, resources::attachment) { continuity.openedAttachment.value = null } }
    continuity.openedRichMedia.value?.let { RichMediaLightboxDialog(it, resources) { continuity.openedRichMedia.value = null } }
    continuity.openedReaderRequest.value?.let { readerReq ->
        FileAndDiffReaderSheet(
            request = readerReq,
            paper = true,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { continuity.openedReaderRequest.value = null }
        )
    }
}
