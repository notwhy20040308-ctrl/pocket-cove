package com.lumi.agentpocket

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeTurnPublicationTest {
    @Test fun everyPublicationApiRevokesBeforeUnobservedWriteAccessIsRestored() = runBlocking {
        val publish: List<suspend (MutableStateFlow<AgentPocketUiState>, AgentPocketUiState) -> Unit> = listOf(
            { p, next -> p.value = next },
            { p, next -> p.emit(next) },
            { p, next -> assertTrue(p.tryEmit(next)) },
            { p, next -> assertTrue(p.compareAndSet(p.value, next)) },
            { p, next -> p.update { next } },
            { p, next -> p.getAndUpdate { next } },
            { p, next -> p.updateAndGet { next } }
        )
        for (write in publish) {
            val p = PocketUiStatePublisher(state())
            val original = p.value
            val proof = track(p)
            write(p, original.copy(activeSession = session(writable = false)))
            write(p, original)
            assertEquals(RemoteTurnBlock.READ_ONLY, proof.revokedReason)
            assertEquals(2L, p.value.turnWriteRevision - original.turnWriteRevision)
            assertFalse(p.compareAndSet(original, original.copy(toastMessage = "stale CAS")))
            assertNull(track(p).revokedReason)
        }
    }

    @Test fun republishingMutableWireRecordsCannotEraseASelectedActionOrRequiredGrantWithdrawal() {
        val publishers = List(3) { PocketUiStatePublisher(state()) }
        publishers.forEachIndexed { index, p ->
            val original = p.value
            val proof = track(p)
            val wire = requireNotNull(original.activeSession)
            val row = original.mapData.turns.single()
            val meta = requireNotNull(row.meta)
            when (index) {
                0 -> {
                    wire.writable = false
                    p.value = original
                    wire.writable = true
                }
                1 -> {
                    wire.capabilities.remove("send")
                    assertTrue(p.tryEmit(original))
                    wire.capabilities.add("send")
                }
                else -> {
                    meta.put("actions", JSONArray(listOf("edit", "rerun")))
                    assertTrue(p.compareAndSet(original, original.copy()))
                    meta.put("actions", JSONArray(listOf("edit", "rerun", "delete")))
                }
            }
            p.value = original
            assertEquals(if (index == 0) RemoteTurnBlock.READ_ONLY else RemoteTurnBlock.WITHDRAWN, proof.revokedReason)
            assertNull(track(p).revokedReason)
        }
    }

    @Test fun selectedIdentityAndActionDisappearancesSurviveImmediateRestoreOnAnotherThread() {
        for (action in RemoteTurnAction.entries) {
            val p = PocketUiStatePublisher(state())
            val original = p.value
            val proof = track(p, action)
            val removed = RemoteTurnAction.entries.filterNot { it == action }.map { it.testWireName() }
            CompletableFuture.runAsync {
                p.update { it.copy(mapData = history(record(actions = removed))) }
                p.value = original
            }.get(3, TimeUnit.SECONDS)
            assertEquals(RemoteTurnBlock.WITHDRAWN, proof.revokedReason)
            val secondProof = track(p, action)
            p.update { it.copy(mapData = history(record(id = "replacement-row"))) }
            p.value = original
            assertEquals(RemoteTurnBlock.CHANGED, secondProof.revokedReason)
        }
    }

    @Test fun olderPagesNewMessagesAppearanceAndOtherActionsKeepTheSelectedWriteLive() {
        val p = PocketUiStatePublisher(state())
        val initial = p.value
        val proof = track(p)
        p.update {
            it.copy(nightMode = !it.nightMode, themePalette = "cream", loadingHistory = true, chatLoadedNonce = 6,
                activeSession = session(extraCapabilities = listOf("sessionTelemetry")),
                mapData = history(record(id = "earlier", index = 2),
                    record(actions = listOf("delete")), record(id = "latest", index = 9)))
        }
        assertNull(proof.revokedReason)
        assertSame(initial.nativeTurnWrites, p.value.nativeTurnWrites)
        p.value = initial
        assertNull(proof.revokedReason)
    }

    @Test fun rejectedCasDoesNotRevokeAndReentrantPublicationUsesTheCommittedRevision() {
        val p = PocketUiStatePublisher(state())
        val proof = track(p)
        val initial = p.value
        p.update { it.copy(toastMessage = "newer") }
        assertFalse(p.compareAndSet(initial, initial.copy(activeSession = session(writable = false))))
        assertNull(proof.revokedReason)

        val seen = mutableListOf<Long>()
        runBlocking {
            val watch = launchUndispatched {
                p.collect { value ->
                    seen.add(value.turnWriteRevision)
                    if (value.activeSession?.writable == false) p.value = initial
                }
            }
            p.update { it.copy(activeSession = session(writable = false)) }
            watch.cancel()
        }
        assertEquals(listOf(0L, 1L, 2L), seen)
        assertEquals(RemoteTurnBlock.READ_ONLY, proof.revokedReason)
        assertEquals(2L, p.value.turnWriteRevision)
    }

    private fun kotlinx.coroutines.CoroutineScope.launchUndispatched(block: suspend () -> Unit) =
        launch(kotlinx.coroutines.Dispatchers.Unconfined, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { block() }

    private val remotePolicy: RemoteTurnPolicy = ExtensionRemoteTurnPolicyAdapter(FakeRemoteTurnPolicy())

    private fun track(p: PocketUiStatePublisher, action: RemoteTurnAction = RemoteTurnAction.DELETE): RemoteTurnWriteAuthorization {
        val selected = p.value
        val token = RemoteTurnWriteAuthorization(selected.chatOpenNonce, selected.nativeTurnWrites?.publisher)
        val target = requireNotNull(remotePolicy.target(selected.mapData.turns.single { it.id == "answer" }))
        assertTrue(p.trackNativeWrite(token, SESSION, remotePolicy, target, action))
        return token
    }

    private fun state() = AgentPocketUiState(activeSession = session(), mapData = history(record()), chatOpenNonce = 4)

    private fun session(writable: Boolean = true, extraCapabilities: List<String> = emptyList()) = PocketModels.SessionItem().apply {
        id = SESSION
        agent = "aistudio"
        status = "idle"
        this.writable = writable
        capabilities.addAll(listOf("read", "observe") + extraCapabilities)
        if (writable) capabilities.add("send")
    }

    private fun history(vararg rows: JSONObject) = PocketModels.buildMapFromMessages(SESSION, rows.toList())

    private fun record(id: String = "answer", index: Int = 7, actions: List<String> = listOf("edit", "delete", "rerun")) =
        JSONObject().put("id", id).put("role", "assistant").put("text", "Original text").put("status", "final")
            .put("meta", JSONObject().put("turnIndex", index).put("actions", JSONArray(actions)))

    private companion object {
        const val SESSION = "aistudio:publication"
    }
}
