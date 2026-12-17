package com.lumi.agentpocket.skin.glass.surface
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.ui.contract.render.UiRenderPolicy
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single cross-version real-time blur state (powered by Haze 1.7.2) used on Tablets and
 * Android 12 (API 31-32), paired with [LocalKyantBackdrop] on Android 13+ Phones for real
 * AGSL optical lens refraction + colorControls vibrancy (ISS-428).
 */
public val LocalPocketHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * Live hardware optical backdrop (Layer B — wallpaper + scrolling content, Android 13+ Phones only)
 * providing real curved-lens refraction (`lens`) and chromatic vibrancy (`colorControls`) behind
 * floating CHROME & MODAL Liquid Glass surfaces at 120Hz. Always `null` on Tablets, API < 33,
 * Smooth-First, and Paper.
 */
public val LocalKyantBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Ambient wallpaper-only optical backdrop (Layer A — silk/river/snowglobe wallpaper ONLY,
 * Android 13+ Phones only) so scrolling SURFACE cards and chat bubbles can run lightweight
 * zero-blur curved-edge `lens` refraction without any scrolling-content recursion or 120Hz drop.
 */
public val LocalKyantBgBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Pure policy deciding whether the viewport uses real AGSL `kyant-backdrop` optical lens refraction
 * (API 33+ Phones with live backdrop enabled) versus quarter-scale Haze 1.7.2 (Tablets & API 31-32).
 */
public fun shouldUseKyantOpticalBackdrop(
    liveBackdropEnabled: Boolean,
    isTablet: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = liveBackdropEnabled && !isTablet && sdkInt >= Build.VERSION_CODES.TIRAMISU

/**
 * Authoritative scrolling-surface FBO gate (ISS-445):
 * Real-time `kyant-backdrop` `colorControls + blur + lens` is reserved for floating `CHROME` & `MODAL`
 * overlays (TopBar, BottomNav, Composer, JumpPill, Orbs, Sheets, Sidebars) that float over crisp
 * scrolling UI. Scrolling `SURFACE` cards and chat bubbles sit over smooth wallpaper gradients and
 * render with zero-FBO crystal veil + exterior drop shadow + pooled C-infinity AGSL curved bevels,
 * eliminating 6-10 redundant per-frame `RenderEffect` FBOs during 120Hz scroll and idle ticks.
 */
public fun shouldUseScrollingSurfaceWallpaperLens(): Boolean = false

/**
 * Authoritative Phone `ViewportBackdropHost` zero-cascade topology gate (ISS-445):
 * On API 33+ Phones with embedded screen backdrop (`EMBED_SCREEN_BACKDROP`), separates static sky
 * (`bgKyantBackdrop`) and transparent scrolling content (`contentKyantBackdrop`) combined via
 * `rememberCombinedBackdrop` so animated seasonal particles (`SnowglobeParticleOverlay`) and
 * `RiverCurrentOverlay` draw strictly BETWEEN them without ever invalidating either `LayerBackdrop`.
 */
public fun shouldSplitKyantStaticSkyAndContent(
    useKyantOptical: Boolean,
    backingMode: GlassHazeSourceBackingMode,
): Boolean = useKyantOptical && backingMode == GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP

/**
 * Hard architectural invariant (ISS-445): animated seasonal particle layers (`SnowglobeParticleOverlay`)
 * MUST NEVER be nested inside a `Modifier.layerBackdrop(...)` or `Modifier.hazeSource(...)` capture
 * subtree, preventing 30fps full-screen blur/lens cascades and long-session thermal throttling.
 */
public fun shouldEmbedAnimatedParticlesInBackdropCapture(): Boolean = false

/**
 * On API 31-32, replaces continuous superellipse paths (which force slow Skia software path
 * clipping on Adreno 650 / Mali GPUs) with hardware-accelerated rounded shapes.
 */
public fun resolveFastGlassShape(
    shape: Shape,
    fallbackCornerDp: Dp = 24.dp,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Shape {
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) return shape
    return when (shape) {
        ContinuousCapsule -> CircleShape
        is ContinuousRoundedRectangle -> RoundedCornerShape(fallbackCornerDp)
        else -> shape
    }
}

/**
 * Resolves the linear Haze input scale for real-time RenderEffect blur:
 * - Tablets (`sw >= 600dp`, e.g. 2560x1600 4.1MP) or API < 33 (Android 12 RenderEffect):
 *   `0.25f` (`TABLET_SAFE_INPUT_SCALE`, 6.25% pixel area -> 4x lower GPU fill-rate & RenderThread
 *   commandIssue overhead than `0.5f`).
 * - API 33+ Phones: `0.5f` (`THERMAL_SAFE_INPUT_SCALE`, 25% pixel area).
 */
public fun resolveHazeInputScale(
    isTablet: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Float = if (isTablet || sdkInt < Build.VERSION_CODES.TIRAMISU) {
    PocketHazeDefaults.TABLET_SAFE_INPUT_SCALE
} else {
    PocketHazeDefaults.THERMAL_SAFE_INPUT_SCALE
}

/**
 * Authoritative live Haze activation gate (ISS-379):
 * Ensures lightweight render tiers (`SMOOTH_FIRST`, `BATTERY_SAVER`, disabled downsampled toggle,
 * API < 31, and non-optical skins like Paper) stay 100% free of full-screen live blur capture,
 * while `BALANCED` and `QUALITY_FIRST` on API 31+ tablets and API 33+ phones keep real-time blur.
 */
public fun shouldEnableLiveHazeBackdrop(
    captureContent: Boolean,
    floatingChrome: Boolean,
    supportsLiveBackdrop: Boolean,
    renderPolicy: UiRenderPolicy,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = captureContent &&
    floatingChrome &&
    supportsLiveBackdrop &&
    sdkInt >= Build.VERSION_CODES.S &&
    renderPolicy.backdropCaptureEnabled &&
    (renderPolicy.allowFullScreenBackdropCapture || renderPolicy.allowDownsampledOpticalBackdrop)

/**
 * Debounce interval after scroll settles before restoring live RenderEffect blur on
 * tablets / API < 33 devices (ISS-356). Short enough to feel instantaneous on finger lift
 * while absorbing chained fling gestures without blur thrash.
 */
public const val HAZE_SCROLL_SETTLE_RESUME_MS: Long = 96L

/**
 * Pure policy deciding whether active scroll/fling suspends per-frame Haze RenderEffect
 * re-blurring (switching in-place to Haze's zero-FBO `ScrimBlurEffect` + calibrated
 * `fallbackTint`, eliminating 5-7x per-frame DisplayList replay & RenderThread `commandIssue`
 * saturation measured at median 17ms on DBY-W09 API 31 120Hz).
 *
 * - Tablets (`sw >= 600dp`) and API < 33 (Android 12 RenderEffect): `true`.
 * - API 33+ Phones: `false` (retains continuous live blur during scroll).
 */
public fun shouldSuspendLiveHazeDuringScroll(
    isTablet: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = isTablet || sdkInt < Build.VERSION_CODES.TIRAMISU

public enum class HazeScrollTransitionAction {
    NONE,
    SUSPEND_BLUR,
    SCHEDULE_RESUME_BLUR,
}

/**
 * Pure deterministic scroll-to-blur state machine shared by `ViewportBackdropHost` and JVM
 * unit tests. Guarantees zero redundant transitions on repeated scroll callbacks and cancels
 * pending resume if a fresh drag/fling starts before [HAZE_SCROLL_SETTLE_RESUME_MS] elapses.
 */
public class HazeScrollBlurStateMachine {
    public var isScrolling: Boolean = false
        private set

    public var blurSuspended: Boolean = false
        private set

    public fun onScrollChanged(scrolling: Boolean): HazeScrollTransitionAction {
        if (scrolling) {
            val wasScrolling = isScrolling
            val wasSuspended = blurSuspended
            isScrolling = true
            blurSuspended = true
            return if (!wasSuspended || !wasScrolling) {
                HazeScrollTransitionAction.SUSPEND_BLUR
            } else {
                HazeScrollTransitionAction.NONE
            }
        }
        if (!isScrolling) {
            return HazeScrollTransitionAction.NONE
        }
        isScrolling = false
        return if (blurSuspended) {
            HazeScrollTransitionAction.SCHEDULE_RESUME_BLUR
        } else {
            HazeScrollTransitionAction.NONE
        }
    }

    public fun onSettleTimerFired(): Boolean {
        if (isScrolling || !blurSuspended) return false
        blurSuspended = false
        return true
    }

    public fun reset() {
        isScrolling = false
        blurSuspended = false
    }
}

/**
 * Pure policy deciding whether `ViewportBackdropHost` attaches a lightweight scroll observer:
 * - Tablets / API < 33 (`suspendHazeOnScroll == true`): suspends Haze blur during active fling.
 * - API 33+ Phones (`useKyantOptical == true`, `suspendHazeOnScroll == false`): `false` — seasonal
 *   particles already sit outside all capture layers and flow continuously during scroll (P-46I).
 */
public fun shouldObserveGlassScrollMotionGate(
    suspendHazeOnScroll: Boolean,
    useKyantOptical: Boolean,
): Boolean {
    @Suppress("UNUSED_VARIABLE")
    val ignoredOptical = useKyantOptical
    return suspendHazeOnScroll
}

/**
 * Lightweight refcounted scroll-activity gate inside `:skins:skin-glass` so animated backdrops
 * (`SnowglobeParticleOverlay`, `RiverBackdrop`) pause frame ticks during active scroll/fling
 * and resume seamlessly on settle without triggering Compose recomposition.
 */
internal object GlassScrollMotionGate {
    private val activeScrollHosts = AtomicInteger(0)

    val isScrolling: Boolean
        get() = activeScrollHosts.get() > 0

    fun activeCount(): Int = activeScrollHosts.get()

    fun beginScroll(): Int = activeScrollHosts.incrementAndGet()

    fun endScroll(): Int {
        while (true) {
            val current = activeScrollHosts.get()
            if (current <= 0) return 0
            val next = current - 1
            if (activeScrollHosts.compareAndSet(current, next)) return next
        }
    }

    fun reset() {
        activeScrollHosts.set(0)
    }
}

/**
 * Resolves a palette-harmonized translucent crystal fallback tint used by Haze's `ScrimBlurEffect`
 * whenever live blur is suspended during active scroll/fling (ISS-356) or unavailable.
 * Never returns pure opaque `Color.White`; balances wallpaper translucency with WCAG AAA ink contrast.
 */
public fun resolveHazeScrollFallbackTint(
    night: Boolean,
    bodyMid: Color,
    backdropMid: Color,
    overTextOverlay: Boolean,
    isModal: Boolean,
    emphasized: Boolean = false,
    accent: Color = Color.Unspecified,
): Color {
    val hasAccent = emphasized && accent != Color.Unspecified && accent.alpha > 0.01f
    return if (night) {
        val base = lerp(bodyMid.copy(alpha = 1f), backdropMid.copy(alpha = 1f), 0.20f)
        val tinted = if (hasAccent) lerp(base, accent.copy(alpha = 1f), 0.10f) else base
        val alpha = when {
            isModal -> 0.90f
            overTextOverlay -> 0.81f
            else -> 0.79f
        }
        tinted.copy(alpha = alpha)
    } else {
        val mix = when {
            isModal -> 0.24f
            overTextOverlay -> 0.34f
            else -> 0.32f
        }
        val base = lerp(Color.White, backdropMid.copy(alpha = 1f), mix)
        val tinted = if (hasAccent) lerp(base, accent.copy(alpha = 1f), 0.06f) else base
        val alpha = when {
            isModal -> 0.88f
            overTextOverlay -> 0.76f
            else -> 0.72f
        }
        tinted.copy(alpha = alpha)
    }
}

public object PocketHazeDefaults {
    const val DEFAULT_BLUR_RADIUS_DP: Float = 16f
    const val MODAL_BLUR_RADIUS_DP: Float = 22f
    const val THERMAL_SAFE_INPUT_SCALE: Float = 0.5f
    const val TABLET_SAFE_INPUT_SCALE: Float = 0.25f

    fun resolveStyle(
        night: Boolean,
        backgroundColor: Color,
        tintColor: Color,
        blurRadiusDp: Dp = DEFAULT_BLUR_RADIUS_DP.dp,
        fallbackTint: Color = Color.Unspecified,
    ): HazeStyle {
        val safeBlur = blurRadiusDp.value.coerceIn(4f, 32f).dp
        return HazeStyle(
            backgroundColor = backgroundColor,
            tints = listOf(HazeTint(tintColor)),
            blurRadius = safeBlur,
            noiseFactor = 0f,
            fallbackTint = if (fallbackTint != Color.Unspecified) HazeTint(fallbackTint) else HazeTint.Unspecified,
        )
    }

    /**
     * Applies Haze 1.7.2 blur at an adaptive linear input scale (`0.25f` on Tablets / API < 33,
     * `0.5f` on API 33+ Phones) to keep GPU fill-rate and RenderThread commandIssue within
     * 120Hz frame budgets during idle, scrolling, typing, and streaming.
     */
    @OptIn(ExperimentalHazeApi::class)
    fun Modifier.pocketHazeEffect(
        state: HazeState,
        style: HazeStyle,
        inputScale: Float = THERMAL_SAFE_INPUT_SCALE,
    ): Modifier = this.hazeEffect(state = state, style = style) {
        this.inputScale = HazeInputScale.Fixed(inputScale.coerceIn(0.1f, 1f))
    }
}

/**
 * Authoritative backing policy ensuring every Liquid Glass `Modifier.hazeSource` layer carries
 * an opaque `alpha = 1.0` backdrop before foreground text/cards draw on top of it (preventing
 * sharp underlying text from bleeding through transparent Haze regions on Tablet shells where
 * `ScreenBackdrop` is hoisted outside `ViewportBackdropHost`, P-3EE).
 */
public enum class GlassHazeSourceBackingMode {
    NONE,
    EMBED_SCREEN_BACKDROP,
    REPLAY_SHELL_BACKDROP_LAYER,
    FALLBACK_PALETTE_GRADIENT,
}

public fun resolveGlassHazeSourceBacking(
    hazeEnabled: Boolean,
    provideScreenBackdrop: Boolean,
    backdropProvidedByShell: Boolean,
    hasShellBackdropLayer: Boolean,
): GlassHazeSourceBackingMode {
    if (provideScreenBackdrop && !backdropProvidedByShell) {
        return GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP
    }
    if (!hazeEnabled) {
        return GlassHazeSourceBackingMode.NONE
    }
    return if (hasShellBackdropLayer) {
        GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER
    } else {
        GlassHazeSourceBackingMode.FALLBACK_PALETTE_GRADIENT
    }
}

public fun resolveShellBackdropReplayOffset(
    shellRootOrigin: Offset,
    hostRootOrigin: Offset,
): Offset = Offset(
    x = shellRootOrigin.x - hostRootOrigin.x,
    y = shellRootOrigin.y - hostRootOrigin.y,
)

internal class GlassShellBackdropCapture(
    val layer: GraphicsLayer,
    val readRootOrigin: () -> Offset,
    val readRecordedSize: () -> IntSize = { IntSize.Zero },
)

internal val LocalGlassShellBackdrop = staticCompositionLocalOf<GlassShellBackdropCapture?> { null }
internal val LocalInsideGlassHazeSource = staticCompositionLocalOf { false }
