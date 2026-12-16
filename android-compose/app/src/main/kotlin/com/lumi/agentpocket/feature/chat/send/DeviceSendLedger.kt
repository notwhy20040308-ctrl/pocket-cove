package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class DeviceDelivery(
    val source: DeviceSessionTarget,
    val target: DeviceSessionTarget,
    val title: String,
    val fingerprint: String,
    val operationId: String = UUID.randomUUID().toString(),
    val state: String = "uncertain",
    val reference: String = "",
    val draft: DeviceDraft? = null,
    val rejectedFileLimit: Int? = null,
    val delegated: Boolean = false,
    val revision: Long = -1L,
    val transferred: Int = 0,
    val bytes: Int = 0,
    val answer: String = "",
    val turnId: String = "",
) {
    val pending get() = state !in TERMINAL_RECEIPT_STATES && state !in setOf("returned", "return_rejected")

    fun encode(): JSONObject = JSONObject()
        .put("from", source.gatewayId).put("fromSid", source.sessionId)
        .put("to", target.gatewayId).put("sid", target.sessionId)
        .put("title", title).put("fingerprint", fingerprint)
        .put("operationId", operationId).put("state", state).put("reference", reference)
        .put("draft", draft?.encode())
        .put("rejectedFileLimit", rejectedFileLimit)
        .put("delegated", delegated).put("revision", revision)
        .put("transferred", transferred).put("bytes", bytes)
        .put("answer", answer).put("turnId", turnId)

    companion object {
        fun decode(row: JSONObject) = DeviceDelivery(
            DeviceSessionTarget(row.getString("from"), row.getString("fromSid")),
            DeviceSessionTarget(row.getString("to"), row.getString("sid")),
            row.getString("title"), row.getString("fingerprint"),
            row.getString("operationId"), row.getString("state"), row.optString("reference"),
            row.optJSONObject("draft")?.let(DeviceDraft::decode),
            row.optInt("rejectedFileLimit").takeIf { it > 0 },
            row.optBoolean("delegated"), row.optLong("revision", -1L),
            row.optInt("transferred"), row.optInt("bytes"),
            row.optString("answer"), row.optString("turnId"),
        )
    }
}

internal class DeviceSendLedger(
    private val read: () -> String,
    private val write: (String) -> Unit,
) {
    fun entries(): List<DeviceDelivery> {
        val data = JSONArray(read())
        return List(data.length()) { DeviceDelivery.decode(data.getJSONObject(it)) }
    }

    private fun save(entry: DeviceDelivery) {
        val all = listOf(entry) + entries().filterNot { it.operationId == entry.operationId }
        val recent = all.filterNot { it.pending }.take(40).toSet()
        val json = JSONArray()
        all.filter { it.pending || it in recent }.forEach { json.put(it.encode()) }
        write(json.toString())
        check(entries().first() == entry)
    }

    private fun prior(command: DeviceDelivery) = entries().firstOrNull {
        it.operationId == command.operationId ||
            (it.pending && it.source == command.source && it.target == command.target && it.fingerprint == command.fingerprint)
    }

    fun stage(command: DeviceDelivery): DeviceDelivery = synchronized(lock) {
        require(command.state == "staged" && command.draft != null)
        prior(command) ?: command.also(::save)
    }

    fun stagedUpload(command: DeviceDelivery, post: (String, JSONObject) -> JSONObject): (String, JSONObject) -> JSONObject =
        { path, body ->
            check(command.state == "staged" && entries().any { it == command }) { "Staged transfer no longer active" }
            post(path, body)
        }

    fun cancelStage(
        command: DeviceDelivery,
        state: String = "cancelled",
        rejectedFileLimit: Int? = null,
    ): DeviceDelivery = synchronized(lock) {
        val current = entries().firstOrNull { it.operationId == command.operationId } ?: return command
        if (current != command || current.state != "staged" || current.delegated) return current
        current.copy(state = state, draft = null, rejectedFileLimit = rejectedFileLimit).also(::save)
    }

    fun postStaged(command: DeviceDelivery, post: () -> JSONObject): DeviceDelivery {
        val claimed = synchronized(lock) {
            val current = entries().firstOrNull { it.operationId == command.operationId } ?: return command
            if (current != command || current.state != "staged" || current.delegated) return current
            current.copy(state = "uncertain", draft = null).also(::save)
        }
        return dispatch(claimed, post)
    }

    fun submit(command: DeviceDelivery, post: () -> JSONObject): DeviceDelivery {
        synchronized(lock) {
            prior(command)?.let { return it }
            save(command)
        }
        return dispatch(command, post)
    }

    private fun dispatch(command: DeviceDelivery, post: () -> JSONObject): DeviceDelivery {
        val response = try {
            post()
        } catch (e: Exception) {
            if (!PocketHttp.wasNotForwarded(e) && !(e is PocketHttp.ApiError && PocketHttp.wasDefinitelyRejected(e))) {
                return command
            }
            if (command.delegated) return synchronized(lock) {
                val latest = entries().firstOrNull { it.operationId == command.operationId }
                if (latest == command) command.copy(state = "rejected").also(::save) else latest ?: command
            }
            JSONObject().put("state", "rejected")
        }
        return if (command.delegated) {
            acceptDelegation(command, response.optJSONObject("delegation") ?: return command)
        } else accept(command, response)
    }

    fun acceptDelegation(entry: DeviceDelivery, row: JSONObject): DeviceDelivery = synchronized(lock) {
        val current = entries().firstOrNull { it.operationId == entry.operationId } ?: return entry
        val revision = row.optLong("revision", -1)
        fun matches(field: String, expected: DeviceSessionTarget): Boolean {
            val address = row.optJSONObject(field) ?: return false
            return address.optString("gatewayId").equals(expected.gatewayId, true) &&
                address.optString("sessionId") == expected.sessionId
        }
        if (!current.delegated || !current.pending || revision < current.revision ||
            current.operationId != row.optString("operationId") ||
            !matches("source", current.source) || !matches("target", current.target)
        ) return current
        val state = row.optString("state")
        val turn = row.optString("turnId")
        if (state !in delegationStates || (state in setOf("returning", "returned") && turn.isBlank())) return current
        current.copy(
            state = state, revision = revision, reference = row.optString("reference"),
            transferred = row.optInt("transferred"), bytes = row.optInt("bytes"),
            turnId = turn, answer = if (turn.isBlank()) "" else row.optString("answer"),
        ).also { if (it != current) save(it) }
    }

    fun accept(entry: DeviceDelivery, response: JSONObject): DeviceDelivery = synchronized(lock) {
        val current = entries().firstOrNull { it.operationId == entry.operationId } ?: return entry
        if (current.delegated || !current.pending || current.state == "staged" || current.target != entry.target) return current
        val parsed = SessionSendController.parseOperationReceipt(response)
        for (obj in listOfNotNull(response, response.optJSONObject("operation"))) {
            if (obj.optString("operationId").ifBlank { entry.operationId } != entry.operationId ||
                obj.optString("sessionId").ifBlank { entry.target.sessionId } != entry.target.sessionId ||
                !obj.optString("gatewayId").ifBlank { entry.target.gatewayId }.equals(entry.target.gatewayId, true)
            ) return current
        }
        val next = effectiveDraftReceiptState(parsed.state, "", parsed.queueDisposition)
        if (next !in TERMINAL_RECEIPT_STATES && next !in setOf("accepted", "queued", "running")) return current
        current.copy(state = next, reference = parsed.reference.ifBlank { current.reference }).also(::save)
    }

    companion object {
        private val lock = Any()
        private val delegationStates = setOf(
            "staged", "claimed", "transferring", "accepted", "running", "returning",
            "returned", "checking", "cancelled", "failed", "rejected", "return_rejected",
        )

        fun forStore(store: PocketStore): DeviceSendLedger {
            val key = "device_deliveries_v1"
            return DeviceSendLedger({ store.get(key, "[]") }, { store.put(key, it) })
        }
    }
}
