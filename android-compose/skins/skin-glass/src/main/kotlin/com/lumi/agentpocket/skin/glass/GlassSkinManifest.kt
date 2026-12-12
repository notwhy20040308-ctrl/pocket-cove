package com.lumi.agentpocket.skin.glass

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry

public object GlassSkinManifest {
    public const val SKIN_ID: String = "liquid_glass"
    public const val RIVER: String = "star_river"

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
                englishLabel = "Mint",
                primaryContainer = Color(0xFFD6F2E8),
                background = Color(0xFFB3E8D8),
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "mint").accent,
            ),
            UiPaletteOption(
                id = "sky",
                label = "晴空琉璃",
                englishLabel = "Sky",
                primaryContainer = Color(0xFFDCEBFF),
                background = Color(0xFFBBD9FA),
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "sky").accent,
            ),
            UiPaletteOption(
                id = "cream",
                label = "暖阳琥珀",
                englishLabel = "Amber",
                primaryContainer = Color(0xFFFCE5D8),
                background = Color(0xFFF6DFC3),
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "cream").accent,
            ),
            UiPaletteOption(
                id = "snowglobe",
                label = "冬日雪景",
                englishLabel = "Winter Snow",
                primaryContainer = Color(0xFFFCE2E6),
                background = Color(0xFFBDDCF6),
                seasonalBackdrop = true,
                swatchColor = GlassMaterialSource.resolve(night = false, palette = "snowglobe").accent,
            ),
            UiPaletteOption(
                id = RIVER,
                label = "梦幻星河",
                englishLabel = "River of Stars",
                primaryContainer = Color(0xFFDFE6FF),
                background = Color(0xFFDDEAFF),
                swatchColor = GlassMaterialSource.resolve(night = false, palette = RIVER).accent,
            ),
        ),
        nightPalettes = listOf(
            UiPaletteOption(
                id = "mint",
                label = "极光翡翠",
                englishLabel = "Aurora Jade",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "mint").accent,
            ),
            UiPaletteOption(
                id = "sky",
                label = "极夜星蓝",
                englishLabel = "Midnight Sapphire",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "sky").accent,
            ),
            UiPaletteOption(
                id = "cream",
                label = "暮光玫金",
                englishLabel = "Twilight Rose",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "cream").accent,
            ),
            UiPaletteOption(
                id = "snowglobe",
                label = "圣诞水晶球",
                englishLabel = "Snowglobe",
                seasonalBackdrop = true,
                swatchColor = GlassMaterialSource.resolve(night = true, palette = "snowglobe").accent,
            ),
            UiPaletteOption(
                id = RIVER,
                label = "梦幻星河",
                englishLabel = "River of Stars",
                swatchColor = GlassMaterialSource.resolve(night = true, palette = RIVER).accent,
            ),
        ),
    )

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
                        englishLabel = ov.labelFor(night)?.takeIf { it.isNotBlank() } ?: opt.englishLabel,
                        swatchColor = ov.swatchFor(night) ?: opt.swatchColor,
                    )
                }
            }
            val extra = GlassLiveOverrides.extraPalettesFor(night = night, builtInIds = builtIn.map { it.id }.toSet())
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
