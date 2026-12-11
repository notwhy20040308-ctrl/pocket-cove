package com.lumi.agentpocket.skin.glass.surface
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CornerBasedShape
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
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import kotlin.math.exp

public fun Modifier.glassInlay(fill: Color, shape: Shape = ContinuousCapsule): Modifier {
    UiSkinDiagnostics.hit("glassInlay")
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp)
    return background(fill, fastShape)
}

// Each overlapping contour adds optical path length. Their transmissions multiply.
public fun absorptionAlpha(opticalDepth: Float): Float = 1f - exp(-opticalDepth)

// Neutral cool silver-slate fallback when no explicit theme tint is supplied (zero teal/green cast).
public val NEUTRAL_DAY_GLASS_PIGMENT = Color(0xFF7B8591)
public val NEUTRAL_DAY_GLASS_EDGE = Color(0xFF6B7785)

public fun resolveDayGlassPigment(tint: Color): Color =
    if (tint == Color.Unspecified || tint.alpha <= 0.01f) NEUTRAL_DAY_GLASS_PIGMENT
    else tint.copy(alpha = 1f)

/**
 * Derives the Beer-Lambert bevel absorption edge color strictly along [tint]'s own hue
 * (slight chromatic saturation lift + ~0.54x proportional luminance attenuation so curved
 * edges stay refined and luminous rather than muddy gray, NEVER mixing teal/green).
 * Untinted glass falls back to neutral cool silver-slate.
 */
public fun resolveDayGlassEdgeColor(tint: Color): Color {
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    if (!hasTint) return NEUTRAL_DAY_GLASS_EDGE
    val base = tint.copy(alpha = 1f)
    val luma = 0.2126f * base.red + 0.7152f * base.green + 0.0722f * base.blue
    val satBoost = 1.18f
    val rSat = (luma + (base.red - luma) * satBoost).coerceIn(0f, 1f)
    val gSat = (luma + (base.green - luma) * satBoost).coerceIn(0f, 1f)
    val bSat = (luma + (base.blue - luma) * satBoost).coerceIn(0f, 1f)
    val scale = 0.54f
    return Color(
        red = (rSat * scale).coerceIn(0f, 1f),
        green = (gSat * scale).coerceIn(0f, 1f),
        blue = (bSat * scale).coerceIn(0f, 1f),
        alpha = 1f
    )
}

/**
 * Single centralized optical veil resolver for live hardware backdrop glass surfaces (`!lightweight`).
 * Caps high-opacity fallback cores (e.g. 0.82f) so real-time blur + vibrancy + lens refraction
 * remain unmistakably crystal clear across TopBar, Composer, Progress Pill, Attachment Strip, and Jump Pill,
 * while lightweight fallback (`lightweight == true`) keeps opaque frosted legibility.
 */
public fun resolveLiveOpticalDayVeil(
    surfaceCore: Color,
    pigment: Color,
    hasTint: Boolean,
    active: Boolean,
    maxVeilAlpha: Float = 0.44f,
): Color = when {
    surfaceCore != Color.Unspecified -> {
        // Keep live optical day chrome pure luminous crystal white (no dark pigment muddying).
        surfaceCore.copy(alpha = surfaceCore.alpha.coerceAtMost(maxVeilAlpha))
    }
    active -> lerp(Color.White, pigment, 0.24f).copy(alpha = 0.24f)
    hasTint -> lerp(Color.White, pigment, 0.06f).copy(alpha = 0.20f)
    else -> Color.White.copy(alpha = 0.18f)
}

public fun Modifier.dayGlassSurface(
    shape: Shape,
    tint: Color,
    active: Boolean,
    surfaceCore: Color,
    bevel: Dp,
    lightweight: Boolean = false,
    highDetailStaticTexture: Boolean = false,
    maxLiveVeilAlpha: Float = 0.44f,
    reducedBevelBands: Boolean = false,
    rimPeakAlpha: Float? = null,
    sheenAlpha: Float? = null,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    val pigment = resolveDayGlassPigment(tint)
    val edge = resolveDayGlassEdgeColor(tint)

    // Distinguish high-opacity modal shields (surfaceCore.alpha >= 0.85f, e.g. Pad Home/Switcher/Inspector
    // floating over unblurred full-screen text) from sculpted translucent floating chrome bars (TopBar,
    // centered Pad Rail, Composer, pills) so tablets without live FBO still show genuine translucent
    // curved crystal glass instead of flat opaque white plastic slabs!
    val isOpaqueModalShield = surfaceCore != Color.Unspecified && surfaceCore.alpha >= 0.85f
    val lightweightGlazeBrush = if (lightweight) {
        val base = when {
            surfaceCore != Color.Unspecified -> surfaceCore.copy(alpha = 1f)
            active -> lerp(Color.White, pigment, 0.09f)
            else -> Color.White
        }
        if (isOpaqueModalShield) {
            val minAlpha = surfaceCore.alpha.coerceAtLeast(0.93f)
            val topStop = Color.White.copy(alpha = (minAlpha + 0.03f).coerceAtMost(0.98f))
            val midStop = base.copy(alpha = minAlpha)
            val bottomStop = lerp(base, pigment, if (hasTint) 0.03f else 0.015f).copy(alpha = (minAlpha + 0.02f).coerceAtMost(0.97f))
            Brush.verticalGradient(
                0.00f to topStop,
                0.46f to midStop,
                1.00f to bottomStop,
            )
        } else {
            val topStop = Color.White.copy(alpha = if (active) 0.84f else 0.80f)
            val midStop = lerp(base, pigment, if (hasTint) 0.045f else 0.02f).copy(alpha = if (active) 0.68f else 0.62f)
            val lowerStop = lerp(base, pigment, if (hasTint) 0.08f else 0.03f).copy(alpha = if (active) 0.74f else 0.68f)
            val bottomStop = lerp(base, pigment, if (hasTint) 0.12f else 0.04f).copy(alpha = if (active) 0.82f else 0.76f)
            Brush.verticalGradient(
                0.00f to topStop,
                0.38f to midStop,
                0.78f to lowerStop,
                1.00f to bottomStop,
            )
        }
    } else null

    val lightweightTopSpecularBrush = if (lightweight) {
        Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (isOpaqueModalShield) 0.42f else if (active) 0.64f else 0.56f),
            0.16f to Color.White.copy(alpha = if (isOpaqueModalShield) 0.10f else 0.18f),
            0.40f to Color.Transparent,
            0.84f to Color.Transparent,
            1.00f to if (isOpaqueModalShield) Color.Transparent else pigment.copy(alpha = if (hasTint) 0.09f else 0.04f),
        )
    } else null

    val liveCore = if (lightweight) {
        Color.Transparent
    } else {
        resolveLiveOpticalDayVeil(
            surfaceCore = surfaceCore,
            pigment = pigment,
            hasTint = hasTint,
            active = active,
            maxVeilAlpha = maxLiveVeilAlpha,
        )
    }

    val bevelPx = bevel.toPx().coerceAtMost(size.minDimension * 0.12f)
    val bands = if (reducedBevelBands) 3 else 6
    val depth = if (active) 0.30f else 0.19f
    val meniscusEdge = lerp(edge, pigment, 0.26f)
    val strokes = if (lightweight) null else Array(bands) { index -> Stroke(2f * bevelPx * (bands - index) / bands) }
    val absorption = if (lightweight) null else Array(bands) { index ->
        // Quadratic path through the curved bevel, integrated from the core outwards.
        val delta = (2 * index + 1).toFloat() / (bands * bands)
        meniscusEdge.copy(alpha = absorptionAlpha(depth * delta))
    }
    val lightweightRimStroke = if (lightweight) Stroke(2f * 0.85.dp.toPx()) else null
    val lightweightRimBrush = if (lightweight) {
        Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = 0.98f),
            0.36f to Color.White.copy(alpha = if (isOpaqueModalShield) 0.48f else 0.62f),
            0.72f to pigment.copy(alpha = if (active) 0.24f else 0.16f),
            1.00f to Color.White.copy(alpha = if (isOpaqueModalShield) 0.55f else 0.72f),
        )
    } else null

    // Project the light in normalized surface coordinates, even on long, narrow docks.
    val normal = Offset(1f / size.width.coerceAtLeast(1f), 1f / size.height.coerceAtLeast(1f))
    val lightAxis = normal * (2f / normal.getDistanceSquared())
    val peakRim = (rimPeakAlpha ?: 0.98f).coerceIn(0f, 1f)
    val reflection = Brush.linearGradient(
        0.00f to Color.White.copy(alpha = (0.86f * peakRim).coerceIn(0f, 1f)),
        0.14f to Color.White.copy(alpha = peakRim),
        0.34f to Color.White.copy(alpha = (0.14f * peakRim).coerceIn(0f, 1f)),
        0.48f to Color.Transparent,
        0.68f to Color.Transparent,
        0.86f to Color.White.copy(alpha = (0.24f * peakRim).coerceIn(0f, 1f)),
        1.00f to Color.White.copy(alpha = (0.78f * peakRim).coerceIn(0f, 1f)),
        start = Offset.Zero, end = lightAxis
    )
    val glintShoulderBrush = if (!lightweight && peakRim > 0.01f) {
        Brush.linearGradient(
            0.00f to Color.White.copy(alpha = (0.34f * peakRim).coerceIn(0f, 1f)),
            0.18f to Color.White.copy(alpha = (0.22f * peakRim).coerceIn(0f, 1f)),
            0.42f to Color.Transparent,
            0.74f to Color.Transparent,
            1.00f to Color.White.copy(alpha = (0.26f * peakRim).coerceIn(0f, 1f)),
            start = Offset.Zero, end = lightAxis
        )
    } else null
    val peakSheen = (sheenAlpha ?: 0.26f).coerceIn(0f, 1f)
    val skylight = Brush.linearGradient(
        0.00f to Color.White.copy(alpha = peakSheen),
        0.30f to Color.White.copy(alpha = peakSheen * 0.28f),
        0.58f to Color.Transparent,
        1.00f to lerp(Color.White, pigment, 0.35f).copy(alpha = if (hasTint) 0.08f else 0.04f),
        start = Offset.Zero, end = lightAxis
    )
    // The caller clips the outer half of each stroke to the original continuous curve.
    val glintShoulder = if (glintShoulderBrush != null) Stroke(2f * 1.85.dp.toPx()) else null
    val glint = Stroke(2f * 0.90.dp.toPx())
    val refinedStatic = lightweight && highDetailStaticTexture
    val refinedTopOuterBrush = if (refinedStatic) {
        Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = 0.96f),
            0.14f to Color.White.copy(alpha = 0.24f),
            0.28f to Color.Transparent,
            1.00f to Color.Transparent
        )
    } else null
    val refinedTopInnerBrush = if (refinedStatic) {
        Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = 0.58f),
            0.10f to Color.White.copy(alpha = 0.16f),
            0.22f to Color.Transparent,
            1.00f to Color.Transparent
        )
    } else null
    val refinedBottomContactBrush = if (refinedStatic) {
        Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.76f to Color.Transparent,
            1.00f to edge.copy(alpha = if (active) 0.30f else 0.24f)
        )
    } else null
    val refinedTopOuterStroke = if (refinedStatic) Stroke(2f * 0.65.dp.toPx()) else null
    val refinedTopInnerStroke = if (refinedStatic) Stroke(2f * 1.45.dp.toPx()) else null
    val refinedBottomContactStroke = if (refinedStatic) Stroke(2f * 0.75.dp.toPx()) else null
    onDrawBehind {
        if (lightweight) {
            drawOutline(outline, lightweightGlazeBrush!!)
            drawOutline(outline, lightweightTopSpecularBrush!!)
            if (refinedStatic) {
                drawOutline(outline, refinedBottomContactBrush!!, style = refinedBottomContactStroke!!)
                drawOutline(outline, lightweightRimBrush!!, style = lightweightRimStroke!!)
            } else {
                drawOutline(outline, lightweightRimBrush!!, style = lightweightRimStroke!!)
            }
        } else {
            drawOutline(outline, liveCore)
            drawOutline(outline, skylight)
            val fullStrokes = strokes!!
            val fullAbsorption = absorption!!
            for (i in fullStrokes.indices) drawOutline(outline, fullAbsorption[i], style = fullStrokes[i])
            if (glintShoulderBrush != null && glintShoulder != null) {
                drawOutline(outline, glintShoulderBrush, style = glintShoulder)
            }
        }
        drawOutline(outline, reflection, style = glint)
    }
}

/**
 * Multi-band 3D curved meniscus bevel for floating Night smoked-obsidian glass surfaces
 * (CHROME islands and MODAL popup cards) (P-2OP).
 * Relies on the caller's `.clip(shape)` so every `2f * width` stroke renders purely inward,
 * forming a smooth curved-lens glass edge transition instead of a flat 1px wire outline.
 */
public fun Modifier.nightCurvedGlassSurface(
    shape: Shape,
    topBase: Color,
    midBase: Color,
    botBase: Color,
    topAlpha: Float,
    midAlpha: Float,
    botAlpha: Float,
    rimColor: Color,
    bevel: Dp = 4.8.dp,
    sheenAlpha: Float = 0.075f,
    rimPeakAlpha: Float = 0.48f,
    drawBody: Boolean = true,
): Modifier = drawWithCache {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val outline = shape.createOutline(size, layoutDirection, this)
    val bodyBrush = if (drawBody) {
        Brush.verticalGradient(
            0.00f to topBase.copy(alpha = topAlpha),
            0.48f to midBase.copy(alpha = midAlpha),
            1.00f to botBase.copy(alpha = botAlpha),
        )
    } else null
    // Soft overhead dome skylight + delicate bottom internal refraction bounce
    val domeSheenBrush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = sheenAlpha),
        0.18f to Color.White.copy(alpha = sheenAlpha * 0.28f),
        0.42f to Color.Transparent,
        0.88f to Color.Transparent,
        1.00f to rimColor.copy(alpha = (sheenAlpha * 0.85f).coerceAtMost(0.08f)),
    )
    val normal = Offset(1f / w, 1f / h)
    val lightAxis = normal * (2f / normal.getDistanceSquared())

    // Clamp bevel width cleanly to both the control's short dimension (14%) and corner size.
    val dimCapPx = (size.minDimension * 0.14f).coerceAtLeast(1.0.dp.toPx())
    val maxCornerPx = if (shape is CornerBasedShape) {
        maxOf(
            shape.topStart.toPx(size, this),
            shape.topEnd.toPx(size, this),
            shape.bottomStart.toPx(size, this),
            shape.bottomEnd.toPx(size, this),
        )
    } else {
        Float.POSITIVE_INFINITY
    }
    val cornerCapPx = if (maxCornerPx > 1f) (maxCornerPx * 0.55f).coerceAtLeast(1.0.dp.toPx()) else dimCapPx
    val bevelPx = bevel.toPx()
        .coerceAtLeast(2.0.dp.toPx())
        .coerceAtMost(minOf(dimCapPx, cornerCapPx))
    val crystalRim = lerp(rimColor, Color(0xFFE6F3FF), 0.35f)
    val primaryRimBrush = Brush.linearGradient(
        0.00f to crystalRim.copy(alpha = rimPeakAlpha),
        0.16f to crystalRim.copy(alpha = rimPeakAlpha * 0.46f),
        0.48f to Color.White.copy(alpha = 0.055f),
        0.80f to crystalRim.copy(alpha = rimPeakAlpha * 0.34f),
        1.00f to crystalRim.copy(alpha = rimPeakAlpha * 0.74f),
        start = Offset.Zero,
        end = lightAxis,
    )
    // Tiny pills (< 28dp) render only a single crisp Fresnel edge with zero soft interior bleed.
    val isTinyPill = size.minDimension < 28.dp.toPx()
    val bandStrokes: Array<Stroke>
    val bandBrushes: Array<Brush>
    if (isTinyPill) {
        bandStrokes = arrayOf(Stroke(width = 2f * 1.05.dp.toPx()))
        bandBrushes = arrayOf(primaryRimBrush)
    } else {
        val bandWidths = floatArrayOf(bevelPx, bevelPx * 0.66f, bevelPx * 0.36f, 1.05.dp.toPx())
        bandStrokes = Array(bandWidths.size) { i -> Stroke(width = 2f * bandWidths[i]) }
        bandBrushes = arrayOf(
            // Deep inner meniscus body glow (soft glass wall thickness)
            Brush.linearGradient(
                0.00f to rimColor.copy(alpha = rimPeakAlpha * 0.095f),
                0.28f to rimColor.copy(alpha = rimPeakAlpha * 0.025f),
                0.55f to Color.Transparent,
                0.84f to rimColor.copy(alpha = rimPeakAlpha * 0.030f),
                1.00f to rimColor.copy(alpha = rimPeakAlpha * 0.075f),
                start = Offset.Zero,
                end = lightAxis,
            ),
            // Mid curved meniscus refraction band
            Brush.linearGradient(
                0.00f to rimColor.copy(alpha = rimPeakAlpha * 0.18f),
                0.24f to rimColor.copy(alpha = rimPeakAlpha * 0.055f),
                0.52f to Color.Black.copy(alpha = 0.08f),
                0.80f to rimColor.copy(alpha = rimPeakAlpha * 0.065f),
                1.00f to rimColor.copy(alpha = rimPeakAlpha * 0.14f),
                start = Offset.Zero,
                end = lightAxis,
            ),
            // Upper curved bevel shoulder highlight
            Brush.linearGradient(
                0.00f to rimColor.copy(alpha = rimPeakAlpha * 0.34f),
                0.20f to rimColor.copy(alpha = rimPeakAlpha * 0.12f),
                0.48f to Color.White.copy(alpha = 0.025f),
                0.78f to rimColor.copy(alpha = rimPeakAlpha * 0.11f),
                1.00f to rimColor.copy(alpha = rimPeakAlpha * 0.26f),
                start = Offset.Zero,
                end = lightAxis,
            ),
            // Primary directional 45° / 225° Fresnel specular glint
            primaryRimBrush,
        )
    }
    val outerSealStroke = Stroke(width = 2f * 0.55.dp.toPx())
    val outerSealColor = Color.Black.copy(alpha = 0.42f)

    onDrawWithContent {
        if (bodyBrush != null) {
            drawOutline(outline = outline, brush = bodyBrush)
        }
        drawOutline(outline = outline, brush = domeSheenBrush)
        drawContent()
        for (i in bandStrokes.indices) {
            drawOutline(outline = outline, brush = bandBrushes[i], style = bandStrokes[i])
        }
        drawOutline(outline = outline, color = outerSealColor, style = outerSealStroke)
    }
}
