package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PadSplitWorkspaceContractTest {

    @Test
    fun clampPadSplitRatioEnforcesBoundsAndHandlesNonFiniteInputs() {
        assertEquals(PAD_SPLIT_RATIO_MIN, clampPadSplitRatio(0.1f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MIN, clampPadSplitRatio(-0.5f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MIN, clampPadSplitRatio(0.30f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, clampPadSplitRatio(0.5f), 0.0001f)
        assertEquals(0.62f, clampPadSplitRatio(0.62f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MAX, clampPadSplitRatio(0.70f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MAX, clampPadSplitRatio(0.9f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, clampPadSplitRatio(Float.NaN), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, clampPadSplitRatio(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, clampPadSplitRatio(Float.NEGATIVE_INFINITY), 0.0001f)
    }

    @Test
    fun applyPadSplitDragDeltaHandlesZeroNegativeWidthsAndClampsAtEdges() {
        // Zero, negative, or non-finite container widths safely return clamped ratio
        assertEquals(0.50f, applyPadSplitDragDelta(0.50f, 120f, 0f), 0.0001f)
        assertEquals(0.50f, applyPadSplitDragDelta(0.50f, -120f, -800f), 0.0001f)
        assertEquals(0.50f, applyPadSplitDragDelta(0.50f, 100f, Float.NaN), 0.0001f)
        assertEquals(0.50f, applyPadSplitDragDelta(0.50f, Float.NaN, 1000f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MAX, applyPadSplitDragDelta(0.95f, 10f, 0f), 0.0001f)

        // Smooth positive & negative drag deltas
        assertEquals(0.60f, applyPadSplitDragDelta(0.50f, 100f, 1000f), 0.0001f)
        assertEquals(0.35f, applyPadSplitDragDelta(0.50f, -150f, 1000f), 0.0001f)

        // Clamping at upper and lower bounds
        assertEquals(PAD_SPLIT_RATIO_MAX, applyPadSplitDragDelta(0.50f, 500f, 1000f), 0.0001f)
        assertEquals(PAD_SPLIT_RATIO_MIN, applyPadSplitDragDelta(0.50f, -500f, 1000f), 0.0001f)

        // Percentage badge formatting reflects clamped ratio
        assertEquals("55%", formatPadSplitPercent(0.55f))
        assertEquals("30%", formatPadSplitPercent(0.10f))
        assertEquals("70%", formatPadSplitPercent(0.95f))
        assertEquals("50%", formatPadSplitPercent(Float.NaN))
    }

    @Test
    fun padSecondaryPaneModeTransitionsAndDoubleTapResetWorkCleanly() {
        val initial = PadSplitPaneState()
        assertFalse(initial.isSplitActive)
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, initial.splitRatio, 0.0001f)
        assertEquals(PadSecondaryPaneMode.CHAT, initial.secondaryMode)
        assertNull(initial.splitCodeRequest)
        assertEquals(PadPaneSlot.PRIMARY, initial.focusedPane)

        val diffReq = ReaderSheetRequest.ToolChildDiff(
            sessionId = "codex:split-test",
            activityId = "act-1",
            childId = "child-1",
            fileName = "ui/shell/pad/PadSplitWorkspace.kt",
            op = "edit",
            added = 42,
            removed = 5,
        )
        val dockedDiff = initial.openCodeInRightSplit(diffReq)
        assertTrue(dockedDiff.isSplitActive)
        assertEquals(PadSecondaryPaneMode.CODE_READER, dockedDiff.secondaryMode)
        assertEquals(diffReq, dockedDiff.splitCodeRequest)
        assertEquals(PadPaneSlot.SECONDARY, dockedDiff.focusedPane)

        // Dragging shifts ratio; double-tap reset snaps back to 0.50f
        val resized = dockedDiff.applyDragDelta(dragDeltaPx = 180f, containerWidthPx = 1200f)
        assertEquals(0.65f, resized.splitRatio, 0.0001f)
        val reset = resized.resetRatio()
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, reset.splitRatio, 0.0001f)
        assertEquals(PadSecondaryPaneMode.CODE_READER, reset.secondaryMode)

        // Opening a Markdown doc replaces the docked code request while keeping CODE_READER active
        val mdReq = ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = "codex:split-test",
            messageId = "msg-2",
            refIndex = 0,
            fileName = "docs/architecture.md",
            fallbackPath = "docs/architecture.md",
        )
        val dockedMd = reset.openCodeInRightSplit(mdReq)
        assertTrue(dockedMd.isSplitActive)
        assertEquals(PadSecondaryPaneMode.CODE_READER, dockedMd.secondaryMode)
        assertEquals(mdReq, dockedMd.splitCodeRequest)

        // Clearing request leaves clean empty CODE_READER fallback state
        val cleared = dockedMd.clearSplitCodeRequest()
        assertTrue(cleared.isSplitActive)
        assertEquals(PadSecondaryPaneMode.CODE_READER, cleared.secondaryMode)
        assertNull(cleared.splitCodeRequest)

        // Switching secondary mode back to CHAT keeps split active and focuses secondary pane
        val backToChat = cleared.switchSecondaryMode(PadSecondaryPaneMode.CHAT)
        assertTrue(backToChat.isSplitActive)
        assertEquals(PadSecondaryPaneMode.CHAT, backToChat.secondaryMode)
        assertEquals(PadPaneSlot.SECONDARY, backToChat.focusedPane)
    }

    @Test
    fun padSplitRatioPrefsHandlesNullContextSafely() {
        assertEquals(PAD_SPLIT_RATIO_DEFAULT, PadSplitRatioPrefs.load(null), 0.0001f)
        PadSplitRatioPrefs.save(null, 0.62f)
    }
}
