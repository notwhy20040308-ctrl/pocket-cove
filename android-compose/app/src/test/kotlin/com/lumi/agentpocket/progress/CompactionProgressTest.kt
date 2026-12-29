package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class CompactionProgressTest {
    private val start = "2026-12-29T12:00:00Z"
    private val active = RunProgressModels.CompactionState("active", eventId = "e", startedAt = start)
    private val progress = RunProgressModels.RunProgressSnapshot(
        status = "idle", compaction = active, lastEventAt = start, sessionId = "s"
    )

    @Test fun countdownTicksKeepTheirContentIdentity() {
        assertEquals(runtimeTransitionKey("01:00", "a"), runtimeTransitionKey("00:59", "a"))
        assertNotEquals(runtimeTransitionKey("01:00", "a"), runtimeTransitionKey("01:00", "b"))
        assertNotEquals(runtimeTransitionKey("Running", null), runtimeTransitionKey("Waiting", null))
        assertNotEquals(runtimeTransitionKey("01:00", null), runtimeTransitionKey("01:00", "a"))
    }

    @Test fun staleWaitReturnsAtThreeMinutes() {
        val now = PocketModels.parseIsoMs(start)
        assertFalse(progress.staleDuringRun(now + 179999))
        assertTrue(progress.staleDuringRun(now + 180000))
        assertTrue(progress.copy(compaction = active.copy(state = "completed")).staleDuringRun(now + 179999))
    }

    @Test fun idleStreamReplacesMetricsWithoutRestartingRun() {
        val session = PocketModels.SessionItem().apply { id = "s"; agent = "codex"; status = "idle" }
        fun frame(state: AgentPocketUiState, event: RunProgressModels.CompactionState?) =
            SessionStreamEventProcessor.applyProgressEventState(state, session.id,
                RunProgressModels.toJson(progress.copy(compaction = event))).state
        val bareIdle = AgentPocketUiState(activeSession = session, chatStatus = "idle")
        val shortFrame = SessionStreamEventProcessor.applyProgressEventState(bareIdle, session.id,
            RunProgressModels.toJson(progress).apply { remove("status") }).state
        assertEquals("idle", shortFrame.chatStatus)
        assertTrue(shortFrame.runProgress!!.isCompacting)
        val first = frame(AgentPocketUiState(activeSession = session, chatStatus = "idle"), active)
        assertTrue(first.runProgress!!.isCompacting)
        val done = active.copy(state = "completed", completedAt = "2026-12-29T12:01:00Z")
        val idle = frame(first, done)
        val formerlyRunning = frame(first.copy(chatStatus = "running"), done)
        assertNull(formerlyRunning.runProgress)
        assertEquals("idle", formerlyRunning.chatStatus)
        assertNull(idle.runProgress)
        assertEquals("idle", idle.chatStatus)
        assertEquals("", idle.recentCompaction?.formatReductionDelta())
        val late = frame(idle, done.copy(beforeTokens = 800, afterTokens = 123))
        assertEquals("800 → 123", late.recentCompaction?.formatReductionDelta())
        assertEquals(done.eventKey("s"), late.recentCompaction?.eventKey("s"))
        assertNull(frame(late, active).runProgress)
        assertNull(frame(late, null).recentCompaction)
    }
}
