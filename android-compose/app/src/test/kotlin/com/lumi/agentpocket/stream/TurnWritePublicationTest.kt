package com.lumi.agentpocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TurnWritePublicationTest {
    @Test fun restoredAccessStillHasANewerRevisionAndStaleCompareAndSetFails() = runBlocking {
        val publisher: MutableStateFlow<AgentPocketUiState> = PocketUiStatePublisher(state())
        val selected = publisher.value
        publisher.update { it.copy(activeSession = session(writable = false)) }
        publisher.emit(selected)
        assertTrue(publisher.value.turnWriteRevision > selected.turnWriteRevision)
        assertFalse(publisher.compareAndSet(selected, selected.copy(toastMessage = "stale")))
        val writable = publisher.value
        assertTrue(publisher.tryEmit(writable.copy(activeSession = session(grants = false))))
        assertTrue(publisher.compareAndSet(publisher.value, writable))
        assertTrue(publisher.value.turnWriteRevision > writable.turnWriteRevision)
        val projection = publisher.value.chatProjection()
        assertEquals(publisher.value.turnWriteRevision, projection.turnActionRefreshSignal(requireNotNull(projection.activeSession)).turnWriteRevision)
    }

    @Test fun readerAppearanceAndEquivalentSnapshotsKeepTheirAuthority() {
        val publisher = PocketUiStatePublisher(state())
        val before = publisher.value.turnWriteRevision
        publisher.update { it.copy(nightMode = !it.nightMode, activeSession = session()) }
        publisher.update { it.copy(toastMessage = "ready") }
        assertEquals(before, publisher.value.turnWriteRevision)
    }

    @Test fun aWireModelUpdatedInPlaceCannotEraseItsPreviouslyPublishedGrants() {
        val publisher = PocketUiStatePublisher(state())
        val before = publisher.value.turnWriteRevision
        val wire = requireNotNull(publisher.value.activeSession)
        wire.capabilities.remove("turnActions")
        publisher.update { it.copy(activeSession = wire) }
        assertTrue(publisher.value.turnWriteRevision > before)
    }

    private fun state() = AgentPocketUiState(activeSession = session(), connMeta = PocketModels.ConnectionMeta().apply { online = true })

    private fun session(writable: Boolean = true, grants: Boolean = true) = PocketModels.SessionItem().apply {
        id = "codex:access-test"
        agent = "codex"
        this.writable = writable
        if (grants) capabilities.add("turnActions")
    }
}
