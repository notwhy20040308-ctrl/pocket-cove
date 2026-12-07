package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StreamPlatformPhaseTest {
    private val renderer = object : PlatformRenderer by GenericFallbackRenderer {
        override val platformId = "survey"
        override val phaseAliases = mapOf("surveying" to StreamMessagePhase.Commentary, "reported" to StreamMessagePhase.FinalAnswer)
    }

    @Test fun oneRegistrationDrivesRowBadgesTurnOwnershipOutlineAndFrozenFrame() {
        val registry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(renderer = renderer)))
        val source = registry.resolve(" SURVEY ").renderer
        val history = listOf(
            node("q1", "user"), node("log", "assistant", "surveying"), node("a1", "assistant", "reported"),
            node("q2", "user"), node("a2", "assistant", "reported")
        )
        val shown = SemanticStreamEngine.frame(history, history, away = true, active = false, renderer = source).displayed
        assertEquals(listOf("q1", "a1", "q2", "a2"), shown.visibleTurns.map { it.id })
        assertEquals("a1", shown.hierarchy.finalReplyOf("q1"))
        assertEquals("q2", shown.hierarchy.ownerOf("q2"))
        assertEquals(listOf("log"), shown.processEntries("a1").map { it.id })
        assertEquals("a1", shown.visibleAnchorId("log", emptySet()))

        val index = HierarchicalOutline(history, null, renderer = source)
        assertEquals("#2", index.headingOf("q2")?.numberLabel)
        assertEquals("1.1", index.headingOf("log")?.numberLabel)
        val notice = source.presentStreamMessage(history[1], false)
        assertEquals(StreamMessagePhase.Commentary, notice.phase)
        assertTrue(notice.badges.any { it.labelRes == R.string.platform_badge_commentary })
        assertEquals(StreamMessagePhase.FinalAnswer, source.presentStreamMessage(history[2], false).phase)
        assertEquals(TurnMessageKind.PENDING_FINAL, node("tail", "assistant", "reported", "streaming").toHierarchyMessage(source).kind)
    }

    @Test fun opaqueNativePhaseCanAlsoBeMappedByExistingMessageInspector() {
        val source = object : PlatformRenderer by GenericFallbackRenderer {
            override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) =
                if (node.meta.optInt("stage") == 1) MessagePlatformPresentation(isCommentaryPhase = true)
                else MessagePlatformPresentation(phase = StreamMessagePhase.FinalAnswer)
        }
        val step = node("step", "assistant", "opaque").apply { meta.put("stage", 1) }
        val answer = node("answer", "assistant").apply { meta.put("stage", 2) }
        assertEquals(TurnMessageKind.COMMENTARY, step.toHierarchyMessage(source).kind)
        assertEquals(TurnMessageKind.FINAL_ANSWER, answer.toHierarchyMessage(source).kind)
    }

    @Test fun textlessNativeEventCanReachAdapterAndApprovalAlwaysComesFromTheHost() {
        val source = object : PlatformRenderer by GenericFallbackRenderer {
            override fun nativeMessagePhase(node: PocketModels.TurnNode) = node.meta?.optString("nativePhase").orEmpty()
            override val phaseAliases = mapOf("observation" to StreamMessagePhase.Commentary, "report" to StreamMessagePhase.FinalAnswer)
            override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) =
                MessagePlatformPresentation(thoughts = node.meta?.optString("fieldObservation").orEmpty())
        }
        fun record(id: String, speaker: String, body: String, metadata: JSONObject = JSONObject()) =
            JSONObject().put("id", id).put("role", speaker).put("text", body).put("status", "final").put("meta", metadata)
        val map = PocketModels.buildMapFromMessages("survey:tidal", listOf(
            record("q", "user", "Measure the tide"),
            record("thinking", "assistant", "", JSONObject().put("nativePhase", "observation").put("fieldObservation", "Instrument is calibrated")),
            record("signoff", "assistant", "", JSONObject().put("approval", "pending")),
            record("wireBookkeeping", "assistant", "", JSONObject().put("privateCursor", 22)),
            record("a", "assistant", "Ready.", JSONObject().put("nativePhase", "report"))
        ))
        val frame = SemanticStreamEngine.frame(map.turns, null, away = false, active = false, renderer = source)
        val folded = frame.displayed
        assertEquals(listOf("q", "signoff", "a"), folded.visibleTurns.map { it.id })
        assertEquals(listOf("thinking"), folded.processEntries("a").map { it.id })
        val thinking = folded.processEntries("a").single()
        assertEquals("Instrument is calibrated", source.presentStreamMessage(thinking, false).thoughts)
        val approval = folded.visibleTurns.single { it.id == "signoff" }
        assertEquals(listOf(R.string.platform_badge_approval_pending), source.presentStreamMessage(approval, false).badges.map { it.labelRes })

        val contradictory = object : PlatformRenderer by source {
            override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) = MessagePlatformPresentation(
                badges = listOf(MessageMetaBadge("", labelRes = R.string.platform_badge_approval_approved))
            )
        }
        assertEquals(listOf(R.string.platform_badge_approval_pending),
            contradictory.presentStreamMessage(approval, false).badges.map { it.labelRes })
    }

    private fun node(key: String, speaker: String, phase: String = "", state: String = "final") =
        PocketModels.TurnNode().apply {
            id = key
            role = speaker
            fullText = key
            shortLabel = key
            status = state
            createdAt = ""
            meta = JSONObject().put("phase", phase)
        }
}
