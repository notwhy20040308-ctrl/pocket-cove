package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ConnectionStateMachineTest {

    // -------------------------------------------------------------------------
    // 1. connectionGeneration & requestSequence monotonic guard
    // -------------------------------------------------------------------------

    @Test
    fun directoryEpochGuard_rejectsOlderSequenceAfterNewerCommits() {
        val guard = ConnectionEpochGuard()
        val req1 = guard.captureToken()
        val req2 = guard.captureToken()

        assertEquals(req1.generation, req2.generation)
        assertTrue(req2.sequence > req1.sequence)

        // Out-of-order: req2 finishes and commits first
        assertTrue(guard.tryCommit(req2))
        assertEquals(req2.sequence, guard.lastCommittedSequence())

        // Stale req1 arrives later -> must be rejected
        assertFalse(guard.isCurrent(req1))
        assertFalse(guard.tryCommit(req1))

        // Newer req3 succeeds
        val req3 = guard.captureToken()
        assertTrue(guard.isCurrent(req3))
        assertTrue(guard.tryCommit(req3))
    }

    @Test
    fun directoryEpochGuard_rejectsPreRouteSwitchResponsesImmediately() {
        val guard = ConnectionEpochGuard()
        val beforeSwitch = guard.captureToken()
        assertTrue(guard.isCurrent(beforeSwitch))

        val nextGen = guard.bumpGeneration()
        assertEquals(beforeSwitch.generation + 1L, nextGen)

        // Even before any new-generation request commits, pre-switch token is rejected
        assertFalse(guard.isCurrent(beforeSwitch))
        assertFalse(guard.tryCommit(beforeSwitch))

        val afterSwitch = guard.captureToken()
        assertEquals(nextGen, afterSwitch.generation)
        assertTrue(guard.tryCommit(afterSwitch))
    }

    @Test
    fun sessionRequestGuard_rejectsStaleConnectionOrChatGenerationAndOutOfOrderSeq() {
        val guard = SessionRequestGuard()
        val t1 = guard.capture(connectionGeneration = 1L, chatGeneration = 1L)
        val t2 = guard.capture(connectionGeneration = 1L, chatGeneration = 1L)

        // Out-of-order within same generation
        assertTrue(guard.tryCommit(t2, currentConnGen = 1L, currentChatGen = 1L))
        assertFalse(guard.isCurrent(t1, currentConnGen = 1L, currentChatGen = 1L))
        assertFalse(guard.tryCommit(t1, currentConnGen = 1L, currentChatGen = 1L))

        // Same-SID reopen bumps chatGeneration -> old token rejected
        val t3 = guard.capture(connectionGeneration = 1L, chatGeneration = 2L)
        assertFalse(guard.tryCommit(t2, currentConnGen = 1L, currentChatGen = 2L))
        assertTrue(guard.tryCommit(t3, currentConnGen = 1L, currentChatGen = 2L))

        // Backgrounding bumps connectionGeneration -> in-flight chat token rejected
        val t4 = guard.capture(connectionGeneration = 1L, chatGeneration = 2L)
        assertFalse(guard.isCurrent(t4, currentConnGen = 2L, currentChatGen = 2L))
        assertFalse(guard.tryCommit(t4, currentConnGen = 2L, currentChatGen = 2L))
    }

    @Test
    fun connectionScopeId_isolatesGatewaysRoutesAndSanitizesDelimiters() {
        val gwA = WorkbenchDirectoryController.buildConnectionScopeId(gatewayId = "gw-alpha|1")
        val gwB = WorkbenchDirectoryController.buildConnectionScopeId(gatewayId = "gw-beta")
        assertEquals("gw:gw-alpha_1", gwA)
        assertNotEquals(gwA, gwB)
        assertFalse(gwA.contains('|'))

        val lanScope = WorkbenchDirectoryController.buildConnectionScopeId(
            netMode = "lan",
            lanBase = "http://192.168.1.10:8899/"
        )
        val relayScope = WorkbenchDirectoryController.buildConnectionScopeId(
            netMode = "relay",
            relayBase = "https://relay.example.com/"
        )
        assertEquals("lan:http://192.168.1.10:8899", lanScope)
        assertEquals("relay:https://relay.example.com", relayScope)
        assertNotEquals(lanScope, relayScope)
    }

    // -------------------------------------------------------------------------
    // 2. Scoped SSE cursor isolation, source mismatch, 410 recovery & Socket handle
    // -------------------------------------------------------------------------

    @Test
    fun scopedSseCursor_isolatesAcrossGatewaySourceAndSession() {
        val backing = mutableMapOf<String, String>()
        val mgr = ScopedSseCursorManager(
            reader = { backing[it].orEmpty() },
            writer = { k, v -> backing[k] = v }
        )

        val keyA = CursorStoreKey.cursorKey("gw:A", "src-1", "codex:1")
        val keyB = CursorStoreKey.cursorKey("gw:B", "src-1", "codex:1")
        val keySrc2 = CursorStoreKey.cursorKey("gw:A", "src-2", "codex:1")
        val keySid2 = CursorStoreKey.cursorKey("gw:A", "src-1", "codex:2")

        assertEquals("sse_cursor|gw:A|src-1|codex:1", keyA)
        assertEquals(4, setOf(keyA, keyB, keySrc2, keySid2).size)

        mgr.saveCursor("gw:A", "src-1", "codex:1", "evt-100")
        mgr.saveCursor("gw:B", "src-1", "codex:1", "evt-200")
        mgr.saveCursor("gw:A", "src-2", "codex:1", "evt-300")
        mgr.saveCursor("gw:A", "src-1", "codex:2", "evt-400")

        assertEquals("evt-100", mgr.loadCursor("gw:A", "src-1", "codex:1"))
        assertEquals("evt-200", mgr.loadCursor("gw:B", "src-1", "codex:1"))
        assertEquals("evt-300", mgr.loadCursor("gw:A", "src-2", "codex:1"))
        assertEquals("evt-400", mgr.loadCursor("gw:A", "src-1", "codex:2"))
    }

    @Test
    fun scopedSseCursor_clearsOnlyTargetOn410AndBoundsRefreshStorms() {
        val backing = mutableMapOf<String, String>()
        val mgr = ScopedSseCursorManager(
            reader = { backing[it].orEmpty() },
            writer = { k, v -> backing[k] = v },
            maxResetsInWindow = 2,
            resetWindowMs = 15_000L
        )

        mgr.saveCursor("gw:A", "src-1", "codex:1", "evt-50")
        mgr.saveCursor("gw:A", "src-1", "codex:2", "evt-99")
        mgr.saveCursor("gw:B", "src-1", "codex:1", "evt-77")

        val d1 = mgr.onHttp410("gw:A", "codex:1", "src-1", "src-1", nowMs = 1_000L)
        assertTrue(d1.shouldRefreshSnapshot)
        // Target cursor cleared, unrelated session & gateway cursors untouched
        assertEquals("", mgr.loadCursor("gw:A", "src-1", "codex:1"))
        assertEquals("evt-99", mgr.loadCursor("gw:A", "src-1", "codex:2"))
        assertEquals("evt-77", mgr.loadCursor("gw:B", "src-1", "codex:1"))

        val d2 = mgr.onHttp410("gw:A", "codex:1", "src-1", "src-1", nowMs = 2_000L)
        assertTrue(d2.shouldRefreshSnapshot)

        // 3rd reset within 15s window is throttled to prevent infinite 410 loop
        val d3 = mgr.onHttp410("gw:A", "codex:1", "src-1", "src-1", nowMs = 3_000L)
        assertFalse(d3.shouldRefreshSnapshot)

        // Healthy event resets the window budget
        mgr.recordHealthyEvent()
        val d4 = mgr.onHttp410("gw:A", "codex:1", "src-1", "src-1", nowMs = 4_000L)
        assertTrue(d4.shouldRefreshSnapshot)
    }

    @Test
    fun scopedSseCursor_detectsEventSourceMismatchAndDeduplicatesEventIds() {
        val backing = mutableMapOf<String, String>()
        val mgr = ScopedSseCursorManager(
            reader = { backing[it].orEmpty() },
            writer = { k, v -> backing[k] = v },
            maxEventDedupSize = 4
        )
        mgr.saveCursor("gw:A", "src-old", "codex:1", "evt-10")

        // Same source -> not mismatched
        val same = mgr.onSourceObserved("gw:A", "codex:1", "evt-10", "src-old", "src-old")
        assertFalse(same.mismatched)
        assertEquals("evt-10", mgr.loadCursor("gw:A", "src-old", "codex:1"))

        // Event ID dedup
        assertTrue(mgr.recordEventIdIfNew("evt-11"))
        assertFalse(mgr.recordEventIdIfNew("evt-11"))
        assertTrue(mgr.recordEventIdIfNew("")) // empty IDs are not suppressed

        // Source switched while sending old cursor -> mismatch clears stale cursor and switches source
        val changed = mgr.onSourceObserved("gw:A", "codex:1", "evt-11", "src-old", "src-new")
        assertTrue(changed.mismatched)
        assertEquals("src-new", changed.effectiveSourceId)
        assertEquals("", mgr.loadCursor("gw:A", "src-old", "codex:1"))
        assertEquals("src-new", mgr.loadLastSource("gw:A", "codex:1"))
        // Seen event IDs reset on source switch
        assertTrue(mgr.recordEventIdIfNew("evt-11"))
    }

    @Test
    fun streamHandle_closesConnectionAndReaderImmediatelyAndIdempotently() {
        val callOrder = Collections.synchronizedList(mutableListOf<String>())
        val disconnectCount = AtomicInteger(0)
        val firstDisconnectLatch = CountDownLatch(1)
        val secondDisconnectLatch = CountDownLatch(1)
        val readerCloseEnteredLatch = CountDownLatch(1)
        val releaseReaderCloseLatch = CountDownLatch(1)
        val readerClosed = AtomicBoolean(false)

        val fakeConn = object : HttpURLConnection(URL("http://127.0.0.1:8899/stream")) {
            override fun disconnect() {
                callOrder.add("disconnect")
                val count = disconnectCount.incrementAndGet()
                if (count == 1) firstDisconnectLatch.countDown()
                if (count == 2) secondDisconnectLatch.countDown()
            }
            override fun usingProxy(): Boolean = false
            override fun connect() {}
            override fun getHeaderField(name: String?): String? =
                if ("X-Pocket-Event-Source".equals(name, ignoreCase = true)) "src-live-42" else null
        }
        assertEquals("src-live-42", PocketStreamClient.extractEventSourceId(fakeConn))

        val fakeReader = object : BufferedReader(StringReader("data: {}\n\n")) {
            override fun close() {
                callOrder.add("reader.close")
                readerCloseEnteredLatch.countDown()
                // Simulate a blocked BufferedReader.readLine() holding BufferedReader's internal lock
                // for 1500ms so any synchronous reader.close() on caller thread would stall/ANR.
                releaseReaderCloseLatch.await(1500L, TimeUnit.MILLISECONDS)
                readerClosed.set(true)
                super.close()
            }
        }

        val stopFlag = AtomicBoolean(false)
        val handle = PocketStreamClient.StreamHandle(stopFlag)
        handle.attachConnection(fakeConn)
        handle.attachReader(fakeReader)

        assertFalse(handle.isClosed)
        val closeStartNs = System.nanoTime()
        handle.close()
        val closeElapsedMs = (System.nanoTime() - closeStartNs) / 1_000_000L

        // 1. close() returns immediately (< 200ms) even while reader.close() blocks for 1500ms
        assertTrue("Expected non-blocking close() (< 200ms), took ${closeElapsedMs}ms", closeElapsedMs < 200L)
        assertTrue(handle.isClosed)
        assertTrue(stopFlag.get())

        // 2. Background cleanup invokes conn.disconnect() BEFORE reader.close()
        assertTrue("Expected conn.disconnect() on cleanup thread", firstDisconnectLatch.await(2000L, TimeUnit.MILLISECONDS))
        assertTrue("Expected reader.close() on cleanup thread", readerCloseEnteredLatch.await(2000L, TimeUnit.MILLISECONDS))
        val observedOrder = synchronized(callOrder) { callOrder.toList() }
        assertEquals(listOf("disconnect", "reader.close"), observedOrder)
        assertFalse("reader.close() should still be blocked until released", readerClosed.get())

        releaseReaderCloseLatch.countDown()
        assertTrue(PocketStreamClient.StreamHandle.awaitPendingCleanupsForTest(2000L))
        assertTrue(readerClosed.get())
        assertEquals(1, disconnectCount.get())

        // 3. Idempotent second close/cancel does not double-disconnect
        handle.cancel()
        assertTrue(PocketStreamClient.StreamHandle.awaitPendingCleanupsForTest(2000L))
        assertEquals(1, disconnectCount.get())

        // 4. Attaching a late connection to an already-closed handle disconnects it asynchronously
        val lateStartNs = System.nanoTime()
        handle.attachConnection(fakeConn)
        val lateElapsedMs = (System.nanoTime() - lateStartNs) / 1_000_000L
        assertTrue("Expected non-blocking late attachConnection (< 200ms), took ${lateElapsedMs}ms", lateElapsedMs < 200L)
        assertTrue("Expected late attachConnection to disconnect", secondDisconnectLatch.await(2000L, TimeUnit.MILLISECONDS))
        assertTrue(PocketStreamClient.StreamHandle.awaitPendingCleanupsForTest(2000L))
        assertEquals(2, disconnectCount.get())
    }

    // -------------------------------------------------------------------------
    // 3. Model settings concurrency & HTTP 409 preservation
    // -------------------------------------------------------------------------

    @Test
    fun modelSettings_staleGetCannotOverwriteInFlightOrCommittedPatch() {
        val sm = ModelSettingsStateMachine()
        val sid = "codex:session-1"

        // Initial GET succeeds
        val initSeq = sm.beginFetch(sid)
        val initProj = sm.commitFetch(
            sid,
            initSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.3", "medium", "rev-1"),
            preserveConflict = false
        )
        assertTrue(initProj.applied)
        assertEquals("gpt-5.3", initProj.modelId)

        // Slow GET #2 starts before PATCH #3
        val slowGetSeq = sm.beginFetch(sid)
        val patchSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "high")

        // Even while PATCH is still in-flight, slow GET #2 is rejected
        val midGetProj = sm.commitFetch(
            sid,
            slowGetSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.3", "low", "rev-1"),
            preserveConflict = false
        )
        assertFalse(midGetProj.applied)

        // PATCH #3 succeeds
        val patchProj = sm.commitSaveSuccess(
            sid,
            patchSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.4", "high", "rev-2")
        )
        assertTrue(patchProj.applied)
        assertEquals("gpt-5.4", patchProj.modelId)
        assertEquals("high", patchProj.thinking)
        assertEquals("rev-2", patchProj.serverRevision)
        assertNull(patchProj.conflictMessage)

        // Another late GET started before PATCH (same slowGetSeq) still rejected after PATCH commit
        val lateGetProj = sm.commitFetch(
            sid,
            slowGetSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.2", "low", "rev-1"),
            preserveConflict = false
        )
        assertFalse(lateGetProj.applied)
        assertEquals("gpt-5.4", sm.currentServerSnapshot(sid)?.modelId)
        assertEquals("rev-2", sm.currentServerSnapshot(sid)?.revision)
    }

    @Test
    fun modelSettings_409WithServerRevisionUpdatesRevisionAndKeepsUserSelectionAndConflict() {
        val sm = ModelSettingsStateMachine()
        val sid = "codex:session-409"

        val seq1 = sm.beginFetch(sid)
        sm.commitFetch(
            sid,
            seq1,
            ModelSettingsStateMachine.Snapshot("gpt-5.3", "medium", "rev-1"),
            preserveConflict = false
        )

        val staleGetSeq = sm.beginFetch(sid)
        val patchSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "xhigh")

        // 409 carries server's latest revision rev-2 (another client set gpt-5.3-mini/low)
        val conflictMsg = "设置已被其他端更新（409），已保留草稿，请确认后重试"
        val conflictProj = sm.commitSaveConflict(
            sid = sid,
            seq = patchSeq,
            selectedModelId = "gpt-5.4",
            selectedThinking = "xhigh",
            conflictMessage = conflictMsg,
            serverSnapshot = ModelSettingsStateMachine.Snapshot("gpt-5.3-mini", "low", "rev-2"),
            serverRevision = "rev-2"
        )

        assertTrue(conflictProj.applied)
        assertFalse(conflictProj.needsRevisionRefresh)
        // Server revision updated to rev-2, while user's selection & conflict message stay intact
        assertEquals("rev-2", conflictProj.serverRevision)
        assertEquals("gpt-5.3-mini", conflictProj.serverModelId)
        assertEquals("gpt-5.4", conflictProj.modelId)
        assertEquals("xhigh", conflictProj.thinking)
        assertEquals(conflictMsg, conflictProj.conflictMessage)

        // Stale GET started before 409 CANNOT overwrite server revision or wipe conflict marker
        val staleRes = sm.commitFetch(
            sid,
            staleGetSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.3", "medium", "rev-1"),
            preserveConflict = false
        )
        assertFalse(staleRes.applied)
        assertEquals("rev-2", sm.currentServerSnapshot(sid)?.revision)
    }

    @Test
    fun modelSettings_409WithoutRevisionRefreshesRevisionWhilePreservingSelectionAndConflict() {
        val sm = ModelSettingsStateMachine()
        val sid = "codex:session-409-norev"

        val seq1 = sm.beginFetch(sid)
        sm.commitFetch(
            sid,
            seq1,
            ModelSettingsStateMachine.Snapshot("gpt-5.3", "medium", "rev-1"),
            preserveConflict = false
        )

        val patchSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "high")
        val conflictMsg = "设置已被其他端更新（409）"
        val conflictProj = sm.commitSaveConflict(
            sid = sid,
            seq = patchSeq,
            selectedModelId = "gpt-5.4",
            selectedThinking = "high",
            conflictMessage = conflictMsg,
            serverSnapshot = null,
            serverRevision = ""
        )
        assertTrue(conflictProj.applied)
        assertTrue(conflictProj.needsRevisionRefresh)
        assertEquals(conflictMsg, conflictProj.conflictMessage)

        // Conflict-recovery GET returns new server revision rev-3 and remote choice gpt-5.2/low
        val recoveryGetSeq = sm.beginFetch(sid)
        val recoveryProj = sm.commitFetch(
            sid,
            recoveryGetSeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.2", "low", "rev-3"),
            preserveConflict = true
        )
        assertTrue(recoveryProj.applied)
        assertEquals("rev-3", recoveryProj.serverRevision)
        assertEquals("gpt-5.2", recoveryProj.serverModelId)
        // User's pending choice & conflict banner remain preserved!
        assertEquals("gpt-5.4", recoveryProj.modelId)
        assertEquals("high", recoveryProj.thinking)
        assertEquals(conflictMsg, recoveryProj.conflictMessage)

        // Retry PATCH using rev-3 succeeds and clears conflict marker
        val retrySeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "high")
        val retryProj = sm.commitSaveSuccess(
            sid,
            retrySeq,
            ModelSettingsStateMachine.Snapshot("gpt-5.4", "high", "rev-4")
        )
        assertTrue(retryProj.applied)
        assertEquals("rev-4", retryProj.serverRevision)
        assertEquals("gpt-5.4", retryProj.modelId)
        assertNull(retryProj.conflictMessage)
    }

    @Test
    fun modelSettings_sessionsAreIsolated() {
        val sm = ModelSettingsStateMachine()
        val seqA1 = sm.beginFetch("sid-A")
        val seqA2 = sm.beginSave("sid-A", "m-A", "high")
        sm.commitSaveSuccess("sid-A", seqA2, ModelSettingsStateMachine.Snapshot("m-A", "high", "r-A2"))

        val seqB1 = sm.beginFetch("sid-B")
        val resB = sm.commitFetch("sid-B", seqB1, ModelSettingsStateMachine.Snapshot("m-B", "low", "r-B1"), false)
        assertTrue(resB.applied)
        assertEquals("m-B", resB.modelId)

        // Stale GET for A still rejected
        val staleA = sm.commitFetch("sid-A", seqA1, ModelSettingsStateMachine.Snapshot("m-old", "low", "r-A1"), false)
        assertFalse(staleA.applied)
    }

    // -------------------------------------------------------------------------
    // 4. R2 audit regressions: badge thinking splice, model failure/409 snapshot,
    //    SSE eventType|id dedup, attachment guards, receipt 404 & nested op parsing
    // -------------------------------------------------------------------------

    @Test
    fun formatModelSettingsBadge_doesNotSpliceLastExecutionThinkingFromDifferentModel() {
        val options = listOf(
            SessionCapabilities.ModelOption(
                id = "gpt-5.4",
                label = "GPT-5.4",
                thinking = listOf(
                    SessionCapabilities.ThinkingOption("low", "Low"),
                    SessionCapabilities.ThinkingOption("high", "High")
                )
            ),
            SessionCapabilities.ModelOption(
                id = "gpt-5.3",
                label = "GPT-5.3",
                thinking = listOf(
                    SessionCapabilities.ThinkingOption("low", "Low"),
                    SessionCapabilities.ThinkingOption("high", "High")
                )
            )
        )

        // Current model is gpt-5.4 with blank thinking, lastExecution was a DIFFERENT model (gpt-5.3/low).
        // Must NOT splice gpt-5.3's "low" thinking onto GPT-5.4.
        val mismatched = SessionCapabilities.ModelSettingsState(
            sessionId = "codex:1",
            revision = "rev-1",
            scope = "session",
            effective = "next_turn",
            provider = "codex",
            currentModelId = "gpt-5.4",
            currentThinking = "",
            options = options,
            writable = true,
            lastExecution = SessionCapabilities.LastExecutionModel(modelId = "gpt-5.3", thinking = "low")
        )
        assertEquals("GPT-5.4", SessionCapabilities.formatModelSettingsBadge(mismatched))

        // Same model (case-insensitive) -> allowed to fall back to lastExecution.thinking (unified Chinese label).
        val matched = mismatched.copy(
            lastExecution = SessionCapabilities.LastExecutionModel(modelId = "GPT-5.4", thinking = "high")
        )
        assertEquals("GPT-5.4 · 高", SessionCapabilities.formatModelSettingsBadge(matched))

        // Blank currentModelId -> allowed to fall back to lastExecution model + thinking (unified Chinese label).
        val blankCurrent = mismatched.copy(
            currentModelId = "",
            lastExecution = SessionCapabilities.LastExecutionModel(modelId = "gpt-5.3", thinking = "low")
        )
        assertEquals("GPT-5.3 · 低", SessionCapabilities.formatModelSettingsBadge(blankCurrent))
    }

    @Test
    fun modelSettings_failureAnd409NeverOverwriteAuthoritativeServerSnapshotWithDraft() {
        val sm = ModelSettingsStateMachine()
        val sid = "codex:authoritative"

        val initSeq = sm.beginFetch(sid)
        val initProj = sm.commitFetch(
            sid = sid,
            seq = initSeq,
            snapshot = ModelSettingsStateMachine.Snapshot("gpt-5.3", "medium", "rev-1"),
            preserveConflict = false,
            requestConnectionGeneration = 1L,
            currentConnectionGeneration = 1L
        )
        assertTrue(initProj.applied)
        assertEquals("gpt-5.3", sm.currentServerSnapshot(sid)?.modelId)
        assertEquals("medium", sm.currentServerSnapshot(sid)?.thinking)

        // Failed save (e.g. 422/503/network) must leave authoritative server snapshot untouched
        val failSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "xhigh")
        sm.commitSaveFailure(sid, failSeq, requestConnectionGeneration = 1L, currentConnectionGeneration = 1L)
        assertEquals("gpt-5.3", sm.currentServerSnapshot(sid)?.modelId)
        assertEquals("medium", sm.currentServerSnapshot(sid)?.thinking)
        assertEquals("rev-1", sm.currentServerSnapshot(sid)?.revision)

        // 409 with revision-only (no serverSnapshot) updates revision but preserves authoritative server model/thinking
        val conflictSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "xhigh")
        val conflictProj = sm.commitSaveConflict(
            sid = sid,
            seq = conflictSeq,
            selectedModelId = "gpt-5.4",
            selectedThinking = "xhigh",
            conflictMessage = "409 conflict",
            serverSnapshot = null,
            serverRevision = "rev-2",
            requestConnectionGeneration = 1L,
            currentConnectionGeneration = 1L
        )
        assertTrue(conflictProj.applied)
        assertEquals("rev-2", conflictProj.serverRevision)
        assertEquals("gpt-5.3", conflictProj.serverModelId)
        assertEquals("medium", conflictProj.serverThinking)
        assertEquals("gpt-5.3", sm.currentServerSnapshot(sid)?.modelId)
        assertEquals("medium", sm.currentServerSnapshot(sid)?.thinking)

        // Stale connection generation is rejected for both GET and PATCH commits
        val staleGenSeq = sm.beginSave(sid, selectedModelId = "gpt-5.4", selectedThinking = "high")
        val stalePatch = sm.commitSaveSuccess(
            sid = sid,
            seq = staleGenSeq,
            snapshot = ModelSettingsStateMachine.Snapshot("gpt-5.4", "high", "rev-3"),
            requestConnectionGeneration = 1L,
            currentConnectionGeneration = 2L
        )
        assertFalse(stalePatch.applied)
        assertEquals("gpt-5.3", sm.currentServerSnapshot(sid)?.modelId)
    }

    @Test
    fun scopedSseCursor_dedupDistinguishesActivityAndMessageSharingSameCursorId() {
        val backing = mutableMapOf<String, String>()
        val mgr = ScopedSseCursorManager(
            reader = { backing[it].orEmpty() },
            writer = { k, v -> backing[k] = v }
        )

        val activityKey = ScopedSseCursorManager.buildEventDedupKey("activity", "c1")
        val messageKey = ScopedSseCursorManager.buildEventDedupKey("message", "c1")
        assertEquals("activity|c1", activityKey)
        assertEquals("message|c1", messageKey)

        // Both frames sharing resume cursor ID "c1" must pass dedup once
        assertTrue(mgr.recordEventIdIfNew(activityKey))
        assertTrue(mgr.recordEventIdIfNew(messageKey))

        // True duplicates of either eventType+id are suppressed
        assertFalse(mgr.recordEventIdIfNew(activityKey))
        assertFalse(mgr.recordEventIdIfNew(messageKey))
    }

    @Test
    fun attachmentGuards_enforceMaxEightDedupAndBlockFailedAttachments() {
        assertEquals(8, AttachmentController.MAX_ATTACHMENTS_PER_MESSAGE)
        assertTrue(AttachmentController.canAcceptMoreAttachments(7))
        assertFalse(AttachmentController.canAcceptMoreAttachments(8))

        val ready1 = PendingAttachmentItem(name = "a.png", mimeType = "image/png", isImage = true, serverId = "srv-1", state = "ready", uploadProgress = 100)
        val ready1Dup = PendingAttachmentItem(name = "a-copy.png", mimeType = "image/png", isImage = true, serverId = "srv-1", state = "ready", uploadProgress = 100)
        val failed = PendingAttachmentItem(name = "bad.bin", mimeType = "application/octet-stream", isImage = false, serverId = "", state = "error", error = "timeout")

        // Duplicate serverId detection ignores self but catches another item with same serverId
        assertFalse(AttachmentController.hasDuplicateServerId(listOf(ready1), "srv-1", excludingLocalId = ready1.localId))
        assertTrue(AttachmentController.hasDuplicateServerId(listOf(ready1, ready1Dup), "srv-1", excludingLocalId = ready1Dup.localId))

        // Failed attachment blocks submit even when other attachments are ready
        val blockedByError = AttachmentController.validateForSubmit(listOf(ready1, failed))
        assertEquals("存在上传失败的附件，请先重试或移除", blockedByError.blockingError)
        assertTrue(blockedByError.readyAttachments.isEmpty())

        // Ready duplicates by serverId are deduplicated on submit
        val deduped = AttachmentController.validateForSubmit(listOf(ready1, ready1Dup))
        assertNull(deduped.blockingError)
        assertEquals(1, deduped.readyAttachments.size)
        assertEquals("srv-1", deduped.readyAttachments.first().serverId)

        // Exactly 8 unique ready attachments pass; 9 unique ready attachments are blocked
        val eight = (1..8).map { i ->
            PendingAttachmentItem(name = "f$i.txt", mimeType = "text/plain", isImage = false, serverId = "srv-$i", state = "ready", uploadProgress = 100)
        }
        val okEight = AttachmentController.validateForSubmit(eight)
        assertNull(okEight.blockingError)
        assertEquals(8, okEight.readyAttachments.size)

        val nine = eight + PendingAttachmentItem(name = "f9.txt", mimeType = "text/plain", isImage = false, serverId = "srv-9", state = "ready", uploadProgress = 100)
        val tooMany = AttachmentController.validateForSubmit(nine)
        assertEquals("单条消息最多附带 8 个附件", tooMany.blockingError)
    }

    @Test
    fun sendControllerGuards_matchFullSignatureAndParseNestedOperation() {
        // Full signature matching: text + mode + sorted attachmentIds
        val target = SessionSendController.buildSendRequestSignature("hello", "queue", listOf("att-b", "att-a"))
        assertTrue(
            SessionSendController.matchesPendingOperation(
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opText = "hello",
                opMode = "queue",
                opAttachmentIds = listOf("att-a", "att-b"),
                target = target
            )
        )
        assertFalse(
            SessionSendController.matchesPendingOperation(
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opText = "hello",
                opMode = "steer",
                opAttachmentIds = listOf("att-a", "att-b"),
                target = target
            )
        )
        assertFalse(
            SessionSendController.matchesPendingOperation(
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opText = "hello",
                opMode = "queue",
                opAttachmentIds = listOf("att-a"),
                target = target
            )
        )

        // Nested operation parsing reads nested receiptState/status/queueDisposition and never defaults missing to completed
        val nestedParsed = SessionSendController.parseOperationReceiptFields(
            opSessionId = "codex:1",
            opReceiptState = "queued",
            opQueueDisposition = "skipped",
            opReference = "REF-7",
            fallbackState = "uncertain"
        )
        assertEquals("codex:1", nestedParsed.sessionId)
        assertEquals("queued", nestedParsed.state)
        assertEquals("skipped", nestedParsed.queueDisposition)
        assertEquals("REF-7", nestedParsed.reference)

        val missingFields = SessionSendController.parseOperationReceiptFields(fallbackState = "uncertain")
        assertEquals("uncertain", missingFields.state)
        assertNotEquals("completed", missingFields.state)
    }
}
