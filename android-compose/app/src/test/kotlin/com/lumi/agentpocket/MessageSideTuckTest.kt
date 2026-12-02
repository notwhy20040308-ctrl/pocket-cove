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
        val source = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/MessageSideTuck.kt")
        assertTrue(source.readText().contains("remember(sessionId, chatOpenNonce) { MessageTucks() }"))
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

    @Test fun turnInspectSheetsExposeQuietTuckFallbackWhileKeepingPaperZeroGlass() {
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val glassSheet = File(root, "feature/map/chat/ArchipelagoTurnSheet.kt").readText()
        val paperSheet = File(root, "feature/journal/chat/JournalTurnInspectSheet.kt").readText()
        assertTrue(
            "ArchipelagoTurnSheet must provide quiet tuck button",
            (glassSheet.contains("R.string.chat_turn_action_tuck") || glassSheet.contains("收起气泡")) &&
                glassSheet.contains("MessageSideTuckActionIcon"),
        )
        assertTrue(
            "JournalTurnInspectSheet must provide quiet tuck button",
            (paperSheet.contains("R.string.chat_turn_action_tuck") || paperSheet.contains("收起气泡")) &&
                paperSheet.contains("MessageSideTuckActionIcon"),
        )
        assertFalse("JournalTurnInspectSheet must remain strictly free of liquidGlass", paperSheet.contains("liquidGlass"))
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

        // Source contracts: excludeMessageTuck uses PointerEventPass.Initial + outer table wrapper + NestedScroll guard
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val tuckSrc = File(root, "feature/workbench/MessageSideTuck.kt").readText()
        val mdSrc = File(root, "core/designsystem/ChatMarkdownView.kt").readText()
        assertTrue(
            "excludeMessageTuck must intercept on PointerEventPass.Initial before messageDrag Main pass",
            tuckSrc.contains("awaitPointerEvent(PointerEventPass.Initial)")
        )
        assertTrue(
            "MessageSideTuck must guard against horizontal child NestedScroll overscroll",
            tuckSrc.contains(".nestedScroll(horizontalScrollGuard)")
        )
        assertTrue(
            "PocketMarkdownTable outer container must exclude message tucking (covering margins and scroll hint)",
            mdSrc.contains("Column(modifier = Modifier.fillMaxWidth().excludeMessageTuck().padding(vertical = 4.dp))")
        )
    }

    @Test fun tallAssistantGlassBubbleAndMultiTableScrollStayHitTestable() {
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val bubbleSrc = File(root, "feature/map/chat/ArchipelagoMessageBubble.kt").readText()
        val mdSrc = File(root, "core/designsystem/ChatMarkdownView.kt").readText()
        val tuckSrc = File(root, "feature/workbench/MessageSideTuck.kt").readText()

        // Both user and assistant Liquid Glass bubbles must separate the Outline.Generic glass surface
        // onto a decorative matchParentSize layer so lower tables/links/buttons never lose hit testing.
        assertTrue(
            "ArchipelagoMessageBubble must separate glass surface for both user and assistant bubbles",
            bubbleSrc.contains("val separateSurface = !paper")
        )
        assertFalse(
            "separateSurface must not be restricted to user bubbles only",
            bubbleSrc.contains("val separateSurface = isUser && !paper")
        )

        // Multi-table messages must isolate ScrollState by AST offsets and use Outline.Rounded
        // (RoundedCornerShape) on the viewport Box rather than ContinuousRoundedRectangle.
        assertTrue(
            "PocketMarkdownTable must use RoundedCornerShape (Outline.Rounded) to stay hit-testable at any height",
            mdSrc.contains("val tableShape = RoundedCornerShape(10.dp)")
        )
        assertTrue(
            "PocketMarkdownTable must key ScrollState per table AST span so multiple tables stay independent",
            mdSrc.contains("rememberSaveable(node.startOffset, node.endOffset, saver = ScrollState.Saver)")
        )
        assertFalse(
            "PocketMarkdownTable must not clip with ContinuousRoundedRectangle",
            mdSrc.contains("val tableShape = ContinuousRoundedRectangle(")
        )

        // Sticky horizontalChildScrollActive regression: after scrolling a table, the next down on prose
        // must reset gesture flags so normal side-tucking stays functional.
        assertTrue(
            "messageDrag must reset horizontal child scroll flag at the start of each new gesture",
            tuckSrc.contains("val down = awaitFirstDown(requireUnconsumed = false)\n            touch.resetGestureFlags()") ||
                tuckSrc.contains("val down = awaitFirstDown(requireUnconsumed = false)\r\n            touch.resetGestureFlags()")
        )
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
