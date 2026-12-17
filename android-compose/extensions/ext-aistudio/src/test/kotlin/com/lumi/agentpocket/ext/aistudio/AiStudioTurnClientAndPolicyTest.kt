package com.lumi.agentpocket.ext.aistudio

import android.content.Context
import android.content.ContextWrapper
import com.lumi.agentpocket.ui.contract.extension.ExtensionHostServices
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionKeyValueStore
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import com.lumi.agentpocket.ui.contract.extension.ExtensionWriteNotAuthorizedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioTurnClientAndPolicyTest {

    @Test
    fun policyExtractsSnapshotAndRejectsOptimisticOrNonFinalRows() {
        val policy = AiStudioRemoteTurnPolicy(AiStudioController(fakeHost()))
        val meta = JSONObject().put("turnIndex", 2).put("actions", JSONArray().put("rerun").put("delete"))

        val valid = policy.extractTarget(
            messageId = "m-2",
            role = "assistant",
            status = "final",
            operationId = "op-0",
            text = "Hello",
            raw = JSONObject().put("text", "Hello"),
            meta = meta,
        )
        assertNotNull(valid)
        assertEquals(setOf(ExtensionRemoteTurnAction.RERUN, ExtensionRemoteTurnAction.DELETE), valid!!.authorized)
        assertEquals(ExtensionRemoteTurnAction.entries.toSet(), valid.supported)

        val user = policy.extractTarget(
            messageId = "m-1",
            role = "user",
            status = "final",
            operationId = "",
            text = "Ask",
            raw = JSONObject().put("text", "Ask"),
            meta = JSONObject().put("turnIndex", 1).put("actions", JSONArray().put("edit").put("rerun")),
        )
        assertNotNull(user)
        assertEquals(setOf(ExtensionRemoteTurnAction.EDIT, ExtensionRemoteTurnAction.DELETE), user!!.supported)
        assertEquals(setOf(ExtensionRemoteTurnAction.EDIT), user.authorized)

        assertNull(policy.extractTarget("studio-op-1", "user", "final", "", "Ask", null, meta))
        assertNull(policy.extractTarget("m-2", "assistant", "streaming", "", "Hello", null, meta))
        assertNull(policy.extractTarget("m-2", "system", "final", "", "Sys", null, meta))
    }

    @Test
    fun policyMatchesUniqueRowAndDetectsDuplicateNativeIndexOrTextDrift() {
        val policy = AiStudioRemoteTurnPolicy(AiStudioController(fakeHost()))
        val row = turnRow(id = "m-1", index = 1, role = "assistant", text = "Answer", actions = listOf("rerun", "delete"))
        val target = policy.extractTarget("m-1", "assistant", "final", "", "Answer", row, row.getJSONObject("meta"))!!

        assertTrue(policy.matchesTurn(target, listOf(row), null))
        assertTrue(policy.matchesTurn(target, listOf(row), ExtensionRemoteTurnAction.RERUN))
        assertFalse(policy.matchesTurn(target, listOf(row), ExtensionRemoteTurnAction.EDIT))
        assertEquals(0, policy.findUniqueRowIndex(target, listOf(row)))

        val duplicateIndex = turnRow(id = "m-dup", index = 1, role = "assistant", text = "Other", actions = listOf("rerun"))
        assertEquals(-1, policy.findUniqueRowIndex(target, listOf(row, duplicateIndex)))
        assertFalse(policy.matchesTurn(target, listOf(row, duplicateIndex), ExtensionRemoteTurnAction.RERUN))

        val drifted = turnRow(id = "m-1", index = 1, role = "assistant", text = "Changed", actions = listOf("rerun", "delete"))
        assertFalse(policy.matchesTurn(target, listOf(drifted), ExtensionRemoteTurnAction.RERUN))

        val refreshedAuth = turnRow(id = "m-1", index = 1, role = "assistant", text = "Answer", actions = listOf("delete"))
        assertTrue(policy.matchesTurn(target, listOf(refreshedAuth), ExtensionRemoteTurnAction.DELETE))
        assertFalse(policy.matchesTurn(target, listOf(refreshedAuth), ExtensionRemoteTurnAction.RERUN))
    }

    @Test
    fun turnClientHandlesGuardedRefusalReceiptsAndGatewayErrorCodes() {
        val row = turnRow(id = "m-2", index = 2, role = "assistant", text = "Body", actions = listOf("delete"))
        val snapshot = AiStudioTurnSnapshot.fromWireJson(row)!!
        val cmd = AiStudioTurnCommand("aistudio:s1", "op-123", AiStudioTurnAction.DELETE, snapshot, null)

        // Pre-submit authorization denied -> NotSent without hitting network
        var called = false
        val deniedClient = AiStudioTurnClient { _, _, _ ->
            called = true
            JSONObject()
        }
        assertEquals(ExtensionRemoteTurnReceipt.NotSent, deniedClient.submit(cmd) { false })
        assertFalse(called)

        // Guarded write refusal during POST -> NotSent
        val refusedClient = AiStudioTurnClient(
            post = { _, _, _ -> throw ExtensionWriteNotAuthorizedException() },
            read = { JSONObject() },
        )
        assertEquals(ExtensionRemoteTurnReceipt.NotSent, refusedClient.submit(cmd))

        // Successful applied receipt
        val okClient = AiStudioTurnClient { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/agents/sessions/aistudio%3As1/turn-action", path)
            assertEquals("op-123", body!!.getString("operationId"))
            assertEquals("delete", body.getString("action"))
            assertEquals(2, body.getInt("turnIndex"))
            JSONObject()
                .put("operationId", "op-123")
                .put("sessionId", "aistudio:s1")
                .put("receiptState", "applied")
                .put(
                    "result",
                    JSONObject()
                        .put("operationId", "op-123")
                        .put("action", "delete")
                        .put("turnIndex", 2)
                        .put("state", "applied"),
                )
        }
        val applied = okClient.submit(cmd)
        assertEquals(ExtensionRemoteTurnStatus.APPLIED, applied.status)
        assertEquals(ExtensionRemoteTurnAdmission.REGISTERED, applied.admission)

        // STUDIO_TURN_CHANGED maps to specific failure label
        val changedClient = AiStudioTurnClient { _, _, _ ->
            throw ExtensionHttpError(
                status = 409,
                code = "STUDIO_TURN_CHANGED",
                message = "changed",
                wasDefinitelyRejected = true,
            )
        }
        val changed = changedClient.submit(cmd)
        assertEquals(ExtensionRemoteTurnStatus.FAILED, changed.status)
        assertEquals(R.string.aistudio_remote_turn_failure_turn_changed, changed.failureLabelRes)

        // 503 SESSION_WRITES_HELD from gateway -> retryable NOT_FORWARDED
        val heldClient = AiStudioTurnClient { _, _, _ ->
            throw ExtensionHttpError(
                status = 503,
                code = "SESSION_WRITES_HELD",
                message = "held",
                hop = "gateway",
            )
        }
        val held = heldClient.submit(cmd)
        assertEquals(ExtensionRemoteTurnStatus.UNKNOWN, held.status)
        assertTrue(held.retrySameRequest)
        assertEquals(ExtensionRemoteTurnAdmission.NOT_FORWARDED, held.admission)

        // 404 OPERATION_NOT_FOUND from gateway -> MISSING on readReceipt
        val missingClient = AiStudioTurnClient { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/api/operations/op-123", path)
            throw ExtensionHttpError(
                status = 404,
                code = "OPERATION_NOT_FOUND",
                message = "missing",
                hop = "gateway",
                detail = JSONObject().put("operationId", "op-123"),
            )
        }
        assertEquals(ExtensionRemoteTurnStatus.MISSING, missingClient.readReceipt(cmd).status)
    }

    private fun turnRow(
        id: String,
        index: Int,
        role: String,
        text: String,
        actions: List<String>,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("role", role)
        .put("status", "final")
        .put("text", text)
        .put(
            "meta",
            JSONObject()
                .put("turnIndex", index)
                .put("actions", JSONArray(actions)),
        )

    private fun fakeHost(): ExtensionHostServices = object : ExtensionHostServices {
        override val appContext: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }
        override val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        override val kvStore: ExtensionKeyValueStore = object : ExtensionKeyValueStore {
            override val hostId: String = "test-host"
            override fun get(key: String, fallback: String): String = fallback
            override fun put(key: String, value: String) = Unit
        }
        override val http: ExtensionHttpClient = object : ExtensionHttpClient {
            override fun request(method: String, path: String, body: JSONObject?): JSONObject = JSONObject()
            override fun requestGuardedPost(path: String, body: JSONObject?, canWrite: () -> Boolean): JSONObject = JSONObject()
        }
        override fun showToast(message: String) = Unit
        override fun localizedString(resId: Int, vararg args: Any): String = ""
        override fun formatError(error: Throwable?, scene: String): String = error?.message.orEmpty()
        override fun notifySessionMutated(sessionId: String?) = Unit
        override fun registerDiagnosticRoute(pathPrefix: String, action: String, uiLabelRes: Int, networkLabelRes: Int) = Unit
    }
}
