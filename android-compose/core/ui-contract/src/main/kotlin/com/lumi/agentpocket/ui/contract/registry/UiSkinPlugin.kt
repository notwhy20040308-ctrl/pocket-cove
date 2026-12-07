package com.lumi.agentpocket.ui.contract.registry

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider

@Immutable
public data class UiPaletteOption(
    val id: String,
    val label: String,
    val swatchColor: Color,
)

@Immutable
public data class UiSkinMeta(
    val id: String,
    val title: String,
    val subtitle: String,
    val tagline: String = "",
    val badge: String = "",
    val supportsLiveBackdrop: Boolean = false,
    val supportsDayMode: Boolean = true,
    val supportsNightMode: Boolean = true,
    val dayPalettes: List<UiPaletteOption> = emptyList(),
    val nightPalettes: List<UiPaletteOption> = emptyList(),
) {
    public fun supportsMode(night: Boolean): Boolean =
        if (night) supportsNightMode else supportsDayMode

    public fun palettesFor(night: Boolean): List<UiPaletteOption> =
        if (night) nightPalettes else dayPalettes

    public fun supportsPaletteSwitching(night: Boolean): Boolean =
        palettesFor(night).size > 1
}

public interface UiSkinPlugin {
    public val meta: UiSkinMeta
    public val surfaceProvider: UiSurfaceProvider
    public val id: String
        get() = meta.id
}
