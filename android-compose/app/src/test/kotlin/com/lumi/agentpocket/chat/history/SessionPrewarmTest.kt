package com.lumi.agentpocket

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class SessionPrewarmTest {

    private fun session(
        id: String,
        status: String = "idle",
        timestampMs: Long = 0L,
        updatedAt: String = "",
        raw: JSONObject? = null
    ): PocketModels.SessionItem = PocketModels.SessionItem().apply {
        this.id = id
        this.status = status
        this.timestampMs = timestampMs
        this.updatedAt = updatedAt
        this.raw = raw
    }

    @Test
    fun selectCandidatesPrioritizesRunningAndStreamingToIdleTransitionsFirst() {
        val sessions = listOf(
            session(id = "idle-newest", status = "idle", timestampMs = 9_000L),
            session(id = "was-running", status = "idle", timestampMs = 1_000L),
            session(id = "was-streaming", status = "idle", timestampMs = 2_500L),
            session(id = "still-running", status = "running", timestampMs = 8_000L)
        )
        val previous = mapOf(
            "idle-newest" to "idle",
            "was-running" to "running",
            "was-streaming" to "streaming",
            "still-running" to "running"
        )

        val selected = SessionPrewarmController.selectCandidates(
            sessions = sessions,
            previousStatuses = previous,
            activeSessionId = null,
            nowMs = 10_000L,
            lastPrewarmedAt = emptyMap()
        )

        assertEquals(
            listOf("was-streaming", "was-running", "idle-newest", "still-running"),
            selected
        )
    }

    @Test
    fun selectCandidatesOrdersByFreshestActivityAcrossTimestampIsoAndRawLastActivity() {
        val sessions = listOf(
            session(
                id = "iso-mid",
                status = "idle",
                timestampMs = 0L,
                updatedAt = "2026-12-04T15:10:00Z"
            ),
            session(
                id = "raw-newest",
                status = "idle",
                timestampMs = 0L,
                raw = JSONObject().put("lastActivity", "2026-12-04T15:20:00Z")
            ),
            session(
                id = "ts-oldest",
                status = "idle",
                timestampMs = PocketModels.parseIsoMs("2026-12-04T15:00:00Z")
            )
        )

        val selected = SessionPrewarmController.selectCandidates(
            sessions = sessions,
            previousStatuses = emptyMap(),
            activeSessionId = null,
            nowMs = 2_000_000_000_000L,
            lastPrewarmedAt = emptyMap()
        )

        assertEquals(listOf("raw-newest", "iso-mid", "ts-oldest"), selected)
    }

    @Test
    fun selectCandidatesEnforcesMaxFourCap() {
        val sessions = (1..7).map { i ->
            session(id = "s-$i", status = "idle", timestampMs = i * 1_000L)
        }
        val previous = mapOf("s-1" to "running")

        val selected = SessionPrewarmController.selectCandidates(
            sessions = sessions,
            previousStatuses = previous,
            activeSessionId = null,
            nowMs = 50_000L,
            lastPrewarmedAt = emptyMap()
        )

        assertEquals(4, selected.size)
        assertEquals(listOf("s-1", "s-7", "s-6", "s-5"), selected)
    }

    @Test
    fun selectCandidatesExcludesActiveFixtureArchivedAndBlankSessions() {
        val sessions = listOf(
            session(id = "active-one", status = "idle", timestampMs = 9_999L),
            session(id = "fixture:partial", status = "idle", timestampMs = 9_500L),
            session(id = "fixture:demo:codex-auth", status = "idle", timestampMs = 9_400L),
            session(id = "archived-status", status = "archived", timestampMs = 9_300L),
            session(
                id = "archived-flag",
                status = "idle",
                timestampMs = 9_200L,
                raw = JSONObject().put("archived", true)
            ),
            session(
                id = "archived-at",
                status = "idle",
                timestampMs = 9_100L,
                raw = JSONObject().put("archivedAt", "2026-12-04T10:00:00Z")
            ),
            session(id = "   ", status = "idle", timestampMs = 9_000L),
            session(id = "valid-live", status = "idle", timestampMs = 1_000L)
        )
        val previous = mapOf("active-one" to "running")

        val selected = SessionPrewarmController.selectCandidates(
            sessions = sessions,
            previousStatuses = previous,
            activeSessionId = "active-one",
            nowMs = 20_000L,
            lastPrewarmedAt = emptyMap()
        )

        assertEquals(listOf("valid-live"), selected)
    }

    @Test
    fun selectCandidatesSkipsSessionsWithinFifteenSecondCooldown() {
        val nowMs = 100_000L
        val sessions = listOf(
            session(id = "within-10s", status = "idle", timestampMs = 99_000L),
            session(id = "within-14999ms", status = "idle", timestampMs = 98_000L),
            session(id = "exact-15s", status = "idle", timestampMs = 97_000L),
            session(id = "expired-30s", status = "idle", timestampMs = 96_000L),
            session(id = "never-warmed", status = "idle", timestampMs = 95_000L)
        )
        val lastPrewarmedAt = mapOf(
            "within-10s" to 90_000L,
            "within-14999ms" to 85_001L,
            "exact-15s" to 85_000L,
            "expired-30s" to 70_000L
        )

        val selected = SessionPrewarmController.selectCandidates(
            sessions = sessions,
            previousStatuses = emptyMap(),
            activeSessionId = null,
            nowMs = nowMs,
            lastPrewarmedAt = lastPrewarmedAt,
            cooldownMs = 15_000L
        )

        assertEquals(listOf("exact-15s", "expired-30s", "never-warmed"), selected)
    }

    @Test
    fun cacheFreshnessHelperSkipsFreshIdleButRefreshesJustCompletedAndStreamingCaches() {
        val freshPayload = JSONObject().apply {
            put("gatewayScope", "gw:test")
            put("savedAtMs", 50_000L)
            put("messages", JSONArray().put(JSONObject().put("id", "m1").put("status", "final").put("timestampMs", 49_000L)))
        }
        assertTrue(
            SessionPrewarmController.isCacheAlreadyFreshForPrewarm(
                cachedMsgs = freshPayload,
                scopeId = "gw:test",
                sessionUpdatedMs = 50_000L,
                justCompleted = false
            )
        )
        assertFalse(
            SessionPrewarmController.isCacheAlreadyFreshForPrewarm(
                cachedMsgs = freshPayload,
                scopeId = "gw:test",
                sessionUpdatedMs = 50_000L,
                justCompleted = true
            )
        )
        assertFalse(
            SessionPrewarmController.isCacheAlreadyFreshForPrewarm(
                cachedMsgs = freshPayload,
                scopeId = "gw:other",
                sessionUpdatedMs = 50_000L,
                justCompleted = false
            )
        )

        val streamingPayload = JSONObject().apply {
            put("gatewayScope", "gw:test")
            put("savedAtMs", 60_000L)
            put("messages", JSONArray().put(JSONObject().put("id", "m1").put("status", "streaming").put("timestampMs", 59_000L)))
        }
        assertFalse(
            SessionPrewarmController.isCacheAlreadyFreshForPrewarm(
                cachedMsgs = streamingPayload,
                scopeId = "gw:test",
                sessionUpdatedMs = 50_000L,
                justCompleted = false
            )
        )
    }

    @Test
    fun schedulePrewarmSkipsOfflineAndOfflineDemoModes() = runBlocking {
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        val controller = SessionPrewarmController(
            scope = this,
            fetchAndCache = { s, _ ->
                fetched.add(s.id)
                true
            },
            ioDispatcher = Dispatchers.IO
        )
        val sessions = listOf(session(id = "s1", status = "idle", timestampMs = 1_000L))

        assertNull(controller.schedulePrewarm(sessions, activeSessionId = null, online = false, offlineDemoMode = false))
        assertNull(controller.schedulePrewarm(sessions, activeSessionId = null, online = true, offlineDemoMode = true))
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun schedulePrewarmRunsSeriallySwallowsErrorsAndBoostsCompletionOnNextRefresh() = runBlocking {
        val clock = AtomicLong(100_000L)
        val fetched = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        var failFirstS2 = true

        val controller = SessionPrewarmController(
            scope = this,
            fetchAndCache = { s, justCompleted ->
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                try {
                    fetched.add(s.id to justCompleted)
                    if (s.id == "s2" && failFirstS2) {
                        failFirstS2 = false
                        throw RuntimeException("simulated transient gateway error")
                    }
                    true
                } finally {
                    inFlight.decrementAndGet()
                }
            },
            nowMs = { clock.get() },
            ioDispatcher = Dispatchers.IO,
            cooldownMs = 15_000L,
            maxCandidates = 4
        )

        // First directory refresh: s2 is freshest idle, s1 is running.
        val firstJob = controller.schedulePrewarm(
            sessions = listOf(
                session(id = "s1", status = "running", timestampMs = 5_000L),
                session(id = "s2", status = "idle", timestampMs = 9_000L)
            ),
            activeSessionId = null,
            online = true,
            offlineDemoMode = false
        )
        assertNotNull(firstJob)
        withTimeout(5_000L) { firstJob!!.join() }

        // Both attempted serially despite s2 throwing; error was swallowed.
        assertEquals(1, maxConcurrent.get())
        assertEquals(listOf("s2" to false, "s1" to false), fetched.toList())

        // Immediate second refresh within 15s cooldown: both skipped.
        clock.addAndGet(5_000L)
        val cooldownJob = controller.schedulePrewarm(
            sessions = listOf(
                session(id = "s1", status = "running", timestampMs = 6_000L),
                session(id = "s2", status = "idle", timestampMs = 9_000L)
            ),
            activeSessionId = null,
            online = true,
            offlineDemoMode = false
        )
        assertNull(cooldownJob)

        // After 15s cooldown, s1 transitions running -> idle with older timestamp than s2: s1 goes FIRST.
        clock.addAndGet(15_000L)
        fetched.clear()
        val transitionJob = controller.schedulePrewarm(
            sessions = listOf(
                session(id = "s1", status = "idle", timestampMs = 7_000L),
                session(id = "s2", status = "idle", timestampMs = 12_000L)
            ),
            activeSessionId = null,
            online = true,
            offlineDemoMode = false
        )
        assertNotNull(transitionJob)
        withTimeout(5_000L) { transitionJob!!.join() }

        assertEquals(listOf("s1" to true, "s2" to false), fetched.toList())
    }

    @Test
    fun cancelForForegroundImmediatelyCancelsActivePrewarmAndDoesNotLockCooldown() = runBlocking {
        val clock = AtomicLong(200_000L)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val startedIds = Collections.synchronizedList(mutableListOf<String>())

        val controller = SessionPrewarmController(
            scope = this,
            fetchAndCache = { s, _ ->
                startedIds.add(s.id)
                if (s.id == "s1") {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
                true
            },
            nowMs = { clock.get() },
            ioDispatcher = Dispatchers.IO,
            cooldownMs = 15_000L,
            maxCandidates = 4
        )

        val sessions = listOf(
            session(id = "s1", status = "idle", timestampMs = 4_000L),
            session(id = "s2", status = "idle", timestampMs = 3_000L),
            session(id = "s3", status = "idle", timestampMs = 2_000L)
        )

        val job = controller.schedulePrewarm(
            sessions = sessions,
            activeSessionId = null,
            online = true,
            offlineDemoMode = false
        )
        assertNotNull(job)

        withTimeout(5_000L) { firstStarted.await() }
        assertTrue(controller.isPrewarmActive())

        controller.cancelForForeground()
        withTimeout(5_000L) { job!!.join() }

        assertTrue(job!!.isCancelled)
        assertFalse(controller.isPrewarmActive())
        assertEquals(listOf("s1"), startedIds.toList())

        // Because s1 was cancelled before completing, it was not locked into cooldown.
        releaseFirst.complete(Unit)
        startedIds.clear()
        val retryJob = controller.schedulePrewarm(
            sessions = sessions,
            activeSessionId = null,
            online = true,
            offlineDemoMode = false
        )
        assertNotNull(retryJob)
        withTimeout(5_000L) { retryJob!!.join() }
        assertEquals(listOf("s1", "s2", "s3"), startedIds.toList())
    }
}
