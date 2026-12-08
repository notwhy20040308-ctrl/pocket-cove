package com.lumi.agentpocket

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.PocketHazeDefaults.pocketHazeEffect
import dev.chrisbanes.haze.HazeState

/**
 * Single unified 3-level Liquid Glass grammar shared across Phone & Pad, Day & Night:
 * - [SURFACE]: scrolling cards, grouped sections, AI reading cards, idle pills (zero blur, fast 120Hz).
 * - [CHROME]: floating top bar, progress strip, composer, floating pills, Pad overlays/drawers
 *   (samples real in-window blur when available; automatically lifts to crisp frosted veil when not).
 * - [MODAL]: separate-window popups, overflow menus, bottom sheets, centered dialogs
 *   (paired with hardware window blur when available; guaranteed high-legibility frosted density so
 *   sharp text underneath can NEVER bleed through like a bare transparent water sheet).
 */
internal enum class UnifiedGlassLevel {
    SURFACE,
    CHROME,
    MODAL,
}

/**
 * Deterministic crystal optical preset for [unifiedGlassSurface] live-backdrop glass (P-2U4 / P-2U7):
 * - Regular `CHROME` (Top Bar / Bottom Composer): balanced crystal clarity (`blurDp=13.5`, `contrast=0.82`,
 *   `brightness=+0.055`, `saturation=1.32`, `dayCoreAlpha=0.115`) with crisp sculpted bezel refraction
 *   (`13dp` height, `21dp` amount) and `chromaticAberration=false` so wide bar typography stays razor-sharp.
 * - `overTextOverlay` `CHROME` (`FloatingJumpPill`, Slash Action Strip, Goal Strip, mid-stream overlays):
 *   floats directly over opaque body prose, combining wider optical frost dispersion (`15.5dp` blur,
 *   `contrast=0.76`, `brightness=+0.075`, `dayCoreAlpha=0.145`) with subtle jewel prism dispersion
 *   (`chromaticAberration=true`) so black text underneath cleanly dissolves while compact pills gleam.
 */
internal data class GlassChromeOpticalPreset(
    val blurDp: Float,
    val lensHeightDp: Float,
    val lensAmountDp: Float,
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
    val dayCoreAlpha: Float,
    val dayMaxVeilAlpha: Float,
    val dayCoreBackdropMix: Float,
    val nightTopAlpha: Float,
    val nightMidAlpha: Float,
    val nightBotAlpha: Float,
    val chromaticAberration: Boolean,
    val depthEffect: Boolean,
    val rimPeakAlpha: Float,
    val sheenAlpha: Float,
)

internal fun resolveGlassChromeOpticalPreset(
    level: UnifiedGlassLevel,
    night: Boolean,
    overTextOverlay: Boolean,
    uiConfig: UiRemoteConfig = UiRemoteConfig(),
): GlassChromeOpticalPreset {
    val base = when (level) {
        UnifiedGlassLevel.MODAL -> GlassChromeOpticalPreset(
            blurDp = 14f,
            lensHeightDp = 10f,
            lensAmountDp = 14f,
            brightness = if (night) 0.03f else 0.04f,
            contrast = if (night) 0.92f else 0.88f,
            saturation = if (night) 1.26f else 1.22f,
            dayCoreAlpha = 0.38f,
            dayMaxVeilAlpha = 0.48f,
            dayCoreBackdropMix = 0.32f,
            nightTopAlpha = 0.60f,
            nightMidAlpha = 0.50f,
            nightBotAlpha = 0.58f,
            chromaticAberration = false,
            depthEffect = false,
            rimPeakAlpha = if (night) 0.54f else 0.92f,
            sheenAlpha = if (night) 0.07f else 0.24f,
        )
        UnifiedGlassLevel.CHROME, UnifiedGlassLevel.SURFACE -> if (overTextOverlay) {
            GlassChromeOpticalPreset(
                blurDp = if (night) 15f else 15.5f,
                lensHeightDp = 12f,
                lensAmountDp = 20f,
                brightness = if (night) 0.015f else 0.075f,
                contrast = if (night) 0.84f else 0.76f,
                saturation = if (night) 1.34f else 1.30f,
                dayCoreAlpha = 0.145f,
                dayMaxVeilAlpha = 0.26f,
                dayCoreBackdropMix = 0.26f,
                nightTopAlpha = 0.36f,
                nightMidAlpha = 0.24f,
                nightBotAlpha = 0.32f,
                chromaticAberration = true,
                depthEffect = false,
                rimPeakAlpha = if (night) 0.68f else 0.98f,
                sheenAlpha = if (night) 0.095f else 0.26f,
            )
        } else {
            // Spatial-frequency separation polished for crisp sculpted Liquid Glass:
            // Preserves vivid refracted colors & bubbles behind bars (`contrast=0.82`, `saturation=1.32`,
            // `dayCoreAlpha=0.115`) while 13.5dp blur + gentle pre-blur lift dissolves 16sp dark strokes
            // without milky gray fog; keeps `chromaticAberration=false` & `depthEffect=false` on wide bars.
            GlassChromeOpticalPreset(
                blurDp = if (night) 13f else 13.5f,
                lensHeightDp = 13f,
                lensAmountDp = 21f,
                brightness = if (night) 0.015f else 0.055f,
                contrast = if (night) 0.88f else 0.82f,
                saturation = if (night) 1.34f else 1.32f,
                dayCoreAlpha = 0.115f,
                dayMaxVeilAlpha = 0.22f,
                dayCoreBackdropMix = 0.24f,
                nightTopAlpha = 0.34f,
                nightMidAlpha = 0.22f,
                nightBotAlpha = 0.30f,
                chromaticAberration = false,
                depthEffect = false,
                rimPeakAlpha = if (night) 0.66f else 0.98f,
                sheenAlpha = if (night) 0.095f else 0.26f,
            )
        }
    }
    if (level == UnifiedGlassLevel.MODAL) {
        return base.copy(
            blurDp = (base.blurDp * uiConfig.blurScale).coerceIn(4f, 24f),
            lensAmountDp = (base.lensAmountDp * uiConfig.refractionScale).coerceIn(0f, 32f),
            rimPeakAlpha = (uiConfig.rimPeakAlpha ?: base.rimPeakAlpha).coerceIn(0f, 1f),
            sheenAlpha = (uiConfig.sheenAlpha ?: base.sheenAlpha).coerceIn(0f, 1f),
        )
    }
    val resolvedBlur = when {
        night && uiConfig.nightBlurDp != null -> uiConfig.nightBlurDp.coerceIn(4f, 24f)
        !night && overTextOverlay && uiConfig.overlayBlurDp != null -> uiConfig.overlayBlurDp.coerceIn(4f, 24f)
        !night && uiConfig.dayBlurDp != null -> uiConfig.dayBlurDp.coerceIn(4f, 24f)
        else -> (base.blurDp * uiConfig.blurScale).coerceIn(4f, 24f)
    }
    val resolvedLensHeight = when {
        overTextOverlay && uiConfig.overlayLensHeightDp != null -> uiConfig.overlayLensHeightDp.coerceIn(2f, 28f)
        !night && uiConfig.dayLensHeightDp != null -> uiConfig.dayLensHeightDp.coerceIn(2f, 28f)
        else -> base.lensHeightDp
    }
    val resolvedLensAmount = when {
        !night && uiConfig.dayLensAmountDp != null -> uiConfig.dayLensAmountDp.coerceIn(0f, 32f)
        else -> (base.lensAmountDp * uiConfig.refractionScale).coerceIn(0f, 32f)
    }
    val resolvedBrightness = when {
        !night && overTextOverlay && uiConfig.overlayBrightness != null -> uiConfig.overlayBrightness.coerceIn(-0.20f, 0.30f)
        !night && uiConfig.dayBrightness != null -> uiConfig.dayBrightness.coerceIn(-0.20f, 0.30f)
        else -> base.brightness
    }
    val resolvedContrast = when {
        night && uiConfig.nightContrast != null -> uiConfig.nightContrast.coerceIn(0.50f, 1.40f)
        !night && overTextOverlay && uiConfig.overlayContrast != null -> uiConfig.overlayContrast.coerceIn(0.40f, 1.40f)
        !night && uiConfig.dayContrast != null -> uiConfig.dayContrast.coerceIn(0.40f, 1.40f)
        else -> base.contrast
    }
    val resolvedSaturation = when {
        night && uiConfig.nightSaturation != null -> uiConfig.nightSaturation.coerceIn(0.50f, 1.80f)
        !night && uiConfig.daySaturation != null -> uiConfig.daySaturation.coerceIn(0.50f, 1.80f)
        else -> base.saturation
    }
    val resolvedDayCore = when {
        overTextOverlay && uiConfig.overlayCoreAlpha != null -> uiConfig.overlayCoreAlpha.coerceIn(0.0f, 0.45f)
        uiConfig.dayCoreAlpha != null -> uiConfig.dayCoreAlpha.coerceIn(0.0f, 0.45f)
        else -> base.dayCoreAlpha
    }
    val resolvedDayMaxVeil = maxOf(base.dayMaxVeilAlpha, (resolvedDayCore + 0.08f).coerceAtMost(0.52f))
    val nightCoreOverride = uiConfig.nightCoreAlpha?.coerceIn(0.05f, 0.65f)
    val nightTop = if (nightCoreOverride != null) (nightCoreOverride + 0.10f).coerceIn(0.08f, 0.75f) else base.nightTopAlpha
    val nightMid = nightCoreOverride ?: base.nightMidAlpha
    val nightBot = if (nightCoreOverride != null) (nightCoreOverride + 0.06f).coerceIn(0.06f, 0.72f) else base.nightBotAlpha
    val resolvedChromaticAberration = uiConfig.chromaticAberration ?: base.chromaticAberration
    val resolvedDepthEffect = uiConfig.depthEffect ?: base.depthEffect
    val resolvedRimPeakAlpha = (uiConfig.rimPeakAlpha ?: base.rimPeakAlpha).coerceIn(0f, 1f)
    val resolvedSheenAlpha = (uiConfig.sheenAlpha ?: base.sheenAlpha).coerceIn(0f, 1f)
    return base.copy(
        blurDp = resolvedBlur,
        lensHeightDp = resolvedLensHeight,
        lensAmountDp = resolvedLensAmount,
        brightness = resolvedBrightness,
        contrast = resolvedContrast,
        saturation = resolvedSaturation,
        dayCoreAlpha = resolvedDayCore,
        dayMaxVeilAlpha = resolvedDayMaxVeil,
        nightTopAlpha = nightTop,
        nightMidAlpha = nightMid,
        nightBotAlpha = nightBot,
        chromaticAberration = resolvedChromaticAberration,
        depthEffect = resolvedDepthEffect,
        rimPeakAlpha = resolvedRimPeakAlpha,
        sheenAlpha = resolvedSheenAlpha,
    )
}

internal fun Modifier.exteriorDropShadow(
    shape: Shape,
    blurDp: Dp,
    offsetYDp: Dp,
    color: Color,
): Modifier {
    if (blurDp <= 0.dp || color.alpha <= 0.005f) return this
    return this.drawWithCache {
        val shadowOutline = shape.createOutline(size, layoutDirection, this)
        val clipOutPath = Path().apply { addOutline(shadowOutline) }
        val blurPx = blurDp.toPx().coerceAtLeast(1f)
        val offsetYPx = offsetYDp.toPx()
        val shadowArgb = color.toArgb()
        val shadowPaint = Paint().apply {
            asFrameworkPaint().apply {
                isAntiAlias = true
                this.color = android.graphics.Color.TRANSPARENT
                setShadowLayer(blurPx, 0f, offsetYPx, shadowArgb)
            }
        }
        onDrawBehind {
            // Clip OUT the card interior so translucent glass stays 100% pure with zero inner shadow ring.
            clipPath(clipOutPath, clipOp = ClipOp.Difference) {
                drawIntoCanvas { canvas ->
                    canvas.drawPath(clipOutPath, shadowPaint)
                }
            }
        }
    }
}

@Composable
internal fun Modifier.unifiedGlassSurface(
    level: UnifiedGlassLevel,
    shape: Shape,
    night: Boolean,
    palette: String = LocalThemePalette.current,
    accent: Color = Color.Unspecified,
    emphasized: Boolean = false,
    hasWindowBlurBehind: Boolean = false,
    fallbackCornerDp: Dp = 20.dp,
    restingRootPositionOverride: (() -> Offset?)? = null,
    overTextOverlay: Boolean = false,
): Modifier {
    if (!isGlassRenderingEnabled()) return this
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val fastShape = remember(shape, fallbackCornerDp) {
        resolveFastGlassShape(shape = shape, fallbackCornerDp = fallbackCornerDp)
    }
    val recipe = remember(night, palette) {
        GlassMaterialSource.resolve(night = night, palette = palette)
    }
    val hasAccent = emphasized && accent != Color.Unspecified && accent.alpha > 0.01f

    // Single unified real-time blur pipeline powered by Haze 1.7.2 across BOTH Android 12 (API 31)
    // and Android 13-16 on the exact same VSync frame (zero GlassRendererV2 / DownsampledBackdrop split).
    val wantsLiveBackdrop = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val activeHazeState: HazeState? = if (wantsLiveBackdrop) LocalPocketHazeState.current else null
    val hasLiveFrost = activeHazeState != null
    val hasAnyBlur = hasLiveFrost || (level == UnifiedGlassLevel.MODAL && hasWindowBlurBehind)
    val uiConfig = LocalUiConfig.current
    val opticalPreset = remember(level, night, overTextOverlay, uiConfig) {
        resolveGlassChromeOpticalPreset(
            level = level,
            night = night,
            overTextOverlay = overTextOverlay,
            uiConfig = uiConfig,
        )
    }

    // Sculpted Crystal Glass optical hierarchy (120Hz-safe, zero reading-glasses warp, zero opaque color cards):
    // - SURFACE: translucent cut-crystal glass cards with Beer-Lambert curved edge meniscus + 45°/225° specular rim (zero blur cost).
    // - CHROME: crystal refraction bars (over Layer-B edge dissolve) or over-text dispersion pills (`overTextOverlay = true`).
    // - MODAL: elevated satin-crystal frost for sheets, overflow menus, and dialogs.
    val (topA, midA, botA) = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) {
            Triple(0.38f, 0.22f, 0.30f)
        } else {
            Triple(0.46f, 0.28f, 0.38f)
        }
        UnifiedGlassLevel.CHROME -> when {
            hasLiveFrost && night -> Triple(opticalPreset.nightTopAlpha, opticalPreset.nightMidAlpha, opticalPreset.nightBotAlpha)
            hasLiveFrost && !night -> if (overTextOverlay) Triple(0.28f, 0.20f, 0.26f) else Triple(0.22f, 0.15f, 0.20f)
            // No live in-window blur available (e.g. Smooth-First / outside BackdropHost):
            // high-density crystal veil prevents sharp underlying text from bleeding through.
            night -> Triple(0.95f, 0.92f, 0.95f)
            else -> Triple(0.96f, 0.94f, 0.96f)
        }
        UnifiedGlassLevel.MODAL -> when {
            hasLiveFrost && night -> Triple(opticalPreset.nightTopAlpha, opticalPreset.nightMidAlpha, opticalPreset.nightBotAlpha)
            hasLiveFrost && !night -> Triple(0.54f, 0.44f, 0.52f)
            // Separate-window dialogs/sheets/popups without in-window GPU blur: NEVER trust OEM
            // FLAG_BLUR_BEHIND (HarmonyOS/HyperOS often ignores it while reporting enabled) — lock
            // to opaque porcelain/obsidian crystal so underlying text NEVER bleeds through (P-2NU).
            night -> Triple(1.00f, 0.99f, 1.00f)
            else -> Triple(1.00f, 0.99f, 1.00f)
        }
    }

    // Keep SURFACE cards pure crystalline glass (whisper tint only) so they never turn into cheap pastel stickers.
    val accentMixTop = when {
        !hasAccent -> 0f
        level == UnifiedGlassLevel.SURFACE -> if (night) 0.07f else 0.03f
        else -> if (night) 0.14f else 0.06f
    }
    val accentMixMid = accentMixTop * 0.80f
    val topBase = if (accentMixTop > 0f) lerp(recipe.bodyTop, accent, accentMixTop) else recipe.bodyTop
    val midBase = if (accentMixMid > 0f) lerp(recipe.bodyMid, accent, accentMixMid) else recipe.bodyMid
    val botBase = if (accentMixTop > 0f) lerp(recipe.bodyBottom, accent, accentMixTop) else recipe.bodyBottom

    val sheenAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> (uiConfig.sheenAlpha ?: if (night) 0.045f else 0.46f).coerceIn(0f, 1f)
        UnifiedGlassLevel.CHROME -> if (!night && !hasLiveFrost && uiConfig.sheenAlpha == null) 0.56f else opticalPreset.sheenAlpha
        UnifiedGlassLevel.MODAL -> if (!night && !hasLiveFrost && uiConfig.sheenAlpha == null) 0.50f else opticalPreset.sheenAlpha
    }
    val rimColor = if (hasAccent) lerp(recipe.rimColor, accent, if (level == UnifiedGlassLevel.SURFACE) 0.26f else 0.32f) else recipe.rimColor
    val nightCrystalRim = remember(rimColor, night) {
        if (night) lerp(rimColor, Color(0xFFE6F3FF), 0.38f) else rimColor
    }
    val rimPeakAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> (uiConfig.rimPeakAlpha ?: if (night) 0.50f else 0.96f).coerceIn(0f, 1f)
        UnifiedGlassLevel.CHROME, UnifiedGlassLevel.MODAL -> opticalPreset.rimPeakAlpha
    }
    val rimTailAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) 0.08f else 0.20f
        UnifiedGlassLevel.CHROME -> if (night) 0.10f else 0.22f
        UnifiedGlassLevel.MODAL -> if (night) 0.09f else 0.22f
    }
    val rimWidthDp = when (level) {
        UnifiedGlassLevel.SURFACE -> 0.95.dp
        UnifiedGlassLevel.CHROME -> 0.92.dp
        UnifiedGlassLevel.MODAL -> 0.88.dp
    }

    // Path A: Android 13+ 120Hz Crystal Kyant Liquid Glass
    // - Compact 8-10dp blur cuts GPU kernel area by ~6x vs 20dp (restores 120fps even with IME open).
    // - Bezel-only lens (depthEffect=false) keeps bar interior flat & crisp (zero reading-glasses distortion)
    //   while preserving real curved optical refraction around the outer rim.
    // - `.clip(fastShape)` follows `.drawBackdrop(...)` so the soft outer shadow lifts the pill cleanly.
    // Unified synchronous Haze 1.7.3 blur + sculpted crystal finish across BOTH Phone & Android 12 Tablet.
    val perfProfile = LocalPocketPerformanceProfile.current
    val isFloating = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val useSharedDayCrystalOverlay = activeHazeState != null && !night
    val useCurvedNightOverlay = night && isFloating && !useSharedDayCrystalOverlay
    val surfaceMeniscusTint = if (hasAccent) accent else recipe.accent
    val hazeStyle = if (activeHazeState != null) {
        val blurDp = if (level == UnifiedGlassLevel.MODAL) {
            PocketHazeDefaults.MODAL_BLUR_RADIUS_DP.dp
        } else {
            (opticalPreset.blurDp.takeIf { it > 1f } ?: perfProfile.backdropCapture.blurRadiusDp).dp
        }
        val hazeTint = if (night) {
            midBase.copy(alpha = midA.coerceIn(0.18f, 0.56f))
        } else {
            lerp(Color.White, recipe.backdropBaseMid, opticalPreset.dayCoreBackdropMix)
                .copy(alpha = (opticalPreset.dayCoreAlpha * 0.72f).coerceIn(0.10f, 0.34f))
        }
        remember(night, midBase, midA, blurDp, hazeTint) {
            PocketHazeDefaults.resolveStyle(
                night = night,
                backgroundColor = if (night) recipe.backdropBaseMid else Color.White,
                tintColor = hazeTint,
                blurRadiusDp = blurDp,
            )
        }
    } else null

    val baseSurface = this
        .then(
            if (isFloating) {
                val shadowBlurDp = if (level == UnifiedGlassLevel.MODAL) 18.dp else 10.dp
                val shadowOffsetYDp = if (level == UnifiedGlassLevel.MODAL) 6.dp else 3.dp
                val shadowColor = if (night) Color.Black.copy(alpha = 0.45f) else Color(0xFF0A192F).copy(alpha = 0.12f)
                Modifier.exteriorDropShadow(
                    shape = fastShape,
                    blurDp = shadowBlurDp,
                    offsetYDp = shadowOffsetYDp,
                    color = shadowColor,
                )
            } else {
                Modifier
            },
        )
        .clip(fastShape)
        .then(
            if (activeHazeState != null && hazeStyle != null) {
                Modifier.pocketHazeEffect(state = activeHazeState, style = hazeStyle)
            } else {
                Modifier
            },
        )
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val bodyBrush = if (!useSharedDayCrystalOverlay && activeHazeState == null) {
                Brush.verticalGradient(
                    0.00f to topBase.copy(alpha = topA),
                    0.46f to midBase.copy(alpha = midA),
                    1.00f to botBase.copy(alpha = botA),
                )
            } else null
            val drawFloatingDayFallbackChrome = isFloating && !night && !useSharedDayCrystalOverlay
            val drawBaseRim = !useSharedDayCrystalOverlay && !useCurvedNightOverlay
            val sheenBrush = if (drawFloatingDayFallbackChrome) {
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = sheenAlpha * 0.88f),
                    0.18f to Color.White.copy(alpha = sheenAlpha * 0.20f),
                    0.44f to Color.Transparent,
                    0.84f to Color.Transparent,
                    1.00f to rimColor.copy(alpha = 0.16f),
                )
            } else null
            val lightAxis = if (drawBaseRim || drawFloatingDayFallbackChrome) {
                val normal = Offset(1f / w, 1f / h)
                normal * (2f / normal.getDistanceSquared())
            } else {
                Offset.Zero
            }
            val diagonalSkylight = if (drawFloatingDayFallbackChrome && activeHazeState == null) {
                Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.32f),
                    0.26f to Color.White.copy(alpha = 0.07f),
                    0.56f to Color.Transparent,
                    1.00f to surfaceMeniscusTint.copy(alpha = 0.05f),
                    start = Offset.Zero,
                    end = lightAxis,
                )
            } else null
            val outerEdgeColor = Color(0xFF0A244D).copy(alpha = 0.075f)
            val outerEdgeStroke = if (drawFloatingDayFallbackChrome) Stroke(width = 0.65.dp.toPx()) else null
            val rimBrush = if (drawBaseRim) {
                if (night) {
                    Brush.linearGradient(
                        0.00f to rimColor.copy(alpha = rimPeakAlpha),
                        0.18f to rimColor.copy(alpha = rimPeakAlpha * 0.56f),
                        0.48f to Color.White.copy(alpha = rimTailAlpha),
                        0.78f to rimColor.copy(alpha = rimPeakAlpha * 0.44f),
                        1.00f to rimColor.copy(alpha = rimPeakAlpha * 0.82f),
                        start = Offset.Zero,
                        end = lightAxis,
                    )
                } else {
                    Brush.linearGradient(
                        0.00f to Color.White.copy(alpha = rimPeakAlpha),
                        0.18f to Color.White.copy(alpha = rimPeakAlpha * 0.86f),
                        0.48f to rimColor.copy(alpha = rimTailAlpha),
                        0.76f to Color.White.copy(alpha = rimPeakAlpha * 0.54f),
                        1.00f to Color.White.copy(alpha = rimPeakAlpha * 0.92f),
                        start = Offset.Zero,
                        end = lightAxis,
                    )
                }
            } else null
            val rimStroke = if (drawBaseRim) Stroke(width = (rimWidthDp * 1.45f).toPx()) else null

            onDrawWithContent {
                if (bodyBrush != null) {
                    drawOutline(outline = outline, brush = bodyBrush)
                }
                if (diagonalSkylight != null) {
                    drawOutline(outline = outline, brush = diagonalSkylight)
                }
                if (sheenBrush != null) {
                    drawOutline(outline = outline, brush = sheenBrush)
                }
                drawContent()
                if (rimBrush != null && rimStroke != null) {
                    drawOutline(outline = outline, brush = rimBrush, style = rimStroke)
                }
                if (outerEdgeStroke != null) {
                    drawOutline(outline = outline, color = outerEdgeColor, style = outerEdgeStroke)
                }
            }
        }
    return when {
        useSharedDayCrystalOverlay -> {
            baseSurface.applySharedDayCrystalFinish(
                level = level,
                shape = fastShape,
                backdropBaseMid = recipe.backdropBaseMid,
                meniscusTint = surfaceMeniscusTint,
                emphasized = emphasized,
                veilLiftDelta = 0f,
                isTablet = isTablet,
                opticalPreset = opticalPreset,
            )
        }
        useCurvedNightOverlay -> {
            val nightBevelDp = if (level == UnifiedGlassLevel.MODAL) 4.8.dp else 4.0.dp
            val effectiveNightRimPeak = if (uiConfig.rimPeakAlpha != null) {
                opticalPreset.rimPeakAlpha
            } else {
                (rimPeakAlpha * 0.85f).coerceIn(0.32f, 0.62f)
            }
            baseSurface.nightCurvedGlassSurface(
                shape = fastShape,
                topBase = topBase,
                midBase = midBase,
                botBase = botBase,
                topAlpha = topA,
                midAlpha = midA,
                botAlpha = botA,
                rimColor = rimColor,
                bevel = nightBevelDp,
                sheenAlpha = opticalPreset.sheenAlpha,
                rimPeakAlpha = effectiveNightRimPeak,
                drawBody = activeHazeState == null,
            )
        }
        else -> baseSurface
    }
}

private fun Modifier.applySharedDayCrystalFinish(
    level: UnifiedGlassLevel,
    shape: Shape,
    backdropBaseMid: Color,
    meniscusTint: Color,
    emphasized: Boolean,
    veilLiftDelta: Float,
    isTablet: Boolean = false,
    opticalPreset: GlassChromeOpticalPreset = resolveGlassChromeOpticalPreset(level = level, night = false, overTextOverlay = false),
): Modifier {
    val maxVeil = (opticalPreset.dayMaxVeilAlpha + veilLiftDelta).coerceAtMost(0.56f)
    val bevelDp = when {
        isTablet && level == UnifiedGlassLevel.MODAL -> 7.4.dp
        isTablet -> 5.8.dp
        level == UnifiedGlassLevel.MODAL -> 4.6.dp
        else -> 4.0.dp
    }
    val harmonizedCrystal = lerp(Color.White, backdropBaseMid, opticalPreset.dayCoreBackdropMix)
    val liveSurfaceCore = harmonizedCrystal.copy(
        alpha = (opticalPreset.dayCoreAlpha + veilLiftDelta).coerceAtMost(maxVeil),
    )
    return this.dayGlassSurface(
        shape = shape,
        tint = meniscusTint,
        active = emphasized,
        surfaceCore = liveSurfaceCore,
        bevel = bevelDp,
        maxLiveVeilAlpha = maxVeil,
        rimPeakAlpha = opticalPreset.rimPeakAlpha,
        sheenAlpha = opticalPreset.sheenAlpha,
    )
}
