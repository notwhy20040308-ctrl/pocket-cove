package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class SlashCommandControllerTest {
    private val cmd = SlashCommand("session.compact", "compact", "Compact", kind = "rpc_action", revision = "r1")
    private val intent = SlashIntent.create("s", SlashSnapshot("scope", "r1", "tag", listOf(cmd)), cmd, "")
    private val active = RunProgressModels.CompactionState("active", eventId = "x", startedAt = "2026-12-29T12:00:00Z")
    private val done = active.copy(state = "completed", completedAt = "2026-12-29T12:01:00Z")
    private val start = PocketModels.parseIsoMs(active.startedAt)
    private val base = SlashSessionSignal(sessionId = "s", nowMs = start, compactionCount = 3, currentTurnId = "t1")
    private val accepted = SlashReceipt(intent, "", SlashReceipt.Mode.ACCEPTED, baseline = base, acceptedAtMs = start)

    private fun next(row: SlashReceipt, sig: SlashSessionSignal) =
        (reconcileAcceptedSlashReceipt(row, sig) as SlashReceiptReconcile.Update).receipt

    @Test fun oldEventAndLateMetricNeverComplete() {
        val prior = done.copy(startedAt = "", completedAt = "2026-12-29T11:59:59Z")
        val incoming = base.copy(compaction = prior, compactionCount = 4, contextOccupancyPercent = 3.0)
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(accepted, incoming))
        val retry = accepted.copy(baseline = base.copy(compaction = prior))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(retry, incoming.copy(compaction = done)))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(accepted, base.copy(lastCompactedAt = prior.completedAt)))
        assertEquals(SlashReceipt.Mode.COMPLETED, next(accepted, base.copy(lastCompactedAt = done.completedAt)).mode)
        assertEquals(SlashReceiptReconcile.Dismiss, reconcileAcceptedSlashReceipt(accepted, base.copy(justSentNonce = 1)))
    }

    @Test fun returningWatchdogCannotUnregisterItsReplacement() = runBlocking {
        val jobs = mutableMapOf<String, Job>()
        val scope = CoroutineScope(coroutineContext + Dispatchers.Unconfined)
        val gate = CompletableDeferred<Unit>()
        jobs.scheduleReceiptTimer(scope, "s") {
            jobs.scheduleReceiptTimer(scope, "s") { gate.await() }
        }
        assertTrue(jobs["s"]?.isActive == true)
        gate.complete(Unit)
        assertTrue(jobs.isEmpty())
    }

    @Test fun activeWatchdogExtendsOnceAndExpiresAtAbsoluteDeadline() {
        val signal = base.copy(compaction = active, currentTurnId = "t2")
        val live = next(accepted, signal)
        assertEquals(300000L, live.compactTimeoutMs())
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(live, signal.copy(nowMs = start + 120000)))
        assertEquals(SlashReceipt.Mode.CHECK, next(live, signal.copy(nowMs = start + 300000)).mode)
        assertEquals(SlashReceipt.Mode.CHECK, next(live, signal.copy(nowMs = start + 120000, compaction = null)).mode)
        assertEquals(SlashReceipt.Mode.FINISHED, next(live, signal.copy(chatStatus = "error")).mode)
        assertEquals(SlashReceipt.Mode.FINISHED, next(live, signal.copy(compaction = done.copy(state = "failed"))).mode)
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(live, signal.copy(compaction = done, currentTurnId = "t3")))
    }

    @Test fun serverClockAndSessionBoundariesKeepOldCompletionsOut() {
        val offset = accepted.copy(acceptedAtMs = start + 5000, serverAcceptedMs = start)
        val direct = done.copy(completedAt = active.startedAt)
        assertEquals(SlashReceipt.Mode.COMPLETED, next(offset, base.copy(compaction = direct)).mode)
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(offset, base.copy(sessionId = "elsewhere", compaction = direct)))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(offset, base.copy(compaction = direct.copy(trigger = "auto"))))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(offset, base.copy(
            compaction = direct.copy(startedAt = "", completedAt = "2026-12-29T11:59:59Z"))))
    }

    @Test fun sameEventEnrichesCompletionExactlyOnce() {
        val completed = next(accepted, base.copy(compaction = done))
        val late = base.copy(compaction = done.copy(beforePercent = 87.0, afterPercent = 12.0))
        val updated = next(completed, late)
        assertEquals(SlashReceipt.Mode.COMPLETED, updated.mode)
        assertTrue(updated.message.contains("87% → 12%"))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(updated, late))
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(updated, base.copy(compaction = done)))
    }

    @Test fun stripSuppressionNeedsBothVisibleBarAndActiveState() {
        for (mode in SlashReceipt.Mode.entries) for (active in listOf(false, true)) for (visible in listOf(false, true)) {
            assertEquals(mode == SlashReceipt.Mode.ACCEPTED && active && visible,
                accepted.copy(mode = mode).hideCompactStrip(active, visible))
        }
    }
}
