package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog

/**
 * AgentPocket v1.0.0 Modern Crystal Glass Chat + Long-Session Outline + Re-Edit/Quote + 2D Archipelago Map.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ArchipelagoChatScreen(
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
    val night = state.nightMode
    val palette = state.themePalette
    var inspectedTurn by continuity.inspectedTurn
    var showRenameDialog by continuity.showRenameDialog
    var showSubagentsSheet by continuity.showSubagentsSheet
    var showRunProgressSheet by continuity.showRunProgressSheet
    val topChromeController = rememberImmersiveChromeBarController(session.id)
    val bottomChromeController = rememberImmersiveChromeBarController(session.id)
    var openedAttachment by continuity.openedAttachment
    var openedRichMedia by continuity.openedRichMedia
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

    val surfaces = if (state.useMapMode) GlassChatSurfaces else LocalChatSurfaces.current
    val paper = surfaces.isPaperSurface
    val bgBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop()
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var composerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val fullscreenImmersive = LocalFullscreenModeController.current.enabled
    val applyStatusFadeMask = ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive
    )
    val effectiveStatusTopDp = ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive
    ).dp
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val imeBottomDp = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val systemBottomDp = maxOf(navBottomDp, imeBottomDp)
    val topBarPadDp = if (topBarHeightPx > 0) with(density) { topBarHeightPx.toDp() } else effectiveStatusTopDp + 96.dp
    // ArchipelagoChatComposer measures height inside .navigationBarsPadding().imePadding(),
    // so add systemBottomDp here to keep bottomContentPadding & bottom scrim exact.
    val composerPadDp = if (composerHeightPx > 0) {
        systemBottomDp + with(density) { composerHeightPx.toDp() }
    } else {
        systemBottomDp + 116.dp
    }
    val reduceMotion = LocalReduceMotion.current
    val animatedTopContentPadding by animateDpAsState(
        targetValue = when {
            pureReadingMode -> effectiveStatusTopDp + 14.dp
            chromeState.isTopTucked -> effectiveStatusTopDp + 12.dp
            inChatSearch.open && !state.useMapMode -> topBarPadDp + 64.dp
            else -> topBarPadDp + 6.dp
        },
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "archipelagoStreamTopPad",
    )
    val animatedBottomContentPadding by animateDpAsState(
        targetValue = when {
            pureReadingMode -> navBottomDp + 24.dp
            chromeState.isBottomTucked -> navBottomDp + 12.dp
            else -> composerPadDp + 10.dp
        },
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "archipelagoStreamBottomPad",
    )
    val topEdgeCompact = pureReadingMode || chromeState.isTopTucked
    val bottomEdgeCompact = pureReadingMode || chromeState.isBottomTucked
    val edgeArcStageProgress by animateFloatAsState(
        targetValue = if (continuity.edgeArcStageEngaged.value) 1f else 0f,
        animationSpec = if (reduceMotion) tween(durationMillis = 80, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "archipelagoEdgeArcStageProgress",
    )
    val editResendAppendOnlyToast = stringResource(R.string.chat_turn_edit_resend_append_only_toast)
    val triggerReEdit: (PocketModels.TurnNode) -> Unit = { node ->
        val transition = orchestrator.startReEdit(node)
        if (transition is ChatReEditTransition.EnterBanner && !transition.banner.inPlace) {
            onToast(editResendAppendOnlyToast)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Layer A + B: Atmospheric Backdrop + Full-Bleed Scrolling Chat / Map
        // Skip full-screen contentBackdrop capture in pureReadingMode (no floating docks to refract)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (pureReadingMode || paper) Modifier else Modifier.layerBackdrop(contentBackdrop))
        ) {
            if (paper) JournalBackdrop(night) else DreamyStaticBackdrop(
                nightMode = night,
                palette = palette,
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(bgBackdrop)
            )
            CompositionLocalProvider(
                LocalBgBackdrop provides bgBackdrop,
                LocalContentBackdrop provides null
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (paper || state.useMapMode || !applyStatusFadeMask) Modifier else Modifier.statusBarContentFadeMask(statusTopDp))
                        .edgeArcStageBackdrop(edgeArcStageProgress, reduceMotion = reduceMotion)
                ) {
                    if (state.useMapMode) {
                        OrganicArchipelagoCanvas(
                            mapData = state.mapData,
                            resources = resources,
                            nightMode = night,
                            streamingActive = state.chatStatus == "running" || state.chatStatus == "waiting",
                            hasOlder = state.hasOlderMessages,
                            loadingHistory = state.loadingHistory,
                            loadingHistoryHint = state.loadingHistoryHint,
                            justSentNonce = state.justSentNonce,
                            onLoadOlder = onLoadOlder,
                            onTurnTap = { inspectedTurn = it },
                            isSecondarySession = snapshot.isSecondarySession,
                            sessionRunning = snapshot.sessionRunning,
                            liveProgressTitle = snapshot.subagentLiveTitle,
                            liveProgressDetail = snapshot.subagentLiveDetail,
                            onOpenSubagents = openSubagentDashboard
                        )
                    } else {
                        VerticalMarkdownStream(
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
                            topContentPadding = animatedTopContentPadding,
                            bottomContentPadding = animatedBottomContentPadding,
                            onLoadOlder = onLoadOlder,
                            onTurnTap = { inspectedTurn = it },
                            onViewProcess = { onOpenProcess(it.id) },
                            onReEditTurn = { if (!continuity.edgeArcActive.value) triggerReEdit(it) },
                            onQuoteTurn = { if (!continuity.edgeArcActive.value) orchestrator.startQuote(it) },
                            onImageTap = { openedAttachment = it },
                            onRichMediaTap = { openedRichMedia = it },
                            onOpenExternalLink = openExternalLink,
                            onOpenMarkdownDoc = { continuity.openedReaderRequest.value = it },
                            isSecondarySession = snapshot.isSecondarySession,
                            sessionRunning = snapshot.sessionRunning,
                            liveProgressTitle = snapshot.subagentLiveTitle,
                            liveProgressDetail = snapshot.subagentLiveDetail,
                            onOpenSubagents = openSubagentDashboard
                        )
                    }
                }
            }
        }

        // Layer C: Floating Real-Time Liquid Glass Header & Composer (refract scrolling chat messages!)
        CompositionLocalProvider(
            LocalBgBackdrop provides bgBackdrop,
            LocalIndication provides if (paper) LocalIndication.current else GlassChromeIndication(if (night) Color.Black else Color.White),
            LocalContentBackdrop provides if (pureReadingMode || paper) null else contentBackdrop
        ) {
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

            // Official iOS 26 Progressive Scroll Edge Effect (Liquid Glass only — above stream, below floating chrome)
            if (!paper && !state.useMapMode && applyStatusFadeMask) {
                ProgressiveScrollEdgeTop(
                    statusTopDp = statusTopDp,
                    compact = topEdgeCompact,
                    night = night,
                    palette = palette
                )
            }

            ArchipelagoChatTopBar(
                state = state,
                continuity = continuity,
                onBack = onBack,
                onToggleNight = onToggleNight,
                onCyclePalette = onCyclePalette,
                onCycleStreamPace = onCycleStreamPace,
                onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                onToggleMapMode = onToggleMapMode,
                onToggleLandscape = onToggleLandscape,
                onOpenSettings = onOpenSettings,
                onOpenAppUpdate = onOpenAppUpdate,
                onStop = onStop,
                onSessionMenu = onSessionMenu,
                onFetchOutline = onFetchOutline,
                onFetchModelSettings = onFetchModelSettings,
                onFetchAiStudioConfig = onFetchAiStudioConfig,
                onRefreshStatus = onRefreshStatus,
                session = session,
                paper = paper,
                surfaces = surfaces,
                pureReadingMode = pureReadingMode,
                onReadingModeChange = orchestrator::setPureReadingMode,
                onHeightChange = { topBarHeightPx = it },
                statusTopDp = statusTopDp,
                hasModelSettings = snapshot.hasModelSettings,
                onOpenSessionInfo = { orchestrator.showSessionInfoSheet = true },
                onOpenSearch = {
                    if (chromeState.isTopTucked) orchestrator.untuckTop()
                    inChatSearch.onOpen()
                },
                onOpenAiStudioControls = { orchestrator.showAiStudioControlSheet = true },
                onOpenCodexPermissions = { orchestrator.showCodexPermissionsSheet = true },
                onOpenAntigravityPermissions = { orchestrator.showAntigravityPermissionsSheet = true },
                onOpenXmlTagRules = { orchestrator.showXmlTagRulesSheet = true },
                subagents = snapshot.subagents,
                chromeTuck = topChromeBinding,
            )

            androidx.compose.animation.AnimatedVisibility(
                visible = inChatSearch.open && !pureReadingMode && !state.useMapMode,
                enter = androidx.compose.animation.fadeIn(tween(120)) + androidx.compose.animation.expandVertically(),
                exit = androidx.compose.animation.fadeOut(tween(100)) + androidx.compose.animation.shrinkVertically(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = if (chromeState.isTopTucked) effectiveStatusTopDp + 4.dp else topBarPadDp)
            ) {
                ChatInChatSearchBar(
                    query = inChatSearch.query,
                    localMatchesCount = inChatSearch.localMatches.size,
                    activeMatchIndex = inChatSearch.activeMatchIndex,
                    remoteSearch = state.chatMessageSearch,
                    loadedMessageIds = inChatSearch.loadedMessageIds,
                    hasOlderMessages = state.hasOlderMessages,
                    offlineDemoMode = state.offlineDemoMode,
                    paper = paper,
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

            // Matching iOS 26 bottom scroll-edge feather so scrolling messages dissolve gracefully
            // behind the nav gesture pill when tucked while keeping composer refraction alive when expanded.
            if (!paper && !state.useMapMode) {
                ProgressiveScrollEdgeBottom(
                    baseHeightDp = if (bottomEdgeCompact) navBottomDp else composerPadDp,
                    compact = bottomEdgeCompact,
                    night = night,
                    palette = palette
                )
            }

            ArchipelagoChatComposer(
                onSlashModel = { continuity.openSlashModel(state, onFetchModelSettings) {
                    onFetchAiStudioConfig()
                    orchestrator.showAiStudioControlSheet = true
                } },
                state = state,
                continuity = continuity,
                onStop = onStop,
                onRetryAttachment = onRetryAttachment,
                onRemoveAttachment = onRemoveAttachment,
                onDraftEditor = onDraftEditor,
                onUpdateDraft = onUpdateDraft,
                onClearSteerConflict = onClearSteerConflict,
                onRefreshSession = onRefreshSession,
                onPromoteQueued = onPromoteQueued,
                onCancelQueuedOnly = onCancelQueuedOnly,
                onPauseAndEditLastInput = onPauseAndEditLastInput,
                onPollReceipt = onPollReceipt,
                session = session,
                paper = paper,
                surfaces = surfaces,
                pureReadingMode = pureReadingMode,
                onHeightChange = { composerHeightPx = it },
                canInPlaceEdit = snapshot.canInPlaceEdit,
                sendMode = snapshot.effectiveSendMode,
                selectSendMode = selectSendMode,
                submitDraft = orchestrator::submitDraft,
                allowsAttachments = snapshot.allowsAttachments,
                inputText = snapshot.inputText,
                activeBanner = orchestrator.activeComposerBanner,
                chromeTuck = bottomChromeBinding,
                subagents = snapshot.subagents,
                onInputFocusChange = orchestrator::setComposerFocused,
                onToast = onToast,
            )

            ImmersiveChromeEarTab(
                slot = ChromeTuckSlot.TOP,
                side = chromeState.topSide,
                visible = !pureReadingMode && !state.useMapMode,
                paper = paper,
                night = night,
                palette = palette,
                controller = topChromeController,
                onRestore = orchestrator::untuckTop,
            )
            ImmersiveChromeEarTab(
                slot = ChromeTuckSlot.BOTTOM,
                side = chromeState.bottomSide,
                visible = !pureReadingMode && !state.useMapMode,
                paper = paper,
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
            ArchipelagoOutlineSheet(
                state = state,
                continuity = continuity,
                onToggleMapMode = onToggleMapMode,
                onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
                onLoadOlder = onLoadOlder,
                onJump = orchestrator::requestJumpToMessage,
            )
        }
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

    if (showRunProgressSheet) {
        RunProgressDetailSheet(
            platform = session.agent,
            chatStatus = state.chatStatus,
            snapshot = state.runProgress ?: state.lastCompletedRunProgress,
            liveTools = state.liveTools,
            planSteps = state.planSteps,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { showRunProgressSheet = false },
            onOpenFileDiff = { activityId, child ->
                continuity.openedReaderRequest.value = ReaderSheetRequest.ToolChildDiff(
                    sessionId = session.id,
                    activityId = activityId,
                    childId = child.id,
                    fileName = child.target.orEmpty().ifBlank { child.id },
                    op = child.fileOpWireValue(),
                    added = child.added,
                    removed = child.removed
                )
            }
        )
    }

    ArchipelagoTurnSheet(
        state = state,
        resources = resources,
        continuity = continuity,
        onPauseAndEditLastInput = onPauseAndEditLastInput,
        onSkipPendingOp = onSkipPendingOp,
        onPerformAiStudioTurnAction = onPerformAiStudioTurnAction,
        onPollReceipt = onPollReceipt,
        onOpenProcess = onOpenProcess,
        onToast = onToast,
        session = session,
        canInPlaceEdit = snapshot.canInPlaceEdit,
        onEditAiStudioTurn = { orchestrator.editingAiStudioTurn = it },
        onDeleteAiStudioTurn = { orchestrator.pendingDeleteAiStudioTurn = it },
        startReEdit = { triggerReEdit(it) },
        startQuote = { orchestrator.startQuote(it) },
    )

    ArchipelagoModelSheets(
        state = state,
        continuity = continuity,
        onFetchModelSettings = onFetchModelSettings,
        onSaveModelSettings = onSaveModelSettings,
        onRefreshStatus = onRefreshStatus,
        onFetchSessionTelemetry = onFetchSessionTelemetry,
        onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
        onSelectFixtureScenario = onSelectFixtureScenario,
        onToast = onToast,
        hasModelSettings = snapshot.hasModelSettings,
    )

    ArchipelagoDraftSheets(
        state = state,
        continuity = continuity,
        onPickAttachment = onPickAttachment,
        onRetryAttachment = onRetryAttachment,
        onRemoveAttachment = onRemoveAttachment,
        onDraftEditor = onDraftEditor,
        onUpdateDraft = onUpdateDraft,
        sendMode = snapshot.effectiveSendMode,
        selectSendMode = selectSendMode,
        submitDraft = orchestrator::submitDraft,
        allowsAttachments = snapshot.allowsAttachments,
    )

    if (showRenameDialog) {
        var alias by remember { mutableStateOf(session.displayTitle) }
        LocalizedAlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(stringResource(R.string.chat_rename_dialog_title)) },
            text = { OutlinedTextField(value = alias, onValueChange = { alias = it }, singleLine = true, placeholder = { Text(stringResource(R.string.chat_rename_placeholder)) }) },
            confirmButton = { TextButton(onClick = { showRenameDialog = false; onRename(alias) }) { Text(stringResource(R.string.common_save)) } },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    if (showSubagentsSheet) {
        SubagentInspectorSheet(
            parentSessionId = session.id,
            resources = resources,
            night = night,
            palette = palette,
            onOpenAsChat = { child ->
                showSubagentsSheet = false
                onOpenSubagentSession(child)
            },
            onToast = onToast,
            onDismiss = { showSubagentsSheet = false }
        )
    }

    if (orchestrator.showAiStudioControlSheet) {
        AiStudioControlSheet(
            config = state.aiStudioConfig,
            loading = state.aiStudioConfigLoading,
            saving = state.aiStudioConfigSaving,
            night = night,
            palette = palette,
            onRefresh = onFetchAiStudioConfig,
            onSave = { before, after ->
                onPatchAiStudioConfig(before, after) { ok ->
                    if (ok) orchestrator.showAiStudioControlSheet = false
                }
            },
            onOpenTagRules = {
                orchestrator.showAiStudioControlSheet = false
                orchestrator.showXmlTagRulesSheet = true
            },
            onDismiss = { orchestrator.showAiStudioControlSheet = false }
        )
    }

    if (orchestrator.showXmlTagRulesSheet) {
        XmlTagRulesSheet(
            rules = state.xmlTagRules,
            night = night,
            palette = palette,
            onSave = { nextRules ->
                onSaveXmlTagRules(nextRules)
                orchestrator.showXmlTagRulesSheet = false
            },
            onResetDefaults = onResetXmlTagRules,
            onDismiss = { orchestrator.showXmlTagRulesSheet = false }
        )
    }

    if (orchestrator.showSessionInfoSheet) {
        SessionInfoSheet(
            session = session,
            chatStatus = state.chatStatus,
            subagents = snapshot.subagents,
            environment = state.sessionTelemetry?.environment ?: state.sessionContext?.environment,
            night = night,
            palette = palette,
            onRename = { showRenameDialog = true },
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

    orchestrator.editingAiStudioTurn?.let { (remoteIdx, turnNode) ->
        AiStudioEditTurnDialog(
            turnIndex = remoteIdx,
            initialText = turnNode.fullText,
            role = turnNode.role,
            submitting = orchestrator.submittingAiStudioAction,
            night = night,
            palette = palette,
            onConfirm = { editedText ->
                orchestrator.submittingAiStudioAction = true
                onPerformAiStudioTurnAction(AiStudioTurnAction.EDIT, remoteIdx, editedText) { ok ->
                    orchestrator.submittingAiStudioAction = false
                    if (ok) orchestrator.editingAiStudioTurn = null
                }
            },
            onDismiss = { if (!orchestrator.submittingAiStudioAction) orchestrator.editingAiStudioTurn = null }
        )
    }

    orchestrator.pendingDeleteAiStudioTurn?.let { (remoteIdx, turnNode) ->
        val roleLabel = stringResource(if (turnNode.role == "user") R.string.chat_delete_role_message else R.string.chat_delete_role_reply)
        val preview = PocketModels.truncate(turnNode.fullText.replace('\n', ' '), 60)
        LocalizedAlertDialog(
            onDismissRequest = { orchestrator.pendingDeleteAiStudioTurn = null },
            title = { Text(stringResource(R.string.chat_delete_turn_title, remoteIdx + 1)) },
            text = {
                Text(
                    text = stringResource(R.string.chat_delete_turn_body, roleLabel, preview),
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    orchestrator.pendingDeleteAiStudioTurn = null
                    onPerformAiStudioTurnAction(AiStudioTurnAction.DELETE, remoteIdx, null) {}
                }) {
                    Text(stringResource(R.string.chat_confirm_delete), color = DreamColors.Danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { orchestrator.pendingDeleteAiStudioTurn = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    openedAttachment?.let { AttachmentPreview(it, resources::attachment) { openedAttachment = null } }
    openedRichMedia?.let { RichMediaLightboxDialog(it, resources) { openedRichMedia = null } }
    continuity.openedReaderRequest.value?.let { readerReq ->
        FileAndDiffReaderSheet(
            request = readerReq,
            paper = paper,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { continuity.openedReaderRequest.value = null }
        )
    }
}
