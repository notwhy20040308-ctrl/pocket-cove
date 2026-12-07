package com.lumi.agentpocket

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ComposerEditSubmissionTest {
    @Test fun legacyAndNativeSingleInputAppendUsingTheirExactSelectors() {
        for (native in listOf(null, TURN)) {
            val fixture = Fixture(chat(native))
            val confirmation = requireNotNull(fixture.prepare())
            assertEquals(TurnActionAnchor(native, INPUT.takeIf { native == null }), confirmation.anchor)
            assertEquals(TurnActionReceiptState.ACCEPTED, fixture.submit(confirmation)?.state)
            val query = ACTIONS + if (native == null) "?messageId=$INPUT" else "?turnId=$TURN"
            assertEquals(listOf(query, query), fixture.actionReads)
            assertEquals(if (native == null) 0 else 2, fixture.healthReads)
            val post = fixture.posts.single()
            assertEquals(OPERATION, post.getString("operationId"))
            assertEquals("edited input", post.getString("text"))
            assertEquals("guard-for-head", post.getString("expectedTurnId"))
            assertFalse(post.getBoolean("revert"))
            assertFalse(post.has("confirmFileRevert"))
            if (native == null) {
                assertEquals(INPUT, post.getString("messageId"))
                assertFalse(post.has("turnId"))
            } else {
                assertEquals(TURN, post.getString("turnId"))
                assertFalse(post.has("messageId"))
            }
        }
    }

    @Test fun multipleInputsRequireTheActualClickedMessageAndNeverFallBackToLatest() {
        val fixture = Fixture(chat(TURN)).apply { ambiguousInputs = listOf("input-a", INPUT) }
        val confirmation = requireNotNull(fixture.prepare())
        assertEquals(TurnActionAnchor(TURN, INPUT), confirmation.anchor)
        assertEquals(TurnActionReceiptState.ACCEPTED, fixture.submit(confirmation)?.state)
        val turn = "$ACTIONS?turnId=$TURN"
        assertEquals(listOf(turn, "$turn&messageId=$INPUT", "$turn&messageId=$INPUT"), fixture.actionReads)
        assertEquals(INPUT, fixture.posts.single().getString("messageId"))
        assertFalse(fixture.posts.single().getBoolean("revert"))

        val absent = Fixture(chat(TURN)).apply { ambiguousInputs = listOf("input-a", "input-c") }
        assertThrows(TurnActionEditUnavailable::class.java) { absent.prepare() }
        assertEquals(listOf(turn), absent.actionReads)
        assertTrue(absent.posts.isEmpty())
    }

    @Test fun anObservedPermissionConnectionOrSessionChangeCannotRecoverTheOldWrite() {
        val before = chat(TURN)
        val changed = listOf(
            chat(TURN, writable = false),
            chat(TURN, online = false),
            chat(TURN, canEdit = false),
            before.copy(activeSession = null),
            before.copy(chatOpenNonce = 3),
            chat(TURN, account = "other-account"),
            chat(TURN, original = "replaced source"),
            chat("different-turn")
        )
        for (update in changed) {
            val fixture = Fixture(before)
            val confirmation = requireNotNull(fixture.prepare())
            fixture.gate = {
                assertTrue(it())
                fixture.live = update.copy(sendingOperations = before.sendingOperations)
                assertNull(fixture.current())
                fixture.live = before
                assertFalse(it())
            }
            assertThrows(PocketHttp.WriteNotAuthorized::class.java) { fixture.submit(confirmation) }
            assertTrue(confirmation.expired)
            assertTrue(fixture.posts.isEmpty())
        }
        val fixture = Fixture(before)
        fixture.generation += 1
        assertNull(fixture.prepare())
        fixture.generation -= 1
        assertNull(fixture.prepare())
        assertTrue(fixture.actionReads.isEmpty())
    }

    @Test fun earlierHistoryCanChangeWhileTheSelectedInputKeepsItsIdentity() {
        val fixture = Fixture(chat(TURN))
        val confirmation = requireNotNull(fixture.prepare())
        fixture.gate = { allowed ->
            fixture.live = chat(TURN, firstId = "earlier-input").copy(sendingOperations = fixture.live.sendingOperations)
            assertTrue(allowed())
        }
        fixture.submit(confirmation)
        assertEquals(TURN, fixture.posts.single().getString("turnId"))
    }

    @Test fun aGatewayMismatchWithTheOriginallyDisplayedTextCannotStartAnEdit() {
        val fixture = Fixture(chat(TURN)).apply { serverOriginal = "Different input at the same ID" }
        assertThrows(TurnActionEditUnavailable::class.java) { fixture.prepare() }
        assertEquals(listOf("$ACTIONS?turnId=$TURN"), fixture.actionReads)
        assertTrue(fixture.posts.isEmpty())
    }

    @Test fun uncertainBodyKeepsTheOriginalReceiptAndDoesNotSendAgain() {
        val fixture = Fixture(chat(TURN)).apply { loseReply = true }
        val confirmation = requireNotNull(fixture.prepare())
        assertThrows(IOException::class.java) { fixture.submit(confirmation) }
        confirmation.expireForChangedSource()
        confirmation.recordReceipt(fixture.client.lookupReceipt(confirmation))
        assertEquals(TurnActionReceiptState.MISSING, confirmation.receipt?.state)
        assertFalse(confirmation.canReselectAfterMissing)
        fixture.foundReceipt = true
        confirmation.recordReceipt(fixture.client.lookupReceipt(confirmation))
        assertEquals(TurnActionReceiptState.ACCEPTED, confirmation.receipt?.state)
        assertEquals(List(2) { "/api/operations/$OPERATION" }, fixture.receiptReads)
        assertNull(fixture.submit(confirmation))
        assertEquals(OPERATION, fixture.posts.single().getString("operationId"))
    }

    @Test fun restoredDraftCanBeClearedOnlyWhileItStillBelongsToTheOriginalEdit() {
        val original = WorkbenchModels.SessionDraft(SESSION, "edited input", revision = 8)
        val draft = ComposerEditDraft(original, SESSION, original.text)
        val clearedByBanner = original.copy(text = "", revision = 9)
        assertNull(draft.restore(clearedByBanner.copy(text = "new typing", revision = 10)))
        assertNull(draft.restore(clearedByBanner.copy(sessionId = "other")))
        val recovered = requireNotNull(draft.restore(clearedByBanner))
        assertEquals("edited input", recovered.text)
        assertNull(draft.clearRestored(recovered.copy(text = "new typing", revision = 11)))
        assertNull(draft.clearRestored(recovered.copy(revision = 11)))
        assertEquals("", draft.clearRestored(recovered)?.text)
    }

    private class Fixture(var live: AgentPocketUiState) {
        var generation = 4L
        private val selection = requireNotNull(ComposerTurnEditSelection.capture(live, INPUT, generation))
        val actionReads = mutableListOf<String>()
        var healthReads = 0
        val receiptReads = mutableListOf<String>()
        val posts = mutableListOf<JSONObject>()
        var ambiguousInputs: List<String>? = null
        var gate: ((() -> Boolean) -> Unit)? = null
        var loseReply = false
        var foundReceipt = false
        var serverOriginal = "Original input"
        private val route = TurnActionRoute(
            read = { target ->
                if (target == "/api/health?readonly=1") {
                    healthReads++
                    JSONObject("""{"app":"agent-pocket-gateway","version":"0.1.0-coordination.176"}""")
                } else {
                    actionReads += target
                    val inputs = ambiguousInputs.takeIf { !target.contains("messageId=") }
                    if (inputs == null) snapshot().apply { getJSONObject("input").put("text", serverOriginal) }
                    else JSONObject().put("selection", JSONObject().put("status", "ambiguous")
                        .put("candidates", JSONArray(inputs.map { JSONObject().put("messageId", it).put("turnId", TURN) })))
                }
            },
            post = { path, body, canWrite ->
                assertEquals(ACTIONS, path)
                gate?.invoke { canWrite.asBoolean }
                if (!canWrite.asBoolean) throw PocketHttp.WriteNotAuthorized()
                posts += body
                if (loseReply) throw IOException("Response lost after receiving the body")
                JSONObject().put("operationId", OPERATION).put("operation", delivery())
            }
        )
        val client = TurnActionClient({ _, target, _ ->
            if (target.startsWith("/api/operations/")) {
                receiptReads += target
                if (!foundReceipt) throw PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
                JSONObject().put("operationId", OPERATION).put("result", JSONObject().put("operation", delivery()))
            } else route.read(target)
        }, { listOf(route) })

        fun current() = selection.observe(live, OPERATION, generation)
        fun prepare() = client.prepareAppendEdit(
            SESSION, selection.anchor, selection.source, selection.selectedUnder, OPERATION, "edited input",
            selection.originalText, ::current
        )
        fun submit(confirmation: TurnActionConfirmation) = client.submitConfirmed(confirmation, ::current) { current() != null }
    }

    private companion object {
        const val SESSION = "codex:composer"
        const val ACTIONS = "/api/agents/sessions/codex%3Acomposer/turn-actions"
        const val TURN = "native-turn"
        const val INPUT = "input-b"
        const val OPERATION = "composer-operation"

        fun chat(
            native: String?, writable: Boolean = true, online: Boolean = true, canEdit: Boolean = true,
            account: String = "account", firstId: String = "first", original: String = "Original input"
        ) = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = SESSION
                agent = "codex"
                nativeId = "thread"
                accountRef = account
                this.writable = writable
                if (canEdit) capabilities.add("editAndResend")
            },
            connMeta = PocketModels.ConnectionMeta().apply { this.online = online },
            chatOpenNonce = 2L,
            sendingOperations = mapOf(SESSION to OPERATION),
            mapData = PocketModels.buildMapFromMessages(SESSION, listOf(
                JSONObject().put("id", firstId).put("role", "assistant").put("text", "Earlier"),
                JSONObject().put("id", INPUT).put("role", "user").put("turnId", native)
                    .put("status", "final").put("text", original)
            ))
        )

        fun snapshot() = JSONObject("""{"expectedTurnId":"guard-for-head",
            "input":{"messageId":"$INPUT","text":"Original input"},
            "turnActions":{"editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"},
            "rollbackTurn":{"supported":true,"available":true}},
            "rollbackPreview":{"fileChanges":[{"path":"file.txt","action":"modify"}]}}""")

        fun delivery() = JSONObject().put("operationId", "ta-composer").put("sessionId", SESSION).put("receiptState", "queued")
    }
}
