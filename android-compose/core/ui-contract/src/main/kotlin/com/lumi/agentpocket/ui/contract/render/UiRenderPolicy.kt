package com.lumi.agentpocket.ui.contract.render

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

public enum class UiBackdropMode {
    FULL_OPTICAL,
    LIGHTWEIGHT_FROST,
    NONE,
}

public enum class UiRenderTier {
    SMOOTH_FIRST,
    BALANCED,
    QUALITY_FIRST,
    BATTERY_SAVER,
}

@Immutable
public data class UiRenderPolicy(
    val tier: UiRenderTier,
    val backdropMode: UiBackdropMode,
    val allowWindowBlur: Boolean,
    val allowFullScreenBackdropCapture: Boolean,
    val markdownMaxUpdatesPerSec: Int,
    val allowDecorativeAnimations: Boolean,
    val prefer60Hz: Boolean,
    val highDetailStaticTexture: Boolean,
    val tabletDownscaleOptical: Boolean = false,
    val allowDownsampledOpticalBackdrop: Boolean = false,
    val reduceMotion: Boolean = false,
    val supportsLiveBackdrop: Boolean = backdropMode != UiBackdropMode.NONE,
    val backdropCaptureEnabled: Boolean = false,
    val backdropBlurRadiusDp: Float = DEFAULT_BACKDROP_BLUR_RADIUS_DP,
) {
    public val markdownMinIntervalMs: Long
        get() = when {
            markdownMaxUpdatesPerSec <= 0 -> 0L
            else -> (1000L / markdownMaxUpdatesPerSec.coerceIn(10, 60)).coerceAtLeast(16L)
        }
}

public const val DEFAULT_BACKDROP_BLUR_RADIUS_DP: Float = 16f
public const val TABLET_SMALLEST_WIDTH_DP: Int = 600
public const val ANDROID_S_API: Int = 31
public const val ANDROID_TIRAMISU_API: Int = 33

/**
 * Single source of truth for skin-agnostic render budget driven purely by
 * [supportsLiveBackdrop] capability, API level, device form factor, and performance tier.
 */
public fun resolveUiRenderPolicy(
    tier: UiRenderTier,
    supportsLiveBackdrop: Boolean,
    sdkInt: Int,
    smallestScreenWidthDp: Int = 390,
    reduceMotion: Boolean = false,
    downsampledBackdropEnabled: Boolean = true,
): UiRenderPolicy {
    val isTablet = smallestScreenWidthDp >= TABLET_SMALLEST_WIDTH_DP
    val isCompactHighApi = sdkInt >= ANDROID_TIRAMISU_API && !isTablet
    if (!supportsLiveBackdrop) {
        return UiRenderPolicy(
            tier = tier,
            backdropMode = UiBackdropMode.NONE,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            markdownMaxUpdatesPerSec = when (tier) {
                UiRenderTier.QUALITY_FIRST -> 60
                UiRenderTier.BATTERY_SAVER -> 15
                UiRenderTier.BALANCED -> if (isCompactHighApi) 60 else 30
                UiRenderTier.SMOOTH_FIRST -> 30
            },
            allowDecorativeAnimations = !reduceMotion && tier != UiRenderTier.BATTERY_SAVER,
            prefer60Hz = tier == UiRenderTier.BATTERY_SAVER,
            highDetailStaticTexture = tier == UiRenderTier.QUALITY_FIRST,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
            reduceMotion = reduceMotion,
            supportsLiveBackdrop = false,
            backdropCaptureEnabled = false,
            backdropBlurRadiusDp = DEFAULT_BACKDROP_BLUR_RADIUS_DP,
        )
    }

    val hardwareOptical = sdkInt >= ANDROID_TIRAMISU_API
    val supportsDownsampledBlur = sdkInt >= ANDROID_S_API
    val balancedOptical = hardwareOptical && !isTablet
    val allowCapture = tier != UiRenderTier.BATTERY_SAVER &&
        supportsDownsampledBlur &&
        downsampledBackdropEnabled
    val captureBlurRadiusDp = when {
        !allowCapture -> DEFAULT_BACKDROP_BLUR_RADIUS_DP
        tier == UiRenderTier.QUALITY_FIRST -> 18f
        else -> 14f
    }
    return when (tier) {
        UiRenderTier.SMOOTH_FIRST -> UiRenderPolicy(
            tier = tier,
            backdropMode = UiBackdropMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            markdownMaxUpdatesPerSec = 30,
            allowDecorativeAnimations = false,
            prefer60Hz = false,
            highDetailStaticTexture = false,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
            reduceMotion = reduceMotion,
            supportsLiveBackdrop = true,
            backdropCaptureEnabled = allowCapture,
            backdropBlurRadiusDp = captureBlurRadiusDp,
        )
        UiRenderTier.BALANCED -> UiRenderPolicy(
            tier = tier,
            backdropMode = if (balancedOptical) UiBackdropMode.FULL_OPTICAL else UiBackdropMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = balancedOptical,
            allowFullScreenBackdropCapture = balancedOptical,
            markdownMaxUpdatesPerSec = if (hardwareOptical) 60 else 30,
            allowDecorativeAnimations = !reduceMotion,
            prefer60Hz = false,
            highDetailStaticTexture = !balancedOptical,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = supportsDownsampledBlur && downsampledBackdropEnabled && !balancedOptical,
            reduceMotion = reduceMotion,
            supportsLiveBackdrop = true,
            backdropCaptureEnabled = allowCapture,
            backdropBlurRadiusDp = captureBlurRadiusDp,
        )
        UiRenderTier.QUALITY_FIRST -> UiRenderPolicy(
            tier = tier,
            backdropMode = if (hardwareOptical) UiBackdropMode.FULL_OPTICAL else UiBackdropMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = hardwareOptical,
            allowFullScreenBackdropCapture = hardwareOptical,
            markdownMaxUpdatesPerSec = 60,
            allowDecorativeAnimations = !reduceMotion,
            prefer60Hz = false,
            highDetailStaticTexture = true,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = supportsDownsampledBlur && downsampledBackdropEnabled && !hardwareOptical,
            reduceMotion = reduceMotion,
            supportsLiveBackdrop = true,
            backdropCaptureEnabled = allowCapture,
            backdropBlurRadiusDp = captureBlurRadiusDp,
        )
        UiRenderTier.BATTERY_SAVER -> UiRenderPolicy(
            tier = tier,
            backdropMode = UiBackdropMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            markdownMaxUpdatesPerSec = 15,
            allowDecorativeAnimations = false,
            prefer60Hz = true,
            highDetailStaticTexture = false,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
            reduceMotion = reduceMotion,
            supportsLiveBackdrop = true,
            backdropCaptureEnabled = false,
            backdropBlurRadiusDp = DEFAULT_BACKDROP_BLUR_RADIUS_DP,
        )
    }
}

/** Contrast and motion hint for decorative layers behind a reading surface. */
public val LocalReadingSurface = androidx.compose.runtime.compositionLocalOf { false }

public val LocalUiRenderPolicy = staticCompositionLocalOf {
    resolveUiRenderPolicy(
        tier = UiRenderTier.BALANCED,
        supportsLiveBackdrop = true,
        sdkInt = ANDROID_S_API,
    )
}
