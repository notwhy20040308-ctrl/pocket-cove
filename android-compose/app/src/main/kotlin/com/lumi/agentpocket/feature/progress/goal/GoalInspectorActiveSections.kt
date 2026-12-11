package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun GoalInspectorActiveSections(
    cardState: GoalTaskCardState,
    titleText: String,
    steps: List<RunProgressModels.RunStepItem>,
    subagents: List<RunProgressModels.RunSubagentItem>,
    resolvedPastGoals: List<RunProgressModels.RunGoal>,
    pastSectionExpanded: Boolean,
    onTogglePastExpanded: () -> Unit,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    paper: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    cardShape: Shape,
    pillShape: Shape
) {
    val skinTokens = theme
    val editorial = !skinTokens.capabilities.floatingChrome
    // 2A. Active Goal Objective Card (full untruncated title + distinct detail + cross-turn persistence hint)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(visual.noteBg)
            .border(0.85.dp, visual.accentColor.copy(alpha = if (editorial) 0.50f else 0.35f), cardShape)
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
            fontFamily = skinTokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            color = theme.colors.inkPrimary
        )
        if (cardState.goalDetail.isNotBlank() && cardState.goalDetail != titleText) {
            Text(
                text = cardState.goalDetail,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = theme.colors.inkSecondary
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
            color = theme.colors.inkSecondary
        )
    }

    // 3A. Current Focus & Step Progress Section
    if (cardState.focusText != null || cardState.phaseLabel != null || steps.isNotEmpty()) {
        GoalInspectorFocusAndStepsCard(
            cardState = cardState,
            steps = steps,
            theme = theme,
            visual = visual,
            cardShape = cardShape,
            pillShape = pillShape
        )
    }

    // 4A. Background Subagents Section
    if (subagents.isNotEmpty() || cardState.totalSubagentCount > 0) {
        GoalInspectorSubagentsCard(
            cardState = cardState,
            subagents = subagents,
            theme = theme,
            visual = visual,
            cardShape = cardShape
        )
    }

    // 5A. Collapsible Past Goals Section (compact when a live goal is running)
    if (resolvedPastGoals.isNotEmpty()) {
        GoalInspectorCollapsiblePastGoalsCard(
            resolvedPastGoals = resolvedPastGoals,
            pastSectionExpanded = pastSectionExpanded,
            onTogglePastExpanded = onTogglePastExpanded,
            theme = theme,
            visual = visual,
            paper = paper,
            cardShape = cardShape,
            pillShape = pillShape
        )
    }
}

@Composable
private fun GoalInspectorFocusAndStepsCard(
    cardState: GoalTaskCardState,
    steps: List<RunProgressModels.RunStepItem>,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    cardShape: Shape,
    pillShape: Shape
) {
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
                color = theme.colors.inkPrimary,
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
                        color = theme.colors.inkPrimary,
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
                        else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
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
                            color = if (step.isDone || step.isSkipped) theme.colors.inkSecondary else theme.colors.inkPrimary,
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

@Composable
private fun GoalInspectorSubagentsCard(
    cardState: GoalTaskCardState,
    subagents: List<RunProgressModels.RunSubagentItem>,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    cardShape: Shape
) {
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
                color = theme.colors.inkPrimary,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(
                    R.string.goal_inspector_subagents_summary,
                    cardState.activeSubagentCount,
                    cardState.totalSubagentCount
                ),
                fontSize = 11.sp,
                color = theme.colors.inkSecondary,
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
                                color = theme.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (sub.summary.isNotBlank()) {
                                Text(
                                    text = sub.summary,
                                    fontSize = 11.sp,
                                    color = theme.colors.inkSecondary,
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

@Composable
internal fun GoalInspectorElapsedBadge(turnStartedAt: String, pillShape: Shape, background: Color, ink: Color) {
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
