package com.lumi.agentpocket

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class IdeaEntry { EdgeTab, Menu }
internal typealias IdeaContainer = SidebarLayout
internal enum class IdeaRowPart { Id, Title, Preview, Copy }
internal enum class IdeaDetailPart { Title, Body, Actions }
internal enum class ThemeTransition { Reveal, Slide, Fade }
internal enum class ThemeTreatment { Plain, Layered }

internal data class IdeaPage(
    val entry: IdeaEntry = IdeaEntry.EdgeTab,
    val compact: IdeaContainer = IdeaContainer.Drawer,
    val wide: IdeaContainer = IdeaContainer.Split,
    val row: List<IdeaRowPart> = IdeaRowPart.entries,
    val detail: List<IdeaDetailPart> = IdeaDetailPart.entries
) {
    fun container(width: Dp) = if (width >= 600.dp) wide else compact
}

internal data class ThemePaletteOverrides(
    val surface: Int?, val ink: Int?, val muted: Int?, val accent: Int?, val divider: Int?
)

internal data class ThemeTokens(
    val light: ThemePaletteOverrides?, val dark: ThemePaletteOverrides?,
    val titleSp: Int?, val bodySp: Int?, val insetDp: Int?, val gapDp: Int?, val radiusDp: Int?,
    val treatment: ThemeTreatment?, val transition: ThemeTransition?, val openMs: Int?, val closeMs: Int?
)

internal data class ThemeDocument(
    val id: String, val version: String, val label: String, val tokens: ThemeTokens, val ideas: IdeaPage
) {
    companion object {
        fun parse(bytes: ByteArray): ThemeDocument = parseThemeDocument(bytes)
    }
}

internal val LocalThemeDocument = compositionLocalOf<ThemeDocument?> { null }
