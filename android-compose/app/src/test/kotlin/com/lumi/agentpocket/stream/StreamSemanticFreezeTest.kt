package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StreamSemanticFreezeTest {
    @Test
    fun olderPhaseCorrectionUpdatesTheDisplayedTreeAndProcessDetail() {
        val held = history()
        val live = history(olderPhase = "reported", answerPhase = "surveying")
        val frame = frame(live, held)
        assertEquals("older", frame.displayed.hierarchy.finalReplyOf("q1"))
        assertEquals("Older unchanged body.", HierarchicalOutline(live, null, renderer = survey).entries
            .first { it.messageId == "q1" }.reply)
        assertTrue(frame.processDetailEntries("answer").isEmpty())
        assertEquals(held.single { it.id == "older" }.streamRowKey(), frame.displayed.node("older").streamRowKey())
        assertFalse(frame.hiddenUpdates)
    }

    @Test
    fun repeatedOlderFieldObservationCorrectionsReadTheLatestDetailsWithTheSameIdAndBody() {
        val held = history()
        for (observation in listOf("First correction", "Second correction")) {
            val live = history(olderObservation = observation)
            val frame = frame(live, held)
            assertEquals(observation, survey.presentStreamMessage(frame.displayed.node("older"), false).thoughts)
            assertEquals(observation, survey.presentStreamMessage(frame.processDetailEntries("answer").single(), false).thoughts)
            assertEquals(held.single { it.id == "older" }.fullText, frame.displayed.node("older").fullText)
            assertFalse(frame.hiddenUpdates)
        }
    }

    @Test
    fun tailPhaseAndFieldObservationIndependentlyWaitForFollow() {
        val held = history()
        val updates = listOf(
            history(tailPhase = "reported"),
            history(tailObservation = "New tail observation")
        )
        val previous = survey.presentStreamMessage(held.last(), false)
        for (live in updates) {
            val frozen = frame(live, held)
            assertTrue(frozen.hiddenUpdates)
            assertEquals(previous, survey.presentStreamMessage(frozen.displayed.node("tail"), false))
            val followed = SemanticStreamEngine.frame(live, held, away = false, active = false, renderer = survey)
            assertEquals(survey.presentStreamMessage(live.last(), false),
                survey.presentStreamMessage(followed.displayed.node("tail"), false))
            assertFalse(followed.hiddenUpdates)
        }
    }

    @Test
    fun tailSemanticUpdateDoesNotReopenItsHeldLegacyTurn() {
        val held = history(tailPhase = "")
        val live = history(tailPhase = "", tailObservation = "New tail observation")
        val frozen = SemanticStreamEngine.frame(live, held, away = true, active = true,
            renderer = survey, frozenActive = false)
        assertTrue(frozen.hiddenUpdates)
        assertEquals("tail", frozen.displayed.hierarchy.finalReplyOf("q2"))
        assertNull(frozen.live.hierarchy.finalReplyOf("q2"))
    }

    @Test
    fun equivalentPlatformPhaseAliasesAndUnprojectedFieldsDoNotRaiseAnUpdateHint() {
        val held = history()
        val live = history(tailPhase = "fieldwork")
        live.last().meta.put("diagnostic", "Only used by transport")
        assertFalse(frame(live, held).hiddenUpdates)
    }

    @Test
    fun heldApprovalAnswerAtTheTailUsesTheSameReadingPolicyAsOtherAnswers() {
        val held = history(tailPhase = "", tailRecord = { it.getJSONObject("meta").put("approval", "pending") })
        val live = history(tailPhase = "", tailObservation = "Tail observed again",
            tailRecord = { it.getJSONObject("meta").put("approval", "approved") })
        val frozen = frame(live, held)
        val displayed = frozen.displayed.node("tail")
        assertEquals(StreamApprovalState.PENDING, displayed.streamApprovalState())
        assertEquals("Tail observation", survey.presentStreamMessage(displayed, false).thoughts)
        assertEquals("tail", frozen.displayed.hierarchy.finalReplyOf("q2"))
        assertTrue(frozen.hiddenUpdates)
        val followed = SemanticStreamEngine.frame(live, held, away = false, active = false, renderer = survey)
        assertEquals(StreamApprovalState.APPROVED, followed.displayed.node("tail").streamApprovalState())
        assertEquals("Tail observed again", survey.presentStreamMessage(followed.displayed.node("tail"), false).thoughts)
    }

    @Test
    fun olderAttachmentMediaAndThoughtStreamingChangesReachTheSameRow() {
        val held = history()
        fun updatedRow(edit: (JSONObject) -> Unit) = frame(history(olderRecord = edit), held).displayed.node("older")
        val attachment = updatedRow { it.put("attachments", JSONArray().put(
            JSONObject().put("id", "file-1").put("name", "Station notes.txt")
        )) }
        val media = updatedRow { it.put("richRefs", JSONArray().put(
            JSONObject().put("kind", "link").put("href", "https://example.org/station").put("label", "Station")
        )) }
        val streaming = updatedRow { it.getJSONObject("meta").put("observing", true) }
        assertEquals("Station notes.txt", attachment.attachments.single().optString("name"))
        assertEquals("https://example.org/station", media.richRefs.single().href)
        assertTrue(survey.presentStreamMessage(streaming, false).thoughtsStreaming)
    }

    @Test
    fun removedApprovalAnswerKeepsItsSlotAndNewReceiptsStillUpdate() {
        val held = history(olderPhase = "", olderApproval = "approved")
        val receipt = PocketModels.buildMapFromMessages("survey:freeze", listOf(
            wire("delivery-1", "user", "Queued survey note").put("status", "queued")
        )).turns.single()
        val current = history(olderPhase = "", olderApproval = "approved").filterNot { it.id == "older" } + receipt
        val frozen = frame(current, held)
        assertEquals("older", frozen.displayed.hierarchy.finalReplyOf("q1"))
        assertEquals(StreamApprovalState.APPROVED, frozen.displayed.node("older").streamApprovalState())
        assertEquals("queued", frozen.displayed.node("delivery-1").status)
        assertEquals("q2", frozen.displayed.hierarchy.ownerOf("q2"))
    }

    private fun frame(live: List<PocketModels.TurnNode>, held: List<PocketModels.TurnNode>) =
        SemanticStreamEngine.frame(live, held, away = true, active = false, renderer = survey)

    private fun TurnStreamProjection.node(id: String): PocketModels.TurnNode =
        visibleTurns(foldableMainIds).single { it.id == id }

    private fun history(
        olderPhase: String = "surveying",
        olderObservation: String = "Older observation",
        answerPhase: String = "reported",
        tailPhase: String = "surveying",
        tailObservation: String = "Tail observation",
        olderApproval: String? = null,
        olderRecord: (JSONObject) -> Unit = {},
        tailRecord: (JSONObject) -> Unit = {},
    ): List<PocketModels.TurnNode> = PocketModels.buildMapFromMessages("survey:freeze", buildList {
        add(wire("q1", "user", "First question."))
        add(wire("older", "assistant", "Older unchanged body.", olderPhase, olderObservation, olderApproval).also(olderRecord))
        if (olderApproval == null) add(wire("answer", "assistant", "Initial reply.", answerPhase))
        add(wire("q2", "user", "Second question."))
        add(wire("tail", "assistant", "Tail unchanged body.", tailPhase, tailObservation).also(tailRecord))
    }).turns

    private fun wire(
        id: String, role: String, body: String, phase: String = "", observation: String = "", approval: String? = null
    ) = JSONObject().put("id", id).put("role", role).put("text", body).put("status", "final")
        .put("createdAt", "2026-12-04T08:00:00Z")
        .put("meta", JSONObject().put("phase", phase).put("fieldObservation", observation).apply {
            approval?.let { put("approval", it) }
        })

    private val survey = object : PlatformRenderer by GenericFallbackRenderer {
        override val phaseAliases = mapOf(
            "surveying" to StreamMessagePhase.Commentary,
            "fieldwork" to StreamMessagePhase.Commentary,
            "reported" to StreamMessagePhase.FinalAnswer,
        )

        override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) =
            MessagePlatformPresentation(thoughts = node.meta?.optString("fieldObservation").orEmpty(),
                thoughtsStreaming = node.meta?.optBoolean("observing") == true)
    }
}
