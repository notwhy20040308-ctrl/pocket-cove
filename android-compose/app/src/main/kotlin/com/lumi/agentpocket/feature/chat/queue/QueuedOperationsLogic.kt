package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import org.json.JSONObject
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * First-class representation of a queued/waiting message shown in the dedicated
 * composer-docked [QueuedMessagesTray] instead of polluting the committed chat stream (ISS-037 / ISS-091).
 */
data class QueuedOperationItem(
    val operationId: String,
    val reference: String = "",
    val text: String = "",
    val receiptState: String = "queued",
    val waitReason: String = "",
    val waitingAhead: String = "",
    val createdAt: String = "",
    val canCancel: Boolean? = null,
    val canPromote: Boolean? = null,
    val textTruncated: Boolean = false
) {
    fun displayRef(): String = WorkbenchModels.formatDisplayRef(reference, operationId)

    fun waitReasonLabel(): String {
        val reason = waitReason.trim().uppercase(Locale.ROOT)
        val ahead = waitingAhead.trim()
        return when {
            reason == "WAITING_FOR_QUEUE_HEAD" && ahead.isNotEmpty() -> "排在 $ahead 后"
            reason == "WAITING_FOR_ACTIVE_TURN" -> "等待本轮结束"
            reason == "WAITING_FOR_NATIVE_CONFIRMATION" -> "等待平台确认"
            reason == "WAITING_FOR_NATIVE_PREPARATION" -> "准备入队"
            receiptState.equals("accepted", ignoreCase = true) -> "已受理排队"
            else -> "排队等待中"
        }
    }

    @Composable
    fun localizedWaitReasonLabel(): String {
        val reason = waitReason.trim().uppercase(Locale.ROOT)
        val ahead = waitingAhead.trim()
        return when {
            reason == "WAITING_FOR_QUEUE_HEAD" && ahead.isNotEmpty() -> stringResource(R.string.chat_queue_wait_behind, ahead)
            reason == "WAITING_FOR_ACTIVE_TURN" -> stringResource(R.string.chat_queue_wait_active_turn)
            reason == "WAITING_FOR_NATIVE_CONFIRMATION" -> stringResource(R.string.chat_queue_wait_native_confirm)
            reason == "WAITING_FOR_NATIVE_PREPARATION" -> stringResource(R.string.chat_queue_wait_preparing)
            receiptState.equals("accepted", ignoreCase = true) -> stringResource(R.string.chat_queue_wait_accepted)
            else -> stringResource(R.string.chat_queue_waiting)
        }
    }
}

internal data class QueuedItemActionAvailability(
    val effectiveCanCancel: Boolean,
    val effectiveCanPromote: Boolean,
    val canPromote: Boolean,
    val canEdit: Boolean,
    val canCancel: Boolean,
    val showPollReceipt: Boolean
) {
    val hasPrimaryActions: Boolean
        get() = canPromote || canEdit || canCancel || showPollReceipt
}

internal object QueuedOperationsLogic {
    private val QUEUED_STATES = setOf("queued", "accepted")
    private val ABNORMAL_RECEIPT_STATES = setOf("uncertain", "error", "rejected")

    fun isQueuedWaitState(status: String, receiptState: String): Boolean {
        val effective = receiptState.ifBlank { status }.trim().lowercase(Locale.ROOT)
        return effective in QUEUED_STATES
    }

    fun optNullableBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val raw = obj.opt(key)) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase(Locale.ROOT)) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }
    }

    /**
     * Resolves effective per-item capabilities with backwards-compatible fallback for older gateways:
     * - `canCancel`: server item flag if present, else session-level `canCancelQueued`
     * - `canPromote`: server item flag if present, else `effectiveCanCancel && supportsSteer`
     * - Mutating actions activate only when `writable && online`.
     * - Receipt poll button is shown directly ONLY when the item cannot be cancelled or is uncertain/pending confirmation.
     */
    fun resolveItemActions(
        item: QueuedOperationItem,
        canCancelQueued: Boolean,
        supportsSteer: Boolean,
        writable: Boolean,
        online: Boolean
    ): QueuedItemActionAvailability {
        val effectiveCanCancel = item.canCancel ?: canCancelQueued
        val effectiveCanPromote = item.canPromote ?: (effectiveCanCancel && supportsSteer)
        val interactive = writable && online
        val normalizedState = item.receiptState.trim().lowercase(Locale.ROOT)
        val normalizedReason = item.waitReason.trim().uppercase(Locale.ROOT)
        val needsVerification = normalizedState in ABNORMAL_RECEIPT_STATES ||
            normalizedReason == "WAITING_FOR_NATIVE_CONFIRMATION"
        return QueuedItemActionAvailability(
            effectiveCanCancel = effectiveCanCancel,
            effectiveCanPromote = effectiveCanPromote,
            canPromote = interactive && effectiveCanPromote,
            canEdit = interactive && effectiveCanCancel,
            canCancel = interactive && effectiveCanCancel,
            showPollReceipt = online && (!effectiveCanCancel || needsVerification)
        )
    }

    fun fromJson(obj: JSONObject): QueuedOperationItem? {
        val opId = obj.optString("operationId", obj.optString("id", "")).trim()
        if (opId.isEmpty()) return null
        val ref = if (obj.isNull("reference")) "" else obj.optString("reference", "").trim()
        val rState = obj.optString("receiptState", obj.optString("status", "queued")).trim().ifBlank { "queued" }
        val waitReason = if (obj.isNull("waitReason")) "" else obj.optString("waitReason", "").trim()
        val waitingAhead = if (obj.isNull("waitingAhead")) "" else obj.optString("waitingAhead", "").trim()
        val rawText = if (obj.isNull("text")) "" else obj.optString("text", "").trim()
        val createdAt = if (obj.isNull("createdAt")) "" else obj.optString("createdAt", "").trim()
        val canCancel = optNullableBoolean(obj, "canCancel")
        val canPromote = optNullableBoolean(obj, "canPromote")
        val textTruncated = obj.optBoolean("textTruncated", false)
        return QueuedOperationItem(
            operationId = opId,
            reference = ref,
            text = rawText,
            receiptState = rState,
            waitReason = waitReason,
            waitingAhead = waitingAhead,
            createdAt = createdAt,
            canCancel = canCancel,
            canPromote = canPromote,
            textTruncated = textTruncated
        )
    }

    fun toMessageSig(
        item: QueuedOperationItem,
        rawObj: JSONObject? = null,
        rawTextOverride: String? = null
    ): MessageReconcile.MessageSig {
        val attIds = mutableListOf<String>()
        val arr = rawObj?.optJSONArray("attachments")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val aid = arr.optJSONObject(i)?.optString("id", "").orEmpty()
                if (aid.isNotEmpty()) attIds.add(aid)
            }
        }
        val cleanText = PocketModels.cleanMessageText(rawTextOverride ?: item.text)
        val rawTs = rawObj?.optLong("timestampMs", 0L) ?: 0L
        val tsMs = if (rawTs > 0L) rawTs else PocketModels.parseIsoMs(item.createdAt)
        return MessageReconcile.MessageSig(
            id = "pending-${item.operationId}",
            operationId = item.operationId,
            role = "user",
            text = cleanText,
            attachmentIds = attIds,
            isLocalOptimistic = true,
            timestampMs = tsMs,
            precedingMessageId = rawObj?.optString("precedingMessageId", "").orEmpty(),
            reference = MessageReconcile.receiptReference(item.reference, cleanText),
            textTruncated = item.textTruncated
        )
    }

    /**
     * Merges local persisted pending operations and authoritative server `pendingOperations`
     * into an ordered, deduplicated list of queued messages for [QueuedMessagesTray].
     */
    fun buildQueuedList(
        localPending: List<JSONObject>,
        serverPending: List<JSONObject>,
        formalSigs: List<MessageReconcile.MessageSig>,
        hasAuthoritativeServerList: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<QueuedOperationItem> {
        val localByOpId = LinkedHashMap<String, JSONObject>()
        for (op in localPending) {
            val opId = op.optString("operationId", op.optString("id", "")).trim()
            if (opId.isNotEmpty()) localByOpId[opId] = op
        }

        data class QueuedCandidate(
            val item: QueuedOperationItem,
            val rawText: String,
            val sig: MessageReconcile.MessageSig
        )

        val candidates = ArrayList<QueuedCandidate>()
        val seen = HashSet<String>()

        for (srv in serverPending) {
            val parsed = fromJson(srv) ?: continue
            if (!isQueuedWaitState(parsed.receiptState, parsed.receiptState)) continue
            if (!seen.add(parsed.operationId)) continue
            val local = localByOpId[parsed.operationId]
            val localText = local?.optString("text", "")?.trim().orEmpty()
            val localRef = local?.let { if (it.isNull("reference")) "" else it.optString("reference", "").trim() }.orEmpty()
            val localCreatedAt = local?.let { if (it.isNull("createdAt")) "" else it.optString("createdAt", "").trim() }.orEmpty()
            val usedLocalLonger = localText.length > parsed.text.length
            val bestText = when {
                usedLocalLonger -> localText
                parsed.text.isNotEmpty() -> parsed.text
                localText.isNotEmpty() -> localText
                else -> ""
            }
            val effectiveTruncated = if (usedLocalLonger) {
                local?.optBoolean("textTruncated", false) == true
            } else {
                parsed.textTruncated
            }
            val merged = parsed.copy(
                reference = parsed.reference.ifBlank { localRef },
                createdAt = parsed.createdAt.ifBlank { localCreatedAt },
                textTruncated = effectiveTruncated
            )
            val finalItem = merged.copy(
                text = bestText.ifBlank {
                    val tag = merged.displayRef()
                    if (tag.isNotBlank()) "排队等待中（$tag）" else "排队等待中"
                }
            )
            val sig = toMessageSig(merged, local ?: srv, rawTextOverride = bestText)
            candidates.add(QueuedCandidate(finalItem, bestText, sig))
        }

        if (!hasAuthoritativeServerList) {
            // Local-only / Frame-1 hydration or truncated server list: preserve unseen local queued ops
            for (op in localPending) {
                val st = op.optString("status", "")
                val rState = op.optString("receiptState", "")
                if (!isQueuedWaitState(st, rState)) continue
                val rawTs = op.optLong("timestampMs", 0L)
                val createdMs = if (rawTs > 0L) rawTs else PocketModels.parseIsoMs(op.optString("createdAt", ""))
                if (!MessageReconcile.shouldRetainPendingAfterServerSync(st, rState, createdMs, nowMs)) continue
                val parsed = fromJson(op) ?: continue
                if (!seen.add(parsed.operationId)) continue
                val finalItem = parsed.copy(
                    text = parsed.text.ifBlank {
                        val tag = parsed.displayRef()
                        if (tag.isNotBlank()) "排队等待中（$tag）" else "排队等待中"
                    }
                )
                val sig = toMessageSig(parsed, op, rawTextOverride = parsed.text)
                candidates.add(QueuedCandidate(finalItem, parsed.text, sig))
            }
        }

        if (candidates.isEmpty()) return emptyList()
        val candidateSigs = candidates.map { it.sig }
        val out = ArrayList<QueuedOperationItem>(candidates.size)
        for ((idx, candidate) in candidates.withIndex()) {
            if (MessageReconcile.isPendingAlreadyCommitted(formalSigs, candidateSigs[idx], candidateSigs)) {
                continue
            }
            out.add(candidate.item)
        }
        return out
    }

    fun upsertQueuedItem(existing: List<QueuedOperationItem>, item: QueuedOperationItem): List<QueuedOperationItem> {
        val idx = existing.indexOfFirst { it.operationId == item.operationId }
        return if (idx >= 0) {
            existing.toMutableList().apply { this[idx] = item }
        } else {
            existing + item
        }
    }

    fun removeQueuedItem(existing: List<QueuedOperationItem>, operationId: String): List<QueuedOperationItem> {
        val clean = operationId.trim()
        if (clean.isEmpty()) return existing
        return existing.filterNot { it.operationId == clean }
    }

    /**
     * Prunes queued items represented by an incoming formal SSE user message (`formalSig`),
     * matching by `operationId`, `MessageReconcile.isPendingAlreadyCommitted` (including 600-char
     * truncated prefixes and duplicate-count safety), and a single FIFO head echo fallback for
     * ID-less live echoes whose wait time exceeded the short-text echo window.
     */
    fun pruneCommittedByFormalMessage(
        existing: List<QueuedOperationItem>,
        formalSig: MessageReconcile.MessageSig,
        allFormalSigs: List<MessageReconcile.MessageSig> = listOf(formalSig),
        allowFifoEchoFallback: Boolean = true
    ): List<QueuedOperationItem> {
        if (existing.isEmpty() || formalSig.isLocalOptimistic || formalSig.role != "user") return existing
        val effectiveFormals = when {
            allFormalSigs.isEmpty() -> listOf(formalSig)
            formalSig.id.isNotEmpty() && allFormalSigs.any { it.id == formalSig.id } -> allFormalSigs
            else -> allFormalSigs + formalSig
        }
        val queuedSigs = existing.map { toMessageSig(it) }
        val cleanOp = formalSig.operationId.trim()
        val kept = ArrayList<QueuedOperationItem>(existing.size)
        var removedCount = 0
        for ((idx, item) in existing.withIndex()) {
            val matchedByOpId = cleanOp.isNotEmpty() && item.operationId == cleanOp
            val matchedByReconcile = !matchedByOpId &&
                MessageReconcile.isPendingAlreadyCommitted(effectiveFormals, queuedSigs[idx], queuedSigs)
            if (matchedByOpId || matchedByReconcile) {
                removedCount++
            } else {
                kept.add(item)
            }
        }
        if (removedCount > 0 || !allowFifoEchoFallback || cleanOp.isNotEmpty()) {
            return kept
        }
        // Single FIFO head match for a freshly arrived ID-less SSE user echo (e.g., waited >30s in queue).
        val headIdx = existing.indices.firstOrNull { idx ->
            val qSig = queuedSigs[idx]
            MessageReconcile.referencesCompatible(qSig, formalSig) &&
                (qSig.timestampMs <= 0L || formalSig.timestampMs <= 0L || formalSig.timestampMs >= qSig.timestampMs - 5_000L) &&
                MessageReconcile.pendingTextMatchesFormal(qSig, formalSig)
        } ?: return existing
        return existing.filterIndexed { idx, _ -> idx != headIdx }
    }

    fun pruneCommittedUserMessage(
        existing: List<QueuedOperationItem>,
        incomingOperationId: String,
        incomingText: String
    ): List<QueuedOperationItem> {
        if (existing.isEmpty()) return existing
        val cleanOp = incomingOperationId.trim()
        val cleanText = PocketModels.cleanMessageText(incomingText).trim()
        val formalSig = MessageReconcile.MessageSig(
            id = "",
            operationId = cleanOp,
            role = "user",
            text = cleanText,
            attachmentIds = emptyList(),
            isLocalOptimistic = false
        )
        return pruneCommittedByFormalMessage(existing, formalSig, listOf(formalSig), allowFifoEchoFallback = true)
    }
}

internal data class QueuedTrayColors(
    val warnAccent: Color,
    val promoteInk: Color,
    val dangerAccent: Color,
    val dangerInk: Color
)

internal fun resolveQueuedTrayColors(tokens: UiSkinTokens, night: Boolean): QueuedTrayColors {
    val skin = tokens
    val warnAccent = skin.colors.warn
    val dangerAccent = skin.colors.danger
    return QueuedTrayColors(
        warnAccent = warnAccent,
        promoteInk = if (skin.capabilities.floatingChrome && night) Color(0xFF93C5FD) else skin.colors.accent,
        dangerAccent = dangerAccent,
        dangerInk = if (skin.capabilities.floatingChrome && night) Color(0xFFFF8A92) else dangerAccent
    )
}
