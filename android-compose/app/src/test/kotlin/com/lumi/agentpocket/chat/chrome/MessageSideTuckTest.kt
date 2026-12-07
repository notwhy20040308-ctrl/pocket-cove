package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MessageSideTuckTest {
    private val open = ChromeTuckSide.NONE
    private val left = ChromeTuckSide.LEFT
    private val right = ChromeTuckSide.RIGHT

    private fun target(dx: Int, dy: Int = 0, vx: Int = 0, vy: Int = 0, side: ChromeTuckSide = open) =
        messageTuckTarget(side, dx.toFloat(), dy.toFloat(), vx.toFloat(), vy.toFloat(),
            if (side == open) 64f else 30f, 720f)

    @Test fun wideWindowLeavesAnInwardGripClearOfSystemBack() {
        assertTrue(canStartTabPull(240f, 1920f, 290f, 48f, 16f))
        assertFalse(canStartTabPull(144f, 1920f, 290f, 48f, 16f))
        assertFalse(canStartTabPull(150f, 1920f, 290f, 140f, 16f))
        assertFalse(canStartTabPull(110f, 720f, 290f, 48f, 16f))
        assertTrue(canStartTabPull(116f, 720f, 290f, 48f, 16f))
    }

    @Test fun centerBandUsesInclusiveWindowCoordinates() {
        assertFalse(isInCenterTuckZone(159f, 1000f))
        assertTrue(isInCenterTuckZone(160f, 1000f))
        assertTrue(isInCenterTuckZone(840f, 1000f))
        assertFalse(isInCenterTuckZone(841f, 1000f))
    }

    @Test fun onlyClearHorizontalDistanceOrMatchingHorizontalFlingCommits() {
        assertEquals(open, target(63))
        assertEquals(left, target(-64))
        assertEquals(right, target(64))
        assertEquals(open, target(90, 50, 2400))
        assertEquals(open, target(10, 110, 2400))
        assertEquals(open, target(27, 2, 720, 401))
        assertEquals(open, target(-27, 2, 900))
        assertEquals(right, target(27, 2, 720, 130))
    }

    @Test fun onlyAnInwardPullRestoresEachTab() {
        assertEquals(left, target(-150, side = left))
        assertEquals(right, target(150, side = right))
        assertEquals(left, target(29, side = left))
        assertEquals(open, target(30, side = left))
        assertEquals(open, target(-30, side = right))
    }

    @Test fun eachSessionVisitOwnsItsMessageMap() {
        val first = MessageTucks()
        first.set("same-id", left)
        first.set("other", right)
        first.set("other", open)
        assertEquals(left, first["same-id"])
        assertEquals(open, first["other"])
        assertEquals(open, MessageTucks()["same-id"])
    }

    @Test fun paperTabsUseNoGlassInEitherDirectionOrAppearance() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace(hits::add)
            for (night in listOf(false, true)) for (left in listOf(false, true)) {
                Modifier.messagePaperTab(left, night)
            }
            assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    @Test fun oneShotLongReplyEligibilityAndPersistenceFireExactlyOnce() {
        assertEquals("hint_bubble_side_tuck_shown_v1", MessageSideTuckHintSpec.STORE_KEY)
        assertEquals(14f, MessageSideTuckHintSpec.NUDGE_OFFSET_DP, 0.001f)
        assertEquals(8f, MessageSideTuckHintSpec.EAR_REVEAL_START_DP, 0.001f)

        val longChars = "a".repeat(280)
        val eightLines = (1..8).joinToString("\n") { "line $it" }
        val shortReply = "短回复正文"

        assertFalse(MessageSideTuckHintSpec.isEligibleLongReply("user", longChars, "final"))
        assertFalse(MessageSideTuckHintSpec.isEligibleLongReply("assistant", longChars, "streaming"))
        assertFalse(MessageSideTuckHintSpec.isEligibleLongReply("assistant", longChars, "running"))
        assertFalse(MessageSideTuckHintSpec.isEligibleLongReply("assistant", shortReply, "final"))
        assertTrue(MessageSideTuckHintSpec.isEligibleLongReply("assistant", longChars, "final"))
        assertTrue(MessageSideTuckHintSpec.isEligibleLongReply("assistant", eightLines, "final"))

        var persisted = false
        var persistCount = 0
        val gate = OneShotTuckHintGate(
            readPersisted = { persisted },
            writePersisted = {
                persisted = true
                persistCount++
            },
        )
        assertFalse(gate.hasShown())
        assertTrue("First eligible long reply claims one-shot nudge", gate.tryClaim("msg-1"))
        assertTrue("Same node re-check remains idempotent", gate.tryClaim("msg-1"))
        assertFalse("Second bubble must never replay nudge", gate.tryClaim("msg-2"))
        assertEquals("Store write must occur exactly once", 1, persistCount)
        assertTrue(gate.hasShown())

        // After app restart (persisted = true), gate never triggers again
        val restoredGate = OneShotTuckHintGate(readPersisted = { persisted }, writePersisted = { persistCount++ })
        assertTrue(restoredGate.hasShown())
        assertFalse(restoredGate.tryClaim("msg-3"))
        assertEquals(1, persistCount)
    }

    @Test fun dragEarRevealStaysHiddenBelow8dpAndRampsSmoothlyToThreshold() {
        val start = 8f
        val threshold = 64f
        assertEquals(0f, MessageSideTuckHintSpec.dragEarRevealProgress(0f, start, threshold), 0.0001f)
        assertEquals(0f, MessageSideTuckHintSpec.dragEarRevealProgress(8f, start, threshold), 0.0001f)
        val quarter = MessageSideTuckHintSpec.dragEarRevealProgress(22f, start, threshold)
        val half = MessageSideTuckHintSpec.dragEarRevealProgress(36f, start, threshold)
        val full = MessageSideTuckHintSpec.dragEarRevealProgress(64f, start, threshold)
        val over = MessageSideTuckHintSpec.dragEarRevealProgress(96f, start, threshold)
        assertTrue("Reveal must increase monotonically ($quarter < $half < $full)", quarter in 0.2f..0.3f && half == 0.5f && full == 1f)
        assertEquals(1f, over, 0.0001f)
        assertEquals(ChromeTuckSide.LEFT, MessageSideTuckHintSpec.defaultTuckSideForRole("assistant"))
        assertEquals(ChromeTuckSide.RIGHT, MessageSideTuckHintSpec.defaultTuckSideForRole("user"))
    }

    @Test fun markdownTableAndHorizontalScrollDescendantsBlockMessageSideTuck() {
        val touch = TuckTouch()
        assertFalse(touch.isGestureExcluded(pointerId = 1L, downUptimeMillis = 100L))

        // Pointer touching inside an excluded region (e.g. Markdown table) blocks tucking for its entire gesture
        touch.markExcludedPointer(pointerId = 1L, uptimeMillis = 100L)
        assertTrue(touch.isGestureExcluded(pointerId = 1L, downUptimeMillis = 100L))
        assertTrue(touch.isGestureExcluded(pointerId = 1L, downUptimeMillis = 999L))
        assertTrue(touch.isGestureExcluded(pointerId = 2L, downUptimeMillis = 100L))
        touch.clearExcludedPointers()
        assertFalse(touch.isGestureExcluded(pointerId = 1L, downUptimeMillis = 200L))

        // Any horizontal NestedScroll (even boundary overscroll) aborts tucking until gesture finishes
        touch.markHorizontalChildScroll()
        assertTrue(touch.isGestureExcluded(pointerId = 3L, downUptimeMillis = 300L))
        touch.resetGestureFlags()
        assertFalse(touch.isGestureExcluded(pointerId = 3L, downUptimeMillis = 300L))

    }

    @Test fun tallAssistantGlassBubbleAndMultiTableScrollStayHitTestable() {
        val touch = TuckTouch()
        touch.markExcludedPointer(pointerId = 10L, uptimeMillis = 1000L)
        touch.markHorizontalChildScroll()
        touch.clearExcludedPointers()
        // Before resetGestureFlags (simulating early return on table gesture), horizontalChildScrollActive was set:
        assertTrue(touch.isGestureExcluded(pointerId = 11L, downUptimeMillis = 2000L))
        // Next down resets gesture flags before checking exclusion:
        touch.resetGestureFlags()
        assertFalse(touch.isGestureExcluded(pointerId = 11L, downUptimeMillis = 2000L))
    }
}
