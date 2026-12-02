package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import java.io.File
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class PaperJournalMaterialTest {
    private fun luminance(c: Color): Double {
        fun linear(v: Float) = if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        return .2126 * linear(c.red) + .7152 * linear(c.green) + .0722 * linear(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val light = luminance(a)
        val dark = luminance(b)
        return (maxOf(light, dark) + .05) / (minOf(light, dark) + .05)
    }

    @Test fun fiveStocksMeetWorstPixelContrastInBothThemes() {
        for (night in listOf(false, true)) {
            val cap = JournalPaper.cap(night)
            assertEquals(if (night) 4 else 5, cap)
            for (stock in listOf(JournalPaper.page(night), JournalPaper.card(night), JournalPaper.note(night),
                JournalPaper.inset(night), JournalPaper.folio(night))) {
                for (delta in -cap..cap) {
                    val d = delta / 255f
                    val pixel = Color(stock.red + d, stock.green + d, stock.blue + d)
                    val primary = contrast(JournalPaper.ink(night), pixel)
                    val secondary = contrast(JournalPaper.inkMuted(night), pixel)
                    assertTrue("primary $primary on $pixel", primary >= 10.5)
                    assertTrue("secondary $secondary on $pixel", secondary >= 5.2)
                    for (ink in listOf(JournalPaper.warn(night), JournalPaper.margin(night),
                        JournalPaper.pine(night), JournalPaper.blue(night))) {
                        assertTrue("label $ink on $pixel", contrast(ink, pixel) >= 4.5)
                    }
                }
            }
            for (seal in listOf(JournalPaper.margin(night), JournalPaper.pine(night), JournalPaper.blue(night))) {
                assertTrue("glyph on solid seal", contrast(JournalPaper.onSeal(night), seal) >= 7.0)
                assertTrue("selected mode on paper", contrast(seal, JournalPaper.inset(night)) >= 3.0)
            }
            val fill = SubagentRatioDisplay.resolveSurfaceSpec(SubagentCounts(1, 2), night, true, JournalPaper.ink(night))
                .containerFill.compositeOver(JournalPaper.folio(night))
            assertTrue(contrast(JournalPaper.pine(night), fill) >= 4.5)
            assertTrue(contrast(JournalPaper.ink(night), fill) >= 7.0)
        }
    }

    @Test fun fiberShaderHasOnlyStaticStockAndViewportInputs() {
        assertTrue(PAPER_FIBER_SHADER.contains("half4 main(float2 xy)"))
        val uniforms = Regex("""uniform\s+\w+\s+(\w+)\s*;""").findAll(PAPER_FIBER_SHADER)
            .map { it.groupValues[1] }.toSet()
        assertEquals(setOf("uSize", "uCap", "uDensity", "uStock", "uBase8"), uniforms)
        assertTrue(PAPER_FIBER_SHADER.contains("clamp((uCap-.5)*relief+dith,-uCap,uCap)"))
    }

    @Test fun reverseEdgesAreIndependentQuantizedSmoothsteps() {
        fun levels(top: Int, bottom: Int, forward: Boolean = true, backward: Boolean = true, ready: Boolean = true) =
            journalEdgeLevels(ready, forward, backward, top, bottom, 48f)
        assertEquals(JournalEdgeLevels(), levels(99, 99, ready = false))
        assertEquals(JournalEdgeLevels(), levels(99, 99, forward = false, backward = false))
        assertEquals(JournalEdgeLevels(16, 0), levels(99, 99, backward = false))
        assertEquals(JournalEdgeLevels(0, 16), levels(99, 99, forward = false))
        assertEquals(JournalEdgeLevels(3, 14), levels(12, 36))
        assertEquals(JournalEdgeLevels(8, 0), levels(24, -1))
        assertEquals((0..16).toList(), (0..96).map { levels(it, 0).top }.distinct())
    }

    @Test fun journalDrawingSourcesStayIndependentOfBackdropSampling() {
        val source = File("src/main/kotlin/com/lumi/agentpocket")
        val files = File(source, "feature/journal").walkTopDown().filter { it.extension == "kt" }.toList() +
            File(source, "core/designsystem/PaperJournal.kt")
        require(files.size > 1)
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        for (file in files) {
            assertFalse("Glass draw call in ${file.name}", glassCall.containsMatchIn(file.readText().replace(comments, "")))
        }
    }

    @Test fun journalMaterialsAndChromeUseNoGlass() {
        val previous = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                Modifier.journalSheet(night).journalCard(night)
                    .journalStickyNote(night, JournalPaper.margin(night), highlighted = true)
                    .journalFolio(night, true) { 16 }.journalFolio(night, false) { 8 }
                AdaptiveMenuTokens.resolve(paper = true, night = night, palette = "mint")
            }
            assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }
}
