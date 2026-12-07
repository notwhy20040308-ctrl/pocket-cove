package com.lumi.agentpocket

import android.os.Build
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.toArgb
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
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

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
                Color(0xFF060A12).copy(alpha = (uiConfig.nightDockAlpha + 0.12f).coerceAtMost(0.62f))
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
                topSheenAlpha = if (night) 0.032f else 0.16f,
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
    if (!isGlassRenderingEnabled()) return this
    val uiCfg = LocalUiConfig.current
    val spec = remember(tier, night, palette, uiCfg, chromaticAberration) {
        resolveGlassMaterialSpec(
            tier = tier,
            night = night,
            palette = palette,
            uiConfig = uiCfg,
            chromaticAberrationOverride = chromaticAberration
        )
    }
    if (tier == GlassMaterialTier.INLAY_CONTROL) {
        val fill = when {
            surfaceCore != Color.Unspecified -> surfaceCore
            active -> spec.inlayActiveFill
            else -> spec.inlayFill
        }
        return this.glassInlay(fill = fill, shape = shape)
    }
    val unifiedLevel = when (tier) {
        GlassMaterialTier.FLOATING_ISLAND,
        GlassMaterialTier.FLOATING_GEM -> UnifiedGlassLevel.CHROME
        GlassMaterialTier.FROSTED_SHEET -> UnifiedGlassLevel.MODAL
        GlassMaterialTier.CONTENT_CARD,
        GlassMaterialTier.INLAY_CONTROL -> UnifiedGlassLevel.SURFACE
    }
    val resolvedTint = if (tint != Color.Unspecified) tint else spec.accentTint
    return this.unifiedGlassSurface(
        level = unifiedLevel,
        shape = shape,
        night = night,
        palette = palette,
        accent = resolvedTint,
        emphasized = active,
    )
}

@Composable
internal fun isGlassRenderingEnabled(): Boolean =
    LocalPocketSkinTokens.current.floatingChrome &&
        LocalGlassRenderMode.current != PocketGlassRenderMode.ZERO_GLASS &&
        LocalRenderPolicy.current.glassRenderMode != PocketGlassRenderMode.ZERO_GLASS

private fun glassElevationWithinBudget(
    elevation: Dp,
    tier: GlassSurfaceTier,
    allowLargeShadow: Boolean,
): Dp = when {
    allowLargeShadow -> elevation
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> 0.dp
    tier == GlassSurfaceTier.LARGE_PANEL -> 0.dp
    else -> elevation.coerceAtMost(2.dp)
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
    if (!isGlassRenderingEnabled()) return this
    if (TRACE_GLASS) GlassProbe.hit("liquidGlass")
    // Route all content cards (Home platform cards, account panels, etc.) through the single
    // sculpted cut-crystal UnifiedGlassSurface(SURFACE) engine so cards share unified shadow,
    // 2-layer Fresnel refraction bevel, and clean crystalline depth instead of flat pastel tints.
    if (style == LiquidGlassStyle.CARD && surfaceCore == Color.Unspecified) {
        return this.unifiedGlassSurface(
            level = UnifiedGlassLevel.SURFACE,
            shape = shape,
            night = night,
            palette = palette,
            accent = tint,
            emphasized = false,
        )
    }
    val uiCfg = LocalUiConfig.current
    val materialTier = when (style) {
        LiquidGlassStyle.CARD -> GlassMaterialTier.CONTENT_CARD
        LiquidGlassStyle.DOCK, LiquidGlassStyle.ACTIVE_LENS ->
            if (tier == GlassSurfaceTier.LARGE_PANEL) GlassMaterialTier.FLOATING_ISLAND
            else GlassMaterialTier.FLOATING_GEM
    }
    val materialSpec = remember(materialTier, night, palette, uiCfg, chromaticAberration) {
        resolveGlassMaterialSpec(
            tier = materialTier,
            night = night,
            palette = palette,
            uiConfig = uiCfg,
            chromaticAberrationOverride = chromaticAberration
        )
    }
    val effectiveTint = if (tint != Color.Unspecified && tint.alpha > 0.01f) tint else materialSpec.accentTint
    val renderPolicy = LocalRenderPolicy.current
    // Scrolling CARD surfaces use cached Canvas optical glass (120Hz, zero per-frame GPU blur/lens passes),
    // reserving full hardware backdrop refraction for floating DOCK / ACTIVE_LENS chrome in FULL_OPTICAL mode.
    val resolvedBackdrop = if (!canCaptureGlassBackdrop() || style == LiquidGlassStyle.CARD) {
        null
    } else {
        backdrop ?: (LocalContentBackdrop.current ?: LocalBgBackdrop.current)
    }

    if (resolvedBackdrop != null) {
        val dayChrome = !night && style != LiquidGlassStyle.CARD
        val hasTint = effectiveTint != Color.Unspecified && effectiveTint.alpha > 0.01f
        val optical = remember(style, tier, night, chromaticAberration) {
            resolveLiquidGlassOpticalSpec(
                style = style,
                tier = tier,
                night = night,
                chromaticAberrationOverride = chromaticAberration
            )
        }
        val isQualityFirst = renderPolicy.tier == RenderPerformanceTier.QUALITY_FIRST
        val isTabletDownscale = renderPolicy.tabletDownscaleOptical
        val effectiveBlurScale = uiCfg.blurScale * when {
            isTabletDownscale -> 0.62f
            isQualityFirst -> 1f
            else -> 0.85f
        }
        val blurRadiusDp = optical.blurRadiusDp.dp * effectiveBlurScale
        val effectiveRefractionScale = uiCfg.refractionScale * if (isTabletDownscale) 0.78f else 1f
        val refractHeightDp = optical.refractionHeightDp.dp * effectiveRefractionScale
        val refractAmountDp = optical.refractionAmountDp.dp * effectiveRefractionScale

        val glassSurfaceColor = when (style) {
            LiquidGlassStyle.DOCK, LiquidGlassStyle.CARD -> materialSpec.surfaceCore
            LiquidGlassStyle.ACTIVE_LENS -> when {
                hasTint && night -> effectiveTint.copy(alpha = 0.24f)
                hasTint && !night -> effectiveTint.copy(alpha = 0.18f)
                night -> Color.White.copy(alpha = 0.14f)
                else -> Color.White.copy(alpha = 0.44f)
            }
        }

        val rawCore = if (surfaceCore != Color.Unspecified) surfaceCore else if (hasTint && style != LiquidGlassStyle.ACTIVE_LENS) {
            effectiveTint.copy(alpha = if (night) 0.085f else 0.075f).compositeOver(glassSurfaceColor)
        } else glassSurfaceColor
        val maxDayVeilAlpha = if (isTabletDownscale) 0.48f else 0.44f
        val maxNightVeilAlpha = if (isTabletDownscale) 0.64f else 0.62f
        val core = rawCore.copy(alpha = rawCore.alpha.coerceAtMost(if (night) maxNightVeilAlpha else maxDayVeilAlpha))

        val topSheenAlpha = when (style) {
            LiquidGlassStyle.DOCK, LiquidGlassStyle.CARD -> materialSpec.topSheenAlpha
            LiquidGlassStyle.ACTIVE_LENS -> if (night) 0.06f else 0.26f
        }

        // Restrained silver-slate specular edge in night mode (avoids harsh neon-white BlendMode.Plus outlines).
        val highlightColor = when {
            style == LiquidGlassStyle.ACTIVE_LENS && hasTint && night -> lerp(Color(0xFFC8D6E8), effectiveTint, 0.26f)
            hasTint && night -> lerp(Color(0xFFC8D6E8), effectiveTint, 0.14f)
            night -> Color(0xFFC8D6E8)
            else -> Color.White
        }
        val nightHighlightDamp = if (night) 0.40f else 1f
        val highlightAlpha = (optical.highlightAlpha * nightHighlightDamp * (if (night) uiCfg.nightHighlightAlpha else 1f)).coerceIn(0f, 1f)
        val highlightSpec = remember(optical, highlightAlpha, highlightColor, night) {
            Highlight(
                width = (if (night) optical.highlightWidthDp * 0.80f else optical.highlightWidthDp).dp,
                blurRadius = optical.highlightBlurDp.dp,
                alpha = highlightAlpha,
                style = HighlightStyle.Default(
                    color = highlightColor,
                    blendMode = if (night) BlendMode.SrcOver else BlendMode.Plus,
                    angle = 45f,
                    falloff = optical.highlightFalloff
                )
            )
        }

        val effectiveElevation = glassElevationWithinBudget(elevation, tier, renderPolicy.allowLargeShadow)
        val shadowSpec = remember(effectiveElevation, night) {
            if (effectiveElevation > 0.dp) {
                Shadow(
                    radius = effectiveElevation * 1.40f,
                    offset = DpOffset(0.dp, (effectiveElevation * 0.40f).coerceAtMost(6.5.dp)),
                    color = if (night) Color.Black.copy(alpha = 0.58f) else Color(0xFF0A192F).copy(alpha = 0.13f)
                )
            } else null
        }

        val innerShadowSpec = remember(optical.innerShadowRadiusDp, night) {
            InnerShadow(
                radius = optical.innerShadowRadiusDp.dp,
                offset = DpOffset(0.dp, 0.75.dp),
                color = Color.White.copy(alpha = if (night) 0.055f else 0.14f)
            )
        }

        val topSheenBrush = if (dayChrome) null else remember(topSheenAlpha) {
            Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = topSheenAlpha),
                0.20f to Color.White.copy(alpha = topSheenAlpha * 0.14f),
                0.45f to Color.Transparent,
                1.00f to Color.Transparent
            )
        }

        val frame = this
            .drawBackdrop(
                backdrop = resolvedBackdrop,
                shape = { shape },
                effects = {
                    if (!night) vibrancy()
                    blur(blurRadiusDp.toPx())
                    val safeRefractHeight = minOf(refractHeightDp.toPx(), size.minDimension * 0.44f).coerceAtLeast(1f)
                    lens(
                        refractionHeight = safeRefractHeight,
                        refractionAmount = refractAmountDp.toPx(),
                        depthEffect = !isTabletDownscale,
                        chromaticAberration = optical.chromaticAberration && isQualityFirst && !isTabletDownscale
                    )
                },
                highlight = { if (dayChrome) null else highlightSpec },
                shadow = { shadowSpec },
                innerShadow = { if (dayChrome) null else innerShadowSpec },
                onDrawSurface = {
                    if (topSheenBrush == null) return@drawBackdrop
                    drawRect(core)
                    drawRect(topSheenBrush)
                }
            )
            .clip(shape)
        return if (dayChrome) {
            val meniscus = remember(shape, effectiveTint, style, surfaceCore, optical.bevelWidthDp, maxDayVeilAlpha, isTabletDownscale) {
                Modifier.dayGlassSurface(
                    shape = shape,
                    tint = effectiveTint,
                    active = style == LiquidGlassStyle.ACTIVE_LENS,
                    surfaceCore = surfaceCore,
                    bevel = optical.bevelWidthDp.dp,
                    maxLiveVeilAlpha = maxDayVeilAlpha,
                    reducedBevelBands = isTabletDownscale,
                )
            }
            frame.then(meniscus)
        } else frame
    }

    // Real-time quarter-resolution hardware RenderEffect Liquid Glass for API 31-32 & BALANCED tablets (IDEA-046).
    val downsampledBackdrop = if (style != LiquidGlassStyle.CARD && renderPolicy.allowDownsampledOpticalBackdrop) {
        LocalDownsampledBackdrop.current
    } else {
        null
    }
    if (downsampledBackdrop != null) {
        return this.drawDownsampledLiquidGlass(
            backdrop = downsampledBackdrop,
            shape = shape,
            night = night,
            tint = effectiveTint,
            style = style,
            surfaceCore = surfaceCore,
            borderWidth = borderWidth,
            fallbackCornerDp = if (tier == GlassSurfaceTier.LARGE_PANEL) 24.dp else 18.dp,
        )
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
@Composable
fun Modifier.liquidGlassCardLite(
    shape: Shape,
    night: Boolean,
    tint: Color = Color.Unspecified,
    style: LiquidGlassStyle = LiquidGlassStyle.CARD,
    borderWidth: Dp = 0.90.dp,
    elevation: Dp = 0.dp,
    nightCardAlpha: Float = 0.48f,
    surfaceCore: Color = Color.Unspecified,
    tier: GlassSurfaceTier = GlassSurfaceTier.GLASS_GEM,
    lightweightFrost: Boolean = false
): Modifier {
    if (!isGlassRenderingEnabled()) return this
    if (TRACE_GLASS) GlassProbe.hit("liquidGlassCardLite")
    val policy = LocalRenderPolicy.current
    val frost = lightweightFrost || !canCaptureGlassBackdrop()
    val highDetailStatic = policy.highDetailStaticTexture
    val elevationWithinBudget = glassElevationWithinBudget(elevation, tier, policy.allowLargeShadow)
    val surface = remember(
        shape, night, tint, style, borderWidth, elevationWithinBudget, nightCardAlpha,
        surfaceCore, tier, frost, highDetailStatic
    ) {
        Modifier.cachedGlassCardSurface(
            shape, night, tint, style, borderWidth, elevationWithinBudget, nightCardAlpha,
            surfaceCore, tier, frost, highDetailStatic
        )
    }
    return then(surface)
}

private fun Modifier.cachedGlassCardSurface(
    shape: Shape,
    night: Boolean,
    tint: Color,
    style: LiquidGlassStyle,
    borderWidth: Dp,
    elevation: Dp,
    nightCardAlpha: Float,
    surfaceCore: Color,
    tier: GlassSurfaceTier,
    lightweightFrost: Boolean,
    highDetailStaticTexture: Boolean,
): Modifier {
    val fastShape = resolveFastGlassShape(
        shape = shape,
        fallbackCornerDp = if (tier == GlassSurfaceTier.LARGE_PANEL) 22.dp else 18.dp,
    )
    val shadowMod = if (elevation > 0.dp) {
        val shadowColor = if (night) Color.Black.copy(alpha = 0.36f)
        else if (tint != Color.Unspecified) lerp(Color(0xFF0A192F), tint, 0.25f).copy(alpha = 0.13f)
        else Color(0xFF0A192F).copy(alpha = 0.11f)
        this.exteriorDropShadow(
            shape = fastShape,
            blurDp = (elevation * 1.45f).coerceIn(6.dp, 20.dp),
            offsetYDp = (elevation * 0.40f).coerceIn(2.dp, 6.dp),
            color = shadowColor,
        )
    } else {
        this
    }

    // Pure Canvas path has no live backdrop behind it, so non-CARD surfaces always use frosted veil opacity.
    val effectiveLightweight = lightweightFrost || style != LiquidGlassStyle.CARD
    if (!night && style != LiquidGlassStyle.CARD) {
        val optical = resolveLiquidGlassOpticalSpec(style, tier, night)
        return shadowMod.clip(fastShape).dayGlassSurface(
            shape = fastShape,
            tint = tint,
            active = style == LiquidGlassStyle.ACTIVE_LENS,
            surfaceCore = surfaceCore,
            bevel = optical.bevelWidthDp.dp,
            lightweight = effectiveLightweight,
            highDetailStaticTexture = highDetailStaticTexture,
        )
    }

    return shadowMod
        .clip(fastShape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
            val nightBase = nightCardAlpha.coerceIn(0.38f, 0.60f)
            val boostFrostedChrome = effectiveLightweight && style != LiquidGlassStyle.CARD

            val bodyBrush = if (surfaceCore != Color.Unspecified) {
                if (boostFrostedChrome) {
                    val baseRgb = surfaceCore.copy(alpha = 1f)
                    val isModalShield = surfaceCore.alpha >= 0.85f
                    val topA = if (isModalShield) 0.94f else if (night) 0.88f else 0.90f
                    val midA = if (isModalShield) 0.92f else if (night) 0.84f else 0.86f
                    val botA = if (isModalShield) 0.94f else if (night) 0.86f else 0.88f
                    val topColor = if (night) {
                        lerp(baseRgb, Color(0xFF182236), 0.20f).copy(alpha = topA)
                    } else {
                        lerp(baseRgb, Color.White, 0.30f).copy(alpha = topA)
                    }
                    val midColor = baseRgb.copy(alpha = midA)
                    val botColor = if (hasTint) {
                        lerp(baseRgb, tint.copy(alpha = 1f), if (night) 0.06f else 0.06f).copy(alpha = botA)
                    } else {
                        baseRgb.copy(alpha = botA)
                    }
                    Brush.verticalGradient(
                        0.00f to topColor,
                        0.48f to midColor,
                        1.00f to botColor,
                    )
                } else {
                    Brush.verticalGradient(0.0f to surfaceCore, 1.0f to surfaceCore)
                }
            } else {
                val recipe = GlassMaterialSource.resolve(night = night)
                when (style) {
                    LiquidGlassStyle.CARD -> if (night) {
                        Brush.verticalGradient(
                            0.00f to recipe.bodyTop.copy(alpha = (nightBase + 0.04f).coerceAtMost(0.60f)),
                            0.52f to recipe.bodyMid.copy(alpha = (nightBase - 0.04f).coerceAtLeast(0.36f)),
                            1.00f to recipe.bodyBottom.copy(alpha = nightBase)
                        )
                    } else {
                        val dayCardBottom = if (hasTint) lerp(recipe.bodyTop, tint, 0.045f) else recipe.bodyBottom
                        Brush.verticalGradient(
                            0.00f to recipe.bodyTop.copy(alpha = 0.44f),
                            0.50f to recipe.bodyMid.copy(alpha = 0.30f),
                            1.00f to dayCardBottom.copy(alpha = 0.38f)
                        )
                    }
                    LiquidGlassStyle.DOCK -> if (night) {
                        val topA = if (boostFrostedChrome) 0.88f else 0.60f
                        val midA = if (boostFrostedChrome) 0.84f else 0.50f
                        val botA = if (boostFrostedChrome) 0.86f else 0.56f
                        Brush.verticalGradient(
                            0.00f to recipe.bodyTop.copy(alpha = topA),
                            0.50f to recipe.bodyMid.copy(alpha = midA),
                            1.00f to recipe.bodyBottom.copy(alpha = botA)
                        )
                    } else {
                        val dayDockBottom = if (hasTint) lerp(recipe.bodyTop, tint, 0.045f) else recipe.bodyBottom
                        val topA = if (boostFrostedChrome) 0.88f else 0.40f
                        val midA = if (boostFrostedChrome) 0.84f else 0.28f
                        val botA = if (boostFrostedChrome) 0.86f else 0.36f
                        Brush.verticalGradient(
                            0.00f to recipe.bodyTop.copy(alpha = topA),
                            0.50f to recipe.bodyMid.copy(alpha = midA),
                            1.00f to dayDockBottom.copy(alpha = botA)
                        )
                    }
                    LiquidGlassStyle.ACTIVE_LENS -> when {
                        hasTint && night && boostFrostedChrome -> Brush.verticalGradient(
                            0.00f to tint.copy(alpha = 0.28f).compositeOver(Color(0xFF0D1526)).copy(alpha = 0.88f),
                            1.00f to tint.copy(alpha = 0.18f).compositeOver(Color(0xFF090F1D)).copy(alpha = 0.84f)
                        )
                        hasTint && night -> Brush.verticalGradient(
                            0.00f to tint.copy(alpha = 0.26f),
                            1.00f to tint.copy(alpha = 0.16f)
                        )
                        hasTint && !night -> Brush.verticalGradient(
                            0.00f to tint.copy(alpha = 0.18f),
                            1.00f to tint.copy(alpha = 0.11f)
                        )
                        night -> Brush.verticalGradient(
                            0.00f to Color(0xFF1B2639).copy(alpha = if (boostFrostedChrome) 0.88f else 0.74f),
                            1.00f to Color(0xFF121A2A).copy(alpha = if (boostFrostedChrome) 0.84f else 0.66f)
                        )
                        else -> Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = if (boostFrostedChrome) 0.86f else 0.72f),
                            1.00f to Color.White.copy(alpha = if (boostFrostedChrome) 0.82f else 0.60f)
                        )
                    }
                }
            }

            val auraBrush = if (!night && hasTint && surfaceCore == Color.Unspecified && style != LiquidGlassStyle.ACTIVE_LENS) {
                Brush.radialGradient(
                    colors = listOf(tint.copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.10f),
                    radius = maxOf(w, h) * 0.78f
                )
            } else null

            // Whisper-clean top skylight sheen driven by GlassMaterialSource (zero milky fog or bottom strip)
            val sheenRecipe = GlassMaterialSource.resolve(night = night)
            val sheenBase = sheenRecipe.topSheenAlpha
            val sheenAlpha = when (style) {
                LiquidGlassStyle.DOCK -> sheenBase
                LiquidGlassStyle.ACTIVE_LENS -> (sheenBase * 1.25f).coerceAtMost(0.32f)
                LiquidGlassStyle.CARD -> sheenBase * 0.85f
            }
            val topSheenBrush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = sheenAlpha),
                0.22f to Color.White.copy(alpha = sheenAlpha * 0.14f),
                0.46f to Color.Transparent,
                1.00f to Color.Transparent
            )

            // Restrained hierarchy: floating DOCK/ACTIVE_LENS keep 100% crisp Fresnel catchlight,
            // while scrolling CARD surfaces step back to a refined 58% whisper rim (P-1S8).
            // In night mode, passive surfaces keep pure cool silver-graphite rim (zero blue cast).
            val rimScale = if (style == LiquidGlassStyle.CARD) 0.58f else 1.0f
            val useAccentRim = hasTint && (!night || style == LiquidGlassStyle.ACTIVE_LENS)
            val rimBase = sheenRecipe.rimColor
            val rimTint = if (useAccentRim) tint.copy(alpha = 0.34f * rimScale)
            else rimBase.copy(alpha = (if (night) 0.18f else 0.22f) * rimScale)
            val rimTail = if (useAccentRim) lerp(Color.White, tint, if (night) 0.28f else 0.22f)
                .copy(alpha = (if (night) 0.30f else 0.64f) * rimScale)
            else rimBase.copy(alpha = (if (night) 0.22f else 0.56f) * rimScale)
            val rimBrush = Brush.linearGradient(
                0.00f to rimBase.copy(alpha = (if (night) 0.42f else 0.90f) * rimScale),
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
            val rimStroke = Stroke(width = borderWidth.coerceIn(0.65.dp, 1.05.dp).toPx())
            val hairlineStroke = Stroke(width = 0.5.dp.toPx())

            onDrawWithContent {
                drawOutline(outline = outline, brush = bodyBrush)
                if (auraBrush != null) drawOutline(outline = outline, brush = auraBrush)
                drawOutline(outline = outline, brush = topSheenBrush)
                drawContent()
                drawOutline(outline = outline, brush = topHairlineBrush, style = hairlineStroke)
                drawOutline(outline = outline, brush = rimBrush, style = rimStroke)
            }
        }
}

internal const val GLASS_USER_NIGHT_TOUCH_SCALE = 0.25f

internal fun glassUserMessageInk(night: Boolean): Color =
    if (night) Color(0xFFF8FAFF) else Color(0xFF0A1B30)

internal data class GlassUserBubbleMaterial(
    val top: Color,
    val bottom: Color,
    val selectionTop: Color,
    val selectionBottom: Color,
    val domeAlpha: Float,
    val topSheenAlpha: Float,
    val bottomSheenAlpha: Float
)

/**
 * Translucent jewel Liquid Glass user capsules tuned per light/dark environment (P-2H9):
 * - **Daylight**: airy, crystal-frosted jewel-tinted glass (`lerp(White, accent, 0.20..0.32)` at
 *   translucent alpha) with deep obsidian ink (`#0A1B30`, `>= 8:1` WCAG contrast) and visible
 *   optical dome & skylight meniscus — eliminating harsh opaque corporate-blue slabs.
 * - **Night**: deep translucent luminous sapphire/emerald/amber crystal (`alpha = 0.86f`) with
 *   ice-white text (`>= 4.85:1` WCAG AA+) and visible skylight dome + bevel rim.
 */
internal fun resolveGlassUserBubbleMaterial(night: Boolean, accent: Color): GlassUserBubbleMaterial {
    val tint = accent.takeIf { it != Color.Unspecified && it.alpha > 0.01f } ?: Color(0xFF1A6CF0)
    if (!night) {
        val ink = glassUserMessageInk(night = false)
        val domeAlpha = 0.24f
        val topSheenAlpha = 0.30f
        val bottomSheenAlpha = 0.16f
        val topBase = lerp(Color(0xFFF7FBFF), tint.copy(alpha = 1f), 0.20f).copy(alpha = 0.82f)
        val botBase = lerp(Color(0xFFEEF6FF), tint.copy(alpha = 1f), 0.30f).copy(alpha = 0.88f)
        val selectionTop = lerp(tint.copy(alpha = 1f), Color.White, 0.45f).copy(alpha = 0.14f)
        val selectionBottom = lerp(tint.copy(alpha = 1f), Color.White, 0.55f).copy(alpha = 0.08f)
        fun liftedForContrast(color: Color, target: Double = 5.4): Color {
            val worstBg = Color.Black.copy(alpha = 0.08f)
                .compositeOver(selectionTop.compositeOver(color.compositeOver(Color.Black)))
            if (ContrastGuard.contrastRatio(ink.toArgb(), worstBg.toArgb()) >= target) return color
            var lo = 0f
            var hi = 1f
            repeat(12) {
                val mid = (lo + hi) * 0.5f
                val candidate = lerp(color.copy(alpha = 1f), Color.White, mid).copy(alpha = 0.92f)
                val bg = Color.Black.copy(alpha = 0.08f)
                    .compositeOver(selectionTop.compositeOver(candidate.compositeOver(Color.Black)))
                if (ContrastGuard.contrastRatio(ink.toArgb(), bg.toArgb()) >= target) {
                    hi = mid
                } else {
                    lo = mid
                }
            }
            return lerp(color.copy(alpha = 1f), Color.White, hi).copy(alpha = 0.92f)
        }
        val top = liftedForContrast(topBase)
        val bottom = liftedForContrast(botBase)
        return GlassUserBubbleMaterial(
            top = top,
            bottom = bottom,
            selectionTop = selectionTop,
            selectionBottom = selectionBottom,
            domeAlpha = domeAlpha,
            topSheenAlpha = topSheenAlpha,
            bottomSheenAlpha = bottomSheenAlpha,
        )
    }

    val domeAlpha = 0.065f
    val topSheenAlpha = 0.075f
    val bottomSheenAlpha = 0.045f
    val alpha = 0.88f

    fun scaledTint(scale: Float): Color = Color(
        red = (tint.red * scale).coerceIn(0f, 1f),
        green = (tint.green * scale).coerceIn(0f, 1f),
        blue = (tint.blue * scale).coerceIn(0f, 1f),
        alpha = alpha
    )

    fun worstContrast(scale: Float): Double {
        val base = scaledTint(scale).compositeOver(Color.White)
        val lit = Color.White.copy(alpha = topSheenAlpha)
            .compositeOver(Color.White.copy(alpha = domeAlpha).compositeOver(base))
        val withLumen = Color.White.copy(alpha = 0.045f).compositeOver(lit)
        return ContrastGuard.contrastRatio(Color.White.toArgb(), withLumen.toArgb())
    }

    val maxScale = 0.72f
    val topScale = if (worstContrast(maxScale) >= 4.95) {
        maxScale
    } else {
        var lo = 0.12f
        var hi = maxScale
        repeat(12) {
            val mid = (lo + hi) * 0.5f
            if (worstContrast(mid) >= 4.95) lo = mid else hi = mid
        }
        lo
    }
    val top = scaledTint(topScale)
    val bottom = scaledTint((topScale * 0.82f).coerceAtLeast(0.10f))
    return GlassUserBubbleMaterial(
        top = top,
        bottom = bottom,
        selectionTop = top.copy(alpha = 0.24f),
        selectionBottom = bottom.copy(alpha = 0.14f),
        domeAlpha = domeAlpha,
        topSheenAlpha = topSheenAlpha,
        bottomSheenAlpha = bottomSheenAlpha
    )
}

/**
 * Editorial 120Hz Liquid Glass bubble surface for chat streams (ISS-112 Apple HIG Hierarchy):
 * - **User bubbles**: sculpted translucent jewel-tinted sapphire/accent liquid capsule with curved dome
 *   specular sheen and a readable day/night ink pair.
 * - **Assistant bubbles**: de-boxed **crystalline gossamer reading veil** (`0.5.dp` whisper hairline,
 *   zero dark bottom card shadow, zero heavy double bevel) so the organic AGSL silk backdrop softly breathes
 *   through long prose while strictly maintaining `inkPrimary >= 7.0:1` & `inkSecondary >= 4.5:1` WCAG contrast.
 */
fun Modifier.chatBubbleGlass(
    shape: Shape,
    night: Boolean,
    isUser: Boolean,
    accent: Color,
    highlighted: Boolean = false,
    palette: String = "mint",
): Modifier = run {
    if (TRACE_GLASS) GlassProbe.hit("chatBubbleGlass")
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp)
    this
        .clip(fastShape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val resolvedAccent = if (accent != Color.Unspecified && accent.alpha > 0.01f) accent else Color(0xFF1A6CF0)

            val bubbleRecipe = GlassMaterialSource.resolve(night = night, palette = palette)
            val userMaterial = if (isUser) resolveGlassUserBubbleMaterial(night, resolvedAccent) else null
            val fillBrush = when {
                userMaterial != null -> Brush.linearGradient(
                    0.0f to userMaterial.top,
                    1.0f to userMaterial.bottom,
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                // Calm carbon-obsidian reading veil (Night) unified with GlassMaterialSource
                night -> Brush.verticalGradient(
                    0.00f to bubbleRecipe.assistantBubbleTop.copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_TOP_ALPHA),
                    0.50f to bubbleRecipe.assistantBubbleMid.copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_MID_ALPHA),
                    1.00f to bubbleRecipe.assistantBubbleBottom.copy(alpha = AssistantBubbleOpticalTokens.NIGHT_VEIL_BOTTOM_ALPHA)
                )
                // De-boxed crystalline gossamer reading veil (Day)
                else -> Brush.verticalGradient(
                    0.00f to bubbleRecipe.assistantBubbleTop.copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_TOP_ALPHA),
                    0.50f to bubbleRecipe.assistantBubbleMid.copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_MID_ALPHA),
                    1.00f to bubbleRecipe.assistantBubbleBottom.copy(alpha = AssistantBubbleOpticalTokens.DAY_VEIL_BOTTOM_ALPHA)
                )
            }

            val highlightWashBrush = when {
                highlighted -> Brush.linearGradient(
                    0.0f to (userMaterial?.selectionTop ?: resolvedAccent.copy(alpha = if (night) 0.32f else 0.20f)),
                    1.0f to (userMaterial?.selectionBottom ?: resolvedAccent.copy(alpha = if (night) 0.14f else 0.08f)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                userMaterial != null -> Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = userMaterial.domeAlpha),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.18f, h * 0.04f),
                    radius = maxOf(w, h) * 0.80f
                )
                else -> null
            }

            val topSheenBrush = if (userMaterial != null) {
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = userMaterial.topSheenAlpha),
                    0.24f to Color.White.copy(alpha = 0.03f),
                    0.78f to Color.Transparent,
                    1.00f to Color.White.copy(alpha = userMaterial.bottomSheenAlpha)
                )
            } else {
                // Feather-light editorial skylight kiss along the top edge
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.12f else 0.22f),
                    0.20f to Color.Transparent,
                    1.00f to Color.Transparent
                )
            }

            val borderWidthPx = when {
                highlighted -> 1.6.dp.toPx()
                isUser -> 1.15.dp.toPx()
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
                    0.00f to Color.White.copy(alpha = if (night) 0.68f else 0.92f),
                    0.45f to (if (night) Color.White.copy(alpha = 0.28f) else resolvedAccent.copy(alpha = 0.34f)),
                    1.00f to Color.White.copy(alpha = if (night) 0.22f else 0.64f),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                // Gossamer hairline with unified silver-graphite skylight catchlight
                night -> Brush.linearGradient(
                    0.00f to bubbleRecipe.rimColor.copy(alpha = 0.22f),
                    0.45f to Color.White.copy(alpha = 0.10f),
                    1.00f to bubbleRecipe.rimColor.copy(alpha = 0.06f),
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
            val innerBevelStroke = if (innerBevelBrush != null) Stroke(width = 0.65.dp.toPx()) else null
            val borderStroke = Stroke(width = borderWidthPx)

            onDrawWithContent {
                drawOutline(outline = outline, brush = fillBrush)
                if (highlightWashBrush != null) {
                    drawOutline(outline = outline, brush = highlightWashBrush)
                }
                drawOutline(outline = outline, brush = topSheenBrush)
                drawContent()
                if (innerBevelBrush != null && innerBevelStroke != null) {
                    drawOutline(outline = outline, brush = innerBevelBrush, style = innerBevelStroke)
                }
                drawOutline(outline = outline, brush = rimBrush, style = borderStroke)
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
    shape: Shape = resolveFastGlassShape(
        shape = ContinuousRoundedRectangle(
            topStart = cornerRadius,
            topEnd = cornerRadius,
            bottomStart = 0.dp,
            bottomEnd = 0.dp
        ),
        fallbackCornerDp = cornerRadius,
    ),
    topSheenAlpha: Float = GlassMaterialSource.resolve(night = night).sheetTopSheenAlpha,
    rimHighlightAlpha: Float = GlassMaterialSource.resolve(night = night).sheetRimHighlightAlpha
): Modifier = run {
    if (TRACE_GLASS) GlassProbe.hit("liquidGlassSheetOverlay")
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = cornerRadius)
    val recipe = GlassMaterialSource.resolve(night = night)
    drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val outline = fastShape.createOutline(size, layoutDirection, this)
        val topSheen = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = topSheenAlpha),
            0.22f to Color.White.copy(alpha = topSheenAlpha * 0.18f),
            0.48f to Color.Transparent,
            1.00f to Color.Transparent
        )
        val rimColor = recipe.rimColor
        val rimPeakAlpha = rimHighlightAlpha.coerceAtMost(if (night) 0.36f else 0.92f)
        val rimTailAlpha = if (night) 0.14f else 0.52f
        val rimBrush = Brush.linearGradient(
            0.00f to rimColor.copy(alpha = rimPeakAlpha),
            0.35f to rimColor.copy(alpha = rimPeakAlpha * 0.42f),
            0.70f to rimColor.copy(alpha = rimTailAlpha * 0.70f),
            1.00f to rimColor.copy(alpha = rimTailAlpha),
            start = Offset.Zero,
            end = Offset(w, h)
        )
        val strokePx = (0.90.dp * 2f).toPx()

        onDrawWithContent {
            drawOutline(outline = outline, brush = topSheen)
            drawContent()
            drawOutline(outline = outline, brush = rimBrush, style = Stroke(width = strokePx))
        }
    }
}
