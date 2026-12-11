package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.AppExtensionHttpClient.Companion.toExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnPolicy
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnTarget
import com.lumi.agentpocket.ui.contract.extension.ExtensionWriteNotAuthorizedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

internal data class AndroidTestRemoteTurnTarget(
    val messageId: String,
    val nativeIndex: Int,
    val role: String,
    val fullText: String,
    private val actions: Set<String>,
    private val originalText: String,
    private val operationId: String,
    private val approval: String?,
) : ExtensionRemoteTurnTarget {
    override val supported: Set<ExtensionRemoteTurnAction>
        get() = if (role == "user") {
            setOf(ExtensionRemoteTurnAction.EDIT, ExtensionRemoteTurnAction.DELETE)
        } else {
            ExtensionRemoteTurnAction.entries.toSet()
        }

    override val authorized: Set<ExtensionRemoteTurnAction>
        get() = supported.filterTo(linkedSetOf()) { it.androidTestWireName() in actions }

    fun sameWriteIdentity(current: AndroidTestRemoteTurnTarget): Boolean =
        messageId == current.messageId &&
            nativeIndex == current.nativeIndex &&
            role == current.role &&
            fullText == current.fullText &&
            originalText == current.originalText &&
            operationId == current.operationId &&
            approval == current.approval

    fun findUniqueRow(turns: List<JSONObject>): Int {
        var found = -1
        var nativeMatches = 0
        for ((position, row) in turns.withIndex()) {
            if (row.optString("id", "") == messageId) {
                if (found != -1) return -1
                found = position
            }
            val meta = row.optJSONObject("meta")
            val idx = meta?.let(::parseIndex)
            if (idx == nativeIndex && ++nativeMatches > 1) return -1
        }
        return found
    }

    companion object {
        fun fromFields(
            messageId: String,
            role: String,
            status: String,
            operationId: String,
            text: String,
            raw: JSONObject?,
            meta: JSONObject?,
        ): AndroidTestRemoteTurnTarget? {
            val id = messageId.takeIf { it.isNotBlank() && !it.startsWith("studio-op-") } ?: return null
            val cleanRole = role.takeIf { it == "user" || it == "assistant" } ?: return null
            if (status != "final") return null
            val resolvedMeta = meta ?: raw?.optJSONObject("meta") ?: return null
            val index = parseIndex(resolvedMeta) ?: return null
            val actions = parseActions(resolvedMeta.optJSONArray("actions") ?: resolvedMeta.optJSONArray("availableActions"))
            val rawText = raw?.let { optStr(it, "rawText", "text") } ?: text
            return AndroidTestRemoteTurnTarget(
                messageId = id,
                nativeIndex = index,
                role = cleanRole,
                fullText = text,
                actions = actions,
                originalText = rawText,
                operationId = operationId,
                approval = optStr(resolvedMeta, "approval"),
            )
        }

        fun fromWire(row: JSONObject): AndroidTestRemoteTurnTarget? = fromFields(
            messageId = row.optString("id", ""),
            role = row.optString("role", ""),
            status = row.optString("status", "final"),
            operationId = row.optString("operationId", ""),
            text = row.optString("text", ""),
            raw = row,
            meta = row.optJSONObject("meta"),
        )

        private fun parseIndex(obj: JSONObject): Int? {
            for (k in listOf("turnIndex", "turn_index")) {
                if (!obj.has(k) || obj.isNull(k)) continue
                val v = obj.opt(k)
                val parsed = when (v) {
                    is Int -> v
                    is Long -> v.toInt()
                    is String -> v.trim().toIntOrNull()
                    else -> null
                }
                if (parsed != null && parsed >= 0) return parsed
            }
            return null
        }

        private fun parseActions(arr: JSONArray?): Set<String> {
            if (arr == null || arr.length() == 0) return emptySet()
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                if (arr.isNull(i)) continue
                val s = arr.optString(i, "").trim().lowercase(Locale.ROOT)
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }

        private fun optStr(obj: JSONObject, vararg keys: String): String? {
            for (k in keys) {
                if (!obj.has(k) || obj.isNull(k)) continue
                val v = obj.opt(k)
                if (v is String) return v
            }
            return null
        }
    }
}

private fun ExtensionRemoteTurnAction.androidTestWireName(): String = when (this) {
    ExtensionRemoteTurnAction.RERUN -> "rerun"
    ExtensionRemoteTurnAction.EDIT -> "edit"
    ExtensionRemoteTurnAction.DELETE -> "delete"
}

internal class AndroidTestRemoteTurnClient(
    private val post: (String, JSONObject, () -> Boolean) -> JSONObject,
    private val read: (String) -> JSONObject,
) {
    constructor(http: ExtensionHttpClient) : this(
        { path, body, canWrite -> http.requestGuardedPost(path, body, canWrite) },
        { path -> http.request("GET", path, null) },
    )

    constructor(context: Context, store: PocketStore) : this(AppExtensionHttpClient(context) { store })

    constructor(request: (String, String, JSONObject?) -> JSONObject) : this(
        { path, body, _ -> request("POST", path, body) },
        { path -> request("GET", path, null) },
    )

    fun submit(req: ExtensionRemoteTurnRequest): ExtensionRemoteTurnReceipt {
        if (!req.canWrite()) return ExtensionRemoteTurnReceipt.NotSent
        val target = req.target as? AndroidTestRemoteTurnTarget ?: return ExtensionRemoteTurnReceipt.NotSent
        val path = "/api/agents/sessions/${encode(req.sessionId)}/turn-action"
        val body = JSONObject()
            .put("operationId", req.operationId)
            .put("action", req.action.androidTestWireName())
            .put("turnIndex", target.nativeIndex)
        if (req.action == ExtensionRemoteTurnAction.EDIT) body.put("text", req.text ?: "")
        else if (req.text != null) body.put("text", req.text)
        return try {
            parseReceipt(req, target, post(path, body, req.canWrite))
        } catch (e: CancellationException) {
            throw e
        } catch (_: ExtensionWriteNotAuthorizedException) {
            ExtensionRemoteTurnReceipt.NotSent
        } catch (_: PocketHttp.WriteNotAuthorized) {
            ExtensionRemoteTurnReceipt.NotSent
        } catch (e: PocketHttp.ApiError) {
            mapSubmitError(req, target, e.toExtensionHttpError())
        } catch (e: ExtensionHttpError) {
            mapSubmitError(req, target, e)
        } catch (e: Exception) {
            when {
                PocketHttp.wasPreRequestRejected(e) -> failedReceipt(null)
                PocketHttp.wasNotForwarded(e) -> beforeAdmissionFailure()
                else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
            }
        }
    }

    fun readReceipt(req: ExtensionRemoteTurnRequest): ExtensionRemoteTurnReceipt {
        val target = req.target as? AndroidTestRemoteTurnTarget
            ?: return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        return try {
            parseReceipt(req, target, read("/api/operations/${encode(req.operationId)}"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PocketHttp.ApiError) {
            mapReadError(req, e.toExtensionHttpError())
        } catch (e: ExtensionHttpError) {
            mapReadError(req, e)
        } catch (_: Exception) {
            ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        }
    }

    private fun mapSubmitError(
        req: ExtensionRemoteTurnRequest,
        target: AndroidTestRemoteTurnTarget,
        e: ExtensionHttpError,
    ): ExtensionRemoteTurnReceipt {
        if (e.beforeRequestStage != null || e.status == 0) {
            return when {
                e.wasPreRequestRejected -> failedReceipt(e.code.ifBlank { null })
                e.wasNotForwarded -> beforeAdmissionFailure()
                else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
            }
        }
        val attached = e.detail.optJSONObject("operationReceipt")?.let { parseReceipt(req, target, it) }
        return when {
            attached?.admission == ExtensionRemoteTurnAdmission.REGISTERED -> attached
            e.code == "SESSION_CHANGE_UNCERTAIN" -> ExtensionRemoteTurnReceipt(
                ExtensionRemoteTurnStatus.UNKNOWN, false, null, ExtensionRemoteTurnAdmission.REGISTERED,
            )
            e.code == "OP_CONFLICT" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
            !e.earlierRouteFailed && (e.status == 401 || e.status == 407 || (e.status == 403 && e.wasDefinitelyRejected)) ->
                failedReceipt(e.code)
            e.wasNotForwarded || (!e.earlierRouteFailed && e.status == 503 && e.code == "SESSION_WRITES_HELD" && e.isFromGateway()) ->
                beforeAdmissionFailure()
            e.wasDefinitelyRejected -> failedReceipt(e.code)
            else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        }
    }

    private fun mapReadError(req: ExtensionRemoteTurnRequest, e: ExtensionHttpError): ExtensionRemoteTurnReceipt {
        val missing = e.status == 404 && e.code == "OPERATION_NOT_FOUND" && e.beforeRequestStage == null &&
            e.isFromGateway() && !e.confirmedNotForwarded && !e.earlierRouteFailed &&
            (e.detail.isNull("operationId") || e.detail.optString("operationId") == req.operationId)
        return ExtensionRemoteTurnReceipt(if (missing) ExtensionRemoteTurnStatus.MISSING else ExtensionRemoteTurnStatus.UNKNOWN)
    }

    private fun ExtensionHttpError.isFromGateway(): Boolean =
        (hop.isEmpty() || hop == "gateway") && (upstreamStatus == 0 || upstreamStatus == status) &&
            (upstreamCode.isEmpty() || upstreamCode == code)

    private fun beforeAdmissionFailure() = ExtensionRemoteTurnReceipt(
        ExtensionRemoteTurnStatus.UNKNOWN, true, null, ExtensionRemoteTurnAdmission.NOT_FORWARDED,
    )

    private fun parseReceipt(
        req: ExtensionRemoteTurnRequest,
        target: AndroidTestRemoteTurnTarget,
        wire: JSONObject,
    ): ExtensionRemoteTurnReceipt {
        val detail = wire.optJSONObject("result") ?: wire
        if (wire.optString("operationId") != req.operationId ||
            listOf(wire, detail).any { !it.isNull("sessionId") && it.optString("sessionId") != req.sessionId }
        ) return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        val outer = wire.optString("receiptState")
        if (outer == "rejected") {
            return failedReceipt(wire.optString("error")).copy(admission = ExtensionRemoteTurnAdmission.REGISTERED)
        }
        if (outer == "accepted" && detail === wire) {
            return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.ACCEPTED, false, null, ExtensionRemoteTurnAdmission.REGISTERED)
        }
        val recorded = outer in setOf("accepted", "uncertain", "completed", "queued", "applied")
        val unconfirmed = ExtensionRemoteTurnReceipt(
            ExtensionRemoteTurnStatus.UNKNOWN, false, null,
            if (recorded) ExtensionRemoteTurnAdmission.REGISTERED else ExtensionRemoteTurnAdmission.UNCONFIRMED,
        )
        if (detail.optString("operationId") != req.operationId ||
            detail.optString("action") != req.action.androidTestWireName() ||
            detail.optInt("turnIndex", -1) != target.nativeIndex
        ) return unconfirmed
        return when (detail.optString("state")) {
            "queued" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.QUEUED, false, null, ExtensionRemoteTurnAdmission.REGISTERED)
            "applied" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.APPLIED, false, null, ExtensionRemoteTurnAdmission.REGISTERED)
            "completed" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.COMPLETED, false, null, ExtensionRemoteTurnAdmission.REGISTERED)
            "failed", "rejected" -> failedReceipt(detail.optString("error")).copy(admission = ExtensionRemoteTurnAdmission.REGISTERED)
            else -> unconfirmed
        }
    }

    private fun failedReceipt(code: String?): ExtensionRemoteTurnReceipt {
        val label = when (code) {
            "STUDIO_TURN_CHANGED" -> R.string.remote_turn_changed
            "STUDIO_WORKER_CHANGED" -> R.string.remote_turn_failed
            else -> null
        }
        return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.FAILED, false, label)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

internal fun androidTestRemoteTurnPolicy(
    onSubmit: (ExtensionRemoteTurnRequest, (ExtensionRemoteTurnReceipt) -> Unit) -> Unit,
    onReadReceipt: (ExtensionRemoteTurnRequest, (ExtensionRemoteTurnReceipt) -> Unit) -> Unit,
): ExtensionRemoteTurnPolicy = object : ExtensionRemoteTurnPolicy {
    override val requiresLiveWriteTracking: Boolean = true
    override val requiresSendCapability: Boolean = true
    override val canReadReceipt: Boolean = true

    override fun extractTarget(
        messageId: String,
        role: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = extractTarget(
        messageId, role, raw?.optString("status", "final") ?: "final",
        raw?.optString("operationId", "") ?: "", text, raw, meta,
    )

    override fun extractTarget(
        messageId: String,
        role: String,
        status: String,
        operationId: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = AndroidTestRemoteTurnTarget.fromFields(
        messageId, role, status, operationId, text, raw, meta,
    )

    override fun matchesTurn(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
        action: ExtensionRemoteTurnAction?,
    ): Boolean {
        if (target !is AndroidTestRemoteTurnTarget) return false
        val current = turns.getOrNull(target.findUniqueRow(turns))?.let(AndroidTestRemoteTurnTarget::fromWire) ?: return false
        return if (action == null) current == target else target.sameWriteIdentity(current) && action in current.authorized
    }

    override fun sameWriteIdentity(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is AndroidTestRemoteTurnTarget && current is AndroidTestRemoteTurnTarget &&
        previous.sameWriteIdentity(current)

    override fun findUniqueRowIndex(target: ExtensionRemoteTurnTarget, turns: List<JSONObject>): Int =
        if (target is AndroidTestRemoteTurnTarget) target.findUniqueRow(turns) else -1

    override fun sameOperationTarget(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is AndroidTestRemoteTurnTarget && current is AndroidTestRemoteTurnTarget &&
        previous.nativeIndex == current.nativeIndex

    override fun sameReceiptSource(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
        sameMessageId: Boolean,
    ): Boolean = previous is AndroidTestRemoteTurnTarget && current is AndroidTestRemoteTurnTarget &&
        previous.role == current.role && previous.nativeIndex == current.nativeIndex

    override fun submit(request: ExtensionRemoteTurnRequest, onFinished: (ExtensionRemoteTurnReceipt) -> Unit) =
        onSubmit(request, onFinished)

    override fun readReceipt(request: ExtensionRemoteTurnRequest, onFinished: (ExtensionRemoteTurnReceipt) -> Unit) =
        onReadReceipt(request, onFinished)
}

internal fun androidTestRegistryFor(
    platformId: String,
    extPolicy: ExtensionRemoteTurnPolicy,
    onRequestRecorded: (RemoteTurnRequest) -> Unit = {},
    onReceiptFinished: (RemoteTurnReceipt) -> Unit = {},
    onReadFinished: (RemoteTurnReceipt) -> Unit = {},
): ChatPlatformRegistry {
    lateinit var registry: ChatPlatformRegistry
    val policy = object : RemoteTurnPolicy {
        private val adapter by lazy { ExtensionRemoteTurnPolicyAdapter(extPolicy, registry) }
        override val requiresLiveWriteTracking: Boolean get() = adapter.requiresLiveWriteTracking
        override val requiresSendCapability: Boolean get() = adapter.requiresSendCapability
        override val canReadReceipt: Boolean get() = adapter.canReadReceipt
        override fun target(node: PocketModels.TurnNode): RemoteTurnTarget? = adapter.target(node)
        override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean =
            adapter.matches(target, history)
        override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData, action: RemoteTurnAction): Boolean =
            adapter.matches(target, history, action)
        override fun sameWriteIdentity(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
            adapter.sameWriteIdentity(previous, current)
        override fun findUniqueRowIndex(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Int =
            adapter.findUniqueRowIndex(target, history)
        override fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
            adapter.sameOperationTarget(previous, current)
        override fun sameReceiptSource(previous: RemoteTurnTarget, current: RemoteTurnTarget, sameMessageId: Boolean): Boolean =
            adapter.sameReceiptSource(previous, current, sameMessageId)
        override fun submit(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) {
            onRequestRecorded(request)
            adapter.submit(inspect, request) { r ->
                finished(r)
                onReceiptFinished(r)
            }
        }
        override fun readReceipt(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) {
            adapter.readReceipt(inspect, request) { r ->
                finished(r)
                onReadFinished(r)
            }
        }
    }
    registry = ChatPlatformRegistry(
        mapOf(platformId to ChatPlatformPolicy(opensRemoteModelControls = true, remoteTurns = policy)),
    )
    return registry
}

internal fun CoroutineScope.runAsyncReceipt(
    work: () -> ExtensionRemoteTurnReceipt,
    onDone: (ExtensionRemoteTurnReceipt) -> Unit,
) {
    launch(Dispatchers.IO) {
        val receipt = work()
        withContext(Dispatchers.Main) { onDone(receipt) }
    }
}
