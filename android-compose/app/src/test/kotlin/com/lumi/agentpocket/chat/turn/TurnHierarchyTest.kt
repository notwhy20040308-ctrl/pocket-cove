package com.lumi.agentpocket

import androidx.compose.foundation.lazy.LazyListItemInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnHierarchyTest {
    private fun question(id: String) = TurnHierarchyMessage(id, TurnMessageKind.USER)
    private fun report(id: String) = TurnHierarchyMessage(id, TurnMessageKind.COMMENTARY)
    private fun final(id: String) = TurnHierarchyMessage(id, TurnMessageKind.FINAL_ANSWER)

    @Test
    fun completedAnswersSeparateMainQuestions() {
        val hierarchy = TurnHierarchy.build(listOf(
            question("q1"), final("a1"), question("q2"), final("a2"), question("q3")
        ))

        assertEquals(listOf("#1", "#2", "#3"), hierarchy.nodes.map { it.numberLabel })
        assertEquals("a2", hierarchy.finalReplyOf("q2"))
        assertEquals("q2", hierarchy.ownerOf("a2"))
        assertNull(hierarchy.finalReplyOf("q3"))
    }

    @Test
    fun commentaryIsNumberedWithinItsOpenQuestionAndResetsAtTheNextQuestion() {
        val hierarchy = TurnHierarchy.build(listOf(
            question("q1"), final("a1"), question("q2"), report("c1"), report("c2"),
            final("a2"), report("late"), question("q3"), report("c3")
        ))

        assertEquals(listOf("#1", "#2", "2.1", "2.2", "#3", "3.1"), hierarchy.nodes.map { it.numberLabel })
        assertEquals(listOf("c1", "c2"), hierarchy.nodes.filter { it.mainId == "q2" }
            .filter { it.kind == TurnNodeKind.COMMENTARY }.map { it.id })
        assertEquals("a2", hierarchy.finalReplyOf("q2"))
    }

    @Test
    fun interruptionsAndReportsShareOneSequenceBeforeTheFinalAnswer() {
        val hierarchy = TurnHierarchy.build(listOf(
            question("q1"), final("a1"), question("q2"), question("follow-up"), report("progress"),
            question("correction"), final("a2"), question("q3")
        ))
        val children = hierarchy.nodes.filter { it.mainId == "q2" && it.childNumber != null }

        assertEquals(listOf("2.1", "2.2", "2.3"), children.map { it.numberLabel })
        assertEquals(listOf(TurnNodeKind.INTERRUPTION, TurnNodeKind.COMMENTARY, TurnNodeKind.INTERRUPTION),
            children.map { it.kind })
        assertEquals("q2", hierarchy.ownerOf("correction"))
        assertEquals("#3", hierarchy.nodes.last().numberLabel)
    }

    @Test
    fun previousQuestionStepsByMainTurnInChronologicalAndReversedLists() {
        val hierarchy = TurnHierarchy.build(listOf(
            report("orphan"), question("q1"), final("a1"), question("q2"), question("interrupt"),
            report("progress"), final("a2"), question("q3"), final("a3")
        ))

        assertNull(hierarchy.previousMainIndex(0))
        assertNull(hierarchy.previousMainIndex(2))
        assertEquals(1, hierarchy.previousMainIndex(4))
        assertEquals(1, hierarchy.previousMainIndex(5))
        val fromNewest = hierarchy.previousMainReverseIndex(0)
        assertEquals(5, fromNewest)
        assertEquals(7, hierarchy.previousMainReverseIndex(requireNotNull(fromNewest)))
        assertNull(hierarchy.previousMainReverseIndex(7))
    }

    @Test
    fun directoryKeepsRemoteAnchorsAndUsesChildLabelsAndActualFinalText() {
        val turns = listOf(
            node("q2", "user", "第二问"),
            node("i2", "user", "临时改问"),
            node("c2", "assistant", "已找到关键日志", "commentary"),
            node("a2", "assistant", "最终结果", "final_answer"),
            node("q3", "user", "第三问"),
            node("s3", "assistant", "未完成的回复", "final_answer", "streaming"),
            node("i3", "user", "继续补充")
        )
        val remote = listOf(SessionCapabilities.OutlineAnchor(
            messageId = "q1", turnIndex = 0, listIndex = -1, userTurnNumber = 1, role = "user",
            snippet = "第一问", timeLabel = "", hasAttachment = false, isError = false
        ))
        val index = HierarchicalOutline(turns, remote, expandedTurnProcessKeys = setOf("q2"))

        assertEquals(listOf("#1", "#2", "2.1", "2.2", "#3", "3.1"),
            index.entries.map { index.headingOf(it.messageId)?.numberLabel })
        assertEquals(-1, index.entries.first().listIndex)
        assertEquals("最终结果", index.entries[1].reply)
        assertEquals("q2", index.currentId("a2"))
        assertEquals("c2", index.currentId("c2"))
        assertEquals(listOf("q2", "c2"), index.filter("2.2").map { it.messageId })
    }

    @Test
    fun legacyWindowFusesEveryAssistantBeforeItsLastReply() {
        val turns = listOf(
            node("q1", "user", "问一"),
            node("p1", "assistant", "检查"),
            node("p2", "assistant", "复现"),
            node("p3", "assistant", "跑测试"),
            node("a1", "assistant", "旧版终稿"),
            node("q2", "user", "问二"),
            node("a2", "assistant", "第二轮终稿")
        )
        val stream = TurnStreamProjection(turns, tailActive = false)

        assertEquals(listOf("q1", "a1", "q2", "a2"), stream.visibleTurns.map { it.id })
        assertEquals(listOf("p1", "p2", "p3"), stream.processEntries("a1").map { it.id })
        assertEquals("a1", stream.hostId("p2"))
        assertEquals("a2", stream.hierarchy.finalReplyOf("q2"))
        assertTrue(stream.processEntries("a2").isEmpty())
    }

    @Test
    fun activeTailKeepsBothLegacyAndTaggedReportsInTheStreamUntilFinal() {
        val inProgress = listOf(
            node("q1", "user", "问一"),
            node("untagged", "assistant", "先读源码"),
            node("c1", "assistant", "还在处理", "commentary"),
            node("c2", "assistant", "正在生成", "commentary", "streaming")
        )
        val running = TurnStreamProjection(inProgress, tailActive = true)
        assertEquals(inProgress.map { it.id }, running.visibleTurns.map { it.id })
        assertFalse(running.hierarchy.isTurnCompleted("untagged"))

        val legacyOnly = inProgress.take(2)
        assertEquals(legacyOnly, TurnStreamProjection(legacyOnly, tailActive = true).visibleTurns)
        val complete = TurnStreamProjection(inProgress + node("a1", "assistant", "终稿", "final_answer"), tailActive = true)
        assertEquals(listOf("q1", "a1"), complete.visibleTurns.map { it.id })
        assertEquals(listOf("untagged", "c1", "c2"), complete.processEntries("a1").map { it.id })
    }

    @Test
    fun outlineOnlyShowsCompletedProcessChildrenForTheExpandedMainTurn() {
        val turns = listOf(
            node("q1", "user", "问一"),
            node("p1", "assistant", "检查"),
            node("p2", "assistant", "复现"),
            node("a1", "assistant", "终稿", "final_answer"),
            node("q2", "user", "问二"),
            node("p3", "assistant", "验证", "commentary"),
            node("a2", "assistant", "第二轮终稿", "final_answer")
        )
        val collapsed = HierarchicalOutline(turns, null)
        assertEquals(listOf("q1", "q2"), collapsed.entries.map { it.messageId })
        assertEquals("q1", collapsed.currentId("p1"))
        assertTrue(collapsed.filter("复现").isEmpty())
        assertEquals(listOf("q1", "p2"), collapsed.filter("复现", setOf("q1")).map { it.messageId })
        assertEquals("p1", collapsed.currentId("p1", setOf("q1")))
        assertTrue(collapsed.filter("复现").isEmpty())

        val open = HierarchicalOutline(turns, null, expandedTurnProcessKeys = setOf("q1"))
        assertEquals(listOf("#1", "1.1", "1.2", "#2"), open.entries.map { open.headingOf(it.messageId)?.numberLabel })
        assertEquals(listOf("q1", "p2"), open.filter("1.2").map { it.messageId })
        assertEquals("p2", open.currentId("p2"))
        assertEquals("a1", TurnStreamProjection(turns, false).hostId("p2"))
    }

    @Test
    fun legacyFinalReplyWithoutPhaseStillClosesTheQuestion() {
        val hierarchy = TurnHierarchy.build(listOf(
            node("q1", "user", "第一问"), node("a1", "assistant", "旧格式回复"),
            node("q2", "user", "第二问")
        ).map { it.toHierarchyMessage() })

        assertEquals(listOf("#1", "#2"), hierarchy.nodes.map { it.numberLabel })
        assertEquals(2, hierarchy.nextMainIndex(0))
        assertEquals(2, hierarchy.nextMainIndex(1))
        assertEquals(null, hierarchy.nextMainIndex(2))
        // Reverse indices: [q2(0), a1(1), q1(2)]
        assertEquals(0, hierarchy.nextMainReverseIndex(2))
        assertEquals(0, hierarchy.nextMainReverseIndex(1))
        assertEquals(null, hierarchy.nextMainReverseIndex(0))
    }

    @Test
    fun commentaryOnlyAutoCollapsesAfterWholeTurnCompletes() {
        val activeTurn = TurnHierarchy.build(listOf(
            node("q1", "user", "第一问"),
            node("c1", "assistant", "正在排查第一步", "commentary", "final"),
            node("c2", "assistant", "正在排查第二步", "commentary", "final")
        ).map { it.toHierarchyMessage() })
        assertFalse(activeTurn.isTurnCompleted("c1"))
        assertFalse(activeTurn.isTurnCompleted("c2"))

        val finishedTurn = TurnHierarchy.build(listOf(
            node("q1", "user", "第一问"),
            node("c1", "assistant", "正在排查第一步", "commentary", "final"),
            node("a1", "assistant", "最终结论", "final_answer", "final"),
            node("q2", "user", "第二问"),
            node("c3", "assistant", "第二轮正在跑", "commentary", "final")
        ).map { it.toHierarchyMessage() })
        assertTrue(finishedTurn.isTurnCompleted("c1"))
        assertFalse(finishedTurn.isTurnCompleted("c3"))
    }

    @Test
    fun midTurnUserInterruptionIsFusedInChronologicalOrderAndRestoredNativelyOnExpand() {
        val turns = listOf(
            node("u1", "user", "发起任务 P-1EW"),
            node("c1", "assistant", "阶段播报 1", "commentary"),
            node("c2", "assistant", "阶段播报 2", "commentary"),
            node("midUser", "user", "04:01 中途插话 P-1EX"),
            node("c3", "assistant", "阶段播报 3", "commentary"),
            node("final1", "assistant", "04:13 最终答复", "final_answer"),
            node("u2", "user", "下一轮独立提问"),
            node("final2", "assistant", "下一轮终稿", "final_answer")
        )
        val stream = TurnStreamProjection(turns, tailActive = false)

        // Strict chronological sequence including mid-turn user interruption.
        assertEquals(listOf("c1", "c2", "midUser", "c3"), stream.hierarchy.fusedProcessEntries["final1"])
        assertEquals(listOf("c1", "c2", "midUser", "c3"), stream.processEntries("final1").map { it.id })
        assertTrue(stream.processEntries("final2").isEmpty())

        // Collapsed: hides both AI commentary and mid-turn user interruption.
        assertEquals(listOf("u1", "final1", "u2", "final2"), stream.visibleTurns.map { it.id })
        assertEquals("final1", stream.visibleAnchorId("midUser", emptySet()))
        assertEquals("u1", stream.processOwnerMainId("midUser"))
        assertEquals("u1", stream.processOwnerMainId("c2"))
        assertNull(stream.processOwnerMainId("u2"))
        assertNull(stream.expandedTopBanner("c1", emptySet()))

        // Expanded: restores all process entries natively above final1 in authentic chronological order.
        val expanded = setOf("u1")
        assertEquals(
            listOf("u1", "c1", "c2", "midUser", "c3", "final1", "u2", "final2"),
            stream.visibleTurns(expanded).map { it.id }
        )
        assertEquals("midUser", stream.visibleAnchorId("midUser", expanded))
        assertEquals(ExpandedProcessTopBanner("u1", "final1", 4), stream.expandedTopBanner("c1", expanded))
        assertNull(stream.expandedTopBanner("c2", expanded))
    }

    @Test
    fun completedTurnsNeverSwallowNextIndependentQuestion() {
        val phased = listOf(
            node("u1", "user", "第一问"),
            node("final1", "assistant", "第一答", "final_answer"),
            node("u2", "user", "第二问"),
            node("final2", "assistant", "第二答", "final_answer")
        )
        val phasedStream = TurnStreamProjection(phased, tailActive = false)
        assertTrue(phasedStream.hierarchy.fusedProcessEntries.isEmpty())
        assertEquals(listOf("#1", "#2"), phasedStream.hierarchy.nodes.map { it.numberLabel })
        assertEquals(listOf("u1", "final1", "u2", "final2"), phasedStream.visibleTurns.map { it.id })

        val legacy = listOf(
            node("u1", "user", "旧一问"),
            node("legacy1", "assistant", "旧一答"),
            node("u2", "user", "旧二问"),
            node("legacy2", "assistant", "旧二答")
        )
        val legacyStream = TurnStreamProjection(legacy, tailActive = false)
        assertTrue(legacyStream.hierarchy.fusedProcessEntries.isEmpty())
        assertEquals(listOf("#1", "#2"), legacyStream.hierarchy.nodes.map { it.numberLabel })
        assertEquals(listOf("u1", "legacy1", "u2", "legacy2"), legacyStream.visibleTurns.map { it.id })
    }

    @Test
    fun inProgressTurnWithMidTurnInterruptionNeverFolds() {
        val runningTurns = listOf(
            node("u1", "user", "发起任务"),
            node("c1", "assistant", "播报 1", "commentary"),
            node("midUser", "user", "中途补充"),
            node("c2", "assistant", "播报 2", "commentary")
        )
        for (active in listOf(true, false)) {
            val stream = TurnStreamProjection(runningTurns, tailActive = active)
            assertTrue(stream.hierarchy.fusedProcessEntries.isEmpty())
            assertEquals(listOf("u1", "c1", "midUser", "c2"), stream.visibleTurns.map { it.id })
        }

        val streamingFinal = runningTurns + node("pending", "assistant", "正在写终稿", "final_answer", "streaming")
        val streamingStream = TurnStreamProjection(streamingFinal, tailActive = true)
        assertTrue(streamingStream.hierarchy.fusedProcessEntries.isEmpty())
        assertEquals(listOf("u1", "c1", "midUser", "c2", "pending"), streamingStream.visibleTurns.map { it.id })
    }

    @Test
    fun outlineDynamicallyAddsAndRemovesCommentaryAndInterruptionChildrenOnExpandToggle() {
        val turns = listOf(
            node("u1", "user", "发起任务 P-1EW"),
            node("c1", "assistant", "定位根因", "commentary"),
            node("c2", "assistant", "验证边界", "commentary"),
            node("midUser", "user", "中途插话 P-1EX"),
            node("c3", "assistant", "继续收尾", "commentary"),
            node("final1", "assistant", "最终结论", "final_answer"),
            node("u2", "user", "下一轮问题"),
            node("final2", "assistant", "下一轮答复", "final_answer")
        )
        val outline = HierarchicalOutline(turns, remote = null, tailActive = false)

        // Default collapsed state: only main turns #1, #2; mid-turn user interruption is also hidden.
        val collapsedRows = outline.filter("", emptySet())
        assertEquals(listOf("u1", "u2"), collapsedRows.map { it.messageId })
        assertEquals(listOf("#1", "#2"), collapsedRows.map { outline.headingOf(it.messageId)?.numberLabel })
        assertTrue(outline.filter("插话", emptySet()).isEmpty())
        assertEquals("u1", outline.currentId("midUser", emptySet()))
        assertEquals("u1", outline.currentId("c2", emptySet()))

        // Expanded state: dynamically shows all 4 process children (including interruption) in chronological order.
        val expanded = setOf("u1")
        val expandedRows = outline.filter("", expanded)
        assertEquals(listOf("u1", "c1", "c2", "midUser", "c3", "u2"), expandedRows.map { it.messageId })
        assertEquals(
            listOf("#1", "1.1", "1.2", "1.3", "1.4", "#2"),
            expandedRows.map { outline.headingOf(it.messageId)?.numberLabel }
        )
        assertEquals(
            listOf(
                TurnNodeKind.QUESTION,
                TurnNodeKind.COMMENTARY,
                TurnNodeKind.COMMENTARY,
                TurnNodeKind.INTERRUPTION,
                TurnNodeKind.COMMENTARY,
                TurnNodeKind.QUESTION
            ),
            expandedRows.map { outline.headingOf(it.messageId)?.kind }
        )
        assertTrue(expandedRows.all { it.listIndex >= 0 })
        assertEquals(listOf("u1", "midUser"), outline.filter("插话", expanded).map { it.messageId })
        assertEquals("midUser", outline.currentId("midUser", expanded))
        assertEquals("c3", outline.currentId("c3", expanded))

        // Re-collapsed: children immediately disappear again.
        assertEquals(listOf("u1", "u2"), outline.filter("", emptySet()).map { it.messageId })
    }

    @Test
    fun jumpPillNextQuestionAdvancesPastVisibleQuestionInsteadOfLoopingOnTopReply() {
        // Chronological: q1(0), a1(1), q2(2), a2(3), q3(4), a3(5)
        // Reversed indices: a3=0, q3=1, a2=2, q2=3, a1=4, q1=5
        val hierarchy = TurnHierarchy.build(
            listOf(
                question("q1"), final("a1"),
                question("q2"), final("a2"),
                question("q3"), final("a3"),
            )
        )

        // Case 1: Viewport shows a2(2, clipped at -40px), q2(3, visible at +180px), a1(4, top at +360px).
        // Old bug used topVisibleIdx=4 -> returned q2(3) forever. New anchor picks q2(3) -> advances to q3(1).
        val (prev1, next1) = resolveJumpPillTurnTargets(
            hierarchy = hierarchy,
            visibleIndices = listOf(2, 3, 4),
            visibleOffsetsPx = listOf(-40, 180, 360),
            firstVisibleItemIndex = 2,
        )
        assertEquals(5, prev1) // q1
        assertEquals(1, next1) // q3

        // Case 2: After jumping to q3(1) at +104px clearance, a3(0) is below (-80px) and a2(2) is at top.
        // No newer main turn exists -> next must become null (button disables cleanly);
        // topVisibleIdx=2 (a2, owned by q2) steps up to q1(5), while topVisibleIdx=1 (q3) steps up to q2(3).
        val (prev2, next2) = resolveJumpPillTurnTargets(
            hierarchy = hierarchy,
            visibleIndices = listOf(0, 1, 2),
            visibleOffsetsPx = listOf(-80, 104, 260),
            firstVisibleItemIndex = 0,
        )
        assertEquals(5, prev2) // q1
        assertNull(next2)

        val (prev2b, next2b) = resolveJumpPillTurnTargets(
            hierarchy = hierarchy,
            visibleIndices = listOf(0, 1),
            visibleOffsetsPx = listOf(-80, 104),
            firstVisibleItemIndex = 0,
        )
        assertEquals(3, prev2b) // q2
        assertNull(next2b)

        // Case 3: Single tall reply a1(4) fills entire viewport (offset -400px).
        // Fallback to firstVisibleItemIndex=4 still jumps down to q2(3).
        val (_, next3) = resolveJumpPillTurnTargets(
            hierarchy = hierarchy,
            visibleIndices = listOf(4),
            visibleOffsetsPx = listOf(-400),
            firstVisibleItemIndex = 4,
        )
        assertEquals(3, next3) // q2

        // Zero-allocation LazyListItemInfo overload matches List<Int> overload identically across all cases
        fun fakeItems(pairs: List<Pair<Int, Int>>): List<LazyListItemInfo> = pairs.map { (idx, off) ->
            object : LazyListItemInfo {
                override val index: Int = idx
                override val offset: Int = off
                override val size: Int = 180
                override val key: Any = idx
                override val contentType: Any? = null
            }
        }
        assertEquals(
            prev1 to next1,
            resolveJumpPillTurnTargets(hierarchy, fakeItems(listOf(2 to -40, 3 to 180, 4 to 360)), 2),
        )
        assertEquals(
            prev2 to next2,
            resolveJumpPillTurnTargets(hierarchy, fakeItems(listOf(0 to -80, 1 to 104, 2 to 260)), 0),
        )
        assertEquals(
            prev2b to next2b,
            resolveJumpPillTurnTargets(hierarchy, fakeItems(listOf(0 to -80, 1 to 104)), 0),
        )
        assertEquals(
            resolveJumpPillTurnTargets(hierarchy, listOf(4), listOf(-400), 4),
            resolveJumpPillTurnTargets(hierarchy, fakeItems(listOf(4 to -400)), 4),
        )
        assertEquals(
            resolveJumpPillTurnTargets(hierarchy, emptyList(), emptyList(), 2),
            resolveJumpPillTurnTargets(hierarchy, emptyList(), 2),
        )
    }

    @Test
    fun multiBurstAntigravityProgressBroadcastsCollapseIntoConcludingFinalReply() {
        // Reproduces ISS-355: intermediate progress updates without tool calls arrive as FINAL_ANSWER
        // before the true concluding reply of the same user turn -> all 5 intermediate bursts must fold.
        val hierarchy = TurnHierarchy.build(
            listOf(
                question("q1"),
                report("p1"),
                final("interim1"),
                report("p2"),
                final("interim2"),
                report("p3"),
                final("concluding"),
                question("q2"),
            )
        )
        assertEquals("concluding", hierarchy.finalReplyOf("q1"))
        assertEquals(
            listOf("p1", "interim1", "p2", "interim2", "p3"),
            hierarchy.fusedProcessEntries["concluding"],
        )
        assertNull(hierarchy.fusedProcessEntries["interim1"])
        assertNull(hierarchy.fusedProcessEntries["interim2"])
        assertEquals(listOf("#1", "1.1", "1.2", "1.3", "1.4", "1.5", "#2"), hierarchy.nodes.map { it.numberLabel })
    }

    private fun node(id: String, role: String, text: String, phase: String? = null, status: String = "final") =
        PocketModels.TurnNode().apply {
            this.id = id
            this.role = role
            this.fullText = text
            this.createdAt = ""
            this.status = status
            this.raw = JSONObject().apply { if (phase != null) put("phase", phase) }
        }
}
