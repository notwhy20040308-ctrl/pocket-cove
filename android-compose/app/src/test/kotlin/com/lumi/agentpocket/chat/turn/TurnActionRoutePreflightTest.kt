package com.lumi.agentpocket

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnActionRoutePreflightTest {
    @Test fun recoveredPrimaryMustVerifyEveryLatestFirstWriteBeforeReceivingTheOriginalOperation() {
        for (action in latestActions) {
            for (changed in listOf(false, true)) {
                val fixture = Fixture(action, TurnActionAnchor(), "latest-${action.name}-$changed")
                val confirmation = fixture.selectOnBackup()
                fixture.primarySnapshot = snapshot(action).apply {
                    if (changed) when (action) {
                        TurnAction.resetSession -> put("expectedTurnId", "different-head")
                        TurnAction.retryTurn -> getJSONObject("input").put("text", "Edited at the gateway")
                        TurnAction.editAndResend -> getJSONObject("input").put("messageId", "different-input")
                        else -> error("Unexpected latest test action")
                    }
                    // Append stays append-only if the new route also offers rollback.
                    if (!changed && action != TurnAction.resetSession) {
                        getJSONObject("turnActions").getJSONObject(action.name).put("mode", "revertAndResend")
                    }
                }
                val result = fixture.submit(confirmation)
                if (changed) assertExpiredWithoutSend(fixture, confirmation, result)
                else {
                    assertEquals(if (action == TurnAction.resetSession) TurnActionReceiptState.COMPLETED
                        else TurnActionReceiptState.ACCEPTED, result?.state)
                    val sent = fixture.posts.single()
                    assertEquals(confirmation.operationId, sent.getString("operationId"))
                    assertEquals("verified-head", sent.getString("expectedTurnId"))
                    assertFalse(sent.has("turnId") || sent.has("messageId"))
                    if (action == TurnAction.resetSession) {
                        assertEquals(NEW_SESSION, result?.result?.getJSONObject("session")?.getString("id"))
                    } else {
                        assertFalse(sent.getBoolean("revert"))
                        assertFalse(sent.has("confirmFileRevert"))
                    }
                    if (action == TurnAction.editAndResend) assertEquals("Edited draft", sent.getString("text"))
                }
                val expected = listOf("primary GET $PATH", "backup GET $PATH", "primary GET $PATH") +
                    if (changed) emptyList() else listOf("primary POST $PATH")
                assertEquals(expected, fixture.events)
                fixture.trace()
            }
        }
    }

    @Test fun legacyMessageSelectorNeverFallsBackToLatestWhenTheWriteRouteOmitsItsInput() {
        for (missing in listOf(false, true)) {
            val fixture = Fixture(TurnAction.editAndResend, TurnActionAnchor(messageId = INPUT), "legacy-$missing")
            val confirmation = fixture.selectOnBackup()
            fixture.primarySnapshot = snapshot(fixture.action).apply { if (missing) remove("input") }
            val result = fixture.submit(confirmation)
            val get = "GET $PATH?messageId=$INPUT"
            val reads = listOf("primary $get", "backup $get", "primary $get")
            if (missing) {
                assertExpiredWithoutSend(fixture, confirmation, result)
                assertEquals(reads, fixture.events)
            } else {
                assertEquals(TurnActionReceiptState.ACCEPTED, result?.state)
                assertEquals(INPUT, fixture.posts.single().getString("messageId"))
                assertEquals(reads + "primary POST $PATH", fixture.events)
            }
            fixture.trace()
        }
    }

    @Test fun readFailureCanMoveToBackupButAContradictoryResponseCannot() {
        val unavailable = Fixture(TurnAction.resetSession, TurnActionAnchor(), "read-fallback")
        val reset = unavailable.selectOnBackup()
        assertEquals(TurnActionReceiptState.COMPLETED, unavailable.submit(reset)?.state)
        assertEquals(listOf("primary GET $PATH", "backup GET $PATH", "primary GET $PATH",
            "backup GET $PATH", "backup POST $PATH"), unavailable.events)
        unavailable.trace()

        val revoked = Fixture(TurnAction.retryTurn, TurnActionAnchor(), "route-action-withdrawn")
        val retry = revoked.selectOnBackup()
        revoked.primarySnapshot = snapshot(revoked.action).apply {
            getJSONObject("turnActions").getJSONObject(revoked.action.name).put("available", false)
        }
        assertExpiredWithoutSend(revoked, retry, revoked.submit(retry))
        assertEquals(listOf("primary GET $PATH", "backup GET $PATH", "primary GET $PATH"), revoked.events)
        revoked.trace()
    }

    @Test fun cancellingWhilePreflightReadsDoesNotRegisterOrSendAnAttempt() {
        val fixture = Fixture(TurnAction.resetSession, TurnActionAnchor(), "cancel-during-read")
        val confirmation = fixture.selectOnBackup()
        fixture.primarySnapshot = snapshot(fixture.action)
        fixture.onPrimaryRead = { fixture.current = false }
        assertNull(fixture.submit(confirmation))
        assertFalse(confirmation.hasAttempt)
        assertNull(confirmation.body)
        assertTrue(fixture.posts.isEmpty())
        assertEquals(listOf("primary GET $PATH", "backup GET $PATH", "primary GET $PATH"), fixture.events)
        fixture.trace()
    }

    @Test fun anEmptySessionCanStillResetWhenTheWriteRouteConfirmsTheExplicitNullGuard() {
        val key = TurnActionRefreshSignal(false, "", 0, 1L)
        val empty = snapshot(TurnAction.resetSession).put("expectedTurnId", JSONObject.NULL).apply { remove("input") }
        val choice = TurnActionConfirmation(buildTurnActionSelection(SESSION, TurnActionAnchor(), null,
            TurnActionSnapshot(empty), TurnAction.resetSession, "op-empty-reset"), key)
        val events = mutableListOf<String>()
        val client = TurnActionClient { method, _, body ->
            events += method
            if (method == "GET") empty
            else {
                assertTrue(requireNotNull(body).has("expectedTurnId") && body.isNull("expectedTurnId"))
                JSONObject().put("operationId", choice.operationId).put("session", JSONObject().put("id", NEW_SESSION))
            }
        }
        assertEquals(TurnActionReceiptState.COMPLETED, client.submitConfirmed(choice, { key }, { true })?.state)
        assertEquals(listOf("GET", "POST"), events)
    }

    @Test fun resendRequiresAnInputInBothLatestSnapshotsEvenIfTheRouteAdvertisesTheAction() {
        for (action in listOf(TurnAction.retryTurn, TurnAction.editAndResend)) {
            val key = TurnActionRefreshSignal(false, "head", 0, 1L)
            val withoutInput = snapshot(action).apply { remove("input") }
            val choice = TurnActionConfirmation(buildTurnActionSelection(SESSION, TurnActionAnchor(), null,
                TurnActionSnapshot(withoutInput), action, "op-incomplete-input"), key).apply { edited = "Edited draft" }
            val client = TurnActionClient { method, _, _ ->
                assertEquals("GET", method)
                withoutInput
            }
            assertNull(client.submitConfirmed(choice, { key }, { true }))
            assertTrue(choice.expired)
            assertFalse(choice.hasAttempt)
        }
    }

    private fun assertExpiredWithoutSend(fixture: Fixture, confirmation: TurnActionConfirmation, result: TurnActionReceipt?) {
        assertNull(result)
        assertTrue(confirmation.expired)
        assertFalse(confirmation.hasAttempt)
        assertNull(confirmation.body)
        assertTrue(fixture.posts.isEmpty())
    }

    private class Fixture(val action: TurnAction, private val anchor: TurnActionAnchor, private val scenario: String) {
        private val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
        val events = mutableListOf<String>()
        val posts = mutableListOf<JSONObject>()
        var primarySnapshot: JSONObject? = null
        var onPrimaryRead: () -> Unit = {}
        var current = true

        private val primary = route("primary") {
            onPrimaryRead()
            primarySnapshot ?: throw IOException("Primary connection was unavailable")
        }
        private val backup = route("backup") { snapshot(action) }
        private val client = TurnActionClient({ method, path, body ->
            assertEquals("GET", method)
            assertNull(body)
            try {
                primary.read(path)
            } catch (_: IOException) {
                backup.read(path)
            }
        }, { listOf(primary, backup) })

        private fun route(name: String, response: () -> JSONObject) = TurnActionRoute(
            read = { path -> events += "$name GET $path"; response() },
            post = { path, body, canWrite ->
                assertTrue(canWrite.asBoolean)
                events += "$name POST $path"
                posts += body
                JSONObject().put("operationId", body.getString("operationId")).apply {
                    if (action == TurnAction.resetSession) put("session", JSONObject().put("id", NEW_SESSION))
                    else put("operation", JSONObject().put("operationId", "ta-route-test")
                        .put("sessionId", SESSION).put("receiptState", "queued"))
                }
            }
        )

        fun selectOnBackup(): TurnActionConfirmation {
            val displayed = client.read(SESSION, anchor)
            return TurnActionConfirmation(
                buildTurnActionSelection(SESSION, anchor, null, displayed, action, "op-$scenario"), signal
            ).apply { edited = "Edited draft" }
        }

        fun submit(confirmation: TurnActionConfirmation) = client.submitConfirmed(confirmation, { signal }, { current })

        fun trace() = println("R13_ROUTE_TRACE " + JSONObject().put("scenario", scenario)
            .put("action", action.name).put("operationId", "op-$scenario")
            .put("events", JSONArray(events)).put("posts", JSONArray(posts)))
    }

    private companion object {
        const val SESSION = "codex:route-test"
        const val PATH = "/api/agents/sessions/codex%3Aroute-test/turn-actions"
        const val NEW_SESSION = "codex:new-session"
        const val INPUT = "original-input"
        val latestActions = listOf(TurnAction.resetSession, TurnAction.retryTurn, TurnAction.editAndResend)

        fun snapshot(action: TurnAction) = JSONObject("""{"expectedTurnId":"verified-head",
            "input":{"messageId":"$INPUT","text":"Original prompt"},
            "turnActions":{"${action.name}":{"supported":true,"available":true,
                "mode":"${if (action == TurnAction.resetSession) "newSession" else "queue"}"}}}""")
    }
}
