package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-203: Unified golden 42% four-pointed starburst Bézier geometry and app-wide adoption audit.
 */
class StarburstGlyphTest {

    private fun readMainSource(relativePath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relativePath")
        assertTrue("Expected source file at ${file.path}", file.exists())
        return file.readText()
    }

    @Test
    fun goldenStarburstConstantsProduceFortyTwoPercentDiagonalWaist() {
        assertEquals(0.43f, STARBURST_SHOULDER_RATIO, 0.0001f)
        assertEquals(0.035f, STARBURST_WING_FULLNESS, 0.0001f)

        val waist = starburstDiagonalWaistRatio()
        assertTrue(
            "45-degree diagonal waist ratio ($waist) must land in the golden 0.40..0.44 interval",
            waist in 0.40f..0.44f
        )
        assertEquals(0.4234f, waist, 0.001f)

        // Verify curve formula distinguishes golden 42% from overly thin 34% and bloated 55% curves
        val skinnyWaist = starburstDiagonalWaistRatio(shoulderRatio = 0.28f, wingFullness = 0.02f)
        val plumpWaist = starburstDiagonalWaistRatio(shoulderRatio = 0.65f, wingFullness = 0.05f)
        assertTrue("Golden waist ($waist) must be fuller than skinny ($skinnyWaist)", waist > skinnyWaist)
        assertTrue("Golden waist ($waist) must be crisper than bloated ($plumpWaist)", waist < plumpWaist)
    }

    @Test
    fun starburstGlyphRemainsStrictlyZeroGlassProbeForPaperSkin() {
        val src = readMainSource("core/designsystem/StarburstGlyph.kt")
        val stripped = src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse(
            "StarburstGlyph.kt must never depend on LiquidGlass / drawBackdrop / GlassProbe",
            glassCall.containsMatchIn(stripped)
        )

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val ratio = starburstDiagonalWaistRatio()
            assertTrue(ratio in 0.40f..0.44f)
            assertEquals(emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun allNineGlobalStarburstSitesAdoptUnifiedSculptedGlyph() {
        val pathSites = listOf(
            "core/designsystem/AdaptiveDropdownMenu.kt" to "fun IdeaSpark(",
            "core/designsystem/PocketBrandIcons.kt" to "private fun DrawScope.drawAiStudioTile(",
            "feature/workbench/directory/WorkbenchHomeHeader.kt" to "internal fun GlassPrismEmblem("
        )
        for ((path, anchor) in pathSites) {
            val after = readMainSource(path).substringAfter(anchor)
            val section = after.substringBefore("\n    @Composable").substringBefore("\n@Composable").substringBefore("\nprivate fun ")
            assertTrue("$path ($anchor) must use addSculptedStarburst", section.contains("addSculptedStarburst("))
            assertFalse("$path ($anchor) must not retain legacy quadraticTo star", section.contains("quadraticTo("))
        }

        val iconSites = listOf(
            "feature/chat/CollapsedCommentaryLabel.kt",
            "feature/workbench/WorkbenchChatChrome.kt",
            "feature/journal/chat/JournalTelemetryRuleBar.kt",
            "feature/chat/StickyThoughtsOverlay.kt",
            "feature/chat/ModelThoughtsCard.kt",
            "ui/HandoffDraftAccessory.kt"
        )
        for (path in iconSites) {
            val src = readMainSource(path)
            assertTrue("$path must render SculptedStarburstIcon", src.contains("SculptedStarburstIcon("))
        }

        // Verify legacy rendered Text("✦") / inline ✦ prefixes are gone from UI composables
        assertFalse(readMainSource("feature/workbench/WorkbenchChatChrome.kt").contains("text = \"✦\""))
        assertFalse(readMainSource("feature/journal/chat/JournalTelemetryRuleBar.kt").contains("Text(\"✦\""))
        assertFalse(readMainSource("feature/chat/StickyThoughtsOverlay.kt").contains("text = \"✦\""))
        assertFalse(readMainSource("ui/HandoffDraftAccessory.kt").contains("✦ 已带入"))
        assertFalse(readMainSource("feature/chat/ModelThoughtsCard.kt").contains("✦ 模型正在思考"))
    }
}
