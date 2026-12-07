package com.lumi.agentpocket

import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawModifierNode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.pow

/**
 * Pure optical specification for the iOS 26 Progressive Scroll Edge Effect (ISS-112).
 *
 * Keeps scroll-edge feathering math deterministic and directly unit-testable:
 * - Multi-stop smooth exponential alpha decay (never a flat opaque bar, never a sharp seam).
 * - Compact height automatically narrows when chrome is tucked or in Pure Reading Mode.
 * - Strictly Liquid Glass only (never instantiated or invoked in Paper Journal mode).
 */
internal data class ProgressiveScrollEdgeSpec(
    val extensionDp: Float,
    val blurRadiusDp: Float,
    val peakVeilAlpha: Float,
    val stopFractions: List<Float>,
    val stopAlphas: List<Float>
)

internal data class StatusBarContentFade(
    val clearFraction: Float,
    val rampFraction: Float,
    val opaqueFraction: Float,
    val drawHeightPx: Float,
)

internal object ProgressiveScrollEdgeMath {
    internal const val TOP_EXPANDED_EXTENSION_DP = 14f
    internal const val TOP_COMPACT_EXTENSION_DP = 10f
    internal const val BOTTOM_COMPACT_EXTENSION_DP = 20f
    internal const val BOTTOM_EXPANDED_EXTENSION_DP = 24f

    internal const val CONTENT_CLEAR_EXTRA_DP = 0f
    internal const val CONTENT_TOP_FADE_DP = 8f
    internal const val MIN_MASK_STATUS_TOP_DP = 1f
    internal const val MIN_FULLSCREEN_TOP_BREATH_DP = 4f
    internal const val TOP_STATUS_BAND_END_FRACTION = 0.54f

    internal fun shouldApplyStatusBarFadeMask(
        statusTopDp: Float,
        fullscreenImmersive: Boolean = false
    ): Boolean = !fullscreenImmersive && statusTopDp > MIN_MASK_STATUS_TOP_DP

    internal fun resolveEffectiveTopBreathDp(
        statusTopDp: Float,
        fullscreenImmersive: Boolean = false
    ): Float = if (!shouldApplyStatusBarFadeMask(statusTopDp, fullscreenImmersive)) {
        maxOf(statusTopDp, MIN_FULLSCREEN_TOP_BREATH_DP)
    } else {
        statusTopDp
    }

    internal fun resolveStatusBarContentFade(
        heightPx: Float,
        clearPx: Float,
        fadePx: Float,
    ): StatusBarContentFade? {
        if (heightPx <= 1f) return null
        val clear = clearPx.coerceAtLeast(0f)
        val fade = fadePx.coerceAtLeast(1f)
        val f0 = (clear / heightPx).coerceIn(0f, 0.985f)
        val f1 = ((clear + fade * 0.45f) / heightPx).coerceIn(f0 + 0.001f, 0.992f)
        val f2 = ((clear + fade) / heightPx).coerceIn(f1 + 0.001f, 1f)
        // DstIn with alpha 1 preserves the destination. Round the band outward to cover its last pixel.
        val drawHeightPx = ceil(f2 * heightPx).coerceAtMost(heightPx)
        return StatusBarContentFade(f0, f1, f2, drawHeightPx)
    }

    private val topFractions = listOf(0.00f, 0.26f, TOP_STATUS_BAND_END_FRACTION, 0.74f, 0.88f, 1.00f)
    private val bottomFractions = listOf(0.00f, 0.18f, 0.40f, 0.64f, 0.84f, 1.00f)

    /**
     * Resolves a 100% pure-transparent top status-bar spec (P-1RW):
     * - Zero tint/veil paint (`peakVeilAlpha = 0f`) and zero blur (`blurRadiusDp = 0f`) over the
     *   system status bar so the underlying aurora flows untouched at 100% brightness to y = 0.
     * - Paired with [statusBarContentFadeMask] (BlendMode.DstIn on Layer B ONLY) so scrolled text
     *   smoothly dissolves to 0% right before reaching the clock / signal / battery icons.
     */
    internal fun resolveTopSpec(
        compact: Boolean,
        night: Boolean,
        hasOpticalBlur: Boolean
    ): ProgressiveScrollEdgeSpec {
        return ProgressiveScrollEdgeSpec(
            extensionDp = if (compact) TOP_COMPACT_EXTENSION_DP else TOP_EXPANDED_EXTENSION_DP,
            blurRadiusDp = 0f,
            peakVeilAlpha = 0f,
            stopFractions = topFractions,
            stopAlphas = List(topFractions.size) { 0f }
        )
    }

    /**
     * Resolves smooth exponential decay stops for the bottom navigation-bar / composer scroll edge.
     */
    internal fun resolveBottomSpec(
        compact: Boolean,
        night: Boolean
    ): ProgressiveScrollEdgeSpec {
        val peak = when {
            night && compact -> 0.68f
            night -> 0.52f
            compact -> 0.50f
            else -> 0.34f
        }
        val exponent = if (compact) 1.70 else 1.75
        val alphas = bottomFractions.map { f ->
            if (f <= 0.001f) 0f else (peak * f.toDouble().pow(exponent)).toFloat().coerceIn(0f, 1f)
        }
        return ProgressiveScrollEdgeSpec(
            extensionDp = if (compact) BOTTOM_COMPACT_EXTENSION_DP else BOTTOM_EXPANDED_EXTENSION_DP,
            blurRadiusDp = if (compact) 6.0f else 0f,
            peakVeilAlpha = peak,
            stopFractions = bottomFractions,
            stopAlphas = alphas
        )
    }

    internal fun topAtmosphereColor(palette: String, night: Boolean): Color {
        val edge = DreamColors.backdropSpec(palette, night).edgeAtmosphereTop
        // In Night mode, harmonize with the deep oceanic cobalt-teal aurora instead of pure black (#030712).
        return if (night) lerp(edge, Color(0xFF0A2236), 0.62f) else lerp(edge, Color.White, 0.28f)
    }

    internal fun bottomAtmosphereColor(palette: String, night: Boolean): Color {
        val edge = DreamColors.backdropSpec(palette, night).edgeAtmosphereBottom
        return if (night) edge else lerp(edge, Color.White, 0.16f)
    }
}

/**
 * Official iOS 26 Progressive Scroll Edge Effect for the top status-bar boundary (Liquid Glass only).
 *
 * Layered strictly ABOVE the scrolling message stream and BELOW floating Liquid Glass chrome
 * (`ArchipelagoChatTopBar`, `ImmersiveChromeEarTab`) with zero touch/gesture interception:
 * 1. On API 31+ with an active [LocalContentBackdrop], renders a soft-focus RenderEffect backdrop
 *    blur masked smoothly to zero alpha via an offscreen exponential `BlendMode.DstIn` alpha ramp
 *    so scrolled text behind `6:37` / VPN / battery melts organically with zero hard edge seam.
 * 2. Pairs with a 6-stop exponential atmospheric silk-mist veil derived from the active palette
 *    so system clock & status icons remain crystal clear across all 4 Liquid Glass themes.
 */
/**
 * True compositing alpha-fade mask applied ONLY to Layer B (scrolling chat stream / directory lists),
 * leaving Layer A ([DreamyStaticBackdrop] aurora) 100% untouched behind the transparent status bar:
 * - When the system status bar is hidden (`statusTopDp <= 1.dp`), skips offscreen compositing and
 *   DstIn masking entirely so top-edge content stays 100% crisp all the way to y = 0.
 * - `0 .. statusTopDp`: alpha `0.0` — scrolled text & cards vanish cleanly before reaching
 *   system clock / signal / battery icons (ZERO ghost text, ZERO blur smear, ZERO black bar).
 * - `statusTopDp .. statusTopDp + 8dp`: crisp, tight `0.0 -> 1.0` feather right beneath the status bar.
 */
internal fun Modifier.statusBarContentFadeMask(
    statusTopDp: Dp,
    fadeBandDp: Dp = ProgressiveScrollEdgeMath.CONTENT_TOP_FADE_DP.dp
): Modifier {
    if (!ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp.value)) {
        return this
    }
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .then(StatusBarContentFadeElement(statusTopDp, fadeBandDp))
}

private data class StatusBarContentFadeElement(
    val statusTopDp: Dp,
    val fadeBandDp: Dp,
) : ModifierNodeElement<StatusBarContentFadeNode>() {
    override fun create() = StatusBarContentFadeNode(statusTopDp, fadeBandDp)

    override fun update(node: StatusBarContentFadeNode) {
        node.update(statusTopDp, fadeBandDp)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "statusBarContentFadeMask"
        properties["statusTopDp"] = statusTopDp
        properties["fadeBandDp"] = fadeBandDp
    }
}

private class StatusBarContentFadeNode(
    private var statusTopDp: Dp,
    private var fadeBandDp: Dp,
) : DelegatingNode() {
    private val drawMask = delegate(CacheDrawModifierNode {
        val fade = ProgressiveScrollEdgeMath.resolveStatusBarContentFade(
            heightPx = size.height,
            clearPx = statusTopDp.toPx() + ProgressiveScrollEdgeMath.CONTENT_CLEAR_EXTRA_DP.dp.toPx(),
            fadePx = fadeBandDp.toPx(),
        ) ?: return@CacheDrawModifierNode onDrawWithContent { drawContent() }
        val brush = Brush.verticalGradient(
            0.00f to Color.Transparent,
            fade.clearFraction to Color.Transparent,
            fade.rampFraction to Color.White.copy(alpha = 0.45f),
            fade.opaqueFraction to Color.White,
            1.00f to Color.White,
            endY = size.height,
        )
        val maskSize = Size(size.width, fade.drawHeightPx)
        onDrawWithContent {
            drawContent()
            drawRect(brush = brush, size = maskSize, blendMode = BlendMode.DstIn)
        }
    })

    fun update(statusTopDp: Dp, fadeBandDp: Dp) {
        this.statusTopDp = statusTopDp
        this.fadeBandDp = fadeBandDp
        drawMask.invalidateDrawCache()
    }
}

@Composable
internal fun BoxScope.ProgressiveScrollEdgeTop(
    statusTopDp: Dp,
    compact: Boolean,
    night: Boolean,
    palette: String,
    useLightweightFeather: Boolean = !canCaptureGlassBackdrop(),
    modifier: Modifier = Modifier
) {
    if (!isGlassRenderingEnabled()) return
    if (statusTopDp <= 1.dp) return
    if (TRACE_GLASS) GlassProbe.hit("ProgressiveScrollEdgeTop")
    if (useLightweightFeather) {
        val feather = remember(palette, night) {
            val atmosphereColor = if (night) {
                ProgressiveScrollEdgeMath.topAtmosphereColor(palette, night = true)
            } else {
                // Keep top status-bar feather strictly confined to the system status bar band
                // so Home cards & chat headers stay 100% crisp with zero foggy curtain.
                val silk = DreamColors.agslSpec(palette, nightMode = false)
                lerp(silk.baseColor, silk.silkSheenColor, 0.42f)
            }
            Brush.verticalGradient(
                0.00f to atmosphereColor.copy(alpha = 0.78f),
                0.68f to atmosphereColor.copy(alpha = 0.44f),
                1.00f to Color.Transparent
            )
        }
        Box(
            modifier = modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(statusTopDp)
                .background(feather)
        )
        return
    }
    val backdrop = LocalContentBackdrop.current
    val useOpticalBlur = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val spec = remember(compact, night, useOpticalBlur) {
        ProgressiveScrollEdgeMath.resolveTopSpec(
            compact = compact,
            night = night,
            hasOpticalBlur = useOpticalBlur
        )
    }
    val reduceMotion = LocalReduceMotion.current
    val targetHeight = statusTopDp + spec.extensionDp.dp
    val animatedHeight by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = if (reduceMotion) {
            tween(durationMillis = 80, easing = FastOutSlowInEasing)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        },
        label = "progressiveScrollEdgeTopHeight"
    )
    val atmosphereColor = remember(palette, night) {
        ProgressiveScrollEdgeMath.topAtmosphereColor(palette, night)
    }
    val veilStops = remember(atmosphereColor, spec) {
        Array(spec.stopFractions.size) { i ->
            spec.stopFractions[i] to atmosphereColor.copy(alpha = spec.stopAlphas[i])
        }
    }

    Box(
        modifier = modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(animatedHeight)
            .background(Brush.verticalGradient(colorStops = veilStops))
    )
}

/**
 * Matching iOS 26 Progressive Scroll Edge Effect for the bottom navigation-bar / composer boundary
 * (Liquid Glass only). Keeps the gesture navigation indicator clean in tucked & pure-reading modes
 * while preserving rich silk backdrop refraction behind the floating composer when expanded.
 */
@Composable
internal fun BoxScope.ProgressiveScrollEdgeBottom(
    baseHeightDp: Dp,
    compact: Boolean,
    night: Boolean,
    palette: String,
    modifier: Modifier = Modifier
) {
    if (!isGlassRenderingEnabled()) return
    if (TRACE_GLASS) GlassProbe.hit("ProgressiveScrollEdgeBottom")
    val spec = remember(compact, night) {
        ProgressiveScrollEdgeMath.resolveBottomSpec(compact = compact, night = night)
    }
    val reduceMotion = LocalReduceMotion.current
    val animatedHeight by animateDpAsState(
        targetValue = baseHeightDp + spec.extensionDp.dp,
        animationSpec = if (reduceMotion) {
            tween(durationMillis = 80, easing = FastOutSlowInEasing)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        },
        label = "progressiveScrollEdgeBottomHeight"
    )
    val atmosphereColor = remember(palette, night) {
        ProgressiveScrollEdgeMath.bottomAtmosphereColor(palette, night)
    }
    val veilStops = remember(atmosphereColor, spec) {
        Array(spec.stopFractions.size) { i ->
            spec.stopFractions[i] to atmosphereColor.copy(alpha = spec.stopAlphas[i])
        }
    }

    Box(
        modifier = modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(animatedHeight)
            .background(Brush.verticalGradient(colorStops = veilStops))
    )
}
