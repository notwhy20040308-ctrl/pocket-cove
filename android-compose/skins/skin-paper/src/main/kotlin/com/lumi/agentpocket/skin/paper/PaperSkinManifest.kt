package com.lumi.agentpocket.skin.paper

import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry

public object PaperSkinManifest {
    public const val SKIN_ID: String = "paper_journal"

    public val meta: UiSkinMeta = UiSkinMeta(
        id = SKIN_ID,
        title = "纸质手账",
        subtitle = "棉纸刊物 · 便签与印章",
        tagline = "独立骨架",
        badge = "手账",
        supportsLiveBackdrop = false,
        supportsDayMode = true,
        supportsNightMode = true,
        dayPalettes = listOf(
            UiPaletteOption(
                id = "mint",
                label = "松烟青",
                englishLabel = "Pine Ink",
                swatchColor = PaperMaterialSource.resolve(night = false).stamp("mint"),
            ),
            UiPaletteOption(
                id = "sky",
                label = "靛蓝墨",
                englishLabel = "Indigo Ink",
                swatchColor = PaperMaterialSource.resolve(night = false).stamp("sky"),
            ),
            UiPaletteOption(
                id = "cream",
                label = "朱砂印",
                englishLabel = "Cinnabar Ink",
                swatchColor = PaperMaterialSource.resolve(night = false).stamp("cream"),
            ),
        ),
        nightPalettes = listOf(
            UiPaletteOption(
                id = "mint",
                label = "夜松烟",
                englishLabel = "Pine Ink",
                swatchColor = PaperMaterialSource.resolve(night = true).stamp("mint"),
            ),
            UiPaletteOption(
                id = "sky",
                label = "夜靛蓝",
                englishLabel = "Indigo Ink",
                swatchColor = PaperMaterialSource.resolve(night = true).stamp("sky"),
            ),
            UiPaletteOption(
                id = "cream",
                label = "夜朱砂",
                englishLabel = "Cinnabar Ink",
                swatchColor = PaperMaterialSource.resolve(night = true).stamp("cream"),
            ),
        ),
    )

    public fun register() {
        UiSkinRegistry.register(PaperSkinPlugin)
    }
}
