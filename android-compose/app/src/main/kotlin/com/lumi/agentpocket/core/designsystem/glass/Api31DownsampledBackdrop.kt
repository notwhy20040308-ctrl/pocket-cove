package com.lumi.agentpocket

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure deterministic geometry, blur, and 120Hz scroll-throttling math for the API 31-32
 * downsampled real-time Liquid Glass backdrop pipeline (IDEA-046).
 *
 * Recording at 0.15x linear scale reduces pixel area by ~44x (e.g. 2560x1600 -> 384x240 on
 * MatePad 11), letting Android 12's hardware `RenderEffect.createChainEffect(vibrancy, blur)`
 * deliver deep creamy gaussian frost + saturated crystal vibrancy at < 0.5 ms while throttling
 * offscreen re-captures to 60 Hz (`MIN_RECORD_INTERVAL_MS = 16 ms`) during 120 Hz flings so the
 * main LazyColumn scrolls without triple-buffer backpressure.
 */
internal object DownsampledBackdropMath {
    const val DEFAULT_SCALE = 0.20f
    const val DEFAULT_BLUR_RADIUS_DP = 10f
    const val MIN_BUFFER_EDGE_PX = 4
    const val MAX_BUFFER_LONG_EDGE_PX = 480
    const val MIN_SCALED_BLUR_PX = 2.4f
    const val MAX_SCALED_BLUR_PX = 14.0f
    const val MIN_RECORD_INTERVAL_MS = 50L
    const val SCROLL_RECORD_INTERVAL_MS = 16L
    const val DEFAULT_TYPING_HOLD_MS = 700L

    fun resolveBufferSize(
        widthPx: Int,
        heightPx: Int,
        scale: Float = DEFAULT_SCALE,
    ): IntSize {
        if (widthPx <= 0 || heightPx <= 0) {
            return IntSize(MIN_BUFFER_EDGE_PX, MIN_BUFFER_EDGE_PX)
        }
        val clampedScale = scale.coerceIn(0.10f, 0.5f)
        val rawW = (widthPx * clampedScale).roundToInt().coerceAtLeast(MIN_BUFFER_EDGE_PX)
        val rawH = (heightPx * clampedScale).roundToInt().coerceAtLeast(MIN_BUFFER_EDGE_PX)
        val maxEdge = maxOf(rawW, rawH)
        if (maxEdge <= MAX_BUFFER_LONG_EDGE_PX) {
            return IntSize(rawW, rawH)
        }
        val capRatio = MAX_BUFFER_LONG_EDGE_PX.toFloat() / maxEdge.toFloat()
        return IntSize(
            width = (rawW * capRatio).roundToInt().coerceAtLeast(MIN_BUFFER_EDGE_PX),
            height = (rawH * capRatio).roundToInt().coerceAtLeast(MIN_BUFFER_EDGE_PX),
        )
    }

    fun resolveEffectiveScale(
        sourceWidthPx: Int,
        sourceHeightPx: Int,
        bufferSize: IntSize,
    ): Pair<Float, Float> {
        val sx = if (sourceWidthPx > 0) bufferSize.width.toFloat() / sourceWidthPx.toFloat() else DEFAULT_SCALE
        val sy = if (sourceHeightPx > 0) bufferSize.height.toFloat() / sourceHeightPx.toFloat() else DEFAULT_SCALE
        return sx.coerceIn(0.05f, 1f) to sy.coerceIn(0.05f, 1f)
    }

    fun resolveScaledBlurRadiusPx(
        blurRadiusDp: Float,
        density: Float,
        scale: Float = DEFAULT_SCALE,
    ): Float {
        val fullPx = blurRadiusDp.coerceAtLeast(1f) * density.coerceAtLeast(0.5f)
        return (fullPx * scale.coerceIn(0.10f, 0.5f)).coerceIn(MIN_SCALED_BLUR_PX, MAX_SCALED_BLUR_PX)
    }

    fun resolveRelativeOffset(
        captureRootPosition: Offset,
        surfaceRootPosition: Offset,
    ): Offset = Offset(
        x = surfaceRootPosition.x - captureRootPosition.x,
        y = surfaceRootPosition.y - captureRootPosition.y,
    )

    fun shouldRecordFrame(
        hasRecordedFrame: Boolean,
        nowMs: Long,
        lastRecordMs: Long,
        sizeChanged: Boolean,
        minIntervalMs: Long = MIN_RECORD_INTERVAL_MS,
        isScrolling: Boolean = false,
        justSettled: Boolean = false,
        scrollIntervalMs: Long = SCROLL_RECORD_INTERVAL_MS,
        pauseDuringScroll: Boolean = false,
        isTyping: Boolean = false,
    ): Boolean {
        if (!hasRecordedFrame || sizeChanged || justSettled) return true
        if (isTyping) return false
        if (isScrolling && pauseDuringScroll) return false
        val effectiveInterval = if (isScrolling) scrollIntervalMs else minIntervalMs
        return (nowMs - lastRecordMs) >= effectiveInterval
    }
}

/**
 * Resolves a hardware-fast analytic [Shape] (`Outline.Rounded`) on API < 33 devices where
 * `ContinuousRoundedRectangle` / `ContinuousCapsule` emit `Outline.Generic(Path)` that trigger
 * expensive CPU path tessellation & stencil clipping in Skia RenderThread (`commandIssue` 35-45 ms).
 * On API >= 33 (where native AGSL `kyant.backdrop` runs), preserves the original superellipse shape.
 */
internal fun resolveFastGlassShape(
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
 * Shared downsampled blurred backdrop holder (IDEA-046 / ISS-356).
 *
 * Uses a two-stage hardware layer pipeline:
 * 1. [layer] records the 0.15x viewport and attaches Android 12's `RenderEffect(Vibrancy + Blur)`.
 * 2. [bakedLayer] has `LayerCompositingStrategy.Offscreen` and draws [layer] ONCE per capture tick
 *    into a tiny (~384x240) cached hardware texture with NO RenderEffect of its own.
 *
 * Every floating glass island simply blits [bakedLayer] (~0.05ms GPU texture copy), preventing
 * Skia from re-evaluating the Gaussian Blur RenderEffect 4x per frame on 120Hz MatePad 11!
 */
@Stable
internal class DownsampledBackdropState(
    val layer: GraphicsLayer,
    val bakedLayer: GraphicsLayer = layer,
    val targetScale: Float = DownsampledBackdropMath.DEFAULT_SCALE,
) : ViewportSurfaceObserver {
    var rootPosition: Offset by mutableStateOf(Offset.Zero)
    var lastCoords: LayoutCoordinates? = null
    var sourceWidthPx: Int = 0
    var sourceHeightPx: Int = 0
    var scaleX: Float = targetScale
    var scaleY: Float = targetScale
    var hasRecordedFrame: Boolean by mutableStateOf(false)
    var frameRevision: Int by mutableIntStateOf(0)
    var contentDirtyNonce: Int by mutableIntStateOf(0)
    var lastRecordUptimeMs: Long = 0L
    @Volatile var scrollInProgress: Boolean = false
    @Volatile var typingHoldUntilUptimeMs: Long = 0L
    internal var lastObservedScrolling: Boolean = false
    internal var pendingSettleRefresh: Boolean = false
    internal var activeIdleIntervalMs: Long = DownsampledBackdropMath.MIN_RECORD_INTERVAL_MS
    internal var activeScrollIntervalMs: Long = DownsampledBackdropMath.SCROLL_RECORD_INTERVAL_MS
    internal var activePauseDuringScroll: Boolean = false
    internal var lastBaseBitmap: androidx.compose.ui.graphics.ImageBitmap? = null
    internal var lastBaseColors: List<Color>? = null
    internal var lastNight: Boolean? = null

    fun updateScrollInProgress(scrolling: Boolean) {
        val wasScrolling = scrollInProgress
        scrollInProgress = scrolling
        if (wasScrolling && !scrolling) {
            pendingSettleRefresh = true
            contentDirtyNonce = contentDirtyNonce + 1
        }
    }

    override fun onViewportRegionsChanged(
        paneKey: String,
        viewportLeftInRootPx: Float,
        viewportTopInRootPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        regions: List<ViewportContentRegion>,
    ) {
        if (DownsampledBackdropCaptureGuard.isRecording) return
        val nowMs = SystemClock.uptimeMillis()
        if (isTypingActive(nowMs)) return
        val scrolling = scrollInProgress
        if (scrolling && activePauseDuringScroll) return
        val minInterval = if (scrolling) activeScrollIntervalMs else activeIdleIntervalMs
        if (!hasRecordedFrame || (nowMs - lastRecordUptimeMs) >= minInterval) {
            contentDirtyNonce = contentDirtyNonce + 1
        }
    }

    fun markTypingActivity(
        nowMs: Long = SystemClock.uptimeMillis(),
        holdMs: Long = DownsampledBackdropMath.DEFAULT_TYPING_HOLD_MS,
    ) {
        val until = nowMs + holdMs.coerceAtLeast(0L)
        if (until > typingHoldUntilUptimeMs) {
            typingHoldUntilUptimeMs = until
        }
    }

    fun isTypingActive(nowMs: Long = SystemClock.uptimeMillis()): Boolean =
        nowMs < typingHoldUntilUptimeMs

    fun resetRecordedFrame() {
        hasRecordedFrame = false
        lastRecordUptimeMs = 0L
    }

    private var appliedBlurPx: Float = -1f
    private var appliedNight: Boolean? = null

    fun ensureBlurAndVibrancyEffect(blurPx: Float, night: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (appliedNight == night && abs(blurPx - appliedBlurPx) < 0.35f) return
        appliedBlurPx = blurPx
        appliedNight = night
        layer.clip = true
        if (bakedLayer !== layer) {
            bakedLayer.clip = true
            bakedLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
        }
        // Single pure hardware Gaussian blur pass on API 31-32: chaining ColorMatrixColorFilter
        // doubled Adreno 650 commandIssueUs (22-32ms spikes on MatePad 11). Satin body opacity
        // in UnifiedGlassSurface handles text diffusion without an extra GPU shader pass.
        layer.renderEffect = AndroidRenderEffect
            .createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            .asComposeRenderEffect()
    }
}

internal val LocalDownsampledBackdrop = staticCompositionLocalOf<DownsampledBackdropState?> { null }

@Composable
internal fun rememberDownsampledBackdropState(
    scale: Float = DownsampledBackdropMath.DEFAULT_SCALE,
): DownsampledBackdropState {
    val sourceLayer = rememberGraphicsLayer()
    val bakedLayer = rememberGraphicsLayer()
    return remember(sourceLayer, bakedLayer, scale) {
        bakedLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
        DownsampledBackdropState(
            layer = sourceLayer,
            bakedLayer = bakedLayer,
            targetScale = scale,
        )
    }
}

/**
 * Records the live scrolling viewport into [state] at 0.15x linear scale (1/44 pixel area)
 * with a single shared API 31+ hardware `Vibrancy + Deep Blur` RenderEffect chain.
 *
 * When [baseBackdropColors] is provided (e.g. inside `PadWorkbenchShell` where the shell paints the
 * atmospheric wallpaper externally), fills the tiny 384x240 buffer directly with the theme gradient
 * instead of double-drawing a full 2560x1600 screen backdrop!
 *
 * During 120Hz flings, caps offscreen re-recording to 60Hz (`MIN_RECORD_INTERVAL_MS = 16 ms`) so
 * every odd frame pays zero duplicate `drawContent()` traversal and zero FBO rasterization.
 */
internal object DownsampledBackdropCaptureGuard {
    @Volatile
    var isRecording: Boolean = false
}

internal fun Modifier.captureDownsampledBackdrop(
    state: DownsampledBackdropState?,
    night: Boolean,
    enabled: Boolean = true,
    blurRadiusDp: Dp = DownsampledBackdropMath.DEFAULT_BLUR_RADIUS_DP.dp,
    baseBackdropColors: List<Color>? = null,
    baseBackdropBitmap: androidx.compose.ui.graphics.ImageBitmap? = null,
    budget: BackdropCaptureBudget? = null,
    includeForegroundContent: Boolean = true,
): Modifier {
    if (state == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || budget?.enabled == false) return this
    val effectiveBlurDp = budget?.blurRadiusDp?.dp ?: blurRadiusDp
    val effectiveScale = budget?.scale ?: state.targetScale
    val idleIntervalMs = budget?.idleRecordIntervalMs ?: DownsampledBackdropMath.MIN_RECORD_INTERVAL_MS
    val scrollIntervalMs = budget?.scrollRecordIntervalMs ?: DownsampledBackdropMath.SCROLL_RECORD_INTERVAL_MS
    val pauseDuringScroll = budget?.pauseDuringScroll ?: false
    state.activeIdleIntervalMs = idleIntervalMs
    state.activeScrollIntervalMs = scrollIntervalMs
    state.activePauseDuringScroll = pauseDuringScroll
    return this
        .onPlaced { coords ->
            state.lastCoords = coords
            val pos = coords.positionInRoot()
            if (abs(pos.x - state.rootPosition.x) > 0.5f || abs(pos.y - state.rootPosition.y) > 0.5f) {
                state.rootPosition = pos
            }
        }
        .drawWithContent {
            // Subscribe to draw-only contentDirtyNonce so scrolling/streaming inside child graphicsLayers
            // (e.g. edgeArcStageBackdrop / LazyColumn) triggers throttled offscreen refreshes without recomposition.
            @Suppress("UNUSED_VARIABLE")
            val dirtyTick = state.contentDirtyNonce
            drawContent()
            if (!enabled) return@drawWithContent
            // Prevent nested GraphicsLayer.record() collisions (e.g. outer shell + inner chat) on API 31-32:
            // recording an inner RenderNode while an ancestor RenderNode is recording corrupts the outer layer.
            if (DownsampledBackdropCaptureGuard.isRecording) return@drawWithContent
            val w = size.width.roundToInt()
            val h = size.height.roundToInt()
            if (w < 4 || h < 4) return@drawWithContent
            val nowMs = SystemClock.uptimeMillis()
            val baseChanged = baseBackdropBitmap !== state.lastBaseBitmap ||
                baseBackdropColors != state.lastBaseColors ||
                night != state.lastNight
            val sizeChanged = w != state.sourceWidthPx || h != state.sourceHeightPx || baseChanged
            if (!includeForegroundContent) {
                // Silk-only mode (fallback): bake blurred silk aurora ONCE on init / resize / palette change.
                if (state.hasRecordedFrame && !sizeChanged) return@drawWithContent
            } else {
                val scrolling = state.scrollInProgress
                val justSettled = (state.lastObservedScrolling && !scrolling) || state.pendingSettleRefresh
                state.lastObservedScrolling = scrolling
                val typing = state.isTypingActive(nowMs)
                if (!DownsampledBackdropMath.shouldRecordFrame(
                        hasRecordedFrame = state.hasRecordedFrame,
                        nowMs = nowMs,
                        lastRecordMs = state.lastRecordUptimeMs,
                        sizeChanged = sizeChanged,
                        minIntervalMs = idleIntervalMs,
                        isScrolling = scrolling,
                        justSettled = justSettled,
                        scrollIntervalMs = scrollIntervalMs,
                        pauseDuringScroll = pauseDuringScroll,
                        isTyping = typing,
                    )
                ) {
                    return@drawWithContent
                }
            }
            state.pendingSettleRefresh = false
            val buf = DownsampledBackdropMath.resolveBufferSize(w, h, effectiveScale)
            val (effSx, effSy) = DownsampledBackdropMath.resolveEffectiveScale(w, h, buf)
            val blurPx = DownsampledBackdropMath.resolveScaledBlurRadiusPx(
                blurRadiusDp = effectiveBlurDp.value,
                density = density,
                scale = minOf(effSx, effSy),
            )
            state.sourceWidthPx = w
            state.sourceHeightPx = h
            state.scaleX = effSx
            state.scaleY = effSy
            state.lastRecordUptimeMs = nowMs
            state.ensureBlurAndVibrancyEffect(blurPx = blurPx, night = night)
            DownsampledBackdropCaptureGuard.isRecording = true
            try {
                state.layer.record(size = buf) {
                    if (baseBackdropBitmap != null) {
                        drawImage(
                            image = baseBackdropBitmap,
                            dstSize = buf,
                        )
                    } else if (!baseBackdropColors.isNullOrEmpty()) {
                        if (baseBackdropColors.size == 1) {
                            drawRect(color = baseBackdropColors.first())
                        } else {
                            drawRect(
                                brush = Brush.linearGradient(
                                    colors = baseBackdropColors,
                                    start = Offset.Zero,
                                    end = Offset(buf.width.toFloat(), buf.height.toFloat()),
                                )
                            )
                        }
                    }
                    if (includeForegroundContent) {
                        scale(scaleX = effSx, scaleY = effSy, pivot = Offset.Zero) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
                if (state.bakedLayer !== state.layer) {
                    state.bakedLayer.record(size = buf) {
                        drawLayer(state.layer)
                    }
                }
                state.lastBaseBitmap = baseBackdropBitmap
                state.lastBaseColors = baseBackdropColors
                state.lastNight = night
                state.hasRecordedFrame = true
                state.frameRevision = state.frameRevision + 1
            } finally {
                DownsampledBackdropCaptureGuard.isRecording = false
            }
        }
}

private class SurfaceRootOffsetHolder {
    var rootPosition: Offset = Offset.Zero
}

/**
 * Renders real-time blurred, vibrant, sculpted Liquid Glass on API 31-32 & BALANCED tablets using
 * strictly ONE `drawLayer` call per island + hardware analytic `Outline.Rounded` geometry
 * (zero CPU Path tessellation, zero redundant pass-2 `drawLayer` FBO binds).
 */
@Composable
internal fun Modifier.drawDownsampledLiquidGlass(
    backdrop: DownsampledBackdropState,
    shape: Shape,
    night: Boolean,
    tint: Color,
    style: LiquidGlassStyle,
    surfaceCore: Color,
    borderWidth: Dp,
    fallbackCornerDp: Dp = 24.dp,
): Modifier {
    val fastShape = remember(shape, fallbackCornerDp) {
        resolveFastGlassShape(shape = shape, fallbackCornerDp = fallbackCornerDp)
    }
    val offsetHolder = remember { SurfaceRootOffsetHolder() }
    val active = style == LiquidGlassStyle.ACTIVE_LENS
    val isOpaqueModalShield = surfaceCore != Color.Unspecified && surfaceCore.alpha >= 0.85f
    return this
        .onPlaced { coords ->
            offsetHolder.rootPosition = coords.positionInRoot()
        }
        // Cached single-pass analytic ambient lift shadow outside the clip (zero per-frame Outline allocation)
        .drawWithCache {
            val shadowOutline = if (!isOpaqueModalShield) fastShape.createOutline(size, layoutDirection, this) else null
            val ambientColor = if (night) Color.Black.copy(alpha = 0.34f) else Color(0xFF0A1B33).copy(alpha = 0.075f)
            val shadowOffsetPx = 2.5.dp.toPx()
            onDrawBehind {
                if (shadowOutline != null) {
                    translate(left = 0f, top = shadowOffsetPx) {
                        drawOutline(outline = shadowOutline, color = ambientColor)
                    }
                }
            }
        }
        .clip(fastShape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
            val pigment = resolveDayGlassPigment(tint)
            val edge = resolveDayGlassEdgeColor(tint)

            val recipe = GlassMaterialSource.resolve(night = night)
            // Smoked dark obsidian crystal veil (Night) or airy crystal veil (Day) driven by GlassMaterialSource
            val bodyBrush = if (isOpaqueModalShield) {
                val baseRgb = surfaceCore.copy(alpha = 1f)
                val shieldAlpha = surfaceCore.alpha.coerceIn(0.88f, 0.95f)
                Brush.verticalGradient(
                    0.00f to baseRgb.copy(alpha = (shieldAlpha + 0.02f).coerceAtMost(0.96f)),
                    1.00f to baseRgb.copy(alpha = shieldAlpha),
                )
            } else if (night) {
                val baseNight = if (surfaceCore != Color.Unspecified) {
                    surfaceCore.copy(alpha = 1f)
                } else {
                    recipe.bodyMid
                }
                val tintedNight = if (hasTint && active) lerp(baseNight, tint.copy(alpha = 1f), 0.16f) else baseNight
                val topA = if (active) 0.60f else 0.56f
                val midA = if (active) 0.50f else 0.46f
                val botA = if (active) 0.56f else 0.52f
                Brush.verticalGradient(
                    0.00f to lerp(tintedNight, recipe.bodyTop, 0.40f).copy(alpha = topA),
                    0.46f to tintedNight.copy(alpha = midA),
                    1.00f to lerp(tintedNight, recipe.bodyBottom, 0.35f).copy(alpha = botA),
                )
            } else {
                val baseDay = if (active && hasTint) lerp(recipe.bodyTop, pigment, 0.12f) else recipe.bodyTop
                val topA = if (active) 0.46f else 0.42f
                val midA = if (active) 0.30f else 0.24f
                val botA = if (active) 0.38f else 0.34f
                Brush.verticalGradient(
                    0.00f to recipe.bodyTop.copy(alpha = topA),
                    0.42f to baseDay.copy(alpha = midA),
                    1.00f to lerp(baseDay, pigment, if (hasTint) 0.07f else 0.02f).copy(alpha = botA),
                )
            }

            // Sculpted top skylight meniscus matching Phone's night crystal dome + day glass bevel
            val meniscusBrush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = if (night) recipe.topSheenAlpha * 1.4f else 0.58f),
                0.18f to Color.White.copy(alpha = if (night) 0.03f else 0.18f),
                0.42f to Color.Transparent,
                0.82f to Color.Transparent,
                1.00f to if (night) {
                    recipe.rimColor.copy(alpha = 0.06f)
                } else {
                    Color.White.copy(alpha = 0.24f)
                },
            )

            // Crisp razor-thin 45-degree Fresnel rim driven by GlassMaterialSource.rimColor
            val normal = Offset(1f / w, 1f / h)
            val lightAxis = normal * (2f / normal.getDistanceSquared())
            val fresnelRimBrush = if (night) {
                val rimAccent = if (hasTint && active) lerp(recipe.rimColor, tint, 0.22f) else recipe.rimColor
                Brush.linearGradient(
                    0.00f to rimAccent.copy(alpha = 0.44f),
                    0.24f to rimAccent.copy(alpha = 0.20f),
                    0.62f to Color.White.copy(alpha = 0.08f),
                    1.00f to rimAccent.copy(alpha = 0.26f),
                    start = Offset.Zero,
                    end = lightAxis,
                )
            } else {
                Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.94f),
                    0.20f to Color.White.copy(alpha = 0.78f),
                    0.48f to edge.copy(alpha = 0.14f),
                    0.76f to Color.White.copy(alpha = 0.28f),
                    1.00f to Color.White.copy(alpha = 0.74f),
                    start = Offset.Zero,
                    end = lightAxis,
                )
            }
            // Note: outer half of stroke is clipped by clip(fastShape), so 1.7dp stroke draws a crisp 0.85dp hairline rim
            val rimStroke = Stroke(width = (borderWidth.coerceIn(0.75.dp, 0.95.dp) * 2f).toPx())

            onDrawBehind {
                if (backdrop.hasRecordedFrame && !isOpaqueModalShield) {
                    val rel = DownsampledBackdropMath.resolveRelativeOffset(
                        captureRootPosition = backdrop.rootPosition,
                        surfaceRootPosition = offsetHolder.rootPosition,
                    )
                    val invSx = 1f / backdrop.scaleX.coerceAtLeast(0.05f)
                    val invSy = 1f / backdrop.scaleY.coerceAtLeast(0.05f)

                    // Single GPU-blit drawLayer sampling the offscreen-baked blurred hardware texture
                    translate(left = -rel.x, top = -rel.y) {
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero) {
                            drawLayer(backdrop.bakedLayer)
                        }
                    }
                }

                drawOutline(outline = outline, brush = bodyBrush)
                drawOutline(outline = outline, brush = meniscusBrush)
                drawOutline(outline = outline, brush = fresnelRimBrush, style = rimStroke)
            }
        }
}
