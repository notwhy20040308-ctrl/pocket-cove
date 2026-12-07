package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LegacyApprovalTurnTest {
    @Test
    fun legacyApprovalAnswerClosesBeforeNextQuestionInStreamOutlineAndDetail() {
        for (approval in listOf("pending", "approved", "denied", "declined")) {
            val turns = history(approval)
            val answer = turns.single { it.id == "a1" }
            val semantic = answer.toHierarchyMessage(CodexPlatformRenderer)
            assertEquals(TurnMessageKind.LEGACY_FINAL, semantic.kind)
            assertTrue(semantic.protectedByHost)
            assertFalse(semantic.standaloneNotice)
            assertTrue(CodexPlatformRenderer.presentStreamMessage(answer, false).badges.any {
                it.labelRes == when (approval) {
                    "pending" -> R.string.platform_badge_approval_pending
                    "approved" -> R.string.platform_badge_approval_approved
                    else -> R.string.platform_badge_approval_declined
                }
            })

            val frame = SemanticStreamEngine.frame(turns, null, away = false, active = false,
                renderer = CodexPlatformRenderer)
            val projection = frame.displayed
            val processState = TurnProcessUiState()
            for (mode in listOf(StreamPolicy.Process.NATIVE, StreamPolicy.Process.DETAIL)) {
                val expanded = projection.expandedInStream(mode, processState, pureReading = false)
                assertEquals(listOf("u1", "a1", "u2", "a2"), projection.visibleTurns(expanded).map { it.id })
                assertEquals("u2", projection.visibleAnchorId("u2", expanded))
            }
            assertEquals("a1", projection.hierarchy.finalReplyOf("u1"))
            assertEquals("a2", projection.hierarchy.finalReplyOf("u2"))
            assertEquals(listOf("p1"), frame.processDetailEntries("a1").map { it.id })
            assertTrue(frame.processDetailEntries("a2").isEmpty())
            val outline = HierarchicalOutline(turns, null, renderer = CodexPlatformRenderer)
            assertEquals(listOf("u1", "u2"), outline.entries.filter {
                outline.headingOf(it.messageId)?.kind == TurnNodeKind.QUESTION
            }.map { it.messageId })
            assertEquals(listOf("First answer.", "Second answer."), outline.entries.filter {
                outline.headingOf(it.messageId)?.kind == TurnNodeKind.QUESTION
            }.map { it.reply })
            assertEquals("#2", outline.headingOf("u2")?.numberLabel)
        }
    }

    @Test
    fun approvalAndDeliveryOnlyRowsRemainVisibleWithoutClosingTheActiveTurn() {
        val turns = fromWire(
            row("u1", "user", "First question."),
            row("old-notice", "assistant", "  ", approval = "denied"),
            row("new-notice", "assistant", "", phase = "final_answer", approval = "approved"),
            row("delivery-notice", "assistant", "", phase = "final_answer", status = "queued"),
            row("receipt", "user", "", status = "queued"),
            row("steer", "user", "Continue the same question.")
        )
        val frame = SemanticStreamEngine.frame(turns, null, away = false, active = true)
        assertEquals(listOf("u1", "old-notice", "new-notice", "delivery-notice", "receipt", "steer"),
            frame.displayed.visibleTurns.map { it.id })
        assertNull(frame.displayed.hierarchy.finalReplyOf("u1"))
        assertEquals("u1", frame.displayed.hierarchy.ownerOf("steer"))
        assertEquals(TurnNodeKind.INTERRUPTION, frame.displayed.hierarchy.nodes.last().kind)
        val outline = HierarchicalOutline(turns, null, tailActive = true)
        assertNull(outline.headingOf("receipt"))
        assertEquals("#1", outline.headingOf("u1")?.numberLabel)
    }

    @Test
    fun explicitPlatformCommentaryAndFinalStillDecideTheBoundary() {
        val adapter = object : PlatformRenderer by GenericFallbackRenderer {
            override val phaseAliases = mapOf("surveying" to StreamMessagePhase.Commentary,
                "reported" to StreamMessagePhase.FinalAnswer)
        }
        val turns = fromWire(
            row("u1", "user", "First question."),
            row("progress", "assistant", "Waiting for the pier inspection.", "surveying", approval = "approved"),
            row("steer", "user", "Continue the current inspection."),
            row("a1", "assistant", "Inspection finished.", "reported", approval = "pending"),
            row("u2", "user", "Second question.")
        )
        val projection = TurnStreamProjection(turns, tailActive = true, renderer = adapter)
        assertEquals("a1", projection.hierarchy.finalReplyOf("u1"))
        assertEquals("u1", projection.hierarchy.ownerOf("steer"))
        assertEquals("u2", projection.hierarchy.ownerOf("u2"))
        assertEquals(listOf("u1", "progress", "a1", "u2"), projection.visibleTurns.map { it.id })
    }

    @Test
    fun frozenApprovalAnswerKeepsItsBoundaryWhenTheLivePageNoLongerIncludesIt() {
        val frozen = history("approved")
        val live = frozen.filterNot { it.id == "a1" } + fromWire(row("u3", "user", "New question."))
        val frame = SemanticStreamEngine.frame(live, frozen, away = true, active = true)
        assertEquals(listOf("u1", "a1", "u2", "a2"), frame.displayed.visibleTurns.map { it.id })
        assertEquals("a1", frame.displayed.hierarchy.finalReplyOf("u1"))
        assertEquals("a2", frame.displayed.hierarchy.finalReplyOf("u2"))
        assertEquals(listOf("p1"), frame.processDetailEntries("a1").map { it.id })
        assertTrue(frame.hiddenUpdates)
    }

    @Test
    fun liveApprovalUpdateStaysAtTheFrozenReplySlotAfterAPageStartsMidTurn() {
        val frozen = history("pending")
        val live = history("approved").dropWhile { it.id != "a1" }
        val frame = SemanticStreamEngine.frame(live, frozen, away = true, active = false)
        val displayed = frame.displayed.visibleTurns
        assertEquals(listOf("u1", "a1", "u2", "a2"), displayed.map { it.id })
        assertEquals(StreamApprovalState.APPROVED, displayed.single { it.id == "a1" }.streamApprovalState())
        assertEquals("a1", frame.displayed.hierarchy.finalReplyOf("u1"))
        assertEquals("a2", frame.displayed.hierarchy.finalReplyOf("u2"))
        assertFalse(frame.hiddenUpdates)
    }

    private fun history(approval: String) = fromWire(
        row("u1", "user", "First question."),
        row("p1", "assistant", "Checking.", "commentary"),
        row("a1", "assistant", "First answer.", approval = approval),
        row("u2", "user", "Second question."),
        row("a2", "assistant", "Second answer.", "final_answer")
    )

    private fun fromWire(vararg messages: JSONObject): List<PocketModels.TurnNode> =
        PocketModels.buildMapFromMessages("codex:approval-history", messages.toList()).turns

    private fun row(
        id: String,
        role: String,
        text: String,
        phase: String? = null,
        approval: String? = null,
        status: String = "final",
    ) = JSONObject().put("id", id).put("role", role).put("text", text).put("status", status)
        .put("createdAt", "2026-12-04T08:00:00Z")
        .put("meta", JSONObject().apply {
            phase?.let { put("phase", it) }
            approval?.let { put("approval", it) }
        })
}
