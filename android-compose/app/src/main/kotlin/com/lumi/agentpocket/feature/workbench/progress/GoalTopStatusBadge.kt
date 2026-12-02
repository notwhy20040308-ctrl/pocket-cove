package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule

internal data class GoalTopBadgeVisualSpec(
    val paper: Boolean,
    val containerFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float,
    val iconColor: Color,
    val breathingRingColor: Color,
    val labelColor: Color,
    val cornerRadiusDp: Float
)

/**
 * Pure dual-skin visual resolver for the top telemetry-bar Goal status badge (P-1PY):
 * - Liquid Glass: restrained warm amber outline + subtle translucent pill (respects ChatColorBudget).
 * - Paper Journal: vermilion margin ink square stamp (4.dp corners) on warm note stock, zero backdrop/probe.
 */
internal fun resolveGoalTopBadgeVisualSpec(
    paper: Boolean,
    night: Boolean
): GoalTopBadgeVisualSpec {
    if (paper) {
        val seal = JournalPaper.margin(night)
        return GoalTopBadgeVisualSpec(
            paper = true,
            containerFill = JournalPaper.note(night),
            borderColor = seal.copy(alpha = if (night) 0.72f else 0.65f),
            borderWidthDp = 0.85f,
            iconColor = seal,
            breathingRingColor = seal.copy(alpha = if (night) 0.42f else 0.34f),
            labelColor = seal,
            cornerRadiusDp = 4f
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFD97B1E)
    return GoalTopBadgeVisualSpec(
        paper = false,
        containerFill = amber.copy(alpha = if (night) 0.13f else 0.09f),
        borderColor = amber.copy(alpha = if (night) 0.50f else 0.40f),
        borderWidthDp = 0.85f,
        iconColor = amber,
        breathingRingColor = amber.copy(alpha = if (night) 0.45f else 0.35f),
        labelColor = if (night) Color(0xFFFFD38C) else Color(0xFF9A540E),
        cornerRadiusDp = 999f
    )
}

@Composable
internal fun GoalTopStatusBadge(
    paper: Boolean,
    night: Boolean,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    compactIconOnly: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spec = remember(paper, night) { resolveGoalTopBadgeVisualSpec(paper = paper, night = night) }
    val reduceMotion = LocalReduceMotion.current
    val staticBreath = remember { mutableFloatStateOf(0.85f) }
    val breathState: State<Float> = if (!reduceMotion) {
        val transition = rememberInfiniteTransition(label = "goalTopBadgeBreath")
        transition.animateFloat(
            initialValue = 0.42f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "goalTopBadgeBreathAlpha"
        )
    } else {
        staticBreath
    }
    val shape = if (paper) RoundedCornerShape(spec.cornerRadiusDp.dp) else ContinuousCapsule
    val desc = stringResource(R.string.goal_top_badge_desc)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactIconOnly) 0.dp else 3.5.dp),
        modifier = modifier
            .heightIn(min = pillHeight)
            .clip(shape)
            .background(spec.containerFill)
            .border(spec.borderWidthDp.dp, spec.borderColor, shape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compactIconOnly) 5.5.dp else if (paper) 5.5.dp else 6.5.dp)
    ) {
        // 13dp geometric concentric target mark (breathing ring deferred strictly to draw phase)
        Canvas(modifier = Modifier.size(13.dp)) {
            val pulse = breathState.value
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val outerStroke = 1.15.dp.toPx()
            val breathStroke = 0.85.dp.toPx()
            if (!reduceMotion) {
                drawCircle(
                    color = spec.breathingRingColor.copy(alpha = spec.breathingRingColor.alpha * pulse),
                    radius = size.minDimension * (0.43f + 0.05f * pulse),
                    center = center,
                    style = Stroke(width = breathStroke)
                )
            }
            drawCircle(
                color = spec.iconColor.copy(alpha = if (paper) 0.90f else 0.94f),
                radius = size.minDimension * 0.34f,
                center = center,
                style = Stroke(width = outerStroke)
            )
            drawCircle(
                color = spec.iconColor,
                radius = size.minDimension * 0.145f,
                center = center
            )
        }
        if (!compactIconOnly) {
            Text(
                text = stringResource(R.string.goal_top_badge_label),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = if (paper) FontFamily.Monospace else FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = spec.labelColor,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
