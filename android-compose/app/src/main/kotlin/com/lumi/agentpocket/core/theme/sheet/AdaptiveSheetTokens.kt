@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class AdaptiveSheetTokens(
    val paper: Boolean,
    val inkMain: Color,
    val inkSub: Color,
    val accent: Color,
    val edge: Color,
    val cardBg: Color,
    val insetBg: Color,
    val pillIdleBg: Color,
    val skinTokens: PocketSkinTokens = if (paper) {
        resolvePaperSkinTokens(night = false, palette = "mint")
    } else {
        resolveGlassSkinTokens(night = false, palette = "mint")
    },
) {
    val warn: Color get() = skinTokens.warn
    val live: Color get() = skinTokens.live
    val danger: Color get() = skinTokens.danger
    val onAccent: Color get() = skinTokens.onAccent
    val cardShape: androidx.compose.ui.graphics.Shape get() = skinTokens.cardShape
    val chipShape: androidx.compose.ui.graphics.Shape get() = skinTokens.chipShape
    val dialogShape: androidx.compose.ui.graphics.Shape get() = skinTokens.dialogShape
    val inputShape: androidx.compose.ui.graphics.Shape get() = skinTokens.inputShape
    val titleFont: androidx.compose.ui.text.font.FontFamily get() = skinTokens.titleFont
    val metaFont: androidx.compose.ui.text.font.FontFamily get() = skinTokens.metaFont
    val bodyFont: androidx.compose.ui.text.font.FontFamily get() = skinTokens.bodyFont
    val controlShape: androidx.compose.ui.graphics.Shape get() = skinTokens.controlShape
    val badgeShape: androidx.compose.ui.graphics.Shape get() = skinTokens.badgeShape
    fun platformAccent(agent: String): Color = skinTokens.platformAccent(agent)
}

@Composable
internal fun rememberAdaptiveSheetTokens(night: Boolean, palette: String): AdaptiveSheetTokens {
    val activeTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val resolved = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    return AdaptiveSheetTokens(
        paper = resolved.skinId == "paper_journal" || !resolved.floatingChrome,
        inkMain = resolved.inkPrimary,
        inkSub = resolved.inkSecondary,
        accent = resolved.accent,
        edge = resolved.divider,
        cardBg = resolved.cardBg,
        insetBg = resolved.insetBg,
        pillIdleBg = resolved.pillIdleBg,
        skinTokens = resolved,
    )
}

@Composable
internal fun Modifier.adaptiveThemeCard(
    night: Boolean,
    glassShape: androidx.compose.ui.graphics.Shape,
    paperCorner: Dp = 6.dp,
    tint: Color = Color.Unspecified,
    stackedShadow: Boolean = false
): Modifier {
    val provider = LocalPocketSurfaceProvider.current
    val activeTokens = LocalPocketSkinTokens.current
    val tokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(provider, night, activeTokens.palette) {
            provider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    return with(provider) {
        this@adaptiveThemeCard.cardSurface(
            tokens = tokens,
            note = false,
            accentEdge = tint.takeIf { it != Color.Unspecified },
            stackedShadow = stackedShadow,
        )
    }
}
