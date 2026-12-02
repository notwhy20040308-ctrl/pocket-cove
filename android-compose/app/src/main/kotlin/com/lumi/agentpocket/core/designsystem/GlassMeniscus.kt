package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.exp

internal fun Modifier.glassInlay(fill: Color, shape: Shape = ContinuousCapsule): Modifier {
    if (TRACE_GLASS) GlassProbe.hit("glassInlay")
    return background(fill, shape)
}

// Each overlapping contour adds optical path length. Their transmissions multiply.
internal fun absorptionAlpha(opticalDepth: Float): Float = 1f - exp(-opticalDepth)

// Neutral cool silver-slate fallback when no explicit theme tint is supplied (zero teal/green cast).
internal val NEUTRAL_DAY_GLASS_PIGMENT = Color(0xFF7B8591)
internal val NEUTRAL_DAY_GLASS_EDGE = Color(0xFF565E69)

internal fun resolveDayGlassPigment(tint: Color): Color =
    if (tint == Color.Unspecified || tint.alpha <= 0.01f) NEUTRAL_DAY_GLASS_PIGMENT
    else tint.copy(alpha = 1f)

/**
 * Derives the Beer-Lambert bevel absorption edge color strictly along [tint]'s own hue
 * (slight chromatic saturation lift + ~0.46x proportional luminance darkening, NEVER mixing
 * teal/green). Untinted glass falls back to neutral cool silver-slate.
 */
internal fun resolveDayGlassEdgeColor(tint: Color): Color {
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    if (!hasTint) return NEUTRAL_DAY_GLASS_EDGE
    val base = tint.copy(alpha = 1f)
    val luma = 0.2126f * base.red + 0.7152f * base.green + 0.0722f * base.blue
    val satBoost = 1.18f
    val rSat = (luma + (base.red - luma) * satBoost).coerceIn(0f, 1f)
    val gSat = (luma + (base.green - luma) * satBoost).coerceIn(0f, 1f)
    val bSat = (luma + (base.blue - luma) * satBoost).coerceIn(0f, 1f)
    val scale = 0.46f
    return Color(
        red = (rSat * scale).coerceIn(0f, 1f),
        green = (gSat * scale).coerceIn(0f, 1f),
        blue = (bSat * scale).coerceIn(0f, 1f),
        alpha = 1f
    )
}

internal fun Modifier.dayGlassSurface(
    shape: Shape,
    tint: Color,
    active: Boolean,
    surfaceCore: Color,
    bevel: Dp
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    val pigment = resolveDayGlassPigment(tint)
    val core = when {
        surfaceCore != Color.Unspecified -> surfaceCore
        active -> pigment.copy(alpha = 0.14f)
        hasTint -> lerp(Color.White, pigment, 0.10f).copy(alpha = 0.11f)
        else -> Color.White.copy(alpha = 0.09f)
    }
    val edge = resolveDayGlassEdgeColor(tint)
    val bevelPx = bevel.toPx().coerceAtMost(size.minDimension * 0.22f)
    val bands = 6
    val strokes = Array(bands) { index -> Stroke(2f * bevelPx * (bands - index) / bands) }
    val depth = if (active) 0.90f else 0.66f
    val absorption = Array(bands) { index ->
        // Quadratic path through the curved bevel, integrated from the core outwards.
        val delta = (2 * index + 1).toFloat() / (bands * bands)
        edge.copy(alpha = absorptionAlpha(depth * delta))
    }
    // Project the light in normalized surface coordinates, even on long, narrow docks.
    val normal = Offset(1f / size.width.coerceAtLeast(1f), 1f / size.height.coerceAtLeast(1f))
    val lightAxis = normal * (2f / normal.getDistanceSquared())
    val reflection = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.58f),
        0.16f to Color.White.copy(alpha = 0.96f),
        0.45f to Color.Transparent,
        0.67f to Color.Transparent,
        1f to Color.White.copy(alpha = 0.64f),
        start = Offset.Zero, end = lightAxis
    )
    val skylight = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.24f),
        0.36f to Color.White.copy(alpha = 0.06f),
        0.64f to Color.Transparent,
        1f to pigment.copy(alpha = if (hasTint) 0.085f else 0.03f),
        start = Offset.Zero, end = lightAxis
    )
    // The caller clips the outer half of each stroke to the original continuous curve.
    val glint = Stroke(2f * 0.85.dp.toPx())
    onDrawBehind {
        drawOutline(outline, core)
        drawOutline(outline, skylight)
        for (i in strokes.indices) drawOutline(outline, absorption[i], style = strokes[i])
        drawOutline(outline, reflection, style = glint)
    }
}
