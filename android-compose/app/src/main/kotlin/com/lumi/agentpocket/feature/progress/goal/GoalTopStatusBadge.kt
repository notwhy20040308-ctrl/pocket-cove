package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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
    tokens: UiSkinTokens
): GoalTopBadgeVisualSpec {
    val night = tokens.night
    if (!tokens.capabilities.floatingChrome) {
        val seal = tokens.colors.sealAccent
        val noteFill = if (night) Color(0xFF332C24) else Color(0xFFF0E4CD)
        return GoalTopBadgeVisualSpec(
            paper = true,
            containerFill = noteFill,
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
        containerFill = amber.copy(alpha = if (night) 0.12f else 0.08f),
        borderColor = amber.copy(alpha = if (night) 0.34f else 0.28f),
        borderWidthDp = 0.65f,
        iconColor = amber,
        breathingRingColor = amber.copy(alpha = if (night) 0.34f else 0.24f),
        labelColor = if (night) Color(0xFFFFD38C) else Color(0xFF9A540E),
        cornerRadiusDp = 999f
    )
}

internal fun resolveGoalTopBadgeVisualSpec(
    paper: Boolean,
    night: Boolean
): GoalTopBadgeVisualSpec = resolveGoalTopBadgeVisualSpec(
    BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night)
)

/**
 * Unified refined minimalist pennant flag emblem for Goal Mode across top telemetry badge,
 * bottom collapsible status card, and side-handle pull pill (P-1YR).
 * Avoids visual collision with circular context gauges (`○ 93%`) while reading cleanly at 13–16dp.
 */
@Composable
internal fun GoalFlagIcon(
    tint: Color,
    fillTint: Color = tint,
    pulseState: State<Float>? = null,
    haloColor: Color = Color.Transparent,
    sizeDp: Dp = 14.dp,
    strokeWidthDp: Dp = 1.3.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(sizeDp)) {
        val pulse = pulseState?.value ?: 0.85f
        val w = size.width
        val h = size.height
        if (haloColor.alpha > 0f) {
            drawCircle(
                color = haloColor.copy(alpha = haloColor.alpha * pulse),
                radius = size.minDimension * 0.48f,
                center = Offset(w * 0.50f, h * 0.46f)
            )
        }
        val sw = strokeWidthDp.toPx()
        val mastX = w * 0.24f
        val mastTopY = h * 0.14f
        val mastBottomY = h * 0.88f

        val pennant = Path().apply {
            moveTo(mastX, mastTopY + h * 0.04f)
            cubicTo(
                w * 0.48f, h * 0.10f,
                w * 0.62f, h * 0.24f,
                w * 0.84f, h * 0.18f
            )
            lineTo(w * 0.72f, h * 0.39f)
            lineTo(w * 0.84f, h * 0.58f)
            cubicTo(
                w * 0.62f, h * 0.64f,
                w * 0.48f, h * 0.50f,
                mastX, h * 0.56f
            )
            close()
        }
        drawPath(
            path = pennant,
            color = fillTint.copy(alpha = (0.14f + 0.18f * pulse).coerceIn(0.12f, 0.38f)),
            style = Fill
        )
        drawPath(
            path = pennant,
            color = tint.copy(alpha = 0.94f),
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = tint,
            start = Offset(mastX, mastTopY),
            end = Offset(mastX, mastBottomY),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun GoalTopStatusBadge(
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    compactIconOnly: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val resolvedTokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(surfaceProvider, night, activeTokens.palette) {
            surfaceProvider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val spec = remember(resolvedTokens) { resolveGoalTopBadgeVisualSpec(resolvedTokens) }
    val editorial = !resolvedTokens.capabilities.floatingChrome
    val shape = if (editorial) RoundedCornerShape(spec.cornerRadiusDp.dp) else CircleShape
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
            .padding(horizontal = if (compactIconOnly) 6.dp else if (editorial) 5.5.dp else 6.5.dp)
    ) {
        GoalFlagIcon(
            tint = spec.iconColor,
            fillTint = spec.iconColor,
            haloColor = Color.Transparent,
            sizeDp = 13.5.dp,
            strokeWidthDp = 1.25.dp
        )
        if (!compactIconOnly) {
            Text(
                text = stringResource(R.string.goal_top_badge_label),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = resolvedTokens.typography.metaFont,
                fontWeight = FontWeight.Bold,
                color = spec.labelColor,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
