package com.lumi.agentpocket.core.designsystem.glass.v2

import com.lumi.agentpocket.RenderPerformanceTier

/**
 * Selects the concrete optical backdrop pipeline at runtime while preserving instant A/B
 * rollback to the legacy downsampled pipeline or pure Canvas frost.
 */
internal enum class GlassOpticalBackend {
    /** API 33+ high/extreme tier powered by Kyant AGSL RuntimeShader backdrop. */
    KYANT_AGSL,

    /** API 29-35 single-context GLES 3.0 + HardwareBuffer packed Atlas + Dual-Kawase pipeline. */
    GLES30_ATLAS,

    /** Legacy Compose GraphicsLayer 0.125x downsampled RenderEffect fallback (A/B rollback target). */
    LEGACY_DOWNSAMPLED,

    /** Pure Canvas gradient/sheen frost veil without offscreen blur passes. */
    CANVAS_FROST,

    /** Paper ink skin surface (no optical glass). */
    PAPER,
}

internal data class GlassOpticalBackendInput(
    val sdkInt: Int,
    val isPaperSkin: Boolean,
    val glassRenderingEnabled: Boolean,
    val renderTier: RenderPerformanceTier,
    val supportsLiveBackdrop: Boolean,
    val useGlassRendererV2: Boolean,
    val allowDownsampledOpticalBackdrop: Boolean,
    val supportsFullOptical: Boolean,
    val engineDegraded: Boolean = false,
)

internal object GlassOpticalBackendResolver {
    fun resolve(input: GlassOpticalBackendInput): GlassOpticalBackend {
        if (input.isPaperSkin) {
            return GlassOpticalBackend.PAPER
        }
        if (!input.glassRenderingEnabled || input.renderTier == RenderPerformanceTier.BATTERY_SAVER) {
            return GlassOpticalBackend.CANVAS_FROST
        }
        if (input.sdkInt >= 33 && input.supportsFullOptical && input.supportsLiveBackdrop) {
            return GlassOpticalBackend.KYANT_AGSL
        }
        val downsampledAllowed = input.allowDownsampledOpticalBackdrop && input.supportsLiveBackdrop
        if (downsampledAllowed) {
            if (input.sdkInt >= 29 && input.useGlassRendererV2 && !input.engineDegraded) {
                return GlassOpticalBackend.GLES30_ATLAS
            }
            if (!input.useGlassRendererV2) {
                return GlassOpticalBackend.LEGACY_DOWNSAMPLED
            }
        }
        return GlassOpticalBackend.CANVAS_FROST
    }
}
