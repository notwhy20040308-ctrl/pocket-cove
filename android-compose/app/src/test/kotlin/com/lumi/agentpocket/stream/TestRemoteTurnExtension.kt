package com.lumi.agentpocket

import com.lumi.agentpocket.AppExtensionHttpClient.Companion.toExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnPolicy
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnTarget
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

internal data class FakeRemoteTurnTarget(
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
        get() = supported.filterTo(linkedSetOf()) { it.wireName() in actions }

    fun sameWriteIdentity(current: FakeRemoteTurnTarget): Boolean =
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
            val meta = row.optJSONObject("meta")?.let(::metaSource)
            val idx = meta?.let(::parseTurnIndex)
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
        ): FakeRemoteTurnTarget? {
            val id = messageId.takeIf { it.isNotBlank() && !it.startsWith("studio-op-") } ?: return null
            val cleanRole = role.takeIf { it == "user" || it == "assistant" } ?: return null
            if (status != "final") return null
            val resolvedMeta = meta ?: raw?.optJSONObject("meta") ?: return null
            val source = metaSource(resolvedMeta)
            val index = parseTurnIndex(source) ?: return null
            val actions = parseActionSet(source.optJSONArray("actions") ?: source.optJSONArray("availableActions"))
            val rawText = raw?.let { optRawString(it, "rawText", "text") } ?: text
            return FakeRemoteTurnTarget(
                messageId = id,
                nativeIndex = index,
                role = cleanRole,
                fullText = text,
                actions = actions,
                originalText = rawText,
                operationId = operationId,
                approval = optRawString(resolvedMeta, "approval"),
            )
        }

        fun fromWire(row: JSONObject): FakeRemoteTurnTarget? = fromFields(
            messageId = row.optString("id", ""),
            role = row.optString("role", ""),
            status = row.optString("status", "final"),
            operationId = row.optString("operationId", ""),
            text = row.optString("text", ""),
            raw = row,
            meta = row.optJSONObject("meta"),
        )

        private fun metaSource(meta: JSONObject): JSONObject {
            val hasDirect = meta.has("turnIndex") || meta.has("turn_index") || meta.has("actions") ||
                meta.has("availableActions")
            if (hasDirect) return meta
            return meta.optJSONObject("remote")
                ?: meta.optJSONObject("aiStudio")
                ?: meta.optJSONObject("aistudio")
                ?: meta
        }

        private fun parseTurnIndex(obj: JSONObject): Int? {
            for (key in listOf("turnIndex", "turn_index")) {
                if (!obj.has(key) || obj.isNull(key)) continue
                val v = obj.opt(key)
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

        private fun parseActionSet(arr: JSONArray?): Set<String> {
            if (arr == null || arr.length() == 0) return emptySet()
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                if (arr.isNull(i)) continue
                val s = arr.optString(i, "").trim().lowercase(Locale.ROOT)
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }

        private fun optRawString(obj: JSONObject, vararg keys: String): String? {
            for (key in keys) {
                if (!obj.has(key) || obj.isNull(key)) continue
                val v = obj.opt(key)
                if (v is String) return v
            }
            return null
        }
    }
}

internal fun ExtensionRemoteTurnAction.wireName(): String = when (this) {
    ExtensionRemoteTurnAction.RERUN -> "rerun"
    ExtensionRemoteTurnAction.EDIT -> "edit"
    ExtensionRemoteTurnAction.DELETE -> "delete"
}

internal fun RemoteTurnAction.testWireName(): String = when (this) {
    RemoteTurnAction.RERUN -> "rerun"
    RemoteTurnAction.EDIT -> "edit"
    RemoteTurnAction.DELETE -> "delete"
}

internal class FakeRemoteTurnPolicy(
    private val onSubmit: (ExtensionRemoteTurnRequest, (ExtensionRemoteTurnReceipt) -> Unit) -> Unit = { _, done ->
        done(ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.COMPLETED))
    },
    private val onReadReceipt: (ExtensionRemoteTurnRequest, (ExtensionRemoteTurnReceipt) -> Unit) -> Unit = { _, done ->
        done(ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN))
    },
) : ExtensionRemoteTurnPolicy {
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
        messageId = messageId,
        role = role,
        status = raw?.optString("status", "final") ?: "final",
        operationId = raw?.optString("operationId", "") ?: "",
        text = text,
        raw = raw,
        meta = meta,
    )

    override fun extractTarget(
        messageId: String,
        role: String,
        status: String,
        operationId: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = FakeRemoteTurnTarget.fromFields(
        messageId = messageId,
        role = role,
        status = status,
        operationId = operationId,
        text = text,
        raw = raw,
        meta = meta,
    )

    override fun matchesTurn(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
        action: ExtensionRemoteTurnAction?,
    ): Boolean {
        if (target !is FakeRemoteTurnTarget) return false
        val current = turns.getOrNull(target.findUniqueRow(turns))?.let(FakeRemoteTurnTarget::fromWire) ?: return false
        if (action == null) return current == target
        return target.sameWriteIdentity(current) && action in current.authorized
    }

    override fun sameWriteIdentity(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is FakeRemoteTurnTarget &&
        current is FakeRemoteTurnTarget &&
        previous.sameWriteIdentity(current)

    override fun findUniqueRowIndex(target: ExtensionRemoteTurnTarget, turns: List<JSONObject>): Int =
        if (target is FakeRemoteTurnTarget) target.findUniqueRow(turns) else -1

    override fun sameOperationTarget(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is FakeRemoteTurnTarget &&
        current is FakeRemoteTurnTarget &&
        previous.nativeIndex == current.nativeIndex

    override fun sameReceiptSource(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
        sameMessageId: Boolean,
    ): Boolean = previous is FakeRemoteTurnTarget &&
        current is FakeRemoteTurnTarget &&
        previous.role == current.role &&
        previous.nativeIndex == current.nativeIndex

    override fun submit(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    ) = onSubmit(request, onFinished)

    override fun readReceipt(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    ) = onReadReceipt(request, onFinished)
}

internal class FakeRemoteTurnHttpClient(
    private val request: (String, String, JSONObject?) -> JSONObject,
) {
    fun submit(req: ExtensionRemoteTurnRequest): ExtensionRemoteTurnReceipt {
        if (!req.canWrite()) return ExtensionRemoteTurnReceipt.NotSent
        val target = req.target as? FakeRemoteTurnTarget ?: return ExtensionRemoteTurnReceipt.NotSent
        val path = "/api/agents/sessions/${encode(req.sessionId)}/turn-action"
        val body = JSONObject()
            .put("operationId", req.operationId)
            .put("action", req.action.wireName())
            .put("turnIndex", target.nativeIndex)
        if (req.action == ExtensionRemoteTurnAction.EDIT) {
            body.put("text", req.text ?: "")
        } else if (req.text != null) {
            body.put("text", req.text)
        }
        return try {
            parseReceipt(req, target, request("POST", path, body))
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
        val target = req.target as? FakeRemoteTurnTarget
            ?: return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        return try {
            parseReceipt(req, target, request("GET", "/api/operations/${encode(req.operationId)}", null))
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
        target: FakeRemoteTurnTarget,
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
                status = ExtensionRemoteTurnStatus.UNKNOWN,
                retrySameRequest = false,
                failureLabelRes = null,
                admission = ExtensionRemoteTurnAdmission.REGISTERED,
            )
            e.code == "OP_CONFLICT" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
            !e.earlierRouteFailed && (
                e.status == 401 || e.status == 407 || (e.status == 403 && e.wasDefinitelyRejected)
                ) -> failedReceipt(e.code)
            e.wasNotForwarded || (
                !e.earlierRouteFailed && e.status == 503 && e.code == "SESSION_WRITES_HELD" && e.isFromGateway()
                ) -> beforeAdmissionFailure()
            e.wasDefinitelyRejected -> failedReceipt(e.code)
            else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        }
    }

    private fun mapReadError(req: ExtensionRemoteTurnRequest, e: ExtensionHttpError): ExtensionRemoteTurnReceipt {
        val missing = e.status == 404 &&
            e.code == "OPERATION_NOT_FOUND" &&
            e.beforeRequestStage == null &&
            e.isFromGateway() &&
            !e.confirmedNotForwarded &&
            !e.earlierRouteFailed &&
            (e.detail.isNull("operationId") || e.detail.optString("operationId") == req.operationId)
        return ExtensionRemoteTurnReceipt(
            if (missing) ExtensionRemoteTurnStatus.MISSING else ExtensionRemoteTurnStatus.UNKNOWN,
        )
    }

    private fun ExtensionHttpError.isFromGateway(): Boolean =
        (hop.isEmpty() || hop == "gateway") &&
            (upstreamStatus == 0 || upstreamStatus == status) &&
            (upstreamCode.isEmpty() || upstreamCode == code)

    private fun beforeAdmissionFailure(): ExtensionRemoteTurnReceipt = ExtensionRemoteTurnReceipt(
        status = ExtensionRemoteTurnStatus.UNKNOWN,
        retrySameRequest = true,
        failureLabelRes = null,
        admission = ExtensionRemoteTurnAdmission.NOT_FORWARDED,
    )

    private fun parseReceipt(
        req: ExtensionRemoteTurnRequest,
        target: FakeRemoteTurnTarget,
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
            return registeredReceipt(ExtensionRemoteTurnStatus.ACCEPTED)
        }
        val recorded = outer in setOf("accepted", "uncertain", "completed", "queued", "applied")
        val unconfirmed = ExtensionRemoteTurnReceipt(
            status = ExtensionRemoteTurnStatus.UNKNOWN,
            retrySameRequest = false,
            failureLabelRes = null,
            admission = if (recorded) ExtensionRemoteTurnAdmission.REGISTERED else ExtensionRemoteTurnAdmission.UNCONFIRMED,
        )
        if (detail.optString("operationId") != req.operationId ||
            detail.optString("action") != req.action.wireName() ||
            detail.optInt("turnIndex", -1) != target.nativeIndex
        ) return unconfirmed
        return when (detail.optString("state")) {
            "queued" -> registeredReceipt(ExtensionRemoteTurnStatus.QUEUED)
            "applied" -> registeredReceipt(ExtensionRemoteTurnStatus.APPLIED)
            "completed" -> registeredReceipt(ExtensionRemoteTurnStatus.COMPLETED)
            "failed", "rejected" -> failedReceipt(detail.optString("error")).copy(
                admission = ExtensionRemoteTurnAdmission.REGISTERED,
            )
            else -> unconfirmed
        }
    }

    private fun registeredReceipt(status: ExtensionRemoteTurnStatus) = ExtensionRemoteTurnReceipt(
        status = status,
        retrySameRequest = false,
        failureLabelRes = null,
        admission = ExtensionRemoteTurnAdmission.REGISTERED,
    )

    private fun failedReceipt(code: String?): ExtensionRemoteTurnReceipt {
        val label = when (code) {
            "STUDIO_TURN_CHANGED" -> R.string.remote_turn_changed
            "STUDIO_WORKER_CHANGED" -> R.string.remote_turn_failed
            else -> null
        }
        return ExtensionRemoteTurnReceipt(
            status = ExtensionRemoteTurnStatus.FAILED,
            retrySameRequest = false,
            failureLabelRes = label,
        )
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

internal fun fakeRemotePlatformExtension(
    platformId: String = "remote-ext",
    aliases: Set<String> = emptySet(),
    displayName: String = "Remote Ext",
    opensRemoteModelControls: Boolean = true,
    allowsAttachments: Boolean = false,
    showTelemetryTopStrip: Boolean = false,
    companionBubbleStyle: Boolean = false,
    declaresGatewayTurnActions: Boolean = false,
    quickJumpPriority: Int = 0,
    remoteTurnPolicy: ExtensionRemoteTurnPolicy? = null,
): ChatPlatformExtension = object : ChatPlatformExtension {
    override val platformId: String = platformId
    override val aliases: Set<String> = aliases
    override val displayName: String = displayName
    override val opensRemoteModelControls: Boolean = opensRemoteModelControls
    override val allowsAttachments: Boolean = allowsAttachments
    override val showTelemetryTopStrip: Boolean = showTelemetryTopStrip
    override val companionBubbleStyle: Boolean = companionBubbleStyle
    override val declaresGatewayTurnActions: Boolean = declaresGatewayTurnActions
    override val quickJumpPriority: Int = quickJumpPriority
    override val remoteTurnPolicy: ExtensionRemoteTurnPolicy? = remoteTurnPolicy

    override fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean,
    ): Boolean = if (!showTelemetryTopStrip) {
        isFixture || hasModelSettings || hasContextData
    } else {
        true
    }
}
