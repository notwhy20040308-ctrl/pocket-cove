package com.lumi.agentpocket

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Layer A: Atmospheric backdrop (DreamyStaticBackdrop) captured via `layerBackdrop(bgBackdrop)`.
 * Safe for scrolling cards, session rows, and chat bubbles inside `contentBackdrop` to sample without recursion.
 */
val LocalBgBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Layer B: Live scrolling content + atmospheric backdrop captured via `layerBackdrop(contentBackdrop)`.
 * Sampled by floating Liquid Glass chrome (top headers, orb buttons, bottom dock, floating chat composer, jump pills)
 * so scrolled cards and text visibly bend, refract, and blur underneath the glass lens!
 */
val LocalContentBackdrop = staticCompositionLocalOf<Backdrop?> { null }

enum class LiquidGlassStyle {
    /** Curved crystal glass card sampling the luminous atmospheric backdrop with lens rim refraction. */
    CARD,
    /** Floating real-time optical lens over scrolling content (dock, top bar pills, orb buttons, composer). */
    DOCK,
    /** Highlighted convex liquid lens (active dock pill, user chat bubble, selected filter pill). */
    ACTIVE_LENS
}

/**
 * Two-tier Apple iOS 26 + Kyant `AndroidLiquidGlass` optical hierarchy (ISS-112):
 * - [LARGE_PANEL]: Large floating chrome containers (`ArchipelagoChatTopBar`, `ArchipelagoChatComposer`,
 *   bottom sheet panels). Focuses SDF refraction gently on the outer bevel (`14.dp` / `22.dp`) with
 *   chromatic dispersion **disabled** (`chromaticAberration = false`) so titles & action labels near edges
 *   remain razor-sharp with zero RGB fringing.
 * - [GLASS_GEM]: Compact floating glass capsules, ear tabs, jump pills, sticky collapse bars, and circular
 *   orb buttons. Uses balanced convex lens refraction (`12.dp` / `19.dp`) with subtle RGB prism dispersion
 *   (`chromaticAberration = true`) so small floating controls gleam like liquid crystal drops without magnifying text behind them.
 */
enum class GlassSurfaceTier {
    LARGE_PANEL,
    GLASS_GEM
}

/**
 * Unified 5-tier Liquid Glass Material Token hierarchy (IDEA-021 / ISS-155).
 * Single authoritative source of truth across all 4 themes (mint / sky / cream / night):
 * 1. [FLOATING_ISLAND]: Top bars, bottom docks, floating chat composer, navigation islands.
 * 2. [FLOATING_GEM]: Circular orb buttons, floating jump capsules, edge tuck ear tabs (`< |`), tucked message tabs.
 * 3. [FROSTED_SHEET]: Modal sheets (Session Outline, Settings, Project Hub) using quarter-resolution GPU frost.
 * 4. [CONTENT_CARD]: Home hero cards and gossamer chat reading layers (120Hz cached Canvas, no backdrop recursion).
 * 5. [INLAY_CONTROL]: Single-layer translucent tint-fill inlays inside glass chrome (strictly zero second-layer blur/border).
 */
enum class GlassMaterialTier {
    FLOATING_ISLAND,
    FLOATING_GEM,
    FROSTED_SHEET,
    CONTENT_CARD,
    INLAY_CONTROL
}

/**
 * Pure deterministic optical parameter bundle resolved for a ([LiquidGlassStyle], [GlassSurfaceTier], [night]) tuple.
 */
internal data class LiquidGlassOpticalSpec(
    val blurRadiusDp: Float,
    val refractionHeightDp: Float,
    val refractionAmountDp: Float,
    val chromaticAberration: Boolean,
    val bevelWidthDp: Float,
    val highlightWidthDp: Float,
    val highlightBlurDp: Float,
    val highlightAlpha: Float,
    val highlightFalloff: Float,
    val innerShadowRadiusDp: Float
)

/**
 * Authoritative resolved material specification for a ([GlassMaterialTier], [night], [palette]) tuple.
 * Consolidates ISS-148 day Beer-Lambert parameters, zero-regression dark glass parameters,
 * ISS-147 quarter-res frosted sheet veils, and strict Glass-on-Glass prohibition for [GlassMaterialTier.INLAY_CONTROL].
 */
data class GlassMaterialSpec(
    val tier: GlassMaterialTier,
    val night: Boolean,
    val palette: String,
    val style: LiquidGlassStyle?,
    val surfaceTier: GlassSurfaceTier?,
    val usesBackdropSampling: Boolean,
    val allowsSecondLayerBlur: Boolean,
    val blurRadiusDp: Float,
    val refractionHeightDp: Float,
    val refractionAmountDp: Float,
    val chromaticAberration: Boolean,
    val bevelWidthDp: Float,
    val highlightWidthDp: Float,
    val highlightBlurDp: Float,
    val highlightAlpha: Float,
    val highlightFalloff: Float,
    val innerShadowRadiusDp: Float,
    val surfaceCore: Color,
    val accentTint: Color,
    val topSheenAlpha: Float,
    val borderWidthDp: Float,
    val elevationDp: Float,
    val sheetVeilTop: Color,
    val sheetVeilMid: Color,
    val sheetVeilBottom: Color,
    val inlayFill: Color,
    val inlayActiveFill: Color
)

/**
 * Authoritative Kyant optical preset resolver separating large glass panels from compact glass gems.
 */
internal fun resolveLiquidGlassOpticalSpec(
    style: LiquidGlassStyle,
    tier: GlassSurfaceTier,
    night: Boolean,
    chromaticAberrationOverride: Boolean? = null
): LiquidGlassOpticalSpec {
    val base = when (style) {
        LiquidGlassStyle.DOCK -> when (tier) {
            GlassSurfaceTier.LARGE_PANEL -> LiquidGlassOpticalSpec(
                blurRadiusDp = if (night) 9.5f else 16f,
                refractionHeightDp = 14f,
                refractionAmountDp = 22f,
                chromaticAberration = false,
                bevelWidthDp = 4.0f,
                highlightWidthDp = 1.05f,
                highlightBlurDp = 0.35f,
                highlightAlpha = if (night) 0.78f else 0.92f,
                highlightFalloff = 1.24f,
                innerShadowRadiusDp = 5.5f
            )
            GlassSurfaceTier.GLASS_GEM -> LiquidGlassOpticalSpec(
                blurRadiusDp = if (night) 9.5f else 14f,
                refractionHeightDp = 12f,
                refractionAmountDp = 19f,
                chromaticAberration = true,
                bevelWidthDp = 3.0f,
                highlightWidthDp = 1.10f,
                highlightBlurDp = 0.30f,
                highlightAlpha = if (night) 0.84f else 0.96f,
                highlightFalloff = 1.18f,
                innerShadowRadiusDp = 5.0f
            )
        }
        LiquidGlassStyle.ACTIVE_LENS -> when (tier) {
            GlassSurfaceTier.LARGE_PANEL -> LiquidGlassOpticalSpec(
                blurRadiusDp = if (night) 9.0f else 14f,
                refractionHeightDp = 13f,
                refractionAmountDp = 20f,
                chromaticAberration = false,
                bevelWidthDp = 3.5f,
                highlightWidthDp = 1.00f,
                highlightBlurDp = 0.35f,
                highlightAlpha = if (night) 0.80f else 0.94f,
                highlightFalloff = 1.20f,
                innerShadowRadiusDp = 5.0f
            )
            GlassSurfaceTier.GLASS_GEM -> LiquidGlassOpticalSpec(
                blurRadiusDp = if (night) 9.0f else 12f,
                refractionHeightDp = 12f,
                refractionAmountDp = 19f,
                chromaticAberration = true,
                bevelWidthDp = 2.8f,
                highlightWidthDp = 1.05f,
                highlightBlurDp = 0.30f,
                highlightAlpha = if (night) 0.86f else 0.98f,
                highlightFalloff = 1.12f,
                innerShadowRadiusDp = 5.0f
            )
        }
        LiquidGlassStyle.CARD -> LiquidGlassOpticalSpec(
            blurRadiusDp = if (night) 8.5f else 10.0f,
            refractionHeightDp = 10f,
            refractionAmountDp = 18f,
            chromaticAberration = false,
            bevelWidthDp = 3.0f,
            highlightWidthDp = 0.95f,
            highlightBlurDp = 0.35f,
            highlightAlpha = if (night) 0.68f else 0.88f,
            highlightFalloff = 1.30f,
            innerShadowRadiusDp = 4.5f
        )
    }
    return if (chromaticAberrationOverride != null) {
        base.copy(chromaticAberration = chromaticAberrationOverride)
    } else {
        base
    }
}

/**
 * Single authoritative resolver for the 5-tier Liquid Glass Material Token system (IDEA-021).
 * Pure function (triggers zero [GlassProbe] hits) suitable for both UI rendering and deterministic optical tests.
 */
fun resolveGlassMaterialSpec(
    tier: GlassMaterialTier,
    night: Boolean,
    palette: String = "mint",
    uiConfig: UiRemoteConfig = UiRemoteConfig(),
    chromaticAberrationOverride: Boolean? = null
): GlassMaterialSpec {
    val accent = DreamColors.themeAccent(palette, night)
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inlayIdle = if (night) Color.White.copy(alpha = 0.08f) else inkMain.copy(alpha = 0.055f)
    val inlayActive = accent.copy(alpha = if (night) 0.22f else 0.14f)
    val veilTop = DreamColors.frostedSheetTop(night, palette)
    val veilMid = DreamColors.frostedSheetMid(night, palette)
    val veilBot = DreamColors.frostedSheetBottom(night, palette)

    return when (tier) {
        GlassMaterialTier.FLOATING_ISLAND -> {
            val opt = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.DOCK,
                tier = GlassSurfaceTier.LARGE_PANEL,
                night = night,
                chromaticAberrationOverride = chromaticAberrationOverride
            )
            val core = if (night) {
                Color(0xFF060A13).copy(alpha = (uiConfig.nightDockAlpha + 0.04f).coerceAtMost(0.54f))
            } else {
                Color.White.copy(alpha = 0.24f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                style = LiquidGlassStyle.DOCK,
                surfaceTier = GlassSurfaceTier.LARGE_PANEL,
                usesBackdropSampling = true,
                allowsSecondLayerBlur = false,
                blurRadiusDp = opt.blurRadiusDp,
                refractionHeightDp = opt.refractionHeightDp,
                refractionAmountDp = opt.refractionAmountDp,
                chromaticAberration = opt.chromaticAberration,
                bevelWidthDp = opt.bevelWidthDp,
                highlightWidthDp = opt.highlightWidthDp,
                highlightBlurDp = opt.highlightBlurDp,
                highlightAlpha = opt.highlightAlpha,
                highlightFalloff = opt.highlightFalloff,
                innerShadowRadiusDp = opt.innerShadowRadiusDp,
                surfaceCore = core,
                accentTint = accent,
                topSheenAlpha = if (night) 0.065f else 0.16f,
                borderWidthDp = 1.05f,
                elevationDp = if (night) 12f else 14f,
                sheetVeilTop = core,
                sheetVeilMid = core,
                sheetVeilBottom = core,
                inlayFill = inlayIdle,
                inlayActiveFill = inlayActive
            )
        }
        GlassMaterialTier.FLOATING_GEM -> {
            val opt = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.DOCK,
                tier = GlassSurfaceTier.GLASS_GEM,
                night = night,
                chromaticAberrationOverride = chromaticAberrationOverride
            )
            val core = if (night) {
                Color(0xFF060A13).copy(alpha = uiConfig.nightDockAlpha)
            } else {
                Color.White.copy(alpha = 0.18f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                style = LiquidGlassStyle.DOCK,
                surfaceTier = GlassSurfaceTier.GLASS_GEM,
                usesBackdropSampling = true,
                allowsSecondLayerBlur = false,
                blurRadiusDp = opt.blurRadiusDp,
                refractionHeightDp = opt.refractionHeightDp,
                refractionAmountDp = opt.refractionAmountDp,
                chromaticAberration = opt.chromaticAberration,
                bevelWidthDp = opt.bevelWidthDp,
                highlightWidthDp = opt.highlightWidthDp,
                highlightBlurDp = opt.highlightBlurDp,
                highlightAlpha = opt.highlightAlpha,
                highlightFalloff = opt.highlightFalloff,
                innerShadowRadiusDp = opt.innerShadowRadiusDp,
                surfaceCore = core,
                accentTint = accent,
                topSheenAlpha = if (night) 0.095f else 0.22f,
                borderWidthDp = 1.15f,
                elevationDp = if (night) 6f else 5f,
                sheetVeilTop = core,
                sheetVeilMid = core,
                sheetVeilBottom = core,
                inlayFill = inlayIdle,
                inlayActiveFill = inlayActive
            )
        }
        GlassMaterialTier.FROSTED_SHEET -> GlassMaterialSpec(
            tier = tier,
            night = night,
            palette = palette,
            style = null,
            surfaceTier = GlassSurfaceTier.LARGE_PANEL,
            usesBackdropSampling = true,
            allowsSecondLayerBlur = false,
            blurRadiusDp = 20f,
            refractionHeightDp = 0f,
            refractionAmountDp = 0f,
            chromaticAberration = chromaticAberrationOverride ?: false,
            bevelWidthDp = 0f,
            highlightWidthDp = 1.35f,
            highlightBlurDp = 0.35f,
            highlightAlpha = if (night) 0.62f else 0.98f,
            highlightFalloff = 1.35f,
            innerShadowRadiusDp = 0f,
            surfaceCore = veilMid,
            accentTint = accent,
            topSheenAlpha = if (night) 0.16f else 0.44f,
            borderWidthDp = 1.35f,
            elevationDp = 0f,
            sheetVeilTop = veilTop,
            sheetVeilMid = veilMid,
            sheetVeilBottom = veilBot,
            inlayFill = inlayIdle,
            inlayActiveFill = inlayActive
        )
        GlassMaterialTier.CONTENT_CARD -> {
            val opt = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.CARD,
                tier = GlassSurfaceTier.LARGE_PANEL,
                night = night,
                chromaticAberrationOverride = chromaticAberrationOverride
            )
            val core = if (night) {
                Color(0xFF080D18).copy(alpha = uiConfig.nightCardAlpha)
            } else {
                Color.White.copy(alpha = 0.26f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                style = LiquidGlassStyle.CARD,
                surfaceTier = GlassSurfaceTier.LARGE_PANEL,
                usesBackdropSampling = false,
                allowsSecondLayerBlur = false,
                blurRadiusDp = opt.blurRadiusDp,
                refractionHeightDp = opt.refractionHeightDp,
                refractionAmountDp = opt.refractionAmountDp,
                chromaticAberration = opt.chromaticAberration,
                bevelWidthDp = opt.bevelWidthDp,
                highlightWidthDp = opt.highlightWidthDp,
                highlightBlurDp = opt.highlightBlurDp,
                highlightAlpha = opt.highlightAlpha,
                highlightFalloff = opt.highlightFalloff,
                innerShadowRadiusDp = opt.innerShadowRadiusDp,
                surfaceCore = core,
                accentTint = accent,
                topSheenAlpha = if (night) 0.06f else 0.15f,
                borderWidthDp = 0.90f,
                elevationDp = 0f,
                sheetVeilTop = core,
                sheetVeilMid = core,
                sheetVeilBottom = core,
                inlayFill = inlayIdle,
                inlayActiveFill = inlayActive
            )
        }
        GlassMaterialTier.INLAY_CONTROL -> GlassMaterialSpec(
            tier = tier,
            night = night,
            palette = palette,
            style = null,
            surfaceTier = null,
            usesBackdropSampling = false,
            allowsSecondLayerBlur = false,
            blurRadiusDp = 0f,
            refractionHeightDp = 0f,
            refractionAmountDp = 0f,
            chromaticAberration = false,
            bevelWidthDp = 0f,
            highlightWidthDp = 0f,
            highlightBlurDp = 0f,
            highlightAlpha = 0f,
            highlightFalloff = 0f,
            innerShadowRadiusDp = 0f,
            surfaceCore = inlayIdle,
            accentTint = accent,
            topSheenAlpha = 0f,
            borderWidthDp = 0f,
            elevationDp = 0f,
            sheetVeilTop = inlayIdle,
            sheetVeilMid = inlayIdle,
            sheetVeilBottom = inlayIdle,
            inlayFill = inlayIdle,
            inlayActiveFill = inlayActive
        )
    }
}

/**
 * Authoritative gossamer reading-veil constants for de-boxed Liquid Glass AI assistant bubbles (ISS-112).
 * Kept exposed for optical WCAG verification in `LiquidGlassOpticalTest`.
 */
internal object AssistantBubbleOpticalTokens {
    const val DAY_VEIL_TOP_ALPHA = 0.42f
    const val DAY_VEIL_MID_ALPHA = 0.36f
    const val DAY_VEIL_BOTTOM_ALPHA = 0.40f
    const val NIGHT_VEIL_TOP_ALPHA = 0.46f
    const val NIGHT_VEIL_MID_ALPHA = 0.38f
    const val NIGHT_VEIL_BOTTOM_ALPHA = 0.42f
    const val HAIRLINE_STROKE_DP = 0.5f

    fun representativeFill(night: Boolean): Color =
        if (night) Color(0xFF0A101E).copy(alpha = NIGHT_VEIL_MID_ALPHA)
        else Color.White.copy(alpha = DAY_VEIL_MID_ALPHA)
}

/**
 * Unified 5-tier Liquid Glass modifier entrypoint (IDEA-021 / ISS-155).
 * Routes every glass surface through [resolveGlassMaterialSpec] so all 4 themes tune from one spec table:
 * - [GlassMaterialTier.INLAY_CONTROL]: strictly single-layer translucent tint-fill inlay (zero second-layer blur/border).
 * - [GlassMaterialTier.FLOATING_ISLAND] / [GlassMaterialTier.FLOATING_GEM] / [GlassMaterialTier.CONTENT_CARD]:
 *   delegates to hardware/Canvas [liquidGlass] with authoritative tier parameters.
 */
@Composable
fun Modifier.liquidGlassTier(
    tier: GlassMaterialTier,
    shape: Shape,
    night: Boolean,
    palette: String = LocalThemePalette.current,
    tint: Color = Color.Unspecified,
    backdrop: Backdrop? = null,
    active: Boolean = false,
    chromaticAberration: Boolean? = null,
    elevation: Dp = Dp.Unspecified,
    surfaceCore: Color = Color.Unspecified
): Modifier {
    val uiCfg = LocalUiConfig.current
    val spec = resolveGlassMaterialSpec(
        tier = tier,
        night = night,
        palette = palette,
        uiConfig = uiCfg,
        chromaticAberrationOverride = chromaticAberration
    )
    if (tier == GlassMaterialTier.INLAY_CONTROL) {
        val fill = when {
            surfaceCore != Color.Unspecified -> surfaceCore
            active -> spec.inlayActiveFill
            else -> spec.inlayFill
        }
        return this.glassInlay(fill = fill, shape = shape)
    }
    val resolvedTint = if (tint != Color.Unspecified) tint else spec.accentTint
    val resolvedStyle = when {
        active && tier != GlassMaterialTier.CONTENT_CARD -> LiquidGlassStyle.ACTIVE_LENS
        spec.style != null -> spec.style
        else -> LiquidGlassStyle.CARD
    }
    val resolvedSurfaceTier = spec.surfaceTier ?: GlassSurfaceTier.LARGE_PANEL
    val resolvedElevation = if (elevation != Dp.Unspecified) elevation else spec.elevationDp.dp
    return this.liquidGlass(
        shape = shape,
        night = night,
        tint = resolvedTint,
        style = resolvedStyle,
        backdrop = backdrop,
        tier = resolvedSurfaceTier,
        chromaticAberration = chromaticAberration ?: spec.chromaticAberration,
        borderWidth = spec.borderWidthDp.dp,
        elevation = resolvedElevation,
        surfaceCore = surfaceCore,
        palette = palette
    )
}

/**
 * Genuine hardware-accelerated Apple iOS 26 Liquid Glass surface modifier powered by `io.github.kyant0:backdrop`.
 *
 * When a [Backdrop] is provided via [backdrop] (or automatically resolved from [LocalContentBackdrop] for floating
 * DOCK / ACTIVE_LENS chrome), renders real-time GPU effects tiered by [tier]:
 * - [GlassSurfaceTier.LARGE_PANEL]: clean SDF bevel refraction (`14.dp` / `22.dp`), `chromaticAberration = false`
 * - [GlassSurfaceTier.GLASS_GEM]: convex jewel refraction (`12.dp` / `19.dp`), `chromaticAberration = true`
 * - AGSL directional Fresnel [Highlight] rim + [InnerShadow] internal glass depth + [Shadow] elevation
 * - Low-opacity translucent glaze + subtle top dome specular sheen in `onDrawSurface`
 *
 * Falls back cleanly to a high-contrast multi-layer Canvas glass shader when no backdrop is present (e.g. inside Dialogs).
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape,
    night: Boolean,
    tint: Color = Color.Unspecified,
    style: LiquidGlassStyle = LiquidGlassStyle.CARD,
    backdrop: Backdrop? = null,
    tier: GlassSurfaceTier = GlassSurfaceTier.GLASS_GEM,
    chromaticAberration: Boolean? = null,
    borderWidth: Dp = when (style) {
        LiquidGlassStyle.DOCK -> if (tier == GlassSurfaceTier.LARGE_PANEL) 1.05.dp else 1.15.dp
        LiquidGlassStyle.ACTIVE_LENS -> 1.05.dp
        LiquidGlassStyle.CARD -> 0.90.dp
    },
    elevation: Dp = when (style) {
        LiquidGlassStyle.DOCK -> if (night) 12.dp else 14.dp
        LiquidGlassStyle.ACTIVE_LENS -> if (night) 4.dp else 6.dp
        LiquidGlassStyle.CARD -> 0.dp
    },
    surfaceCore: Color = Color.Unspecified,
    palette: String = LocalThemePalette.current
): Modifier {
    if (TRACE_GLASS) GlassProbe.hit("liquidGlass")
    val uiCfg = LocalUiConfig.current
    val materialTier = when (style) {
        LiquidGlassStyle.CARD -> GlassMaterialTier.CONTENT_CARD
        LiquidGlassStyle.DOCK, LiquidGlassStyle.ACTIVE_LENS ->
            if (tier == GlassSurfaceTier.LARGE_PANEL) GlassMaterialTier.FLOATING_ISLAND
            else GlassMaterialTier.FLOATING_GEM
    }
    val materialSpec = resolveGlassMaterialSpec(
        tier = materialTier,
        night = night,
        palette = palette,
        uiConfig = uiCfg,
        chromaticAberrationOverride = chromaticAberration
    )
    val effectiveTint = if (tint != Color.Unspecified && tint.alpha > 0.01f) tint else materialSpec.accentTint
    // Scrolling CARD surfaces use cached Canvas optical glass (120Hz, zero per-frame GPU blur/lens passes),
    // reserving full hardware backdrop refraction for floating DOCK / ACTIVE_LENS chrome unless explicitly requested.
    val resolvedBackdrop = backdrop ?: when (style) {
        LiquidGlassStyle.DOCK -> LocalContentBackdrop.current ?: LocalBgBackdrop.current
        LiquidGlassStyle.ACTIVE_LENS -> LocalContentBackdrop.current ?: LocalBgBackdrop.current
        LiquidGlassStyle.CARD -> null
    }

    if (resolvedBackdrop != null) {
        val dayChrome = !night && style != LiquidGlassStyle.CARD
        val hasTint = effectiveTint != Color.Unspecified && effectiveTint.alpha > 0.01f
        val optical = resolveLiquidGlassOpticalSpec(
            style = style,
            tier = tier,
            night = night,
            chromaticAberrationOverride = chromaticAberration
        )
        val blurRadiusDp = optical.blurRadiusDp.dp * uiCfg.blurScale
        val refractHeightDp = optical.refractionHeightDp.dp * uiCfg.refractionScale
        val refractAmountDp = optical.refractionAmountDp.dp * uiCfg.refractionScale

        val glassSurfaceColor = when (style) {
            LiquidGlassStyle.DOCK, LiquidGlassStyle.CARD -> materialSpec.surfaceCore
            LiquidGlassStyle.ACTIVE_LENS -> when {
                hasTint && night -> effectiveTint.copy(alpha = 0.24f)
                hasTint && !night -> effectiveTint.copy(alpha = 0.18f)
                night -> Color.White.copy(alpha = 0.14f)
                else -> Color.White.copy(alpha = 0.44f)
            }
        }

        val core = if (surfaceCore != Color.Unspecified) surfaceCore else if (hasTint && style != LiquidGlassStyle.ACTIVE_LENS) {
            effectiveTint.copy(alpha = if (night) 0.085f else 0.075f).compositeOver(glassSurfaceColor)
        } else glassSurfaceColor

        val topSheenAlpha = when (style) {
            LiquidGlassStyle.DOCK, LiquidGlassStyle.CARD -> materialSpec.topSheenAlpha
            LiquidGlassStyle.ACTIVE_LENS -> if (night) 0.11f else 0.26f
        }

        // Crisp Apple iOS 26 directional specular catchlight: thin, sharp, tinted harmoniously in night mode.
        val highlightColor = when {
            style == LiquidGlassStyle.ACTIVE_LENS && hasTint && night -> lerp(Color.White, effectiveTint, 0.28f)
            hasTint && night -> lerp(Color.White, effectiveTint, 0.16f)
            else -> Color.White
        }
        val highlightSpec = Highlight(
            width = optical.highlightWidthDp.dp,
            blurRadius = optical.highlightBlurDp.dp,
            alpha = (optical.highlightAlpha * (if (night) uiCfg.nightHighlightAlpha else 1f)).coerceIn(0f, 1f),
            style = HighlightStyle.Default(
                color = highlightColor,
                blendMode = BlendMode.Plus,
                angle = 45f,
                falloff = optical.highlightFalloff
            )
        )

        val shadowSpec = if (elevation > 0.dp) {
            Shadow(
                radius = elevation * 1.40f,
                offset = DpOffset(0.dp, (elevation * 0.40f).coerceAtMost(6.5.dp)),
                color = if (night) Color.Black.copy(alpha = 0.58f) else Color(0xFF0A192F).copy(alpha = 0.13f)
            )
        } else null

        val innerShadowSpec = InnerShadow(
            radius = optical.innerShadowRadiusDp.dp,
            offset = DpOffset(0.dp, 0.75.dp),
            color = Color.White.copy(alpha = if (night) 0.055f else 0.14f)
        )

        val frame = this
            .drawBackdrop(
                backdrop = resolvedBackdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(blurRadiusDp.toPx())
                    // Clamp refraction height on ultra-narrow tabs (e.g. 28-30dp side ears) so lens bevels
                    // never collapse past half-width, while leaving standard 36dp+ orbs/bars untouched.
                    val safeRefractHeight = minOf(refractHeightDp.toPx(), size.minDimension * 0.44f).coerceAtLeast(1f)
                    lens(
                        refractionHeight = safeRefractHeight,
                        refractionAmount = refractAmountDp.toPx(),
                        depthEffect = true,
                        chromaticAberration = optical.chromaticAberration
                    )
                },
                highlight = { if (dayChrome) null else highlightSpec },
                shadow = { shadowSpec },
                innerShadow = { if (dayChrome) null else innerShadowSpec },
                onDrawSurface = {
                    if (dayChrome) return@drawBackdrop
                    drawRect(core)
                    // Delicate top-dome skylight reflection fading cleanly to transparent (zero bottom color band)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = topSheenAlpha),
                            0.20f to Color.White.copy(alpha = topSheenAlpha * 0.14f),
                            0.45f to Color.Transparent,
                            1.00f to Color.Transparent
                        )
                    )
                }
            )
            .clip(shape)
        return if (dayChrome) frame.dayGlassSurface(
            shape, effectiveTint, style == LiquidGlassStyle.ACTIVE_LENS, surfaceCore, optical.bevelWidthDp.dp
        ) else frame
    }

    return this.liquidGlassCardLite(
        shape = shape,
        night = night,
        tint = effectiveTint,
        style = style,
        borderWidth = borderWidth,
        elevation = elevation,
        tier = tier,
        surfaceCore = surfaceCore,
        nightCardAlpha = uiCfg.nightCardAlpha
    )
}

/**
 * Lightweight 120Hz cached Canvas crystal card surface (zero per-frame GPU backdrop recursion).
 * Renders a clean, airy translucent glaze with a thin, razor-sharp 45° specular rim catchlight
 * and zero wide foggy border bands eating into card padding.
 */
fun Modifier.liquidGlassCardLite(
    shape: Shape,
    night: Boolean,
    tint: Color = Color.Unspecified,
    style: LiquidGlassStyle = LiquidGlassStyle.CARD,
    borderWidth: Dp = 0.90.dp,
    elevation: Dp = 0.dp,
    nightCardAlpha: Float = 0.48f,
    surfaceCore: Color = Color.Unspecified,
    tier: GlassSurfaceTier = GlassSurfaceTier.GLASS_GEM
): Modifier {
    if (TRACE_GLASS) GlassProbe.hit("liquidGlassCardLite")
    val shadowMod = if (elevation > 0.dp) {
        val ambient = if (night) Color.Black.copy(alpha = 0.54f)
        else if (tint != Color.Unspecified) tint.copy(alpha = 0.14f)
        else Color(0xFF0A192F).copy(alpha = 0.10f)
        val spot = if (night) Color.Black.copy(alpha = 0.68f)
        else if (tint != Color.Unspecified) tint.copy(alpha = 0.20f)
        else Color(0xFF0A192F).copy(alpha = 0.14f)
        this.shadow(elevation = elevation, shape = shape, ambientColor = ambient, spotColor = spot, clip = false)
    } else {
        this
    }

    if (!night && style != LiquidGlassStyle.CARD) {
        val optical = resolveLiquidGlassOpticalSpec(style, tier, night)
        return shadowMod.clip(shape).dayGlassSurface(
            shape, tint, style == LiquidGlassStyle.ACTIVE_LENS, surfaceCore, optical.bevelWidthDp.dp
        )
    }

    return shadowMod
        .clip(shape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = shape.createOutline(size, layoutDirection, this)
            val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
            val nightBase = nightCardAlpha.coerceIn(0.38f, 0.60f)

            val bodyBrush = if (surfaceCore != Color.Unspecified) {
                Brush.verticalGradient(0.0f to surfaceCore, 1.0f to surfaceCore)
            } else {
                when (style) {
                    LiquidGlassStyle.CARD -> if (night) {
                        Brush.verticalGradient(
                            0.00f to Color(0xFF101829).copy(alpha = (nightBase + 0.04f).coerceAtMost(0.60f)),
                            0.52f to Color(0xFF080D18).copy(alpha = (nightBase - 0.04f).coerceAtLeast(0.36f)),
                            1.00f to Color(0xFF0B1221).copy(alpha = nightBase)
                        )
                    } else {
                        val dayCardBottom = if (hasTint) lerp(Color.White, tint, 0.045f) else Color(0xFFF8FAFC)
                        Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = 0.44f),
                            0.50f to Color.White.copy(alpha = 0.30f),
                            1.00f to dayCardBottom.copy(alpha = 0.38f)
                        )
                    }
                    LiquidGlassStyle.DOCK -> if (night) {
                        Brush.verticalGradient(
                            0.00f to Color(0xFF101829).copy(alpha = 0.60f),
                            0.50f to Color(0xFF080D18).copy(alpha = 0.50f),
                            1.00f to Color(0xFF0C1322).copy(alpha = 0.56f)
                        )
                    } else {
                        val dayDockBottom = if (hasTint) lerp(Color.White, tint, 0.045f) else Color(0xFFF8FAFC)
                        Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = 0.40f),
                            0.50f to Color.White.copy(alpha = 0.28f),
                            1.00f to dayDockBottom.copy(alpha = 0.36f)
                        )
                    }
                    LiquidGlassStyle.ACTIVE_LENS -> when {
                        hasTint && night -> Brush.verticalGradient(
                            0.00f to tint.copy(alpha = 0.26f),
                            1.00f to tint.copy(alpha = 0.16f)
                        )
                        hasTint && !night -> Brush.verticalGradient(
                            0.00f to tint.copy(alpha = 0.18f),
                            1.00f to tint.copy(alpha = 0.11f)
                        )
                        night -> Brush.verticalGradient(
                            0.00f to Color(0xFF1B2639).copy(alpha = 0.74f),
                            1.00f to Color(0xFF121A2A).copy(alpha = 0.66f)
                        )
                        else -> Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = 0.72f),
                            1.00f to Color.White.copy(alpha = 0.60f)
                        )
                    }
                }
            }

            val auraBrush = if (hasTint && surfaceCore == Color.Unspecified && style != LiquidGlassStyle.ACTIVE_LENS) {
                Brush.radialGradient(
                    colors = listOf(tint.copy(alpha = if (night) 0.13f else 0.10f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.10f),
                    radius = maxOf(w, h) * 0.78f
                )
            } else null

            // Whisper-clean top skylight sheen that decays quickly to transparent (zero milky fog or bottom strip)
            val sheenAlpha = when (style) {
                LiquidGlassStyle.DOCK -> if (night) 0.10f else 0.26f
                LiquidGlassStyle.ACTIVE_LENS -> if (night) 0.12f else 0.30f
                LiquidGlassStyle.CARD -> if (night) 0.075f else 0.22f
            }
            val topSheenBrush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = sheenAlpha),
                0.22f to Color.White.copy(alpha = sheenAlpha * 0.14f),
                0.46f to Color.Transparent,
                1.00f to Color.Transparent
            )

            // Restrained hierarchy: floating DOCK/ACTIVE_LENS keep 100% crisp Fresnel catchlight,
            // while scrolling CARD surfaces step back to a refined 58% whisper rim (P-1S8).
            val rimScale = if (style == LiquidGlassStyle.CARD) 0.58f else 1.0f
            val rimTint = if (hasTint) tint.copy(alpha = 0.34f * rimScale)
            else Color(0xFF93C5FD).copy(alpha = (if (night) 0.16f else 0.20f) * rimScale)
            val rimTail = if (hasTint) lerp(Color.White, tint, if (night) 0.28f else 0.22f)
                .copy(alpha = (if (night) 0.30f else 0.64f) * rimScale)
            else Color.White.copy(alpha = (if (night) 0.22f else 0.56f) * rimScale)
            val rimBrush = Brush.linearGradient(
                0.00f to Color.White.copy(alpha = (if (night) 0.42f else 0.90f) * rimScale),
                0.32f to rimTint,
                0.70f to Color.White.copy(alpha = (if (night) 0.09f else 0.24f) * rimScale),
                1.00f to rimTail,
                start = Offset(0f, 0f),
                end = Offset(w * 0.92f, h)
            )
            val topHairlineBrush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = (if (night) 0.24f else 0.72f) * rimScale),
                0.16f to Color.Transparent,
                1.00f to Color.Transparent
            )
            val strokePx = borderWidth.coerceIn(0.65.dp, 1.05.dp).toPx()
            val topHairlinePx = 0.5.dp.toPx()

            onDrawWithContent {
                drawOutline(outline = outline, brush = bodyBrush)
                if (auraBrush != null) drawOutline(outline = outline, brush = auraBrush)
                drawOutline(outline = outline, brush = topSheenBrush)
                drawContent()
                drawOutline(outline = outline, brush = topHairlineBrush, style = Stroke(width = topHairlinePx))
                drawOutline(outline = outline, brush = rimBrush, style = Stroke(width = strokePx))
            }
        }
}

/**
 * Editorial 120Hz Liquid Glass bubble surface for chat streams (ISS-112 Apple HIG Hierarchy):
 * - **User bubbles**: sculpted translucent jewel-tinted sapphire/accent liquid capsule with curved dome
 *   specular sheen and crisp white typography — unmistakable visual anchor.
 * - **Assistant bubbles**: de-boxed **crystalline gossamer reading veil** (`0.5.dp` whisper hairline,
 *   zero dark bottom card shadow, zero heavy double bevel) so the organic AGSL silk backdrop softly breathes
 *   through long prose while strictly maintaining `inkPrimary >= 7.0:1` & `inkSecondary >= 4.5:1` WCAG contrast.
 */
fun Modifier.chatBubbleGlass(
    shape: Shape,
    night: Boolean,
    isUser: Boolean,
    accent: Color,
    highlighted: Boolean = false
): Modifier = run {
    if (TRACE_GLASS) GlassProbe.hit("chatBubbleGlass")
    this
        .clip(shape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = shape.createOutline(size, layoutDirection, this)
            val resolvedAccent = if (accent != Color.Unspecified && accent.alpha > 0.01f) accent else Color(0xFF1A6CF0)

            val fillBrush = when {
                isUser && night -> {
                    val topCol = lerp(resolvedAccent, Color(0xFF0A1428), 0.14f).copy(alpha = 0.84f)
                    val botCol = lerp(resolvedAccent, Color(0xFF060C1A), 0.30f).copy(alpha = 0.91f)
                    Brush.linearGradient(
                        0.0f to topCol,
                        1.0f to botCol,
                        start = Offset(0f, 0f),
                        end = Offset(w, h)
                    )
                }
                isUser && !night -> {
                    val topCol = lerp(resolvedAccent, Color(0xFF091526), 0.08f).copy(alpha = 0.85f)
                    val botCol = lerp(resolvedAccent, Color(0xFF050B16), 0.22f).copy(alpha = 0.92f)
                    Brush.linearGradient(
                        0.0f to topCol,
                        1.0f to botCol,
                        start = Offset(0f, 0f),
                        end = Offset(w, h)
                    )
                }
                // De-boxed smoked obsidian gossamer reading veil (Night)
                night -> Brush.verticalGradient(
                    0.00f to Color(0xFF0E1629).copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_TOP_ALPHA),
                    0.50f to Color(0xFF080E1B).copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_MID_ALPHA),
                    1.00f to Color(0xFF0B1324).copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_BOTTOM_ALPHA)
                )
                // De-boxed crystalline gossamer reading veil (Day)
                else -> Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_TOP_ALPHA),
                    0.50f to Color.White.copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_MID_ALPHA),
                    1.00f to Color(0xFFF6FAFF).copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_BOTTOM_ALPHA)
                )
            }

            val highlightWashBrush = when {
                highlighted -> Brush.linearGradient(
                    0.0f to resolvedAccent.copy(alpha = if (night) 0.32f else 0.20f),
                    1.0f to resolvedAccent.copy(alpha = if (night) 0.14f else 0.08f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                isUser -> Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (night) 0.26f else 0.32f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.18f, h * 0.04f),
                    radius = maxOf(w, h) * 0.80f
                )
                else -> null
            }

            val topSheenBrush = if (isUser) {
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.24f else 0.30f),
                    0.24f to Color.White.copy(alpha = 0.03f),
                    0.78f to Color.Transparent,
                    1.00f to Color.White.copy(alpha = if (night) 0.10f else 0.14f)
                )
            } else {
                // Feather-light editorial skylight kiss along the top edge (recessive, never glossy plastic)
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.065f else 0.18f),
                    0.18f to Color.Transparent,
                    1.00f to Color.Transparent
                )
            }

            val borderWidthPx = when {
                highlighted -> 1.6.dp.toPx()
                isUser -> 1.05.dp.toPx()
                else -> AssistantBubbleOpticalTokens.HAIRLINE_STROKE_DP.dp.toPx()
            }
            val rimBrush = when {
                highlighted -> Brush.linearGradient(
                    0.0f to resolvedAccent.copy(alpha = 0.95f),
                    1.0f to resolvedAccent.copy(alpha = 0.68f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                isUser -> Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.56f else 0.68f),
                    0.45f to Color.White.copy(alpha = if (night) 0.24f else 0.28f),
                    1.00f to Color.White.copy(alpha = if (night) 0.14f else 0.22f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                // Gossamer 0.5dp hairline: soft skylight top fading gently into airy transparency (zero dark box shadow)
                night -> Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.18f),
                    0.45f to Color.White.copy(alpha = 0.09f),
                    1.00f to Color.White.copy(alpha = 0.04f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                else -> Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.66f),
                    0.48f to Color.White.copy(alpha = 0.34f),
                    1.00f to Color.White.copy(alpha = 0.18f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            }

            // Inner bevel reserved strictly for jewel-like User capsules; AI reading layer stays cleanly de-boxed
            val innerBevelBrush = if (isUser && !highlighted) {
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = 0.42f),
                    0.26f to Color.White.copy(alpha = 0.05f),
                    1.00f to Color.Transparent
                )
            } else null
            val innerBevelStrokePx = 0.65.dp.toPx()

            onDrawWithContent {
                drawOutline(outline = outline, brush = fillBrush)
                if (highlightWashBrush != null) {
                    drawOutline(outline = outline, brush = highlightWashBrush)
                }
                drawOutline(outline = outline, brush = topSheenBrush)
                drawContent()
                if (innerBevelBrush != null) {
                    drawOutline(outline = outline, brush = innerBevelBrush, style = Stroke(width = innerBevelStrokePx))
                }
                drawOutline(outline = outline, brush = rimBrush, style = Stroke(width = borderWidthPx))
            }
        }
}

/**
 * Curved specular top bezel & subtle downward glass sheen for bottom sheets.
 * Draws strictly within the exact ContinuousRoundedRectangle outline so zero rectangular bleed
 * can ever appear outside rounded top corners.
 */
fun Modifier.liquidGlassSheetOverlay(
    cornerRadius: Dp,
    night: Boolean,
    accent: Color,
    shape: Shape = ContinuousRoundedRectangle(
        topStart = cornerRadius,
        topEnd = cornerRadius,
        bottomStart = 0.dp,
        bottomEnd = 0.dp
    ),
    topSheenAlpha: Float = if (night) 0.16f else 0.44f,
    rimHighlightAlpha: Float = if (night) 0.62f else 0.98f
): Modifier = run {
    if (TRACE_GLASS) GlassProbe.hit("liquidGlassSheetOverlay")
    drawWithCache {
        val h = size.height.coerceAtLeast(1f)
        val outline = shape.createOutline(size, layoutDirection, this)
        val sheenH = minOf(h, 240.dp.toPx())
        val sheenStop = (sheenH / h).coerceIn(0.05f, 1f)
        val bevelBandStop = (minOf(h, 14.dp.toPx()) / h).coerceIn(0.01f, 0.18f)

        val topSheen = Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = topSheenAlpha),
            bevelBandStop to Color.White.copy(alpha = topSheenAlpha * 0.42f),
            (sheenStop * 0.42f) to accent.copy(alpha = if (night) 0.08f else 0.05f),
            sheenStop to Color.Transparent,
            1.0f to Color.Transparent
        )
        val rimFadeStop = ((cornerRadius.toPx() * 1.8f) / h).coerceIn(0.04f, 0.38f)
        val topArchRim = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = rimHighlightAlpha),
            (rimFadeStop * 0.45f) to accent.copy(alpha = if (night) 0.34f else 0.34f),
            rimFadeStop to Color.Transparent,
            1.00f to Color.Transparent
        )
        val innerCatchlight = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (night) 0.30f else 0.84f),
            (rimFadeStop * 0.32f) to Color.Transparent,
            1.00f to Color.Transparent
        )
        val strokePx = 1.35.dp.toPx()
        val innerPx = 0.65.dp.toPx()

        onDrawWithContent {
            drawOutline(outline = outline, brush = topSheen)
            drawContent()
            drawOutline(outline = outline, brush = innerCatchlight, style = Stroke(width = innerPx))
            drawOutline(outline = outline, brush = topArchRim, style = Stroke(width = strokePx))
        }
    }
}
