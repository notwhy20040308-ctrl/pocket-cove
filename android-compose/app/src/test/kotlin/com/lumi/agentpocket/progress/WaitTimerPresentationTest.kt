package com.lumi.agentpocket

import com.lumi.agentpocket.RunProgressModels.WaitTimerItem
import com.lumi.agentpocket.RunProgressModels.RunProgressSnapshot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WaitTimerPresentationTest {
    private val start = "2026-12-29T00:00:00Z"
    private val end = "2026-12-29T00:05:00Z"
    private val now = 1798502400000L
    private val sleep = WaitTimerItem("a", "sleep", "codex.sleep", "Rest", start, 300000L, end, true, "input")
    private val snapshot = RunProgressSnapshot(status = "idle", lastEventAt = start, waitTimers = listOf(sleep))

    @Test fun roundTripAndAuthoritativeClear() {
        val cron = WaitTimerItem("b", "cron", "antigravity.schedule", "Report", start, cronExpression = "*/5 * * * *")
        val original = snapshot.copy(waitTimers = listOf(cron, sleep))
        val parsed = RunProgressModels.parseProgressJson(JSONObject(RunProgressModels.toJson(original).toString()))
        assertEquals(original.waitTimers, parsed.waitTimers)
        assertEquals(sleep, parsed.primaryWaitTimer)
        assertTrue(RunProgressModels.hasActiveCountdownTimer(parsed))
        assertTrue(RunProgressModels.parseProgressJson(JSONObject("""{"schemaVersion":2,"status":"idle"}"""), existing = parsed).waitTimers.isEmpty())
        assertNull(cron.countdown(now, "", "", "due"))
    }

    @Test fun roundsUpAndStopsAtZero() {
        assertEquals("05:00", RunProgressModels.formatRemainingMmSs(end, now))
        assertEquals("1:05:00", RunProgressModels.formatRemainingMmSs(end, now - 3600000))
        assertEquals("00:01", RunProgressModels.formatRemainingMmSs(end, now + 299999))
        assertFalse(RunProgressModels.isTimerDueNow(end, now + 299999))
        assertTrue(RunProgressModels.isTimerDueNow(end, now + 300000))
        assertEquals("", RunProgressModels.formatRemainingMmSs(end, now + 300001))
    }

    @Test fun realRemainingBounds() {
        assertEquals(1f, RunProgressModels.remainingProgressFraction(start, end, now - 100))
        assertEquals(.5f, RunProgressModels.remainingProgressFraction(start, end, now + 150000))
        assertEquals(0f, RunProgressModels.remainingProgressFraction(start, end, now + 300001))
        assertNull(RunProgressModels.remainingProgressFraction(end, end, now))
        assertNull(RunProgressModels.remainingProgressFraction(start, null, now))
    }

    @Test fun onlyActiveUnexpiredWaitSuppressesStaleness() {
        val later = now + 120000
        assertTrue(snapshot.copy(waitTimers = emptyList()).staleDuringRun(later))
        assertFalse(snapshot.staleDuringRun(later))
        assertTrue(snapshot.staleDuringRun(now + 300000))
        assertTrue(snapshot.copy(waitTimers = listOf(sleep.copy(state = "interrupted"))).staleDuringRun(later))
    }

    @Test fun idleCountdownProjectsBothHeaders() {
        assertEquals(RuntimeCountdown("休眠 02:30", "剩余 02:30", .5f),
            snapshot.primaryWaitTimer?.countdown(now + 150000, "休眠", "剩余", "即将唤醒"))
        val wait = sleep.copy(kind = "wait_agent", source = "codex.wait_agent")
        assertEquals("≤ 05:00", wait.countdown(now, "", "", "due")?.compact)
        assertEquals("≤ 05:00", wait.countdown(now, "", "", "due")?.badge)
        assertEquals(RuntimeCountdown("due", "due", 0f), wait.countdown(now + 300000, "", "", "due"))
        assertNull(wait.copy(state = "completed").countdown(now, "", "", "due"))
    }

    @Test fun idleSnapshotKeepsScheduleWithoutBackgroundCountAndClearsItOnNextFrame() {
        val session = PocketModels.SessionItem().apply {
            id = "antigravity:abc"
            agent = "antigravity"
            status = "idle"
        }
        fun hydrate(state: AgentPocketUiState, progress: RunProgressModels.RunProgressSnapshot) =
            applySessionSnapshotMetadata(
                state, session.id, JSONObject().put("status", "idle"), null,
                RunProgressModels.toJson(progress), session
            )
        val schedule = sleep.copy(kind = "timer", source = "antigravity.schedule")
        val progress = snapshot.copy(sessionId = session.id, waitTimers = listOf(schedule))
        val idle = hydrate(AgentPocketUiState(activeSession = session, chatStatus = "idle"), progress)
        assertEquals("idle", idle.chatStatus)
        assertEquals(schedule, idle.runProgress?.primaryWaitTimer)
        assertNull(hydrate(idle, progress.copy(waitTimers = emptyList())).runProgress)
    }

    @Test fun idleStreamRetainsTimerUntilCancelledOrCleared() {
        val session = PocketModels.SessionItem().apply {
            id = "antigravity:live"
            agent = "antigravity"
            status = "idle"
        }
        val schedule = sleep.copy(kind = "timer", source = "antigravity.schedule")
        val progress = snapshot.copy(sessionId = session.id, waitTimers = listOf(schedule))
        fun frame(state: AgentPocketUiState, value: RunProgressModels.RunProgressSnapshot) =
            SessionStreamEventProcessor.applyProgressEventState(state, session.id, RunProgressModels.toJson(value)).state
        fun status(state: AgentPocketUiState, value: String) =
            SessionStreamEventProcessor.applyStatusEventState(state, session.id, JSONObject().put("status", value)).state

        val first = frame(AgentPocketUiState(activeSession = session, chatStatus = "idle"), progress)
        assertEquals(schedule, first.runProgress?.primaryWaitTimer)
        val idle = status(first, "idle")
        assertEquals(schedule, idle.runProgress?.primaryWaitTimer)
        assertNull(status(idle, "cancelled").runProgress?.primaryWaitTimer)
        assertNull(frame(idle, progress.copy(waitTimers = emptyList())).runProgress?.primaryWaitTimer)
    }
}
