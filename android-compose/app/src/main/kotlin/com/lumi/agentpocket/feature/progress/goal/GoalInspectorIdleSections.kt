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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun GoalInspectorIdleSections(
    draftGoalText: String,
    onDraftGoalTextChange: (String) -> Unit,
    canStartGoal: Boolean,
    startDisabledReason: GoalStartDisabledReason,
    onStartGoal: ((String) -> Boolean)?,
    onDismiss: () -> Unit,
    resolvedPastGoals: List<RunProgressModels.RunGoal>,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    paper: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    cardShape: Shape,
    inputShape: Shape,
    pillShape: Shape,
    actionShape: Shape
) {
    val skinTokens = theme
    val editorial = !skinTokens.capabilities.floatingChrome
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
            .background(visual.noteBg)
            .border(
                width = if (editorial) 1.dp else 0.85.dp,
                color = visual.cardBorder,
                shape = cardShape
            )
            .padding(horizontal = 13.dp, vertical = 12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = stringResource(R.string.goal_inspector_new_section),
                fontSize = 12.5.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.inkPrimary
            )
            Text(
                text = stringResource(R.string.goal_inspector_new_hint),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = theme.colors.inkSecondary
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .clip(inputShape)
                .background(visual.insetBg)
                .border(
                    width = if (editorial) 1.dp else 0.75.dp,
                    color = if (draftGoalText.isNotBlank() && canStartGoal) {
                        visual.accentColor.copy(alpha = if (editorial) 0.55f else 0.42f)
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
                    color = theme.colors.inkSecondary.copy(alpha = 0.72f)
                )
            }
            BasicTextField(
                value = draftGoalText,
                onValueChange = onDraftGoalTextChange,
                enabled = canStartGoal,
                textStyle = TextStyle(
                    color = theme.colors.inkPrimary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontFamily = skinTokens.typography.titleFont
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
                color = theme.colors.inkSecondary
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
                                    onDraftGoalTextChange("")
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
                    color = if (submitEnabled) visual.primaryCtaInk else theme.colors.inkSecondary.copy(alpha = 0.55f),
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
            .border(if (editorial) 1.dp else 0.75.dp, visual.cardBorder, cardShape)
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
            color = theme.colors.inkPrimary
        )
        if (resolvedPastGoals.isNotEmpty()) {
            GoalInspectorPastGoalsList(
                pastGoals = resolvedPastGoals,
                theme = theme,
                visual = visual,
                paper = paper,
                pillShape = pillShape,
                onReuseGoal = if (canStartGoal) { past ->
                    onDraftGoalTextChange(past.detail.ifBlank { past.title })
                } else null
            )
        } else {
            Text(
                text = stringResource(R.string.goal_inspector_past_empty),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = theme.colors.inkSecondary
            )
        }
    }
}

@Composable
internal fun GoalInspectorCollapsiblePastGoalsCard(
    resolvedPastGoals: List<RunProgressModels.RunGoal>,
    pastSectionExpanded: Boolean,
    onTogglePastExpanded: () -> Unit,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    paper: Boolean,
    cardShape: Shape,
    pillShape: Shape
) {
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
                .clickable(role = Role.Button, onClick = onTogglePastExpanded)
        ) {
            Text(
                text = stringResource(R.string.goal_inspector_past_section_count, resolvedPastGoals.size),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.inkPrimary,
                modifier = Modifier.weight(1f)
            )
            GoalInspectorChevronIcon(
                expanded = pastSectionExpanded,
                tint = theme.colors.inkSecondary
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalInspectorPastGoalsList(
    pastGoals: List<RunProgressModels.RunGoal>,
    theme: UiSkinTokens,
    visual: GoalInspectorVisualSpec,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    pillShape: Shape,
    onReuseGoal: ((RunProgressModels.RunGoal) -> Unit)?
) {
    val skinTokens = theme
    val editorial = !skinTokens.capabilities.floatingChrome
    val itemShape: Shape = RoundedCornerShape(if (editorial) 6.dp else 10.dp)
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
                    .border(if (editorial) 0.75.dp else 0.5.dp, visual.cardBorder, itemShape)
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Text(
                    text = past.title,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.colors.inkPrimary
                )
                if (past.detail.isNotBlank() && past.detail != past.title) {
                    Text(
                        text = past.detail,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = theme.colors.inkSecondary,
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
                            .background(visual.doneColor.copy(alpha = if (editorial) 0.12f else 0.14f))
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
                            color = theme.colors.inkSecondary,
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
                                color = theme.colors.inkPrimary,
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
