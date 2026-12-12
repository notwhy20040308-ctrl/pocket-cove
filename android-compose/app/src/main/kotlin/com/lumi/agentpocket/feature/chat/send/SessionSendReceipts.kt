package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionSendController.Companion.UNBLOCKED_MISSING_RECEIPT_TOAST
import com.lumi.agentpocket.SessionSendController.Companion.parseOperationReceipt
import com.lumi.agentpocket.SessionSendController.Companion.readOperationReceipt
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal val TERMINAL_ACCEPTED_RECEIPT_STATES = setOf("completed", "applied")
internal val TERMINAL_ABORTED_RECEIPT_STATES = setOf(
    "failed",
    "rejected",
    "cancelled",
    "skipped",
    "expired",
    "withdrawn"
)
internal val TERMINAL_RECEIPT_STATES = TERMINAL_ACCEPTED_RECEIPT_STATES + TERMINAL_ABORTED_RECEIPT_STATES

internal fun normalizeReceiptState(raw: String): String {
    val clean = raw.trim().lowercase(Locale.ROOT)
    return if (clean == "canceled") "cancelled" else clean
}

internal fun effectiveDraftReceiptState(
    status: String,
    waitReason: String,
    queueDisposition: String,
): String {
    val normalizedStatus = normalizeReceiptState(status)
    val normalizedDisp = queueDisposition.trim().lowercase(Locale.ROOT)
    return if (
        normalizedStatus == "uncertain" &&
        (waitReason.trim() == "NATIVE_INPUT_UNCONFIRMED" || normalizedDisp in setOf("released", "skipped"))
    ) {
        "skipped"
    } else {
        normalizedStatus
    }
}

/**
 * Maps a terminal receipt state to a persisted `operations_tbl.state` value that is retired from
 * `PocketStore.pendingOperations` (which queries `sending/accepted/queued/applied/uncertain/failed`).
 */
internal fun retiredStoreStateForTerminalReceipt(effectiveState: String): String = when (normalizeReceiptState(effectiveState)) {
    "completed", "rejected", "cancelled", "skipped", "expired", "withdrawn" -> normalizeReceiptState(effectiveState)
    "failed" -> "rejected"
    else -> normalizeReceiptState(effectiveState)
}

internal fun receiptToastStatusLabel(status: String): String = when (normalizeReceiptState(status)) {
    "failed" -> "发送失败"
    "skipped" -> "已跳过"
    "expired" -> "已过期"
    "withdrawn", "cancelled" -> "已撤回"
    else -> SessionDisplayStatusResolver.statusLabel(normalizeReceiptState(status))
}

internal class SilentReceiptProbeGate(
    private val baseCooldownMs: Long = SILENT_RECEIPT_PROBE_COOLDOWN_MS,
    private val maxCooldownMs: Long = SILENT_RECEIPT_PROBE_MAX_COOLDOWN_MS
) {
    private data class ProbeRecord(val lastAttemptMs: Long, val attempts: Int)
    private val records = ConcurrentHashMap<String, ProbeRecord>()

    fun tryAcquire(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        var acquired = false
        records.compute(key) { _, existing ->
            if (existing != null) {
                val cooldown = computeCooldownMs(existing.attempts)
                if (nowMs - existing.lastAttemptMs < cooldown) {
                    return@compute existing
                }
            }
            acquired = true
            ProbeRecord(nowMs, (existing?.attempts ?: 0) + 1)
        }
        if (acquired && records.size > 256) {
            val cutoff = nowMs - maxCooldownMs * 2L
            records.entries.removeIf { it.value.lastAttemptMs < cutoff }
        }
        return acquired
    }

    fun clear(key: String) {
        records.remove(key)
    }

    private fun computeCooldownMs(attempts: Int): Long {
        val shift = (attempts - 1).coerceIn(0, 3)
        return (baseCooldownMs shl shift).coerceAtMost(maxCooldownMs)
    }

    companion object {
        const val SILENT_RECEIPT_PROBE_COOLDOWN_MS = 30_000L
        const val SILENT_RECEIPT_PROBE_MAX_COOLDOWN_MS = 120_000L
    }
}

internal data class PolledReceiptOutcome(
    val handled: Boolean,
    val isTerminal: Boolean,
    val status: String,
    val effectiveState: String,
    val reference: String,
    val settledByGateway: Boolean = false,
    val releasedMissing: Boolean = false,
    val isMissingReceipt: Boolean = false
)

internal data class ReceiptOwner(val hostId: String, val gatewayId: String) {
    fun stillBound(index: HostIndex): Boolean =
        index.hosts.singleOrNull { it.hostId == hostId }?.gatewayId.equals(gatewayId, true)
}

internal fun applyOperationReceiptOutcome(
    sid: String,
    operationId: String,
    receipt: JSONObject?,
    pending: JSONObject?,
    chatStatus: String,
    skipMessageIdPrefix: String = "",
    background: Boolean = false,
    upsertOperation: (opId: String, sid: String, state: String, payload: JSONObject) -> Unit,
    reconcileSendResponse: (
        opId: String,
        sid: String,
        realId: String,
        rState: String,
        serverRef: String,
        optimistic: JSONObject,
        chatStatusAtSend: String
    ) -> Boolean,
    removeLocalOptimisticOperation: (opId: String, sid: String) -> Boolean,
    updateOperationMessage: (opId: String, sid: String, skipMessageIdPrefix: String, mutate: (JSONObject) -> Unit) -> Unit,
    persistActiveMessagesCache: (sid: String) -> Unit,
    settleDraft: (sid: String, opId: String, effectiveState: String) -> Unit,
    restoreSubmittedAttachments: (sid: String, payload: JSONObject) -> Unit,
    releaseMissingReceipt: (sid: String, opId: String) -> Boolean,
    updateUiState: (
        status: String,
        effectiveState: String,
        reference: String,
        waitReason: String,
        waitingAhead: String,
        canCancel: Boolean?,
        canPromote: Boolean?,
        receiptText: String,
        pendingText: String,
        receiptCreatedAt: String,
        pending: JSONObject?,
        opObj: JSONObject,
        receipt: JSONObject
    ) -> Unit
): PolledReceiptOutcome {
    val owner = pending?.optString("receiptGatewayId").orEmpty()
    val parts = listOfNotNull(receipt, receipt?.optJSONObject("operation"))
    val mismatched = parts.any { part ->
        val gatewayId = part.optString("gatewayId")
        (part.optString("operationId").ifBlank { operationId } != operationId) ||
            (part.optString("sessionId").ifBlank { sid } != sid) ||
            (owner.isNotBlank() && gatewayId.isNotBlank() && !gatewayId.equals(owner, true))
    }
    if (mismatched || background && (
            pending?.optString("operationId") != operationId ||
                parts.none { it.optString("operationId") == operationId }
            )
    ) {
        return PolledReceiptOutcome(false, false, "", "", "")
    }
    if (receipt == null) {
        val released = releaseMissingReceipt(sid, operationId)
        val pendingRef = pending?.takeIf { !it.isNull("reference") }?.optString("reference", "").orEmpty().trim()
        return PolledReceiptOutcome(
            handled = true,
            isTerminal = true,
            status = "rejected",
            effectiveState = "rejected",
            reference = pendingRef,
            releasedMissing = released,
            isMissingReceipt = true
        )
    }

    val parsed = parseOperationReceipt(receipt, fallbackState = "uncertain")
    if (background && parsed.sessionId != sid) {
        return PolledReceiptOutcome(
            handled = false,
            isTerminal = false,
            status = "",
            effectiveState = "",
            reference = parsed.reference
        )
    }
    val status = normalizeReceiptState(parsed.state)
    val reference = parsed.reference
    val opObj = receipt.optJSONObject("operation") ?: receipt
    val waitReason = firstNonBlankField(opObj, "waitReason", receipt, "waitReason")
    val waitingAhead = firstNonBlankField(opObj, "waitingAhead", receipt, "waitingAhead")
    val canCancel = QueuedOperationsLogic.optNullableBoolean(opObj, "canCancel")
        ?: QueuedOperationsLogic.optNullableBoolean(receipt, "canCancel")
    val canPromote = QueuedOperationsLogic.optNullableBoolean(opObj, "canPromote")
        ?: QueuedOperationsLogic.optNullableBoolean(receipt, "canPromote")
    val effectiveState = effectiveDraftReceiptState(status, waitReason, parsed.queueDisposition)
    val settledByGateway = status == "uncertain" && effectiveState == "skipped"
    val isTerminalAccepted = effectiveState in TERMINAL_ACCEPTED_RECEIPT_STATES
    val isTerminalAborted = effectiveState in TERMINAL_ABORTED_RECEIPT_STATES
    val isTerminal = isTerminalAccepted || isTerminalAborted

    if (pending != null) {
        pending.put("receiptState", effectiveState).put("status", effectiveState)
        if (parsed.queueDisposition.isNotBlank()) pending.put("queueDisposition", parsed.queueDisposition)
        if (reference.isNotBlank()) pending.put("reference", reference)
        if (waitReason.isNotBlank()) pending.put("waitReason", waitReason)
        if (waitingAhead.isNotBlank()) pending.put("waitingAhead", waitingAhead)
        if (canCancel != null) pending.put("canCancel", canCancel)
        if (canPromote != null) pending.put("canPromote", canPromote)
        val storeState = if (isTerminalAborted || effectiveState == "completed") {
            retiredStoreStateForTerminalReceipt(effectiveState)
        } else {
            effectiveState
        }
        upsertOperation(operationId, sid, storeState, pending)
    }

    if (background) {
        settleDraft(sid, operationId, effectiveState)
        if (pending != null && isTerminalAborted) restoreSubmittedAttachments(sid, pending)
        return PolledReceiptOutcome(true, isTerminal, status, effectiveState, reference, settledByGateway)
    }

    when {
        isTerminalAborted -> {
            val removed = removeLocalOptimisticOperation(operationId, sid)
            if (removed) persistActiveMessagesCache(sid)
        }
        effectiveState == "completed" -> {
            val serverMessageId = firstNonBlankField(opObj, "messageId", receipt, "messageId")
            if (pending != null && serverMessageId.isNotBlank()) {
                reconcileSendResponse(
                    operationId,
                    sid,
                    serverMessageId,
                    "completed",
                    reference,
                    pending,
                    chatStatus
                )
                persistActiveMessagesCache(sid)
            } else {
                val removed = removeLocalOptimisticOperation(operationId, sid)
                if (removed) persistActiveMessagesCache(sid)
            }
        }
        effectiveState == "applied" -> {
            if (pending != null) {
                val realId = firstNonBlankField(opObj, "messageId", receipt, "messageId").ifBlank { "local-$operationId" }
                reconcileSendResponse(
                    operationId,
                    sid,
                    realId,
                    "applied",
                    reference,
                    pending,
                    chatStatus
                )
                persistActiveMessagesCache(sid)
            } else {
                val removed = removeLocalOptimisticOperation(operationId, sid)
                if (removed) persistActiveMessagesCache(sid)
            }
        }
        else -> {
            updateOperationMessage(operationId, sid, skipMessageIdPrefix) { message ->
                message.put("receiptState", effectiveState).put("status", effectiveState)
                if (parsed.queueDisposition.isNotBlank()) message.put("queueDisposition", parsed.queueDisposition)
                if (reference.isNotBlank()) message.put("reference", reference)
            }
        }
    }

    settleDraft(sid, operationId, effectiveState)
    if (pending != null && isTerminalAborted) {
        restoreSubmittedAttachments(sid, pending)
    }

    val receiptText = firstNonBlankField(opObj, "text", receipt, "text")
    val pendingText = pending?.optString("text", "")?.trim().orEmpty()
    val receiptCreatedAt = firstNonBlankField(opObj, "createdAt", receipt, "createdAt")
        .ifBlank { pending?.optString("createdAt", "")?.trim().orEmpty() }
    updateUiState(
        status,
        effectiveState,
        reference,
        waitReason,
        waitingAhead,
        canCancel,
        canPromote,
        receiptText,
        pendingText,
        receiptCreatedAt,
        pending,
        opObj,
        receipt
    )
    return PolledReceiptOutcome(
        handled = true,
        isTerminal = isTerminal,
        status = status,
        effectiveState = effectiveState,
        reference = reference,
        settledByGateway = settledByGateway
    )
}

internal class SessionSendReceipts(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val showToast: (String) -> Unit,
    private val drafts: SessionSendDrafts
) {
    private val receiptPolls = ConcurrentHashMap.newKeySet<String>()
    private val silentProbeGate = SilentReceiptProbeGate()
    private val registry = PairedHostRegistry(appContext)

    fun bindReceiptOwner(payload: JSONObject) {
        val gatewayId = registry.index().hosts.singleOrNull { it.hostId == store.hostId }?.gatewayId.orEmpty()
        if (gatewayId.isNotBlank()) payload.put("receiptGatewayId", gatewayId)
    }

    // A mounted tablet pane has its own foreground runtime even when another PC owns the primary pane.
    private fun visible(sid: String): Boolean =
        state.value.activeSession?.id == sid && history.isForegroundEligibleForStream()

    fun reconcileObservedSubmission(sid: String, operationId: String) {
        val settledInMemory = drafts.settleObservedSubmission(sid, operationId)
        val screen = state.value
        if (settledInMemory || (screen.activeSession?.id == sid && screen.activeDraft.pendingOperationId == operationId)) {
            pollOperationReceipt(operationId, notify = false, expectedSid = sid)
        }
    }

    fun reconcileStaleUncertainReceipt(sid: String, operationId: String) {
        val cleanOpId = operationId.trim()
        if (sid.isBlank() || cleanOpId.isEmpty() || sid.startsWith("fixture:")) return
        if (state.value.sendingOperations[sid] == cleanOpId) return
        if (cleanOpId in receiptPolls) return
        val probeKey = "$sid|$cleanOpId"
        if (!silentProbeGate.tryAcquire(probeKey)) return
        pollOperationReceipt(cleanOpId, notify = false, expectedSid = sid)
    }

    fun scheduleReceiptReconcile(sid: String, operationId: String, uncertain: Boolean) {
        scope.launch(Dispatchers.IO) {
            val intervals = if (uncertain) longArrayOf(500L, 1_500L, 4_000L, 10_000L, 45_000L, 120_000L)
                else longArrayOf(10_000L, 45_000L, 120_000L)
            for (delayMs in intervals) {
                delay(delayMs)
                val pending = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
                val status = normalizeReceiptState(pending?.optString("receiptState", pending.optString("status")).orEmpty())
                val needsConfirmation = status == "uncertain" || status == "sending" || drafts.isPending(sid, operationId)
                if (!needsConfirmation && status !in setOf("accepted", "queued")) return@launch
                if (!visible(sid)) {
                    if (delayMs < 4_000L) continue
                } else if (!needsConfirmation) continue
                pollOperationReceipt(operationId, notify = false, expectedSid = sid)
            }
        }
    }

    fun pollOperationReceipt(
        operationId: String,
        notify: Boolean = true,
        expectedSid: String? = null
    ) {
        val sid = expectedSid ?: state.value.activeSession?.id ?: return
        scope.launch(Dispatchers.IO) {
            if (!receiptPolls.add(operationId)) return@launch
            try {
                fun pendingRow() = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
                val original = pendingRow()
                val index = registry.index()
                val host = index.hosts.singleOrNull { it.hostId == store.hostId } ?: return@launch
                val owner = ReceiptOwner(store.hostId, original?.optString("receiptGatewayId", host.gatewayId) ?: host.gatewayId)
                if (!owner.stillBound(index)) return@launch
                val startedVisible = visible(sid)
                if (!startedVisible && original == null) return@launch
                val receipt = if (owner.gatewayId.isBlank()) {
                    if (!startedVisible) return@launch
                    readOperationReceipt { PocketHttp.getOperationReceipt(appContext, store, operationId) }
                } else {
                    val route = DeviceRoute(appContext, store, owner.gatewayId)
                    val path = "/api/operations/" + URLEncoder.encode(operationId, "UTF-8")
                    readOperationReceipt { route.get(path) }
                }
                currentCoroutineContext().ensureActive()
                if (!owner.stillBound(registry.index())) return@launch
                val pending = pendingRow()
                if (original != null && pending == null) return@launch
                if (pending != null && pending.optString("receiptState") in TERMINAL_RECEIPT_STATES) return@launch
                val background = !visible(sid)
                if ((!startedVisible || background) && (receipt == null || owner.gatewayId.isBlank())) return@launch
                val outcome = applyOperationReceiptOutcome(
                    sid = sid,
                    operationId = operationId,
                    receipt = receipt,
                    pending = pending,
                    chatStatus = if (background) "" else state.value.chatStatus,
                    background = background,
                    skipMessageIdPrefix = if (background) "" else PocketExtensionRegistry.optimisticMessageIdSkipPrefix(
                        agent = state.value.activeSession?.agent,
                        sessionId = sid,
                    ),
                    upsertOperation = { opId, sessionId, st, payload ->
                        store.upsertOperation(opId, sessionId, st, payload)
                    },
                    reconcileSendResponse = { opId, sessionId, realId, rState, serverRef, optimistic, chatStatusAtSend ->
                        history.reconcileSendResponse(
                            opId = opId,
                            sid = sessionId,
                            realId = realId,
                            rState = rState,
                            serverRef = serverRef,
                            optimistic = optimistic,
                            chatStatusAtSend = chatStatusAtSend
                        )
                    },
                    removeLocalOptimisticOperation = { opId, sessionId ->
                        history.removeLocalOptimisticOperation(opId, sessionId)
                    },
                    updateOperationMessage = { opId, sessionId, skipPrefix, mutate ->
                        history.updateOperationMessage(opId, sessionId, skipPrefix, mutate)
                    },
                    persistActiveMessagesCache = { sessionId ->
                        history.persistActiveMessagesCache(sessionId)
                    },
                    settleDraft = { sessionId, opId, effectiveState ->
                        drafts.settleDraft(sessionId, opId, effectiveState)
                    },
                    restoreSubmittedAttachments = { sessionId, payload ->
                        drafts.restoreSubmittedAttachments(sessionId, payload)
                    },
                    releaseMissingReceipt = { sessionId, opId ->
                        drafts.releaseMissingReceipt(sessionId, opId)
                    },
                    updateUiState = { status, effectiveState, reference, waitReason, waitingAhead, canCancel, canPromote, receiptText, pendingText, receiptCreatedAt, pendingObj, opObj, rawReceipt ->
                        state.update {
                            if (it.activeSession?.id == sid) {
                                val isSteer = SessionPendingReconciler.isSteer(pendingObj) ||
                                    SessionPendingReconciler.isSteer(opObj) ||
                                    SessionPendingReconciler.isSteer(rawReceipt)
                                val keepInline = isSteer || (pendingObj?.optBoolean("keepInStream", false) == true &&
                                    !SessionPendingReconciler.shouldMoveToQueuedTray(effectiveState, "idle", waitReason, waitingAhead, steer = false))
                                val shouldTrackInTray = !keepInline && SessionPendingReconciler.shouldMoveToQueuedTray(
                                    receiptState = effectiveState,
                                    chatStatus = if (it.queuedOperations.any { q -> q.operationId == operationId }) "running" else it.chatStatus,
                                    waitReason = waitReason,
                                    waitingAhead = waitingAhead,
                                    steer = isSteer
                                )
                                val nextQueued = when {
                                    effectiveState in TERMINAL_RECEIPT_STATES || keepInline ->
                                        QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, operationId)
                                    shouldTrackInTray -> {
                                        val existingItem = it.queuedOperations.firstOrNull { q -> q.operationId == operationId }
                                        val bestText = when {
                                            pendingText.length > receiptText.length -> pendingText
                                            receiptText.isNotBlank() -> receiptText
                                            pendingText.isNotBlank() -> pendingText
                                            else -> existingItem?.text.orEmpty()
                                        }
                                        val item = QueuedOperationItem(
                                            operationId = operationId,
                                            reference = reference.ifBlank { existingItem?.reference.orEmpty() },
                                            text = bestText,
                                            receiptState = status,
                                            waitReason = waitReason.ifBlank { existingItem?.waitReason.orEmpty() },
                                            waitingAhead = waitingAhead.ifBlank { existingItem?.waitingAhead.orEmpty() },
                                            createdAt = receiptCreatedAt.ifBlank { existingItem?.createdAt.orEmpty() },
                                            canCancel = canCancel ?: existingItem?.canCancel,
                                            canPromote = canPromote ?: existingItem?.canPromote
                                        )
                                        QueuedOperationsLogic.upsertQueuedItem(it.queuedOperations, item)
                                    }
                                    else -> it.queuedOperations
                                }
                                it.copy(
                                    steerConflict = if (effectiveState in setOf("accepted", "queued", "applied", "completed")) null else it.steerConflict,
                                    queuedOperations = nextQueued,
                                    mapData = history.buildMapData(sid)
                                )
                            } else it
                        }
                    }
                )
                if (!outcome.handled) return@launch
                if (outcome.isTerminal) {
                    silentProbeGate.clear("$sid|$operationId")
                }
                if (notify && !background && visible(sid)) {
                    if (outcome.isMissingReceipt) {
                        showToast(if (outcome.releasedMissing) UNBLOCKED_MISSING_RECEIPT_TOAST else "网关未找到这条操作回执")
                    } else {
                        val label = WorkbenchModels.formatDisplayRef(outcome.reference, operationId)
                        when {
                            outcome.settledByGateway -> showToast("回执 $label：未确认送达，已解除发送锁")
                            outcome.effectiveState in TERMINAL_ABORTED_RECEIPT_STATES ->
                                showToast("回执 $label：${receiptToastStatusLabel(outcome.effectiveState)}，已解除发送锁")
                            else -> showToast("回执 $label：${receiptToastStatusLabel(outcome.effectiveState)}")
                        }
                    }
                }
            } catch (error: Exception) {
                if (notify && visible(sid)) showToast("查询失败：${error.message}")
            } finally {
                receiptPolls.remove(operationId)
            }
        }
    }
}
