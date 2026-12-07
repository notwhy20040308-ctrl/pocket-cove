package com.lumi.agentpocket

import androidx.compose.foundation.lazy.LazyListState
import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailLayoutMode
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollHitWidth
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollMath
import com.lumi.agentpocket.ui.components.scroll.PocketScrollStateFastScrollMath
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnProcessMasterDetailTest {

    @Test
    fun masterDetailBreakpointSwitchesAt660DpAndFallsBackWhenEmpty() {
        assertEquals(660f, TURN_PROCESS_TWO_PANE_MIN_WIDTH_DP, 0.001f)
        assertEquals(0.43f, TURN_PROCESS_MASTER_WEIGHT, 0.001f)
        assertEquals(14f, TURN_PROCESS_PANE_SPACING_DP, 0.001f)

        assertEquals(
            PocketMasterDetailLayoutMode.SINGLE_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = 659f, hasSteps = true),
        )
        assertEquals(
            PocketMasterDetailLayoutMode.SINGLE_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = 659.9f, hasSteps = true),
        )
        assertEquals(
            PocketMasterDetailLayoutMode.TWO_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = 660f, hasSteps = true),
        )
        assertEquals(
            PocketMasterDetailLayoutMode.TWO_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = 940f, hasSteps = true),
        )
        assertEquals(
            PocketMasterDetailLayoutMode.SINGLE_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = 940f, hasSteps = false),
        )
        assertEquals(
            PocketMasterDetailLayoutMode.SINGLE_PANE,
            resolveTurnProcessLayoutMode(availableWidthDp = Float.NaN, hasSteps = true),
        )
    }

    @Test
    fun fastScrollMathAdaptersDelegateIdenticallyToCoreUiComponents() {
        assertEquals(PocketFastScrollHitWidth, FastScrollHitWidth)
        assertEquals(PocketFastScrollMath.MIN_ITEMS_FOR_SCROLLER, FastScrollMath.MIN_ITEMS_FOR_SCROLLER)
        assertEquals(PocketFastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER, FastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER)

        for (total in listOf(0, 1, 2, 5, 6, 12, 40)) {
            for (overflows in listOf(false, true)) {
                assertEquals(
                    PocketFastScrollMath.shouldShow(total, overflows),
                    FastScrollMath.shouldShow(total, overflows),
                )
                assertEquals(
                    PocketFastScrollMath.shouldShowOverflow(total, overflows, minItems = 3),
                    FastScrollMath.shouldShowOverflow(total, overflows, minItems = 3),
                )
            }
        }

        for (first in listOf(-1, 0, 2, 6, 14, 25)) {
            assertEquals(
                PocketFastScrollMath.fractionForScroll(first, visibleCount = 5, totalItems = 20),
                FastScrollMath.fractionForScroll(first, visibleCount = 5, totalItems = 20),
                1e-6f,
            )
        }

        for (fraction in listOf(-0.2f, 0f, 0.25f, 0.5f, 0.87f, 1f, 1.3f)) {
            assertEquals(
                PocketFastScrollMath.targetRowIndexForFraction(fraction, totalItems = 17),
                FastScrollMath.targetRowIndexForFraction(fraction, totalItems = 17),
            )
            assertEquals(
                PocketFastScrollMath.thumbOffsetPx(fraction, trackHeightPx = 360f, thumbHeightPx = 52f),
                FastScrollMath.thumbOffsetPx(fraction, trackHeightPx = 360f, thumbHeightPx = 52f),
                1e-5f,
            )
            assertEquals(
                PocketScrollStateFastScrollMath.targetScrollPxForFraction(fraction, maxValuePx = 1200),
                ScrollStateFastScrollMath.targetScrollPxForFraction(fraction, maxValuePx = 1200),
            )
            assertEquals(
                PocketScrollStateFastScrollMath.thumbOffsetPx(fraction, trackHeightPx = 360f, thumbHeightPx = 52f),
                ScrollStateFastScrollMath.thumbOffsetPx(fraction, trackHeightPx = 360f, thumbHeightPx = 52f),
                1e-5f,
            )
        }

        for (row in listOf(-2, 0, 4, 15)) {
            assertEquals(
                PocketFastScrollMath.lazyListIndexForRow(row, hasHeaderRow = false),
                FastScrollMath.lazyListIndexForRow(row, hasHeaderRow = false),
            )
            assertEquals(
                PocketFastScrollMath.lazyListIndexForRow(row, hasHeaderRow = true),
                FastScrollMath.lazyListIndexForRow(row, hasHeaderRow = true),
            )
        }

        assertEquals(
            PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 0),
            ScrollStateFastScrollMath.shouldShow(maxValuePx = 0),
        )
        assertEquals(
            PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 120, minOverflowPx = 40),
            ScrollStateFastScrollMath.shouldShow(maxValuePx = 120, minOverflowPx = 40),
        )
        assertEquals(
            PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 300, maxValuePx = 1200),
            ScrollStateFastScrollMath.fractionForScroll(valuePx = 300, maxValuePx = 1200),
            1e-6f,
        )
        assertEquals(
            PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 180f, trackHeightPx = 360f, thumbHeightPx = 52f),
            ScrollStateFastScrollMath.fractionFromPointerY(yPx = 180f, trackHeightPx = 360f, thumbHeightPx = 52f),
            1e-6f,
        )

        val preview = FastScrollPreview(position = "#4", title = "Run tests", detail = "0.8s")
        assertEquals(
            UiFastScrollPreview(position = "#4", title = "Run tests", detail = "0.8s"),
            preview.toUiFastScrollPreview(),
        )
    }

    @Test
    fun selectedStepAndScrollPositionSurviveDiffOpenAndReturn() {
        val activities = (1..8).map { idx ->
            LiveToolActivity(
                id = "step-$idx",
                name = "tool-$idx",
                state = "returned",
                summary = "Summary $idx",
                detailSummary = "Detail target $idx.kt",
                exitCode = 0,
                detailAvailable = true,
            )
        }
        val steps = buildChronologicalSteps(activities)

        // Default selection falls back to first step when unset or stale.
        assertEquals("step-1", resolveTurnProcessSelectedStepId(steps, persistedStepId = null))
        assertEquals("step-1", resolveTurnProcessSelectedStepId(steps, persistedStepId = "removed-step"))
        assertNull(resolveTurnProcessSelectedStep(emptyList(), persistedStepId = "step-4"))

        val reading = TurnProcessReading(LazyListState(firstVisibleItemIndex = 4, firstVisibleItemScrollOffset = 88))
        reading.selectStep("step-5")
        assertEquals("step-5", resolveTurnProcessSelectedStep(steps, reading.selectedStepId)?.activity?.id)

        val diffChild = ToolActivityChild(
            id = "child-diff-1",
            kind = ToolActivityChildKind.File,
            target = "TurnProcessPage.kt",
            fileOp = ToolActivityChildFileOp.Update,
            added = 24,
            removed = 11,
            statusKind = ToolActivityChildStatusKind.FileDiffCounts,
            failed = false,
            hasDiff = true,
        )
        reading.openToolChildDiff(sessionId = "codex:pad-test", activityId = "step-5", child = diffChild)
        val opened = reading.reader as? ReaderSheetRequest.ToolChildDiff
        assertNotNull(opened)
        assertEquals("step-5", opened?.activityId)
        assertEquals("TurnProcessPage.kt", opened?.fileName)
        assertEquals("update", opened?.op)

        // Returning from Diff keeps exact selected step and scroll position intact.
        reading.dismissReader()
        assertNull(reading.reader)
        assertEquals("step-5", reading.selectedStepId)
        assertEquals(5, resolveTurnProcessSelectedStep(steps, reading.selectedStepId)?.stepNumber)
        assertEquals(4, reading.list.firstVisibleItemIndex)
        assertEquals(88, reading.list.firstVisibleItemScrollOffset)

        // Appending new streamed steps still preserves step-5 selection.
        val expandedSteps = buildChronologicalSteps(
            activities + LiveToolActivity(id = "step-9", name = "tool-9", state = "running"),
        )
        assertEquals("step-5", resolveTurnProcessSelectedStep(expandedSteps, reading.selectedStepId)?.activity?.id)
        assertTrue(expandedSteps.size == 9)
    }

    @Test
    fun fastScrollPreviewFormatsStepNumbersAndFallbackTitles() {
        val steps = buildChronologicalSteps(
            listOf(
                LiveToolActivity(id = "a1", name = "read", state = "returned", summary = "Read file", detailSummary = "Read TurnProcessPage.kt"),
                LiveToolActivity(id = "a2", name = "grep", state = "returned", summary = "", detailSummary = ""),
            ),
        )
        val stepOffset = 1 // chronological_header at index 0
        val totalRows = 3

        val headerPreview = buildTurnProcessFastScrollPreview(
            index = 0,
            totalRows = totalRows,
            entries = emptyList(),
            indexedSteps = steps,
            stepOffset = stepOffset,
            processTitle = "Turn Process",
            preferDetailSummary = true,
        )
        assertEquals("1 / 3", headerPreview.position)
        assertEquals("Turn Process", headerPreview.title)

        val twoPaneStepPreview = buildTurnProcessFastScrollPreview(
            index = 1,
            totalRows = totalRows,
            entries = emptyList(),
            indexedSteps = steps,
            stepOffset = stepOffset,
            processTitle = "Turn Process",
            preferDetailSummary = true,
        )
        assertEquals("#1", twoPaneStepPreview.position)
        assertEquals("Read TurnProcessPage.kt", twoPaneStepPreview.title)

        val singlePaneStepPreview = buildTurnProcessFastScrollPreview(
            index = 1,
            totalRows = totalRows,
            entries = emptyList(),
            indexedSteps = steps,
            stepOffset = stepOffset,
            processTitle = "Turn Process",
            preferDetailSummary = false,
        )
        assertEquals("#1", singlePaneStepPreview.position)
        assertEquals("Read file", singlePaneStepPreview.title)

        val fallbackNamePreview = buildTurnProcessFastScrollPreview(
            index = 2,
            totalRows = totalRows,
            entries = emptyList(),
            indexedSteps = steps,
            stepOffset = stepOffset,
            processTitle = "Turn Process",
            preferDetailSummary = true,
        )
        assertEquals("#2", fallbackNamePreview.position)
        assertEquals("grep", fallbackNamePreview.title)
    }
}
