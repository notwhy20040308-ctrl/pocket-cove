package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionSendController.Companion.UNBLOCKED_MISSING_RECEIPT_TOAST
import com.lumi.agentpocket.SessionSendController.Companion.parseOperationReceipt
import com.lumi.agentpocket.SessionSendController.Companion.readOperationReceipt
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun effectiveDraftReceiptState(
    status: String,
    waitReason: String,
    queueDisposition: String,
): String = if (
    status == "uncertain" &&
    (waitReason == "NATIVE_INPUT_UNCONFIRMED" || queueDisposition in setOf("released", "skipped"))
) {
    "skipped"
} else {
    status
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

    fun reconcileObservedSubmission(sid: String, operationId: String) {
        val settledInMemory = drafts.settleObservedSubmission(sid, operationId)
        val screen = state.value
        if (screen.activeSession?.id == sid && (settledInMemory || screen.activeDraft.pendingOperationId == operationId)) {
            pollOperationReceipt(operationId, notify = false)
        }
    }

    fun scheduleUncertainReceiptReconcile(sid: String, operationId: String) {
        scope.launch(Dispatchers.IO) {
            for (delayMs in longArrayOf(500L, 1500L, 4000L, 10_000L)) {
                delay(delayMs)
                val stillTracked = drafts.isPending(sid, operationId) ||
                    store.pendingOperations(sid).any { op ->
                        op.optString("operationId") == operationId &&
                            op.optString("receiptState", op.optString("status", ""))
                                .trim().lowercase() in setOf("sending", "uncertain")
                    }
                if (!stillTracked || state.value.activeSession?.id != sid) return@launch
                pollOperationReceipt(operationId, notify = false)
            }
        }
    }

    fun pollOperationReceipt(operationId: String, notify: Boolean = true) {
        val sid = state.value.activeSession?.id ?: return
        scope.launch(Dispatchers.IO) {
            if (!receiptPolls.add(operationId)) return@launch
            try {
                val pending = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
                val receipt = readOperationReceipt { PocketHttp.getOperationReceipt(appContext, store, operationId) }
                if (receipt == null) {
                    val released = drafts.releaseMissingReceipt(sid, operationId)
                    if (notify) showToast(if (released) UNBLOCKED_MISSING_RECEIPT_TOAST else "网关未找到这条操作回执")
                    return@launch
                }
                val parsed = parseOperationReceipt(receipt, fallbackState = "uncertain")
                if (parsed.sessionId != sid) return@launch
                val status = parsed.state
                val reference = parsed.reference
                val opObj = receipt.optJSONObject("operation") ?: receipt
                val waitReason = firstNonBlankField(opObj, "waitReason", receipt, "waitReason")
                val waitingAhead = firstNonBlankField(opObj, "waitingAhead", receipt, "waitingAhead")
                val canCancel = QueuedOperationsLogic.optNullableBoolean(opObj, "canCancel")
                    ?: QueuedOperationsLogic.optNullableBoolean(receipt, "canCancel")
                val canPromote = QueuedOperationsLogic.optNullableBoolean(opObj, "canPromote")
                    ?: QueuedOperationsLogic.optNullableBoolean(receipt, "canPromote")
                if (pending != null) {
                    pending.put("receiptState", status).put("status", status)
                    if (parsed.queueDisposition.isNotBlank()) pending.put("queueDisposition", parsed.queueDisposition)
                    if (reference.isNotBlank()) pending.put("reference", reference)
                    if (waitReason.isNotBlank()) pending.put("waitReason", waitReason)
                    if (waitingAhead.isNotBlank()) pending.put("waitingAhead", waitingAhead)
                    if (canCancel != null) pending.put("canCancel", canCancel)
                    if (canPromote != null) pending.put("canPromote", canPromote)
                    store.upsertOperation(operationId, sid, status, pending)
                }
                if (pending != null && status in setOf("applied", "completed")) {
                    val realId = firstNonBlankField(opObj, "messageId", receipt, "messageId").ifBlank { "local-$operationId" }
                    history.reconcileSendResponse(
                        opId = operationId,
                        sid = sid,
                        realId = realId,
                        rState = status,
                        serverRef = reference,
                        optimistic = pending,
                        chatStatusAtSend = state.value.chatStatus
                    )
                    history.persistActiveMessagesCache(sid)
                } else {
                    history.updateOperationMessage(operationId, sid, sid.startsWith("aistudio:")) { message ->
                        message.put("receiptState", status).put("status", status)
                        if (parsed.queueDisposition.isNotBlank()) message.put("queueDisposition", parsed.queueDisposition)
                        if (reference.isNotBlank()) message.put("reference", reference)
                    }
                }
                val effectiveState = effectiveDraftReceiptState(status, waitReason, parsed.queueDisposition)
                val settledByGateway = status == "uncertain" && effectiveState == "skipped"
                drafts.settleDraft(sid, operationId, effectiveState)
                if (pending != null && status in setOf("rejected", "cancelled")) drafts.restoreSubmittedAttachments(sid, pending)
                val receiptText = firstNonBlankField(opObj, "text", receipt, "text")
                val pendingText = pending?.optString("text", "")?.trim().orEmpty()
                val receiptCreatedAt = firstNonBlankField(opObj, "createdAt", receipt, "createdAt")
                    .ifBlank { pending?.optString("createdAt", "")?.trim().orEmpty() }
                state.update {
                    if (it.activeSession?.id == sid) {
                        val isSteer = SessionPendingReconciler.isSteer(pending) ||
                            SessionPendingReconciler.isSteer(opObj) ||
                            SessionPendingReconciler.isSteer(receipt)
                        val keepInline = isSteer || (pending?.optBoolean("keepInStream", false) == true &&
                            !SessionPendingReconciler.shouldMoveToQueuedTray(status, "idle", waitReason, waitingAhead, steer = false))
                        val shouldTrackInTray = !keepInline && SessionPendingReconciler.shouldMoveToQueuedTray(
                            receiptState = status,
                            chatStatus = if (it.queuedOperations.any { q -> q.operationId == operationId }) "running" else it.chatStatus,
                            waitReason = waitReason,
                            waitingAhead = waitingAhead,
                            steer = isSteer
                        )
                        val nextQueued = when {
                            status in setOf("completed", "rejected", "cancelled", "skipped", "applied") || keepInline ->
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
                            steerConflict = if (status in setOf("accepted", "queued", "applied", "completed")) null else it.steerConflict,
                            queuedOperations = nextQueued,
                            mapData = history.buildMapData(sid)
                        )
                    } else it
                }
                if (notify) {
                    val label = WorkbenchModels.formatDisplayRef(reference, operationId)
                    if (settledByGateway) {
                        showToast("回执 $label：未确认送达，已解除发送锁")
                    } else {
                        showToast("回执 $label：${SessionDisplayStatusResolver.statusLabel(status)}")
                    }
                }
            } catch (error: Exception) {
                if (notify) showToast("查询失败：${error.message}")
            } finally {
                receiptPolls.remove(operationId)
            }
        }
    }
}
