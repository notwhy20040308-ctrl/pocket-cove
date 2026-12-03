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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val GOAL_SLASH_PREFIX = Regex("^/goal(?:\\s+|$)", RegexOption.IGNORE_CASE)
private val PAST_GOAL_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

internal enum class GoalStartDisabledReason {
    NONE,
    OFFLINE,
    READ_ONLY
}

/**
 * Pure extractor for the objective body passed to `/goal` from the inline inspector composer (P-1QC).
 * Strips outer whitespace and a redundant leading `/goal` command token; returns `null` when blank.
 */
internal fun extractGoalCommandObjective(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val cleaned = GOAL_SLASH_PREFIX.replaceFirst(trimmed, "").trim()
    return cleaned.ifEmpty { null }
}

/**
 * Composes a normalized `/goal <objective>` command string for chat-send dispatch (P-1QC).
 * Returns `null` when [raw] has no non-blank objective text.
 */
internal fun formatGoalSlashCommand(raw: String): String? {
    val objective = extractGoalCommandObjective(raw) ?: return null
    return "/goal $objective"
}

/**
 * Pure merger resolving past goals for [GoalInspectorSheet] (P-1QC):
 * - Combines session-level `pastGoals`, `runProgress.pastGoals`, and any completed/terminal
 *   current goal (fallback for older gateways that omit `pastGoals`).
 * - Excludes any goal currently displayed as active, deduplicates newest-first, and caps at 5.
 */
internal fun resolveGoalInspectorPastGoals(
    activeGoalMode: Boolean,
    sessionGoal: RunProgressModels.RunGoal?,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    sessionPastGoals: List<RunProgressModels.RunGoal>,
    limit: Int = 5
): List<RunProgressModels.RunGoal> {
    val liveGoal = if (activeGoalMode) (sessionGoal ?: runProgress?.goal?.takeIf(::isSessionLongGoal)) else null
    val combined = buildList {
        val currentTerminal = listOfNotNull(sessionGoal, runProgress?.goal)
            .firstOrNull { isServerGoalTerminal(it) }
        if (!activeGoalMode && currentTerminal != null) {
            add(
                currentTerminal.copy(
                    status = "completed",
                    mode = currentTerminal.mode.ifBlank { "long_goal" },
                    completedAt = currentTerminal.completedAt.ifBlank { currentTerminal.updatedAt }
                )
            )
        }
        addAll(sessionPastGoals)
        addAll(runProgress?.pastGoals.orEmpty())
    }
    val filtered = if (liveGoal != null) {
        combined.filterNot { RunProgressModels.isSameGoalRecord(it, liveGoal) }
    } else {
        combined
    }
    return RunProgressModels.dedupePastGoals(filtered, limit = limit)
}

internal fun formatPastGoalTimestamp(iso: String?, zoneId: ZoneId = ZoneId.systemDefault()): String {
    val trimmed = iso?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        PAST_GOAL_TIME_FMT.format(Instant.parse(trimmed).atZone(zoneId))
    }.getOrDefault("")
}

internal data class GoalInspectorVisualSpec(
    val paper: Boolean,
    val accentColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val insetBg: Color,
    val dividerColor: Color,
    val doneColor: Color,
    val activeColor: Color,
    val dangerColor: Color,
    val stopBg: Color,
    val stopInk: Color,
    val primaryCtaBg: Color,
    val primaryCtaInk: Color,
    val cornerRadiusDp: Float
)

/**
 * Pure dual-skin visual token resolver for [GoalInspectorSheet] (P-1Q3 / P-1QC):
 * - Liquid Glass: crisp warm amber goal highlights over adaptive frosted sheet cards.
 * - Paper Journal: warm vermilion margin seal + archival note stock, 6dp corners,
 *   strictly zero backdrop / zero surfaceVariant / zero emoji.
 */
internal fun resolveGoalInspectorVisualSpec(
    paper: Boolean,
    night: Boolean,
    theme: AdaptiveSheetTokens
): GoalInspectorVisualSpec {
    if (paper) {
        val seal = JournalPaper.margin(night)
        val onSeal = JournalPaper.onSeal(night)
        return GoalInspectorVisualSpec(
            paper = true,
            accentColor = seal,
            badgeBg = JournalPaper.note(night),
            badgeInk = seal,
            cardBg = JournalPaper.card(night),
            cardBorder = JournalPaper.noteEdge(night),
            insetBg = JournalPaper.inset(night),
            dividerColor = JournalPaper.rule(night),
            doneColor = JournalPaper.pine(night),
            activeColor = seal,
            dangerColor = seal,
            stopBg = seal,
            stopInk = onSeal,
            primaryCtaBg = seal,
            primaryCtaInk = onSeal,
            cornerRadiusDp = 6f
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFD97B1E)
    val amberInk = if (night) Color(0xFF1A1205) else Color.White
    return GoalInspectorVisualSpec(
        paper = false,
        accentColor = amber,
        badgeBg = amber.copy(alpha = if (night) 0.16f else 0.11f),
        badgeInk = if (night) amber else Color(0xFF9A540E),
        cardBg = theme.cardBg,
        cardBorder = theme.edge,
        insetBg = theme.insetBg,
        dividerColor = theme.edge,
        doneColor = DreamColors.Live,
        activeColor = amber,
        dangerColor = DreamColors.Danger,
        stopBg = DreamColors.Danger,
        stopInk = Color.White,
        primaryCtaBg = amber,
        primaryCtaInk = amberInk,
        cornerRadiusDp = 16f
    )
}

@Composable
internal fun ChatGoalInspectorHost(
    state: ChatProjection,
    snapshot: ChatPortSnapshot,
    continuity: ChatContinuity,
    onSend: (String, String) -> Boolean,
    onStop: () -> Unit,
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
        onDismiss = { continuity.showGoalInspectorSheet.value = false }
    )
}

@OptIn(ExperimentalLayoutApi::class)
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
    goalStartedAt: String? = null,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val visual = remember(paper, night, theme) {
        resolveGoalInspectorVisualSpec(paper = paper, night = night, theme = theme)
    }
    val cardShape: Shape = if (paper) RoundedCornerShape(visual.cornerRadiusDp.dp) else ContinuousRoundedRectangle(visual.cornerRadiusDp.dp)
    val inputShape: Shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val pillShape: Shape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    val actionShape: Shape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule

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
    val headerMarkColor = if (isGoalActive) visual.accentColor else theme.inkSub

    ChatInspectorBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        entry = ChatInspectorEntry.Goal
    ) {
        val scrollState = rememberScrollState()
        val showRail by remember(scrollState) {
            derivedStateOf {
                val overflow = scrollState.maxValue
                overflow != Int.MAX_VALUE && ScrollStateFastScrollMath.shouldShow(overflow)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(start = 18.dp, end = if (showRail) 26.dp else 18.dp, top = 4.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Masthead Header: geometric target mark + title + status pill + 44dp close button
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
                            fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                            fontWeight = FontWeight.Bold,
                            color = theme.inkMain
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
                                    color = if (isGoalActive) visual.badgeInk else theme.inkSub,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            if (isGoalActive && !turnStartedAt.isNullOrBlank()) {
                                GoalInspectorElapsedBadge(turnStartedAt, pillShape, visual.insetBg, theme.inkSub)
                            }
                        }
                    }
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
                            tint = theme.inkSub,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (isGoalActive) {
                    // 2A. Active Goal Objective Card (full untruncated title + distinct detail + cross-turn persistence hint)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(if (paper) JournalPaper.note(night) else visual.cardBg)
                            .border(0.85.dp, visual.accentColor.copy(alpha = if (paper) 0.50f else 0.35f), cardShape)
                            .padding(horizontal = 13.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.goal_inspector_objective_section),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = visual.badgeInk
                        )
                        Text(
                            text = titleText,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            color = theme.inkMain
                        )
                        if (cardState.goalDetail.isNotBlank() && cardState.goalDetail != titleText) {
                            Text(
                                text = cardState.goalDetail,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = theme.inkSub
                            )
                        }
                        HorizontalDivider(
                            color = visual.dividerColor,
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                        Text(
                            text = stringResource(R.string.goal_inspector_cross_turn_hint),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = theme.inkSub
                        )
                    }

                    // 3A. Current Focus & Step Progress Section
                    if (cardState.focusText != null || cardState.phaseLabel != null || steps.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(visual.cardBg)
                                .border(0.75.dp, visual.cardBorder, cardShape)
                                .padding(horizontal = 13.dp, vertical = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.goal_inspector_focus_section),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.inkMain,
                                    modifier = Modifier.weight(1f)
                                )
                                if (steps.isNotEmpty()) {
                                    Text(
                                        text = stringResource(
                                            R.string.goal_inspector_steps_progress,
                                            cardState.doneSteps,
                                            cardState.totalSteps
                                        ),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = visual.badgeInk,
                                        style = TabularNumStyle
                                    )
                                }
                            }

                            if (cardState.phaseLabel != null || cardState.focusText != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    cardState.phaseLabel?.let { fallbackPhase ->
                                        Box(
                                            modifier = Modifier
                                                .clip(pillShape)
                                                .background(visual.badgeBg)
                                                .padding(horizontal = 7.dp, vertical = 2.5.dp)
                                        ) {
                                            Text(
                                                text = localizedRunPhaseLabel(cardState.phaseRaw).ifBlank { fallbackPhase },
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = visual.badgeInk
                                            )
                                        }
                                    }
                                    cardState.focusText?.let { focus ->
                                        Text(
                                            text = focus,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            color = theme.inkMain,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }

                            val frac = cardState.stepProgressFraction
                            if (frac != null && steps.isNotEmpty()) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                ) {
                                    val r = CornerRadius(size.height / 2f, size.height / 2f)
                                    drawRoundRect(color = visual.dividerColor, cornerRadius = r)
                                    if (frac > 0f) {
                                        drawRoundRect(
                                            color = visual.accentColor,
                                            size = Size((size.width * frac).coerceAtLeast(size.height), size.height),
                                            cornerRadius = r
                                        )
                                    }
                                }
                            }

                            if (steps.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    steps.forEach { step ->
                                        val dotColor = when {
                                            step.isDone -> visual.doneColor
                                            step.isInProgress -> visual.activeColor
                                            step.isFailed -> visual.dangerColor
                                            else -> theme.inkSub.copy(alpha = 0.45f)
                                        }
                                        val stepStateLabel = when {
                                            step.isDone -> stringResource(R.string.goal_inspector_step_done)
                                            step.isInProgress -> stringResource(R.string.goal_inspector_step_active)
                                            step.isFailed -> stringResource(R.string.goal_inspector_step_failed)
                                            step.isSkipped -> stringResource(R.string.goal_inspector_step_skipped)
                                            else -> stringResource(R.string.goal_inspector_step_pending)
                                        }
                                        Row(
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(top = 5.dp)
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(dotColor)
                                            )
                                            Text(
                                                text = step.title,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                fontWeight = if (step.isInProgress) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (step.isDone || step.isSkipped) theme.inkSub else theme.inkMain,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = stepStateLabel,
                                                fontSize = 10.5.sp,
                                                color = dotColor,
                                                fontWeight = if (step.isInProgress) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 4A. Background Subagents Section
                    if (subagents.isNotEmpty() || cardState.totalSubagentCount > 0) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(visual.cardBg)
                                .border(0.75.dp, visual.cardBorder, cardShape)
                                .padding(horizontal = 13.dp, vertical = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.goal_inspector_subagents_section),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.inkMain,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = stringResource(
                                        R.string.goal_inspector_subagents_summary,
                                        cardState.activeSubagentCount,
                                        cardState.totalSubagentCount
                                    ),
                                    fontSize = 11.sp,
                                    color = theme.inkSub,
                                    style = TabularNumStyle
                                )
                            }
                            if (subagents.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    subagents.forEach { sub ->
                                        val isSubRunning = sub.status.lowercase() in setOf("running", "active", "in_progress", "working")
                                        val subDot = if (isSubRunning) visual.activeColor else visual.doneColor
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(visual.insetBg)
                                                .padding(horizontal = 9.dp, vertical = 7.dp)
                                        ) {
                                            Box(Modifier.size(7.dp).clip(CircleShape).background(subDot))
                                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                Text(
                                                    text = sub.label.ifBlank { sub.id },
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = theme.inkMain,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (sub.summary.isNotBlank()) {
                                                    Text(
                                                        text = sub.summary,
                                                        fontSize = 11.sp,
                                                        color = theme.inkSub,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Text(
                                                text = stringResource(
                                                    if (isSubRunning) R.string.goal_inspector_subagent_running
                                                    else R.string.goal_inspector_subagent_done
                                                ),
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = subDot,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 5A. Collapsible Past Goals Section (compact when a live goal is running)
                    if (resolvedPastGoals.isNotEmpty()) {
                        val togglePastDesc = stringResource(
                            if (pastSectionExpanded) R.string.goal_inspector_past_collapse_desc
                            else R.string.goal_inspector_past_expand_desc
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(visual.cardBg)
                                .border(0.75.dp, visual.cardBorder, cardShape)
                                .padding(horizontal = 13.dp, vertical = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 36.dp)
                                    .semantics { contentDescription = togglePastDesc }
                                    .clickable(role = Role.Button) { pastSectionExpanded = !pastSectionExpanded }
                            ) {
                                Text(
                                    text = stringResource(R.string.goal_inspector_past_section_count, resolvedPastGoals.size),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.inkMain,
                                    modifier = Modifier.weight(1f)
                                )
                                GoalInspectorChevronIcon(
                                    expanded = pastSectionExpanded,
                                    tint = theme.inkSub
                                )
                            }
                            if (pastSectionExpanded) {
                                GoalInspectorPastGoalsList(
                                    pastGoals = resolvedPastGoals,
                                    theme = theme,
                                    visual = visual,
                                    paper = paper,
                                    pillShape = pillShape,
                                    onReuseGoal = null
                                )
                            }
                        }
                    }
                } else {
                    // 2B. Idle / Released Goal Mode: Inline Start New Goal Composer Card
                    val normalizedObjective = extractGoalCommandObjective(draftGoalText)
                    val submitEnabled = canStartGoal && onStartGoal != null && normalizedObjective != null
                    val disabledHint = when {
                        canStartGoal -> null
                        startDisabledReason == GoalStartDisabledReason.OFFLINE ->
                            stringResource(R.string.goal_inspector_cannot_start_offline)
                        startDisabledReason == GoalStartDisabledReason.READ_ONLY ->
                            stringResource(R.string.goal_inspector_cannot_start_readonly)
                        else -> null
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(if (paper) JournalPaper.note(night) else visual.cardBg)
                            .border(
                                width = if (paper) 1.dp else 0.85.dp,
                                color = visual.cardBorder,
                                shape = cardShape
                            )
                            .padding(horizontal = 13.dp, vertical = 12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(R.string.goal_inspector_new_section),
                                fontSize = 12.5.sp,
                                fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.inkMain
                            )
                            Text(
                                text = stringResource(R.string.goal_inspector_new_hint),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = theme.inkSub
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 76.dp)
                                .clip(inputShape)
                                .background(visual.insetBg)
                                .border(
                                    width = if (paper) 1.dp else 0.75.dp,
                                    color = if (draftGoalText.isNotBlank() && canStartGoal) {
                                        visual.accentColor.copy(alpha = if (paper) 0.55f else 0.42f)
                                    } else {
                                        visual.cardBorder
                                    },
                                    shape = inputShape
                                )
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            if (draftGoalText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.goal_inspector_new_placeholder),
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    color = theme.inkSub.copy(alpha = 0.72f)
                                )
                            }
                            BasicTextField(
                                value = draftGoalText,
                                onValueChange = { draftGoalText = it },
                                enabled = canStartGoal,
                                textStyle = TextStyle(
                                    color = theme.inkMain,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    fontFamily = if (paper) FontFamily.Serif else FontFamily.Default
                                ),
                                cursorBrush = SolidColor(visual.accentColor),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                maxLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 58.dp)
                            )
                        }

                        if (!disabledHint.isNullOrBlank()) {
                            Text(
                                text = disabledHint,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = theme.inkSub
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .clip(actionShape)
                                    .background(if (submitEnabled) visual.primaryCtaBg else visual.insetBg)
                                    .border(
                                        width = if (submitEnabled) 0.dp else 0.75.dp,
                                        color = if (submitEnabled) Color.Transparent else visual.cardBorder,
                                        shape = actionShape
                                    )
                                    .then(
                                        if (submitEnabled) {
                                            Modifier.clickable(role = Role.Button) {
                                                val objective = extractGoalCommandObjective(draftGoalText) ?: return@clickable
                                                if (onStartGoal(objective)) {
                                                    draftGoalText = ""
                                                    onDismiss()
                                                }
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.goal_inspector_action_start),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (submitEnabled) visual.primaryCtaInk else theme.inkSub.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    // 3B. Past Goals Section (or calm empty state)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(visual.cardBg)
                            .border(if (paper) 1.dp else 0.75.dp, visual.cardBorder, cardShape)
                            .padding(horizontal = 13.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = if (resolvedPastGoals.isNotEmpty()) {
                                stringResource(R.string.goal_inspector_past_section_count, resolvedPastGoals.size)
                            } else {
                                stringResource(R.string.goal_inspector_past_section)
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = theme.inkMain
                        )
                        if (resolvedPastGoals.isNotEmpty()) {
                            GoalInspectorPastGoalsList(
                                pastGoals = resolvedPastGoals,
                                theme = theme,
                                visual = visual,
                                paper = paper,
                                pillShape = pillShape,
                                onReuseGoal = if (canStartGoal) { past ->
                                    draftGoalText = past.detail.ifBlank { past.title }
                                } else null
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.goal_inspector_past_empty),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = theme.inkSub
                            )
                        }
                    }
                }

                // 6. Restrained Bottom Action Bar (all >= 44dp touch targets)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isGoalActive && canStopAndEdit && onStopAndEdit != null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(visual.insetBg)
                                .border(0.75.dp, visual.cardBorder, actionShape)
                                .clickable(role = Role.Button) {
                                    onDismiss()
                                    onStopAndEdit()
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.goal_inspector_action_stop_and_edit),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.inkMain,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (isGoalActive && onStopGoal != null && (cardState.isRunning || canStopAndEdit)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(actionShape)
                                .background(visual.stopBg)
                                .clickable(role = Role.Button) {
                                    onDismiss()
                                    onStopGoal()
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
                            color = if (isGoalActive) visual.badgeInk else theme.inkMain,
                            maxLines = 1,
                            softWrap = false
                        )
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
                    paper = paper,
                    night = night,
                    secondary = theme.inkSub,
                    accent = visual.accentColor,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
    }
}

@Composable
private fun GoalInspectorElapsedBadge(turnStartedAt: String, pillShape: Shape, background: Color, ink: Color) {
    var nowMs by remember(turnStartedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(turnStartedAt) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val elapsedCompact = RunProgressModels.formatElapsedMmSs(turnStartedAt, nowMs)
    if (elapsedCompact.isNotBlank()) {
        Box(
            modifier = Modifier
                .clip(pillShape)
                .background(background)
                .padding(horizontal = 7.dp, vertical = 2.5.dp)
        ) {
            Text(
                text = stringResource(R.string.goal_inspector_elapsed_prefix, elapsedCompact),
                fontSize = 10.5.sp,
                color = ink,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GoalInspectorPastGoalsList(
    pastGoals: List<RunProgressModels.RunGoal>,
    theme: AdaptiveSheetTokens,
    visual: GoalInspectorVisualSpec,
    paper: Boolean,
    pillShape: Shape,
    onReuseGoal: ((RunProgressModels.RunGoal) -> Unit)?
) {
    val itemShape: Shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(10.dp)
    val completedLabel = stringResource(R.string.goal_inspector_past_completed)
    val reuseLabel = stringResource(R.string.goal_inspector_action_reuse)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        pastGoals.forEach { past ->
            val timestamp = remember(past.completedAt, past.updatedAt, past.startedAt) {
                formatPastGoalTimestamp(past.completedAt.ifBlank { past.updatedAt.ifBlank { past.startedAt } })
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(itemShape)
                    .background(visual.insetBg)
                    .border(if (paper) 0.75.dp else 0.5.dp, visual.cardBorder, itemShape)
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Text(
                    text = past.title,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.inkMain
                )
                if (past.detail.isNotBlank() && past.detail != past.title) {
                    Text(
                        text = past.detail,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = theme.inkSub,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(visual.doneColor.copy(alpha = if (paper) 0.12f else 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = completedLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = visual.doneColor,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    if (timestamp.isNotBlank()) {
                        Text(
                            text = timestamp,
                            fontSize = 10.5.sp,
                            color = theme.inkSub,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(top = 1.5.dp)
                        )
                    }
                    if (onReuseGoal != null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(pillShape)
                                .background(visual.cardBg)
                                .border(0.75.dp, visual.cardBorder, pillShape)
                                .clickable(role = Role.Button) { onReuseGoal(past) }
                                .padding(horizontal = 8.dp, vertical = 2.5.dp)
                        ) {
                            Text(
                                text = reuseLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = theme.inkMain,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GoalInspectorChevronIcon(expanded: Boolean, tint: Color) {
    val path = remember { Path() }
    Canvas(modifier = Modifier.size(14.dp)) {
        val sw = 1.5.dp.toPx()
        val w = size.width
        val h = size.height
        path.reset()
        if (expanded) {
            path.moveTo(w * 0.22f, h * 0.62f)
            path.lineTo(w * 0.50f, h * 0.34f)
            path.lineTo(w * 0.78f, h * 0.62f)
        } else {
            path.moveTo(w * 0.22f, h * 0.38f)
            path.lineTo(w * 0.50f, h * 0.66f)
            path.lineTo(w * 0.78f, h * 0.38f)
        }
        drawPath(path, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
