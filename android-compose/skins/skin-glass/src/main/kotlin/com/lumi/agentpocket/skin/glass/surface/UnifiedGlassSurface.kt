package com.lumi.agentpocket.skin.glass.surface
import android.os.Build
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.backdrop.LocalThemePalette
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.skin.glass.snowglobe.snowglobeFrozenGlassFinish
import com.lumi.agentpocket.skin.glass.surface.PocketHazeDefaults.pocketHazeEffect
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiSurfaceRoleId
import dev.chrisbanes.haze.HazeState

public fun unblurredModalVeilAlpha(night: Boolean): Triple<Float, Float, Float> =
    if (night) Triple(0.97f, 0.97f, 0.97f) else Triple(0.995f, 0.99f, 0.995f)

/**
 * Pure deterministic translucent crystal stops for unblurred / lightweight `CHROME` floating bars
 * and pills (e.g. `SMOOTH_FIRST`, `BATTERY_SAVER`, disabled downsampled backdrop, or hosts without
 * live Haze). Harmonizes with the active wallpaper palette so floating tablet top-bar pills
 * (`PC#1`, search, online badge, tools) let the wallpaper bleed through cleanly in both Day and
 * Night modes instead of turning into solid 96% opaque white slabs (ISS-379), while keeping
 * `UnifiedGlassLevel.MODAL` strictly guarded by [unblurredModalVeilAlpha].
 */
public data class UnblurredChromeCrystalStops(
    val top: Color,
    val mid: Color,
    val bottom: Color,
    val skylightAlpha: Float,
    val sheenAlpha: Float,
)

public fun resolveUnblurredChromeCrystalStops(
    night: Boolean,
    palette: String,
    overTextOverlay: Boolean,
    emphasized: Boolean = false,
    accent: Color = Color.Unspecified,
): UnblurredChromeCrystalStops {
    val recipe = GlassMaterialSource.resolve(night = night, palette = palette)
    val hasAccent = emphasized && accent != Color.Unspecified && accent.alpha > 0.01f
    val accentRgb = if (hasAccent) accent.copy(alpha = 1f) else Color.Unspecified
    return if (night) {
        val rawTop = lerp(recipe.bodyTop.copy(alpha = 1f), recipe.backdropBaseTop.copy(alpha = 1f), 0.22f)
        val rawMid = lerp(recipe.bodyMid.copy(alpha = 1f), recipe.backdropBaseMid.copy(alpha = 1f), 0.22f)
        val rawBot = lerp(recipe.bodyBottom.copy(alpha = 1f), recipe.backdropBaseBottom.copy(alpha = 1f), 0.22f)
        val topRgb = if (hasAccent) lerp(rawTop, accentRgb, 0.14f) else rawTop
        val midRgb = if (hasAccent) lerp(rawMid, accentRgb, 0.11f) else rawMid
        val botRgb = if (hasAccent) lerp(rawBot, accentRgb, 0.14f) else rawBot
        val topA = if (overTextOverlay) 0.84f else 0.82f
        val midA = if (overTextOverlay) 0.80f else 0.79f
        val botA = if (overTextOverlay) 0.82f else 0.80f
        UnblurredChromeCrystalStops(
            top = topRgb.copy(alpha = topA),
            mid = midRgb.copy(alpha = midA),
            bottom = botRgb.copy(alpha = botA),
            skylightAlpha = 0f,
            sheenAlpha = 0.08f,
        )
    } else {
        val rawTop = lerp(Color.White, recipe.backdropBaseTop.copy(alpha = 1f), 0.24f)
        val rawMid = lerp(Color.White, recipe.backdropBaseMid.copy(alpha = 1f), 0.36f)
        val rawBot = lerp(Color.White, recipe.backdropBaseBottom.copy(alpha = 1f), 0.26f)
        val topRgb = if (hasAccent) lerp(rawTop, accentRgb, 0.06f) else rawTop
        val midRgb = if (hasAccent) lerp(rawMid, accentRgb, 0.05f) else rawMid
        val botRgb = if (hasAccent) lerp(rawBot, accentRgb, 0.06f) else rawBot
        val topA = if (overTextOverlay) 0.80f else 0.78f
        val midA = if (overTextOverlay) 0.72f else 0.70f
        val botA = if (overTextOverlay) 0.78f else 0.76f
        UnblurredChromeCrystalStops(
            top = topRgb.copy(alpha = topA),
            mid = midRgb.copy(alpha = midA),
            bottom = botRgb.copy(alpha = botA),
            skylightAlpha = 0.18f,
            sheenAlpha = 0.34f,
        )
    }
}

/**
 * Single unified 3-level Liquid Glass grammar shared across Phone & Pad, Day & Night:
 * - [SURFACE]: scrolling cards, grouped sections, AI reading cards, idle pills (zero blur, fast 120Hz).
 * - [CHROME]: floating top bar, progress strip, composer, floating pills, Pad overlays/drawers
 *   (samples real in-window blur when available; automatically lifts to crisp frosted veil when not).
 * - [MODAL]: separate-window popups, overflow menus, bottom sheets, centered dialogs
 *   (paired with hardware window blur when available; guaranteed high-legibility frosted density so
 *   sharp text underneath can NEVER bleed through like a bare transparent water sheet).
 */
public enum class UnifiedGlassLevel {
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
public data class GlassChromeOpticalPreset(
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

public fun resolveGlassChromeOpticalPreset(
    level: UnifiedGlassLevel,
    night: Boolean,
    overTextOverlay: Boolean,
): GlassChromeOpticalPreset = when (level) {
    UnifiedGlassLevel.MODAL -> GlassChromeOpticalPreset(
        blurDp = 12f,
        lensHeightDp = 12f,
        lensAmountDp = 18f,
        brightness = if (night) 0.025f else 0.03f,
        contrast = if (night) 0.92f else 0.90f,
        saturation = if (night) 1.26f else 1.24f,
        dayCoreAlpha = 0.34f,
        dayMaxVeilAlpha = 0.44f,
        dayCoreBackdropMix = 0.14f,
        nightTopAlpha = 0.56f,
        nightMidAlpha = 0.46f,
        nightBotAlpha = 0.54f,
        chromaticAberration = false,
        depthEffect = false,
        rimPeakAlpha = if (night) 0.46f else 0.52f,
        sheenAlpha = if (night) 0.055f else 0.080f,
    )
    UnifiedGlassLevel.CHROME, UnifiedGlassLevel.SURFACE -> if (overTextOverlay) {
        // Pure colorless liquid-droplet crystal for bottom dock, top orbs, jump pills, and floating strips:
        // crisp optical blur (4.2-4.5dp) keeps underlying cards/text vivid so strong 3D convex lens refraction
        // (18dp height, 38dp amount, depthEffect=true, chromaticAberration=true) visibly bends the UI behind it!
        GlassChromeOpticalPreset(
            blurDp = if (night) 4.2f else 4.5f,
            lensHeightDp = 18f,
            lensAmountDp = 38f,
            brightness = if (night) 0.02f else 0.03f,
            contrast = if (night) 0.92f else 0.90f,
            saturation = if (night) 1.36f else 1.40f,
            dayCoreAlpha = 0.045f,
            dayMaxVeilAlpha = 0.12f,
            dayCoreBackdropMix = 0.06f,
            nightTopAlpha = 0.28f,
            nightMidAlpha = 0.16f,
            nightBotAlpha = 0.24f,
            chromaticAberration = true,
            depthEffect = true,
            rimPeakAlpha = if (night) 0.56f else 0.62f,
            sheenAlpha = if (night) 0.060f else 0.085f,
        )
    } else {
        // True 3D sculpted crystal lens bar for Chat Top Bar & Bottom Composer (P-46I):
        // crisp optical blur (4.2-4.8dp instead of flat 8dp fog) + wider 24dp/44dp convex perimeter lens
        // with depthEffect=true & corner chromaticAberration=true visibly bends scrolling text lines
        // along the glass bevel while keeping the central title/input band calm and razor-legible.
        GlassChromeOpticalPreset(
            blurDp = if (night) 4.2f else 4.8f,
            lensHeightDp = 24f,
            lensAmountDp = 44f,
            brightness = if (night) 0.02f else 0.035f,
            contrast = if (night) 0.90f else 0.88f,
            saturation = if (night) 1.34f else 1.36f,
            dayCoreAlpha = 0.045f,
            dayMaxVeilAlpha = 0.12f,
            dayCoreBackdropMix = 0.06f,
            nightTopAlpha = 0.28f,
            nightMidAlpha = 0.16f,
            nightBotAlpha = 0.24f,
            chromaticAberration = true,
            depthEffect = true,
            rimPeakAlpha = if (night) 0.52f else 0.58f,
            sheenAlpha = if (night) 0.055f else 0.075f,
        )
    }
}

/**
 * Pure geometric & alpha description of a single hardware-stroked exterior shadow feather band.
 *
 * Each band strokes an outward-expanded contour by [strokeWidthPx] with outward offset [expandPx]
 * (`= strokeWidthPx * 0.5f`) and optional downward extension [bottomExtraPx] (`>= 0f`), so its
 * inner boundary sits strictly at or outside the target shape perimeter (`>= 0px` clearance) —
 * keeping translucent Liquid Glass interiors 100% free of inner shadow rings without CPU
 * `Paint.setShadowLayer` or `ClipOp.Difference` stencil paths.
 */
public data class ExteriorShadowBandSpec(
    val expandPx: Float,
    val bottomExtraPx: Float,
    val strokeWidthPx: Float,
    val bottomAlpha: Float,
    val topAlpha: Float,
) {
    /** Inner clearance on top/left/right edges relative to the shape contour (`>= 0f` strictly exterior). */
    public val sideInnerClearancePx: Float
        get() = expandPx - strokeWidthPx * 0.5f

    /** Inner clearance on bottom edge relative to the shape contour (`>= 0f` strictly exterior). */
    public val bottomInnerClearancePx: Float
        get() = expandPx + bottomExtraPx - strokeWidthPx * 0.5f

    /** Outer reach on top/left/right edges from the shape contour. */
    public val sideOuterReachPx: Float
        get() = expandPx + strokeWidthPx * 0.5f

    /** Outer reach on the bottom edge from the shape contour. */
    public val bottomOuterReachPx: Float
        get() = expandPx + bottomExtraPx + strokeWidthPx * 0.5f
}

private val EXTERIOR_SHADOW_SPREAD_FRACTIONS = floatArrayOf(0.18f, 0.38f, 0.62f, 0.88f, 1.18f)
private val EXTERIOR_SHADOW_BOTTOM_SHIFT_FRACTIONS = floatArrayOf(0.00f, 0.20f, 0.44f, 0.72f, 1.00f)
private val EXTERIOR_SHADOW_ALPHA_WEIGHTS = floatArrayOf(0.18f, 0.17f, 0.14f, 0.11f, 0.07f)

public fun resolveExteriorDropShadowBands(
    blurPx: Float,
    offsetYPx: Float,
    baseAlpha: Float,
): List<ExteriorShadowBandSpec> {
    if (blurPx <= 0f || baseAlpha <= 0.005f) return emptyList()
    val safeBlur = blurPx.coerceAtLeast(1f)
    val positiveOffsetY = offsetYPx.coerceAtLeast(0f)
    val clampedAlpha = baseAlpha.coerceIn(0f, 1f)
    val directionalRatio = (positiveOffsetY / safeBlur).coerceIn(0f, 1f)
    val topDirectionalScale = (1f - directionalRatio * 2.4f).coerceIn(0.22f, 1f)
    var prevBottomOuter = 0f
    return List(EXTERIOR_SHADOW_SPREAD_FRACTIONS.size) { index ->
        val strokeWidth = (safeBlur * EXTERIOR_SHADOW_SPREAD_FRACTIONS[index]).coerceAtLeast(1f)
        val expand = strokeWidth * 0.5f
        val desiredBottomShift = positiveOffsetY * EXTERIOR_SHADOW_BOTTOM_SHIFT_FRACTIONS[index]
        val bottomExtra = if (index == 0) {
            0f
        } else {
            desiredBottomShift.coerceIn(0f, prevBottomOuter * 0.75f)
        }
        prevBottomOuter = bottomExtra + strokeWidth
        val bottomAlpha = (clampedAlpha * EXTERIOR_SHADOW_ALPHA_WEIGHTS[index]).coerceIn(0f, 1f)
        val topAlpha = (bottomAlpha * topDirectionalScale).coerceIn(0f, 1f)
        ExteriorShadowBandSpec(
            expandPx = expand,
            bottomExtraPx = bottomExtra,
            strokeWidthPx = strokeWidth,
            bottomAlpha = bottomAlpha,
            topAlpha = topAlpha,
        )
    }
}

public fun resolveLiveHazeDayTint(
    backdropBaseMid: Color,
    opticalPreset: GlassChromeOpticalPreset,
    isModal: Boolean,
): Color {
    // Keep Haze's pre-tint whisper-light on Day live blur so it never double-stamps a flat opaque
    // color card underneath dayGlassSurface's sculpted crystalline dome & curved edge transition (ISS-428).
    val mix = (opticalPreset.dayCoreBackdropMix * 0.75f).coerceIn(0f, 0.30f)
    val alpha = if (isModal) {
        (opticalPreset.dayCoreAlpha * 0.42f).coerceIn(0.12f, 0.22f)
    } else {
        (opticalPreset.dayCoreAlpha * 0.36f).coerceIn(0.035f, 0.065f)
    }
    return lerp(Color.White, backdropBaseMid.copy(alpha = 1f), mix).copy(alpha = alpha)
}

/**
 * Pure deterministic crystalline dome stops for Day `SURFACE` cards, quota cards, chips, and pills
 * (zero per-card blur cost, harmonized softly with the active wallpaper so cards feel like cut crystal
 * instead of flat milky cardboard, ISS-428).
 */
public fun resolveDaySurfaceCrystalStops(
    palette: String,
    emphasized: Boolean = false,
    accent: Color = Color.Unspecified,
    topAlphaOverride: Float? = null,
    midAlphaOverride: Float? = null,
    bottomAlphaOverride: Float? = null,
): Triple<Color, Color, Color> {
    val recipe = GlassMaterialSource.resolve(night = false, palette = palette)
    val hasAccent = emphasized && accent != Color.Unspecified && accent.alpha > 0.01f
    val rawTop = lerp(Color.White, recipe.backdropBaseTop.copy(alpha = 1f), 0.05f)
    val rawMid = lerp(Color.White, recipe.backdropBaseMid.copy(alpha = 1f), 0.08f)
    val rawBot = lerp(Color.White, recipe.backdropBaseBottom.copy(alpha = 1f), 0.09f)
    val topRgb = if (hasAccent) lerp(rawTop, accent.copy(alpha = 1f), 0.04f) else rawTop
    val midRgb = if (hasAccent) lerp(rawMid, accent.copy(alpha = 1f), 0.03f) else rawMid
    val botRgb = if (hasAccent) lerp(rawBot, accent.copy(alpha = 1f), 0.04f) else rawBot
    return Triple(
        topRgb.copy(alpha = (topAlphaOverride ?: 0.24f).coerceIn(0.04f, 0.95f)),
        midRgb.copy(alpha = (midAlphaOverride ?: 0.13f).coerceIn(0.03f, 0.95f)),
        botRgb.copy(alpha = (bottomAlphaOverride ?: 0.19f).coerceIn(0.04f, 0.95f)),
    )
}

/**
 * Pure policy deciding whether Day curved glass meniscus renders 3 reduced bevel bands instead of 6.
 * Cuts Day meniscus stroke draws in half on Tablets (`sw >= 600dp`) and API < 33 with virtually zero visual diff.
 */
public fun resolveReducedDayGlassBevelBands(
    isTablet: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = isTablet || sdkInt < Build.VERSION_CODES.TIRAMISU

private class CachedExteriorShadowBand(
    val expand: Float,
    val bottomExtra: Float,
    val stroke: Stroke,
    val brush: Brush?,
    val flatColor: Color,
    val outline: Outline.Rounded?,
)

public fun Modifier.exteriorDropShadow(
    shape: Shape,
    blurDp: Dp,
    offsetYDp: Dp,
    color: Color,
): Modifier {
    if (blurDp <= 0.dp || color.alpha <= 0.005f) return this
    return this.drawWithCache {
        val w = size.width
        val h = size.height
        if (w < 1f || h < 1f) {
            return@drawWithCache onDrawBehind {}
        }
        val blurPx = blurDp.toPx().coerceAtLeast(1f)
        val offsetYPx = offsetYDp.toPx()
        val bands = resolveExteriorDropShadowBands(
            blurPx = blurPx,
            offsetYPx = offsetYPx,
            baseAlpha = color.alpha,
        )
        if (bands.isEmpty()) {
            return@drawWithCache onDrawBehind {}
        }
        val baseOutline = shape.createOutline(size, layoutDirection, this)
        val radii = when {
            baseOutline is Outline.Rounded -> {
                val rr = baseOutline.roundRect
                floatArrayOf(
                    rr.topLeftCornerRadius.x, rr.topLeftCornerRadius.y,
                    rr.topRightCornerRadius.x, rr.topRightCornerRadius.y,
                    rr.bottomRightCornerRadius.x, rr.bottomRightCornerRadius.y,
                    rr.bottomLeftCornerRadius.x, rr.bottomLeftCornerRadius.y,
                )
            }
            baseOutline is Outline.Rectangle -> FloatArray(8)
            shape === ContinuousCapsule -> {
                val r = minOf(w, h) * 0.5f
                FloatArray(8) { r }
            }
            shape is CornerBasedShape -> {
                val isLtr = layoutDirection == LayoutDirection.Ltr
                val ts = shape.topStart.toPx(size, this).coerceAtLeast(0f)
                val te = shape.topEnd.toPx(size, this).coerceAtLeast(0f)
                val be = shape.bottomEnd.toPx(size, this).coerceAtLeast(0f)
                val bs = shape.bottomStart.toPx(size, this).coerceAtLeast(0f)
                var tl = if (isLtr) ts else te
                var tr = if (isLtr) te else ts
                var br = if (isLtr) be else bs
                var bl = if (isLtr) bs else be
                var scale = 1f
                if (tl + tr > w && tl + tr > 0f) scale = minOf(scale, w / (tl + tr))
                if (bl + br > w && bl + br > 0f) scale = minOf(scale, w / (bl + br))
                if (tl + bl > h && tl + bl > 0f) scale = minOf(scale, h / (tl + bl))
                if (tr + br > h && tr + br > 0f) scale = minOf(scale, h / (tr + br))
                tl *= scale
                tr *= scale
                br *= scale
                bl *= scale
                floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
            }
            else -> {
                val r = (minOf(w, h) * 0.25f).coerceAtMost(20.dp.toPx())
                FloatArray(8) { r }
            }
        }
        val tlX = radii[0]
        val tlY = radii[1]
        val trX = radii[2]
        val trY = radii[3]
        val brX = radii[4]
        val brY = radii[5]
        val blX = radii[6]
        val blY = radii[7]
        val isUniformCorner = tlX == trX && tlX == brX && tlX == blX &&
            tlY == trY && tlY == brY && tlY == blY
        val baseRgb = color.copy(alpha = 1f)

        val cachedBands = Array(bands.size) { i ->
            val band = bands[i]
            val e = band.expandPx
            val dy = band.bottomExtraPx
            val useGradient = kotlin.math.abs(band.bottomAlpha - band.topAlpha) > 0.002f
            val brush = if (useGradient) {
                Brush.verticalGradient(
                    0.00f to baseRgb.copy(alpha = band.topAlpha),
                    0.50f to baseRgb.copy(alpha = (band.topAlpha + band.bottomAlpha) * 0.5f),
                    1.00f to baseRgb.copy(alpha = band.bottomAlpha),
                    startY = -e,
                    endY = h + e + dy,
                )
            } else null
            val outline = if (isUniformCorner) {
                null
            } else {
                Outline.Rounded(
                    RoundRect(
                        left = -e,
                        top = -e,
                        right = w + e,
                        bottom = h + e + dy,
                        topLeftCornerRadius = CornerRadius(tlX + e, tlY + e),
                        topRightCornerRadius = CornerRadius(trX + e, trY + e),
                        bottomRightCornerRadius = CornerRadius(brX + e, brY + e),
                        bottomLeftCornerRadius = CornerRadius(blX + e, blY + e),
                    ),
                )
            }
            CachedExteriorShadowBand(
                expand = e,
                bottomExtra = dy,
                stroke = Stroke(width = band.strokeWidthPx),
                brush = brush,
                flatColor = baseRgb.copy(alpha = band.bottomAlpha),
                outline = outline,
            )
        }

        onDrawBehind {
            for (i in cachedBands.size - 1 downTo 0) {
                val band = cachedBands[i]
                val bandOutline = band.outline
                val bandBrush = band.brush
                if (bandOutline != null) {
                    if (bandBrush != null) {
                        drawOutline(outline = bandOutline, brush = bandBrush, style = band.stroke)
                    } else {
                        drawOutline(outline = bandOutline, color = band.flatColor, style = band.stroke)
                    }
                } else {
                    val e = band.expand
                    val topLeft = Offset(-e, -e)
                    val bandSize = Size(w + 2f * e, h + 2f * e + band.bottomExtra)
                    val cr = CornerRadius(tlX + e, tlY + e)
                    if (bandBrush != null) {
                        drawRoundRect(
                            brush = bandBrush,
                            topLeft = topLeft,
                            size = bandSize,
                            cornerRadius = cr,
                            style = band.stroke,
                        )
                    } else {
                        drawRoundRect(
                            color = band.flatColor,
                            topLeft = topLeft,
                            size = bandSize,
                            cornerRadius = cr,
                            style = band.stroke,
                        )
                    }
                }
            }
        }
    }
}

@Composable
public fun Modifier.unifiedGlassSurface(
    level: UnifiedGlassLevel,
    shape: Shape,
    night: Boolean,
    palette: String = LocalThemePalette.current,
    accent: Color = Color.Unspecified,
    emphasized: Boolean = false,
    windowBlur: AppliedGlassWindowBlur? = null,
    fallbackCornerDp: Dp = 20.dp,
    restingRootPositionOverride: (() -> Offset?)? = null,
    overTextOverlay: Boolean = false,
    enableWallpaperLens: Boolean = false,
): Modifier {
    if (!isGlassRenderingEnabled()) return this
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val fastShape = remember(shape, fallbackCornerDp) {
        resolveFastGlassShape(shape = shape, fallbackCornerDp = fallbackCornerDp)
    }
    val liveRev = GlassLiveOverrides.composeRevision
    val liveMode = remember(night, palette, liveRev) {
        GlassLiveOverrides.modeFor(palette = palette, night = night)
    }
    val recipe = remember(night, palette, liveRev) {
        GlassMaterialSource.resolve(night = night, palette = palette)
    }
    val hasAccent = emphasized && accent != Color.Unspecified && accent.alpha > 0.01f

    // Real-time pure colorless crystal optical pipeline (ISS-428):
    // - Android 13+ Phones (CHROME/MODAL): hardware kyant-backdrop Layer B (`colorControls` + crisp `blur` + real `lens` + additive `Highlight`).
    // - Android 13+ Phones (SURFACE cards with `enableWallpaperLens`): lightweight Layer A wallpaper-only `lens` + additive `Highlight` (ZERO blur cost, 120Hz!).
    // - Tablets & Android 12 (API 31-32): quarter-scale Haze 1.7.2 with scroll-suspension.
    // - Inline chips/unblurred controls: pure achromatic crystal glass (zero dark pigment trench, zero milky cardboard).
    val wantsLiveBackdrop = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val liveKyantBackdrop: Backdrop? = if (wantsLiveBackdrop) LocalKyantBackdrop.current else null
    val wallpaperKyantBackdrop: Backdrop? = if (!wantsLiveBackdrop && enableWallpaperLens && shouldUseScrollingSurfaceWallpaperLens()) {
        LocalKyantBgBackdrop.current
    } else {
        null
    }
    val activeKyantBackdrop: Backdrop? = liveKyantBackdrop ?: wallpaperKyantBackdrop
    val isWallpaperLensCard = wallpaperKyantBackdrop != null
    val isDirectCrystalCard = !wantsLiveBackdrop && enableWallpaperLens && !isWallpaperLensCard &&
        !isTablet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val activeHazeState: HazeState? = if (wantsLiveBackdrop && liveKyantBackdrop == null) LocalPocketHazeState.current else null
    val hasLiveFrost = activeKyantBackdrop != null || activeHazeState != null
    val windowBlurActive = windowBlur?.appliesTo(LocalView.current) == true
    val hasAnyBlur = hasLiveFrost || (level == UnifiedGlassLevel.MODAL && windowBlurActive)
    val baseOpticalPreset = remember(level, night, overTextOverlay) {
        resolveGlassChromeOpticalPreset(
            level = level,
            night = night,
            overTextOverlay = overTextOverlay,
        )
    }
    val opticalPreset = remember(baseOpticalPreset, liveMode, night, palette) {
        val snowglobeNight = night && palette == SNOWGLOBE_PALETTE_ID
        baseOpticalPreset.copy(
            blurDp = liveMode?.chromeBlurDp ?: baseOpticalPreset.blurDp,
            nightTopAlpha = liveMode?.chromeAlphaTop
                ?: if (snowglobeNight && level == UnifiedGlassLevel.CHROME) 0.22f else baseOpticalPreset.nightTopAlpha,
            nightMidAlpha = liveMode?.chromeAlphaMid
                ?: if (snowglobeNight && level == UnifiedGlassLevel.CHROME) 0.14f else baseOpticalPreset.nightMidAlpha,
            nightBotAlpha = liveMode?.chromeAlphaBot
                ?: if (snowglobeNight && level == UnifiedGlassLevel.CHROME) 0.20f else baseOpticalPreset.nightBotAlpha,
            rimPeakAlpha = liveMode?.rimPeakAlpha ?: baseOpticalPreset.rimPeakAlpha,
            sheenAlpha = liveMode?.sheenAlpha ?: baseOpticalPreset.sheenAlpha,
        )
    }

    // Sculpted Crystal Glass optical hierarchy (120Hz-safe, zero reading-glasses warp, zero opaque color cards):
    // - SURFACE: translucent cut-crystal glass cards with Beer-Lambert curved edge meniscus + 45°/225° specular rim (zero blur cost).
    // - CHROME: crystal refraction bars (over Layer-B edge dissolve) or over-text dispersion pills (`overTextOverlay = true`).
    // - MODAL: elevated satin-crystal frost for sheets, overflow menus, and dialogs.
    val snowglobeNightDefault = night && palette == SNOWGLOBE_PALETTE_ID
    val unblurredChrome = if (level == UnifiedGlassLevel.CHROME && !hasLiveFrost) {
        remember(night, palette, overTextOverlay, emphasized, accent, liveRev) {
            resolveUnblurredChromeCrystalStops(
                night = night,
                palette = palette,
                overTextOverlay = overTextOverlay,
                emphasized = emphasized,
                accent = accent,
            )
        }
    } else {
        null
    }
    val (topA, midA, botA) = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) {
            Triple(
                liveMode?.surfaceAlphaTop ?: if (snowglobeNightDefault) 0.24f else 0.30f,
                liveMode?.surfaceAlphaMid ?: if (snowglobeNightDefault) 0.14f else 0.18f,
                liveMode?.surfaceAlphaBot ?: if (snowglobeNightDefault) 0.18f else 0.24f,
            )
        } else {
            Triple(
                liveMode?.surfaceAlphaTop ?: if (isWallpaperLensCard || isDirectCrystalCard) 0.16f else 0.24f,
                liveMode?.surfaceAlphaMid ?: if (isWallpaperLensCard || isDirectCrystalCard) 0.08f else 0.13f,
                liveMode?.surfaceAlphaBot ?: if (isWallpaperLensCard || isDirectCrystalCard) 0.12f else 0.19f,
            )
        }
        UnifiedGlassLevel.CHROME -> when {
            hasLiveFrost && night -> Triple(opticalPreset.nightTopAlpha, opticalPreset.nightMidAlpha, opticalPreset.nightBotAlpha)
            hasLiveFrost && !night -> Triple(
                liveMode?.chromeAlphaTop ?: if (overTextOverlay) 0.28f else 0.22f,
                liveMode?.chromeAlphaMid ?: if (overTextOverlay) 0.20f else 0.15f,
                liveMode?.chromeAlphaBot ?: if (overTextOverlay) 0.26f else 0.20f,
            )
            // No live in-window blur (Smooth-First / Battery Saver / outside BackdropHost):
            // palette-harmonized translucent crystal glaze lets wallpaper bleed through cleanly (ISS-379).
            else -> Triple(
                unblurredChrome?.top?.alpha ?: if (night) 0.80f else 0.78f,
                unblurredChrome?.mid?.alpha ?: if (night) 0.72f else 0.70f,
                unblurredChrome?.bottom?.alpha ?: if (night) 0.78f else 0.76f,
            )
        }
        UnifiedGlassLevel.MODAL -> when {
            hasLiveFrost && night -> Triple(
                liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: opticalPreset.nightTopAlpha,
                liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: opticalPreset.nightMidAlpha,
                liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: opticalPreset.nightBotAlpha,
            )
            hasLiveFrost && !night -> Triple(
                liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: 0.54f,
                liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: 0.44f,
                liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: 0.52f,
            )
            windowBlurActive && night -> Triple(
                liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: 0.76f,
                liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: 0.70f,
                liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: 0.76f,
            )
            windowBlurActive -> Triple(
                liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: 0.68f,
                liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: 0.60f,
                liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: 0.66f,
            )
            else -> unblurredModalVeilAlpha(night)
        }
    }

    // Keep SURFACE cards pure crystalline glass (whisper tint only) so they never turn into cheap pastel stickers.
    val daySurfaceStops = if (!night && level == UnifiedGlassLevel.SURFACE) {
        remember(palette, hasAccent, accent, topA, midA, botA, liveRev) {
            resolveDaySurfaceCrystalStops(
                palette = palette,
                emphasized = hasAccent,
                accent = accent,
                topAlphaOverride = topA,
                midAlphaOverride = midA,
                bottomAlphaOverride = botA,
            )
        }
    } else null
    val accentMixTop = when {
        !hasAccent -> 0f
        level == UnifiedGlassLevel.SURFACE -> if (night) 0.07f else 0.03f
        else -> if (night) 0.14f else 0.06f
    }
    val accentMixMid = accentMixTop * 0.80f
    val useSheetLiveBase = level == UnifiedGlassLevel.MODAL &&
        (liveMode?.sheetTop != null || liveMode?.sheetMid != null || liveMode?.sheetBottom != null)
    val rawTopBase = when {
        daySurfaceStops != null -> daySurfaceStops.first.copy(alpha = 1f)
        unblurredChrome != null -> unblurredChrome.top.copy(alpha = 1f)
        useSheetLiveBase -> recipe.sheetTop
        else -> recipe.bodyTop
    }
    val rawMidBase = when {
        daySurfaceStops != null -> daySurfaceStops.second.copy(alpha = 1f)
        unblurredChrome != null -> unblurredChrome.mid.copy(alpha = 1f)
        useSheetLiveBase -> recipe.sheetMid
        else -> recipe.bodyMid
    }
    val rawBotBase = when {
        daySurfaceStops != null -> daySurfaceStops.third.copy(alpha = 1f)
        unblurredChrome != null -> unblurredChrome.bottom.copy(alpha = 1f)
        useSheetLiveBase -> recipe.sheetBottom
        else -> recipe.bodyBottom
    }
    val skipExtraAccentMix = unblurredChrome != null || daySurfaceStops != null
    val topBase = if (!skipExtraAccentMix && accentMixTop > 0f) lerp(rawTopBase, accent, accentMixTop) else rawTopBase
    val midBase = if (!skipExtraAccentMix && accentMixMid > 0f) lerp(rawMidBase, accent, accentMixMid) else rawMidBase
    val botBase = if (!skipExtraAccentMix && accentMixTop > 0f) lerp(rawBotBase, accent, accentMixTop) else rawBotBase

    val sheenAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) 0.045f else 0.070f
        UnifiedGlassLevel.CHROME -> if (!night && !hasLiveFrost) (unblurredChrome?.sheenAlpha ?: 0.16f) else opticalPreset.sheenAlpha
        UnifiedGlassLevel.MODAL -> if (!night && !hasLiveFrost) 0.14f else opticalPreset.sheenAlpha
    }
    val rimColor = if (hasAccent) lerp(recipe.rimColor, accent, if (level == UnifiedGlassLevel.SURFACE) 0.26f else 0.32f) else recipe.rimColor
    val rimPeakAlpha = when (level) {
        UnifiedGlassLevel.SURFACE -> if (night) 0.44f else 0.54f
        UnifiedGlassLevel.CHROME, UnifiedGlassLevel.MODAL -> opticalPreset.rimPeakAlpha
    }

    // Unified synchronous Haze 1.7.3 blur + single curved edge-transition finish across ALL levels
    // (SURFACE, CHROME live & unblurred, MODAL live & unblurred) and BOTH Phone & Tablet (ISS-428).
    val renderPolicy = LocalUiRenderPolicy.current
    val isFloating = level == UnifiedGlassLevel.CHROME || level == UnifiedGlassLevel.MODAL
    val surfaceMeniscusTint = if (hasAccent) accent else recipe.accent
    val edgeSpec = remember(level, night, hasLiveFrost, emphasized, isTablet) {
        resolveGlassEdgeTransitionSpec(
            level = level,
            night = night,
            hasLiveBlur = hasLiveFrost,
            emphasized = emphasized,
            isTablet = isTablet,
        )
    }
    val hazeStyle = if (activeHazeState != null) {
        val blurDp = if (level == UnifiedGlassLevel.MODAL) {
            (liveMode?.modalBlurDp?.takeIf { it > 1f } ?: PocketHazeDefaults.MODAL_BLUR_RADIUS_DP).dp
        } else {
            (opticalPreset.blurDp.takeIf { it > 1f } ?: renderPolicy.backdropBlurRadiusDp).dp
        }
        val hazeTint = if (night) {
            midBase.copy(alpha = midA.coerceIn(0.18f, 0.56f))
        } else {
            resolveLiveHazeDayTint(
                backdropBaseMid = recipe.backdropBaseMid,
                opticalPreset = opticalPreset,
                isModal = level == UnifiedGlassLevel.MODAL,
            )
        }
        val scrollFallbackTint = resolveHazeScrollFallbackTint(
            night = night,
            bodyMid = midBase,
            backdropMid = recipe.backdropBaseMid,
            overTextOverlay = overTextOverlay,
            isModal = level == UnifiedGlassLevel.MODAL,
            emphasized = emphasized,
            accent = accent,
        )
        remember(night, midBase, midA, blurDp, hazeTint, scrollFallbackTint) {
            PocketHazeDefaults.resolveStyle(
                night = night,
                backgroundColor = Color.Transparent,
                tintColor = hazeTint,
                blurRadiusDp = blurDp,
                fallbackTint = scrollFallbackTint,
            )
        }
    } else null

    val baseSurface = if (activeKyantBackdrop != null) {
        val blurDp = if (isWallpaperLensCard) {
            0.dp
        } else if (level == UnifiedGlassLevel.MODAL) {
            (liveMode?.modalBlurDp?.takeIf { it > 1f } ?: opticalPreset.blurDp).dp
        } else {
            (opticalPreset.blurDp.takeIf { it > 1f } ?: 8.0f).dp
        }
        val lensHeightDp = if (isWallpaperLensCard) 12.dp else opticalPreset.lensHeightDp.dp
        val lensAmountDp = if (isWallpaperLensCard) 22.dp else opticalPreset.lensAmountDp.dp
        val effectiveBrightness = if (isWallpaperLensCard) (if (night) 0.015f else 0.04f) else opticalPreset.brightness
        val effectiveContrast = if (isWallpaperLensCard) (if (night) 0.94f else 0.92f) else opticalPreset.contrast
        val effectiveSaturation = if (isWallpaperLensCard) (if (night) 1.24f else 1.22f) else opticalPreset.saturation
        val effectiveDepth = if (isWallpaperLensCard) false else opticalPreset.depthEffect
        val effectiveChroma = if (isWallpaperLensCard) false else opticalPreset.chromaticAberration
        // Zero-FBO hardware-stroked exterior drop shadow across ALL kyant surfaces (eliminates
        // kyant-backdrop ShadowNode GraphicsLayer + BlurMaskFilter FBOs per floating bar/orb, ISS-445).
        val floatShadow = if (isWallpaperLensCard) {
            Modifier.exteriorDropShadow(
                shape = fastShape,
                blurDp = 9.dp,
                offsetYDp = 2.5.dp,
                color = if (night) Color.Black.copy(alpha = 0.24f) else Color(0xFF0A201E).copy(alpha = 0.065f),
            )
        } else {
            val shadowBlurDp = if (level == UnifiedGlassLevel.MODAL) 18.dp else 13.dp
            val shadowOffsetYDp = if (level == UnifiedGlassLevel.MODAL) 6.dp else 4.2.dp
            val dayAlpha = if (overTextOverlay) 0.15f else 0.14f
            val nightAlpha = if (overTextOverlay) 0.48f else 0.46f
            Modifier.exteriorDropShadow(
                shape = fastShape,
                blurDp = shadowBlurDp,
                offsetYDp = shadowOffsetYDp,
                color = if (night) Color.Black.copy(alpha = nightAlpha) else Color(0xFF0A192F).copy(alpha = dayAlpha),
            )
        }
        val kyantSurfaceBrush = remember(
            night, level, isWallpaperLensCard, overTextOverlay, topBase, midBase, botBase, topA, midA, botA,
        ) {
            when {
                night -> Brush.verticalGradient(
                    0.00f to topBase.copy(alpha = topA),
                    0.48f to midBase.copy(alpha = midA),
                    1.00f to botBase.copy(alpha = botA),
                )
                level == UnifiedGlassLevel.MODAL -> Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = 0.38f),
                    0.48f to Color.White.copy(alpha = 0.28f),
                    1.00f to Color.White.copy(alpha = 0.36f),
                )
                isWallpaperLensCard -> Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = topA),
                    0.48f to Color.White.copy(alpha = midA),
                    1.00f to Color.White.copy(alpha = botA),
                )
                else -> {
                    val lift = if (overTextOverlay) 0.015f else 0f
                    Brush.verticalGradient(
                        0.00f to Color.White.copy(alpha = 0.065f + lift),
                        0.50f to Color.White.copy(alpha = 0.022f + lift * 0.5f),
                        1.00f to Color.White.copy(alpha = 0.040f + lift),
                    )
                }
            }
        }
        val kyantBevelDp = when {
            isWallpaperLensCard -> 10.5f
            overTextOverlay -> 11.5f
            else -> 11.0f
        }
        val kyantRimWidthDp = when {
            isWallpaperLensCard -> 1.45f
            overTextOverlay -> 1.60f
            else -> 1.55f
        }
        val kyantRimPeak = when {
            isWallpaperLensCard -> if (night) 0.44f else 0.54f
            overTextOverlay -> if (night) 0.56f else 0.62f
            level == UnifiedGlassLevel.MODAL -> if (night) 0.46f else 0.52f
            else -> if (night) 0.52f else 0.58f
        }
        val kyantCushionPeak = when {
            isWallpaperLensCard -> if (night) 0.090f else 0.138f
            overTextOverlay -> if (night) 0.115f else 0.165f
            level == UnifiedGlassLevel.MODAL -> if (night) 0.095f else 0.130f
            else -> if (night) 0.105f else 0.150f
        }
        val kyantShadeAlpha = when {
            night -> 0f
            isWallpaperLensCard -> 0.034f
            overTextOverlay -> 0.042f
            else -> 0.038f
        }
        val kyantOuterSeal = when {
            isWallpaperLensCard -> if (night) 0.20f else 0.038f
            overTextOverlay -> if (night) 0.26f else 0.048f
            else -> if (night) 0.24f else 0.044f
        }
        val kyantSkylight = when {
            isWallpaperLensCard -> if (night) 0.045f else 0.070f
            overTextOverlay -> if (night) 0.060f else 0.085f
            else -> if (night) 0.055f else 0.075f
        }
        this
            .then(floatShadow)
            .drawBackdrop(
                backdrop = activeKyantBackdrop,
                shape = { fastShape },
                effects = {
                    colorControls(
                        brightness = effectiveBrightness,
                        contrast = effectiveContrast,
                        saturation = effectiveSaturation,
                    )
                    if (blurDp > 0.dp) {
                        blur(blurDp.toPx())
                    }
                    val maxFraction = if (effectiveDepth) 0.46f else 0.42f
                    val safeRefractHeight = minOf(lensHeightDp.toPx(), size.minDimension * maxFraction).coerceAtLeast(1f)
                    val safeRefractAmount = minOf(lensAmountDp.toPx(), size.minDimension * 0.62f).coerceAtLeast(1f)
                    lens(
                        refractionHeight = safeRefractHeight,
                        refractionAmount = safeRefractAmount,
                        depthEffect = effectiveDepth,
                        chromaticAberration = effectiveChroma,
                    )
                },
                highlight = { null },
                shadow = { null },
                innerShadow = { null },
                onDrawSurface = {
                    drawRect(kyantSurfaceBrush)
                },
            )
            .clip(fastShape)
            .glassCurvedBevelFinish(
                shape = fastShape,
                night = night,
                rimColor = rimColor,
                edgeTint = surfaceMeniscusTint,
                bevelDp = kyantBevelDp,
                rimWidthDp = kyantRimWidthDp,
                rimPeak = kyantRimPeak,
                cushionPeak = kyantCushionPeak,
                curvatureShadeAlpha = kyantShadeAlpha,
                outerSealAlpha = kyantOuterSeal,
                skylightPeak = kyantSkylight,
            )
    } else if (isDirectCrystalCard) {
        val cardFloatShadow = Modifier.exteriorDropShadow(
            shape = fastShape,
            blurDp = 9.dp,
            offsetYDp = 2.5.dp,
            color = if (night) Color.Black.copy(alpha = 0.24f) else Color(0xFF0A201E).copy(alpha = 0.065f),
        )
        val directCardStops = remember(night, hasAccent, topBase, midBase, botBase, topA, midA, botA) {
            if (night || hasAccent) {
                Triple(
                    topBase.copy(alpha = topA),
                    midBase.copy(alpha = midA),
                    botBase.copy(alpha = botA),
                )
            } else {
                Triple(
                    Color.White.copy(alpha = topA),
                    Color.White.copy(alpha = midA),
                    Color.White.copy(alpha = botA),
                )
            }
        }
        this
            .then(cardFloatShadow)
            .clip(fastShape)
            .glassCurvedBevelFinish(
                shape = fastShape,
                night = night,
                rimColor = rimColor,
                edgeTint = surfaceMeniscusTint,
                bevelDp = 10.5f,
                rimWidthDp = 1.45f,
                rimPeak = if (night) 0.44f else 0.54f,
                cushionPeak = if (night) 0.090f else 0.138f,
                curvatureShadeAlpha = if (night) 0f else 0.034f,
                outerSealAlpha = if (night) 0.20f else 0.038f,
                skylightPeak = if (night) 0.045f else 0.070f,
                bodyStops = directCardStops,
            )
    } else {
        this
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
                    Modifier.pocketHazeEffect(
                        state = activeHazeState,
                        style = hazeStyle,
                        inputScale = resolveHazeInputScale(isTablet = isTablet),
                    )
                } else {
                    Modifier
                },
            )
    }
    // When kyant-backdrop or the direct API 33+ crystal card path owns the pooled C-infinity AGSL
    // finish, do NOT stack a second painted Beer-Lambert color ring or opaque white border (ISS-428 / ISS-445).
    val finishedSurface = if (activeKyantBackdrop != null || isDirectCrystalCard) {
        baseSurface
    } else if (!night) {
        if (hasLiveFrost) {
            baseSurface.applySharedDayCrystalFinish(
                level = level,
                shape = fastShape,
                backdropBaseMid = recipe.backdropBaseMid,
                meniscusTint = surfaceMeniscusTint,
                emphasized = emphasized,
                veilLiftDelta = 0f,
                isTablet = isTablet,
                opticalPreset = opticalPreset,
                edgeSpec = edgeSpec,
            )
        } else {
            val nonBlurredBodyStops = remember(topBase, midBase, botBase, topA, midA, botA) {
                Triple(
                    topBase.copy(alpha = topA),
                    midBase.copy(alpha = midA),
                    botBase.copy(alpha = botA),
                )
            }
            baseSurface.dayGlassSurface(
                shape = fastShape,
                tint = surfaceMeniscusTint,
                active = emphasized,
                surfaceCore = midBase.copy(alpha = midA),
                bevel = edgeSpec.bevelDp.dp,
                lightweight = false,
                reducedBevelBands = resolveReducedDayGlassBevelBands(isTablet = isTablet),
                rimPeakAlpha = rimPeakAlpha,
                sheenAlpha = sheenAlpha,
                bodyStops = nonBlurredBodyStops,
                edgeSpec = edgeSpec,
                drawBody = true,
            )
        }
    } else {
        val effectiveNightRimPeak = when (level) {
            UnifiedGlassLevel.SURFACE -> rimPeakAlpha.coerceIn(0.30f, 0.56f)
            UnifiedGlassLevel.CHROME, UnifiedGlassLevel.MODAL -> (rimPeakAlpha * 0.85f).coerceIn(0.32f, 0.62f)
        }
        // Haze already applies its smoked night tint; Kyant backdrop only runs colorControls+blur+lens,
        // so Night kyant surfaces draw their translucent obsidian body inside nightCurvedGlassSurface.
        val drawNightBody = activeHazeState == null
        baseSurface.nightCurvedGlassSurface(
            shape = fastShape,
            topBase = topBase,
            midBase = midBase,
            botBase = botBase,
            topAlpha = topA,
            midAlpha = midA,
            botAlpha = botA,
            rimColor = rimColor,
            bevel = edgeSpec.bevelDp.dp,
            sheenAlpha = sheenAlpha,
            rimPeakAlpha = effectiveNightRimPeak,
            drawBody = drawNightBody,
            tint = surfaceMeniscusTint,
            emphasized = emphasized,
            edgeSpec = edgeSpec,
        )
    }
    val showSurfaceOverlay = palette == SNOWGLOBE_PALETTE_ID || liveMode?.hasSurfaceOverlay == true
    return if (showSurfaceOverlay) {
        val frostIntensity = when (level) {
            UnifiedGlassLevel.CHROME -> liveMode?.frostIntensityChrome ?: 0.88f
            UnifiedGlassLevel.SURFACE -> liveMode?.frostIntensitySurface ?: 0.82f
            UnifiedGlassLevel.MODAL -> liveMode?.frostIntensityModal ?: 0.62f
        }
        val enableSnowLip = (liveMode?.snowLip ?: (palette == SNOWGLOBE_PALETTE_ID)) &&
            level == UnifiedGlassLevel.CHROME && !overTextOverlay
        val surfaceRole = when (level) {
            UnifiedGlassLevel.CHROME -> UiSurfaceRoleId.CHROME
            UnifiedGlassLevel.SURFACE -> UiSurfaceRoleId.CARD
            UnifiedGlassLevel.MODAL -> UiSurfaceRoleId.MODAL
        }
        finishedSurface.snowglobeFrozenGlassFinish(
            night = night,
            palette = palette,
            shape = fastShape,
            intensity = frostIntensity,
            cornerRadiusDp = fallbackCornerDp.value,
            snowLip = enableSnowLip,
            liveMode = liveMode,
            liveRevision = liveRev,
            surfaceRole = surfaceRole,
        )
    } else {
        finishedSurface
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
    edgeSpec: GlassEdgeTransitionSpec = resolveGlassEdgeTransitionSpec(
        level = level,
        night = false,
        hasLiveBlur = true,
        emphasized = emphasized,
        isTablet = isTablet,
    ),
): Modifier {
    val maxVeil = (opticalPreset.dayMaxVeilAlpha + veilLiftDelta).coerceAtMost(0.56f)
    val harmonizedCrystal = lerp(Color.White, backdropBaseMid, opticalPreset.dayCoreBackdropMix)
    val liveSurfaceCore = harmonizedCrystal.copy(
        alpha = (opticalPreset.dayCoreAlpha + veilLiftDelta).coerceAtMost(maxVeil),
    )
    return this.dayGlassSurface(
        shape = shape,
        tint = meniscusTint,
        active = emphasized,
        surfaceCore = liveSurfaceCore,
        bevel = edgeSpec.bevelDp.dp,
        maxLiveVeilAlpha = maxVeil,
        reducedBevelBands = resolveReducedDayGlassBevelBands(isTablet = isTablet),
        rimPeakAlpha = opticalPreset.rimPeakAlpha,
        sheenAlpha = opticalPreset.sheenAlpha,
        edgeSpec = edgeSpec,
    )
}

/**
 * Unified Liquid Glass backing surface for floating sidebar drawers (keeps `com.kyant.backdrop`
 * strictly encapsulated inside `:skins:skin-glass` while giving API 33+ Phones real lens refraction
 * and Tablets/API 31-32 quarter-scale Haze blur, ISS-428).
 */
@Composable
public fun Modifier.glassSidebarPanelSurface(
    shape: Shape,
    night: Boolean,
    palette: String,
    surfaceTint: Color,
    floating: Boolean,
    allowLargeShadow: Boolean,
): Modifier {
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val glassRecipe = remember(night, palette) {
        GlassMaterialSource.resolve(night = night, palette = palette)
    }
    val liveKyantBackdrop = LocalKyantBackdrop.current
    val hazeState = if (liveKyantBackdrop == null) LocalPocketHazeState.current else null
    val shadow = if (floating && allowLargeShadow) {
        Modifier.exteriorDropShadow(
            shape = shape,
            blurDp = if (night) 14.dp else 11.dp,
            offsetYDp = 4.dp,
            color = if (night) Color.Black.copy(alpha = 0.42f) else Color(0xFF0A244D).copy(alpha = 0.14f),
        )
    } else {
        Modifier
    }
    val base = when {
        liveKyantBackdrop != null -> {
            return this
                .then(shadow)
                .drawBackdrop(
                    backdrop = liveKyantBackdrop,
                    shape = { shape },
                    effects = {
                        colorControls(
                            brightness = if (night) 0.02f else 0.035f,
                            contrast = if (night) 0.92f else 0.90f,
                            saturation = if (night) 1.26f else 1.24f,
                        )
                        blur(12.dp.toPx())
                        val safeH = minOf(14.dp.toPx(), size.minDimension * 0.36f).coerceAtLeast(1f)
                        lens(
                            refractionHeight = safeH,
                            refractionAmount = 22.dp.toPx(),
                            depthEffect = false,
                            chromaticAberration = false,
                        )
                    },
                    highlight = { null },
                    shadow = { null },
                    innerShadow = { null },
                    onDrawSurface = {
                        drawRect(surfaceTint.copy(alpha = if (night) 0.44f else 0.24f))
                    },
                )
                .clip(shape)
                .glassCurvedBevelFinish(
                    shape = shape,
                    night = night,
                    rimColor = glassRecipe.rimColor,
                    edgeTint = glassRecipe.accent,
                    bevelDp = 11.0f,
                    rimWidthDp = 1.50f,
                    rimPeak = if (night) 0.48f else 0.54f,
                    cushionPeak = if (night) 0.095f else 0.135f,
                    curvatureShadeAlpha = if (night) 0f else 0.036f,
                    outerSealAlpha = if (night) 0.22f else 0.042f,
                    skylightPeak = if (night) 0.050f else 0.075f,
                )
        }
        hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val fallbackTint = resolveHazeScrollFallbackTint(
                night = night,
                bodyMid = surfaceTint,
                backdropMid = glassRecipe.backdropBaseMid,
                overTextOverlay = true,
                isModal = true,
            )
            val hazeStyle = remember(night, surfaceTint, fallbackTint) {
                PocketHazeDefaults.resolveStyle(
                    night = night,
                    backgroundColor = Color.Transparent,
                    tintColor = surfaceTint.copy(alpha = if (night) 0.52f else 0.36f),
                    blurRadiusDp = 24.dp,
                    fallbackTint = fallbackTint,
                )
            }
            this
                .then(shadow)
                .clip(shape)
                .pocketHazeEffect(
                    state = hazeState,
                    style = hazeStyle,
                    inputScale = resolveHazeInputScale(isTablet = isTablet),
                )
        }
        else -> {
            this
                .then(shadow)
                .clip(shape)
                .drawWithCache {
                    val fill = surfaceTint.copy(alpha = 0.97f)
                    onDrawBehind { drawRect(fill) }
                }
        }
    }
    return base.glassCurvedEdgeOverlay(
        shape = shape,
        night = night,
        level = UnifiedGlassLevel.MODAL,
        tint = glassRecipe.accent,
        rimColor = glassRecipe.rimColor,
        rimPeakAlpha = if (night) 0.46f else 0.54f,
        sheenAlpha = if (night) 0.055f else 0.080f,
        isTablet = isTablet,
    )
}
