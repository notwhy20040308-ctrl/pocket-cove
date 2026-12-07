package com.lumi.agentpocket.skin.glass

import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry

public object GlassSkinManifest {
    public const val SKIN_ID: String = "liquid_glass"

    public val meta: UiSkinMeta = UiSkinMeta(
        id = SKIN_ID,
        title = "液态玻璃",
        subtitle = "通透折光 · 悬浮胶囊",
        tagline = "默认原生",
        badge = "默认",
        supportsLiveBackdrop = true,
        supportsDayMode = true,
        supportsNightMode = true,
        dayPalettes = listOf(
            UiPaletteOption(
                id = "mint",
                label = "薄荷琉璃",
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "mint").accent,
            ),
            UiPaletteOption(
                id = "sky",
                label = "晴空琉璃",
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "sky").accent,
            ),
            UiPaletteOption(
                id = "cream",
                label = "暖阳琥珀",
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "cream").accent,
            ),
        ),
        nightPalettes = listOf(
            UiPaletteOption(
                id = "mint",
                label = "极光翡翠",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "mint").accent,
            ),
            UiPaletteOption(
                id = "sky",
                label = "极夜星蓝",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "sky").accent,
            ),
            UiPaletteOption(
                id = "cream",
                label = "暮光玫金",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "cream").accent,
            ),
        ),
    )

    public fun register() {
        UiSkinRegistry.register(GlassSkinPlugin)
    }
}
