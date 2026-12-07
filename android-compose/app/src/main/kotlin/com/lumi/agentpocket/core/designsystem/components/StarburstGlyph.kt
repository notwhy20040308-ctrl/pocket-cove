package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/**
 * Unified golden 42% four-pointed starburst Bézier geometry constants (ISS-203).
 * Produces a balanced ~0.423*R diagonal waist width: fuller and crisper than 34% skinny spikes
 * while staying poised and sharper than 55% bloated diamonds.
 */
internal const val STARBURST_SHOULDER_RATIO = 0.43f
internal const val STARBURST_WING_FULLNESS = 0.035f

/**
 * Computes the normalized 45-degree diagonal waist radius (`r_diag / R`) of the sculpted starburst.
 * For default constants (`shoulderRatio = 0.43f`, `wingFullness = 0.035f`), returns `~0.4234f`.
 */
internal fun starburstDiagonalWaistRatio(
    shoulderRatio: Float = STARBURST_SHOULDER_RATIO,
    wingFullness: Float = STARBURST_WING_FULLNESS
): Float {
    val midCoord = 0.125f + 0.375f * (shoulderRatio + wingFullness)
    return (midCoord * sqrt(2.0)).toFloat()
}

/**
 * Appends the unified golden 42% sculpted four-pointed starburst closed path centered at `(cx, cy)`.
 */
internal fun Path.addSculptedStarburst(
    cx: Float,
    cy: Float,
    rx: Float,
    ry: Float = rx,
    shoulderRatio: Float = STARBURST_SHOULDER_RATIO,
    wingFullness: Float = STARBURST_WING_FULLNESS
) {
    val sx = rx * shoulderRatio
    val sy = ry * shoulderRatio
    val wx = rx * wingFullness
    val wy = ry * wingFullness
    moveTo(cx, cy - ry)
    cubicTo(cx + wx, cy - sy, cx + sx, cy - wy, cx + rx, cy)
    cubicTo(cx + sx, cy + wy, cx + wx, cy + sy, cx, cy + ry)
    cubicTo(cx - wx, cy + sy, cx - sx, cy + wy, cx - rx, cy)
    cubicTo(cx - sx, cy - wy, cx - wx, cy - sy, cx, cy - ry)
    close()
}

/**
 * Pure Compose vector four-pointed starburst glyph using the unified golden 42% geometry.
 * Strictly zero LiquidGlass / GlassProbe dependency so Paper Journal remains 100% isolated.
 */
@Composable
internal fun SculptedStarburstIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(12.dp),
    filled: Boolean = true,
    strokeWidth: Dp = 1.4.dp
) {
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val sw = strokeWidth.toPx()
        val pad = if (filled) 0f else sw * 0.5f
        val rx = (cx - pad).coerceAtLeast(0f)
        val ry = (cy - pad).coerceAtLeast(0f)
        val star = Path().apply {
            addSculptedStarburst(cx = cx, cy = cy, rx = rx, ry = ry)
        }
        if (filled) {
            drawPath(path = star, color = tint)
        } else {
            drawPath(
                path = star,
                color = tint,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
