package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamProcessOpticsTest {
    @Test fun processGlyphsAndTextKeepTheirContrastAtBothGradientStops() {
        val themes = listOf("mint", "sky", "cream").flatMap { palette ->
            listOf(palette to false, palette to true)
        }
        for (paper in listOf(false, true)) for ((palette, night) in themes) {
            val tokens = tokens(paper, palette, night)
            val paints = mapOf(
                "show" to processTogglePaint(tokens, night, expanded = false),
                "hide" to processTogglePaint(tokens, night, expanded = true),
                "collapse" to processPillPaint(tokens, night),
            )
            val backdrops = listOf(Color.Black, Color.White, Color(0xFFFAFBFC), Color(0xFF202734)) +
                DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()
            for ((control, paint) in paints) {
                val draws = listOf(
                    Triple("arrow", paint.actionInk, 7.0),
                    Triple("title", paint.titleInk, 7.0),
                    Triple("count", paint.detailInk, 4.5),
                )
                for (position in 0..10) for (backdrop in backdrops) {
                    val fill = lerp(paint.start, paint.end, position / 10f).compositeOver(backdrop)
                    for ((part, ink, threshold) in draws) {
                        val ratio = ContrastGuard.contrastRatio(ink.compositeOver(fill).toArgb(), fill.toArgb())
                        assertTrue("$paper $palette $night $control $part stop=$position ratio=$ratio", ratio >= threshold)
                    }
                }
                assertTrue("hairline border $paper $palette $night $control", paint.border.alpha < 0.7f)
            }
            if (paper) {
                assertEquals(tokens.insetBg, paints.getValue("show").start)
                assertEquals(JournalPaper.note(night), paints.getValue("hide").start)
                assertEquals(tokens.insetBg, paints.getValue("collapse").start)
                assertTrue(paints.values.all { it.start == it.end && it.start.alpha == 1f })
            } else {
                assertTrue(paints.filterKeys { it != "collapse" }.values.all { it.start != it.end })
                assertTrue(paints.values.all { it.start.alpha < 1f && it.end.alpha < 1f })
            }
        }
    }

    private fun tokens(paper: Boolean, palette: String, night: Boolean): AdaptiveSheetTokens =
        if (paper) {
            AdaptiveSheetTokens(
                paper = true,
                inkMain = JournalPaper.ink(night),
                inkSub = JournalPaper.inkMuted(night),
                accent = JournalPaper.stamp(palette, night),
                edge = JournalPaper.rule(night),
                cardBg = JournalPaper.card(night),
                insetBg = JournalPaper.inset(night),
                pillIdleBg = JournalPaper.card(night),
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
                pillIdleBg = DreamColors.glassPillIdle(night),
            )
        }
}
