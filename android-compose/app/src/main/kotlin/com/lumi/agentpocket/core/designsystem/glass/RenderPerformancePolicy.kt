package com.lumi.agentpocket

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.lumi.agentpocket.skin.glass.surface.isGlassRenderingEnabled
import com.lumi.agentpocket.ui.contract.render.DEFAULT_BACKDROP_BLUR_RADIUS_DP
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
import com.lumi.agentpocket.ui.contract.render.UiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import java.util.Locale

/**
 * Four user-facing rendering & smoothness tiers replacing the legacy binary/auto glass toggle
 * (P-293 / pad-workbench-and-perf-master-plan-20261205).
 */
enum class RenderPerformanceTier(val wireValue: String) {
    SMOOTH_FIRST("smooth_first"),
    BALANCED("balanced"),
    QUALITY_FIRST("quality_first"),
    BATTERY_SAVER("battery_saver");

    fun toLegacyGlassQuality(): GlassQualityPreference = when (this) {
        SMOOTH_FIRST, BATTERY_SAVER -> GlassQualityPreference.SMOOTH
        BALANCED -> GlassQualityPreference.AUTO
        QUALITY_FIRST -> GlassQualityPreference.FULL
    }

    companion object {
        val DEFAULT: RenderPerformanceTier = BALANCED

        fun fromWire(raw: String?): RenderPerformanceTier = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "smooth_first", "smooth" -> SMOOTH_FIRST
            "quality_first", "full" -> QUALITY_FIRST
            "battery_saver", "battery", "power_save" -> BATTERY_SAVER
            "balanced", "auto" -> BALANCED
            else -> DEFAULT
        }

        fun fromLegacyGlassQuality(legacy: GlassQualityPreference): RenderPerformanceTier = when (legacy) {
            GlassQualityPreference.SMOOTH -> SMOOTH_FIRST
            GlassQualityPreference.FULL -> QUALITY_FIRST
            GlassQualityPreference.AUTO -> BALANCED
        }
    }
}

/**
 * Unified, single-source-of-truth rendering budget consumed by glass chrome, bottom sheets
 * (including window FLAG_BLUR_BEHIND), streaming Markdown open-block layout pacing, and decorative clocks.
 */
@Immutable
data class PocketRenderPolicy(
    val tier: RenderPerformanceTier,
    val glassRenderMode: PocketGlassRenderMode,
    val allowWindowBlur: Boolean,
    val allowFullScreenBackdropCapture: Boolean,
    val allowLargeShadow: Boolean,
    val markdownMaxUpdatesPerSec: Int,
    val allowDecorativeAnimations: Boolean,
    val prefer60Hz: Boolean,
    val highDetailStaticTexture: Boolean,
    val tabletDownscaleOptical: Boolean = false,
    val allowDownsampledOpticalBackdrop: Boolean = false,
) {
    val markdownMinIntervalMs: Long
        get() = when {
            markdownMaxUpdatesPerSec <= 0 -> 0L
            else -> (1000L / markdownMaxUpdatesPerSec.coerceIn(10, 60)).coerceAtLeast(16L)
        }
}

/**
 * Pure deterministic resolver unifying API level, skin, screen dimensions, system reduce-motion,
 * and the user's [RenderPerformanceTier].
 *
 * Key invariants:
 * - Paper skin ALWAYS resolves to ZERO_GLASS with zero window blur / zero backdrop capture.
 * - API < 33 (e.g. HarmonyOS / Android 12 high-res tablets) NEVER enables full-screen FBO backdrop
 *   capture or window blur even in QUALITY_FIRST (uses multi-stop luminous static crystal glaze instead).
 * - API >= 33 Tablets in BALANCED mode enable tuned live optical glass (`FULL_OPTICAL` with
 *   `tabletDownscaleOptical = true`, skipping expensive full-screen `windowBlur` while keeping genuine
 *   translucent blur + lens refraction on floating chrome).
 * - SMOOTH_FIRST and BATTERY_SAVER disable all live backdrop capture, window blur, and large shadows.
 */
internal fun resolvePocketRenderPolicy(
    tier: RenderPerformanceTier,
    supportsLiveBackdrop: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
    screenWidthPx: Int = 1080,
    screenHeightPx: Int = 2400,
    smallestScreenWidthDp: Int = 390,
    reduceMotion: Boolean = false,
): PocketRenderPolicy {
    val isTablet = smallestScreenWidthDp >= LIGHTWEIGHT_FROST_TABLET_SW_DP
    val supportsOptical = supportsLiveBackdrop && sdkInt >= Build.VERSION_CODES.TIRAMISU
    val supportsDownsampledBlur = supportsLiveBackdrop && sdkInt >= Build.VERSION_CODES.S
    val allowBalancedWindowBlur = supportsOptical && !isTablet
    val isCompactHighApiPhone = sdkInt >= Build.VERSION_CODES.TIRAMISU && !isTablet
    if (!supportsLiveBackdrop) {
        return PocketRenderPolicy(
            tier = tier,
            glassRenderMode = PocketGlassRenderMode.ZERO_GLASS,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            allowLargeShadow = false,
            markdownMaxUpdatesPerSec = when (tier) {
                RenderPerformanceTier.QUALITY_FIRST -> 60
                RenderPerformanceTier.BATTERY_SAVER -> 15
                RenderPerformanceTier.BALANCED -> if (isCompactHighApiPhone) 60 else 30
                RenderPerformanceTier.SMOOTH_FIRST -> 30
            },
            allowDecorativeAnimations = !reduceMotion && tier != RenderPerformanceTier.BATTERY_SAVER,
            prefer60Hz = tier == RenderPerformanceTier.BATTERY_SAVER,
            highDetailStaticTexture = tier == RenderPerformanceTier.QUALITY_FIRST,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
        )
    }

    return when (tier) {
        RenderPerformanceTier.SMOOTH_FIRST -> PocketRenderPolicy(
            tier = tier,
            glassRenderMode = PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            allowLargeShadow = false,
            markdownMaxUpdatesPerSec = 30,
            allowDecorativeAnimations = false,
            prefer60Hz = false,
            highDetailStaticTexture = false,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
        )
        RenderPerformanceTier.BALANCED -> PocketRenderPolicy(
            tier = tier,
            glassRenderMode = if (allowBalancedWindowBlur) PocketGlassRenderMode.FULL_OPTICAL else PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = allowBalancedWindowBlur,
            allowFullScreenBackdropCapture = allowBalancedWindowBlur,
            allowLargeShadow = false,
            markdownMaxUpdatesPerSec = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) 60 else 30,
            allowDecorativeAnimations = !reduceMotion,
            prefer60Hz = false,
            highDetailStaticTexture = !allowBalancedWindowBlur,
            tabletDownscaleOptical = false,
            // API 31-32 devices & BALANCED tablets use quarter-res hardware RenderEffect blur (1/16 pixel area)
            allowDownsampledOpticalBackdrop = supportsDownsampledBlur && !allowBalancedWindowBlur,
        )
        RenderPerformanceTier.QUALITY_FIRST -> PocketRenderPolicy(
            tier = tier,
            glassRenderMode = if (supportsOptical) PocketGlassRenderMode.FULL_OPTICAL else PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = supportsOptical,
            allowFullScreenBackdropCapture = supportsOptical,
            allowLargeShadow = false,
            markdownMaxUpdatesPerSec = 60,
            allowDecorativeAnimations = !reduceMotion,
            prefer60Hz = false,
            highDetailStaticTexture = true,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = supportsDownsampledBlur && !supportsOptical,
        )
        RenderPerformanceTier.BATTERY_SAVER -> PocketRenderPolicy(
            tier = tier,
            glassRenderMode = PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            allowWindowBlur = false,
            allowFullScreenBackdropCapture = false,
            allowLargeShadow = false,
            markdownMaxUpdatesPerSec = 15,
            allowDecorativeAnimations = false,
            prefer60Hz = true,
            highDetailStaticTexture = false,
            tabletDownscaleOptical = false,
            allowDownsampledOpticalBackdrop = false,
        )
    }
}

@Composable
internal fun canCaptureGlassBackdrop(): Boolean {
    val policy = LocalRenderPolicy.current
    return policy.allowFullScreenBackdropCapture &&
        policy.glassRenderMode == PocketGlassRenderMode.FULL_OPTICAL &&
        LocalGlassRenderMode.current == PocketGlassRenderMode.FULL_OPTICAL
}

@Composable
internal fun canCaptureDownsampledBackdrop(): Boolean {
    val policy = LocalRenderPolicy.current
    return policy.allowDownsampledOpticalBackdrop &&
        !canCaptureGlassBackdrop() &&
        isGlassRenderingEnabled()
}

internal val LocalRenderPolicy = staticCompositionLocalOf {
    resolvePocketRenderPolicy(
        tier = RenderPerformanceTier.BALANCED,
        supportsLiveBackdrop = true,
    )
}

internal fun PocketRenderPolicy.toUiRenderPolicy(
    reduceMotion: Boolean = false,
    backdropCapture: BackdropCaptureBudget? = null,
): UiRenderPolicy {
    val supportsLive = glassRenderMode != PocketGlassRenderMode.ZERO_GLASS
    val captureEnabled = backdropCapture?.enabled
        ?: (supportsLive && tier != RenderPerformanceTier.BATTERY_SAVER)
    val blurRadiusDp = backdropCapture?.blurRadiusDp ?: when {
        !captureEnabled -> DEFAULT_BACKDROP_BLUR_RADIUS_DP
        tier == RenderPerformanceTier.QUALITY_FIRST -> 18f
        else -> 14f
    }
    return UiRenderPolicy(
        tier = when (tier) {
            RenderPerformanceTier.SMOOTH_FIRST -> UiRenderTier.SMOOTH_FIRST
            RenderPerformanceTier.BALANCED -> UiRenderTier.BALANCED
            RenderPerformanceTier.QUALITY_FIRST -> UiRenderTier.QUALITY_FIRST
            RenderPerformanceTier.BATTERY_SAVER -> UiRenderTier.BATTERY_SAVER
        },
        backdropMode = when (glassRenderMode) {
            PocketGlassRenderMode.FULL_OPTICAL -> UiBackdropMode.FULL_OPTICAL
            PocketGlassRenderMode.LIGHTWEIGHT_FROST -> UiBackdropMode.LIGHTWEIGHT_FROST
            PocketGlassRenderMode.ZERO_GLASS -> UiBackdropMode.NONE
        },
        allowWindowBlur = allowWindowBlur,
        allowFullScreenBackdropCapture = allowFullScreenBackdropCapture,
        markdownMaxUpdatesPerSec = markdownMaxUpdatesPerSec,
        allowDecorativeAnimations = allowDecorativeAnimations,
        prefer60Hz = prefer60Hz,
        highDetailStaticTexture = highDetailStaticTexture,
        tabletDownscaleOptical = tabletDownscaleOptical,
        allowDownsampledOpticalBackdrop = allowDownsampledOpticalBackdrop,
        reduceMotion = reduceMotion,
        supportsLiveBackdrop = supportsLive,
        backdropCaptureEnabled = captureEnabled,
        backdropBlurRadiusDp = blurRadiusDp,
    )
}

internal fun PocketPerformanceProfile.toUiRenderPolicy(
    reduceMotion: Boolean = false,
): UiRenderPolicy = renderPolicy.toUiRenderPolicy(
    reduceMotion = reduceMotion,
    backdropCapture = backdropCapture,
)
