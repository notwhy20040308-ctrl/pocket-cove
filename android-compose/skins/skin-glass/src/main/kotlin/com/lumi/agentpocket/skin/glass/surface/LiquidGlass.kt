package com.lumi.agentpocket.skin.glass.surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.backdrop.LocalThemePalette
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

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
 * Authoritative resolved material specification for a ([GlassMaterialTier], [night], [palette]) tuple.
 * Consolidates ISS-148 day Beer-Lambert parameters, zero-regression dark glass parameters,
 * ISS-147 quarter-res frosted sheet veils, and strict Glass-on-Glass prohibition for [GlassMaterialTier.INLAY_CONTROL].
 */
data class GlassMaterialSpec(
    val tier: GlassMaterialTier,
    val night: Boolean,
    val palette: String,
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
 * Single authoritative resolver for the 5-tier Liquid Glass Material Token system (IDEA-021).
 * Pure function (triggers zero [GlassProbe] hits) suitable for both UI rendering and deterministic optical tests.
 */
fun resolveGlassMaterialSpec(
    tier: GlassMaterialTier,
    night: Boolean,
    palette: String = "mint",
    chromaticAberrationOverride: Boolean? = null
): GlassMaterialSpec {
    val glassTokens = resolveGlassUiSkinTokens(night = night, palette = palette)
    val recipe = GlassMaterialSource.resolve(night = night, palette = palette)
    val accent = glassTokens.colors.accent
    val inkMain = glassTokens.colors.inkPrimary
    val inlayIdle = if (night) Color.White.copy(alpha = 0.08f) else inkMain.copy(alpha = 0.055f)
    val inlayActive = accent.copy(alpha = if (night) 0.22f else 0.14f)
    val veilTop = recipe.sheetTop
    val veilMid = recipe.sheetMid
    val veilBot = recipe.sheetBottom

    return when (tier) {
        GlassMaterialTier.FLOATING_ISLAND -> {
            val core = if (night) {
                Color(0xFF060A12).copy(alpha = 0.48f)
            } else {
                Color.White.copy(alpha = 0.24f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                usesBackdropSampling = true,
                allowsSecondLayerBlur = false,
                blurRadiusDp = if (night) 9.5f else 16f,
                refractionHeightDp = 14f,
                refractionAmountDp = 22f,
                chromaticAberration = chromaticAberrationOverride ?: false,
                bevelWidthDp = 4.0f,
                highlightWidthDp = 1.05f,
                highlightBlurDp = 0.35f,
                highlightAlpha = if (night) 0.78f else 0.92f,
                highlightFalloff = 1.24f,
                innerShadowRadiusDp = 5.5f,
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
            val core = if (night) {
                Color(0xFF060A13).copy(alpha = 0.36f)
            } else {
                Color.White.copy(alpha = 0.18f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                usesBackdropSampling = true,
                allowsSecondLayerBlur = false,
                blurRadiusDp = if (night) 9.5f else 14f,
                refractionHeightDp = 12f,
                refractionAmountDp = 19f,
                chromaticAberration = chromaticAberrationOverride ?: true,
                bevelWidthDp = 3.0f,
                highlightWidthDp = 1.10f,
                highlightBlurDp = 0.30f,
                highlightAlpha = if (night) 0.84f else 0.96f,
                highlightFalloff = 1.18f,
                innerShadowRadiusDp = 5.0f,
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
            val core = if (night) {
                Color(0xFF080D18).copy(alpha = 0.46f)
            } else {
                Color.White.copy(alpha = 0.26f)
            }
            GlassMaterialSpec(
                tier = tier,
                night = night,
                palette = palette,
                usesBackdropSampling = false,
                allowsSecondLayerBlur = false,
                blurRadiusDp = if (night) 8.5f else 10.0f,
                refractionHeightDp = 10f,
                refractionAmountDp = 18f,
                chromaticAberration = chromaticAberrationOverride ?: false,
                bevelWidthDp = 3.0f,
                highlightWidthDp = 0.95f,
                highlightBlurDp = 0.35f,
                highlightAlpha = if (night) 0.68f else 0.88f,
                highlightFalloff = 1.30f,
                innerShadowRadiusDp = 4.5f,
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
public object AssistantBubbleOpticalTokens {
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
    active: Boolean = false,
    chromaticAberration: Boolean? = null,
    elevation: Dp = Dp.Unspecified,
    surfaceCore: Color = Color.Unspecified
): Modifier {
    if (!isGlassRenderingEnabled()) return this
    val spec = remember(tier, night, palette, chromaticAberration) {
        resolveGlassMaterialSpec(
            tier = tier,
            night = night,
            palette = palette,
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
public fun isGlassRenderingEnabled(): Boolean =
    LocalUiSkinTokens.current.capabilities.floatingChrome &&
        LocalUiRenderPolicy.current.backdropMode != UiBackdropMode.NONE

public const val GLASS_USER_NIGHT_TOUCH_SCALE: Float = 0.25f

public fun glassUserMessageInk(night: Boolean): Color =
    if (night) Color(0xFFF8FAFF) else Color(0xFF0A1B30)

public data class GlassUserBubbleMaterial(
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
public fun resolveGlassUserBubbleMaterial(night: Boolean, accent: Color): GlassUserBubbleMaterial {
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
            if (glassContrastRatio(ink.toArgb(), worstBg.toArgb()) >= target) return color
            var lo = 0f
            var hi = 1f
            repeat(12) {
                val mid = (lo + hi) * 0.5f
                val candidate = lerp(color.copy(alpha = 1f), Color.White, mid).copy(alpha = 0.92f)
                val bg = Color.Black.copy(alpha = 0.08f)
                    .compositeOver(selectionTop.compositeOver(candidate.compositeOver(Color.Black)))
                if (glassContrastRatio(ink.toArgb(), bg.toArgb()) >= target) {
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
        return glassContrastRatio(Color.White.toArgb(), withLumen.toArgb())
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
    UiSkinDiagnostics.hit("chatBubbleGlass")
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp)
    this
        .clip(fastShape)
        .drawWithCache {
            // Observe live hot-reload revision so bubble tints & alphas update on the very next frame.
            val liveRevToken = GlassLiveOverrides.composeRevision
            val liveMode = GlassLiveOverrides.modeFor(palette = palette, night = night)
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            if (liveRevToken.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val resolvedAccent = if (accent != Color.Unspecified && accent.alpha > 0.01f) accent else Color(0xFF1A6CF0)

            val bubbleRecipe = GlassMaterialSource.resolve(night = night, palette = palette)
            val userMaterial = if (isUser) resolveGlassUserBubbleMaterial(night, resolvedAccent) else null
            val snowglobeNight = night && palette == SNOWGLOBE_PALETTE_ID
            val fillBrush = when {
                userMaterial != null -> Brush.linearGradient(
                    0.0f to userMaterial.top,
                    1.0f to userMaterial.bottom,
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
                // Calm carbon-obsidian reading veil (Night) unified with GlassMaterialSource (airier for snowglobe / live overrides)
                night -> Brush.verticalGradient(
                    0.00f to bubbleRecipe.assistantBubbleTop.copy(
                        alpha = liveMode?.assistantBubbleAlphaTop
                            ?: if (snowglobeNight) 0.42f else AssistantBubbleOpticalTokens.NIGHT_VEIL_TOP_ALPHA,
                    ),
                    0.50f to bubbleRecipe.assistantBubbleMid.copy(
                        alpha = liveMode?.assistantBubbleAlphaMid
                            ?: if (snowglobeNight) 0.34f else AssistantBubbleOpticalTokens.NIGHT_VEIL_MID_ALPHA,
                    ),
                    1.00f to bubbleRecipe.assistantBubbleBottom.copy(
                        alpha = liveMode?.assistantBubbleAlphaBot
                            ?: if (snowglobeNight) 0.40f else AssistantBubbleOpticalTokens.NIGHT_VEIL_BOTTOM_ALPHA,
                    ),
                )
                // De-boxed crystalline gossamer reading veil (Day)
                else -> Brush.verticalGradient(
                    0.00f to bubbleRecipe.assistantBubbleTop.copy(
                        alpha = liveMode?.assistantBubbleAlphaTop ?: AssistantBubbleOpticalTokens.DAY_VEIL_TOP_ALPHA,
                    ),
                    0.50f to bubbleRecipe.assistantBubbleMid.copy(
                        alpha = liveMode?.assistantBubbleAlphaMid ?: AssistantBubbleOpticalTokens.DAY_VEIL_MID_ALPHA,
                    ),
                    1.00f to bubbleRecipe.assistantBubbleBottom.copy(
                        alpha = liveMode?.assistantBubbleAlphaBot ?: AssistantBubbleOpticalTokens.DAY_VEIL_BOTTOM_ALPHA,
                    ),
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
    UiSkinDiagnostics.hit("liquidGlassSheetOverlay")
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

private fun glassRelativeLuminance(argb: Int): Double {
    fun channel(v: Int): Double {
        val s = (v and 0xFF) / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    val r = channel(argb ushr 16)
    val g = channel(argb ushr 8)
    val b = channel(argb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

private fun glassContrastRatio(fgArgb: Int, bgArgb: Int): Double {
    val l1 = glassRelativeLuminance(fgArgb)
    val l2 = glassRelativeLuminance(bgArgb)
    val hi = max(l1, l2)
    val lo = min(l1, l2)
    return (hi + 0.05) / (lo + 0.05)
}
