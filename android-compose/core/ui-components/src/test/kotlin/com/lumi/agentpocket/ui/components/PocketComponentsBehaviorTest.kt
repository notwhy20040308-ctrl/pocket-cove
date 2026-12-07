package com.lumi.agentpocket.ui.components

import com.lumi.agentpocket.ui.components.code.PocketCodeDiffMath
import com.lumi.agentpocket.ui.components.code.PocketDiffLineKind
import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailLayoutMode
import com.lumi.agentpocket.ui.components.layout.resolvePocketMasterDetailMode
import com.lumi.agentpocket.ui.components.navigation.PocketTabItem
import com.lumi.agentpocket.ui.components.navigation.formatPocketTabBadgeCount
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollMath
import com.lumi.agentpocket.ui.components.scroll.PocketScrollStateFastScrollMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketComponentsBehaviorTest {

    @Test
    fun fastScrollMathVisibilityThresholdsAndOverflowRules() {
        assertEquals(6, PocketFastScrollMath.MIN_ITEMS_FOR_SCROLLER)
        assertEquals(2, PocketFastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER)

        assertFalse(PocketFastScrollMath.shouldShow(totalItems = 5, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShow(totalItems = 6, overflows = false))
        assertTrue(PocketFastScrollMath.shouldShow(totalItems = 6, overflows = true))

        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 1, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = false))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true, minItems = 3))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 3, overflows = true, minItems = 3))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 1, overflows = true, minItems = 0))
    }

    @Test
    fun fastScrollMathFractionRowMappingAndThumbOffset() {
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 0, visibleCount = 4, totalItems = 1), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 0, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(0.5f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 3, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(1f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 6, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(1f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 12, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = -2, visibleCount = 0, totalItems = 10), 1e-5f)

        assertEquals(0, PocketFastScrollMath.targetRowIndexForFraction(0.8f, totalItems = 1))
        assertEquals(0, PocketFastScrollMath.targetRowIndexForFraction(-0.5f, totalItems = 11))
        assertEquals(5, PocketFastScrollMath.targetRowIndexForFraction(0.5f, totalItems = 11))
        assertEquals(10, PocketFastScrollMath.targetRowIndexForFraction(1.4f, totalItems = 11))

        assertEquals(0, PocketFastScrollMath.lazyListIndexForRow(-3, hasHeaderRow = false))
        assertEquals(1, PocketFastScrollMath.lazyListIndexForRow(-3, hasHeaderRow = true))
        assertEquals(4, PocketFastScrollMath.lazyListIndexForRow(4, hasHeaderRow = false))
        assertEquals(5, PocketFastScrollMath.lazyListIndexForRow(4, hasHeaderRow = true))

        assertEquals(0f, PocketFastScrollMath.thumbOffsetPx(0f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(125f, PocketFastScrollMath.thumbOffsetPx(0.5f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(250f, PocketFastScrollMath.thumbOffsetPx(1f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(250f, PocketFastScrollMath.thumbOffsetPx(1.5f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.thumbOffsetPx(0.5f, trackHeightPx = 40f, thumbHeightPx = 50f), 1e-5f)
    }

    @Test
    fun scrollStateFastScrollMathHandlesOverflowScrollPxAndPointerMapping() {
        assertFalse(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 0))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 1))
        assertFalse(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 39, minOverflowPx = 40))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 40, minOverflowPx = 40))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 1, minOverflowPx = 0))

        assertEquals(0f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 50, maxValuePx = 0), 1e-5f)
        assertEquals(0f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = -10, maxValuePx = 200), 1e-5f)
        assertEquals(0.25f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 50, maxValuePx = 200), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 250, maxValuePx = 200), 1e-5f)

        assertEquals(0, PocketScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, maxValuePx = 0))
        assertEquals(0, PocketScrollStateFastScrollMath.targetScrollPxForFraction(-0.2f, maxValuePx = 200))
        assertEquals(100, PocketScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, maxValuePx = 200))
        assertEquals(200, PocketScrollStateFastScrollMath.targetScrollPxForFraction(1.2f, maxValuePx = 200))

        assertEquals(
            PocketFastScrollMath.thumbOffsetPx(0.4f, trackHeightPx = 400f, thumbHeightPx = 50f),
            PocketScrollStateFastScrollMath.thumbOffsetPx(0.4f, trackHeightPx = 400f, thumbHeightPx = 50f),
            1e-5f,
        )

        assertEquals(0f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 0f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 25f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0.5f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 125f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 225f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 300f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
    }

    @Test
    fun masterDetailModeResolutionRespectsWidthBreakpoints() {
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(659f))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(659.9f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(660f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(840f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(940f))

        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(700f, minTwoPaneWidthDp = 720f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(720f, minTwoPaneWidthDp = 720f))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(Float.NaN))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun tabItemDataSemanticsAndBadgeFormatting() {
        val defaultTab = PocketTabItem(key = "all", label = "All")
        assertEquals("all", defaultTab.key)
        assertEquals("All", defaultTab.label)
        assertEquals(0, defaultTab.badgeCount)

        val activeTab = defaultTab.copy(badgeCount = 7)
        assertNotEquals(defaultTab, activeTab)
        assertEquals(7, activeTab.badgeCount)

        assertNull(formatPocketTabBadgeCount(-3))
        assertNull(formatPocketTabBadgeCount(0))
        assertEquals("1", formatPocketTabBadgeCount(1))
        assertEquals("99", formatPocketTabBadgeCount(99))
        assertEquals("99+", formatPocketTabBadgeCount(100))
    }

    @Test
    fun codeDiffMathFormatsLineNumbersClampsTreeIndentAndResolvesDiffPrefixes() {
        assertEquals("    ", PocketCodeDiffMath.formatLineNumber(null))
        assertEquals("    ", PocketCodeDiffMath.formatLineNumber(-1))
        assertEquals("   0", PocketCodeDiffMath.formatLineNumber(0))
        assertEquals("   7", PocketCodeDiffMath.formatLineNumber(7))
        assertEquals("  42", PocketCodeDiffMath.formatLineNumber(42))
        assertEquals("1234", PocketCodeDiffMath.formatLineNumber(1234))
        assertEquals("12345", PocketCodeDiffMath.formatLineNumber(12345))
        assertEquals("  ", PocketCodeDiffMath.formatLineNumber(null, width = 2))
        assertEquals(" 9", PocketCodeDiffMath.formatLineNumber(9, width = 2))
        assertEquals(" ", PocketCodeDiffMath.formatLineNumber(null, width = 0))

        assertEquals(0f, PocketCodeDiffMath.treeIndentDp(-3), 1e-5f)
        assertEquals(0f, PocketCodeDiffMath.treeIndentDp(0), 1e-5f)
        assertEquals(PocketCodeDiffMath.TREE_INDENT_STEP_DP, PocketCodeDiffMath.treeIndentDp(1), 1e-5f)
        assertEquals(PocketCodeDiffMath.TREE_INDENT_STEP_DP * 4f, PocketCodeDiffMath.treeIndentDp(4), 1e-5f)
        assertEquals(PocketCodeDiffMath.TREE_INDENT_STEP_DP * 8f, PocketCodeDiffMath.treeIndentDp(8), 1e-5f)
        assertEquals(PocketCodeDiffMath.treeIndentDp(8), PocketCodeDiffMath.treeIndentDp(15), 1e-5f)

        assertEquals("+", PocketCodeDiffMath.prefixFor(PocketDiffLineKind.ADDED))
        assertEquals("-", PocketCodeDiffMath.prefixFor(PocketDiffLineKind.REMOVED))
        assertEquals(" ", PocketCodeDiffMath.prefixFor(PocketDiffLineKind.CONTEXT))
        assertEquals("@@", PocketCodeDiffMath.prefixFor(PocketDiffLineKind.HUNK))
        assertEquals("", PocketCodeDiffMath.prefixFor(PocketDiffLineKind.META))
    }
}
