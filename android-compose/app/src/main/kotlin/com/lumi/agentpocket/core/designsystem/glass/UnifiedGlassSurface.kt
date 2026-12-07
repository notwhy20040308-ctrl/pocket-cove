package com.lumi.agentpocket

import android.os.Build
import com.lumi.agentpocket.core.designsystem.glass.v2.LocalGlassRendererV2
import com.lumi.agentpocket.core.designsystem.glass.v2.unifiedGlassSurfaceV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import kotlin.math.abs
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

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
 * Deterministic crystal optical preset for [unifiedGlassSurface] live-backdrop glass (P-2U4):
 * - Regular `CHROME` (Top Bar / Bottom Composer): sits over Layer-B progressive chrome dissolve,
 *   allowing crystal-clear contrast (`0.96f`), calm non-glare brightness (`0.02f`), natural
 *   saturation (`1.22f`), thin milky veil (`0.095f`), and richer curved bezel lens refraction (`19dp`).
 * - `overTextOverlay` `CHROME` (`FloatingJumpPill`, compact mid-stream pills): floats directly over
 *   opaque body text where Layer B cannot be masked, so it applies wider optical frost dispersion
 *   (`16dp` blur) + pre-blur contrast compression (`0.66f`, brightness `+0.09f`) to dissolve dark
 *   ink strokes into smooth luminous silk without turning opaque.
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
        )
        UnifiedGlassLevel.CHROME, UnifiedGlassLevel.SURFACE -> if (overTextOverlay) {
            GlassChromeOpticalPreset(
                blurDp = 16f,
                lensHeightDp = 12f,
                lensAmountDp = 20f,
                brightness = if (night) 0.02f else 0.09f,
                contrast = if (night) 0.78f else 0.66f,
                saturation = if (night) 1.26f else 1.24f,
                dayCoreAlpha = 0.17f,
                dayMaxVeilAlpha = 0.25f,
                dayCoreBackdropMix = 0.30f,
                nightTopAlpha = 0.38f,
                nightMidAlpha = 0.26f,
                nightBotAlpha = 0.34f,
            )
        } else {
            // Real-device A/B proven spatial-frequency separation (P-2U7):
            // Keep Layer B at 100% behind floating bars so card boundaries, bubbles, and aurora refract
            // richly through the curved glass lens, while 15dp blur + pre-blur dark-ink contrast compression
            // (0.68f, brightness +0.08f) dissolves 16sp black character strokes into clean luminous silk.
            GlassChromeOpticalPreset(
                blurDp = if (night) 14f else 15f,
                lensHeightDp = 12f,
                lensAmountDp = 19f,
                brightness = if (night) 0.01f else 0.08f,
                contrast = if (night) 0.80f else 0.68f,
                saturation = if (night) 1.26f else 1.24f,
                dayCoreAlpha = 0.15f,
                dayMaxVeilAlpha = 0.24f,
                dayCoreBackdropMix = 0.30f,
                nightTopAlpha = 0.36f,
                nightMidAlpha = 0.24f,
                nightBotAlpha = 0.32f,
            )
        }
    }
    if (level == UnifiedGlassLevel.MODAL) {
        return base.copy(
            blurDp = (base.blurDp * uiConfig.blurScale).coerceIn(4f, 24f),
            lensAmountDp = (base.lensAmountDp * uiConfig.refractionScale).coerceIn(0f, 32f),
        )
    }
    val resolvedBlur = when {
        night && uiConfig.nightBlurDp != null -> uiConfig.nightBlurDp
        !night && overTextOverlay && uiConfig.overlayBlurDp != null -> uiConfig.overlayBlurDp
        !night && uiConfig.dayBlurDp != null -> uiConfig.dayBlurDp
        else -> (base.blurDp * uiConfig.blurScale).coerceIn(4f, 24f)
    }
    val resolvedLensAmount = when {
        !night && uiConfig.dayLensAmountDp != null -> uiConfig.dayLensAmountDp
        else -> (base.lensAmountDp * uiConfig.refractionScale).coerceIn(0f, 32f)
    }
    val resolvedBrightness = when {
        !night && overTextOverlay && uiConfig.overlayBrightness != null -> uiConfig.overlayBrightness
        !night && uiConfig.dayBrightness != null -> uiConfig.dayBrightness
        else -> base.brightness
    }
    val resolvedContrast = when {
        night && uiConfig.nightContrast != null -> uiConfig.nightContrast
        !night && overTextOverlay && uiConfig.overlayContrast != null -> uiConfig.overlayContrast
        !night && uiConfig.dayContrast != null -> uiConfig.dayContrast
        else -> base.contrast
    }
    val resolvedSaturation = when {
        night && uiConfig.nightSaturation != null -> uiConfig.nightSaturation
        !night && uiConfig.daySaturation != null -> uiConfig.daySaturation
        else -> base.saturation
    }
    val resolvedDayCore = when {
        overTextOverlay && uiConfig.overlayCoreAlpha != null -> uiConfig.overlayCoreAlpha
        uiConfig.dayCoreAlpha != null -> uiConfig.dayCoreAlpha
        else -> base.dayCoreAlpha
    }
    val resolvedDayMaxVeil = maxOf(base.dayMaxVeilAlpha, (resolvedDayCore + 0.08f).coerceAtMost(0.52f))
    val nightCoreOverride = uiConfig.nightCoreAlpha
    val nightTop = if (nightCoreOverride != null) (nightCoreOverride + 0.10f).coerceIn(0.08f, 0.75f) else base.nightTopAlpha
    val nightMid = nightCoreOverride ?: base.nightMidAlpha
    val nightBot = if (nightCoreOverride != null) (nightCoreOverride + 0.06f).coerceIn(0.06f, 0.72f) else base.nightBotAlpha
    return base.copy(
        blurDp = resolvedBlur,
        lensAmountDp = resolvedLensAmount,
        brightness = resolvedBrightness,
        contrast = resolvedContrast,
        saturation = resolvedSaturation,
        dayCoreAlpha = resolvedDayCore,
        dayMaxVeilAlpha = resolvedDayMaxVeil,
        nightTopAlpha = nightTop,
        nightMidAlpha = nightMid,
        nightBotAlpha = nightBot,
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

private class UnifiedGlassOffsetHolder {
    var rootPosition: Offset by mutableStateOf(Offset.Unspecified)
    var lastCoords: LayoutCoordinates? = null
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

    // Determine whether an in-window real-time blur backdrop is actually available for CHROME & MODAL surfaces.
    val wantsLiveBackdrop = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val liveKyantBackdrop: Backdrop? = if (
        wantsLiveBackdrop &&
        canCaptureGlassBackdrop() &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    ) {
        LocalContentBackdrop.current ?: LocalBgBackdrop.current
    } else {
        null
    }
    val rendererV2 = if (
        wantsLiveBackdrop &&
        liveKyantBackdrop == null
    ) {
        LocalGlassRendererV2.current?.takeIf { !it.engineDegraded }
    } else {
        null
    }

    val downsampledBackdrop: DownsampledBackdropState? = if (
        wantsLiveBackdrop &&
        liveKyantBackdrop == null &&
        rendererV2 == null &&
        canCaptureDownsampledBackdrop()
    ) {
        LocalDownsampledBackdrop.current
    } else {
        null
    }

    val hasKyantLive = liveKyantBackdrop != null
    val hasLiveFrost = hasKyantLive || downsampledBackdrop != null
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
        UnifiedGlassLevel.SURFACE -> if (night) 0.045f else 0.46f
        UnifiedGlassLevel.CHROME -> if (night) 0.08f else 0.56f
        UnifiedGlassLevel.MODAL -> if (night) 0.06f else 0.50f
    }
    val rimColor = if (hasAccent) lerp(recipe.rimColor, accent, if (level == UnifiedGlassLevel.SURFACE) 0.26f else 0.32f) else recipe.rimColor
    val rimPeakAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) 0.50f else 0.96f
        UnifiedGlassLevel.CHROME -> if (night) 0.60f else 0.96f
        UnifiedGlassLevel.MODAL -> if (night) 0.52f else 0.92f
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
    if (liveKyantBackdrop != null) {
        val dayMeniscus = !night
        val blurDp = opticalPreset.blurDp.dp
        val lensHeightDp = opticalPreset.lensHeightDp.dp
        val lensAmountDp = opticalPreset.lensAmountDp.dp
        val bodyBrush = remember(topBase, midBase, botBase, topA, midA, botA) {
            Brush.verticalGradient(
                0.00f to topBase.copy(alpha = topA),
                0.48f to midBase.copy(alpha = midA),
                1.00f to botBase.copy(alpha = botA),
            )
        }
        val sheenBrush = remember(sheenAlpha, rimColor, night) {
            Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = sheenAlpha),
                0.16f to Color.White.copy(alpha = sheenAlpha * 0.24f),
                0.44f to Color.Transparent,
                0.86f to Color.Transparent,
                1.00f to rimColor.copy(alpha = if (night) 0.09f else 0.22f),
            )
        }
        val shadowSpec = remember(level, night) {
            val radius = if (level == UnifiedGlassLevel.MODAL) 20.dp else 12.dp
            val offsetY = if (level == UnifiedGlassLevel.MODAL) 7.dp else 4.dp
            Shadow(
                radius = radius,
                offset = DpOffset(0.dp, offsetY),
                color = if (night) Color.Black.copy(alpha = 0.50f) else Color(0xFF0A192F).copy(alpha = 0.13f),
            )
        }
        val innerShadowSpec = remember(night) {
            InnerShadow(
                radius = 2.5.dp,
                offset = DpOffset(0.dp, 0.75.dp),
                color = Color.White.copy(alpha = if (night) 0.11f else 0.28f),
            )
        }
        val highlightSpec = remember(rimColor, rimWidthDp, rimPeakAlpha, night) {
            Highlight(
                width = rimWidthDp,
                blurRadius = 0.40.dp,
                alpha = rimPeakAlpha,
                style = HighlightStyle.Default(
                    color = if (night) rimColor else Color.White,
                    blendMode = if (night) BlendMode.SrcOver else BlendMode.Plus,
                    angle = 45f,
                    falloff = 1.20f,
                ),
            )
        }
        val baseBackdrop = this
            .drawBackdrop(
                backdrop = liveKyantBackdrop,
                shape = { fastShape },
                effects = {
                    colorControls(
                        brightness = opticalPreset.brightness,
                        contrast = opticalPreset.contrast,
                        saturation = opticalPreset.saturation,
                    )
                    blur(blurDp.toPx())
                    val safeRefractHeight = minOf(lensHeightDp.toPx(), size.minDimension * 0.38f).coerceAtLeast(1f)
                    lens(
                        refractionHeight = safeRefractHeight,
                        refractionAmount = lensAmountDp.toPx(),
                        depthEffect = false,
                        chromaticAberration = false,
                    )
                },
                highlight = { if (dayMeniscus) null else highlightSpec },
                shadow = { shadowSpec },
                innerShadow = { if (dayMeniscus) null else innerShadowSpec },
                onDrawSurface = {
                    if (dayMeniscus) return@drawBackdrop
                    drawRect(bodyBrush)
                    drawRect(sheenBrush)
                },
            )
            .clip(fastShape)
        return if (dayMeniscus) {
            baseBackdrop.applySharedDayCrystalFinish(
                level = level,
                shape = fastShape,
                backdropBaseMid = recipe.backdropBaseMid,
                meniscusTint = if (hasAccent) accent else recipe.accent,
                emphasized = emphasized,
                veilLiftDelta = 0f,
                isTablet = isTablet,
                opticalPreset = opticalPreset,
            )
        } else {
            baseBackdrop
        }
    }

    if (rendererV2 != null) {
        return this.unifiedGlassSurfaceV2(
            state = rendererV2,
            level = level,
            shape = shape,
            night = night,
            palette = palette,
            accent = if (hasAccent) accent else Color.Unspecified,
            emphasized = emphasized,
            fallbackCornerDp = fallbackCornerDp,
            restingRootPositionOverride = restingRootPositionOverride,
            overTextOverlay = overTextOverlay,
        )
    }

    // Path B: Unified real-pixel hardware-blurred floating chrome (API 31-32 Pad/Phone) sharing
    // the exact same Day `dayGlassSurface` / Night `nightCurvedGlassSurface` finish as Path A,
    // while keeping scrolling SURFACE cards lightweight (translucent fill + 1dp hairline rim,
    // zero ClipOp.Difference drop shadow and zero 4-band night overdraw).
    val offsetHolder = if (downsampledBackdrop != null) remember { UnifiedGlassOffsetHolder() } else null
    val isFloating = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val useSharedDayCrystalOverlay = downsampledBackdrop != null && !night
    val useCurvedNightOverlay = night && isFloating && !useSharedDayCrystalOverlay
    val surfaceMeniscusTint = if (hasAccent) accent else recipe.accent
    val basePathB = this
        .then(
            if (isFloating) {
                val shadowBlurDp = if (level == UnifiedGlassLevel.MODAL) 20.dp else 12.dp
                val shadowOffsetYDp = if (level == UnifiedGlassLevel.MODAL) 7.dp else 4.dp
                val shadowColor = if (night) Color.Black.copy(alpha = 0.50f) else Color(0xFF0A192F).copy(alpha = 0.13f)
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
        .then(
            if (offsetHolder != null) {
                val trackCoords: (LayoutCoordinates) -> Unit = { coords ->
                    offsetHolder.lastCoords = coords
                    val pos = coords.positionInRoot()
                    val prev = offsetHolder.rootPosition
                    if (prev == Offset.Unspecified || abs(pos.x - prev.x) > 0.5f || abs(pos.y - prev.y) > 0.5f) {
                        offsetHolder.rootPosition = pos
                    }
                }
                if (level == UnifiedGlassLevel.MODAL) {
                    Modifier.onGloballyPositioned(trackCoords)
                } else {
                    // Fixed CHROME bars use onPlaced to avoid per-frame global position walks during 120Hz scroll.
                    Modifier.onPlaced(trackCoords)
                }
            } else {
                Modifier
            },
        )
        .clip(fastShape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val bodyBrush = if (!useSharedDayCrystalOverlay) {
                Brush.verticalGradient(
                    0.00f to topBase.copy(alpha = topA),
                    0.46f to midBase.copy(alpha = midA),
                    1.00f to botBase.copy(alpha = botA),
                )
            } else null
            val frameZeroBodyBrush = if (downsampledBackdrop != null) {
                val f0 = if (level == UnifiedGlassLevel.MODAL) 0.94f else 0.90f
                Brush.verticalGradient(
                    0.00f to topBase.copy(alpha = f0),
                    0.50f to midBase.copy(alpha = f0 - 0.02f),
                    1.00f to botBase.copy(alpha = f0),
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
            // Aspect-ratio-corrected 45° / 225° dual-arc Fresnel hairline rim (skipped when curved night overlay owns rim).
            val lightAxis = if (drawBaseRim || drawFloatingDayFallbackChrome) {
                val normal = Offset(1f / w, 1f / h)
                normal * (2f / normal.getDistanceSquared())
            } else {
                Offset.Zero
            }
            val diagonalSkylight = if (drawFloatingDayFallbackChrome && downsampledBackdrop == null) {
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
                val overridePos = restingRootPositionOverride?.invoke()
                val liveCoordPos = offsetHolder?.lastCoords?.takeIf { it.isAttached }?.positionInRoot()
                val statePos = offsetHolder?.rootPosition ?: Offset.Unspecified
                val surfacePos = overridePos
                    ?: liveCoordPos
                    ?: statePos
                val capturePos = downsampledBackdrop?.lastCoords?.takeIf { it.isAttached }?.positionInRoot()
                    ?: downsampledBackdrop?.rootPosition
                    ?: Offset.Zero
                // Reading frameRevision + hasRecordedFrame + statePos in draw scope guarantees immediate redraw
                // as soon as frame 1 finishes baking or slide animations move (zero recomposition).
                val recorded = downsampledBackdrop != null &&
                    downsampledBackdrop.frameRevision > 0 &&
                    downsampledBackdrop.hasRecordedFrame &&
                    surfacePos != Offset.Unspecified
                val rel = if (recorded) {
                    DownsampledBackdropMath.resolveRelativeOffset(
                        captureRootPosition = capturePos,
                        surfaceRootPosition = surfacePos,
                    )
                } else {
                    Offset.Zero
                }
                val capturedBackdrop = downsampledBackdrop
                val overlapsCapture = recorded &&
                    capturedBackdrop != null &&
                    capturedBackdrop.sourceWidthPx > 0 &&
                    capturedBackdrop.sourceHeightPx > 0 &&
                    rel.x < capturedBackdrop.sourceWidthPx.toFloat() - 1f &&
                    rel.x + size.width > 1f &&
                    rel.y < capturedBackdrop.sourceHeightPx.toFloat() - 1f &&
                    rel.y + size.height > 1f
                if (overlapsCapture && capturedBackdrop != null) {
                    val invSx = 1f / capturedBackdrop.scaleX.coerceAtLeast(0.05f)
                    val invSy = 1f / capturedBackdrop.scaleY.coerceAtLeast(0.05f)
                    translate(left = -rel.x, top = -rel.y) {
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero) {
                            drawLayer(capturedBackdrop.bakedLayer)
                        }
                    }
                }
                if (useSharedDayCrystalOverlay) {
                    // Day live-blurred bars hand all glaze, Beer-Lambert meniscus, and specular glint
                    // to the exact same `applySharedDayCrystalFinish` chain used by Phone Path A.
                    if (!overlapsCapture && frameZeroBodyBrush != null) {
                        drawOutline(outline = outline, brush = frameZeroBodyBrush)
                    }
                    drawContent()
                } else {
                    val activeBodyBrush = if (!overlapsCapture && frameZeroBodyBrush != null) {
                        frameZeroBodyBrush
                    } else {
                        bodyBrush!!
                    }
                    drawOutline(outline = outline, brush = activeBodyBrush)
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
        }
    return when {
        useSharedDayCrystalOverlay -> {
            // +0.02f harmonized veil matches Phone's calm colorControls(brightness=+0.02) lift
            // without adding a second RenderEffect pass on API 31 Adreno 650.
            basePathB.applySharedDayCrystalFinish(
                level = level,
                shape = fastShape,
                backdropBaseMid = recipe.backdropBaseMid,
                meniscusTint = surfaceMeniscusTint,
                emphasized = emphasized,
                veilLiftDelta = 0.02f,
                isTablet = isTablet,
                opticalPreset = opticalPreset,
            )
        }
        useCurvedNightOverlay -> {
            val nightBevelDp = when {
                isTablet && level == UnifiedGlassLevel.MODAL -> 7.4.dp
                isTablet -> 5.8.dp
                level == UnifiedGlassLevel.MODAL -> 4.6.dp
                else -> 4.0.dp
            }
            basePathB.nightCurvedGlassSurface(
                shape = fastShape,
                topBase = topBase,
                midBase = midBase,
                botBase = botBase,
                topAlpha = topA,
                midAlpha = midA,
                botAlpha = botA,
                rimColor = rimColor,
                bevel = nightBevelDp,
                sheenAlpha = sheenAlpha,
                rimPeakAlpha = (rimPeakAlpha * 0.88f).coerceIn(0.32f, 0.54f),
                drawBody = false,
            )
        }
        else -> basePathB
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
    )
}
