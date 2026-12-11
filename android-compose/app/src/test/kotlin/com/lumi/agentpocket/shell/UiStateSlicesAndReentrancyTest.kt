package com.lumi.agentpocket

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStateSlicesAndReentrancyTest {

    @Test
    fun pureSseTextDeltaEmitsOnlyChatStreamSlice() = runBlocking {
        val session = sessionFixture(id = "codex:delta-isolation", status = "streaming")
        val initialMap = mapFixture(sessionId = session.id, text = "Hello")
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = session,
                sessions = listOf(session),
                chatStatus = "streaming",
                mapData = initialMap,
                connMeta = connectionFixture(online = true, stale = false)
            )
        )

        var directoryCount = 0
        var chatStreamCount = 0
        var composerCount = 0
        var runProgressCount = 0
        var chromeSettingsCount = 0
        var modalsHubCount = 0

        val jobs = listOf(
            launchUndispatched { publisher.directorySlice.collect { directoryCount++ } },
            launchUndispatched { publisher.chatStreamSlice.collect { chatStreamCount++ } },
            launchUndispatched { publisher.composerSlice.collect { composerCount++ } },
            launchUndispatched { publisher.runProgressSlice.collect { runProgressCount++ } },
            launchUndispatched { publisher.chromeSettingsSlice.collect { chromeSettingsCount++ } },
            launchUndispatched { publisher.modalsHubSlice.collect { modalsHubCount++ } },
        )

        // Reset after initial StateFlow replay emission.
        directoryCount = 0
        chatStreamCount = 0
        composerCount = 0
        runProgressCount = 0
        chromeSettingsCount = 0
        modalsHubCount = 0

        val deltaMap1 = mapFixture(sessionId = session.id, text = "Hello world")
        val deltaMap2 = mapFixture(sessionId = session.id, text = "Hello world, streaming cleanly")
        publisher.update { it.copy(mapData = deltaMap1, chatStatus = "streaming") }
        publisher.update { it.copy(mapData = deltaMap2, chatStatus = "streaming") }

        jobs.forEach { it.cancel() }

        assertEquals(2, chatStreamCount)
        assertEquals(deltaMap2, publisher.chatStreamSlice.value.mapData)
        assertEquals(0, directoryCount)
        assertEquals(0, composerCount)
        assertEquals(0, runProgressCount)
        assertEquals(0, chromeSettingsCount)
        assertEquals(0, modalsHubCount)
    }

    @Test
    fun reentrantPublishConvergesAllSlicesStrictlyToLatestState() = runBlocking {
        val sessionA = sessionFixture(id = "codex:reentrant", writable = false)
        val sessionB = sessionFixture(id = "codex:reentrant", writable = true)
        val initial = AgentPocketUiState(
            activeSession = sessionFixture(id = "codex:reentrant", writable = true),
            sessions = listOf(sessionB),
            chatStatus = "idle",
            rttMs = 12L,
            nightMode = false,
            toastMessage = "initial",
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "codex:reentrant", text = "draft-0"),
            telemetryLabel = "0字/s",
            sessionTelemetryAgentScope = "all",
            connMeta = connectionFixture(online = true, stale = false)
        )
        val publisher = PocketUiStatePublisher(initial)

        val stateA = publisher.value.copy(
            activeSession = sessionA,
            rttMs = 55L,
            chatStatus = "running",
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "codex:reentrant", text = "draft-A"),
            telemetryLabel = "10字/s",
            nightMode = true,
            toastMessage = "stale-A",
            sessionTelemetryAgentScope = "scope-A"
        )
        val stateB = publisher.value.copy(
            activeSession = sessionB,
            rttMs = 88L,
            chatStatus = "streaming",
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "codex:reentrant", text = "draft-B"),
            telemetryLabel = "42字/s",
            nightMode = false,
            toastMessage = "latest-B",
            sessionTelemetryAgentScope = "scope-B"
        )

        val seenRevisions = mutableListOf<Long>()
        var triggeredFromMain = false
        val mainJob = launchUndispatched {
            publisher.collect { snapshot ->
                seenRevisions.add(snapshot.turnWriteRevision)
                if (!triggeredFromMain && snapshot.toastMessage == "stale-A") {
                    triggeredFromMain = true
                    publisher.value = stateB
                }
            }
        }

        publisher.value = stateA
        mainJob.cancel()

        assertEquals(listOf(0L, 1L, 2L), seenRevisions)
        assertEquals(2L, publisher.value.turnWriteRevision)
        assertEquals(88L, publisher.directorySlice.value.rttMs)
        assertEquals("streaming", publisher.chatStreamSlice.value.chatStatus)
        assertEquals(2L, publisher.chatStreamSlice.value.turnWriteRevision)
        assertEquals(true, publisher.chatStreamSlice.value.activeSession?.writable)
        assertEquals("draft-B", publisher.composerSlice.value.activeDraft.text)
        assertEquals("42字/s", publisher.runProgressSlice.value.telemetryLabel)
        assertEquals("latest-B", publisher.chromeSettingsSlice.value.toastMessage)
        assertEquals(false, publisher.chromeSettingsSlice.value.nightMode)
        assertEquals("scope-B", publisher.modalsHubSlice.value.sessionTelemetryAgentScope)

        // Also verify re-entrancy triggered directly inside a slice collector.
        val stateC = publisher.value.copy(
            activeSession = sessionFixture(id = "codex:reentrant", writable = false),
            rttMs = 101L,
            chatStatus = "running",
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "codex:reentrant", text = "draft-C"),
            telemetryLabel = "15字/s",
            toastMessage = "stale-C",
            sessionTelemetryAgentScope = "scope-C"
        )
        val stateD = publisher.value.copy(
            activeSession = sessionFixture(id = "codex:reentrant", writable = true),
            rttMs = 202L,
            chatStatus = "idle",
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "codex:reentrant", text = "draft-D"),
            telemetryLabel = "99字/s",
            toastMessage = "latest-D",
            sessionTelemetryAgentScope = "scope-D"
        )

        var triggeredFromSlice = false
        val sliceJob = launchUndispatched {
            publisher.chatStreamSlice.collect { slice ->
                if (!triggeredFromSlice && slice.chatStatus == "running") {
                    triggeredFromSlice = true
                    publisher.value = stateD
                }
            }
        }

        publisher.value = stateC
        sliceJob.cancel()

        assertTrue(triggeredFromSlice)
        assertEquals(4L, publisher.value.turnWriteRevision)
        assertEquals(202L, publisher.directorySlice.value.rttMs)
        assertEquals("idle", publisher.chatStreamSlice.value.chatStatus)
        assertEquals(4L, publisher.chatStreamSlice.value.turnWriteRevision)
        assertEquals("draft-D", publisher.composerSlice.value.activeDraft.text)
        assertEquals("99字/s", publisher.runProgressSlice.value.telemetryLabel)
        assertEquals("latest-D", publisher.chromeSettingsSlice.value.toastMessage)
        assertEquals("scope-D", publisher.modalsHubSlice.value.sessionTelemetryAgentScope)
    }

    @Test
    fun mergeSessionGoalClearsActiveGhostGoalWhenMatchingTerminalGoalAppearsInPastGoals() {
        val activeCurrent = RunProgressModels.RunGoal(
            id = "goal-42",
            title = "Ship Wave 0 slices",
            status = "active",
            mode = "long_goal",
            startedAt = "2026-12-04T10:00:00Z"
        )
        val archivedCompleted = activeCurrent.copy(
            status = "completed",
            completedAt = "2026-12-04T10:30:00Z"
        )
        val unrelatedCompleted = RunProgressModels.RunGoal(
            id = "goal-other",
            title = "Older finished goal",
            status = "completed",
            mode = "long_goal",
            completedAt = "2026-12-04T09:00:00Z"
        )

        val cleared = mergeSessionGoal(
            current = activeCurrent,
            incoming = null,
            hasGoalField = false,
            sessionChanged = false,
            incomingPastGoals = listOf(archivedCompleted)
        )
        assertNull(
            "Active ghost goal must clear when matching terminal goal is archived in pastGoals",
            cleared
        )

        val preservedWhenUnrelated = mergeSessionGoal(
            current = activeCurrent,
            incoming = null,
            hasGoalField = false,
            sessionChanged = false,
            incomingPastGoals = listOf(unrelatedCompleted)
        )
        assertNotNull(preservedWhenUnrelated)
        assertEquals(activeCurrent, preservedWhenUnrelated)

        val preservedWhenNonTerminal = mergeSessionGoal(
            current = activeCurrent,
            incoming = null,
            hasGoalField = false,
            sessionChanged = false,
            incomingPastGoals = listOf(activeCurrent)
        )
        assertEquals(activeCurrent, preservedWhenNonTerminal)
    }

    private fun CoroutineScope.launchUndispatched(block: suspend () -> Unit) =
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { block() }

    private fun sessionFixture(
        id: String,
        status: String = "idle",
        writable: Boolean = true
    ) = PocketModels.SessionItem().apply {
        this.id = id
        this.agent = "codex"
        this.displayTitle = "Test Session"
        this.status = status
        this.writable = writable
        this.capabilities.add("send")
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
}
