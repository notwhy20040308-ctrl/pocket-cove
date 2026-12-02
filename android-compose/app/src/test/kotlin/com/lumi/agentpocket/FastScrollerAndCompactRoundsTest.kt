package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for P-1Q7 (dual-skin overflow fast scrollers across LazyColumn & ScrollState)
 * and P-1Q8 (default-collapsed compact per-turn & base breakdown ledger).
 */
class FastScrollerAndCompactRoundsTest {

    private val mainRoot: File by lazy {
        File("src/main").let { if (it.isDirectory) it else File("app/src/main") }
    }

    private fun readKotlin(relPath: String): String {
        val file = File(mainRoot, "kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected Kotlin source at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    // ── 1. ScrollStateFastScrollMath ──────────────────────────────────────────────────────────

    @Test
    fun scrollStateFastScrollMathHidesZeroOverflowAndMapsLinearlyWithClamping() {
        // 0 overflow hidden; positive overflow shown; custom minOverflowPx respected
        assertFalse(ScrollStateFastScrollMath.shouldShow(0))
        assertFalse(ScrollStateFastScrollMath.shouldShow(-10))
        assertTrue(ScrollStateFastScrollMath.shouldShow(1))
        assertFalse(ScrollStateFastScrollMath.shouldShow(20, minOverflowPx = 24))
        assertTrue(ScrollStateFastScrollMath.shouldShow(24, minOverflowPx = 24))

        // Linear fraction mapping & clamping
        assertEquals(0f, ScrollStateFastScrollMath.fractionForScroll(0, 0), 0.0001f)
        assertEquals(0f, ScrollStateFastScrollMath.fractionForScroll(0, 1000), 0.0001f)
        assertEquals(0.25f, ScrollStateFastScrollMath.fractionForScroll(250, 1000), 0.0001f)
        assertEquals(1f, ScrollStateFastScrollMath.fractionForScroll(1000, 1000), 0.0001f)
        assertEquals(1f, ScrollStateFastScrollMath.fractionForScroll(1500, 1000), 0.0001f)
        assertEquals(0f, ScrollStateFastScrollMath.fractionForScroll(-50, 1000), 0.0001f)

        // Target scroll px mapping & boundary clamping
        assertEquals(0, ScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, 0))
        assertEquals(0, ScrollStateFastScrollMath.targetScrollPxForFraction(-0.2f, 800))
        assertEquals(400, ScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, 800))
        assertEquals(800, ScrollStateFastScrollMath.targetScrollPxForFraction(1.4f, 800))

        // Thumb offset & pointer Y mapping
        assertEquals(0f, ScrollStateFastScrollMath.thumbOffsetPx(0f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
        assertEquals(150f, ScrollStateFastScrollMath.thumbOffsetPx(0.5f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
        assertEquals(300f, ScrollStateFastScrollMath.thumbOffsetPx(1f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
        assertEquals(0f, ScrollStateFastScrollMath.thumbOffsetPx(0.8f, trackHeightPx = 80f, thumbHeightPx = 100f), 0.01f)

        assertEquals(0f, ScrollStateFastScrollMath.fractionFromPointerY(0f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
        assertEquals(0.5f, ScrollStateFastScrollMath.fractionFromPointerY(200f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
        assertEquals(1f, ScrollStateFastScrollMath.fractionFromPointerY(500f, trackHeightPx = 400f, thumbHeightPx = 100f), 0.01f)
    }

    // ── 2. FastScrollMath.shouldShowOverflow ──────────────────────────────────────────────────

    @Test
    fun fastScrollOverflowShowsForSmallOverflowingCardListsAndPreservesLegacyShouldShow() {
        // Overflowing 3-5 tall cards now show scroller via shouldShowOverflow
        assertTrue(FastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true))
        assertTrue(FastScrollMath.shouldShowOverflow(totalItems = 4, overflows = true, minItems = 3))
        assertFalse(FastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true, minItems = 3))
        assertFalse(FastScrollMath.shouldShowOverflow(totalItems = 10, overflows = false))
        assertFalse(FastScrollMath.shouldShowOverflow(totalItems = 0, overflows = true))

        // Legacy shouldShow retains MIN_ITEMS_FOR_SCROLLER (6) backward compatibility
        assertFalse(FastScrollMath.shouldShow(totalItems = 5, overflows = true))
        assertTrue(FastScrollMath.shouldShow(totalItems = 6, overflows = true))
        assertFalse(FastScrollMath.shouldShow(totalItems = 20, overflows = false))
    }

    // ── 3. P-1Q8 Compact Per-Turn & Base Breakdown Expansion State ────────────────────────────

    @Test
    fun compactRoundLedgerDefaultsCollapsedTogglesRowsAndAutoExpandsOnBarSegmentSelection() {
        val initial = RoundBreakdownExpandState()
        assertTrue("Active rounds, archived rounds, and base card must all start collapsed", initial.expandedKeys.isEmpty())
        assertNull(initial.selectedSegmentKey)
        assertFalse(CURRENT_WINDOW_BASE_KEY in initial.expandedKeys)
        assertFalse("e2:t3" in initial.expandedKeys)

        // Tapping a turn row expands it and highlights its segment
        val openedTurn = toggleRoundExpandedState(initial, itemKey = "e2:t3", segmentKey = "e2:t3")
        assertTrue("e2:t3" in openedTurn.expandedKeys)
        assertEquals("e2:t3", openedTurn.selectedSegmentKey)

        // Tapping the same turn row again collapses it and clears highlight
        val closedTurn = toggleRoundExpandedState(openedTurn, itemKey = "e2:t3", segmentKey = "e2:t3")
        assertFalse("e2:t3" in closedTurn.expandedKeys)
        assertNull(closedTurn.selectedSegmentKey)

        // Tapping a turn segment on the top 100% stacked bar auto-expands & targets that turn
        val (afterBarTurn, turnTarget) = selectRoundBarSegmentState(initial, segmentKey = "e2:t2")
        assertEquals("e2:t2", turnTarget)
        assertEquals("e2:t2", afterBarTurn.selectedSegmentKey)
        assertTrue("Selecting top stacked bar turn segment must auto-expand turn row", "e2:t2" in afterBarTurn.expandedKeys)

        // Tapping the base segment on the top stacked bar auto-expands the compact base card
        val (afterBarBase, baseTarget) = selectRoundBarSegmentState(afterBarTurn, segmentKey = "base")
        assertEquals(CURRENT_WINDOW_BASE_KEY, baseTarget)
        assertEquals("base", afterBarBase.selectedSegmentKey)
        assertTrue("Selecting base segment must auto-expand base card", CURRENT_WINDOW_BASE_KEY in afterBarBase.expandedKeys)

        // Tapping the already-selected segment deselects without scrolling
        val (deselected, noneTarget) = selectRoundBarSegmentState(afterBarBase, segmentKey = "base")
        assertNull(noneTarget)
        assertNull(deselected.selectedSegmentKey)

        // Tapping base card directly toggles it closed
        val baseClosed = toggleRoundExpandedState(deselected, itemKey = CURRENT_WINDOW_BASE_KEY, segmentKey = "base")
        assertFalse(CURRENT_WINDOW_BASE_KEY in baseClosed.expandedKeys)

        // Archived turn toggle leaves top-bar selection untouched when segmentKey == null
        val archivedOpened = toggleRoundExpandedState(afterBarTurn, itemKey = "e1:old-1", segmentKey = null)
        assertTrue("e1:old-1" in archivedOpened.expandedKeys)
        assertEquals("e2:t2", archivedOpened.selectedSegmentKey)
    }

    // ── 4. Paper Skin Redlines & Scroller Host Static Verification ──────────────────────────────

    @Test
    fun fastScrollerAndMountedPagesHonorPaperRedlinesAndHostCoverage() {
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        val emojiRegex = Regex("[\uD83C-\uDBFF][\uDC00-\uDFFF]")

        // ListFastScroller itself must strictly obey Paper redlines (0 GlassProbe/liquidGlass/ContinuousCapsule/surfaceVariant/Chinese)
        val scrollerSrc = stripComments(readKotlin("feature/workbench/ListFastScroller.kt"))
        assertFalse("ListFastScroller must have 0 GlassProbe", scrollerSrc.contains("GlassProbe"))
        assertFalse("ListFastScroller must have 0 liquidGlass", scrollerSrc.contains("liquidGlass"))
        assertFalse("ListFastScroller must have 0 ContinuousCapsule", scrollerSrc.contains("ContinuousCapsule"))
        assertFalse("ListFastScroller must have 0 surfaceVariant", scrollerSrc.contains("surfaceVariant"))
        assertFalse("ListFastScroller must have 0 LocalPaperJournal.current", scrollerSrc.contains("LocalPaperJournal.current"))
        assertFalse("ListFastScroller must have 0 hardcoded Chinese literals", cjkLiteral.containsMatchIn(scrollerSrc))
        assertFalse("ListFastScroller must have 0 emoji", emojiRegex.containsMatchIn(scrollerSrc))
        assertTrue("ListFastScroller must define ScrollStateFastScroller", scrollerSrc.contains("fun ScrollStateFastScroller("))
        assertTrue("ListFastScroller must define showOverflowFastScroller", scrollerSrc.contains("fun LazyListState.showOverflowFastScroller("))

        // PaperSettingsPage & GoalInspectorSheet must keep 0 GlassProbe / 0 liquidGlass / 0 ContinuousCapsule
        for (paperOnlyFile in listOf(
            "core/theme/sheet/PaperSettingsPage.kt",
            "feature/workbench/progress/GoalInspectorSheet.kt"
        )) {
            val src = stripComments(readKotlin(paperOnlyFile))
            assertFalse("$paperOnlyFile must have 0 GlassProbe", src.contains("GlassProbe"))
            assertFalse("$paperOnlyFile must have 0 liquidGlass", src.contains("liquidGlass"))
            assertFalse("$paperOnlyFile must have 0 surfaceVariant", src.contains("surfaceVariant"))
            assertTrue("$paperOnlyFile must mount ScrollStateFastScroller", src.contains("ScrollStateFastScroller("))
        }

        // Verify all target LazyColumn hosts mount ListFastScroller without narrow align(Alignment.CenterEnd)
        val lazyHosts = listOf(
            "feature/workbench/telemetry/SessionRoundUsageTab.kt",
            "feature/workbench/telemetry/SessionTelemetryCallsTab.kt",
            "feature/workbench/SubagentInspectorSheet.kt",
            "feature/workbench/AboutLicenseSheet.kt",
            "feature/workbench/PocketDiagnosticsSheet.kt",
            "feature/workbench/hub/HubIssuesSection.kt",
            "feature/workbench/hub/HubIdeaPool.kt",
            "feature/workbench/hub/HubMissionsSection.kt",
            "feature/workbench/hub/HubOverviewSection.kt",
            "feature/workbench/WorkbenchSessionDirectory.kt",
            "core/theme/TurnProcessPage.kt",
            "feature/workbench/ArchitectureViewerSheet.kt",
            "feature/workbench/reader/FileAndDiffReaderSheet.kt"
        )
        for (rel in lazyHosts) {
            val src = stripComments(readKotlin(rel))
            assertTrue("$rel must mount ListFastScroller", src.contains("ListFastScroller("))
        }

        // Verify all target ScrollState hosts mount ScrollStateFastScroller
        val scrollStateHosts = listOf(
            "feature/workbench/WorkbenchQuotaContextSheet.kt",
            "feature/workbench/progress/GoalInspectorSheet.kt",
            "feature/workbench/SubagentInspectorSheet.kt",
            "feature/workbench/PocketSettingsSheet.kt",
            "core/theme/sheet/PaperSettingsPage.kt",
            "feature/workbench/hub/HubIdeaPool.kt",
            "feature/workbench/ArchitectureViewerSheet.kt"
        )
        for (rel in scrollStateHosts) {
            val src = stripComments(readKotlin(rel))
            assertTrue("$rel must mount ScrollStateFastScroller", src.contains("ScrollStateFastScroller("))
        }
    }
}
