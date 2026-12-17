package com.lumi.agentpocket.skin.glass.snowglobe
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.skin.glass.GlassLiveModeOverride
import com.lumi.agentpocket.skin.glass.GlassLiveMotionConfig
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassLiveParticleConfig
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.LocalUiSurfaceRenderState
import com.lumi.agentpocket.ui.contract.render.UiSurfaceMotionGovernor
import com.lumi.agentpocket.ui.contract.render.UiSurfaceRoleId
import com.lumi.agentpocket.ui.contract.render.resolveResponsiveFrostIntensity
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

public const val SNOWGLOBE_PALETTE_ID: String = "snowglobe"

/**
 * Physical ice-crystal and snowglobe particle morphologies (100% pure-code rendered):
 * - [DENDRITE]: 6-fold stellar dendritic ice crystal with hexagonal prism core.
 * - [HEX_PLATE]: translucent faceted hexagonal ice crystal plate.
 * - [FLURRY]: soft organic feathery snowglobe powder puff.
 * - [DIAMOND_DUST]: microscopic suspended ice-glitter speck shimmering in liquid/air.
 */
public enum class SnowFlakeKind {
    DENDRITE,
    HEX_PLATE,
    FLURRY,
    DIAMOND_DUST,
}

/**
 * Authoritative snowfall & warm Christmas snowglobe lighting profile separating
 * Night ("圣诞水晶球": calm liquid-suspended swirl + warm twinkling fairy lights + cozy hearth bokeh)
 * from Day ("冬日雪景": brisker diagonal Nordic winter breeze + warm winter-morning sunlight motes).
 */
public data class SnowglobeSnowProfile(
    val nightMode: Boolean,
    val dendriteCount: Int,
    val hexPlateCount: Int,
    val flurryCount: Int,
    val diamondDustCount: Int,
    val warmOrbCount: Int,
    val fairyLightCount: Int,
    val baseFallSpeedNorm: Float,
    val baseWindXNorm: Float,
    val swayAmplitudeNorm: Float,
    val swayFreqRad: Float,
    val gustAmplitudeNorm: Float,
    val frameStepNanos: Long,
) {
    val flakeCount: Int
        get() = dendriteCount + hexPlateCount + flurryCount + diamondDustCount
}

public fun resolveSnowglobeSnowProfile(nightMode: Boolean): SnowglobeSnowProfile =
    if (nightMode) {
        SnowglobeSnowProfile(
            nightMode = true,
            dendriteCount = 10,
            hexPlateCount = 8,
            flurryCount = 24,
            diamondDustCount = 34,
            warmOrbCount = 10,
            fairyLightCount = 9,
            baseFallSpeedNorm = 0.032f,
            baseWindXNorm = 0.006f,
            swayAmplitudeNorm = 0.024f,
            swayFreqRad = 0.62f,
            gustAmplitudeNorm = 0.004f,
            frameStepNanos = 33_333_333L,
        )
    } else {
        SnowglobeSnowProfile(
            nightMode = false,
            dendriteCount = 11,
            hexPlateCount = 9,
            flurryCount = 22,
            diamondDustCount = 26,
            warmOrbCount = 6,
            fairyLightCount = 5,
            baseFallSpeedNorm = 0.068f,
            baseWindXNorm = 0.044f,
            swayAmplitudeNorm = 0.015f,
            swayFreqRad = 1.12f,
            gustAmplitudeNorm = 0.018f,
            frameStepNanos = 33_333_333L,
        )
    }

public data class SnowParticleState(
    val kind: SnowFlakeKind,
    val x: Float,
    val y: Float,
    val sizeDp: Float,
    val alpha: Float,
    val depth: Float,
    val spinDeg: Float,
    val tumbleScaleX: Float,
)

public data class SnowglobeBokehOrbState(
    val x: Float,
    val y: Float,
    val radiusDp: Float,
    val alpha: Float,
    val hueIndex: Int,
)

public data class ChristmasFairyLightState(
    val x: Float,
    val y: Float,
    val radiusDp: Float,
    val intensity: Float,
    val hueIndex: Int,
)

private fun frac(value: Float): Float {
    val m = value % 1f
    return if (m < 0f) m + 1f else m
}

private fun hashSeed(index: Int, salt: Float): Float =
    frac(sin((index + 1) * 12.9898f + salt * 78.233f) * 43758.547f)

public fun resolveParticleKind(index: Int, profile: SnowglobeSnowProfile): SnowFlakeKind {
    val hexEnd = profile.dendriteCount + profile.hexPlateCount
    val flurryEnd = hexEnd + profile.flurryCount
    return when {
        index < profile.dendriteCount -> SnowFlakeKind.DENDRITE
        index < hexEnd -> SnowFlakeKind.HEX_PLATE
        index < flurryEnd -> SnowFlakeKind.FLURRY
        else -> SnowFlakeKind.DIAMOND_DUST
    }
}

/**
 * Deterministic directional cold-shoulder mode (0: upper-right frost mist, 1: lower-right frost mist)
 * anchored strictly away from top-left card icons so icons and labels stay 100% unobstructed.
 */
public fun resolveAsymmetricFrostMode(widthPx: Float, heightPx: Float): Int {
    val bucket = ((widthPx * 0.019f + heightPx * 0.047f).roundToInt() and 0x7FFFFFFF)
    return bucket % 2
}

private val stableFrostInstanceCounter = AtomicInteger(1)

public data class StableFrostInstance(
    val ordinal: Int,
    val seed: Float,
    val autoMode: Int,
)

/**
 * Allocates a stable per-composable frost identity whose seed and corner mode NEVER depend
 * on live width/height (preventing frost teleportation and jitter during keyboard/sheet resizes).
 */
public fun allocateStableFrostInstance(): StableFrostInstance {
    val ord = stableFrostInstanceCounter.getAndIncrement() and 0x7FFFFFFF
    val seed = ((ord * 0.61803399f) % 1f) * 18.0f + 1.1f
    val autoMode = ord % 2
    return StableFrostInstance(ordinal = ord, seed = seed, autoMode = autoMode)
}

/**
 * Resolves a deterministic frost corner anchor (`0 = top-right`, `1 = bottom-right`) from stable
 * instance identity, surface role, and hot-reloaded `motion.frostAnchor` without reading live pixels.
 */
public fun resolveStableFrostMode(
    instance: StableFrostInstance,
    snowLip: Boolean,
    surfaceRole: UiSurfaceRoleId,
    frostAnchor: String?,
): Int {
    if (snowLip || surfaceRole == UiSurfaceRoleId.CHROME || surfaceRole == UiSurfaceRoleId.MODAL || surfaceRole == UiSurfaceRoleId.INPUT) {
        return 0
    }
    return when (frostAnchor?.trim()?.lowercase()) {
        "bottom-right" -> 1
        "auto" -> instance.autoMode
        else -> 0
    }
}

public fun evaluateSnowParticle(
    index: Int,
    timeSec: Float,
    profile: SnowglobeSnowProfile,
): SnowParticleState {
    val kind = resolveParticleKind(index, profile)
    val seedX = hashSeed(index, 1.37f)
    val seedY = hashSeed(index, 4.91f)
    val depthRaw = hashSeed(index, 9.13f)
    val depth = 0.28f + depthRaw * 0.72f
    val phase = hashSeed(index, 15.73f) * (2f * PI.toFloat())
    val speedScale = when (kind) {
        SnowFlakeKind.DENDRITE -> 0.64f + depth * 0.62f
        SnowFlakeKind.HEX_PLATE -> 0.58f + depth * 0.56f
        SnowFlakeKind.FLURRY -> 0.52f + depth * 0.78f
        SnowFlakeKind.DIAMOND_DUST -> 0.34f + depth * 0.44f
    }

    val y = frac(seedY + timeSec * profile.baseFallSpeedNorm * speedScale)

    val gust = sin(timeSec * 0.36f + seedY * 2.4f) * profile.gustAmplitudeNorm
    val driftX = (profile.baseWindXNorm + gust) * (0.62f + depth * 0.58f) * timeSec
    val swayPrimary = sin(timeSec * profile.swayFreqRad * (0.70f + depth * 0.46f) + phase) *
        profile.swayAmplitudeNorm * (0.55f + depth * 0.65f)
    val swaySecondary = if (profile.nightMode) {
        cos(timeSec * 0.38f + phase * 1.7f) * 0.012f * depth
    } else {
        sin(timeSec * 1.85f + phase * 1.3f) * 0.005f * depth
    }
    val x = frac(seedX + driftX + swayPrimary + swaySecondary)

    val tumbleFreq = if (profile.nightMode) 0.58f + depth * 0.42f else 0.95f + depth * 0.65f
    val tumbleCos = cos(timeSec * tumbleFreq + phase * 1.4f)
    val tumbleScaleX = when (kind) {
        SnowFlakeKind.DENDRITE, SnowFlakeKind.HEX_PLATE -> 0.44f + 0.56f * abs(tumbleCos)
        SnowFlakeKind.FLURRY, SnowFlakeKind.DIAMOND_DUST -> 1.0f
    }
    val crystalGlint = if (kind == SnowFlakeKind.DENDRITE || kind == SnowFlakeKind.HEX_PLATE) {
        val faceOn = abs(tumbleCos)
        0.72f + 0.28f * faceOn * faceOn
    } else {
        0.60f + 0.40f * (0.5f + 0.5f * sin(timeSec * (1.8f + depth * 1.5f) + phase))
    }

    val sizeDp = when (kind) {
        SnowFlakeKind.DENDRITE -> if (profile.nightMode) 11.5f + depth * 9.0f else 12.0f + depth * 9.5f
        SnowFlakeKind.HEX_PLATE -> if (profile.nightMode) 9.5f + depth * 7.5f else 10.5f + depth * 8.0f
        SnowFlakeKind.FLURRY -> 5.0f + depth * 7.0f
        SnowFlakeKind.DIAMOND_DUST -> 1.3f + depth * 1.5f
    }

    val alpha = when (kind) {
        SnowFlakeKind.DENDRITE -> (if (profile.nightMode) 0.84f else 0.90f) * crystalGlint
        SnowFlakeKind.HEX_PLATE -> (if (profile.nightMode) 0.78f else 0.86f) * crystalGlint
        SnowFlakeKind.FLURRY -> (if (profile.nightMode) 0.34f + depth * 0.34f else 0.42f + depth * 0.34f) * crystalGlint
        SnowFlakeKind.DIAMOND_DUST -> (if (profile.nightMode) 0.24f + depth * 0.54f else 0.30f + depth * 0.48f) * crystalGlint
    }.coerceIn(0.14f, 0.96f)

    val spinRateDeg = when (kind) {
        SnowFlakeKind.DENDRITE -> if (profile.nightMode) 14f else 28f
        SnowFlakeKind.HEX_PLATE -> if (profile.nightMode) 18f else 34f
        else -> 8f
    }
    val spinDir = if (index % 2 == 0) 1f else -1f
    val spinDeg = ((phase * 180f / PI.toFloat()) + timeSec * spinRateDeg * spinDir) % 360f

    return SnowParticleState(
        kind = kind,
        x = x,
        y = y,
        sizeDp = sizeDp,
        alpha = alpha,
        depth = depth,
        spinDeg = spinDeg,
        tumbleScaleX = tumbleScaleX,
    )
}

public fun evaluateBokehOrb(
    index: Int,
    timeSec: Float,
    nightMode: Boolean,
): SnowglobeBokehOrbState {
    val sx = hashSeed(index + 300, 2.71f)
    val sy = hashSeed(index + 300, 7.19f)
    val phase = hashSeed(index + 300, 11.43f) * (2f * PI.toFloat())
    val depth = 0.30f + hashSeed(index + 300, 19.07f) * 0.70f
    val yMin = if (nightMode) 0.66f else 0.70f
    val ySpan = if (nightMode) 0.28f else 0.24f
    val y = yMin + frac(sy - timeSec * (0.006f + depth * 0.005f)) * ySpan
    val x = frac(sx + sin(timeSec * 0.26f + phase) * 0.032f)
    val breath = 0.64f + 0.36f * sin(timeSec * (0.78f + depth * 0.45f) + phase)
    val edgeFade = sin(((y - yMin) / ySpan).coerceIn(0f, 1f) * PI.toFloat()).coerceIn(0f, 1f)
    return SnowglobeBokehOrbState(
        x = x,
        y = y,
        radiusDp = (if (nightMode) 16f else 18f) + depth * (if (nightMode) 22f else 22f),
        alpha = ((if (nightMode) 0.28f else 0.26f) * breath * edgeFade).coerceIn(0f, 0.36f),
        hueIndex = index % 4,
    )
}

/**
 * Evaluates code-rendered warm Christmas fairy-light bulbs draped gracefully along the very top
 * status-bar catenary and lower dock horizon (leaving the middle reading zone serene & readable)
 * with smooth independent candle-breath illumination.
 */
public fun evaluateFairyLight(
    index: Int,
    timeSec: Float,
    nightMode: Boolean,
): ChristmasFairyLightState {
    // Top garland (indices 0..4) + lower hearth fairy lights (indices 5..8 in night mode)
    val phase = index * 1.37f + 0.45f
    val candleBreath = 0.74f + 0.26f * sin(timeSec * (1.15f + (index % 3) * 0.28f) + phase) *
        (0.85f + 0.15f * cos(timeSec * 0.58f + phase * 1.7f))

    if (index < 5) {
        val fracX = 0.12f + index * 0.19f
        val sag = sin(((fracX - 0.12f) / 0.76f).coerceIn(0f, 1f) * PI.toFloat())
        val y = 0.038f + sag * 0.026f
        return ChristmasFairyLightState(
            x = fracX,
            y = y,
            radiusDp = if (nightMode) 22f + (index % 2) * 5f else 24f + (index % 2) * 4f,
            intensity = ((if (nightMode) 0.42f else 0.30f) * candleBreath).coerceIn(0.12f, 0.52f),
            hueIndex = if (index == 3) 2 else index % 2,
        )
    }

    val lowIdx = index - 5
    val lowPositions = arrayOf(
        0.18f to 0.89f,
        0.41f to 0.92f,
        0.67f to 0.89f,
        0.86f to 0.86f,
    )
    val (lx, ly) = lowPositions[lowIdx % lowPositions.size]
    return ChristmasFairyLightState(
        x = lx,
        y = ly,
        radiusDp = 30f + (lowIdx % 2) * 8f,
        intensity = (0.50f * candleBreath).coerceIn(0.18f, 0.60f),
        hueIndex = if (lowIdx == 3) 2 else lowIdx % 2,
    )
}

public const val SNOWGLOBE_DEFAULT_FPS: Int = 30
public const val SNOWGLOBE_TABLET_API31_MAX_FPS: Int = 20
public const val SNOWGLOBE_TABLET_API31_FRAME_STEP_NANOS: Long = 50_000_000L
public const val SNOWGLOBE_STATIC_SKY_TIME_SEC: Float = 4.2f

public fun isSnowglobeSeasonalBackdrop(
    nightMode: Boolean,
    palette: String,
    liveMode: GlassLiveModeOverride? = GlassLiveOverrides.modeFor(palette = palette, night = nightMode),
): Boolean = GlassSkinManifest.meta.palette(palette, nightMode)?.seasonalBackdrop == true ||
    liveMode?.hasCustomBackdrop == true

/**
 * Pure particle-tick pause gate shared by [SnowglobeParticleOverlay] on BOTH phones and tablets:
 * because seasonal particles render strictly OUTSIDE all backdrop capture layers (ISS-445),
 * normal list scrolling keeps snowflakes drifting smoothly without mid-air freezes, pausing only
 * during active surface/IME resizes when [pauseOnResize] is enabled.
 */
public fun shouldPauseSnowglobeParticleTick(
    pauseOnResize: Boolean,
    isResizing: Boolean,
    isScrolling: Boolean = false,
): Boolean {
    @Suppress("UNUSED_VARIABLE")
    val ignoredScroll = isScrolling
    return pauseOnResize && isResizing
}

public data class SnowglobeFrostRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    public val width: Float
        get() = (right - left).coerceAtLeast(0f)

    public val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    public val area: Float
        get() = width * height
}

public data class SnowglobeFrostDrawPlan(
    val useFullRoundRect: Boolean,
    val rects: List<SnowglobeFrostRect> = emptyList(),
)

private fun smoothstepFrost(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun frostRectsDisjoint(a: SnowglobeFrostRect, b: SnowglobeFrostRect): Boolean =
    a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top

/**
 * Computes exact pairwise-disjoint bounding rectangles covering 100% of every non-zero pixel
 * emitted by the built-in [FrozenGlassIceShader] (cold frost mist + 4 micro-bubbles in one corner,
 * warm candlelight glow within `edgeDepthDp <= 42dp` in the opposite corner), eliminating ~70–85%
 * of empty center fragment invocations on tall chat bubbles and cards (P-40E).
 *
 * Falls back to `useFullRoundRect = true` on short cards (`< 220dp`), `snowLip = true`, custom
 * hot-reloaded `surfaceOverlayAgsl` shaders, or whenever corner regions would overlap.
 */
public fun resolveSnowglobeFrostDrawPlan(
    widthPx: Float,
    heightPx: Float,
    density: Float,
    mode: Int,
    snowLip: Boolean,
    surfaceRoleShaderValue: Float = 0f,
    hasCustomShader: Boolean = false,
): SnowglobeFrostDrawPlan {
    if (snowLip || hasCustomShader || widthPx < 1f || heightPx < 1f || density <= 0f) {
        return SnowglobeFrostDrawPlan(useFullRoundRect = true)
    }
    val dp = density.coerceAtLeast(1f)
    val sDpX = widthPx / dp
    val sDpY = heightPx / dp
    if (sDpY < 220f) {
        return SnowglobeFrostDrawPlan(useFullRoundRect = true)
    }
    val lowerMode = (mode % 2) > 0 && surfaceRoleShaderValue < 2.5f
    val shortTaper = smoothstepFrost(28f, 110f, sDpY)
    val maxReachDp = (sDpX * 0.52f).coerceIn(52f, 140f) * (0.68f + 0.32f * shortTaper)
    val c2XDp = minOf(sDpX * 0.28f, 108f)

    // Cold frost corner quad: covers d1 <= 1.32, d2 <= 1.22, and all 4 micro-bubbles (<= 32x25dp).
    val coldWDp = maxOf(maxReachDp * 1.62f, c2XDp + maxReachDp * 1.15f, 32f) + 2f
    val coldHDp = maxOf(maxReachDp * 1.15f, 26f) + 2f
    val coldW = ceil(coldWDp * dp).coerceIn(1f, widthPx)
    val coldH = ceil(coldHDp * dp).coerceIn(1f, heightPx)
    val coldLeft = floor(widthPx - coldW).coerceAtLeast(0f)
    val coldRect = if (lowerMode) {
        SnowglobeFrostRect(
            left = coldLeft,
            top = floor(heightPx - coldH).coerceAtLeast(0f),
            right = widthPx,
            bottom = heightPx,
        )
    } else {
        SnowglobeFrostRect(
            left = coldLeft,
            top = 0f,
            right = widthPx,
            bottom = coldH,
        )
    }

    // Opposite warm candlelight corner: covers dWarm <= 1.08 AND edgeDepthDp <= 42dp.
    val warmAnchorXDp = if (lowerMode) minOf(sDpX * 0.18f, 56f) else minOf(sDpX * 0.14f, 52f)
    val warmAnchorEdgeYDp = if (lowerMode) minOf(sDpY * 0.16f, 44f) else minOf(sDpY * 0.16f, 48f)
    val warmReachXDp = (sDpX * 0.54f).coerceIn(42f, 175f)
    val warmReachYDp = (sDpY * 0.58f).coerceIn(36f, 160f)
    val warmW = ceil((warmAnchorXDp + warmReachXDp * 1.08f + 2f) * dp).coerceIn(1f, widthPx)
    val warmH = ceil((warmAnchorEdgeYDp + warmReachYDp * 1.08f + 2f) * dp).coerceIn(1f, heightPx)
    val edgeBandPx = ceil(44f * dp).coerceIn(1f, minOf(widthPx, heightPx))
    val fullArea = widthPx * heightPx

    // Preferred 3-rect plan (cold corner quad + 2 non-overlapping warm L-edge strips):
    // valid whenever warm glow cannot reach the far right/top edge band (widthPx - edgeBandPx).
    if (warmW <= widthPx - edgeBandPx && warmH <= heightPx - edgeBandPx) {
        val warmLeftStrip = if (lowerMode) {
            SnowglobeFrostRect(left = 0f, top = 0f, right = edgeBandPx, bottom = warmH)
        } else {
            SnowglobeFrostRect(
                left = 0f,
                top = floor(heightPx - warmH).coerceAtLeast(0f),
                right = edgeBandPx,
                bottom = heightPx,
            )
        }
        val warmHorizStrip = if (warmW > edgeBandPx) {
            if (lowerMode) {
                SnowglobeFrostRect(left = edgeBandPx, top = 0f, right = warmW, bottom = edgeBandPx)
            } else {
                SnowglobeFrostRect(
                    left = edgeBandPx,
                    top = floor(heightPx - edgeBandPx).coerceAtLeast(0f),
                    right = warmW,
                    bottom = heightPx,
                )
            }
        } else {
            null
        }
        val disjointLeft = frostRectsDisjoint(coldRect, warmLeftStrip)
        val disjointHoriz = warmHorizStrip == null || frostRectsDisjoint(coldRect, warmHorizStrip)
        if (disjointLeft && disjointHoriz) {
            val rects = if (warmHorizStrip != null) {
                listOf(coldRect, warmLeftStrip, warmHorizStrip)
            } else {
                listOf(coldRect, warmLeftStrip)
            }
            val coveredArea = rects.sumOf { it.area.toDouble() }.toFloat()
            if (coveredArea < fullArea * 0.85f) {
                return SnowglobeFrostDrawPlan(useFullRoundRect = false, rects = rects)
            }
        }
    }

    // Secondary 2-quad plan (cold corner quad + warm opposite corner quad) when vertically/horizontally disjoint.
    val warmQuad = if (lowerMode) {
        SnowglobeFrostRect(left = 0f, top = 0f, right = warmW, bottom = warmH)
    } else {
        SnowglobeFrostRect(
            left = 0f,
            top = floor(heightPx - warmH).coerceAtLeast(0f),
            right = warmW,
            bottom = heightPx,
        )
    }
    if (frostRectsDisjoint(coldRect, warmQuad) && (coldRect.area + warmQuad.area) < fullArea * 0.85f) {
        return SnowglobeFrostDrawPlan(useFullRoundRect = false, rects = listOf(coldRect, warmQuad))
    }

    return SnowglobeFrostDrawPlan(useFullRoundRect = true)
}

/**
 * Caps Snowglobe animation cadence to 20fps (`50ms` step) on Tablets or API < 33 so full-screen
 * 4.1MP backdrop redraws and downstream Haze invalidations stay light while idle or streaming.
 */
public fun resolveSnowglobeTargetFps(
    requestedFps: Int = SNOWGLOBE_DEFAULT_FPS,
    isTablet: Boolean = false,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Int {
    val clamped = requestedFps.coerceIn(10, 60)
    return if (isTablet || sdkInt < Build.VERSION_CODES.TIRAMISU) {
        clamped.coerceAtMost(SNOWGLOBE_TABLET_API31_MAX_FPS)
    } else {
        clamped
    }
}

public fun resolveEffectiveSnowProfile(
    nightMode: Boolean,
    liveMode: GlassLiveModeOverride?,
    isTablet: Boolean = false,
    sdkInt: Int = Build.VERSION.SDK_INT,
): SnowglobeSnowProfile {
    val base = resolveSnowglobeSnowProfile(nightMode)
    val p = liveMode?.particles
    val fps = resolveSnowglobeTargetFps(
        requestedFps = liveMode?.fps ?: SNOWGLOBE_DEFAULT_FPS,
        isTablet = isTablet,
        sdkInt = sdkInt,
    )
    val stepNanos = (1_000_000_000L / fps.toLong()).coerceIn(16_666_666L, 100_000_000L)
    if (p == null) return base.copy(frameStepNanos = stepNanos)
    if (!p.enabled || p.style == "none") {
        return base.copy(
            dendriteCount = 0,
            hexPlateCount = 0,
            flurryCount = 0,
            diamondDustCount = 0,
            warmOrbCount = p.warmOrbCount ?: 0,
            fairyLightCount = p.fairyLightCount ?: 0,
            frameStepNanos = stepNanos,
        )
    }
    return base.copy(
        dendriteCount = p.dendriteCount ?: if (p.style == "starlight") 0 else base.dendriteCount,
        hexPlateCount = p.hexPlateCount ?: if (p.style == "starlight") 0 else base.hexPlateCount,
        flurryCount = p.flurryCount ?: if (p.style == "starlight") 0 else base.flurryCount,
        diamondDustCount = p.diamondDustCount ?: if (p.style == "starlight") 46 else base.diamondDustCount,
        warmOrbCount = p.warmOrbCount ?: base.warmOrbCount,
        fairyLightCount = p.fairyLightCount ?: base.fairyLightCount,
        baseFallSpeedNorm = p.baseFallSpeedNorm ?: base.baseFallSpeedNorm,
        baseWindXNorm = p.baseWindXNorm ?: base.baseWindXNorm,
        swayAmplitudeNorm = p.swayAmplitudeNorm ?: base.swayAmplitudeNorm,
        swayFreqRad = p.swayFreqRad ?: base.swayFreqRad,
        gustAmplitudeNorm = p.gustAmplitudeNorm ?: base.gustAmplitudeNorm,
        frameStepNanos = stepNanos,
    )
}

/**
 * Static/cached crystal-dome aurora & warm Christmas candlelight sky layer (`palette == "snowglobe"`
 * or custom `backdropAgsl`).
 *
 * Intentionally owns ZERO ticking frame clock so `bgKyantBackdrop` (`LayerBackdrop`) and shared
 * shell `GraphicsLayer` captures record ONCE on layout/theme change instead of invalidating
 * every 33ms (P-40E).
 */
@Composable
public fun SnowglobeAtmosphereSky(
    nightMode: Boolean,
    modifier: Modifier = Modifier,
    palette: String = SNOWGLOBE_PALETTE_ID,
    liveMode: GlassLiveModeOverride? = null,
    liveRevision: String = "builtin",
    staticTimeSec: Float = SNOWGLOBE_STATIC_SKY_TIME_SEC,
) {
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val customBackdropAgsl = liveMode?.backdropAgsl
    val atmosphereShader = remember(palette, customBackdropAgsl, liveRevision) {
        SnowglobeAtmosphereShader.createShaderOrNull(customSource = customBackdropAgsl)
    }
    val param0 = liveMode?.shaderParam0
    val param1 = liveMode?.shaderParam1
    val useAgslSky = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && atmosphereShader != null

    val skyModifier = if (useAgslSky) {
        val cacheLayerModifier = if (!isTablet) {
            Modifier.graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
        } else {
            Modifier
        }
        cacheLayerModifier.drawWithCache {
            val activeRev = GlassLiveOverrides.composeRevision
            val w = size.width
            val h = size.height
            if (activeRev.isEmpty() || w < 2f || h < 2f) {
                return@drawWithCache onDrawBehind {}
            }
            val shaderBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SnowglobeAtmosphereShader.buildBrushOrNull(
                    compiled = atmosphereShader,
                    widthPx = w,
                    heightPx = h,
                    timeSec = staticTimeSec,
                    nightMode = nightMode,
                    param0 = param0,
                    param1 = param1,
                )
            } else {
                null
            }
            onDrawBehind {
                if (shaderBrush != null) {
                    drawRect(brush = shaderBrush)
                } else {
                    drawProceduralFallbackSky(w = w, h = h, nightMode = nightMode)
                }
            }
        }
    } else {
        Modifier.drawWithCache {
            val w = size.width
            val h = size.height
            if (w < 2f || h < 2f) return@drawWithCache onDrawBehind {}
            val skyBrush = Brush.verticalGradient(
                if (nightMode) SNOWGLOBE_FALLBACK_NIGHT_SKY_COLORS else SNOWGLOBE_FALLBACK_DAY_SKY_COLORS,
            )
            val glow1Center: Offset
            val glow1Radius: Float
            val glow1Brush: Brush
            val glow2Center: Offset?
            val glow2Radius: Float
            val glow2Brush: Brush?
            if (nightMode) {
                glow1Center = Offset(w * 0.72f, h * 0.90f)
                glow1Radius = w * 0.68f
                glow1Brush = Brush.radialGradient(
                    0.0f to Color(0xFFFFB85C).copy(alpha = 0.28f),
                    1.0f to Color.Transparent,
                    center = glow1Center,
                    radius = glow1Radius,
                )
                glow2Center = Offset(w * 0.18f, h * 0.84f)
                glow2Radius = w * 0.50f
                glow2Brush = Brush.radialGradient(
                    0.0f to Color(0xFFE86666).copy(alpha = 0.16f),
                    1.0f to Color.Transparent,
                    center = glow2Center,
                    radius = glow2Radius,
                )
            } else {
                glow1Center = Offset(w * 0.16f, h * 0.12f)
                glow1Radius = w * 0.66f
                glow1Brush = Brush.radialGradient(
                    0.0f to Color(0xFFFFF4D6).copy(alpha = 0.42f),
                    1.0f to Color.Transparent,
                    center = glow1Center,
                    radius = glow1Radius,
                )
                glow2Center = null
                glow2Radius = 0f
                glow2Brush = null
            }
            onDrawBehind {
                drawRect(brush = skyBrush)
                drawCircle(brush = glow1Brush, radius = glow1Radius, center = glow1Center)
                if (glow2Brush != null && glow2Center != null) {
                    drawCircle(brush = glow2Brush, radius = glow2Radius, center = glow2Center)
                }
            }
        }
    }
    Box(modifier = modifier.fillMaxSize().then(skyModifier))
}

/**
 * Lightweight hardware-textured animated Snowglobe particle layer (3D-tumbling hexagonal ice
 * crystals, powder flurries, diamond dust, warm bokeh orbs, and twinkling fairy lights).
 *
 * Rendered strictly OUTSIDE `bgKyantBackdrop` / `contentKyantBackdrop` / `hazeSource` inside its
 * own zero-FBO `graphicsLayer {}` RenderNode so snowflakes keep falling smoothly during both idle
 * and 120Hz scrolling without ever invalidating backdrop lenses (ISS-445 / P-46I).
 */
@Composable
public fun SnowglobeParticleOverlay(
    nightMode: Boolean,
    modifier: Modifier = Modifier,
    palette: String = SNOWGLOBE_PALETTE_ID,
    liveMode: GlassLiveModeOverride? = null,
    liveRevision: String = "builtin",
) {
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val profile = remember(nightMode, liveMode, liveRevision, isTablet) {
        resolveEffectiveSnowProfile(nightMode = nightMode, liveMode = liveMode, isTablet = isTablet)
    }
    val hasParticles = profile.flakeCount > 0 || profile.warmOrbCount > 0 || profile.fairyLightCount > 0
    if (!hasParticles) return

    val particleCfg = liveMode?.particles
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reduceMotion = LocalUiRenderPolicy.current.reduceMotion
    val animationsEnabled = !reduceMotion && remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
    }
    val shouldAnimate = remember(animationsEnabled, liveMode) {
        animationsEnabled && (liveMode?.animated ?: true)
    }

    val dendriteBmp = remember { ProceduralSnowCrystalAtlas.dendrite() }
    val hexPlateBmp = remember { ProceduralSnowCrystalAtlas.hexPlate() }
    val flurryBmp = remember { ProceduralSnowCrystalAtlas.flurry() }
    val glowBloomBmp = remember { ProceduralSnowCrystalAtlas.glowBloom() }
    val bokehDiscBmp = remember { ProceduralSnowCrystalAtlas.bokehDisc() }
    val dayCrystalTintColor = particleCfg?.crystalTint ?: Color(0xFF9AD2F6)
    val dayCrystalTint = remember(dayCrystalTintColor) {
        ColorFilter.tint(dayCrystalTintColor, BlendMode.Modulate)
    }
    val customFairyColors = particleCfg?.fairyColors.orEmpty()
    val fairyPaletteColors = remember(nightMode, customFairyColors) {
        when {
            customFairyColors.isNotEmpty() -> customFairyColors
            nightMode -> SNOWGLOBE_NIGHT_FAIRY_COLORS
            else -> SNOWGLOBE_DAY_FAIRY_COLORS
        }
    }
    val fairyColorFilters = remember(fairyPaletteColors) {
        fairyPaletteColors.map { ColorFilter.tint(it, BlendMode.Modulate) }
    }
    val fairyCoreFilter = remember {
        ColorFilter.tint(Color(0xFFFFFAEA), BlendMode.Modulate)
    }
    val customBokehColors = particleCfg?.bokehColors.orEmpty()
    val bokehPaletteColors = remember(nightMode, customBokehColors) {
        when {
            customBokehColors.isNotEmpty() -> customBokehColors
            nightMode -> SNOWGLOBE_NIGHT_BOKEH_COLORS
            else -> SNOWGLOBE_DAY_BOKEH_COLORS
        }
    }
    val bokehColorFilters = remember(bokehPaletteColors) {
        bokehPaletteColors.map { ColorFilter.tint(it, BlendMode.Modulate) }
    }

    var timeSec by remember(nightMode, palette) { mutableFloatStateOf(SNOWGLOBE_STATIC_SKY_TIME_SEC) }
    val pauseOnResize = liveMode?.motion?.pauseBackdropOnResize ?: true
    val latestRenderState by rememberUpdatedState(LocalUiSurfaceRenderState.current)

    LaunchedEffect(lifecycleOwner, shouldAnimate, profile, pauseOnResize) {
        if (!shouldAnimate) {
            timeSec = SNOWGLOBE_STATIC_SKY_TIME_SEC
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastStepNanos = 0L
            while (true) {
                withFrameNanos { frameNanos ->
                    if (
                        shouldPauseSnowglobeParticleTick(
                            pauseOnResize = pauseOnResize,
                            isResizing = latestRenderState.isResizing || UiSurfaceMotionGovernor.isAnySurfaceResizing,
                            isScrolling = false,
                        )
                    ) {
                        lastStepNanos = frameNanos
                        return@withFrameNanos
                    }
                    if (lastStepNanos == 0L) {
                        lastStepNanos = frameNanos
                    } else {
                        val deltaNanos = frameNanos - lastStepNanos
                        if (deltaNanos >= profile.frameStepNanos) {
                            val clampedDeltaSec = (deltaNanos / 1_000_000_000f).coerceAtMost(0.10f)
                            timeSec = (timeSec + clampedDeltaSec) % 3600f
                            lastStepNanos = frameNanos
                        }
                    }
                }
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize().graphicsLayer {}) {
        val w = size.width
        val h = size.height
        if (w < 2f || h < 2f) return@Canvas
        val t = timeSec

        // Layer B: Live twinkling fairy-light sources & softly drifting bokeh orbs
        if (profile.fairyLightCount > 0) {
            drawChristmasFairyLights(
                w = w,
                h = h,
                timeSec = t,
                nightMode = nightMode,
                count = profile.fairyLightCount,
                colors = fairyPaletteColors,
                colorFilters = fairyColorFilters,
                coreColorFilter = fairyCoreFilter,
                glowBloomBmp = glowBloomBmp,
                intensityScale = particleCfg?.lightIntensityScale ?: 1f,
            )
        }
        if (profile.warmOrbCount > 0) {
            drawLiveBokehOrbs(
                w = w,
                h = h,
                timeSec = t,
                nightMode = nightMode,
                count = profile.warmOrbCount,
                palette = bokehPaletteColors,
                colorFilters = bokehColorFilters,
                bokehDiscBmp = bokehDiscBmp,
                alphaScale = particleCfg?.bokehAlphaScale ?: 1f,
            )
        }

        // Layer C: Live 3D-tumbling hexagonal ice crystals, snow flurries, diamond dust, or starlight motes
        if (profile.flakeCount > 0) {
            drawSnowCrystalField(
                w = w,
                h = h,
                timeSec = t,
                profile = profile,
                dendriteBmp = dendriteBmp,
                hexPlateBmp = hexPlateBmp,
                flurryBmp = flurryBmp,
                dayCrystalTint = dayCrystalTint,
                particleCfg = particleCfg,
            )
        }
    }
}

/**
 * 100% Pure-Code Real-Time Crystal Snowglobe & Live AGSL Backdrop (`palette == "snowglobe"` or any
 * hot-updated Liquid Glass palette carrying `backdropAgsl` / `particles` over `/api/app/v3/catalog`):
 * Composes [SnowglobeAtmosphereSky] (static cached crystal sky) and [SnowglobeParticleOverlay]
 * (lightweight animated snow crystals, bokeh orbs, and fairy lights) for standalone callers/previews.
 */
@Composable
public fun SnowglobeSeasonalBackdrop(
    nightMode: Boolean,
    modifier: Modifier = Modifier,
    palette: String = SNOWGLOBE_PALETTE_ID,
    liveMode: GlassLiveModeOverride? = null,
    liveRevision: String = "builtin",
) {
    Box(modifier = modifier.fillMaxSize()) {
        SnowglobeAtmosphereSky(
            nightMode = nightMode,
            modifier = Modifier.fillMaxSize(),
            palette = palette,
            liveMode = liveMode,
            liveRevision = liveRevision,
        )
        SnowglobeParticleOverlay(
            nightMode = nightMode,
            modifier = Modifier.fillMaxSize(),
            palette = palette,
            liveMode = liveMode,
            liveRevision = liveRevision,
        )
    }
}

private val SNOWGLOBE_FALLBACK_NIGHT_SKY_COLORS = listOf(Color(0xFF040A16), Color(0xFF081428), Color(0xFF0B101E))
private val SNOWGLOBE_FALLBACK_DAY_SKY_COLORS = listOf(Color(0xFF84C2EE), Color(0xFFC7E3F5), Color(0xFFF5DEC7))

private val SNOWGLOBE_NIGHT_FAIRY_COLORS = listOf(
    Color(0xFFFFD88A), // bright champagne gold
    Color(0xFFFFEAB5), // luminous warm pearl gold
    Color(0xFFFF929A), // soft rose-berry lantern
)
private val SNOWGLOBE_DAY_FAIRY_COLORS = listOf(
    Color(0xFFFFF2CE), // sunlit champagne pearl
    Color(0xFFFFE2A8), // warm morning gold
    Color(0xFFFFC4BC), // delicate rose blush
)
private val SNOWGLOBE_NIGHT_BOKEH_COLORS = listOf(
    Color(0xFFFFDF96), // bright champagne gold
    Color(0xFFFFC578), // warm soft amber
    Color(0xFFFF9AA8), // luminous festive rose
    Color(0xFF7CD4FF), // cool ice-crystal accent
)
private val SNOWGLOBE_DAY_BOKEH_COLORS = listOf(
    Color(0xFFFFF5DC),
    Color(0xFFFFE5B8),
    Color(0xFFFFFFFF),
    Color(0xFFFFDFD2),
)

private fun DrawScope.drawProceduralFallbackSky(w: Float, h: Float, nightMode: Boolean) {
    val bgColors = if (nightMode) SNOWGLOBE_FALLBACK_NIGHT_SKY_COLORS else SNOWGLOBE_FALLBACK_DAY_SKY_COLORS
    drawRect(brush = Brush.verticalGradient(bgColors))
    if (nightMode) {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to Color(0xFFFFB85C).copy(alpha = 0.28f),
                1.0f to Color.Transparent,
                center = Offset(w * 0.72f, h * 0.90f),
                radius = w * 0.68f,
            ),
            radius = w * 0.68f,
            center = Offset(w * 0.72f, h * 0.90f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to Color(0xFFE86666).copy(alpha = 0.16f),
                1.0f to Color.Transparent,
                center = Offset(w * 0.18f, h * 0.84f),
                radius = w * 0.50f,
            ),
            radius = w * 0.50f,
            center = Offset(w * 0.18f, h * 0.84f),
        )
    } else {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to Color(0xFFFFF4D6).copy(alpha = 0.42f),
                1.0f to Color.Transparent,
                center = Offset(w * 0.16f, h * 0.12f),
                radius = w * 0.66f,
            ),
            radius = w * 0.66f,
            center = Offset(w * 0.16f, h * 0.12f),
        )
    }
}

private fun DrawScope.drawChristmasFairyLights(
    w: Float,
    h: Float,
    timeSec: Float,
    nightMode: Boolean,
    count: Int,
    colors: List<Color>,
    colorFilters: List<ColorFilter>,
    coreColorFilter: ColorFilter,
    glowBloomBmp: ImageBitmap?,
    intensityScale: Float = 1f,
) {
    val k = intensityScale.coerceIn(0f, 2f)
    if (k <= 0.01f || colors.isEmpty()) return
    for (i in 0 until count) {
        val light = evaluateFairyLight(index = i, timeSec = timeSec, nightMode = nightMode)
        val cx = light.x * w
        val cy = light.y * h
        val rPx = light.radiusDp.dp.toPx()
        val colorIdx = light.hueIndex % colors.size
        val eff = (light.intensity * k).coerceIn(0f, 0.92f)
        if (glowBloomBmp != null && colorIdx < colorFilters.size) {
            val outerR = rPx * 1.45f
            val outerDiameter = (outerR * 2f).roundToInt().coerceAtLeast(2)
            drawImage(
                image = glowBloomBmp,
                dstOffset = IntOffset((cx - outerR).roundToInt(), (cy - outerR).roundToInt()),
                dstSize = IntSize(outerDiameter, outerDiameter),
                alpha = (eff * 0.72f).coerceAtMost(0.90f),
                colorFilter = colorFilters[colorIdx],
            )
            val coreR = rPx * 0.38f
            val coreDiameter = (coreR * 2f).roundToInt().coerceAtLeast(2)
            drawImage(
                image = glowBloomBmp,
                dstOffset = IntOffset((cx - coreR).roundToInt(), (cy - coreR).roundToInt()),
                dstSize = IntSize(coreDiameter, coreDiameter),
                alpha = (eff * 1.15f).coerceAtMost(0.92f),
                colorFilter = coreColorFilter,
            )
        } else {
            val center = Offset(cx, cy)
            val c = colors[colorIdx]
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to c.copy(alpha = (eff * 0.72f).coerceAtMost(0.90f)),
                    0.35f to c.copy(alpha = (eff * 0.34f).coerceAtMost(0.60f)),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = rPx * 1.45f,
                ),
                radius = rPx * 1.45f,
                center = center,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color(0xFFFFFAEA).copy(alpha = (eff * 1.25f).coerceAtMost(0.92f)),
                    0.55f to c.copy(alpha = (eff * 0.55f).coerceAtMost(0.75f)),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = rPx * 0.38f,
                ),
                radius = rPx * 0.38f,
                center = center,
            )
        }
    }
}

private fun DrawScope.drawLiveBokehOrbs(
    w: Float,
    h: Float,
    timeSec: Float,
    nightMode: Boolean,
    count: Int,
    palette: List<Color>,
    colorFilters: List<ColorFilter>,
    bokehDiscBmp: ImageBitmap?,
    alphaScale: Float = 1f,
) {
    val k = alphaScale.coerceIn(0f, 2f)
    if (k <= 0.01f || palette.isEmpty()) return
    for (i in 0 until count) {
        val orb = evaluateBokehOrb(index = i, timeSec = timeSec, nightMode = nightMode)
        val a = (orb.alpha * k).coerceIn(0f, 0.85f)
        if (a <= 0.01f) continue
        val cx = orb.x * w
        val cy = orb.y * h
        val rPx = orb.radiusDp.dp.toPx()
        val colorIdx = orb.hueIndex % palette.size
        if (bokehDiscBmp != null && colorIdx < colorFilters.size) {
            val diameter = (rPx * 2f).roundToInt().coerceAtLeast(2)
            drawImage(
                image = bokehDiscBmp,
                dstOffset = IntOffset((cx - rPx).roundToInt(), (cy - rPx).roundToInt()),
                dstSize = IntSize(diameter, diameter),
                alpha = (a * 0.85f).coerceAtMost(0.85f),
                colorFilter = colorFilters[colorIdx],
            )
        } else {
            val center = Offset(cx, cy)
            val base = palette[colorIdx]
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to base.copy(alpha = (a * 0.68f).coerceAtMost(0.85f)),
                    0.62f to base.copy(alpha = (a * 0.42f).coerceAtMost(0.65f)),
                    0.82f to base.copy(alpha = (a * 0.58f).coerceAtMost(0.75f)),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = rPx,
                ),
                radius = rPx,
                center = center,
            )
        }
    }
}

private fun DrawScope.drawSnowCrystalField(
    w: Float,
    h: Float,
    timeSec: Float,
    profile: SnowglobeSnowProfile,
    dendriteBmp: ImageBitmap?,
    hexPlateBmp: ImageBitmap?,
    flurryBmp: ImageBitmap?,
    dayCrystalTint: ColorFilter,
    particleCfg: GlassLiveParticleConfig? = null,
) {
    val night = profile.nightMode
    val dustColor = particleCfg?.dustColor ?: if (night) Color(0xFFEAF6FF) else Color(0xFF5FA4DB)
    val dustCore = Color.White
    val alphaScale = (particleCfg?.flakeAlphaScale ?: 1f).coerceIn(0f, 2f)
    if (alphaScale <= 0.01f) return
    val isStarlight = particleCfg?.style == "starlight"

    for (i in 0 until profile.flakeCount) {
        val p = evaluateSnowParticle(index = i, timeSec = timeSec, profile = profile)
        val effAlpha = (p.alpha * alphaScale).coerceIn(0f, 1f)
        if (effAlpha <= 0.01f) continue
        val cx = p.x * w
        val cy = p.y * h
        val sizePx = p.sizeDp.dp.toPx().roundToInt().coerceAtLeast(2)

        when (p.kind) {
            SnowFlakeKind.DIAMOND_DUST -> {
                val r = (sizePx * (if (isStarlight) 0.72f else 0.5f)).coerceAtLeast(1f)
                drawCircle(
                    color = dustColor.copy(alpha = effAlpha * (if (night) 0.42f else 0.30f)),
                    radius = r * (if (isStarlight) 2.6f else 1.9f),
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = dustCore.copy(alpha = effAlpha),
                    radius = r * 0.80f,
                    center = Offset(cx, cy),
                )
            }
            SnowFlakeKind.FLURRY -> {
                if (flurryBmp != null) {
                    val half = sizePx / 2
                    if (!night) {
                        drawCircle(
                            color = Color(0xFF5A9DD4).copy(alpha = effAlpha * 0.16f),
                            radius = half * 0.95f,
                            center = Offset(cx, cy),
                        )
                    }
                    drawImage(
                        image = flurryBmp,
                        dstOffset = IntOffset((cx - half).roundToInt(), (cy - half).roundToInt()),
                        dstSize = IntSize(sizePx, sizePx),
                        alpha = effAlpha,
                    )
                } else {
                    drawCircle(
                        color = Color.White.copy(alpha = effAlpha),
                        radius = sizePx * 0.42f,
                        center = Offset(cx, cy),
                    )
                }
            }
            SnowFlakeKind.DENDRITE, SnowFlakeKind.HEX_PLATE -> {
                val sprite = if (p.kind == SnowFlakeKind.DENDRITE) dendriteBmp else hexPlateBmp
                if (sprite != null) {
                    val half = sizePx / 2
                    withTransform({
                        translate(left = cx, top = cy)
                        rotate(degrees = p.spinDeg, pivot = Offset.Zero)
                        scale(scaleX = p.tumbleScaleX, scaleY = 1f, pivot = Offset.Zero)
                    }) {
                        if (!night) {
                            drawImage(
                                image = sprite,
                                dstOffset = IntOffset(-half, -half + 1),
                                dstSize = IntSize(sizePx, sizePx),
                                alpha = effAlpha * 0.42f,
                                colorFilter = dayCrystalTint,
                            )
                        }
                        drawImage(
                            image = sprite,
                            dstOffset = IntOffset(-half, -half),
                            dstSize = IntSize(sizePx, sizePx),
                            alpha = effAlpha,
                        )
                    }
                } else {
                    drawCircle(
                        color = Color.White.copy(alpha = effAlpha),
                        radius = sizePx * 0.35f,
                        center = Offset(cx, cy),
                    )
                }
            }
        }
    }
}

private class CachedSnowglobeFrostPlan {
    private var lastW: Float = Float.NaN
    private var lastH: Float = Float.NaN
    private var lastDensity: Float = Float.NaN
    private var lastPlan: SnowglobeFrostDrawPlan? = null

    fun getOrCompute(
        widthPx: Float,
        heightPx: Float,
        density: Float,
        mode: Int,
        snowLip: Boolean,
        surfaceRoleShaderValue: Float,
        hasCustomShader: Boolean,
    ): SnowglobeFrostDrawPlan {
        val existing = lastPlan
        if (existing != null && lastW == widthPx && lastH == heightPx && lastDensity == density) {
            return existing
        }
        val computed = resolveSnowglobeFrostDrawPlan(
            widthPx = widthPx,
            heightPx = heightPx,
            density = density,
            mode = mode,
            snowLip = snowLip,
            surfaceRoleShaderValue = surfaceRoleShaderValue,
            hasCustomShader = hasCustomShader,
        )
        lastW = widthPx
        lastH = heightPx
        lastDensity = density
        lastPlan = computed
        return computed
    }
}

/**
 * 100% Pure-Code Asymmetric Frozen-Ice & Warm-Candlelight Glass Material (`palette == "snowglobe"`):
 * - Android 13+: GPU Voronoi directional frost creep ([FrozenGlassIceShader]) spreading organically
 *   from 1-2 cold windward directions/corners (varied per card!) while warm golden Christmas light
 *   softly kisses the opposite clear glass edge.
 * - Android 12 fallback: Asymmetric cold-corner frost glow + warm opposite golden rim.
 */
@Composable
public fun Modifier.snowglobeFrozenGlassFinish(
    night: Boolean,
    palette: String,
    shape: Shape,
    intensity: Float = 1.0f,
    cornerRadiusDp: Float = 22f,
    snowLip: Boolean = false,
    liveMode: GlassLiveModeOverride? = null,
    liveRevision: String = "builtin",
    surfaceRole: UiSurfaceRoleId = UiSurfaceRoleId.CARD,
): Modifier {
    val active = palette == SNOWGLOBE_PALETTE_ID || liveMode?.hasSurfaceOverlay == true
    if (!active || intensity <= 0.05f) return this
    val customOverlayAgsl = liveMode?.surfaceOverlayAgsl
    val leasedShader = remember(customOverlayAgsl, liveRevision) {
        FrozenGlassIceShader.acquireShaderOrNull(customSource = customOverlayAgsl)
    }
    DisposableEffect(leasedShader) {
        onDispose {
            if (leasedShader != null) {
                FrozenGlassIceShader.releaseShader(leasedShader.first, leasedShader.second)
            }
        }
    }
    val iceShader = leasedShader?.first
    val stableInstance = remember { allocateStableFrostInstance() }
    val motion = liveMode?.motion ?: GlassLiveMotionConfig.DEFAULT
    val renderState = LocalUiSurfaceRenderState.current
    val mode = remember(stableInstance, snowLip, surfaceRole, motion.frostAnchor) {
        resolveStableFrostMode(
            instance = stableInstance,
            snowLip = snowLip,
            surfaceRole = surfaceRole,
            frostAnchor = motion.frostAnchor,
        )
    }
    val effectiveIntensity = resolveResponsiveFrostIntensity(
        baseIntensity = intensity,
        renderState = renderState,
        imeFrostFade = motion.imeFrostFade,
    )

    // Android 13+ GPU fast path: reuse a pooled RuntimeShader per composable (zero SkSL
    // recompilation on LazyColumn recycle), cache uniform updates + ShaderBrush in drawWithCache
    // (zero per-frame JNI uniform flushes on unchanged draws), and rasterize ONLY non-overlapping
    // active corner quads/strips on tall bubbles/cards (P-40E / ISS-445).
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && iceShader != null) {
        val param0 = liveMode?.shaderParam0
        val param1 = liveMode?.shaderParam1
        val hasCustomShader = !customOverlayAgsl.isNullOrBlank()
        val drawPlanCache = remember(mode, snowLip, surfaceRole, hasCustomShader) {
            CachedSnowglobeFrostPlan()
        }
        return this.drawWithCache {
            val activeRevisionToken = GlassLiveOverrides.composeRevision
            val w = size.width
            val h = size.height
            if (activeRevisionToken.isEmpty() || w < 64.dp.toPx() || h < 28.dp.toPx()) {
                return@drawWithCache onDrawWithContent { drawContent() }
            }
            val radiusPx = (cornerRadiusDp.dp.toPx()).coerceAtMost(minOf(w, h) * 0.5f)
            val gpuIceBrush = FrozenGlassIceShader.buildBrushOrNull(
                compiled = iceShader,
                widthPx = w,
                heightPx = h,
                cornerRadiusPx = radiusPx,
                density = density,
                night = night,
                intensity = effectiveIntensity,
                seed = stableInstance.seed,
                mode = mode,
                snowLip = snowLip,
                param0 = param0,
                param1 = param1,
                surfaceRole = surfaceRole.shaderValue,
                focused = renderState.focused,
                pressed = renderState.pressed,
                scrolling = renderState.scrolling,
                imeOpen = renderState.imeOpen,
                resizeVel = renderState.resizeActivity,
            ) ?: return@drawWithCache onDrawWithContent { drawContent() }
            val plan = drawPlanCache.getOrCompute(
                widthPx = w,
                heightPx = h,
                density = density,
                mode = mode,
                snowLip = snowLip,
                surfaceRoleShaderValue = surfaceRole.shaderValue,
                hasCustomShader = hasCustomShader,
            )
            val cornerRadius = CornerRadius(radiusPx, radiusPx)
            onDrawWithContent {
                drawContent()
                if (plan.useFullRoundRect) {
                    drawRoundRect(
                        brush = gpuIceBrush,
                        cornerRadius = cornerRadius,
                    )
                } else {
                    val rects = plan.rects
                    for (i in rects.indices) {
                        val r = rects[i]
                        drawRect(
                            brush = gpuIceBrush,
                            topLeft = Offset(r.left, r.top),
                            size = Size(r.width, r.height),
                        )
                    }
                }
            }
        }
    }

    // Clean API < 33 hardware RRect fallback: stable right-side frost mist + warm opposite golden rim
    // (zero Path() allocation, zero clipPath stencil upload).
    return this.drawWithCache {
        val activeRevisionToken = GlassLiveOverrides.composeRevision
        val w = size.width
        val h = size.height
        if (w < 24f || h < 16f || activeRevisionToken.isEmpty()) {
            return@drawWithCache onDrawWithContent { drawContent() }
        }
        val outline = shape.createOutline(size, layoutDirection, this)
        val fallbackRadiusPx = (cornerRadiusDp.dp.toPx()).coerceAtMost(minOf(w, h) * 0.5f)
        val cornerRadius = if (outline is Outline.Rounded && outline.roundRect.isSimple) {
            outline.roundRect.topLeftCornerRadius
        } else {
            CornerRadius(fallbackRadiusPx, fallbackRadiusPx)
        }
        val k = effectiveIntensity
        val coldCorner = if (mode == 1) Offset(w, h) else Offset(w, 0f)
        val warmCorner = if (mode == 1) Offset(0f, 0f) else Offset(0f, h)
        val fallbackColdBrush = Brush.radialGradient(
            0.00f to (if (night) Color(0xFFB6E6FF).copy(alpha = 0.14f * k) else Color(0xFFA6DAFA).copy(alpha = 0.12f * k)),
            0.65f to (if (night) Color(0xFF64B8F0).copy(alpha = 0.04f * k) else Color(0xFFC4E6FC).copy(alpha = 0.04f * k)),
            1.00f to Color.Transparent,
            center = coldCorner,
            radius = minOf(w * 0.52f, maxOf(h * 0.88f, 64.dp.toPx())),
        )

        onDrawWithContent {
            drawContent()
            drawRoundRect(brush = fallbackColdBrush, cornerRadius = cornerRadius)
        }
    }
}
