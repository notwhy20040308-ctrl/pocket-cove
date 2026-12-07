package com.lumi.agentpocket.ui.contract.backdrop

import androidx.compose.runtime.Immutable

/**
 * Scaling strategy for image-backed backdrops (photos, illustrations, or theme-pack textures).
 */
public enum class UiBackdropImageScale {
    COVER,
    CONTAIN,
    TILE,
}

/**
 * Base visual source for a skin's backdrop canvas.
 * Allows skins and external theme packs to swap between procedural shaders, paper stock,
 * or ordinary image assets without changing any feature screen.
 */
@Immutable
public sealed interface UiBackdropSource {
    @Immutable
    public data class ProceduralShader(
        public val shaderId: String,
        public val palette: String,
    ) : UiBackdropSource

    @Immutable
    public data class SolidPaper(
        public val grainStrength: Float = 1f,
    ) : UiBackdropSource

    @Immutable
    public data class ImageAsset(
        public val uri: String,
        public val scaleMode: UiBackdropImageScale = UiBackdropImageScale.COVER,
        public val blurRadiusDp: Float = 0f,
    ) : UiBackdropSource
}

/**
 * Optional luminous overlay composited above any [UiBackdropSource] (including ordinary images).
 * Keeps future backlight curves and ambient glow layers cleanly decoupled from base imagery.
 */
@Immutable
public sealed interface UiBackdropGlowOverlay {
    @Immutable
    public data object None : UiBackdropGlowOverlay

    @Immutable
    public data class BacklightCurve(
        public val curveId: String = "silk_soft",
        public val intensity: Float = 1f,
    ) : UiBackdropGlowOverlay

    @Immutable
    public data class AmbientGlow(
        public val anchorX: Float = 0.20f,
        public val anchorY: Float = 0.15f,
        public val intensity: Float = 0.65f,
    ) : UiBackdropGlowOverlay
}

/**
 * Composable backdrop recipe pairing an extensible base source with an optional luminous overlay.
 */
@Immutable
public data class UiBackdropLayerSpec(
    public val source: UiBackdropSource,
    public val glowOverlay: UiBackdropGlowOverlay = UiBackdropGlowOverlay.None,
    public val scrimAlpha: Float = 0f,
) {
    public fun normalized(): UiBackdropLayerSpec = copy(
        scrimAlpha = scrimAlpha.coerceIn(0f, 0.85f),
        glowOverlay = when (val glow = glowOverlay) {
            UiBackdropGlowOverlay.None -> glow
            is UiBackdropGlowOverlay.BacklightCurve -> glow.copy(intensity = glow.intensity.coerceIn(0f, 2f))
            is UiBackdropGlowOverlay.AmbientGlow -> glow.copy(
                anchorX = glow.anchorX.coerceIn(0f, 1f),
                anchorY = glow.anchorY.coerceIn(0f, 1f),
                intensity = glow.intensity.coerceIn(0f, 2f),
            )
        },
    )
}
