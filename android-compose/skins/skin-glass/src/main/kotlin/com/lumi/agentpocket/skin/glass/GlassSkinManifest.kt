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
            UiPaletteOption(
                id = "snowglobe",
                label = "冬日雪景",
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "snowglobe").accent,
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
            UiPaletteOption(
                id = "snowglobe",
                label = "圣诞水晶球",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "snowglobe").accent,
            ),
        ),
    )

    private val builtInPaletteIds: Set<String> = setOf("mint", "sky", "cream", "snowglobe")

    public fun resolvedMeta(): UiSkinMeta {
        if (GlassLiveOverrides.currentBundle.palettes.isEmpty()) return meta
        fun merge(builtIn: List<UiPaletteOption>, night: Boolean): List<UiPaletteOption> {
            val merged = builtIn.map { opt ->
                val ov = GlassLiveOverrides.paletteFor(opt.id)
                if (ov == null) {
                    opt
                } else {
                    opt.copy(
                        label = ov.labelFor(night)?.takeIf { it.isNotBlank() } ?: opt.label,
                        swatchColor = ov.swatchFor(night) ?: opt.swatchColor,
                    )
                }
            }
            val extra = GlassLiveOverrides.extraPalettesFor(night = night, builtInIds = builtInPaletteIds)
            return if (extra.isEmpty()) merged else merged + extra
        }
        return meta.copy(
            dayPalettes = merge(meta.dayPalettes, night = false),
            nightPalettes = merge(meta.nightPalettes, night = true),
        )
    }

    public fun register() {
        UiSkinRegistry.register(GlassSkinPlugin)
    }
}
