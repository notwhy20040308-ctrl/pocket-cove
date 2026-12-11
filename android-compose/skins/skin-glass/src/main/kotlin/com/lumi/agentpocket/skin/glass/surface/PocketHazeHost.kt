package com.lumi.agentpocket.skin.glass.surface
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * Single cross-version real-time blur state (powered by Haze 1.7.2) shared by BOTH
 * Android 12 (API 31, RenderEffect) and Android 13-16 (RenderEffect/RuntimeShader) on the
 * exact same VSync frame — replacing the 4 fragmented glass backends (GlassRendererV2,
 * Api31DownsampledBackdrop, kyant.backdrop, etc.).
 */
public val LocalPocketHazeState = staticCompositionLocalOf<HazeState?> { null }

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

public object PocketHazeDefaults {
    const val DEFAULT_BLUR_RADIUS_DP: Float = 16f
    const val MODAL_BLUR_RADIUS_DP: Float = 22f
    const val THERMAL_SAFE_INPUT_SCALE: Float = 0.5f

    fun resolveStyle(
        night: Boolean,
        backgroundColor: Color,
        tintColor: Color,
        blurRadiusDp: Dp = DEFAULT_BLUR_RADIUS_DP.dp,
    ): HazeStyle {
        val safeBlur = blurRadiusDp.value.coerceIn(4f, 32f).dp
        return HazeStyle(
            backgroundColor = backgroundColor,
            tints = listOf(HazeTint(tintColor)),
            blurRadius = safeBlur,
            noiseFactor = 0f,
        )
    }

    /**
     * Applies Haze 1.7.2 blur at 0.5x linear input scale (25% pixel area -> ~75% lower GPU
     * fill-rate & thermal load during 120Hz scrolling, typing, and streaming on both Phone & Tablet).
     */
    @OptIn(ExperimentalHazeApi::class)
    fun Modifier.pocketHazeEffect(
        state: HazeState,
        style: HazeStyle,
    ): Modifier = this.hazeEffect(state = state, style = style) {
        inputScale = HazeInputScale.Fixed(THERMAL_SAFE_INPUT_SCALE)
    }
}
