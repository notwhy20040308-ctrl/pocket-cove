package com.lumi.agentpocket.skin.glass.backdrop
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
import androidx.compose.ui.geometry.Offset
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
import com.lumi.agentpocket.skin.glass.surface.LocalKyantBackdrop
import com.lumi.agentpocket.skin.glass.surface.LocalPocketHazeState
import com.lumi.agentpocket.skin.glass.surface.isGlassRenderingEnabled
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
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
public data class ProgressiveScrollEdgeSpec(
    val extensionDp: Float,
    val blurRadiusDp: Float,
    val peakVeilAlpha: Float,
    val stopFractions: List<Float>,
    val stopAlphas: List<Float>
)

public data class StatusBarContentFade(
    val clearFraction: Float,
    val rampFraction: Float,
    val opaqueFraction: Float,
    val drawHeightPx: Float,
)

/**
 * Pure geometry for dissolving Layer B (scrolled chat/home content) cleanly as it slides
 * behind floating Liquid Glass chrome (Top Bar, Bottom Composer, Bottom Dock) while leaving
 * Layer A (silk aurora backdrop) 100% untouched.
 *
 * - `0 .. clearEndPx`: alpha `0.0` (eliminates clipped text peeking above Top Bar or below Composer).
 * - `clearEndPx .. whisperEndPx`: alpha ramps softly to [whisperAlpha] (attenuates dark ink by ~92%
 *   behind glass chrome so text never smears behind titles/buttons while keeping subtle card motion).
 * - `whisperEndPx .. opaqueEndPx`: smooth transition back to `1.0` across the chrome's inner rim.
 */
public data class ChromeEdgeFadeBand(
    val clearEndPx: Float,
    val whisperEndPx: Float,
    val opaqueEndPx: Float,
    val whisperAlpha: Float,
    val drawHeightPx: Float,
)

public object ProgressiveScrollEdgeMath {
    public const val TOP_EXPANDED_EXTENSION_DP = 14f
    public const val TOP_COMPACT_EXTENSION_DP = 10f
    public const val BOTTOM_COMPACT_EXTENSION_DP = 20f
    public const val BOTTOM_EXPANDED_EXTENSION_DP = 24f

    public const val CONTENT_CLEAR_EXTRA_DP = 0f
    public const val CONTENT_TOP_FADE_DP = 8f
    public const val MIN_MASK_STATUS_TOP_DP = 1f
    public const val MIN_FULLSCREEN_TOP_BREATH_DP = 4f
    public const val TOP_STATUS_BAND_END_FRACTION = 0.54f

    public const val CHROME_TOP_GAP_EXTRA_DP = 4f
    public const val CHROME_TOP_GAP_FEATHER_DP = 6f
    public const val CHROME_BOTTOM_GAP_EXTRA_DP = 6f
    public const val CHROME_BOTTOM_GAP_FEATHER_DP = 8f
    public const val CHROME_NAV_ONLY_FADE_DP = 8f
    public const val CHROME_GAP_MID_ALPHA = 0.45f

    public fun shouldApplyStatusBarFadeMask(
        statusTopDp: Float,
        fullscreenImmersive: Boolean = false
    ): Boolean = !fullscreenImmersive && statusTopDp > MIN_MASK_STATUS_TOP_DP

    public fun resolveEffectiveTopBreathDp(
        statusTopDp: Float,
        fullscreenImmersive: Boolean = false
    ): Float = if (!shouldApplyStatusBarFadeMask(statusTopDp, fullscreenImmersive)) {
        maxOf(statusTopDp, MIN_FULLSCREEN_TOP_BREATH_DP)
    } else {
        statusTopDp
    }

    public fun resolveStatusBarContentFade(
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

    public fun resolveTopChromeContentFade(
        heightPx: Float,
        statusTopPx: Float,
        topChromeBottomPx: Float,
        topGapExtraPx: Float,
        topGapFeatherPx: Float,
        statusOnlyFadePx: Float,
    ): ChromeEdgeFadeBand? {
        if (heightPx <= 1f) return null
        val safeStatus = statusTopPx.coerceAtLeast(0f)
        val safeChrome = topChromeBottomPx.coerceAtLeast(0f)
        val maxClear = heightPx * 0.25f
        val maxOpaque = heightPx * 0.30f
        // Strictly clear ONLY the narrow air gap above the Top Bar pill (status bar + 4dp margin)
        // and finish feathering right at the Top Bar's top curved rim, so 100% of scrolling cards
        // remain at full opacity behind the glass bar and reading prose below is never faded.
        if (safeChrome > safeStatus + 1f) {
            val clearEnd = (safeStatus + topGapExtraPx.coerceAtLeast(0f)).coerceIn(0f, maxClear)
            val feather = topGapFeatherPx.coerceAtLeast(1f)
            val opaqueEnd = (clearEnd + feather)
                .coerceAtMost(maxOf(clearEnd + 1f, safeChrome * 0.55f))
                .coerceIn(clearEnd + 1f, maxOf(clearEnd + 1f, maxOpaque))
            val whisperEnd = (clearEnd + (opaqueEnd - clearEnd) * 0.45f).coerceIn(clearEnd + 0.5f, opaqueEnd - 0.5f)
            return ChromeEdgeFadeBand(
                clearEndPx = clearEnd,
                whisperEndPx = whisperEnd,
                opaqueEndPx = opaqueEnd,
                whisperAlpha = CHROME_GAP_MID_ALPHA,
                drawHeightPx = ceil(opaqueEnd).coerceAtMost(heightPx),
            )
        }
        if (safeStatus > 1f) {
            val fade = statusOnlyFadePx.coerceAtLeast(1f)
            val clearEnd = safeStatus.coerceIn(0f, maxClear)
            val opaqueEnd = (clearEnd + fade).coerceIn(clearEnd + 1f, maxOf(clearEnd + 1f, maxOpaque))
            val whisperEnd = (clearEnd + (opaqueEnd - clearEnd) * 0.45f).coerceIn(clearEnd + 0.5f, opaqueEnd - 0.5f)
            return ChromeEdgeFadeBand(
                clearEndPx = clearEnd,
                whisperEndPx = whisperEnd,
                opaqueEndPx = opaqueEnd,
                whisperAlpha = CHROME_GAP_MID_ALPHA,
                drawHeightPx = ceil(opaqueEnd).coerceAtMost(heightPx),
            )
        }
        return null
    }

    public fun resolveBottomChromeContentFade(
        heightPx: Float,
        navBottomPx: Float,
        bottomChromeHeightPx: Float,
        bottomGapExtraPx: Float,
        bottomGapFeatherPx: Float,
        navOnlyFadePx: Float,
    ): ChromeEdgeFadeBand? {
        if (heightPx <= 1f) return null
        val safeNav = navBottomPx.coerceAtLeast(0f)
        val safeChrome = bottomChromeHeightPx.coerceAtLeast(0f)
        val maxClear = heightPx * 0.25f
        val maxOpaque = heightPx * 0.30f
        // Strictly clear ONLY the narrow gap beneath the Bottom Composer pill (gesture bar + 6dp margin)
        // and finish feathering inside its lower curved rim, keeping 100% of cards refracting behind
        // the Composer and 100% of reading prose above the Composer razor-sharp.
        if (safeChrome > safeNav + 1f) {
            val clearEnd = (safeNav + bottomGapExtraPx.coerceAtLeast(0f)).coerceIn(0f, maxClear)
            val feather = bottomGapFeatherPx.coerceAtLeast(1f)
            val opaqueEnd = (clearEnd + feather)
                .coerceAtMost(maxOf(clearEnd + 1f, safeChrome * 0.55f))
                .coerceIn(clearEnd + 1f, maxOf(clearEnd + 1f, maxOpaque))
            val whisperEnd = (clearEnd + (opaqueEnd - clearEnd) * 0.45f).coerceIn(clearEnd + 0.5f, opaqueEnd - 0.5f)
            return ChromeEdgeFadeBand(
                clearEndPx = clearEnd,
                whisperEndPx = whisperEnd,
                opaqueEndPx = opaqueEnd,
                whisperAlpha = CHROME_GAP_MID_ALPHA,
                drawHeightPx = ceil(opaqueEnd).coerceAtMost(heightPx),
            )
        }
        if (safeNav > 1f) {
            val fade = navOnlyFadePx.coerceAtLeast(1f)
            val clearEnd = safeNav.coerceIn(0f, maxClear)
            val opaqueEnd = (clearEnd + fade).coerceIn(clearEnd + 1f, maxOf(clearEnd + 1f, maxOpaque))
            val whisperEnd = (clearEnd + (opaqueEnd - clearEnd) * 0.45f).coerceIn(clearEnd + 0.5f, opaqueEnd - 0.5f)
            return ChromeEdgeFadeBand(
                clearEndPx = clearEnd,
                whisperEndPx = whisperEnd,
                opaqueEndPx = opaqueEnd,
                whisperAlpha = CHROME_GAP_MID_ALPHA,
                drawHeightPx = ceil(opaqueEnd).coerceAtMost(heightPx),
            )
        }
        return null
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
    public fun resolveTopSpec(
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
    public fun resolveBottomSpec(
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

    public fun topAtmosphereColor(palette: String, night: Boolean): Color {
        val edge = buildDreamBackdropSpec(palette, night).edgeAtmosphereTop
        // In Night mode, harmonize with the deep oceanic cobalt-teal aurora instead of pure black (#030712).
        return if (night) lerp(edge, Color(0xFF0A2236), 0.62f) else lerp(edge, Color.White, 0.28f)
    }

    public fun bottomAtmosphereColor(palette: String, night: Boolean): Color {
        val edge = buildDreamBackdropSpec(palette, night).edgeAtmosphereBottom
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
public fun Modifier.statusBarContentFadeMask(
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

/**
 * Policy gate for full-screen [CompositingStrategy.Offscreen] `BlendMode.DstIn` Layer-B chrome fade:
 * - Disables the redundant full-screen FBO on API < 33 (Android 12 / 12L) and on tablets when
 *   form-factor is known, avoiding stacking a 3rd 4.1MP (16MB) offscreen surface on top of
 *   `hazeSource` + `backdropLayer`. `TopScrollEdge` lightweight feather + live Haze bars mask edges.
 * - Preserves full-screen `DstIn` edge dissolve on API 33+ phones.
 */
public fun shouldUseOffscreenChromeContentFade(
    sdkInt: Int = Build.VERSION.SDK_INT,
    isTablet: Boolean = false,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !isTablet

/**
 * Dual-edge progressive Layer-B content dissolve for Liquid Glass (P-2U4):
 * - Applied strictly to Layer B (scrolling chat stream / home list) inside a SINGLE
 *   [CompositingStrategy.Offscreen] pass, leaving Layer A (silk aurora backdrop) 100% untouched.
 * - Eliminates dark text bleeding through Top Bar & Bottom Composer and kills clipped text slivers
 *   peeking above the Top Bar or beneath the Bottom Composer on Android 13+ Phones (zero AGSL required).
 * - Reads [topChromeHeightPx] and [bottomChromeHeightPx] strictly in the draw phase so IME opens,
 *   multiline composer growth, and chrome tuck animations NEVER trigger LazyColumn recomposition.
 */
public fun Modifier.chromeEdgeContentFadeMask(
    statusTopDp: Dp,
    topEnabled: Boolean,
    navBottomDp: Dp = 0.dp,
    bottomEnabled: Boolean = false,
    topChromeHeightPx: () -> Int = { 0 },
    bottomChromeHeightPx: () -> Int = { 0 },
): Modifier {
    if (!topEnabled && !bottomEnabled) return this
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .then(
            ChromeEdgeContentFadeElement(
                statusTopDp = statusTopDp,
                topEnabled = topEnabled,
                navBottomDp = navBottomDp,
                bottomEnabled = bottomEnabled,
                topChromeHeightPx = topChromeHeightPx,
                bottomChromeHeightPx = bottomChromeHeightPx,
            ),
        )
}

private class ChromeEdgeContentFadeElement(
    val statusTopDp: Dp,
    val topEnabled: Boolean,
    val navBottomDp: Dp,
    val bottomEnabled: Boolean,
    val topChromeHeightPx: () -> Int,
    val bottomChromeHeightPx: () -> Int,
) : ModifierNodeElement<ChromeEdgeContentFadeNode>() {
    override fun create() = ChromeEdgeContentFadeNode(
        statusTopDp = statusTopDp,
        topEnabled = topEnabled,
        navBottomDp = navBottomDp,
        bottomEnabled = bottomEnabled,
        topChromeHeightPx = topChromeHeightPx,
        bottomChromeHeightPx = bottomChromeHeightPx,
    )

    override fun update(node: ChromeEdgeContentFadeNode) {
        node.update(
            statusTopDp = statusTopDp,
            topEnabled = topEnabled,
            navBottomDp = navBottomDp,
            bottomEnabled = bottomEnabled,
            topChromeHeightPx = topChromeHeightPx,
            bottomChromeHeightPx = bottomChromeHeightPx,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chromeEdgeContentFadeMask"
        properties["statusTopDp"] = statusTopDp
        properties["topEnabled"] = topEnabled
        properties["navBottomDp"] = navBottomDp
        properties["bottomEnabled"] = bottomEnabled
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChromeEdgeContentFadeElement) return false
        return statusTopDp == other.statusTopDp &&
            topEnabled == other.topEnabled &&
            navBottomDp == other.navBottomDp &&
            bottomEnabled == other.bottomEnabled &&
            topChromeHeightPx === other.topChromeHeightPx &&
            bottomChromeHeightPx === other.bottomChromeHeightPx
    }

    override fun hashCode(): Int {
        var result = statusTopDp.hashCode()
        result = 31 * result + topEnabled.hashCode()
        result = 31 * result + navBottomDp.hashCode()
        result = 31 * result + bottomEnabled.hashCode()
        result = 31 * result + System.identityHashCode(topChromeHeightPx)
        result = 31 * result + System.identityHashCode(bottomChromeHeightPx)
        return result
    }
}

private class ChromeEdgeContentFadeNode(
    private var statusTopDp: Dp,
    private var topEnabled: Boolean,
    private var navBottomDp: Dp,
    private var bottomEnabled: Boolean,
    private var topChromeHeightPx: () -> Int,
    private var bottomChromeHeightPx: () -> Int,
) : DelegatingNode() {
    private val drawMask = delegate(CacheDrawModifierNode {
        val topBand = if (topEnabled) {
            ProgressiveScrollEdgeMath.resolveTopChromeContentFade(
                heightPx = size.height,
                statusTopPx = statusTopDp.toPx(),
                topChromeBottomPx = topChromeHeightPx().toFloat(),
                topGapExtraPx = ProgressiveScrollEdgeMath.CHROME_TOP_GAP_EXTRA_DP.dp.toPx(),
                topGapFeatherPx = ProgressiveScrollEdgeMath.CHROME_TOP_GAP_FEATHER_DP.dp.toPx(),
                statusOnlyFadePx = ProgressiveScrollEdgeMath.CONTENT_TOP_FADE_DP.dp.toPx(),
            )
        } else null

        val bottomBand = if (bottomEnabled) {
            ProgressiveScrollEdgeMath.resolveBottomChromeContentFade(
                heightPx = size.height,
                navBottomPx = navBottomDp.toPx(),
                bottomChromeHeightPx = bottomChromeHeightPx().toFloat(),
                bottomGapExtraPx = ProgressiveScrollEdgeMath.CHROME_BOTTOM_GAP_EXTRA_DP.dp.toPx(),
                bottomGapFeatherPx = ProgressiveScrollEdgeMath.CHROME_BOTTOM_GAP_FEATHER_DP.dp.toPx(),
                navOnlyFadePx = ProgressiveScrollEdgeMath.CHROME_NAV_ONLY_FADE_DP.dp.toPx(),
            )
        } else null

        if (topBand == null && bottomBand == null) {
            return@CacheDrawModifierNode onDrawWithContent { drawContent() }
        }

        val topBrush = topBand?.let { band ->
            val bandH = band.drawHeightPx.coerceAtLeast(1f)
            val fClear = (band.clearEndPx / bandH).coerceIn(0f, 0.96f)
            val fWhisper = (band.whisperEndPx / bandH).coerceIn(fClear + 0.01f, 0.98f)
            val fMid = ((fWhisper + 1.0f) * 0.5f).coerceIn(fWhisper + 0.005f, 0.995f)
            Brush.verticalGradient(
                0.00f to Color.Transparent,
                fClear to Color.Transparent,
                fWhisper to Color.White.copy(alpha = band.whisperAlpha),
                fMid to Color.White.copy(alpha = ((band.whisperAlpha + 1f) * 0.52f).coerceIn(0f, 1f)),
                1.00f to Color.White,
                startY = 0f,
                endY = bandH,
            )
        }
        val topMaskSize = topBand?.let { Size(size.width, it.drawHeightPx.coerceAtLeast(1f)) }

        val botTopY = bottomBand?.let { (size.height - it.drawHeightPx).coerceAtLeast(0f) } ?: 0f
        val botBandH = bottomBand?.let { (size.height - botTopY).coerceAtLeast(1f) } ?: 0f
        val botBrush = bottomBand?.let { band ->
            val fWhisper = ((botBandH - band.whisperEndPx) / botBandH).coerceIn(0.02f, 0.96f)
            val fClear = ((botBandH - band.clearEndPx) / botBandH).coerceIn(fWhisper + 0.01f, 0.995f)
            val fMid = (fWhisper * 0.5f).coerceIn(0.01f, maxOf(0.01f, fWhisper - 0.005f))
            Brush.verticalGradient(
                0.00f to Color.White,
                fMid to Color.White.copy(alpha = ((band.whisperAlpha + 1f) * 0.52f).coerceIn(0f, 1f)),
                fWhisper to Color.White.copy(alpha = band.whisperAlpha),
                fClear to Color.Transparent,
                1.00f to Color.Transparent,
                startY = botTopY,
                endY = size.height,
            )
        }
        val botTopLeft = Offset(0f, botTopY)
        val botMaskSize = Size(size.width, botBandH)

        onDrawWithContent {
            drawContent()
            if (topBrush != null && topMaskSize != null) {
                drawRect(
                    brush = topBrush,
                    topLeft = Offset.Zero,
                    size = topMaskSize,
                    blendMode = BlendMode.DstIn,
                )
            }
            if (botBrush != null && botBandH > 0.5f) {
                drawRect(
                    brush = botBrush,
                    topLeft = botTopLeft,
                    size = botMaskSize,
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    })

    fun update(
        statusTopDp: Dp,
        topEnabled: Boolean,
        navBottomDp: Dp,
        bottomEnabled: Boolean,
        topChromeHeightPx: () -> Int,
        bottomChromeHeightPx: () -> Int,
    ) {
        this.statusTopDp = statusTopDp
        this.topEnabled = topEnabled
        this.navBottomDp = navBottomDp
        this.bottomEnabled = bottomEnabled
        this.topChromeHeightPx = topChromeHeightPx
        this.bottomChromeHeightPx = bottomChromeHeightPx
        drawMask.invalidateDrawCache()
    }
}

@Composable
public fun BoxScope.ProgressiveScrollEdgeTop(
    statusTopDp: Dp,
    compact: Boolean,
    night: Boolean,
    palette: String,
    useLightweightFeather: Boolean = !(LocalUiRenderPolicy.current.allowFullScreenBackdropCapture && LocalUiRenderPolicy.current.backdropMode == UiBackdropMode.FULL_OPTICAL),
    modifier: Modifier = Modifier
) {
    if (!isGlassRenderingEnabled()) return
    if (statusTopDp <= 1.dp) return
    LocalUiSkinDiagnosticHook.current.onSkinRenderHit("ProgressiveScrollEdgeTop")
    if (useLightweightFeather) {
        val feather = remember(palette, night) {
            val atmosphereColor = if (night) {
                ProgressiveScrollEdgeMath.topAtmosphereColor(palette, night = true)
            } else {
                // Keep top status-bar feather strictly confined to the system status bar band
                // so Home cards & chat headers stay 100% crisp with zero foggy curtain.
                val silk = buildDreamAgslSpec(palette, nightMode = false)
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
    val useOpticalBlur = (LocalPocketHazeState.current != null || LocalKyantBackdrop.current != null) &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val spec = remember(compact, night, useOpticalBlur) {
        ProgressiveScrollEdgeMath.resolveTopSpec(
            compact = compact,
            night = night,
            hasOpticalBlur = useOpticalBlur
        )
    }
    val reduceMotion = LocalUiRenderPolicy.current.reduceMotion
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
public fun BoxScope.ProgressiveScrollEdgeBottom(
    baseHeightDp: Dp,
    compact: Boolean,
    night: Boolean,
    palette: String,
    modifier: Modifier = Modifier
) {
    if (!isGlassRenderingEnabled()) return
    LocalUiSkinDiagnosticHook.current.onSkinRenderHit("ProgressiveScrollEdgeBottom")
    val spec = remember(compact, night) {
        ProgressiveScrollEdgeMath.resolveBottomSpec(compact = compact, night = night)
    }
    val reduceMotion = LocalUiRenderPolicy.current.reduceMotion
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
