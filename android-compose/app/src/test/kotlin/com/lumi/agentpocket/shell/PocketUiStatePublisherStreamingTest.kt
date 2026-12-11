package com.lumi.agentpocket

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketUiStatePublisherStreamingTest {

    @Test
    fun rapidStreamingMapDeltasEmitOnlyChatStreamSliceAndSkipSessionReprojection() = runBlocking {
        val session = sessionFixture(id = "codex:hot-stream", agent = "codex", status = "streaming")
        val initialMap = mapFixture(sessionId = session.id, text = "chunk-0")
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "streaming",
                mapData = initialMap,
                connMeta = connectionFixture(online = true, stale = false),
            )
        )

        val counts = SliceCounters()
        val jobs = counts.collectAll(this, publisher)
        counts.reset()

        val initialSessionProjection = publisher.chatStreamSlice.value.activeSession
        val initialRevision = publisher.value.turnWriteRevision
        var lastMap = initialMap

        repeat(50) { idx ->
            val nextMap = mapFixture(sessionId = session.id, text = "chunk-${idx + 1}")
            lastMap = nextMap
            publisher.publishStreamMapDelta { nextMap }
        }
        // Null transform and same-reference mapData must both be silent no-ops.
        publisher.publishStreamMapDelta { null }
        publisher.publishStreamMapDelta { it.mapData }

        jobs.forEach { it.cancel() }

        assertEquals(50, counts.chatStream)
        assertEquals(0, counts.directory)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)
        assertSame(lastMap, publisher.value.mapData)
        assertSame(lastMap, publisher.chatStreamSlice.value.mapData)
        assertSame(
            "Fast path must update mapData on existing ChatStreamSlice without re-projecting activeSession",
            initialSessionProjection,
            publisher.chatStreamSlice.value.activeSession,
        )
        assertEquals(initialRevision, publisher.value.turnWriteRevision)
    }

    @Test
    fun firstStreamingDeltaTransitionsChatStatusViaFullPublish() = runBlocking {
        val session = sessionFixture(id = "codex:first-frame", agent = "codex", status = "idle").apply {
            capabilities.add("steer")
        }
        val initialMap = mapFixture(sessionId = session.id, text = "")
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "idle",
                mapData = initialMap,
                connMeta = connectionFixture(online = true, stale = false),
            )
        )

        val counts = SliceCounters()
        val jobs = counts.collectAll(this, publisher)
        counts.reset()

        val firstFrameMap = mapFixture(sessionId = session.id, text = "Hello")
        publisher.publishStreamMapDelta { firstFrameMap }

        jobs.forEach { it.cancel() }

        assertEquals("streaming", publisher.value.chatStatus)
        assertEquals("streaming", publisher.chatStreamSlice.value.chatStatus)
        assertEquals(1L, publisher.value.turnWriteRevision)
        assertEquals(1, counts.chatStream)
        assertEquals(1, counts.composer)
        assertEquals(0, counts.directory)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)
    }

    @Test
    fun aiStudioNativeWritesTrackingAndRevocationHoldAcrossStreamingMapDeltas() = runBlocking {
        val sessionId = "aistudio:stream-native"
        val session = sessionFixture(id = sessionId, agent = "aistudio", status = "streaming")
        val initialMap = aiStudioHistory(
            sessionId,
            aiStudioRecord(id = "answer-1", index = 7, actions = listOf("edit", "delete", "rerun")),
            aiStudioRecord(id = "tail-2", index = 8, text = "Draft", status = "streaming", actions = emptyList()),
        )
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "streaming",
                chatOpenNonce = 4L,
                mapData = initialMap,
                connMeta = connectionFixture(online = true, stale = false),
            )
        )

        val deleteProof = trackAiStudioWrite(publisher, sessionId, "answer-1", RemoteTurnAction.DELETE)
        val initialPublication = publisher.value.nativeTurnWrites

        val counts = SliceCounters()
        val jobs = counts.collectAll(this, publisher)
        counts.reset()

        // 1. Benign streaming tail delta preserves target row and native write grant.
        val benignDelta = aiStudioHistory(
            sessionId,
            aiStudioRecord(id = "answer-1", index = 7, actions = listOf("edit", "delete", "rerun")),
            aiStudioRecord(id = "tail-2", index = 8, text = "Draft growing...", status = "streaming", actions = emptyList()),
        )
        publisher.publishStreamMapDelta { benignDelta }

        assertNull(deleteProof.revokedReason)
        assertSame(initialPublication, publisher.value.nativeTurnWrites)
        assertSame(initialPublication, publisher.chatStreamSlice.value.nativeTurnWrites)
        assertEquals(1, counts.chatStream)
        assertEquals(0, counts.directory)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        // 2. Streaming delta withdrawing DELETE revokes the authorization and rotates publication.
        val withdrawnDelta = aiStudioHistory(
            sessionId,
            aiStudioRecord(id = "answer-1", index = 7, actions = listOf("edit", "rerun")),
            aiStudioRecord(id = "tail-2", index = 8, text = "Draft growing more...", status = "streaming", actions = emptyList()),
        )
        publisher.publishStreamMapDelta { withdrawnDelta }

        assertEquals(RemoteTurnBlock.WITHDRAWN, deleteProof.revokedReason)
        assertNotSame(initialPublication, publisher.value.nativeTurnWrites)
        assertSame(publisher.value.nativeTurnWrites, publisher.chatStreamSlice.value.nativeTurnWrites)
        assertEquals(2, counts.chatStream)
        assertEquals(0, counts.directory)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        // 3. Tracking EDIT and then replacing the target row via streaming delta revokes as CHANGED.
        val editProof = trackAiStudioWrite(publisher, sessionId, "answer-1", RemoteTurnAction.EDIT)
        val afterWithdrawPub = publisher.value.nativeTurnWrites
        val replacedDelta = aiStudioHistory(
            sessionId,
            aiStudioRecord(id = "replacement-row", index = 7, actions = listOf("edit", "rerun")),
            aiStudioRecord(id = "tail-2", index = 8, text = "Draft final", status = "streaming", actions = emptyList()),
        )
        publisher.publishStreamMapDelta { replacedDelta }

        jobs.forEach { it.cancel() }

        assertEquals(RemoteTurnBlock.CHANGED, editProof.revokedReason)
        assertNotSame(afterWithdrawPub, publisher.value.nativeTurnWrites)
        assertSame(publisher.value.nativeTurnWrites, publisher.chatStreamSlice.value.nativeTurnWrites)
        assertEquals(3, counts.chatStream)
        assertEquals(0, counts.directory)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)
    }

    @Test
    fun reentrantPublishDuringStreamingFastPathConvergesAllSlices() = runBlocking {
        val session = sessionFixture(id = "codex:reentrant-fast", agent = "codex", status = "streaming")
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "streaming",
                rttMs = 10L,
                nightMode = false,
                telemetryLabel = "0字/s",
                sessionTelemetryAgentScope = "all",
                mapData = mapFixture(sessionId = session.id, text = "v0"),
                connMeta = connectionFixture(online = true, stale = false),
            )
        )

        val deltaMap = mapFixture(sessionId = session.id, text = "v1-trigger")
        var triggered = false
        val job = launchUndispatched {
            publisher.chatStreamSlice.collect { slice ->
                if (!triggered && slice.mapData === deltaMap) {
                    triggered = true
                    publisher.value = publisher.value.copy(
                        chatStatus = "idle",
                        rttMs = 99L,
                        activeDraft = WorkbenchModels.SessionDraft(sessionId = session.id, text = "reentrant-draft"),
                        telemetryLabel = "88字/s",
                        nightMode = true,
                        sessionTelemetryAgentScope = "subagents",
                    )
                }
            }
        }

        publisher.publishStreamMapDelta { deltaMap }
        job.cancel()

        assertTrue(triggered)
        assertEquals("idle", publisher.chatStreamSlice.value.chatStatus)
        assertEquals(99L, publisher.directorySlice.value.rttMs)
        assertEquals("reentrant-draft", publisher.composerSlice.value.activeDraft.text)
        assertEquals("88字/s", publisher.runProgressSlice.value.telemetryLabel)
        assertEquals(true, publisher.chromeSettingsSlice.value.nightMode)
        assertEquals("subagents", publisher.modalsHubSlice.value.sessionTelemetryAgentScope)
    }

    @Test
    fun normalNonMapDataUpdatesFanOutToExactAffectedSlicesAfterStreamingDeltas() = runBlocking {
        val session = sessionFixture(id = "codex:mixed-updates", agent = "codex", status = "streaming")
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "streaming",
                rttMs = 12L,
                nightMode = false,
                telemetryLabel = "10字/s",
                sessionTelemetryAgentScope = "all",
                mapData = mapFixture(sessionId = session.id, text = "start"),
                connMeta = connectionFixture(online = true, stale = false),
            )
        )

        // Warm up with streaming fast-path deltas first.
        publisher.publishStreamMapDelta { mapFixture(sessionId = session.id, text = "delta-1") }
        publisher.publishStreamMapDelta { mapFixture(sessionId = session.id, text = "delta-2") }

        val counts = SliceCounters()
        val jobs = counts.collectAll(this, publisher)
        counts.reset()

        publisher.update { it.copy(rttMs = 45L) }
        assertEquals(1, counts.directory)
        assertEquals(0, counts.chatStream)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        counts.reset()
        publisher.update { it.copy(activeDraft = WorkbenchModels.SessionDraft(sessionId = session.id, text = "hi")) }
        assertEquals(0, counts.directory)
        assertEquals(0, counts.chatStream)
        assertEquals(1, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        counts.reset()
        publisher.update { it.copy(telemetryLabel = "55字/s") }
        assertEquals(0, counts.directory)
        assertEquals(0, counts.chatStream)
        assertEquals(0, counts.composer)
        assertEquals(1, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        counts.reset()
        publisher.update { it.copy(nightMode = true) }
        assertEquals(0, counts.directory)
        assertEquals(0, counts.chatStream)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(1, counts.chromeSettings)
        assertEquals(0, counts.modalsHub)

        counts.reset()
        publisher.update { it.copy(sessionTelemetryAgentScope = "primary") }
        assertEquals(0, counts.directory)
        assertEquals(0, counts.chatStream)
        assertEquals(0, counts.composer)
        assertEquals(0, counts.runProgress)
        assertEquals(0, counts.chromeSettings)
        assertEquals(1, counts.modalsHub)

        jobs.forEach { it.cancel() }
    }

    private class SliceCounters {
        var directory = 0
        var chatStream = 0
        var composer = 0
        var runProgress = 0
        var chromeSettings = 0
        var modalsHub = 0

        fun collectAll(scope: CoroutineScope, publisher: PocketUiStatePublisher) = listOf(
            scope.launchUndispatched { publisher.directorySlice.collect { directory++ } },
            scope.launchUndispatched { publisher.chatStreamSlice.collect { chatStream++ } },
            scope.launchUndispatched { publisher.composerSlice.collect { composer++ } },
            scope.launchUndispatched { publisher.runProgressSlice.collect { runProgress++ } },
            scope.launchUndispatched { publisher.chromeSettingsSlice.collect { chromeSettings++ } },
            scope.launchUndispatched { publisher.modalsHubSlice.collect { modalsHub++ } },
        )

        fun reset() {
            directory = 0
            chatStream = 0
            composer = 0
            runProgress = 0
            chromeSettings = 0
            modalsHub = 0
        }
    }

    private val remoteTurnPolicy: RemoteTurnPolicy = ExtensionRemoteTurnPolicyAdapter(FakeRemoteTurnPolicy())

    private fun trackAiStudioWrite(
        publisher: PocketUiStatePublisher,
        sessionId: String,
        turnId: String,
        action: RemoteTurnAction,
    ): RemoteTurnWriteAuthorization {
        val selected = publisher.value
        val token = RemoteTurnWriteAuthorization(selected.chatOpenNonce, selected.nativeTurnWrites?.publisher)
        val target = requireNotNull(remoteTurnPolicy.target(selected.mapData.turns.single { it.id == turnId }))
        assertTrue(publisher.trackNativeWrite(token, sessionId, remoteTurnPolicy, target, action))
        return token
    }

    private fun sessionFixture(
        id: String,
        agent: String,
        status: String,
        writable: Boolean = true,
    ) = PocketModels.SessionItem().apply {
        this.id = id
        this.agent = agent
        this.displayTitle = "Stream Session"
        this.status = status
        this.writable = writable
        this.capabilities.addAll(listOf("read", "observe", "send"))
    }

    private fun connectionFixture(online: Boolean, stale: Boolean) = PocketModels.ConnectionMeta().apply {
        this.online = online
        this.stale = stale
        this.via = "direct_mtls"
    }

    private fun mapFixture(sessionId: String, text: String) = PocketModels.ConversationMapData().apply {
        this.sessionId = sessionId
        this.totalTurns = 1
        this.turns.add(
            PocketModels.TurnNode().apply {
                this.turnIndex = 0
                this.id = "msg-1"
                this.role = "assistant"
                this.fullText = text
                this.shortLabel = text
                this.status = "streaming"
            }
        )
    }

    private fun aiStudioHistory(sessionId: String, vararg rows: JSONObject) =
        PocketModels.buildMapFromMessages(sessionId, rows.toList())

    private fun aiStudioRecord(
        id: String,
        index: Int,
        text: String = "Original text",
        status: String = "final",
        actions: List<String>,
    ) = JSONObject()
        .put("id", id)
        .put("role", "assistant")
        .put("text", text)
        .put("status", status)
        .put("meta", JSONObject().put("turnIndex", index).put("actions", JSONArray(actions)))
}

private fun CoroutineScope.launchUndispatched(block: suspend () -> Unit) =
    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { block() }
