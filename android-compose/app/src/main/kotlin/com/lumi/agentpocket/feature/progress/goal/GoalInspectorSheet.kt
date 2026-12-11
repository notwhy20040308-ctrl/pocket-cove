package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ChatGoalInspectorHost(
    state: ChatProjection,
    snapshot: ChatPortSnapshot,
    continuity: ChatContinuity,
    onSend: (String, String) -> Boolean,
    onStop: () -> Unit,
    onClearGoal: () -> Unit = {},
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onUpdateDraft: (String) -> Unit,
) {
    if (!continuity.showGoalInspectorSheet.value) return
    val session = snapshot.session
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
    val canClearGoalNow = goalCardState.active
    val canStartGoalNow = state.connMeta.online && session.writable && !state.sending
    val startDisabledReason = when {
        !state.connMeta.online -> GoalStartDisabledReason.OFFLINE
        !session.writable -> GoalStartDisabledReason.READ_ONLY
        else -> GoalStartDisabledReason.NONE
    }
    GoalInspectorSheet(
        sessionId = session.id,
        cardState = goalCardState,
        runProgress = state.runProgress ?: state.lastCompletedRunProgress,
        planSteps = state.planSteps,
        night = state.nightMode,
        palette = state.themePalette,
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
                val latestUserText = state.mapData.turns.lastOrNull {
                    it.role == "user" && it.fullText.isNotBlank()
                }?.fullText.orEmpty()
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
        canClearGoal = canClearGoalNow,
        clearingGoal = state.clearingSessionGoal,
        onClearGoal = if (canClearGoalNow) onClearGoal else null,
        onDismiss = { continuity.showGoalInspectorSheet.value = false }
    )
}

@Composable
internal fun GoalInspectorSheet(
    sessionId: String,
    cardState: GoalTaskCardState,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    pastGoals: List<RunProgressModels.RunGoal> = emptyList(),
    sessionGoal: RunProgressModels.RunGoal? = null,
    canStartGoal: Boolean = false,
    startDisabledReason: GoalStartDisabledReason = GoalStartDisabledReason.NONE,
    onStartGoal: ((String) -> Boolean)? = null,
    canStopAndEdit: Boolean = false,
    onStopAndEdit: (() -> Unit)? = null,
    onStopGoal: (() -> Unit)? = null,
    canClearGoal: Boolean = false,
    clearingGoal: Boolean = false,
    onClearGoal: (() -> Unit)? = null,
    goalStartedAt: String? = null,
    onDismiss: () -> Unit
) {
    ChatInspectorBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        entry = ChatInspectorEntry.Goal
    ) {
        GoalInspectorContent(
            sessionId = sessionId,
            cardState = cardState,
            runProgress = runProgress,
            planSteps = planSteps,
            night = night,
            palette = palette,
            pastGoals = pastGoals,
            sessionGoal = sessionGoal,
            canStartGoal = canStartGoal,
            startDisabledReason = startDisabledReason,
            onStartGoal = onStartGoal,
            canStopAndEdit = canStopAndEdit,
            onStopAndEdit = onStopAndEdit,
            onStopGoal = onStopGoal,
            canClearGoal = canClearGoal,
            clearingGoal = clearingGoal,
            onClearGoal = onClearGoal,
            goalStartedAt = goalStartedAt,
            onDismiss = onDismiss,
            embeddedInDock = false
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalInspectorContent(
    sessionId: String,
    cardState: GoalTaskCardState,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    pastGoals: List<RunProgressModels.RunGoal> = emptyList(),
    sessionGoal: RunProgressModels.RunGoal? = null,
    canStartGoal: Boolean = false,
    startDisabledReason: GoalStartDisabledReason = GoalStartDisabledReason.NONE,
    onStartGoal: ((String) -> Boolean)? = null,
    canStopAndEdit: Boolean = false,
    onStopAndEdit: (() -> Unit)? = null,
    onStopGoal: (() -> Unit)? = null,
    canClearGoal: Boolean = false,
    clearingGoal: Boolean = false,
    onClearGoal: (() -> Unit)? = null,
    goalStartedAt: String? = null,
    onDismiss: () -> Unit = {},
    embeddedInDock: Boolean = false,
    modifier: Modifier = Modifier
) {
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val editorial = !skinTokens.capabilities.floatingChrome
    val visual = remember(skinTokens, theme) {
        resolveGoalInspectorVisualSpec(tokens = skinTokens, theme = theme)
    }
    val cardShape: Shape = RoundedCornerShape(visual.cornerRadiusDp.dp)
    val inputShape: Shape = RoundedCornerShape(if (editorial) 6.dp else 12.dp)
    val pillShape: Shape = if (editorial) RoundedCornerShape(4.dp) else CircleShape
    val actionShape: Shape = if (editorial) RoundedCornerShape(6.dp) else CircleShape

    val isGoalActive = cardState.active
    val steps = remember(isGoalActive, runProgress?.steps, planSteps) {
        if (isGoalActive) progressSteps(runProgress, planSteps) else emptyList()
    }
    val subagents = runProgress?.subagents.orEmpty()
    val resolvedPastGoals = remember(isGoalActive, sessionGoal, runProgress, pastGoals) {
        resolveGoalInspectorPastGoals(
            activeGoalMode = isGoalActive,
            sessionGoal = sessionGoal,
            runProgress = runProgress,
            sessionPastGoals = pastGoals
        )
    }
    val turnStartedAt = goalStartedAt?.ifBlank { null } ?: runProgress?.turnStartedAt

    var draftGoalText by rememberSaveable(sessionId) { mutableStateOf("") }
    var pastSectionExpanded by rememberSaveable(sessionId) { mutableStateOf(false) }
    var showClearConfirmDialog by remember(sessionId) { mutableStateOf(false) }

    val statusText = when {
        !isGoalActive -> stringResource(R.string.goal_status_inactive)
        cardState.submitting -> stringResource(R.string.chat_goal_mode_submitting_title)
        cardState.goalStatusRaw == "paused" -> stringResource(R.string.goal_status_paused)
        cardState.goalStatusRaw == "blocked" -> stringResource(R.string.goal_status_blocked)
        cardState.waitingOnSubagents && cardState.activeSubagentCount > 1 ->
            stringResource(R.string.goal_status_waiting_subagents_count, cardState.activeSubagentCount)
        cardState.waitingOnSubagents -> stringResource(R.string.goal_status_waiting_subagents)
        else -> stringResource(R.string.goal_status_active)
    }

    val sheetTitle = stringResource(
        if (isGoalActive) R.string.goal_inspector_title else R.string.goal_inspector_idle_title
    )
    val titleText = cardState.goalTitle.ifBlank { stringResource(R.string.goal_inspector_title) }
    val closeDesc = stringResource(R.string.goal_inspector_close_desc)
    val headerMarkColor = if (isGoalActive) visual.accentColor else theme.colors.inkSecondary
    val scrollState = rememberScrollState()
    val showRail by remember(scrollState) {
        derivedStateOf {
            val overflow = scrollState.maxValue
            overflow != Int.MAX_VALUE && ScrollStateFastScrollMath.shouldShow(overflow)
        }
    }
    val showStopAndEdit = isGoalActive && canStopAndEdit && onStopAndEdit != null
    val showStopGoal = isGoalActive && onStopGoal != null && (cardState.isRunning || canStopAndEdit)
    val showClearGoal = isGoalActive && canClearGoal && onClearGoal != null
    val showActionRow = !embeddedInDock || showStopAndEdit || showStopGoal || showClearGoal

    Box(
        modifier = modifier
            .then(
                if (embeddedInDock) {
                    Modifier.fillMaxSize().imePadding()
                } else {
                    Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(
                    start = 18.dp,
                    end = if (showRail) 26.dp else 18.dp,
                    top = if (embeddedInDock) 12.dp else 4.dp,
                    bottom = 18.dp
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Masthead Header: geometric target mark + title + status pill + optional 44dp close button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Canvas(modifier = Modifier.size(18.dp)) {
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    drawCircle(
                        color = headerMarkColor.copy(alpha = 0.28f),
                        radius = size.minDimension * 0.48f,
                        center = center,
                        style = Stroke(width = 1.dp.toPx())
                    )
                    drawCircle(
                        color = headerMarkColor,
                        radius = size.minDimension * 0.34f,
                        center = center,
                        style = Stroke(width = 1.35.dp.toPx())
                    )
                    drawCircle(
                        color = headerMarkColor,
                        radius = size.minDimension * 0.145f,
                        center = center
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = sheetTitle,
                        fontSize = 16.sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = theme.colors.inkPrimary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(if (isGoalActive) visual.badgeBg else visual.insetBg)
                                .border(
                                    width = 0.75.dp,
                                    color = if (isGoalActive) visual.accentColor.copy(alpha = 0.45f) else visual.cardBorder,
                                    shape = pillShape
                                )
                                .padding(horizontal = 7.dp, vertical = 2.5.dp)
                        ) {
                            Text(
                                text = statusText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isGoalActive) visual.badgeInk else theme.colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (isGoalActive && !turnStartedAt.isNullOrBlank()) {
                            GoalInspectorElapsedBadge(turnStartedAt, pillShape, visual.insetBg, theme.colors.inkSecondary)
                        }
                    }
                }
                if (!embeddedInDock) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(pillShape)
                            .semantics { contentDescription = closeDesc }
                            .clickable(role = Role.Button, onClick = onDismiss)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = theme.colors.inkSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (isGoalActive) {
                GoalInspectorActiveSections(
                    cardState = cardState,
                    titleText = titleText,
                    steps = steps,
                    subagents = subagents,
                    resolvedPastGoals = resolvedPastGoals,
                    pastSectionExpanded = pastSectionExpanded,
                    onTogglePastExpanded = { pastSectionExpanded = !pastSectionExpanded },
                    theme = theme,
                    visual = visual,
                    paper = editorial,
                    night = night,
                    cardShape = cardShape,
                    pillShape = pillShape
                )
            } else {
                GoalInspectorIdleSections(
                    draftGoalText = draftGoalText,
                    onDraftGoalTextChange = { draftGoalText = it },
                    canStartGoal = canStartGoal,
                    startDisabledReason = startDisabledReason,
                    onStartGoal = onStartGoal,
                    onDismiss = if (embeddedInDock) ({}) else onDismiss,
                    resolvedPastGoals = resolvedPastGoals,
                    theme = theme,
                    visual = visual,
                    paper = editorial,
                    night = night,
                    cardShape = cardShape,
                    inputShape = inputShape,
                    pillShape = pillShape,
                    actionShape = actionShape
                )
            }

            // 6. Restrained Bottom Action Bar (all >= 44dp touch targets)
            if (showActionRow) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (showStopAndEdit) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(visual.insetBg)
                                .border(0.75.dp, visual.cardBorder, actionShape)
                                .clickable(role = Role.Button) {
                                    if (!embeddedInDock) onDismiss()
                                    onStopAndEdit?.invoke()
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.goal_inspector_action_stop_and_edit),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (showStopGoal) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(visual.stopBg)
                                .clickable(role = Role.Button) {
                                    if (!embeddedInDock) onDismiss()
                                    onStopGoal?.invoke()
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.goal_inspector_action_stop_goal),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = visual.stopInk,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (showClearGoal) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(visual.dangerColor.copy(alpha = if (editorial) 0.08f else 0.12f))
                                .border(0.75.dp, visual.dangerColor.copy(alpha = 0.45f), actionShape)
                                .clickable(enabled = !clearingGoal, role = Role.Button) {
                                    showClearConfirmDialog = true
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (clearingGoal) R.string.goal_inspector_action_clearing_goal
                                    else R.string.goal_inspector_action_clear_goal
                                ),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = visual.dangerColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (!embeddedInDock) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(if (isGoalActive) visual.badgeBg else visual.insetBg)
                                .border(
                                    width = 0.75.dp,
                                    color = if (isGoalActive) visual.accentColor.copy(alpha = 0.42f) else visual.cardBorder,
                                    shape = actionShape
                                )
                                .clickable(role = Role.Button, onClick = onDismiss)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.goal_inspector_action_back_chat),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isGoalActive) visual.badgeInk else theme.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
        if (showRail) {
            ScrollStateFastScroller(
                scrollState = scrollState,
                description = stringResource(
                    R.string.common_fast_scroll_named,
                    sheetTitle
                ),
                paper = editorial,
                night = night,
                secondary = theme.colors.inkSecondary,
                accent = visual.accentColor,
                modifier = Modifier.matchParentSize()
            )
        }
    }

    if (showClearConfirmDialog && onClearGoal != null) {
        LocalizedAlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = theme.colors.cardBg,
            titleContentColor = theme.colors.inkPrimary,
            textContentColor = theme.colors.inkSecondary,
            title = {
                Text(
                    text = stringResource(R.string.goal_clear_confirm_title),
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.goal_clear_confirm_body),
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        if (!embeddedInDock) onDismiss()
                        onClearGoal()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.goal_clear_confirm_delete),
                        color = visual.dangerColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text(
                        text = stringResource(R.string.goal_clear_confirm_cancel),
                        color = theme.colors.inkSecondary
                    )
                }
            }
        )
    }
}
