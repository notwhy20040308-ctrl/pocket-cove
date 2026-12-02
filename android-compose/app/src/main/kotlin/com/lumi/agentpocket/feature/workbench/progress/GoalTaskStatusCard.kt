package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay

/**
 * Pure state projection for the unified collapsible `/goal` long-task card (IDEA-030).
 * Ensures ONE single unified element appears whenever Goal Mode is active (via active `/goal`
 * receipt OR running `runProgress.goal`), suppressing duplicate stacked status strips.
 */
internal data class GoalTaskCardState(
    val active: Boolean,
    val submitting: Boolean,
    val isRunning: Boolean,
    val goalTitle: String,
    val goalDetail: String,
    val collapsedHeadline: String,
    val focusText: String?,
    val phaseLabel: String?,
    val doneSteps: Int,
    val totalSteps: Int,
    val stepProgressFraction: Float?,
    val activeSubagentCount: Int,
    val totalSubagentCount: Int,
    val suppressSeparateGoalStrip: Boolean,
    val suppressStreamingProgressBar: Boolean,
    val phaseRaw: String? = null,
    val goalStatusRaw: String? = null,
    val waitingOnSubagents: Boolean = false
) {
    companion object {
        val INACTIVE = GoalTaskCardState(
            active = false,
            submitting = false,
            isRunning = false,
            goalTitle = "",
            goalDetail = "",
            collapsedHeadline = "",
            focusText = null,
            phaseLabel = null,
            doneSteps = 0,
            totalSteps = 0,
            stepProgressFraction = null,
            activeSubagentCount = 0,
            totalSubagentCount = 0,
            suppressSeparateGoalStrip = false,
            suppressStreamingProgressBar = false,
            phaseRaw = null,
            goalStatusRaw = null,
            waitingOnSubagents = false
        )
    }
}

internal fun resolveGoalTaskCardState(
    sessionId: String,
    chatStatus: String?,
    sessionStatus: String?,
    streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    receiptGroups: Collection<List<SlashReceipt>>,
    sessionSubagentCounts: SubagentCounts = SubagentCounts(active = 0, total = 0),
    sessionGoal: RunProgressModels.RunGoal? = null
): GoalTaskCardState {
    // Fast short-circuit BEFORE scanning receipts, steps, or subagents when /goal is not active
    val active = resolveGoalModeActiveForSession(
        sessionId = sessionId,
        chatStatus = chatStatus,
        sessionStatus = sessionStatus,
        runProgress = runProgress,
        receiptGroups = receiptGroups,
        sessionGoal = sessionGoal
    )
    if (!active) return GoalTaskCardState.INACTIVE

    val isRunning = isChatSessionRunning(chatStatus, sessionStatus, runProgress)
    val submitting = !isRunning && sessionId.isNotBlank() && receiptGroups.any { list ->
        list.any { it.intent.sid == sessionId && isGoalModeActiveReceipt(it) && it.mode == SlashReceipt.Mode.BUSY }
    }

    val effectiveGoal = sessionGoal ?: runProgress?.goal?.takeIf(::isSessionLongGoal)
    val effectiveSteps = progressSteps(runProgress, planSteps)
    val doneSteps = effectiveSteps.count { it.isDone }
    val totalSteps = effectiveSteps.size
    val progressFrac = if (totalSteps > 0) (doneSteps.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f) else null

    val goalTitle = effectiveGoal?.title?.trim().orEmpty()
    val goalDetail = effectiveGoal?.detail?.trim().orEmpty()
    val focusText = runProgress?.focus?.trim()?.takeIf { it.isNotEmpty() }
    val phaseLabel = RunProgressModels.phaseLabel(runProgress?.phase).takeIf { it.isNotBlank() }
    val activeStepTitle = effectiveSteps.firstOrNull { it.isInProgress }?.title?.trim()?.takeIf { it.isNotEmpty() }
    val collapsedHeadline = goalTitle.ifBlank { focusText ?: activeStepTitle ?: "" }

    val progressSubagents = runProgress?.subagents.orEmpty()
    val progressActiveSubs = progressSubagents.count {
        it.status.lowercase() in setOf("running", "active", "in_progress", "working")
    }
    val activeSubagentCount = maxOf(progressActiveSubs, sessionSubagentCounts.active)
    val totalSubagentCount = maxOf(progressSubagents.size, sessionSubagentCounts.total)

    val hasCursorNotice = streamCursorNotice.requiresAttention
    val hasPendingApproval = runProgress?.pendingApproval != null
    val goalStatusRaw = effectiveGoal?.status?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() }
    val waitingOnSubagents = !isRunning && activeSubagentCount > 0

    return GoalTaskCardState(
        active = true,
        submitting = submitting,
        isRunning = isRunning,
        goalTitle = goalTitle,
        goalDetail = goalDetail,
        collapsedHeadline = collapsedHeadline,
        focusText = focusText,
        phaseLabel = phaseLabel,
        doneSteps = doneSteps,
        totalSteps = totalSteps,
        stepProgressFraction = progressFrac,
        activeSubagentCount = activeSubagentCount,
        totalSubagentCount = totalSubagentCount,
        suppressSeparateGoalStrip = true,
        suppressStreamingProgressBar = !hasCursorNotice && !hasPendingApproval,
        phaseRaw = runProgress?.phase,
        goalStatusRaw = goalStatusRaw,
        waitingOnSubagents = waitingOnSubagents
    )
}

internal data class GoalTaskCardVisualSpec(
    val paper: Boolean,
    val glassTier: GlassMaterialTier?,
    val containerColor: Color,
    val borderColor: Color,
    val paperLeftRuleColor: Color,
    val beaconColor: Color,
    val beaconHaloColor: Color,
    val titleColor: Color,
    val secondaryColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val progressTrack: Color,
    val progressFill: Color,
    val actionBg: Color,
    val actionInk: Color,
    val stopBg: Color,
    val stopInk: Color,
    val dividerColor: Color
)

/**
 * Dual-skin visual token resolver for [GoalTaskStatusCard] (IDEA-030):
 * - Liquid Glass: [GlassMaterialTier.FLOATING_GEM] + warm amber hairline rim.
 * - Paper Journal: warm [JournalPaper.note] + [JournalPaper.margin] left rule,
 *   strictly 0 `GlassProbe` hits, 0 `surfaceVariant`, 0 emoji.
 */
internal fun resolveGoalTaskCardVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): GoalTaskCardVisualSpec {
    if (paper) {
        val seal = JournalPaper.margin(night)
        val ink = JournalPaper.ink(night)
        val inkMuted = JournalPaper.inkMuted(night)
        val inset = JournalPaper.inset(night)
        return GoalTaskCardVisualSpec(
            paper = true,
            glassTier = null,
            containerColor = JournalPaper.note(night),
            borderColor = JournalPaper.noteEdge(night),
            paperLeftRuleColor = seal,
            beaconColor = seal,
            beaconHaloColor = Color.Transparent,
            titleColor = ink,
            secondaryColor = inkMuted,
            badgeBg = inset,
            badgeInk = ink,
            progressTrack = JournalPaper.rule(night),
            progressFill = seal,
            actionBg = inset,
            actionInk = ink,
            stopBg = seal,
            stopInk = JournalPaper.onSeal(night),
            dividerColor = JournalPaper.rule(night)
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = DreamColors.chatSecondary(night, palette)
    val glassBase = resolveComposerFloatingSurfaceCore(night = night, palette = palette, tint = amber)
    val inlayFill = resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
    return GoalTaskCardVisualSpec(
        paper = false,
        glassTier = GlassMaterialTier.FLOATING_GEM,
        containerColor = lerp(glassBase, amber, if (night) 0.08f else 0.06f),
        borderColor = amber.copy(alpha = if (night) 0.42f else 0.34f),
        paperLeftRuleColor = Color.Transparent,
        beaconColor = amber,
        beaconHaloColor = amber.copy(alpha = if (night) 0.30f else 0.22f),
        titleColor = inkMain,
        secondaryColor = inkSub,
        badgeBg = amber.copy(alpha = if (night) 0.16f else 0.12f),
        badgeInk = if (night) amber else Color(0xFF9A540E),
        progressTrack = inkMain.copy(alpha = if (night) 0.12f else 0.08f),
        progressFill = amber,
        actionBg = inlayFill,
        actionInk = inkMain,
        stopBg = DreamColors.Danger,
        stopInk = Color.White,
        dividerColor = inkMain.copy(alpha = if (night) 0.10f else 0.08f)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalTaskStatusCard(
    sessionId: String,
    cardState: GoalTaskCardState,
    turnStartedAt: String?,
    paper: Boolean,
    night: Boolean,
    palette: String,
    onOpenFullProgress: () -> Unit,
    onOpenSubagents: (() -> Unit)? = null,
    canStopAndEdit: Boolean = false,
    onStopAndEdit: (() -> Unit)? = null,
    onStopTurn: (() -> Unit)? = null,
    expandRequestNonce: Int = 0,
    modifier: Modifier = Modifier
) {
    if (!cardState.active) return

    var expanded by rememberSaveable(sessionId) { mutableStateOf(false) }
    LaunchedEffect(expandRequestNonce) {
        if (expandRequestNonce > 0) {
            expanded = true
        }
    }
    val visual = remember(paper, night, palette) {
        resolveGoalTaskCardVisualSpec(paper = paper, night = night, palette = palette)
    }
    val reduceMotion = LocalReduceMotion.current

    // Breathing pulse runs strictly while actively running/submitting/waiting on subagents, honors LocalReduceMotion,
    // and stops cleanly when paused/blocked; animation read is deferred strictly to Canvas draw lambda.
    val shouldAnimatePulse = !paper && !reduceMotion && (cardState.isRunning || cardState.submitting || cardState.waitingOnSubagents)
    val staticPulseState = remember { mutableFloatStateOf(0.92f) }
    val pulsePhaseState: State<Float> = if (shouldAnimatePulse) {
        val transition = rememberInfiniteTransition(label = "goalTaskCardPulse")
        transition.animateFloat(
            initialValue = 0.52f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "goalTaskCardPulseAlpha"
        )
    } else {
        staticPulseState
    }

    val shape = when {
        paper -> RoundedCornerShape(6.dp)
        expanded -> ContinuousRoundedRectangle(20.dp)
        else -> ContinuousRoundedRectangle(22.dp)
    }
    val surfaceMod = if (paper) {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(shape)
            .background(visual.containerColor, shape)
            .border(0.85.dp, visual.borderColor, shape)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .liquidGlassTier(
                tier = visual.glassTier ?: GlassMaterialTier.FLOATING_GEM,
                shape = shape,
                night = night,
                palette = palette,
                tint = visual.beaconColor,
                surfaceCore = visual.containerColor,
                elevation = if (night) 7.dp else 5.dp
            )
            .border(0.85.dp, visual.borderColor, shape)
            .composerTopSpecularRim(shape, night, visual.beaconColor, emphasized = true)
    }

    val statusLine: String? = when {
        cardState.submitting -> null
        cardState.goalStatusRaw == "paused" -> stringResource(R.string.goal_status_paused)
        cardState.goalStatusRaw == "blocked" -> stringResource(R.string.goal_status_blocked)
        cardState.waitingOnSubagents && cardState.activeSubagentCount > 1 ->
            stringResource(R.string.goal_status_waiting_subagents_count, cardState.activeSubagentCount)
        cardState.waitingOnSubagents -> stringResource(R.string.goal_status_waiting_subagents)
        !cardState.isRunning -> stringResource(R.string.goal_status_active)
        else -> null
    }
    val fallbackTitle = when {
        cardState.submitting -> stringResource(R.string.chat_goal_mode_submitting_title)
        !statusLine.isNullOrBlank() -> statusLine
        else -> stringResource(R.string.chat_goal_mode_active_title)
    }
    val collapsedTitle = cardState.collapsedHeadline.ifBlank { fallbackTitle }
    val showStatusSubtitle = !statusLine.isNullOrBlank() && cardState.collapsedHeadline.isNotBlank()
    val fullObjective = buildString {
        append(cardState.goalTitle.ifBlank { fallbackTitle })
        if (cardState.goalDetail.isNotBlank() && cardState.goalDetail != cardState.goalTitle) {
            append("\n")
            append(cardState.goalDetail)
        }
    }
    val toggleDesc = stringResource(
        if (expanded) R.string.chat_goal_card_toggle_collapse else R.string.chat_goal_card_toggle_expand
    )
    val pillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule

    Box(
        modifier = modifier
            .then(surfaceMod)
            .then(
                if (paper) {
                    Modifier.drawBehind {
                        drawRect(
                            color = visual.paperLeftRuleColor,
                            size = Size(3.dp.toPx(), size.height)
                        )
                    }
                } else {
                    Modifier
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (paper) Modifier.padding(start = 3.dp) else Modifier)
        ) {
            // Collapsed 44dp optical pill header (always visible)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .semantics { contentDescription = toggleDesc }
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
            ) {
                // Vector concentric target icon (pulse deferred strictly to draw phase)
                Canvas(modifier = Modifier.size(16.dp)) {
                    val pulse = pulsePhaseState.value
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    if (!paper && visual.beaconHaloColor.alpha > 0f) {
                        drawCircle(
                            color = visual.beaconHaloColor.copy(alpha = visual.beaconHaloColor.alpha * pulse),
                            radius = size.minDimension * 0.50f,
                            center = center
                        )
                    }
                    drawCircle(
                        color = visual.beaconColor.copy(alpha = if (paper) 0.78f else 0.85f * pulse),
                        radius = size.minDimension * 0.36f,
                        center = center,
                        style = Stroke(width = 1.25.dp.toPx())
                    )
                    drawCircle(
                        color = visual.beaconColor,
                        radius = size.minDimension * 0.16f,
                        center = center
                    )
                }

                Spacer(Modifier.width(9.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = collapsedTitle,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                        fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                        fontWeight = FontWeight.SemiBold,
                        color = visual.titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (showStatusSubtitle && statusLine != null) {
                        Text(
                            text = statusLine,
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            color = visual.badgeInk,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (cardState.totalSteps > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(visual.badgeBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${cardState.doneSteps}/${cardState.totalSteps}",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = visual.badgeInk,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Isolated leaf ticker composable so the parent GoalTaskStatusCard never recomposes every second
                if (!turnStartedAt.isNullOrBlank()) {
                    GoalCardElapsedTimeText(
                        turnStartedAt = turnStartedAt,
                        isRunning = cardState.isRunning,
                        color = visual.secondaryColor
                    )
                }

                if (cardState.activeSubagentCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(visual.badgeBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_goal_card_badge_subagents, cardState.activeSubagentCount),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = visual.badgeInk,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Generous 44dp chevron tap target
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(44.dp)
                ) {
                    GoalCardChevronIcon(expanded = expanded, tint = visual.secondaryColor)
                }
            }

            // Expanded Details Drawer (honors LocalReduceMotion)
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically(tween(200)) + fadeIn(tween(170)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically(tween(180)) + fadeOut(tween(140))
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                ) {
                    HorizontalDivider(color = visual.dividerColor, thickness = 0.6.dp)

                    // Full goal objective (max 3 lines)
                    Text(
                        text = fullObjective,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = visual.titleColor,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )

                    // Slim progress bar when plan steps exist
                    val fraction = cardState.stepProgressFraction
                    if (fraction != null && cardState.totalSteps > 0) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                        ) {
                            val r = CornerRadius(size.height / 2f, size.height / 2f)
                            drawRoundRect(color = visual.progressTrack, cornerRadius = r)
                            if (fraction > 0f) {
                                drawRoundRect(
                                    color = visual.progressFill,
                                    size = Size((size.width * fraction).coerceAtLeast(size.height), size.height),
                                    cornerRadius = r
                                )
                            }
                        }
                    }

                    // Focus & phase chips
                    if (cardState.phaseLabel != null || cardState.focusText != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            cardState.phaseLabel?.let { phase ->
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(visual.badgeBg)
                                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                                ) {
                                    Text(
                                        text = localizedRunPhaseLabel(cardState.phaseRaw).ifBlank { phase },
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = visual.badgeInk,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            cardState.focusText?.let { focus ->
                                Text(
                                    text = stringResource(R.string.chat_goal_card_focus_label, focus),
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = visual.secondaryColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Tappable active subagent summary strip (>= 44dp touch target)
                    if (cardState.activeSubagentCount > 0) {
                        val subagentSummary = stringResource(
                            R.string.chat_goal_card_subagents_active,
                            cardState.activeSubagentCount
                        )
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .then(
                                    if (onOpenSubagents != null) {
                                        Modifier.clickable(role = Role.Button, onClick = onOpenSubagents)
                                    } else Modifier
                                )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(pillShape)
                                    .background(visual.actionBg)
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = subagentSummary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = visual.titleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Bottom quick action bar (wrapping FlowRow so 360dp x 1.3x font scale never clips buttons)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        GoalCardActionChip(
                            label = stringResource(R.string.chat_goal_card_action_full_progress),
                            bg = visual.actionBg,
                            ink = visual.actionInk,
                            shape = pillShape,
                            onClick = onOpenFullProgress
                        )
                        if (canStopAndEdit && onStopAndEdit != null) {
                            GoalCardActionChip(
                                label = stringResource(R.string.chat_goal_card_action_stop_and_edit),
                                bg = visual.actionBg,
                                ink = visual.actionInk,
                                shape = pillShape,
                                onClick = onStopAndEdit
                            )
                        }
                        if (cardState.isRunning && onStopTurn != null) {
                            GoalCardActionChip(
                                label = stringResource(R.string.chat_goal_card_action_stop),
                                bg = visual.stopBg,
                                ink = visual.stopInk,
                                shape = pillShape,
                                onClick = onStopTurn
                            )
                        }
                        GoalCardActionChip(
                            label = stringResource(R.string.chat_goal_card_action_collapse),
                            bg = visual.actionBg,
                            ink = visual.secondaryColor,
                            shape = pillShape,
                            onClick = { expanded = false }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Isolated leaf composable owning the 1s elapsed ticker so only this text recomposes while running.
 */
@Composable
private fun GoalCardElapsedTimeText(
    turnStartedAt: String,
    isRunning: Boolean,
    color: Color
) {
    var nowMs by remember(turnStartedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isRunning, turnStartedAt) {
        if (!isRunning) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedText = remember(turnStartedAt, nowMs) {
        RunProgressModels.formatElapsedMmSs(turnStartedAt, nowMs)
    }
    if (elapsedText.isNotEmpty()) {
        Spacer(Modifier.width(6.dp))
        Text(
            text = elapsedText,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun GoalCardActionChip(
    label: String,
    bg: Color,
    ink: Color,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit
) {
    // >= 44dp touch hitbox wrapping a sleek 32dp visual pill
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 32.dp)
                .clip(shape)
                .background(bg, shape)
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun GoalCardChevronIcon(expanded: Boolean, tint: Color) {
    val path = remember { Path() }
    Canvas(modifier = Modifier.size(14.dp)) {
        val sw = 1.55.dp.toPx()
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
