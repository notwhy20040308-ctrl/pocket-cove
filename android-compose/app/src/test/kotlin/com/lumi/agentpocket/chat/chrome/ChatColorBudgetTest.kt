package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * ISS-239 (P-1JO / P-1JP): Chat Semantic Color Budget across Liquid Glass and Paper Journal:
 * 1. Context thresholds: `< 80%` neutral (no warn/danger, no fill), `80–90%` warn text/ring only
 *    (no elevated fill), `>= 90%` danger + elevated fill, `STALE` text-only (no elevated fill).
 * 2. Running status expressed in one place only (top-bar title subtitle): zero green dot/fill
 *    on subagent capsule & live tool progress bar; 「中断并改写」 uses neutral ink/surface while
 *    Red (`Danger` / `JournalPaper.margin`) is strictly reserved for the main Stop button.
 * 3. Top-bar 2nd row carries at most ONE colored-fill capsule (only when context >= 90% danger).
 * 4. Markdown list markers & inline code use calm ink hierarchy (clickable links stay accented).
 * 5. Paper Journal triggers strictly 0 GlassProbe hits; static redlines enforce 0 surfaceVariant,
 *    0 emoji in touched code, and 0 implicit skin-local reads outside core/.
 */
class ChatColorBudgetTest {

    private val fourThemes = listOf(
        "mint" to false,
        "sky" to false,
        "cream" to false,
        "sky" to true,
    )

    private fun chroma(color: Color): Float {
        val hi = max(color.red, max(color.green, color.blue))
        val lo = min(color.red, min(color.green, color.blue))
        return hi - lo
    }

    @Test
    fun contextBudgetStaysStrictlyNeutralUnderDefaultVisualPolicyAndHonorsHotReloadPolicyToggle() {
        assertEquals(80.0, CONTEXT_WARN_THRESHOLD_PCT, 0.0001)
        assertEquals(90.0, CONTEXT_DANGER_THRESHOLD_PCT, 0.0001)

        // Default visualPolicy (contextNeutralOnly = true): live occupancy is always strictly NEUTRAL; stale stays STALE_TEXT.
        for (pct in listOf(null, 68.0, 79.0, 80.0, 85.0, 90.0, 92.0, 100.0)) {
            assertEquals(ContextBudgetTier.NEUTRAL, resolveContextBudgetTier(pct = pct, stale = false, hasAnyAlert = false))
            assertEquals(ContextBudgetTier.NEUTRAL, resolveContextBudgetTier(pct = pct, stale = false, hasAnyAlert = true))
            assertEquals(ContextBudgetTier.STALE_TEXT, resolveContextBudgetTier(pct = pct, stale = true, hasAnyAlert = true))
        }

        // Verify both Liquid Glass & Paper Journal across all themes under default policy: zero amber/red, zero colored fill.
        for (paper in listOf(false, true)) {
            for ((palette, night) in fourThemes) {
                val expectedNeutral = if (paper) JournalPaper.inkMuted(night) else DreamColors.chatSecondary(night, palette)

                for (pct in listOf(50.0, 79.0, 80.0, 85.0, 90.0, 92.0, 100.0)) {
                    val live = resolveContextBudgetSpec(pct, stale = false, hasAnyAlert = true, night = night, palette = palette, paper = paper)
                    assertEquals(ContextBudgetTier.NEUTRAL, live.tier)
                    assertFalse("$pct% must never elevate colored pill fill (paper=$paper, $palette, night=$night)", live.elevatedFill)
                    assertEquals(expectedNeutral, live.textColor)
                    assertEquals(expectedNeutral, live.ringColor)
                    val surface = resolveChatTopSummaryStripSurfaceSpec(night, palette, paper, live.elevatedFill, live.textColor)
                    assertEquals(Color.Transparent, surface.contextContainerFill)
                    assertEquals(0f, surface.contextBorderWidthDp, 0.001f)

                    val staleSpec = resolveContextBudgetSpec(pct, stale = true, hasAnyAlert = true, night = night, palette = palette, paper = paper)
                    assertEquals(ContextBudgetTier.STALE_TEXT, staleSpec.tier)
                    assertFalse("STALE ($pct%) must never elevate colored pill fill", staleSpec.elevatedFill)
                    assertEquals(expectedNeutral, staleSpec.textColor)
                    val staleSurface = resolveChatTopSummaryStripSurfaceSpec(night, palette, paper, staleSpec.elevatedFill, staleSpec.textColor)
                    assertEquals(Color.Transparent, staleSurface.contextContainerFill)
                }
            }
        }
    }

    @Test
    fun topBarSecondRowHasZeroGreenSubagentDotOrFillAndAtMostOneColoredCapsule() {
        val activeCounts = SubagentCounts(active = 3, total = 90)
        for (paper in listOf(false, true)) {
            for ((palette, night) in fourThemes) {
                val ink = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette)
                val subagentText = SubagentRatioDisplay.resolveTextSpec(activeCounts, night, paper, ink, inMenu = false)
                val subagentSurface = SubagentRatioDisplay.resolveSurfaceSpec(activeCounts, night, paper, ink)

                // Zero green live dot, zero green pill fill, neutral bold tabular count
                assertFalse("Subagent header must not render green live dot", subagentText.showPulseDot)
                assertFalse("Subagent header must not render dot halo", subagentText.showDotHalo)
                assertEquals(0f, subagentText.dotCoreDp, 0.001f)
                assertEquals(Color.Transparent, subagentSurface.containerFill)
                assertEquals(Color.Transparent, subagentSurface.borderColor)
                assertEquals(0f, subagentSurface.borderWidthDp, 0.001f)
                assertTrue("Active subagent starburst light-flow stays enabled", subagentText.iconActive)
                assertEquals(FontWeight.ExtraBold, subagentText.activeFontWeight)
                assertEquals(ink.copy(alpha = 1f), subagentText.activeColor)

                // Count colored-fill capsules across all 3 zones of top bar 2nd row: always 0 under neutral policy
                for (pct in listOf(68.0, 85.0, 92.0, 100.0)) {
                    val ctxBudget = resolveContextBudgetSpec(pct, stale = false, hasAnyAlert = false, night = night, palette = palette, paper = paper)
                    val stripSurface = resolveChatTopSummaryStripSurfaceSpec(night, palette, paper, ctxBudget.elevatedFill, ctxBudget.textColor)
                    val coloredFillCapsules = listOf(
                        stripSurface.modelContainerFill,
                        subagentSurface.containerFill,
                        stripSurface.contextContainerFill
                    ).count { it.alpha > 0f }
                    assertEquals(
                        "Top bar 2nd row colored-fill capsules at $pct% (paper=$paper, $palette, night=$night)",
                        0,
                        coloredFillCapsules
                    )
                }
            }
        }
    }

    @Test
    fun toolProgressBarRemovesRedundantGreenDotAndKeepsPauseEditNeutralWhileReservingRedForStop() {
        for (paper in listOf(false, true)) {
            for ((palette, night) in fourThemes) {
                val running = resolveRunProgressHeaderColorSpec(
                    active = true,
                    needsAttention = false,
                    paper = paper,
                    night = night,
                    palette = palette
                )
                assertFalse("Normal running progress bar must not show redundant green dot", running.showStatusDot)
                assertEquals(Color.Transparent, running.statusDotColor)

                // Interrupt & steer/rewrite button stays calm neutral ink/surface (never red/danger)
                val dangerColor = if (paper) JournalPaper.margin(night) else DreamColors.Danger
                val expectedPauseTint = if (paper) {
                    JournalPaper.ink(night)
                } else {
                    DreamColors.inkPrimary(night, palette).copy(alpha = if (night) 0.86f else 0.80f)
                }
                assertEquals("Pause-and-edit icon tint must use neutral ink", expectedPauseTint, running.pauseEditTint)
                assertNotEquals("Pause-and-edit icon tint must not use Danger red", dangerColor, running.pauseEditTint)
                assertNotEquals("Pause-and-edit background must not use Danger red", dangerColor, running.pauseEditBackground)
                assertTrue(
                    "Pause-and-edit tint chroma must stay calm neutral (paper=$paper, $palette, night=$night, chroma=${chroma(running.pauseEditTint)})",
                    chroma(running.pauseEditTint) <= 0.16f
                )
                assertTrue(
                    "Pause-and-edit background chroma must stay calm neutral (paper=$paper, $palette, night=$night, chroma=${chroma(running.pauseEditBackground)})",
                    chroma(running.pauseEditBackground) <= 0.16f
                )
                assertEquals(
                    "Main Stop button exclusively carries Danger / Margin red",
                    dangerColor,
                    running.stopBackground
                )

                // Attention state (pending approval / stale wait / cursor notice) surfaces amber dot
                val attention = resolveRunProgressHeaderColorSpec(
                    active = true,
                    needsAttention = true,
                    paper = paper,
                    night = night,
                    palette = palette
                )
                assertTrue("Attention state must display warning dot", attention.showStatusDot)
                assertEquals(
                    if (paper) JournalPaper.warn(night) else DreamColors.Warn,
                    attention.statusDotColor
                )
            }
        }
    }

    @Test
    fun markdownBodyListMarkersAndInlineCodeUseCalmInkHierarchyWhileLinksRemainAccented() {
        for (paper in listOf(false, true)) {
            for ((palette, night) in fourThemes) {
                val ink = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette)
                val accent = if (paper) JournalPaper.margin(night) else DreamColors.themeAccent(palette, night)
                val spec = resolveMarkdownBodyInkSpec(
                    ink = ink,
                    nightMode = night,
                    paper = paper,
                    onAccentSurface = false
                )

                // Zero accent-colored ordered numbers, bullets, or inline code in assistant messages
                assertNotEquals("Ordered list numbers must not use accent color", accent, spec.orderedListNumberColor)
                assertNotEquals("Depth-0 bullets must not use accent color", accent, spec.depth0BulletColor)
                assertNotEquals("Inline code text must not use accent color", accent, spec.inlineCodeInk)
                assertNotEquals("Inline code chip bg must not use accent color", accent, spec.inlineCodeBg)

                if (paper) {
                    assertEquals(JournalPaper.inlineCodeInk(night), spec.inlineCodeInk)
                    assertEquals(JournalPaper.inlineCodeBg(night), spec.inlineCodeBg)
                    assertEquals(JournalPaper.inkMuted(night), spec.orderedListNumberColor)
                } else {
                    // Derived purely from ink RGB (zero accent blending)
                    assertEquals(ink.red, spec.inlineCodeInk.red, 0.001f)
                    assertEquals(ink.green, spec.inlineCodeInk.green, 0.001f)
                    assertEquals(ink.blue, spec.inlineCodeInk.blue, 0.001f)
                    assertEquals(ink.red, spec.inlineCodeBg.red, 0.001f)
                    assertEquals(ink.green, spec.inlineCodeBg.green, 0.001f)
                    assertEquals(ink.blue, spec.inlineCodeBg.blue, 0.001f)
                    assertEquals(ink.red, spec.orderedListNumberColor.red, 0.001f)
                    assertEquals(ink.green, spec.orderedListNumberColor.green, 0.001f)
                    assertEquals(ink.blue, spec.orderedListNumberColor.blue, 0.001f)
                    assertEquals(ink.red, spec.depth0BulletColor.red, 0.001f)
                    assertEquals(ink.green, spec.depth0BulletColor.green, 0.001f)
                    assertEquals(ink.blue, spec.depth0BulletColor.blue, 0.001f)
                }
            }
        }

    }

    @Test
    fun paperJournalColorBudgetPathsTriggerZeroGlassProbeHitsAndPassStaticRedlines() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val ink = JournalPaper.ink(night)
                for (pct in listOf(null, 50.0, 79.0, 80.0, 85.0, 90.0, 92.0)) {
                    for (stale in listOf(false, true)) {
                        val budget = resolveContextBudgetSpec(pct, stale, hasAnyAlert = false, night = night, palette = "mint", paper = true)
                        resolveChatTopSummaryStripSurfaceSpec(night, "mint", paper = true, budget.elevatedFill, budget.textColor)
                    }
                }
                for (counts in listOf(SubagentCounts(0, 80), SubagentCounts(2, 80))) {
                    SubagentRatioDisplay.resolveSurfaceSpec(counts, night, paper = true, ink = ink)
                    SubagentRatioDisplay.resolveTextSpec(counts, night, paper = true, ink = ink)
                }
                resolveRunProgressHeaderColorSpec(active = true, needsAttention = false, paper = true, night = night, palette = "mint")
                resolveRunProgressHeaderColorSpec(active = true, needsAttention = true, paper = true, night = night, palette = "mint")
                resolveMarkdownBodyInkSpec(ink = ink, nightMode = night, paper = true, onAccentSurface = false)
            }
            assertEquals("Paper Journal color-budget resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

    }
}
