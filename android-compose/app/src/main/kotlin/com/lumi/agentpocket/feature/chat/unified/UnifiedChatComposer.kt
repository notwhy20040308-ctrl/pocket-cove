package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val UNIFIED_COMPOSER_MIN_HIT_DP = 44

/**
 * Single-copy chat composer driven purely by [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 * Unifies capability/submit arbitration, floating/folio chrome containers, accessories, and toolbar actions.
 */
@Composable
internal fun BoxScope.UnifiedChatComposer(
    state: ChatProjection,
    continuity: ChatContinuity,
    onStop: () -> Unit,
    onClearGoal: () -> Unit = {},
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    onSlashModel: () -> Unit,
    onUpdateDraft: (String) -> Unit,
    onClearSteerConflict: () -> Unit,
    onRefreshSession: () -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onPollReceipt: (String) -> Unit,
    session: SessionProjection,
    pureReadingMode: Boolean,
    onHeightChange: (Int) -> Unit,
    canInPlaceEdit: Boolean,
    sendMode: WorkbenchModels.SendActionKind,
    selectSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    submitDraft: (String, WorkbenchModels.SendActionKind) -> Boolean,
    allowsAttachments: Boolean,
    inputText: String,
    activeBanner: ComposerBanner?,
    chromeTuck: ImmersiveChromeBarBinding? = null,
    subagents: SubagentCounts = SubagentCounts(active = 0, total = 0),
    onInputFocusChange: (Boolean) -> Unit = {},
    onToast: (String) -> Unit = {},
    edgeLevel: () -> Int = { 0 },
    maxContentWidth: Dp = Dp.Unspecified,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val padBridge = LocalPadWorkbenchBridge.current
    val typingProbe = rememberPerformanceScreenProbe(chatPerformancePane(padBridge), state.activeSession?.id)
    val sendProbe = rememberPerformanceScreenProbe(chatPerformancePane(padBridge), state.activeSession?.id)
    SideEffect { if (state.sending) sendProbe.applied(true, "composer.sending") }
    val latestSubmitDraft = rememberUpdatedState(submitDraft)
    val submitMeasured: (String, WorkbenchModels.SendActionKind) -> Boolean = remember(sendProbe) {
        { text, kind ->
            sendProbe.begin("composer.send", true)
            val accepted = latestSubmitDraft.value(text, kind)
            if (!accepted) sendProbe.cancel("rejected")
            accepted
        }
    }

    val isLandscapePad = padBridge?.isLandscapePad == true
    val isPadSplit = padBridge?.isSplitActive == true
    // Keep the running progress card visible right above the composer on landscape tablets too (P-2EM/P-2EO),
    // instead of hiding it into the narrow side rail.
    val progressInShell = false
    val night = tokens.night
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val controls = state.sendControls

    // Stable State<Boolean> handle that survives state.activeDraft revisions; never read `.value`
    // in UnifiedChatComposer itself so typing NEVER recomposes GoalTaskStatusCard,
    // StreamingProgressBar, PendingInteractionChatDock, or the glass chrome container.
    val latestActiveDraft = rememberUpdatedState(state.activeDraft)
    val hasDraftTextState = remember(continuity) {
        derivedStateOf { continuity.editorValue(latestActiveDraft.value).text.isNotBlank() }
    }
    val slashState = remember(continuity, session.id) { ComposerSlashStateHolder() }

    val sessionSending = state.sending
    val canWrite = controls.canQueue || controls.canSteer
    val anyUploading = state.pendingAttachments.any { it.state == "uploading" }
    val hasReadyAtt = state.pendingAttachments.any { it.state == "ready" }
    val isReplaying = activeBanner?.kind == ComposerBannerKind.INPLACE_EDIT
    val modeReady = controls.canSend(sendMode, state.pendingAttachments.isNotEmpty())
    val showSteerHint = WorkbenchModels.shouldShowComposerSteerHint(
        sendMode = sendMode,
        controls = controls,
        online = state.connMeta.online,
    )
    val latestUserNode = remember(state.mapData.turns) {
        state.mapData.turns.lastOrNull { it.role == "user" && it.fullText.isNotBlank() }
    }
    val canPauseRunningNow = session.writable && state.connMeta.online &&
        SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus) == SessionCapabilities.StopAction.INTERRUPT_TURN

    val latestPauseAndEdit = rememberUpdatedState(onPauseAndEditLastInput)
    val latestUserTextState = rememberUpdatedState(latestUserNode?.fullText.orEmpty())
    val triggerPauseAndEdit: () -> Unit = remember(continuity, session.id) {
        {
            latestPauseAndEdit.value(null, latestUserTextState.value) { restoredText ->
                continuity.composerBanner.value = ComposerBanner(
                    sessionId = session.id,
                    kind = ComposerBannerKind.RE_EDIT,
                    turn = PocketModels.TurnNode().apply {
                        role = "user"
                        fullText = restoredText
                        status = "cancelled"
                    },
                )
            }
        }
    }
    val onEditQueuedStable: (QueuedOperationItem) -> Unit = remember(continuity, session.id) {
        { item ->
            latestPauseAndEdit.value(item.operationId, item.text) { restoredText ->
                continuity.composerBanner.value = ComposerBanner(
                    sessionId = session.id,
                    kind = ComposerBannerKind.RE_EDIT,
                    turn = PocketModels.TurnNode().apply {
                        role = "user"
                        fullText = restoredText
                        status = "cancelled"
                    },
                )
            }
        }
    }
    val onOpenAttachSheetStable: () -> Unit = remember(continuity) {
        { continuity.showAttachSheet.value = true }
    }
    val onOpenRunProgressStable: () -> Unit = remember(continuity) {
        { continuity.showRunProgressSheet.value = true }
    }
    val onOpenSubagentsStable: () -> Unit = remember(continuity) {
        { continuity.showSubagentsSheet.value = true }
    }
    val onOpenSessionInfoStable: () -> Unit = remember(continuity) {
        { continuity.chatPanels.sessionInfo = true }
    }

    val widthCapModifier = when {
        isLandscapePad && !isPadSplit -> Modifier.widthIn(max = 760.dp)
        maxContentWidth != Dp.Unspecified -> Modifier.widthIn(max = maxContentWidth)
        else -> Modifier
    }

    val reduceMotion = LocalReduceMotion.current
    AnimatedVisibility(
        visible = !pureReadingMode,
        enter = if (reduceMotion) fadeIn(tween(80)) else fadeIn() + slideInVertically { it / 2 },
        exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth(),
    ) {
        DisposableEffect(typingProbe, session.id) {
            onDispose { typingProbe.cancel() }
        }
        UnifiedComposerAutoFocusEffect(
            continuity = continuity,
            pureReadingMode = pureReadingMode,
        )
        val appContext = LocalContext.current.applicationContext
        val haptics = LocalHapticFeedback.current
        val tierScope = rememberCoroutineScope()
        val densityCacheKey = remember(appContext, session.id) {
            val sid = session.id.trim()
            if (sid.isEmpty()) "" else "${PairedHostRegistry.activeId(appContext)}:$sid"
        }
        val chromeDensityRev by ChatChromeDensityBus.revision.collectAsState()
        var chromeDensity by remember(densityCacheKey) {
            mutableStateOf(
                ChatChromeDensityBus.cachedOrNull(densityCacheKey) ?: ChatChromeDensitySnapshot(
                    scope = ChatChromeDensityScope.DEFAULT,
                    topTier = ChatTopBarDensityTier.DEFAULT,
                    bottomTier = RunProgressDensityTier.DEFAULT,
                ),
            )
        }
        LaunchedEffect(densityCacheKey, session.id, chromeDensityRev) {
            if (session.id.isBlank()) return@LaunchedEffect
            val cached = ChatChromeDensityBus.cachedOrNull(densityCacheKey)
            if (cached != null) {
                chromeDensity = cached
            } else {
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        PocketStore(appContext).use { store ->
                            ChatChromeDensityPolicy.readSnapshot(store, session.id)
                        }
                    }.getOrNull()
                }
                if (loaded != null) {
                    ChatChromeDensityBus.seedIfAbsent(densityCacheKey, loaded)
                    chromeDensity = loaded
                }
            }
        }
        val runProgressTier = chromeDensity.bottomTier
        val updateRunProgressTier: (RunProgressDensityTier) -> Unit = remember(densityCacheKey, session.id, appContext, tierScope) {
            { next ->
                val current = chromeDensity
                if (current.bottomTier != next) {
                    val isGlobal = current.scope == ChatChromeDensityScope.GLOBAL_SYNC
                    val optimistic = current.copy(
                        bottomTier = next,
                        epoch = if (isGlobal) current.epoch + 1L else current.epoch,
                    )
                    chromeDensity = optimistic
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    ChatChromeDensityBus.publish(densityCacheKey, optimistic, invalidateOthers = isGlobal)
                    if (session.id.isNotBlank()) {
                        tierScope.launch(Dispatchers.IO) {
                            runCatching {
                                PocketStore(appContext).use { store ->
                                    ChatChromeDensityPolicy.writeBottomTier(store, session.id, next)
                                }
                            }
                        }
                    }
                }
            }
        }

        val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
        val goalCardState = resolveGoalTaskCardState(
            sessionId = session.id,
            chatStatus = state.chatStatus,
            sessionStatus = state.activeSession?.status,
            streamCursorNotice = state.streamCursorNotice,
            runProgress = state.runProgress,
            planSteps = state.planSteps,
            receiptGroups = slashReceipts,
            sessionSubagentCounts = subagents,
            sessionGoal = state.sessionGoal,
            liveTools = state.liveTools,
            queuedCount = state.queuedOperations.size,
        )
        val fusedRuntimeLip: FusedRuntimeLipSpec? = if (isLandscapePad) {
            null
        } else {
            val microRunningLabel = stringResource(R.string.chat_progress_micro_running)
            val microBackgroundLabel = stringResource(R.string.chat_progress_micro_background)
            val microGoalLabel = stringResource(R.string.chat_progress_micro_goal)
            val compacting = state.runProgress?.isCompacting == true && state.runProgress.pendingApproval == null && !state.streamCursorNotice.requiresAttention
            val streamActive = state.chatStatus in setOf("running", "waiting", "streaming", "in_progress")
            val hasBackgroundTasks = !streamActive && RunProgressModels.hasActiveBackgroundTasks(state.runProgress, state.liveTools)
            val timer = state.runProgress?.primaryWaitTimer
            val action = progressActivities(state.runProgress, state.liveTools).runningAction()
            val hasCursorNotice = state.streamCursorNotice.requiresAttention
            val streamNeedsAttention = hasCursorNotice || state.runProgress?.pendingApproval != null
            val goalNeedsAttention = streamNeedsAttention || goalCardState.goalStatusRaw in setOf("blocked", "failed")

            when {
                goalCardState.active -> {
                    val eff = RunProgressDensityTier.resolveEffectiveTier(
                        preferred = runProgressTier,
                        needsAttention = goalNeedsAttention,
                        hasExpandableContent = true,
                    )
                    if (eff == RunProgressDensityTier.MICRO_PILL) {
                        val token = when {
                            goalCardState.totalSteps > 0 -> "${goalCardState.doneSteps}/${goalCardState.totalSteps}"
                            goalCardState.activeSubagentCount > 0 -> "✦ ${goalCardState.activeSubagentCount}"
                            action != null -> action
                            else -> localizedRunPhaseLabel(state.runProgress?.phase).ifBlank { microGoalLabel }
                        }
                        FusedRuntimeLipSpec(
                            timer = timer.takeUnless { compacting },
                            compacting = compacting,
                            sessionId = session.id,
                            isGoal = true,
                            tokenText = if (compacting) stringResource(R.string.compact_short) else token,
                            turnStartedAt = if (compacting) state.runProgress?.compactionAnchor() else state.sessionGoal?.startedAt?.ifBlank { null } ?: state.runProgress?.turnStartedAt,
                            isRunning = compacting || goalCardState.isRunning || goalCardState.waitingOnSubagents,
                            progressFraction = goalCardState.stepProgressFraction,
                            canShowStop = canPauseRunningNow && goalCardState.isRunning,
                        )
                    } else {
                        null
                    }
                }
                !goalCardState.suppressStreamingProgressBar && (compacting || streamActive || hasBackgroundTasks || hasCursorNotice || timer != null) -> {
                    val eff = RunProgressDensityTier.resolveEffectiveTier(
                        preferred = runProgressTier,
                        needsAttention = streamNeedsAttention,
                        hasExpandableContent = true,
                    )
                    if (eff == RunProgressDensityTier.MICRO_PILL) {
                        val effectiveSteps = progressSteps(state.runProgress, state.planSteps)
                        val doneSteps = effectiveSteps.count { it.isDone }
                        val activeSubagents = state.runProgress?.subagents.orEmpty().count { it.isWorking }
                        val phaseLabel = localizedRunPhaseLabel(state.runProgress?.phase)
                        val token = when {
                            effectiveSteps.isNotEmpty() -> "$doneSteps/${effectiveSteps.size}"
                            activeSubagents > 0 -> "✦ $activeSubagents"
                            action != null -> action
                            phaseLabel.isNotBlank() -> phaseLabel.take(8)
                            hasBackgroundTasks -> microBackgroundLabel
                            else -> microRunningLabel
                        }
                        val progressFrac = if (effectiveSteps.isNotEmpty()) {
                            (doneSteps.toFloat() / effectiveSteps.size.toFloat()).coerceIn(0f, 1f)
                        } else {
                            null
                        }
                        FusedRuntimeLipSpec(
                            timer = timer.takeUnless { compacting },
                            compacting = compacting,
                            sessionId = session.id,
                            isGoal = false,
                            tokenText = if (compacting) stringResource(R.string.compact_short) else token,
                            turnStartedAt = state.runProgress?.compactionAnchor(),
                            isRunning = compacting || streamActive || hasBackgroundTasks,
                            progressFraction = progressFrac,
                            canShowStop = canPauseRunningNow && streamActive,
                        )
                    } else {
                        null
                    }
                }
                else -> null
            }
        }

        val accessoriesAndEditor: @Composable ColumnScope.() -> Unit = {
            if (state.runProgress == null) {
                CompactSettlement(session.id, state.recentCompaction, slashReceipts)
            }
            UnifiedComposerAccessories(
                sessionId = session.id,
                sessionAgent = session.agent,
                sessionWritable = session.writable,
                sessionBackgroundActive = session.backgroundActive,
                sessionBackgroundTaskCount = session.backgroundTaskCount,
                continuity = continuity,
                canInPlaceEdit = canInPlaceEdit,
                activeBanner = activeBanner,
                pendingAttachments = state.pendingAttachments,
                chatStatus = state.chatStatus,
                sessionStatus = state.activeSession?.status,
                streamCursorStatus = state.streamCursorStatus,
                streamCursorNotice = state.streamCursorNotice,
                runProgress = state.runProgress,
                planSteps = state.planSteps,
                sessionGoal = state.sessionGoal,
                goalCardState = goalCardState,
                runProgressTier = runProgressTier,
                onRunProgressTierChange = updateRunProgressTier,
                liveTools = state.liveTools,
                queuedOperations = state.queuedOperations,
                busyQueuedOperations = state.busyQueuedOperations,
                steerConflict = state.steerConflict,
                controls = controls,
                online = state.connMeta.online,
                subagents = subagents,
                showSteerHint = showSteerHint,
                canPauseRunningNow = canPauseRunningNow,
                hasReadyAtt = hasReadyAtt,
                hasDraftTextState = hasDraftTextState,
                isLandscapePad = isLandscapePad,
                isPadSplit = isPadSplit,
                progressInShell = progressInShell,
                tokens = tokens,
                provider = provider,
                onRetryAttachment = onRetryAttachment,
                onRemoveAttachment = onRemoveAttachment,
                onStop = onStop,
                onClearGoal = onClearGoal,
                onClearSteerConflict = onClearSteerConflict,
                onRefreshSession = onRefreshSession,
                onPromoteQueued = onPromoteQueued,
                onEditQueued = onEditQueuedStable,
                onCancelQueuedOnly = onCancelQueuedOnly,
                onPollReceipt = onPollReceipt,
                onToast = onToast,
                triggerPauseAndEdit = triggerPauseAndEdit,
                onOpenFullProgress = onOpenRunProgressStable,
                onOpenSubagents = onOpenSubagentsStable,
                onOpenSessionInfo = onOpenSessionInfoStable,
            )

            UnifiedComposerSlashSlotHost(
                state = state,
                session = session,
                continuity = continuity,
                paper = !tokens.capabilities.floatingChrome,
                onUpdateDraft = onUpdateDraft,
                onSlashModel = onSlashModel,
                sendMode = sendMode,
                submitMeasured = submitMeasured,
                hasDraftTextState = hasDraftTextState,
                sessionSending = sessionSending,
                anyUploading = anyUploading,
                hasReadyAtt = hasReadyAtt,
                isReplaying = isReplaying,
                modeReady = modeReady,
                holder = slashState,
            )

            UnifiedComposerInputBar(
                sourceSessionId = session.id,
                attachments = state.pendingAttachments,
                continuity = continuity,
                activeDraftState = latestActiveDraft,
                onUpdateDraft = onUpdateDraft,
                typingProbe = typingProbe,
                sendProbe = sendProbe,
                slashState = slashState,
                hasDraftTextState = hasDraftTextState,
                controls = controls,
                sendMode = sendMode,
                selectSendMode = selectSendMode,
                submitMeasured = submitMeasured,
                allowsAttachments = allowsAttachments,
                hasAttachments = state.pendingAttachments.isNotEmpty(),
                hasReadyAtt = hasReadyAtt,
                sessionSending = sessionSending,
                anyUploading = anyUploading,
                isReplaying = isReplaying,
                modeReady = modeReady,
                sessionWritable = session.writable,
                sessionArchived = session.archived,
                online = state.connMeta.online,
                canWrite = canWrite,
                canPauseRunningNow = canPauseRunningNow,
                isLandscapePad = isLandscapePad,
                tokens = tokens,
                provider = provider,
                inkMain = inkMain,
                inkSub = inkSub,
                edgeLevel = edgeLevel,
                onOpenAttachSheet = onOpenAttachSheetStable,
                onDraftEditor = onDraftEditor,
                onStop = onStop,
                onInputFocusChange = onInputFocusChange,
                fusedRuntimeLip = fusedRuntimeLip,
                onExpandFusedRuntimeLip = { updateRunProgressTier(RunProgressDensityTier.SUMMARY_BAR) },
            )
        }

        val composerContainer: @Composable () -> Unit = {
            if (tokens.capabilities.floatingChrome) {
                Box(
                    contentAlignment = Alignment.BottomCenter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .onSizeChanged { onHeightChange(it.height) }
                        .padding(
                            horizontal = tokens.metrics.chromeHorizontalMargin,
                            vertical = if (isLandscapePad) 4.dp else 8.dp,
                        ),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .then(widthCapModifier)
                            .fillMaxWidth(),
                        content = accessoriesAndEditor,
                    )
                }
            } else {
                Box(
                    contentAlignment = Alignment.BottomCenter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { mod -> with(provider) { mod.chromeBarSurface(tokens = tokens, topBar = false, focused = false, edgeLevel = edgeLevel) } }
                        .onSizeChanged { onHeightChange(it.height) },
                ) {
                    Column(
                        modifier = Modifier
                            .then(widthCapModifier)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                            .padding(
                                start = 12.dp,
                                end = 12.dp,
                                bottom = if (isLandscapePad) 4.dp else 8.dp,
                            ),
                    ) {
                        provider.ChromeDivider(tokens)
                        Spacer(Modifier.height(if (isLandscapePad) 3.dp else 6.dp))
                        accessoriesAndEditor()
                    }
                }
            }
        }

        if (chromeTuck != null) {
            ImmersiveTuckableChromeBar(binding = chromeTuck, content = composerContainer)
        } else {
            composerContainer()
        }
    }
}

@Composable
private fun UnifiedComposerAutoFocusEffect(
    continuity: ChatContinuity,
    pureReadingMode: Boolean,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val pendingAutoFocus = continuity.pendingAutoFocusComposer.value
    LaunchedEffect(pureReadingMode, pendingAutoFocus) {
        if (!pureReadingMode && pendingAutoFocus) {
            try {
                delay(60L)
                val focused = runCatching {
                    continuity.composerFocus.requestFocus()
                    true
                }.getOrDefault(false)
                if (!focused) {
                    delay(60L)
                    runCatching { continuity.composerFocus.requestFocus() }
                }
                keyboardController?.show()
            } finally {
                continuity.pendingAutoFocusComposer.value = false
            }
        }
    }
}

@Stable
private class ComposerSlashStateHolder {
    var handlesSubmit by mutableStateOf(false)
    var paletteVisible by mutableStateOf(false)
    var triggerEnabled by mutableStateOf(false)
    var keyModifier by mutableStateOf<Modifier>(Modifier)
    var latestSubmit: () -> Unit = {}
    var latestOnTriggerSlash: () -> Unit = {}
}

@Composable
private fun UnifiedComposerAccessories(
    sessionId: String,
    sessionAgent: String,
    sessionWritable: Boolean,
    sessionBackgroundActive: Boolean,
    sessionBackgroundTaskCount: Int,
    continuity: ChatContinuity,
    canInPlaceEdit: Boolean,
    activeBanner: ComposerBanner?,
    pendingAttachments: List<ComposerAttachment>,
    chatStatus: String,
    sessionStatus: String?,
    streamCursorStatus: String,
    streamCursorNotice: StreamCursorNoticeKind,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    sessionGoal: RunProgressModels.RunGoal?,
    goalCardState: GoalTaskCardState,
    runProgressTier: RunProgressDensityTier,
    onRunProgressTierChange: (RunProgressDensityTier) -> Unit,
    liveTools: List<LiveToolActivity>,
    queuedOperations: List<QueuedOperationItem>,
    busyQueuedOperations: Map<String, String>,
    steerConflict: String?,
    controls: WorkbenchModels.SendControlMatrix,
    online: Boolean,
    subagents: SubagentCounts,
    showSteerHint: Boolean,
    canPauseRunningNow: Boolean,
    hasReadyAtt: Boolean,
    hasDraftTextState: State<Boolean>,
    isLandscapePad: Boolean,
    isPadSplit: Boolean,
    progressInShell: Boolean,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onStop: () -> Unit,
    onClearGoal: () -> Unit,
    onClearSteerConflict: () -> Unit,
    onRefreshSession: () -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit,
    onToast: (String) -> Unit,
    triggerPauseAndEdit: () -> Unit,
    onOpenFullProgress: () -> Unit,
    onOpenSubagents: () -> Unit,
    onOpenSessionInfo: () -> Unit,
) {
    val night = tokens.night
    val palette = tokens.palette
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val accessoryWidthMod = if (isLandscapePad && !isPadSplit) {
        Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 6.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    Column(modifier = accessoryWidthMod) {
        LocalHandoffDraftSlot.current(sessionId)
        UnifiedComposerDraftBanner(
            continuity = continuity,
            canInPlaceEdit = canInPlaceEdit,
            activeBanner = activeBanner,
        )
        UnifiedComposerAttachmentStrip(
            attachments = pendingAttachments,
            onRetryAttachment = onRetryAttachment,
            onRemoveAttachment = onRemoveAttachment,
        )

        PendingInteractionChatDock(
            sessionId = sessionId,
            night = night,
            palette = palette,
            paper = !tokens.capabilities.floatingChrome,
            onToast = onToast,
        )

        if (goalCardState.active) {
            GoalTaskStatusCard(
                sessionId = sessionId,
                cardState = goalCardState,
                timers = runProgress?.activeWaitTimers.orEmpty(),
                compaction = runProgress?.compaction,
                needsAttention = streamCursorNotice.requiresAttention || runProgress?.pendingApproval != null,
                turnStartedAt = if (runProgress?.isCompacting == true) runProgress.compactionAnchor() else sessionGoal?.startedAt?.ifBlank { null } ?: runProgress?.turnStartedAt,
                paper = !tokens.capabilities.floatingChrome,
                night = night,
                palette = palette,
                onOpenFullProgress = onOpenFullProgress,
                onOpenSubagents = onOpenSubagents,
                canStopAndEdit = canPauseRunningNow,
                onStopAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null,
                onStopTurn = if (canPauseRunningNow) onStop else null,
                onClearGoal = onClearGoal,
                expandRequestNonce = continuity.goalCardExpandNonce.intValue,
                compact = isLandscapePad,
                showElapsed = !progressInShell,
                externalTier = runProgressTier,
                onExternalTierChange = onRunProgressTierChange,
                renderMicroPillExternally = isLandscapePad,
            )
        }
        PocketChatDivSlot(
            slotId = POCKET_DIV_SLOT_CHAT_COMPOSER_ABOVE,
            sessionId = sessionId,
            platform = sessionAgent,
            chatStatus = chatStatus,
            sessionWritable = sessionWritable,
            backgroundActive = sessionBackgroundActive,
            backgroundTaskCount = sessionBackgroundTaskCount,
            runProgress = runProgress,
            subagents = subagents,
            tokens = tokens,
            onOpenProgress = onOpenFullProgress,
            onOpenSubagents = onOpenSubagents,
            onOpenSessionInfo = onOpenSessionInfo,
            onRefreshStatus = onRefreshSession,
            onToast = onToast,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
        )

        val progressNeedsAttention = streamCursorNotice.requiresAttention ||
            runProgress?.pendingApproval != null
        if ((!progressInShell && !goalCardState.suppressStreamingProgressBar) ||
            (isLandscapePad && progressNeedsAttention)
        ) {
            UnifiedComposerStreamingProgressHost(
                sessionId = sessionId,
                platform = sessionAgent,
                chatStatus = chatStatus,
                streamCursorStatus = streamCursorStatus,
                runProgress = runProgress,
                liveTools = liveTools,
                planSteps = planSteps,
                night = night,
                palette = palette,
                isLandscapePad = isLandscapePad,
                canPauseRunningNow = canPauseRunningNow,
                hasReadyAtt = hasReadyAtt,
                hasDraftTextState = hasDraftTextState,
                showCompactElapsed = !progressInShell,
                streamCursorNotice = streamCursorNotice,
                runProgressTier = runProgressTier,
                onRunProgressTierChange = onRunProgressTierChange,
                onOpenFullSheet = onOpenFullProgress,
                onStop = onStop,
            )
        }

        AnimatedVisibility(visible = !steerConflict.isNullOrBlank()) {
            steerConflict?.let { conflictMsg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .heightIn(min = UNIFIED_COMPOSER_MIN_HIT_DP.dp)
                        .let { mod ->
                            with(provider) {
                                mod.floatingOverlaySurface(
                                    tokens = tokens,
                                    tint = tokens.colors.warn,
                                    shape = tokens.shapes.input,
                                )
                            }
                        }
                        .padding(start = 11.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Text(
                        text = conflictMsg,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.warn,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = UNIFIED_COMPOSER_MIN_HIT_DP.dp)
                            .clip(tokens.shapes.chip)
                            .clickable {
                                onClearSteerConflict()
                                onRefreshSession()
                            }
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_refresh_status),
                            fontSize = 11.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                    }
                }
            }
        }

        if (queuedOperations.isNotEmpty()) {
            QueuedMessagesTray(
                items = queuedOperations,
                canCancelQueued = controls.canCancelQueued,
                supportsSteer = controls.steerDeclared,
                busyOperations = busyQueuedOperations,
                writable = sessionWritable,
                online = online,
                night = night,
                palette = palette,
                onPromoteQueued = onPromoteQueued,
                onEditQueued = onEditQueued,
                onCancelQueuedOnly = onCancelQueuedOnly,
                onPollReceipt = onPollReceipt,
            )
        }

        AnimatedVisibility(
            visible = showSteerHint,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val hintMod = if (tokens.capabilities.floatingChrome) {
                Modifier
                    .padding(bottom = 6.dp)
                    .let { mod -> with(provider) { mod.floatingOverlaySurface(tokens, tokens.colors.warn) } }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            } else {
                Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 5.dp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = hintMod,
            ) {
                Box(
                    modifier = Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(tokens.colors.warn.copy(alpha = 0.90f)),
                )
                Text(
                    text = controls.steerReason,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UnifiedComposerStreamingProgressHost(
    sessionId: String,
    platform: String,
    chatStatus: String,
    streamCursorStatus: String,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity>,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    isLandscapePad: Boolean,
    canPauseRunningNow: Boolean,
    hasReadyAtt: Boolean,
    hasDraftTextState: State<Boolean>,
    showCompactElapsed: Boolean,
    streamCursorNotice: StreamCursorNoticeKind,
    runProgressTier: RunProgressDensityTier,
    onRunProgressTierChange: (RunProgressDensityTier) -> Unit,
    onOpenFullSheet: () -> Unit,
    onStop: () -> Unit,
) {
    val stopTurnAction = if (!isLandscapePad && canPauseRunningNow) {
        val hasDraftOrAtt = hasDraftTextState.value || hasReadyAtt
        if (hasDraftOrAtt) onStop else null
    } else {
        null
    }
    StreamingProgressBar(
        sessionId = sessionId,
        platform = platform,
        chatStatus = chatStatus,
        streamCursorStatus = streamCursorStatus,
        runProgress = runProgress,
        liveTools = liveTools,
        planSteps = planSteps,
        night = night,
        palette = palette,
        onOpenFullSheet = onOpenFullSheet,
        onPauseAndEdit = null,
        onStopTurn = stopTurnAction,
        streamCursorNotice = streamCursorNotice,
        compact = isLandscapePad,
        showCompactElapsed = showCompactElapsed,
        externalTier = runProgressTier,
        onExternalTierChange = onRunProgressTierChange,
        renderMicroPillExternally = isLandscapePad,
    )
}

/**
 * Restartable `Unit`-returning host isolating [SlashComposerSlot] (whose non-Unit [SlashInput]
 * return value would otherwise subscribe the entire composer body to slash/editor reads).
 */
@Composable
private fun UnifiedComposerSlashSlotHost(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    paper: Boolean,
    onUpdateDraft: (String) -> Unit,
    onSlashModel: () -> Unit,
    sendMode: WorkbenchModels.SendActionKind,
    submitMeasured: (String, WorkbenchModels.SendActionKind) -> Boolean,
    hasDraftTextState: State<Boolean>,
    sessionSending: Boolean,
    anyUploading: Boolean,
    hasReadyAtt: Boolean,
    isReplaying: Boolean,
    modeReady: Boolean,
    holder: ComposerSlashStateHolder,
) {
    val hasDraftText = hasDraftTextState.value
    val canSubmitNow = !sessionSending && !anyUploading && (hasDraftText || hasReadyAtt)
    val messageEnabled = canSubmitNow && if (isReplaying) {
        session.writable && state.connMeta.online && hasDraftText
    } else {
        modeReady
    }
    val latestSubmitMeasured by rememberUpdatedState(submitMeasured)
    val latestSendMode by rememberUpdatedState(sendMode)
    val latestActiveDraft by rememberUpdatedState(state.activeDraft)
    val latestMessageEnabled by rememberUpdatedState(messageEnabled)
    val sendLiteral = remember(continuity) {
        {
            latestSubmitMeasured(continuity.editorValue(latestActiveDraft).text, latestSendMode)
            Unit
        }
    }
    val slash = SlashComposerSlot(
        state = state,
        session = session,
        continuity = continuity,
        paper = paper,
        edit = onUpdateDraft,
        model = onSlashModel,
        sendLiteral = sendLiteral,
        canSendLiteral = messageEnabled,
    )
    SideEffect {
        holder.latestSubmit = slash.submit
        holder.latestOnTriggerSlash = slash.onTriggerSlash
        if (holder.handlesSubmit != slash.handlesSubmit) {
            holder.handlesSubmit = slash.handlesSubmit
        }
        if (holder.paletteVisible != slash.paletteVisible) {
            holder.paletteVisible = slash.paletteVisible
        }
        if (holder.triggerEnabled != slash.triggerEnabled) {
            holder.triggerEnabled = slash.triggerEnabled
        }
        val nextKeyMod = if (slash.handlesSubmit) slash.keyModifier else Modifier
        if (holder.keyModifier != nextKeyMod) {
            holder.keyModifier = nextKeyMod
        }
    }
    DisposableEffect(continuity, session.id, holder) {
        val submitFn: () -> Boolean = {
            val sendEnabled = latestMessageEnabled || holder.handlesSubmit
            when {
                !sendEnabled -> false
                holder.handlesSubmit -> {
                    holder.latestSubmit()
                    true
                }
                else -> latestSubmitMeasured(continuity.editorValue(latestActiveDraft).text, latestSendMode)
            }
        }
        val slashOpenFn: () -> Boolean = { holder.paletteVisible }
        continuity.submitComposerDraft = submitFn
        continuity.isSlashMenuOpen = slashOpenFn
        onDispose {
            if (continuity.submitComposerDraft === submitFn) continuity.submitComposerDraft = null
            if (continuity.isSlashMenuOpen === slashOpenFn) continuity.isSlashMenuOpen = null
        }
    }
}

@Composable
private fun UnifiedComposerInputBar(
    sourceSessionId: String,
    attachments: List<ComposerAttachment>,
    continuity: ChatContinuity,
    activeDraftState: State<WorkbenchModels.SessionDraft>,
    onUpdateDraft: (String) -> Unit,
    typingProbe: PerformanceScreenProbe,
    sendProbe: PerformanceScreenProbe,
    slashState: ComposerSlashStateHolder,
    hasDraftTextState: State<Boolean>,
    controls: WorkbenchModels.SendControlMatrix,
    sendMode: WorkbenchModels.SendActionKind,
    selectSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    submitMeasured: (String, WorkbenchModels.SendActionKind) -> Boolean,
    allowsAttachments: Boolean,
    hasAttachments: Boolean,
    hasReadyAtt: Boolean,
    sessionSending: Boolean,
    anyUploading: Boolean,
    isReplaying: Boolean,
    modeReady: Boolean,
    sessionWritable: Boolean,
    sessionArchived: Boolean,
    online: Boolean,
    canWrite: Boolean,
    canPauseRunningNow: Boolean,
    isLandscapePad: Boolean,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    inkMain: androidx.compose.ui.graphics.Color,
    inkSub: androidx.compose.ui.graphics.Color,
    edgeLevel: () -> Int,
    onOpenAttachSheet: () -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    onStop: () -> Unit,
    onInputFocusChange: (Boolean) -> Unit,
    fusedRuntimeLip: FusedRuntimeLipSpec? = null,
    onExpandFusedRuntimeLip: () -> Unit = {},
) {
    var composerFocused by remember { mutableStateOf(false) }
    val latestOnInputFocusChange = rememberUpdatedState(onInputFocusChange)
    val onFieldFocusChanged: (Boolean) -> Unit = remember {
        { focused ->
            composerFocused = focused
            latestOnInputFocusChange.value(focused)
        }
    }

    val inputFieldDesc = stringResource(R.string.chat_composer_input_desc)
    val attachDesc = stringResource(R.string.chat_composer_attach_desc)
    val slashDesc = stringResource(R.string.chat_composer_slash_desc)
    val expandEditorDesc = stringResource(R.string.chat_composer_expand_editor_desc)
    val interruptTurnDesc = stringResource(R.string.chat_composer_interrupt_turn_desc)
    val sendBtnDesc = when {
        isReplaying -> stringResource(R.string.chat_composer_replay_inplace_desc)
        sendMode == WorkbenchModels.SendActionKind.STEER -> stringResource(R.string.chat_composer_send_steer_desc)
        else -> stringResource(R.string.chat_composer_send_queue_desc)
    }
    val readOnlyOrOfflinePlaceholder = stringResource(
        when {
            !online -> R.string.chat_composer_offline_draft
            sessionArchived -> R.string.chat_composer_archived_session
            else -> R.string.chat_composer_readonly_session
        },
    )

    // Editor + toolbar: compact single-row horizontal bar on Landscape Pad, classic 2-row stack on Phone
    val leftTools: @Composable () -> Unit = {
        if (allowsAttachments) {
            UnifiedComposerToolButton(
                tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.ATTACH)),
                desc = attachDesc,
                tokens = tokens,
                provider = provider,
                clickEnabled = controls.canQueue,
                active = false,
                danger = false,
                compact = isLandscapePad,
                onClick = onOpenAttachSheet,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = if (controls.canQueue) inkMain else inkSub.copy(alpha = 0.42f),
                    modifier = Modifier.size(if (isLandscapePad) 18.dp else ComposerToolbarMetrics.ADD_ICON_SIZE_DP.dp),
                )
            }
        }

        UnifiedComposerSlashButton(
            slashState = slashState,
            desc = slashDesc,
            tokens = tokens,
            provider = provider,
            inkMain = inkMain,
            inkSub = inkSub,
            isLandscapePad = isLandscapePad,
        )

        UnifiedComposerToolButton(
            tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.EXPAND_EDITOR)),
            desc = expandEditorDesc,
            tokens = tokens,
            provider = provider,
            clickEnabled = true,
            active = false,
            danger = false,
            compact = isLandscapePad,
            onClick = { onDraftEditor(true) },
        ) {
            ComposerExpandIcon(
                tint = inkMain,
                modifier = Modifier.size(if (isLandscapePad) 15.dp else ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp),
            )
        }
    }

    val hostIndex = LocalHostHubController.current.index
    if (continuity.showDeviceSendSheet.value &&
        hostIndex.hosts.size > 1 &&
        LocalPadWorkbenchBridge.current?.paneSlot != PadPaneSlot.SECONDARY
    ) {
        DeviceSendSheet(
            hostIndex,
            sourceSessionId,
            continuity.editorValue(activeDraftState.value).text,
            attachments,
        ) {
            continuity.showDeviceSendSheet.value = false
        }
    }

    val rightTools: @Composable () -> Unit = {
        UnifiedSendModeSelector(
            controls = controls,
            selected = sendMode,
            hasAttachments = hasAttachments,
            tokens = tokens,
            onSelect = selectSendMode,
        )

        UnifiedComposerSendStopAction(
            continuity = continuity,
            activeDraftState = activeDraftState,
            slashState = slashState,
            hasDraftTextState = hasDraftTextState,
            hasReadyAtt = hasReadyAtt,
            sessionSending = sessionSending,
            anyUploading = anyUploading,
            isReplaying = isReplaying,
            modeReady = modeReady,
            sessionWritable = sessionWritable,
            online = online,
            canPauseRunningNow = canPauseRunningNow,
            isLandscapePad = isLandscapePad,
            sendMode = sendMode,
            sendProbe = sendProbe,
            interruptTurnDesc = interruptTurnDesc,
            sendBtnDesc = sendBtnDesc,
            tokens = tokens,
            provider = provider,
            inkSub = inkSub,
            onStop = onStop,
            submitMeasured = submitMeasured,
        )
    }

    if (isLandscapePad) {
        // Single pure centered Creation Island: buttons stay anchored at the bottom baseline
        // so multi-line text expands upward cleanly with 100% left-right symmetry (P-2FA).
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(
                    if (tokens.capabilities.floatingChrome) {
                        with(provider) { Modifier.chromeBarSurface(tokens = tokens, topBar = false, focused = composerFocused, edgeLevel = edgeLevel) }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    } else {
                        Modifier.padding(vertical = 2.dp)
                    },
                ),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leftTools()
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (!tokens.capabilities.floatingChrome) {
                            with(provider) { Modifier.inputFieldSurface(tokens, composerFocused) }
                        } else {
                            Modifier
                        },
                    )
                    .graphicsLayer {},
            ) {
                UnifiedComposerTextFieldLeaf(
                    continuity = continuity,
                    activeDraftState = activeDraftState,
                    onUpdateDraft = onUpdateDraft,
                    typingProbe = typingProbe,
                    slashState = slashState,
                    canWrite = canWrite,
                    readOnlyOrOfflinePlaceholder = readOnlyOrOfflinePlaceholder,
                    inputFieldDesc = inputFieldDesc,
                    tokens = tokens,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    isLandscapePad = true,
                    onFocusChanged = onFieldFocusChanged,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rightTools()
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (tokens.capabilities.floatingChrome) {
                        with(provider) { Modifier.chromeBarSurface(tokens = tokens, topBar = false, focused = composerFocused, edgeLevel = edgeLevel) }
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (fusedRuntimeLip != null) {
                ComposerFusedRuntimeLip(
                    spec = fusedRuntimeLip,
                    tokens = tokens,
                    hasDraftTextState = hasDraftTextState,
                    hasReadyAtt = hasReadyAtt,
                    onExpandToL2 = onExpandFusedRuntimeLip,
                    onStopTurn = onStop,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (!tokens.capabilities.floatingChrome) {
                            with(provider) { Modifier.inputFieldSurface(tokens, composerFocused) }
                        } else {
                            Modifier
                        },
                    )
                    .graphicsLayer {},
            ) {
                UnifiedComposerTextFieldLeaf(
                    continuity = continuity,
                    activeDraftState = activeDraftState,
                    onUpdateDraft = onUpdateDraft,
                    typingProbe = typingProbe,
                    slashState = slashState,
                    canWrite = canWrite,
                    readOnlyOrOfflinePlaceholder = readOnlyOrOfflinePlaceholder,
                    inputFieldDesc = inputFieldDesc,
                    tokens = tokens,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    isLandscapePad = false,
                    hasFusedTopLip = fusedRuntimeLip != null,
                    onFocusChanged = onFieldFocusChanged,
                )
            }

            // Single-row bottom toolbar: [+][/][⤢] ... [SendMode] [Stop/Send]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (tokens.capabilities.floatingChrome) ComposerToolbarMetrics.TOOLBAR_HORIZONTAL_PADDING_DP.dp else 0.dp,
                        vertical = if (tokens.capabilities.floatingChrome) ComposerToolbarMetrics.TOOLBAR_VERTICAL_PADDING_DP.dp else 4.dp,
                    ),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    leftTools()
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    rightTools()
                }
            }
        }
    }
}

@Composable
private fun UnifiedComposerSlashButton(
    slashState: ComposerSlashStateHolder,
    desc: String,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    inkMain: androidx.compose.ui.graphics.Color,
    inkSub: androidx.compose.ui.graphics.Color,
    isLandscapePad: Boolean,
) {
    val triggerEnabled = slashState.triggerEnabled
    val paletteVisible = slashState.paletteVisible
    val onClick = remember(slashState) { { slashState.latestOnTriggerSlash() } }
    UnifiedComposerToolButton(
        tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SLASH)),
        desc = desc,
        tokens = tokens,
        provider = provider,
        clickEnabled = triggerEnabled,
        active = paletteVisible,
        danger = false,
        compact = isLandscapePad,
        onClick = onClick,
    ) {
        Text(
            text = "/",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = if (isLandscapePad) 15.sp else 17.sp,
            lineHeight = 17.sp,
            color = when {
                paletteVisible -> tokens.colors.onAccent
                !triggerEnabled -> inkSub.copy(alpha = 0.40f)
                else -> inkMain
            },
        )
    }
}

@Composable
private fun UnifiedComposerSendStopAction(
    continuity: ChatContinuity,
    activeDraftState: State<WorkbenchModels.SessionDraft>,
    slashState: ComposerSlashStateHolder,
    hasDraftTextState: State<Boolean>,
    hasReadyAtt: Boolean,
    sessionSending: Boolean,
    anyUploading: Boolean,
    isReplaying: Boolean,
    modeReady: Boolean,
    sessionWritable: Boolean,
    online: Boolean,
    canPauseRunningNow: Boolean,
    isLandscapePad: Boolean,
    sendMode: WorkbenchModels.SendActionKind,
    sendProbe: PerformanceScreenProbe,
    interruptTurnDesc: String,
    sendBtnDesc: String,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    inkSub: androidx.compose.ui.graphics.Color,
    onStop: () -> Unit,
    submitMeasured: (String, WorkbenchModels.SendActionKind) -> Boolean,
) {
    val hasDraftText = hasDraftTextState.value
    val hasDraftOrAtt = hasDraftText || hasReadyAtt
    val showMorphStop = canPauseRunningNow && !hasDraftOrAtt && !isReplaying
    val canSubmitNow = !sessionSending && !anyUploading && hasDraftOrAtt
    val messageEnabled = canSubmitNow && if (isReplaying) {
        sessionWritable && online && hasDraftText
    } else {
        modeReady
    }
    val handlesSlashSubmit = slashState.handlesSubmit
    val sendEnabled = messageEnabled || handlesSlashSubmit
    val sendDrawModifier = remember(sendProbe) { Modifier.performanceDraw(sendProbe) }

    if (showMorphStop || (isLandscapePad && canPauseRunningNow)) {
        UnifiedComposerToolButton(
            tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.STOP_TURN)),
            desc = interruptTurnDesc,
            tokens = tokens,
            provider = provider,
            clickEnabled = true,
            active = true,
            danger = true,
            compact = isLandscapePad,
            onClick = onStop,
        ) {
            Box(
                modifier = Modifier
                    .size(ComposerToolbarMetrics.STOP_GLYPH_SIZE_DP.dp)
                    .clip(RoundedCornerShape(2.5.dp))
                    .background(tokens.colors.onAccent),
            )
        }
    }
    if (!showMorphStop) {
        UnifiedComposerToolButton(
            tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SEND_MESSAGE)),
            desc = sendBtnDesc,
            tokens = tokens,
            provider = provider,
            modifier = sendDrawModifier,
            clickEnabled = sendEnabled,
            active = sendEnabled,
            danger = false,
            compact = isLandscapePad,
            onClick = {
                if (slashState.handlesSubmit) {
                    slashState.latestSubmit()
                } else {
                    submitMeasured(continuity.editorValue(activeDraftState.value).text, sendMode)
                }
            },
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Send,
                contentDescription = null,
                tint = if (sendEnabled) tokens.colors.onAccent else inkSub.copy(alpha = 0.44f),
                modifier = Modifier.size(if (isLandscapePad) 16.dp else ComposerToolbarMetrics.SEND_ICON_SIZE_DP.dp),
            )
        }
    }
}

@Composable
private fun UnifiedComposerTextFieldLeaf(
    continuity: ChatContinuity,
    activeDraftState: State<WorkbenchModels.SessionDraft>,
    onUpdateDraft: (String) -> Unit,
    typingProbe: PerformanceScreenProbe,
    slashState: ComposerSlashStateHolder,
    canWrite: Boolean,
    readOnlyOrOfflinePlaceholder: String,
    inputFieldDesc: String,
    tokens: UiSkinTokens,
    inkMain: androidx.compose.ui.graphics.Color,
    inkSub: androidx.compose.ui.graphics.Color,
    isLandscapePad: Boolean,
    hasFusedTopLip: Boolean = false,
    onFocusChanged: (Boolean) -> Unit,
) {
    val editorValue = continuity.editorValue(activeDraftState.value)
    SideEffect { typingProbe.applied(editorValue.text, "composer.text") }
    val latestOnUpdateDraft = rememberUpdatedState(onUpdateDraft)
    val latestOnFocusChanged = rememberUpdatedState(onFocusChanged)
    val editInput: (TextFieldValue) -> Unit = remember(continuity, typingProbe, activeDraftState) {
        { nextValue ->
            val draft = activeDraftState.value
            if (nextValue.text != continuity.editorValue(draft).text) {
                typingProbe.begin("composer.type", nextValue.text)
            }
            continuity.edit(nextValue, draft, latestOnUpdateDraft.value)
        }
    }
    val handlesSlashSubmit = slashState.handlesSubmit
    val resolvedKeyboardOptions = remember(handlesSlashSubmit) {
        if (handlesSlashSubmit) KeyboardOptions(imeAction = ImeAction.Go) else KeyboardOptions.Default
    }
    val resolvedKeyboardActions = remember(slashState) {
        KeyboardActions(onGo = { slashState.latestSubmit() })
    }
    val resolvedTextStyle = remember(inkMain, tokens.typography.bodyFont, isLandscapePad) {
        TextStyle(
            color = inkMain,
            fontFamily = tokens.typography.bodyFont,
            fontSize = if (isLandscapePad) 14.sp else 15.sp,
            lineHeight = if (isLandscapePad) 19.sp else 21.sp,
        )
    }
    val resolvedCursorBrush = remember(tokens.colors.sealAccent) { SolidColor(tokens.colors.sealAccent) }
    val typingDrawModifier = remember(typingProbe) { Modifier.performanceDraw(typingProbe) }
    val semanticsModifier = remember(inputFieldDesc) {
        Modifier.semantics { contentDescription = inputFieldDesc }
    }
    val focusModifier = remember {
        Modifier.onFocusChanged { focusState ->
            latestOnFocusChanged.value(focusState.isFocused)
        }
    }
    val decorationPaddingModifier = remember(isLandscapePad, hasFusedTopLip, tokens.capabilities.floatingChrome) {
        if (isLandscapePad) {
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 7.dp)
                .heightIn(min = 22.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (tokens.capabilities.floatingChrome) 16.dp else 12.dp,
                    end = if (tokens.capabilities.floatingChrome) 16.dp else 12.dp,
                    top = if (hasFusedTopLip) 5.dp else if (tokens.capabilities.floatingChrome) 9.dp else 10.dp,
                    bottom = if (tokens.capabilities.floatingChrome) 3.dp else 10.dp,
                )
                .heightIn(min = if (tokens.capabilities.floatingChrome) 26.dp else 24.dp)
        }
    }
    BasicTextField(
        value = editorValue,
        onValueChange = editInput,
        keyboardOptions = resolvedKeyboardOptions,
        keyboardActions = resolvedKeyboardActions,
        minLines = 1,
        maxLines = if (isLandscapePad) 4 else 5,
        textStyle = resolvedTextStyle,
        cursorBrush = resolvedCursorBrush,
        modifier = Modifier
            .then(typingDrawModifier)
            .focusRequester(continuity.composerFocus)
            .fillMaxWidth()
            .then(semanticsModifier)
            .then(slashState.keyModifier)
            .then(focusModifier),
        decorationBox = { innerTextField ->
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = decorationPaddingModifier,
            ) {
                if (!canWrite && editorValue.text.isEmpty()) {
                    Text(
                        text = readOnlyOrOfflinePlaceholder,
                        fontSize = if (isLandscapePad) 13.sp else 13.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                        color = inkSub,
                        maxLines = if (isLandscapePad) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerTextField()
            }
        },
    )
}

@Composable
private fun UnifiedComposerToolButton(
    tooltipText: String,
    desc: String,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    clickEnabled: Boolean,
    active: Boolean,
    danger: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable BoxScope.() -> Unit,
) {
    val hitSize = if (compact) 36.dp else UNIFIED_COMPOSER_MIN_HIT_DP.dp
    val visualSize = if (compact) 32.dp else ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp
    ComposerMicroTooltipAnchor(
        tooltipText = tooltipText,
        paper = !tokens.capabilities.floatingChrome,
        night = tokens.night,
        palette = tokens.palette,
        clickEnabled = clickEnabled,
        onClick = onClick,
        modifier = modifier
            .size(hitSize)
            .semantics { contentDescription = desc },
    ) { _ ->
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(visualSize)
                .clip(tokens.shapes.control)
                .let { mod ->
                    with(provider) {
                        mod.toolbarButtonSurface(
                            tokens = tokens,
                            active = active,
                            danger = danger,
                        )
                    }
                },
            content = icon,
        )
    }
}

@Composable
private fun UnifiedSendModeSelector(
    controls: WorkbenchModels.SendControlMatrix,
    selected: WorkbenchModels.SendActionKind,
    hasAttachments: Boolean,
    tokens: UiSkinTokens,
    onSelect: (WorkbenchModels.SendActionKind) -> Unit,
) {
    SendModeChoices(
        controls = controls,
        selected = selected,
        hasAttachments = hasAttachments,
        night = tokens.night,
        accent = tokens.colors.accent,
        palette = tokens.palette,
        floating = false,
        onSelect = onSelect,
    )
}
