package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamViewportBehaviorTest {
    @Test
    fun hostRowsSurviveFoldingAndNeverBecomeProcessJumpOrCollapseTargets() {
        val projection = TurnStreamProjection(
            listOf(
                turn("question", role = "user"),
                turn("approval", phase = "commentary", approval = " Pending "),
                turn("draft-thought", phase = "commentary"),
                turn("queued-followup", role = "user", status = "queued"),
                turn("followup", role = "user"),
                turn("decision", phase = "commentary", approval = "declined"),
                turn("answer", phase = "final_answer")
            ),
            tailActive = false
        )
        val expanded = setOf("question")
        val collapsed = projection.visibleTurns(emptySet())
        val open = projection.visibleTurns(expanded)

        assertEquals(listOf("question", "approval", "queued-followup", "decision", "answer"), collapsed.ids())
        assertEquals(listOf("draft-thought", "followup"), projection.processEntries("answer").ids())
        assertEquals("answer", projection.visibleAnchorId("draft-thought", emptySet()))
        assertEquals("draft-thought", projection.visibleAnchorId("draft-thought", expanded))
        for (id in listOf("approval", "queued-followup", "decision")) {
            assertEquals(id, projection.hostId(id))
            assertEquals(id, projection.visibleAnchorId(id, emptySet()))
            assertNull(projection.processOwnerMainId(id))
            assertNull(projection.expandedTopBanner(id, expanded))
        }
        val banner = projection.expandedTopBanner("draft-thought", expanded)
        assertEquals(ExpandedProcessTopBanner("question", "answer", 2), banner)
        val span = projection.expandedProcessSpans(open.asReversed(), expanded).single()
        assertEquals(banner, span.banner)
        assertEquals(0, span.finalReverseIndex)
        assertEquals(2, span.bottomProcessReverseIndex)
        assertEquals(4, span.topProcessReverseIndex)
    }

    @Test
    fun approvalQuestionAnswerAndReceiptAloneNeverCreateAnEmptyProcessCapsule() {
        val qa = turn("qa", role = "user").apply {
            meta = JSONObject().put("questionAnswer", JSONObject().put("cancelled", true))
        }
        val turns = listOf(
            turn("question", role = "user"),
            turn("approval", approval = "approved", text = ""),
            qa,
            turn("delivery-receipt"),
            turn("answer", phase = "final_answer")
        )
        val projection = TurnStreamProjection(turns, tailActive = false)
        assertEquals("answer", projection.hierarchy.finalReplyOf("question"))
        assertEquals(turns, projection.visibleTurns)
        assertTrue(projection.foldableMainIds.isEmpty())
        assertTrue(projection.processEntries("answer").isEmpty())
        assertTrue(projection.expandedProcessSpans(turns.asReversed(), setOf("question")).isEmpty())
    }

    @Test
    fun noticesDoNotTakeOverALegacyAnswerOrHideAPendingExplicitAnswer() {
        val question = turn("question", role = "user")
        val process = turn("process", phase = "commentary")
        val answer = turn("legacy-answer")
        val approval = turn("approval", approval = "pending", text = "")
        val legacy = TurnStreamProjection(listOf(question, process, answer, approval), tailActive = false)
        assertEquals("legacy-answer", legacy.hierarchy.finalReplyOf("question"))
        assertEquals(listOf("question", "legacy-answer", "approval"), legacy.visibleTurns.ids())

        val pending = turn("pending-answer", status = "pending", phase = "final_answer")
        val working = TurnStreamProjection(listOf(question, process, answer, pending), tailActive = false)
        assertNull(working.hierarchy.finalReplyOf("question"))
        assertEquals(listOf("question", "process", "legacy-answer", "pending-answer"), working.visibleTurns.ids())
    }

    @Test
    fun processPolicyDefaultsAndUserCollapseChangeTheRealRows() {
        val turns = listOf(
            turn("question", role = "user"),
            turn("process", phase = "commentary", text = "User-readable process text"),
            turn("answer", phase = "final_answer", text = "Answer body")
        )
        val projection = TurnStreamProjection(turns, tailActive = false)
        val uiState = TurnProcessUiState()
        fun shown(mode: StreamPolicy.Process) =
            projection.visibleTurns(projection.expandedInStream(mode, uiState, pureReading = false))
        val folded = listOf("question", "answer")

        assertEquals(folded, shown(StreamPolicy.Process.NATIVE).ids())
        assertEquals(turns, shown(StreamPolicy.Process.INLINE))
        uiState.setExpanded("question", false, StreamPolicy.Process.INLINE)
        assertEquals(folded, shown(StreamPolicy.Process.INLINE).ids())
        assertEquals(folded, shown(StreamPolicy.Process.CAPSULE).ids())
        uiState.setExpanded("question", true, StreamPolicy.Process.CAPSULE)
        assertEquals(turns, shown(StreamPolicy.Process.CAPSULE))
        assertEquals(folded, shown(StreamPolicy.Process.INLINE).ids())
        uiState.setExpanded("question", true, StreamPolicy.Process.DETAIL)
        assertEquals(folded, shown(StreamPolicy.Process.DETAIL).ids())
        assertEquals("Answer body", shown(StreamPolicy.Process.DETAIL).last().fullText)
    }

    @Test
    fun detailPresentsTheSameFoldedGroupAndRoutesChildAnchorsToItsAnswer() {
        val first = turn("first", phase = "commentary", text = "First local update")
        val followUp = turn("steer", role = "user", text = "Keep the original data")
        val second = turn("second", phase = "commentary", text = "Second local update")
        val approval = turn("approval", phase = "commentary", approval = "pending")
        val receipt = turn("delivery-queued", role = "user", status = "queued")
        val turns = listOf(turn("question", role = "user"), first, approval, followUp, receipt, second,
            turn("answer", phase = "final_answer"))
        val frame = SemanticStreamEngine.frame(turns, null, away = false, active = false)
        val projection = frame.displayed
        val expanded = projection.expandedInStream(StreamPolicy.Process.DETAIL, TurnProcessUiState(), pureReading = false)

        assertEquals(listOf("question", "approval", "delivery-queued", "answer"), projection.visibleTurns(expanded).ids())
        assertEquals(listOf(first, followUp, second), frame.processDetailEntries("answer"))
        assertTrue(frame.processDetailEntries("question").isEmpty())
        for (child in frame.processDetailEntries("answer")) {
            assertEquals("answer", projection.visibleAnchorId(child.id, expanded))
        }
        assertEquals("approval", projection.visibleAnchorId("approval", expanded))
        assertEquals("delivery-queued", projection.visibleAnchorId("delivery-queued", expanded))
    }

    @Test
    fun detailKeepsGroupedRowsReadableWhenTheDetailActionIsUnavailable() {
        val turns = listOf(
            turn("question", role = "user"),
            turn("commentary", phase = "commentary"),
            turn("answer", phase = "final_answer")
        )
        val ui = TurnProcessUiState()
        val projection = TurnStreamProjection(turns, tailActive = false)
        val reading = projection.expandedInStream(StreamPolicy.Process.DETAIL, ui, pureReading = true)
        assertEquals(turns, projection.visibleTurns(reading))

        val noNativeId = turns.dropLast(1) + turn("", phase = "final_answer")
        val noDetail = TurnStreamProjection(noNativeId, tailActive = false)
        val reachable = noDetail.expandedInStream(StreamPolicy.Process.DETAIL, ui, pureReading = false)
        assertEquals(noNativeId, noDetail.visibleTurns(reachable))

        val ongoing = TurnStreamProjection(turns.dropLast(1), tailActive = true)
        val active = ongoing.expandedInStream(StreamPolicy.Process.DETAIL, ui, pureReading = false)
        assertEquals(turns.dropLast(1), ongoing.visibleTurns(active))
        assertTrue(ongoing.processEntries("answer").isEmpty())
    }

    @Test
    fun detailReadsTheDisplayedGroupEvenWhenTheLiveWindowReplacesItsChildren() {
        val question = turn("question", role = "user")
        val answer = turn("answer", phase = "final_answer")
        val first = turn("first", phase = "commentary")
        val second = turn("second", phase = "commentary")
        val local = TurnStreamProjection(listOf(question, first, second, answer), tailActive = false)
        val trimmed = TurnStreamProjection(listOf(question, answer), tailActive = false)
        assertEquals(listOf(first, second), SemanticStreamFrame(trimmed, local, true).processDetailEntries("answer"))
        assertEquals(listOf(first, second), SemanticStreamFrame(local, trimmed, true).processDetailEntries("answer"))
    }

    @Test
    fun frozenReaderGetsOlderPagesAndLiveHostNoticesWhileStreamingTextStaysPut() {
        val question = turn("question", role = "user")
        val frozenTail = turn("stream", status = "streaming", text = "one")
        val liveTail = turn("stream", status = "streaming", text = "one two")
        val older = turn("older", role = "user")
        val pendingApproval = turn("approval", phase = "commentary", approval = "pending")
        val pendingReceipt = turn("delivery-1", status = "sending")
        val next = turn("live-only", phase = "commentary")

        val live = listOf(older, question, liveTail, pendingApproval, next, pendingReceipt)
        val frame = SemanticStreamEngine.frame(live, listOf(question, frozenTail), away = true, active = true)
        assertEquals(listOf(older, question, frozenTail, pendingApproval, pendingReceipt), frame.displayed.visibleTurns)
        assertEquals(live, frame.live.visibleTurns)
        assertTrue(frame.hiddenUpdates)

        val settledApproval = turn("approval", phase = "commentary", approval = "approved")
        val settledReceipt = turn("delivery-1", status = "rejected")
        val updated = listOf(older, question, liveTail, settledApproval, next, settledReceipt)
        val settled = SemanticStreamEngine.frame(updated, live.dropLast(2), away = true, active = true)
        assertEquals(settledApproval, settled.displayed.visibleTurns.first { it.id == "approval" })
        assertEquals(settledReceipt, settled.displayed.visibleTurns.last())
        val following = SemanticStreamEngine.frame(updated, live, away = false, active = true)
        assertEquals(updated, following.displayed.visibleTurns)
        assertFalse(following.hiddenUpdates)
    }

    @Test
    fun frozenWindowReleasesReconciledOptimisticReceiptByOperationId() {
        val frozenTail = turn("stream", status = "streaming", text = "first")
        val pending = turn("pending-message", role = "user", status = "pending").apply { operationId = "op-1" }
        val formal = turn("server-message", role = "user").apply { operationId = "op-1" }
        val updated = turn("stream", status = "streaming", text = "first second")
        val frame = SemanticStreamEngine.frame(listOf(updated, formal), listOf(frozenTail, pending), true, true)

        assertEquals(listOf(frozenTail, formal), frame.displayed.visibleTurns)
        assertTrue(frame.hiddenUpdates)
    }

    @Test
    fun navigationResolvesAgainstRowsWithStableKeysAndDropsStaleRequests() {
        val nav = StreamViewportNavigation()
        val first = nav.begin()
        assertNull(nav.resolve(first, listOf("bottom", "approval")) { it == "unloaded" })
        val second = nav.begin()
        val rendered = listOf("new-receipt", "bottom", "target", "unloaded")
        assertNull(nav.resolve(first, rendered) { it == "unloaded" })
        assertEquals(2, nav.resolve(second, rendered) { it == "target" })
        nav.cancel()
        assertNull(nav.resolve(second, rendered) { it == "target" })

        val beforePrepend = turn("target").apply { turnIndex = 2 }
        val afterPrepend = turn("target").apply { turnIndex = 18 }
        assertEquals(beforePrepend.streamRowKey(), afterPrepend.streamRowKey())
    }

    @Test
    fun densityFormAndGroupingChangeMeasuredSpacingWithoutChangingNativeDefaults() {
        assertEquals(10, streamViewportSpacing(StreamPolicy.Native, 10, true).itemDp)
        assertEquals(18, streamViewportSpacing(StreamPolicy.Native, 18, false).itemDp)
        fun spacing(form: StreamPolicy.Form, density: StreamPolicy.Density = StreamPolicy.Density.NATIVE) =
            streamViewportSpacing(StreamPolicy(form = form, density = density), 14, false).itemDp
        assertTrue(spacing(StreamPolicy.Form.TERMINAL) < spacing(StreamPolicy.Form.BUBBLES))
        assertTrue(spacing(StreamPolicy.Form.JOURNAL) < spacing(StreamPolicy.Form.READER))
        assertTrue(spacing(StreamPolicy.Form.JOURNAL, StreamPolicy.Density.COMPACT) <
            spacing(StreamPolicy.Form.JOURNAL, StreamPolicy.Density.COMFORTABLE))

        val compact = streamViewportSpacing(StreamPolicy(grouping = StreamPolicy.Grouping.COMPACT), 14, false)
        val separate = streamViewportSpacing(StreamPolicy(grouping = StreamPolicy.Grouping.SEPARATE), 14, false)
        assertEquals(0, compact.gapBefore("turn-a", "turn-a"))
        assertEquals(0, separate.gapBefore("turn-a", null))
        assertEquals(14, compact.itemDp + compact.gapBefore("turn-b", "turn-a"))
        assertTrue(separate.itemDp + separate.gapBefore("turn-b", "turn-a") >
            compact.itemDp + compact.gapBefore("turn-b", "turn-a"))
    }

    @Test
    fun readAnchorSurvivesPrependAndRemapsParagraphAgainstNewInsets() {
        val paragraph = ParagraphKey("Original", occurrence = 0, sourceOffset = 4)
        val reading = ReadingAnchor("target", listOf("newer", "target", "older"), paragraph, 12, 40, false)
        assertEquals(1, reading.resolveMessage(listOf("newer", "target", "older", "older-page")))
        assertEquals(1, reading.resolveMessage(listOf("newer", "older", "older-page")))
        val extended = ParagraphKey("Original continuation", occurrence = 0, sourceOffset = 4)
        assertEquals(28f, reading.paragraphShift("target", mapOf(extended to 260f), edge = 300f))
        assertNull(reading.paragraphShift("older", mapOf(extended to 260f), edge = 300f))
        assertTrue(animateStreamNavigation(reduceMotion = false, requested = true))
        assertFalse(animateStreamNavigation(reduceMotion = true, requested = true))
        assertFalse(animateStreamNavigation(reduceMotion = false, requested = false))
        assertTrue(SemanticStreamEngine.shouldFollow(detailOpen = false, away = false, scrolling = false))
        assertFalse(SemanticStreamEngine.shouldFollow(detailOpen = true, away = false, scrolling = false))
        assertFalse(SemanticStreamEngine.shouldFollow(detailOpen = false, away = true, scrolling = false))
    }

    private fun List<PocketModels.TurnNode>.ids() = map { it.id }

    private fun turn(
        id: String,
        role: String = "assistant",
        status: String = "final",
        phase: String = "",
        approval: String = "",
        text: String = id
    ) = PocketModels.TurnNode().apply {
        this.id = id
        this.role = role
        this.status = status
        fullText = text
        meta = JSONObject().put("phase", phase).put("approval", approval)
    }
}
