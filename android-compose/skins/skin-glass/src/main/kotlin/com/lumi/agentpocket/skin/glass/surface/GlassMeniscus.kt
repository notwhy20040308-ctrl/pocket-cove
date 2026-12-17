package com.lumi.agentpocket.skin.glass.surface
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor

public fun Modifier.glassInlay(fill: Color, shape: Shape = ContinuousCapsule): Modifier {
    UiSkinDiagnostics.hit("glassInlay")
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp)
    return background(fill, fastShape)
}

// Each overlapping contour adds optical path length. Their transmissions multiply.
public fun absorptionAlpha(opticalDepth: Float): Float = 1f - exp(-opticalDepth)

// Neutral cool silver-slate fallback when no explicit theme tint is supplied (zero muddy cast).
public val NEUTRAL_DAY_GLASS_PIGMENT = Color(0xFF7B8591)
public val NEUTRAL_DAY_GLASS_EDGE = Color(0xFF6A7A8C)

public fun resolveDayGlassPigment(tint: Color): Color =
    if (tint == Color.Unspecified || tint.alpha <= 0.01f) NEUTRAL_DAY_GLASS_PIGMENT
    else tint.copy(alpha = 1f)

/**
 * Derives the Beer-Lambert refractive glass-wall absorption color strictly along [tint]'s own hue:
 * chromatic saturation lift (`1.24x`) + proportional crystal-depth luminance (`0.62x`, softly blended
 * 30% with pure [tint]) so curved daylight glass walls deepen richly along the theme's jewel hue
 * before catching the directional Fresnel specular glint — eliminating abrupt flat-color-to-white jumps.
 * Untinted glass falls back to neutral cool silver-slate.
 */
public fun resolveDayGlassEdgeColor(tint: Color): Color {
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    if (!hasTint) return NEUTRAL_DAY_GLASS_EDGE
    val base = tint.copy(alpha = 1f)
    val luma = 0.2126f * base.red + 0.7152f * base.green + 0.0722f * base.blue
    val satBoost = 1.24f
    val rSat = (luma + (base.red - luma) * satBoost).coerceIn(0f, 1f)
    val gSat = (luma + (base.green - luma) * satBoost).coerceIn(0f, 1f)
    val bSat = (luma + (base.blue - luma) * satBoost).coerceIn(0f, 1f)
    val scale = 0.62f
    val deepJewel = Color(
        red = (rSat * scale).coerceIn(0f, 1f),
        green = (gSat * scale).coerceIn(0f, 1f),
        blue = (bSat * scale).coerceIn(0f, 1f),
        alpha = 1f,
    )
    return lerp(deepJewel, base, 0.30f)
}

/**
 * Blends [NEUTRAL_DAY_GLASS_EDGE] with [resolveDayGlassEdgeColor] (45%) to obtain a whisper-subtle,
 * palette-harmonized optical glass-edge tint used at `<= 0.048` alpha for 3D curved-thickness
 * separation on bright pastel Day canvases (zero muddy cast, zero painted dark trench).
 */
public fun resolveAtmosphericGlassEdgeColor(tint: Color): Color =
    lerp(NEUTRAL_DAY_GLASS_EDGE, resolveDayGlassEdgeColor(tint), 0.45f)

/**
 * Pure deterministic optical specification for the unified curved glass edge transition shared across
 * ALL Liquid Glass controls (`SURFACE`, `CHROME` live & unblurred, `MODAL` portal & dialog, and
 * sidebars) in both Day and Night modes (ISS-428).
 *
 * On Android 13+ (API 33+), drives our per-pixel continuous AGSL rounded-box SDF shader
 * ([GlassEdgeOpticsShader]) with `C-infinity` exponential optical roll-off (zero chalky white
 * Canvas border, zero BlendMode.Plus white clipping, zero inner cutoff cliff, TPDF micro-dithered).
 * On API < 33, drives a matching restrained, unclipped directional gloss shoulder + Fresnel rim.
 *
 * Zero diagnostic hits so unit tests can assert cross-control optical parity and Paper isolation directly.
 */
public data class GlassEdgeTransitionSpec(
    val bevelDp: Float,
    val cushionBands: Int,
    val cushionPeakAlpha: Float,
    val cushionGrazingAlpha: Float,
    val chromaticDepth: Float,
    val chromaticWidthRatio: Float,
    val shoulderWidthDp: Float,
    val rimWidthDp: Float,
    val rimMinGrazingFactor: Float,
    val outerSealWidthDp: Float,
    val outerSealAlpha: Float,
    val useContinuousAgslShader: Boolean = false,
    val curvatureShadeAlpha: Float = 0f,
)

public fun resolveGlassEdgeTransitionSpec(
    level: UnifiedGlassLevel,
    night: Boolean,
    hasLiveBlur: Boolean,
    emphasized: Boolean = false,
    isTablet: Boolean = false,
    sdkInt: Int = Build.VERSION.SDK_INT,
): GlassEdgeTransitionSpec {
    val reduced = resolveReducedDayGlassBevelBands(isTablet = isTablet, sdkInt = sdkInt)
    val useAgsl = sdkInt >= Build.VERSION_CODES.TIRAMISU
    val bevelDp = when (level) {
        UnifiedGlassLevel.SURFACE -> if (isTablet) 10.0f else 10.5f
        UnifiedGlassLevel.CHROME -> if (isTablet) 10.8f else 11.2f
        UnifiedGlassLevel.MODAL -> if (isTablet) 10.6f else 11.0f
    }
    val cushionBands = when (level) {
        UnifiedGlassLevel.SURFACE -> if (reduced) 2 else 4
        UnifiedGlassLevel.CHROME, UnifiedGlassLevel.MODAL -> if (reduced) 3 else 6
    }
    if (night) {
        // Pure colorless smoked-obsidian crystal edge (zero painted dark trench or opaque white border).
        val cushionPeak = when (level) {
            UnifiedGlassLevel.SURFACE -> if (emphasized) 0.105f else 0.090f
            UnifiedGlassLevel.CHROME -> if (emphasized) 0.125f else 0.110f
            UnifiedGlassLevel.MODAL -> 0.100f
        }
        return GlassEdgeTransitionSpec(
            bevelDp = bevelDp,
            cushionBands = cushionBands,
            cushionPeakAlpha = cushionPeak,
            cushionGrazingAlpha = cushionPeak * 0.08f,
            chromaticDepth = 0f,
            chromaticWidthRatio = 0.50f,
            shoulderWidthDp = if (level == UnifiedGlassLevel.SURFACE) 2.20f else 2.60f,
            rimWidthDp = if (level == UnifiedGlassLevel.SURFACE) 1.40f else 1.52f,
            rimMinGrazingFactor = 0.045f,
            outerSealWidthDp = 0.75f,
            outerSealAlpha = 0.24f,
            useContinuousAgslShader = useAgsl,
            curvatureShadeAlpha = 0f,
        )
    }
    // Pure colorless crystal edge with silky C-infinity curved bevel cushion + unclipped directional Fresnel
    // (chromaticDepth = 0f: NEVER paint fixed pigment trenches; subtle <= 0.040 curvature shade preserves 3D depth).
    val cushionPeak = when (level) {
        UnifiedGlassLevel.SURFACE -> if (emphasized) 0.148f else 0.135f
        UnifiedGlassLevel.CHROME -> if (emphasized) 0.168f else 0.155f
        UnifiedGlassLevel.MODAL -> 0.135f
    }
    val shadeAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> 0.034f
        UnifiedGlassLevel.CHROME -> 0.040f
        UnifiedGlassLevel.MODAL -> 0.034f
    }
    val sealAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> 0.038f
        UnifiedGlassLevel.CHROME -> 0.045f
        UnifiedGlassLevel.MODAL -> 0.040f
    }
    return GlassEdgeTransitionSpec(
        bevelDp = bevelDp,
        cushionBands = cushionBands,
        cushionPeakAlpha = cushionPeak,
        cushionGrazingAlpha = cushionPeak * 0.07f,
        chromaticDepth = 0f,
        chromaticWidthRatio = 0.50f,
        shoulderWidthDp = if (level == UnifiedGlassLevel.SURFACE) 2.40f else 2.80f,
        rimWidthDp = if (level == UnifiedGlassLevel.SURFACE) 1.40f else 1.55f,
        rimMinGrazingFactor = 0.040f,
        outerSealWidthDp = 0.78f,
        outerSealAlpha = sealAlpha,
        useContinuousAgslShader = useAgsl,
        curvatureShadeAlpha = shadeAlpha,
    )
}

/**
 * Single centralized optical veil resolver for live hardware backdrop glass surfaces (`!lightweight`).
 */
public fun resolveLiveOpticalDayVeil(
    surfaceCore: Color,
    pigment: Color,
    hasTint: Boolean,
    active: Boolean,
    maxVeilAlpha: Float = 0.44f,
): Color = when {
    surfaceCore != Color.Unspecified -> {
        surfaceCore.copy(alpha = surfaceCore.alpha.coerceAtMost(maxVeilAlpha))
    }
    active -> lerp(Color.White, pigment, 0.20f).copy(alpha = 0.18f)
    hasTint -> lerp(Color.White, pigment, 0.06f).copy(alpha = 0.14f)
    else -> Color.White.copy(alpha = 0.13f)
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
    bodyStops: Triple<Color, Color, Color>? = null,
    bodyBrushOverride: Brush? = null,
    edgeSpec: GlassEdgeTransitionSpec? = null,
    drawBody: Boolean = true,
): Modifier {
    val resolvedSpec = edgeSpec ?: resolveGlassEdgeTransitionSpec(
        level = UnifiedGlassLevel.CHROME,
        night = false,
        hasLiveBlur = !lightweight,
        emphasized = active,
        isTablet = reducedBevelBands,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && resolvedSpec.useContinuousAgslShader) {
        val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
        val pigment = resolveDayGlassPigment(tint)
        val luminousEdge = resolveDayGlassEdgeColor(tint)
        val isOpaqueModalShield = surfaceCore != Color.Unspecified && surfaceCore.alpha >= 0.85f
        val resolvedBodyTriple: Triple<Color, Color, Color>? = when {
            !drawBody -> null
            bodyStops != null -> bodyStops
            bodyBrushOverride != null -> null
            lightweight -> {
                val base = when {
                    surfaceCore != Color.Unspecified -> surfaceCore.copy(alpha = 1f)
                    active -> lerp(Color.White, pigment, 0.09f)
                    else -> Color.White
                }
                if (isOpaqueModalShield) {
                    val minAlpha = surfaceCore.alpha.coerceAtLeast(0.93f)
                    Triple(
                        Color.White.copy(alpha = (minAlpha + 0.03f).coerceAtMost(0.98f)),
                        base.copy(alpha = minAlpha),
                        lerp(base, pigment, if (hasTint) 0.03f else 0.015f).copy(alpha = (minAlpha + 0.02f).coerceAtMost(0.97f)),
                    )
                } else {
                    Triple(
                        Color.White.copy(alpha = if (active) 0.84f else 0.80f),
                        lerp(base, pigment, if (hasTint) 0.045f else 0.02f).copy(alpha = if (active) 0.68f else 0.62f),
                        lerp(base, pigment, if (hasTint) 0.10f else 0.04f).copy(alpha = if (active) 0.80f else 0.74f),
                    )
                }
            }
            else -> {
                val liveCore = resolveLiveOpticalDayVeil(
                    surfaceCore = surfaceCore,
                    pigment = pigment,
                    hasTint = hasTint,
                    active = active,
                    maxVeilAlpha = maxLiveVeilAlpha,
                )
                val coreRgb = liveCore.copy(alpha = 1f)
                val topA = (liveCore.alpha * 1.15f).coerceIn(0f, maxLiveVeilAlpha)
                val midA = (liveCore.alpha * 0.62f).coerceIn(0f, maxLiveVeilAlpha)
                val botA = (liveCore.alpha * 0.92f).coerceIn(0f, maxLiveVeilAlpha)
                Triple(
                    lerp(Color.White, coreRgb, 0.42f).copy(alpha = topA),
                    coreRgb.copy(alpha = midA),
                    lerp(coreRgb, luminousEdge, if (hasTint) 0.08f else 0.04f).copy(alpha = botA),
                )
            }
        }
        val requestedBevelDp = if (edgeSpec != null) resolvedSpec.bevelDp else maxOf(bevel.value, resolvedSpec.bevelDp)
        return this.glassCurvedBevelFinish(
            shape = shape,
            night = false,
            rimColor = Color.White,
            edgeTint = tint,
            bevelDp = requestedBevelDp,
            rimWidthDp = resolvedSpec.rimWidthDp,
            rimPeak = (rimPeakAlpha ?: 0.54f).coerceIn(0f, 0.64f),
            cushionPeak = resolvedSpec.cushionPeakAlpha,
            curvatureShadeAlpha = resolvedSpec.curvatureShadeAlpha,
            outerSealAlpha = resolvedSpec.outerSealAlpha,
            skylightPeak = (sheenAlpha ?: 0.08f).coerceIn(0f, 0.22f),
            rimMinGrazing = resolvedSpec.rimMinGrazingFactor,
            bodyStops = resolvedBodyTriple,
            bodyBrushOverride = if (drawBody && resolvedBodyTriple == null) bodyBrushOverride else null,
        )
    }

    return drawWithCache {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val outline = shape.createOutline(size, layoutDirection, this)
    val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
    val pigment = resolveDayGlassPigment(tint)
    val luminousEdge = resolveDayGlassEdgeColor(tint)

    val isOpaqueModalShield = surfaceCore != Color.Unspecified && surfaceCore.alpha >= 0.85f
    val resolvedBodyTriple: Triple<Color, Color, Color>? = when {
        !drawBody -> null
        bodyStops != null -> bodyStops
        bodyBrushOverride != null -> null
        lightweight -> {
            val base = when {
                surfaceCore != Color.Unspecified -> surfaceCore.copy(alpha = 1f)
                active -> lerp(Color.White, pigment, 0.09f)
                else -> Color.White
            }
            if (isOpaqueModalShield) {
                val minAlpha = surfaceCore.alpha.coerceAtLeast(0.93f)
                Triple(
                    Color.White.copy(alpha = (minAlpha + 0.03f).coerceAtMost(0.98f)),
                    base.copy(alpha = minAlpha),
                    lerp(base, pigment, if (hasTint) 0.03f else 0.015f).copy(alpha = (minAlpha + 0.02f).coerceAtMost(0.97f)),
                )
            } else {
                Triple(
                    Color.White.copy(alpha = if (active) 0.84f else 0.80f),
                    lerp(base, pigment, if (hasTint) 0.045f else 0.02f).copy(alpha = if (active) 0.68f else 0.62f),
                    lerp(base, pigment, if (hasTint) 0.10f else 0.04f).copy(alpha = if (active) 0.80f else 0.74f),
                )
            }
        }
        else -> {
            val liveCore = resolveLiveOpticalDayVeil(
                surfaceCore = surfaceCore,
                pigment = pigment,
                hasTint = hasTint,
                active = active,
                maxVeilAlpha = maxLiveVeilAlpha,
            )
            val coreRgb = liveCore.copy(alpha = 1f)
            val topA = (liveCore.alpha * 1.15f).coerceIn(0f, maxLiveVeilAlpha)
            val midA = (liveCore.alpha * 0.62f).coerceIn(0f, maxLiveVeilAlpha)
            val botA = (liveCore.alpha * 0.92f).coerceIn(0f, maxLiveVeilAlpha)
            Triple(
                lerp(Color.White, coreRgb, 0.42f).copy(alpha = topA),
                coreRgb.copy(alpha = midA),
                lerp(coreRgb, luminousEdge, if (hasTint) 0.08f else 0.04f).copy(alpha = botA),
            )
        }
    }

    val dimCapPx = (size.minDimension * 0.28f).coerceAtLeast(2.0.dp.toPx())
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
    val cornerCapPx = if (maxCornerPx > 1f) (maxCornerPx * 0.85f).coerceAtLeast(2.5.dp.toPx()) else dimCapPx
    val requestedBevelDp = if (edgeSpec != null) resolvedSpec.bevelDp.dp else maxOf(bevel, resolvedSpec.bevelDp.dp)
    val bevelPx = requestedBevelDp.toPx()
        .coerceAtLeast(2.5.dp.toPx())
        .coerceAtMost(minOf(dimCapPx, cornerCapPx))
    val peakRim = (rimPeakAlpha ?: 0.54f).coerceIn(0f, 0.64f)
    val peakSheen = (sheenAlpha ?: 0.08f).coerceIn(0f, 0.22f)
    val atmosphericEdge = resolveAtmosphericGlassEdgeColor(tint)

    // Path 2 (API < 33 Tablet / JVM fallback): crisp, restrained non-chalky directional glass finish.
    val bodyBrush: Brush? = when {
        !drawBody -> null
        bodyBrushOverride != null -> bodyBrushOverride
        resolvedBodyTriple != null -> Brush.verticalGradient(
            0.00f to resolvedBodyTriple.first,
            0.48f to resolvedBodyTriple.second,
            1.00f to resolvedBodyTriple.third,
        )
        else -> null
    }
    val normal = Offset(1f / w, 1f / h)
    val lightAxis = normal * (2f / normal.getDistanceSquared())
    val minGrazing = resolvedSpec.rimMinGrazingFactor.coerceIn(0.03f, 0.14f)

    val skylight = if (peakSheen > 0.005f) {
        Brush.linearGradient(
            0.00f to Color.White.copy(alpha = peakSheen),
            0.30f to Color.White.copy(alpha = peakSheen * 0.24f),
            0.56f to Color.Transparent,
            1.00f to Color.Transparent,
            start = Offset.Zero,
            end = lightAxis,
        )
    } else null

    val isTinyPill = size.minDimension < 22.dp.toPx()
    val bands = resolvedSpec.cushionBands.coerceIn(2, 6)
    val fallbackBevelPx = bevelPx.coerceAtMost(size.minDimension * 0.16f)
    val absorptionStrokes = if (!isTinyPill && resolvedSpec.chromaticDepth > 0.005f) {
        Array(bands) { index -> Stroke(2f * fallbackBevelPx * (bands - index) / bands) }
    } else null
    val absorptionColors = if (absorptionStrokes != null) {
        Array(bands) { index ->
            val delta = (2 * index + 1).toFloat() / (bands * bands)
            luminousEdge.copy(alpha = absorptionAlpha(resolvedSpec.chromaticDepth * delta))
        }
    } else null

    val glintShoulderBrush = if (peakRim > 0.01f && !isTinyPill) {
        Brush.linearGradient(
            0.00f to Color.White.copy(alpha = (resolvedSpec.cushionPeakAlpha * 1.10f).coerceIn(0f, 0.22f)),
            0.18f to Color.White.copy(alpha = (resolvedSpec.cushionPeakAlpha * 0.42f).coerceIn(0f, 0.12f)),
            0.48f to Color.White.copy(alpha = 0.015f),
            0.82f to Color.White.copy(alpha = (resolvedSpec.cushionPeakAlpha * 0.30f).coerceIn(0f, 0.09f)),
            1.00f to Color.White.copy(alpha = (resolvedSpec.cushionPeakAlpha * 0.62f).coerceIn(0f, 0.15f)),
            start = Offset.Zero,
            end = lightAxis,
        )
    } else null
    val reflection = Brush.linearGradient(
        0.00f to Color.White.copy(alpha = peakRim),
        0.14f to Color.White.copy(alpha = (peakRim * 0.56f).coerceIn(0f, 1f)),
        0.34f to Color.White.copy(alpha = (peakRim * 0.14f).coerceIn(0f, 1f)),
        0.50f to Color.White.copy(alpha = (minGrazing * peakRim).coerceIn(0f, 1f)),
        0.72f to Color.White.copy(alpha = (peakRim * 0.12f).coerceIn(0f, 1f)),
        0.88f to Color.White.copy(alpha = (peakRim * 0.34f).coerceIn(0f, 1f)),
        1.00f to Color.White.copy(alpha = (peakRim * 0.56f).coerceIn(0f, 1f)),
        start = Offset.Zero,
        end = lightAxis,
    )
    val glintShoulder = if (glintShoulderBrush != null) Stroke(2f * resolvedSpec.shoulderWidthDp.dp.toPx()) else null
    val glint = Stroke(2f * (resolvedSpec.rimWidthDp * 0.68f).dp.toPx())
    val outerSealColor = atmosphericEdge.copy(alpha = resolvedSpec.outerSealAlpha.coerceIn(0f, 0.08f))
    val outerSealStroke = if (resolvedSpec.outerSealAlpha > 0.004f) {
        Stroke(2f * (resolvedSpec.outerSealWidthDp * 0.65f).dp.toPx())
    } else null

    val refinedStatic = lightweight && highDetailStaticTexture
    val refinedBottomContactBrush = if (refinedStatic) {
        Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.78f to Color.Transparent,
            1.00f to luminousEdge.copy(alpha = if (active) 0.16f else 0.10f),
        )
    } else null
    val refinedBottomContactStroke = if (refinedStatic) Stroke(2f * 0.75.dp.toPx()) else null

    onDrawWithContent {
        if (bodyBrush != null) {
            drawOutline(outline, bodyBrush)
        }
        if (skylight != null) {
            drawOutline(outline, skylight)
        }
        if (absorptionStrokes != null && absorptionColors != null) {
            for (i in absorptionStrokes.indices) {
                drawOutline(outline, absorptionColors[i], style = absorptionStrokes[i])
            }
        }
        if (refinedBottomContactBrush != null && refinedBottomContactStroke != null) {
            drawOutline(outline, refinedBottomContactBrush, style = refinedBottomContactStroke)
        }
        drawContent()
        if (glintShoulderBrush != null && glintShoulder != null) {
            drawOutline(outline, glintShoulderBrush, style = glintShoulder)
        }
        drawOutline(outline, reflection, style = glint)
        if (outerSealStroke != null) {
            drawOutline(outline, outerSealColor, style = outerSealStroke)
        }
    }
    }
}

/**
 * Unified 3D curved meniscus optics for Night smoked-obsidian glass surfaces across ALL levels
 * (`SURFACE` cards/pills, `CHROME` floating islands, and `MODAL` popup cards) (P-2OP / ISS-428).
 * Uses continuous per-pixel AGSL SDF shading on Android 13+ and clean curved bands on API < 33.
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
    bevel: Dp = 11.5.dp,
    sheenAlpha: Float = 0.075f,
    rimPeakAlpha: Float = 0.48f,
    drawBody: Boolean = true,
    tint: Color = Color.Unspecified,
    emphasized: Boolean = false,
    edgeSpec: GlassEdgeTransitionSpec? = null,
): Modifier {
    val resolvedSpec = edgeSpec ?: resolveGlassEdgeTransitionSpec(
        level = UnifiedGlassLevel.CHROME,
        night = true,
        hasLiveBlur = !drawBody,
        emphasized = emphasized,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && resolvedSpec.useContinuousAgslShader) {
        val requestedBevelDp = if (edgeSpec != null) resolvedSpec.bevelDp else maxOf(bevel.value, resolvedSpec.bevelDp)
        val nightBody = if (drawBody) {
            Triple(
                topBase.copy(alpha = topAlpha),
                midBase.copy(alpha = midAlpha),
                botBase.copy(alpha = botAlpha),
            )
        } else {
            null
        }
        return this.glassCurvedBevelFinish(
            shape = shape,
            night = true,
            rimColor = rimColor,
            edgeTint = tint,
            bevelDp = requestedBevelDp,
            rimWidthDp = resolvedSpec.rimWidthDp,
            rimPeak = rimPeakAlpha.coerceIn(0f, 0.60f),
            cushionPeak = resolvedSpec.cushionPeakAlpha,
            curvatureShadeAlpha = resolvedSpec.chromaticDepth,
            outerSealAlpha = resolvedSpec.outerSealAlpha,
            skylightPeak = sheenAlpha,
            rimMinGrazing = resolvedSpec.rimMinGrazingFactor,
            bodyStops = nightBody,
        )
    }

    return drawWithCache {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val outline = shape.createOutline(size, layoutDirection, this)
    val crystalRim = lerp(rimColor, Color(0xFFE6F3FF), 0.35f)

    // Path 2 (API < 33 Tablet / JVM fallback): crisp curved obsidian bevel without chalky white bands.
    val bodyBrush = if (drawBody) {
        Brush.verticalGradient(
            0.00f to topBase.copy(alpha = topAlpha),
            0.48f to midBase.copy(alpha = midAlpha),
            1.00f to botBase.copy(alpha = botAlpha),
        )
    } else null
    val domeSheenBrush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = sheenAlpha),
        0.18f to Color.White.copy(alpha = sheenAlpha * 0.28f),
        0.42f to Color.Transparent,
        0.88f to Color.Transparent,
        1.00f to rimColor.copy(alpha = (sheenAlpha * 0.85f).coerceAtMost(0.08f)),
    )
    val normal = Offset(1f / w, 1f / h)
    val lightAxis = normal * (2f / normal.getDistanceSquared())
    val minGrazing = resolvedSpec.rimMinGrazingFactor.coerceIn(0.04f, 0.20f)
    val clampedNightRim = rimPeakAlpha.coerceIn(0f, 0.60f)
    val primaryRimBrush = Brush.linearGradient(
        0.00f to crystalRim.copy(alpha = clampedNightRim),
        0.16f to crystalRim.copy(alpha = clampedNightRim * 0.48f),
        0.48f to crystalRim.copy(alpha = (clampedNightRim * minGrazing).coerceAtLeast(0.03f)),
        0.80f to crystalRim.copy(alpha = clampedNightRim * 0.34f),
        1.00f to crystalRim.copy(alpha = clampedNightRim * 0.56f),
        start = Offset.Zero,
        end = lightAxis,
    )
    val isTinyPill = size.minDimension < 22.dp.toPx()
    val shoulderStroke = if (!isTinyPill) Stroke(width = 2f * resolvedSpec.shoulderWidthDp.dp.toPx()) else null
    val shoulderBrush = if (!isTinyPill) {
        Brush.linearGradient(
            0.00f to crystalRim.copy(alpha = clampedNightRim * 0.24f),
            0.20f to crystalRim.copy(alpha = clampedNightRim * 0.10f),
            0.50f to crystalRim.copy(alpha = clampedNightRim * 0.03f),
            0.80f to crystalRim.copy(alpha = clampedNightRim * 0.08f),
            1.00f to crystalRim.copy(alpha = clampedNightRim * 0.16f),
            start = Offset.Zero,
            end = lightAxis,
        )
    } else null
    val primaryRimStroke = Stroke(width = 2f * (resolvedSpec.rimWidthDp * 0.68f).dp.toPx())
    val outerSealStroke = Stroke(width = 2f * (resolvedSpec.outerSealWidthDp * 0.65f).dp.toPx())
    val outerSealColor = Color.Black.copy(alpha = resolvedSpec.outerSealAlpha)

    onDrawWithContent {
        if (bodyBrush != null) {
            drawOutline(outline = outline, brush = bodyBrush)
        }
        drawOutline(outline = outline, brush = domeSheenBrush)
        drawContent()
        if (shoulderBrush != null && shoulderStroke != null) {
            drawOutline(outline = outline, brush = shoulderBrush, style = shoulderStroke)
        }
        drawOutline(outline = outline, brush = primaryRimBrush, style = primaryRimStroke)
        drawOutline(outline = outline, color = outerSealColor, style = outerSealStroke)
    }
    }
}

/**
 * Reusable curved glass edge-transition finish (no body fill) for glass surfaces that own their own
 * backing veil (e.g. Dialog sheets, backdrop-excluded islands, and floating sidebars), keeping
 * 100% visual edge-transition parity with [unifiedGlassSurface] (ISS-428).
 */
public fun Modifier.glassCurvedEdgeOverlay(
    shape: Shape,
    night: Boolean,
    level: UnifiedGlassLevel,
    tint: Color = Color.Unspecified,
    emphasized: Boolean = false,
    rimColor: Color = if (night) Color(0xFFD4DAE4) else Color.White,
    rimPeakAlpha: Float = if (night) 0.46f else 0.56f,
    sheenAlpha: Float = if (night) 0.055f else 0.075f,
    isTablet: Boolean = false,
): Modifier {
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 20.dp)
    val spec = resolveGlassEdgeTransitionSpec(
        level = level,
        night = night,
        hasLiveBlur = true,
        emphasized = emphasized,
        isTablet = isTablet,
    )
    return if (night) {
        this.nightCurvedGlassSurface(
            shape = fastShape,
            topBase = Color.Transparent,
            midBase = Color.Transparent,
            botBase = Color.Transparent,
            topAlpha = 0f,
            midAlpha = 0f,
            botAlpha = 0f,
            rimColor = rimColor,
            bevel = spec.bevelDp.dp,
            sheenAlpha = sheenAlpha,
            rimPeakAlpha = rimPeakAlpha,
            drawBody = false,
            tint = tint,
            emphasized = emphasized,
            edgeSpec = spec,
        )
    } else {
        this.dayGlassSurface(
            shape = fastShape,
            tint = tint,
            active = emphasized,
            surfaceCore = Color.Transparent,
            bevel = spec.bevelDp.dp,
            lightweight = false,
            reducedBevelBands = resolveReducedDayGlassBevelBands(isTablet = isTablet),
            rimPeakAlpha = rimPeakAlpha,
            sheenAlpha = sheenAlpha,
            edgeSpec = spec,
            drawBody = false,
        )
    }
}

internal fun resolveSafeGlassBevelPx(
    requestedPx: Float,
    minBevelPx: Float,
    minDimensionPx: Float,
): Float {
    val maxBevelPx = (minDimensionPx * 0.28f).coerceAtLeast(1f)
    val safeMinPx = minOf(minBevelPx, maxBevelPx).coerceAtLeast(1f)
    return requestedPx.coerceIn(safeMinPx, maxBevelPx)
}

internal data class PerimeterStripRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val area: Float
        get() = width * height
}

/**
 * Computes the exact minimum perimeter strip thickness `S` that covers 100% of every rounded-rect
 * pixel with SDF inward depth `depthIn <= reachPx`, including the 45° diagonal rounded corner arc
 * where `depthIn(S, S) = S * sqrt(2) - r * (sqrt(2) - 1) >= reachPx` (P-40E).
 */
internal fun resolveCornerSafePerimeterStripPx(
    reachPx: Float,
    maxCornerRadiusPx: Float,
): Float {
    val safeReach = reachPx.coerceAtLeast(1f)
    val safeRadius = maxCornerRadiusPx.coerceAtLeast(0f)
    val cornerBound = 0.7072f * safeReach + 0.2929f * safeRadius
    return maxOf(safeReach, cornerBound) + 2f
}

/**
 * Splits a `[0..widthPx] x [0..heightPx]` surface into 4 pairwise-disjoint perimeter rectangles
 * (`top`, `bottom`, `left`, `right`) of thickness `>= stripPx` whenever the interior hole is large
 * enough (`widthPx > strip * 2.2f && heightPx > strip * 2.2f`); returns `null` on small/tiny
 * widgets so callers fall back to a single `drawRect(brush)` with zero overlap and zero crash.
 */
internal fun resolvePerimeterStripRects(
    widthPx: Float,
    heightPx: Float,
    stripPx: Float,
): List<PerimeterStripRect>? {
    if (widthPx <= 0f || heightPx <= 0f || stripPx <= 0f) return null
    val s = ceil(stripPx).coerceAtLeast(1f)
    if (widthPx <= s * 2.2f || heightPx <= s * 2.2f) return null
    val topBottom = s
    val bottomTop = floor(heightPx - s)
    val leftRight = s
    val rightLeft = floor(widthPx - s)
    if (bottomTop <= topBottom || rightLeft <= leftRight) return null
    return listOf(
        PerimeterStripRect(left = 0f, top = 0f, right = widthPx, bottom = topBottom),
        PerimeterStripRect(left = 0f, top = bottomTop, right = widthPx, bottom = heightPx),
        PerimeterStripRect(left = 0f, top = topBottom, right = leftRight, bottom = bottomTop),
        PerimeterStripRect(left = rightLeft, top = topBottom, right = widthPx, bottom = bottomTop),
    )
}

internal fun DrawScope.drawPerimeterStrips(
    strips: List<PerimeterStripRect>?,
    brush: Brush,
) {
    if (strips == null) {
        drawRect(brush = brush)
        return
    }
    for (i in strips.indices) {
        val r = strips[i]
        drawRect(
            brush = brush,
            topLeft = Offset(r.left, r.top),
            size = Size(r.width, r.height),
        )
    }
}

internal fun DrawScope.drawPerimeterStrips(
    w: Float,
    h: Float,
    stripPx: Float,
    brush: Brush,
) {
    drawPerimeterStrips(
        strips = resolvePerimeterStripRects(widthPx = w, heightPx = h, stripPx = stripPx),
        brush = brush,
    )
}

/**
 * Hardware linear-gradient equivalent of `BODY_AND_BEVEL_AGSL`'s soft diagonal top-left skylight
 * (`uParams.y * max(1 - diag * 1.40, 0)^2`, where `diag = (x/w + y/h) * 0.5`), allowing large
 * cards and chat bubbles to run zero-AGSL skylight + 4-strip perimeter bevel rasterization (P-40E).
 */
private fun createDiagonalSkylightBrush(
    w: Float,
    h: Float,
    skylightPeak: Float,
): Brush {
    val peak = skylightPeak.coerceIn(0f, 0.45f)
    val normal = Offset(1f / w.coerceAtLeast(1f), 1f / h.coerceAtLeast(1f))
    val lightAxis = normal * (2f / normal.getDistanceSquared())
    return Brush.linearGradient(
        0.00f to Color.White.copy(alpha = peak),
        0.18f to Color.White.copy(alpha = peak * 0.56f),
        0.36f to Color.White.copy(alpha = peak * 0.25f),
        0.54f to Color.White.copy(alpha = peak * 0.06f),
        0.72f to Color.Transparent,
        1.00f to Color.Transparent,
        start = Offset.Zero,
        end = lightAxis,
    )
}

/**
 * Unified cached & pooled AGSL curved-glass bevel & unclipped directional Fresnel edge finish for
 * `kyant-backdrop`-powered surfaces (`CHROME` bars/dock/orbs, `SURFACE` cards, `MODAL` sheets,
 * and `chatBubbleGlass`), reusing pre-compiled [RuntimeShader] instances per attached Modifier.Node
 * across resizes, streaming growth, and LazyColumn recycles (ISS-428 / ISS-445).
 */
internal fun Modifier.glassCurvedBevelFinish(
    shape: Shape,
    night: Boolean,
    rimColor: Color,
    edgeTint: Color,
    bevelDp: Float,
    rimWidthDp: Float,
    rimPeak: Float,
    cushionPeak: Float,
    curvatureShadeAlpha: Float,
    outerSealAlpha: Float,
    skylightPeak: Float,
    rimMinGrazing: Float = if (night) 0.045f else 0.040f,
    bodyStops: Triple<Color, Color, Color>? = null,
    bodyBrushOverride: Brush? = null,
): Modifier = this.then(
    GlassCurvedBevelElement(
        shape = shape,
        night = night,
        rimColor = rimColor,
        edgeTint = edgeTint,
        bevelDp = bevelDp,
        rimWidthDp = rimWidthDp,
        rimPeak = rimPeak,
        cushionPeak = cushionPeak,
        curvatureShadeAlpha = curvatureShadeAlpha,
        outerSealAlpha = outerSealAlpha,
        skylightPeak = skylightPeak,
        rimMinGrazing = rimMinGrazing,
        bodyStops = bodyStops,
        bodyBrushOverride = bodyBrushOverride,
    ),
)

private data class GlassCurvedBevelElement(
    val shape: Shape,
    val night: Boolean,
    val rimColor: Color,
    val edgeTint: Color,
    val bevelDp: Float,
    val rimWidthDp: Float,
    val rimPeak: Float,
    val cushionPeak: Float,
    val curvatureShadeAlpha: Float,
    val outerSealAlpha: Float,
    val skylightPeak: Float,
    val rimMinGrazing: Float,
    val bodyStops: Triple<Color, Color, Color>?,
    val bodyBrushOverride: Brush?,
) : ModifierNodeElement<GlassCurvedBevelNode>() {
    override fun create(): GlassCurvedBevelNode = GlassCurvedBevelNode(
        shape = shape,
        night = night,
        rimColor = rimColor,
        edgeTint = edgeTint,
        bevelDp = bevelDp,
        rimWidthDp = rimWidthDp,
        rimPeak = rimPeak,
        cushionPeak = cushionPeak,
        curvatureShadeAlpha = curvatureShadeAlpha,
        outerSealAlpha = outerSealAlpha,
        skylightPeak = skylightPeak,
        rimMinGrazing = rimMinGrazing,
        bodyStops = bodyStops,
        bodyBrushOverride = bodyBrushOverride,
    )

    override fun update(node: GlassCurvedBevelNode) {
        node.updateParams(
            shape = shape,
            night = night,
            rimColor = rimColor,
            edgeTint = edgeTint,
            bevelDp = bevelDp,
            rimWidthDp = rimWidthDp,
            rimPeak = rimPeak,
            cushionPeak = cushionPeak,
            curvatureShadeAlpha = curvatureShadeAlpha,
            outerSealAlpha = outerSealAlpha,
            skylightPeak = skylightPeak,
            rimMinGrazing = rimMinGrazing,
            bodyStops = bodyStops,
            bodyBrushOverride = bodyBrushOverride,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "glassCurvedBevelFinish"
        properties["night"] = night
        properties["bevelDp"] = bevelDp
        properties["rimPeak"] = rimPeak
    }
}

private class GlassCurvedBevelNode(
    private var shape: Shape,
    private var night: Boolean,
    private var rimColor: Color,
    private var edgeTint: Color,
    private var bevelDp: Float,
    private var rimWidthDp: Float,
    private var rimPeak: Float,
    private var cushionPeak: Float,
    private var curvatureShadeAlpha: Float,
    private var outerSealAlpha: Float,
    private var skylightPeak: Float,
    private var rimMinGrazing: Float,
    private var bodyStops: Triple<Color, Color, Color>?,
    private var bodyBrushOverride: Brush?,
) : Modifier.Node(), DrawModifierNode {
    private var bevelShader: RuntimeShader? = null
    private var rimShader: RuntimeShader? = null

    private var dirty: Boolean = true
    private var lastW: Float = Float.NaN
    private var lastH: Float = Float.NaN
    private var lastDensity: Float = Float.NaN
    private var lastLayoutDirection: LayoutDirection? = null

    private var cachedBodyBrush: Brush? = null
    private var cachedBodyOutline: Outline? = null
    private var cachedSkylightBrush: Brush? = null
    private var cachedBevelStrips: List<PerimeterStripRect>? = null
    private var cachedRimStrips: List<PerimeterStripRect>? = null
    private var cachedBevelBrush: Brush? = null
    private var cachedRimBrush: Brush? = null
    private var cachedFallbackOutline: Outline? = null
    private var cachedFallbackRimBrush: Brush? = null
    private var cachedFallbackStroke: Stroke? = null

    override fun onAttach() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bevelShader = GlassEdgeOpticsShader.acquireBodyShader()
            rimShader = GlassEdgeOpticsShader.acquireRimShader()
        }
        dirty = true
    }

    override fun onDetach() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GlassEdgeOpticsShader.releaseBodyShader(bevelShader)
            GlassEdgeOpticsShader.releaseRimShader(rimShader)
        }
        bevelShader = null
        rimShader = null
        clearCache()
    }

    fun updateParams(
        shape: Shape,
        night: Boolean,
        rimColor: Color,
        edgeTint: Color,
        bevelDp: Float,
        rimWidthDp: Float,
        rimPeak: Float,
        cushionPeak: Float,
        curvatureShadeAlpha: Float,
        outerSealAlpha: Float,
        skylightPeak: Float,
        rimMinGrazing: Float,
        bodyStops: Triple<Color, Color, Color>?,
        bodyBrushOverride: Brush?,
    ) {
        this.shape = shape
        this.night = night
        this.rimColor = rimColor
        this.edgeTint = edgeTint
        this.bevelDp = bevelDp
        this.rimWidthDp = rimWidthDp
        this.rimPeak = rimPeak
        this.cushionPeak = cushionPeak
        this.curvatureShadeAlpha = curvatureShadeAlpha
        this.outerSealAlpha = outerSealAlpha
        this.skylightPeak = skylightPeak
        this.rimMinGrazing = rimMinGrazing
        this.bodyStops = bodyStops
        this.bodyBrushOverride = bodyBrushOverride
        dirty = true
    }

    private fun clearCache() {
        cachedBodyBrush = null
        cachedBodyOutline = null
        cachedSkylightBrush = null
        cachedBevelStrips = null
        cachedRimStrips = null
        cachedBevelBrush = null
        cachedRimBrush = null
        cachedFallbackOutline = null
        cachedFallbackRimBrush = null
        cachedFallbackStroke = null
        lastW = Float.NaN
        lastH = Float.NaN
        lastDensity = Float.NaN
        lastLayoutDirection = null
        dirty = true
    }

    private fun rebuildCache(scope: ContentDrawScope) {
        val w = scope.size.width
        val h = scope.size.height
        val densityVal = scope.density
        val layoutDir = scope.layoutDirection
        lastW = w
        lastH = h
        lastDensity = densityVal
        lastLayoutDirection = layoutDir
        dirty = false

        val minDim = scope.size.minDimension
        val bevelPx = resolveSafeGlassBevelPx(
            requestedPx = with(scope) { bevelDp.dp.toPx() },
            minBevelPx = with(scope) { 2.5.dp.toPx() },
            minDimensionPx = minDim,
        )
        val rimWidthPx = with(scope) { rimWidthDp.dp.toPx() }.coerceAtLeast(1f)
        val resolvedRim = if (night) lerp(rimColor, Color(0xFFE6F3FF), 0.38f) else Color.White
        val atmosphericEdge = if (night) Color.Black else resolveAtmosphericGlassEdgeColor(edgeTint)

        val stops = bodyStops
        cachedBodyBrush = when {
            stops != null -> Brush.verticalGradient(
                0.00f to stops.first,
                0.48f to stops.second,
                1.00f to stops.third,
            )
            bodyBrushOverride != null -> bodyBrushOverride
            else -> null
        }
        cachedBodyOutline = if (cachedBodyBrush != null) {
            shape.createOutline(scope.size, layoutDir, scope)
        } else {
            null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activeBevelShader = bevelShader ?: GlassEdgeOpticsShader.acquireBodyShader().also { bevelShader = it }
            val activeRimShader = rimShader ?: GlassEdgeOpticsShader.acquireRimShader().also { rimShader = it }
            if (activeBevelShader != null && activeRimShader != null) {
                val radiiPx = GlassEdgeOpticsShader.resolveCornerRadiiPx(
                    shape = shape,
                    size = scope.size,
                    layoutDirection = layoutDir,
                    density = scope,
                )
                val maxCornerRadiusPx = radiiPx.maxOrNull() ?: 0f
                val bevelStripPx = resolveCornerSafePerimeterStripPx(
                    reachPx = maxOf(bevelPx * 3.5f, 24f),
                    maxCornerRadiusPx = maxCornerRadiusPx,
                )
                val rimStripPx = resolveCornerSafePerimeterStripPx(
                    reachPx = maxOf(rimWidthPx * 4.8f, 10f),
                    maxCornerRadiusPx = maxCornerRadiusPx,
                )
                val bevelStrips = resolvePerimeterStripRects(widthPx = w, heightPx = h, stripPx = bevelStripPx)
                val rimStrips = resolvePerimeterStripRects(widthPx = w, heightPx = h, stripPx = rimStripPx)
                val hwSkylightBrush = if (bevelStrips != null && skylightPeak > 0.002f) {
                    createDiagonalSkylightBrush(w = w, h = h, skylightPeak = skylightPeak)
                } else {
                    null
                }
                val bevelBrush = GlassEdgeOpticsShader.updateBodyAndBevelBrush(
                    shader = activeBevelShader,
                    size = scope.size,
                    cornerRadiiPx = radiiPx,
                    bevelPx = bevelPx,
                    bodyTop = Color.Transparent,
                    bodyMid = Color.Transparent,
                    bodyBot = Color.Transparent,
                    jewelTint = atmosphericEdge,
                    chromaticDepth = if (night) 0f else curvatureShadeAlpha,
                    rimColor = resolvedRim,
                    shoulderPeak = cushionPeak,
                    skylightPeak = if (bevelStrips != null) 0f else skylightPeak,
                    grazingWrap = rimMinGrazing,
                    night = night,
                )
                val rimBrush = GlassEdgeOpticsShader.updateSpecularRimBrush(
                    shader = activeRimShader,
                    size = scope.size,
                    cornerRadiiPx = radiiPx,
                    rimWidthPx = rimWidthPx,
                    jewelTint = atmosphericEdge,
                    rimColor = resolvedRim,
                    rimPeak = rimPeak,
                    shoulderPeak = 0f,
                    rimMinGrazing = rimMinGrazing,
                    outerSealAlpha = outerSealAlpha,
                    night = night,
                )
                if (bevelBrush != null && rimBrush != null) {
                    cachedSkylightBrush = hwSkylightBrush
                    cachedBevelStrips = bevelStrips
                    cachedRimStrips = rimStrips
                    cachedBevelBrush = bevelBrush
                    cachedRimBrush = rimBrush
                    cachedFallbackOutline = null
                    cachedFallbackRimBrush = null
                    cachedFallbackStroke = null
                    return
                }
            }
        }

        // Defensive Canvas fallback if RuntimeShader creation fails on an unusual GPU driver.
        cachedBevelBrush = null
        cachedRimBrush = null
        cachedBevelStrips = null
        cachedRimStrips = null
        cachedSkylightBrush = null
        cachedFallbackOutline = shape.createOutline(scope.size, layoutDir, scope)
        val normal = Offset(1f / w, 1f / h)
        val lightAxis = normal * (2f / normal.getDistanceSquared())
        cachedFallbackRimBrush = Brush.linearGradient(
            0.00f to resolvedRim.copy(alpha = rimPeak.coerceIn(0f, 0.64f)),
            0.22f to resolvedRim.copy(alpha = (rimPeak * 0.28f).coerceIn(0f, 0.28f)),
            0.50f to resolvedRim.copy(alpha = (rimPeak * rimMinGrazing).coerceIn(0f, 0.08f)),
            0.82f to resolvedRim.copy(alpha = (rimPeak * 0.24f).coerceIn(0f, 0.22f)),
            1.00f to resolvedRim.copy(alpha = (rimPeak * 0.54f).coerceIn(0f, 0.40f)),
            start = Offset.Zero,
            end = lightAxis,
        )
        cachedFallbackStroke = Stroke(width = 2f * (rimWidthPx * 0.65f))
    }

    override fun ContentDrawScope.draw() {
        val w = size.width
        val h = size.height
        if (w < 1f || h < 1f) {
            drawContent()
            return
        }
        if (dirty || lastW != w || lastH != h || lastDensity != density || lastLayoutDirection != layoutDirection) {
            rebuildCache(this)
        }
        val bodyBrush = cachedBodyBrush
        if (bodyBrush != null) {
            val bodyOutline = cachedBodyOutline
            if (bodyOutline != null) {
                drawOutline(outline = bodyOutline, brush = bodyBrush)
            } else {
                drawRect(brush = bodyBrush)
            }
        }
        val bevelBrush = cachedBevelBrush
        val rimBrush = cachedRimBrush
        if (bevelBrush != null && rimBrush != null) {
            cachedSkylightBrush?.let { drawRect(brush = it) }
            drawPerimeterStrips(cachedBevelStrips, bevelBrush)
            drawContent()
            drawPerimeterStrips(cachedRimStrips, rimBrush)
            return
        }
        drawContent()
        val fallbackOutline = cachedFallbackOutline
        val fallbackRim = cachedFallbackRimBrush
        val fallbackStroke = cachedFallbackStroke
        if (fallbackOutline != null && fallbackRim != null && fallbackStroke != null) {
            drawOutline(outline = fallbackOutline, brush = fallbackRim, style = fallbackStroke)
        }
    }
}
