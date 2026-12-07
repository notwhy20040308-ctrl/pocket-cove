package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * ISS-115: Dual-skin floating overflow menu visual tokens, WCAG contrast ratios,
 * Liquid Glass vs Paper Journal material separation, and strict 0 GlassProbe verification in Paper mode.
 */
class AdaptiveDropdownMenuTest {

    private val palettes = listOf("mint", "sky", "cream")

    private fun linearize(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun compositeOver(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = (fg.red * a + bg.red * inv).coerceIn(0f, 1f),
            green = (fg.green * a + bg.green * inv).coerceIn(0f, 1f),
            blue = (fg.blue * a + bg.blue * inv).coerceIn(0f, 1f),
            alpha = 1f
        )
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val effFg = if (fg.alpha < 0.999f) compositeOver(fg, bg) else fg
        val l1 = relativeLuminance(effFg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun liquidGlassAndPaperJournalMenuTokensAreDistinctAcrossAllFourStates() {
        for (night in listOf(false, true)) {
            for (palette in palettes) {
                val glass = AdaptiveMenuTokens.resolve(paper = false, night = night, palette = palette)
                val paper = AdaptiveMenuTokens.resolve(paper = true, night = night, palette = palette)

                // Distinct container & item geometry
                assertEquals(20f, glass.cornerRadiusDp, 0.01f)
                assertEquals(12f, glass.itemCornerRadiusDp, 0.01f)
                assertTrue("Liquid Glass menu must use ContinuousRoundedRectangle squircle", glass.usesContinuousSquircle)
                assertTrue("Liquid Glass menu must enable Fresnel rim highlight", glass.usesFresnelHighlight)
                assertFalse("Liquid Glass menu must not overlay cotton paper grain", glass.usesPaperTexture)

                assertEquals(8f, paper.cornerRadiusDp, 0.01f)
                assertEquals(5f, paper.itemCornerRadiusDp, 0.01f)
                assertFalse("Paper Journal menu must use crisp stationery corner, not squircle", paper.usesContinuousSquircle)
                assertFalse("Paper Journal menu must not use glass Fresnel highlight", paper.usesFresnelHighlight)
                assertTrue("Paper Journal menu must apply seamless cotton paper texture", paper.usesPaperTexture)

                // Distinct translucency & material color families (dark mode >= 0xF2 ~95% opaque for bright-bubble legibility)
                if (night) {
                    assertTrue(
                        "Liquid Glass dark menu (alpha=${glass.representativeSurfaceColor.alpha}) must be >= 0xF2 (~95%) for legibility",
                        glass.representativeSurfaceColor.alpha in (0xF2 / 255f - 0.002f)..0.97f
                    )
                } else {
                    assertTrue(
                        "Liquid Glass light menu (alpha=${glass.representativeSurfaceColor.alpha}) must be translucent crystal",
                        glass.representativeSurfaceColor.alpha in 0.84f..0.96f
                    )
                }
                assertEquals(
                    "Paper Journal card surface must stay opaque stationery stock",
                    1.0f,
                    paper.representativeSurfaceColor.alpha,
                    0.001f
                )
                val paperTokens = resolvePaperSkinTokens(night = night, palette = palette)
                assertEquals(paperTokens.cardBg, paper.representativeSurfaceColor)
                assertEquals(paperTokens.divider, paper.borderTopColor)
                assertEquals(paperTokens.scrimColor.red, paper.shadowColor.red, 0.001f)
                assertEquals(paperTokens.scrimColor.green, paper.shadowColor.green, 0.001f)
                assertEquals(paperTokens.scrimColor.blue, paper.shadowColor.blue, 0.001f)
                assertTrue("Paper menu shadow must carry visible elevation alpha", paper.shadowColor.alpha in 0.10f..0.60f)
                assertEquals(paperTokens.accent, paper.accentColor)
                assertNotEquals(glass.representativeSurfaceColor, paper.representativeSurfaceColor)
                assertNotEquals(glass.pressHighlightColor, paper.pressHighlightColor)

                // Compact editorial proportions
                assertTrue("Menu item height (${glass.itemMinHeightDp}) must be compact 40..42dp", glass.itemMinHeightDp in 40f..42f)
                assertTrue("Menu width bounds must stay sleek (${glass.minWidthDp}..${glass.maxWidthDp})", glass.minWidthDp >= 212f && glass.maxWidthDp <= 272f)
            }
        }
    }

    @Test
    fun allFourStatesAndPalettesMeetStrictWcagContrastEvenOverWorstCaseContent() {
        val extremeUnderlyingBackgrounds = listOf(
            Color.Black,
            Color.White,
            Color(0xFF0A1F1A),
            Color(0xFF1A6CF0),
            Color(0xFFF6F1E5)
        )

        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                for (palette in palettes) {
                    val spec = AdaptiveMenuTokens.resolve(paper = paper, night = night, palette = palette)
                    val backdropCandidates = buildList {
                        addAll(extremeUnderlyingBackgrounds)
                        if (!paper) {
                            addAll(DreamColors.agslSpec(palette, night).worstCaseBackdropSamples())
                        } else {
                            add(JournalPaper.page(night))
                            add(JournalPaper.note(night))
                        }
                    }

                    var worstPrimary = Double.MAX_VALUE
                    var worstSecondary = Double.MAX_VALUE
                    var worstDanger = Double.MAX_VALUE
                    for (underlying in backdropCandidates) {
                        val compositedTop = compositeOver(spec.containerTopColor, underlying)
                        val compositedBottom = compositeOver(spec.containerBottomColor, underlying)
                        for (surface in listOf(compositedTop, compositedBottom)) {
                            worstPrimary = min(worstPrimary, contrastRatio(spec.textPrimary, surface))
                            worstSecondary = min(worstSecondary, contrastRatio(spec.textSecondary, surface))
                            worstDanger = min(worstDanger, contrastRatio(spec.dangerColor, surface))
                        }
                    }

                    assertTrue(
                        "Primary text contrast ($worstPrimary) must be >= 7.0:1 (paper=$paper, night=$night, palette=$palette)",
                        worstPrimary >= 7.0
                    )
                    assertTrue(
                        "Secondary text contrast ($worstSecondary) must be >= 4.5:1 (paper=$paper, night=$night, palette=$palette)",
                        worstSecondary >= 4.5
                    )
                    assertTrue(
                        "Destructive action contrast ($worstDanger) must be >= 4.5:1 (paper=$paper, night=$night, palette=$palette)",
                        worstDanger >= 4.5
                    )
                }
            }
        }
    }

    @Test
    fun paperJournalMenuTokensTriggerStrictlyZeroGlassProbeHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in palettes) {
                    val spec = AdaptiveMenuTokens.resolve(paper = true, night = night, palette = palette)
                    assertTrue(spec.paper)
                    assertTrue(spec.usesPaperTexture)
                    assertFalse(spec.usesFresnelHighlight)
                    assertEquals(JournalPaper.card(night), spec.containerTopColor)
                    assertEquals(JournalPaper.ink(night), spec.textPrimary)
                    assertEquals(JournalPaper.inkMuted(night), spec.textSecondary)
                }
            }
            assertEquals("Paper Journal menu tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }
}
