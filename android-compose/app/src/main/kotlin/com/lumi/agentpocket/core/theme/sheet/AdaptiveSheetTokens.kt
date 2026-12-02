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
    val pillIdleBg: Color
)

@Composable
internal fun rememberAdaptiveSheetTokens(night: Boolean, palette: String): AdaptiveSheetTokens {
    val paper = LocalPaperJournal.current
    return if (paper) {
        AdaptiveSheetTokens(
            paper = true,
            inkMain = JournalPaper.ink(night),
            inkSub = JournalPaper.inkMuted(night),
            accent = JournalPaper.stamp(palette, night),
            edge = JournalPaper.rule(night),
            cardBg = JournalPaper.card(night),
            insetBg = JournalPaper.inset(night),
            pillIdleBg = JournalPaper.card(night)
        )
    } else {
        AdaptiveSheetTokens(
            paper = false,
            inkMain = DreamColors.inkPrimary(night, palette),
            inkSub = DreamColors.inkSecondary(night, palette),
            accent = DreamColors.themeAccent(palette, night),
            edge = DreamColors.glassBorder(night),
            cardBg = DreamColors.glassCard(night),
            insetBg = DreamColors.glassInset(night),
            pillIdleBg = DreamColors.glassPillIdle(night)
        )
    }
}

@Composable
internal fun Modifier.adaptiveThemeCard(
    night: Boolean,
    glassShape: androidx.compose.ui.graphics.Shape,
    paperCorner: Dp = 6.dp,
    tint: Color = Color.Unspecified,
    stackedShadow: Boolean = false
): Modifier = if (LocalPaperJournal.current) {
    journalCard(
        night = night,
        cornerRadius = paperCorner,
        accentEdge = tint.takeIf { it != Color.Unspecified },
        stackedShadow = stackedShadow
    )
} else {
    liquidGlass(
        shape = glassShape,
        night = night,
        tint = tint,
        style = LiquidGlassStyle.CARD
    )
}
