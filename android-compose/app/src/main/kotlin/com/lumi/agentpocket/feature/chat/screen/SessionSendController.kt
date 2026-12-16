package com.lumi.agentpocket

import android.content.Context
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * Domain controller for per-session draft persistence, message send (queue/steer),
 * in-place turn edit & resend, receipt polling, cancel queued op, and stop/interrupt.
 */
internal class SessionSendController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val directory: WorkbenchDirectoryController,
    private val showToast: (String) -> Unit,
    private val onOpenChat: (PocketModels.SessionItem) -> Unit,
    draftMemory: SessionDraftMemory = SessionDraftMemory(),
    workbenchState: MutableStateFlow<AgentPocketUiState>? = null,
) {
    private val drafts = SessionSendDrafts(store, scope, state, history, draftMemory, workbenchState)
    private val receipts = SessionSendReceipts(appContext, store, scope, state, history, showToast, drafts)
    private val submission = SessionMessageSubmission(
        appContext, store, scope, state, history, directory, showToast, onOpenChat, drafts, receipts
    )
    private val queue = SessionQueueActions(appContext, store, scope, state, history, showToast, drafts)
    private val pause = SessionPauseActions(appContext, store, scope, state, history, showToast, drafts, queue)

    fun loadDraftIndex(): Set<String> =
        drafts.loadDraftIndex()

    fun loadDraft(sessionId: String): WorkbenchModels.SessionDraft =
        drafts.loadDraft(sessionId)

    fun persistDraft(draft: WorkbenchModels.SessionDraft) =
        drafts.persistDraft(draft)

    fun updateActiveDraft(newText: String) =
        drafts.updateActiveDraft(newText)

    fun clearOfflineDemoDrafts() =
        drafts.clearOfflineDemoDrafts()

    fun reconcileObservedSubmission(sid: String, operationId: String) =
        receipts.reconcileObservedSubmission(sid, operationId)

    fun reconcileFailedSubmission(sid: String, operationId: String) =
        drafts.settleDraft(sid, operationId, "failed")

    fun reconcileStaleUncertainReceipt(sid: String, operationId: String) =
        receipts.reconcileStaleUncertainReceipt(sid, operationId)

    fun clearSteerConflict() {
        state.update { it.copy(steerConflict = null) }
    }

    fun editTurnAndResend(messageId: String, rawText: String): Boolean =
        submission.editTurnAndResend(messageId, rawText)

    fun sendMessage(rawText: String, mode: String = "queue", explicitExpectedTurnId: String? = null, operationId: String? = null): Boolean =
        submission.sendMessage(rawText, mode, explicitExpectedTurnId, operationId)

    fun pollOperationReceipt(operationId: String, notify: Boolean = true) =
        receipts.pollOperationReceipt(operationId, notify)

    fun cancelQueuedOperation(operationId: String) =
        queue.cancelQueuedOperation(operationId)

    fun cancelQueuedOnly(item: QueuedOperationItem) =
        queue.cancelQueuedOnly(item)

    fun promoteQueuedOperation(item: QueuedOperationItem) =
        queue.promoteQueuedOperation(item)

    fun pauseAndEditLastInput(
        queuedOperationId: String?,
        fallbackText: String,
        onRestored: (String) -> Unit = {}
    ) =
        pause.pauseAndEditLastInput(queuedOperationId, fallbackText, onRestored)

    fun skipPendingOperation(operationId: String) =
        queue.skipPendingOperation(operationId)

    fun retryFailedOperation(operationId: String) =
        queue.retryFailedOperation(operationId, submission)

    fun dismissFailedOperation(operationId: String) =
        queue.dismissFailedOperation(operationId)

    fun performQueueAction(operationId: String, action: String) =
        queue.performQueueAction(operationId, action)

    fun stopActiveSession() =
        pause.stopActiveSession()

    fun clearActiveSessionGoal(sid: String, dismissReceipts: () -> Unit) =
        pause.clearActiveSessionGoal(sid, dismissReceipts)

    companion object {
        internal const val MAX_MESSAGE_TEXT_LENGTH = 12_000
        internal const val MESSAGE_TOO_LONG_TOAST = "消息超过 12,000 字上限，请精简后再发"
        internal const val UNBLOCKED_MISSING_RECEIPT_TOAST = "网关未找到回执，草稿已保留，可核对会话后重发"
        internal const val RELAY_STOP_UNSUPPORTED_TOAST = "当前中继通道不支持急停，请切局域网后重试"
        internal const val QUEUE_ACTION_CONFLICT_TOAST = "该消息已开始处理"

        internal fun buildQueueActionRequestBody(
            actionOperationId: String,
            targetOperationId: String,
            action: String
        ): JSONObject = JSONObject()
            .put("operationId", actionOperationId)
            .put("clientOpId", actionOperationId)
            .put(
                "queueAction",
                JSONObject()
                    .put("operationId", targetOperationId)
                    .put("action", action)
            )

        internal fun isQueueActionConflict(error: PocketHttp.ApiError): Boolean =
            error.status == 409 && error.code.trim() == "QUEUE_ACTION_CONFLICT"

        internal data class PromoteActionOutcome(
            val succeeded: Boolean,
            val operationCancelled: Boolean,
            val promotedOperationId: String,
            val promotedMessageId: String,
            val promotedState: String,
            val promotedReference: String,
            val promotedText: String,
            val promotedCreatedAt: String,
            val promotedObj: JSONObject?,
            val recalledInput: RecalledInput?,
            val detail: String
        )

        internal data class PromoteErrorRecovery(
            val recalledText: String,
            val attachmentSource: JSONObject?
        )

        internal fun parsePromoteResponse(
            res: JSONObject,
            fallbackText: String,
            fallbackActionOpId: String
        ): PromoteActionOutcome = QueueResponseParser.parsePromoteResponse(res, fallbackText, fallbackActionOpId)

        internal fun parsePromoteErrorRecovery(
            error: PocketHttp.ApiError,
            fallbackText: String
        ): PromoteErrorRecovery? = QueueResponseParser.parsePromoteErrorRecovery(error, fallbackText)

        private val TURN_CONFLICT_CODES = setOf(
            "TURN_CHANGED",
            "STALE_TURN",
            "CONFLICT_TURN"
        )

        internal fun isUncertainSubmissionError(error: PocketHttp.ApiError): Boolean {
            if ("DELIVERY_UNCERTAIN" == error.code.trim()) return true
            if (error.detail.optBoolean("startUnconfirmed", false)) return true
            val receiptState = error.detail.optString("receiptState", "").trim()
            val outcome = error.detail.optString("outcome", "").trim()
            return receiptState == "uncertain" || outcome == "uncertain"
        }

        internal fun isTurnConflictError(mode: String, error: PocketHttp.ApiError): Boolean {
            if (mode != "steer") return false
            if (isUncertainSubmissionError(error)) return false
            val code = error.code.trim()
            if (code in TURN_CONFLICT_CODES) return true
            return error.status == 409 && code.isEmpty() && PocketHttp.wasDefinitelyRejected(error)
        }

        private val KNOWN_QUEUE_DISPOSITION_STATES = setOf(
            "cancelled",
            "skipped",
            "queued",
            "rejected",
            "applied",
            "completed"
        )

        internal data class SendRequestSignature(
            val text: String,
            val mode: String,
            val sortedAttachmentIds: List<String>
        )

        internal data class ParsedOperationReceipt(
            val sessionId: String,
            val state: String,
            val reference: String,
            val queueDisposition: String,
            val detail: String
        )

        internal fun isMessageTextTooLong(text: String): Boolean = text.length > MAX_MESSAGE_TEXT_LENGTH

        internal fun validateMessageLengthError(text: String): String? =
            if (isMessageTextTooLong(text)) MESSAGE_TOO_LONG_TOAST else null

        internal fun buildSendRequestSignature(
            text: String,
            mode: String,
            attachmentIds: Collection<String>
        ): SendRequestSignature = SendRequestSignature(
            text = text.trim(),
            mode = mode.trim().lowercase(Locale.ROOT).ifEmpty { "queue" },
            sortedAttachmentIds = attachmentIds
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
        )

        internal fun matchesPendingOperation(
            opStatus: String,
            opReceiptState: String,
            opText: String,
            opMode: String,
            opAttachmentIds: Collection<String>,
            target: SendRequestSignature
        ): Boolean {
            if (target.text.isEmpty() && target.sortedAttachmentIds.isEmpty()) return false
            val effectiveStatus = opReceiptState.trim().ifEmpty { opStatus.trim() }
            if (effectiveStatus != "sending" && effectiveStatus != "uncertain") return false
            val normalizedMode = opMode.trim()
            if (normalizedMode.isEmpty()) return false
            val opSig = buildSendRequestSignature(opText, normalizedMode, opAttachmentIds)
            return opSig == target
        }

        internal fun findMatchingPendingOperationId(
            pendingOps: List<JSONObject>,
            signature: SendRequestSignature
        ): String? {
            if (signature.text.isEmpty() && signature.sortedAttachmentIds.isEmpty()) return null
            return pendingOps.lastOrNull { op ->
                val opMode = op.optString("mode", "").trim()
                val ids = mutableListOf<String>()
                val explicitIds = op.optJSONArray("attachmentIds")
                if (explicitIds != null) {
                    for (i in 0 until explicitIds.length()) {
                        val id = explicitIds.optString(i, "").trim()
                        if (id.isNotEmpty()) ids.add(id)
                    }
                } else {
                    val attArr = op.optJSONArray("attachments")
                    if (attArr != null) {
                        for (i in 0 until attArr.length()) {
                            val id = attArr.optJSONObject(i)?.optString("id", "").orEmpty().trim()
                            if (id.isNotEmpty()) ids.add(id)
                        }
                    }
                }
                matchesPendingOperation(
                    opStatus = op.optString("status", ""),
                    opReceiptState = op.optString("receiptState", ""),
                    opText = op.optString("text", ""),
                    opMode = opMode,
                    opAttachmentIds = ids,
                    target = signature
                )
            }?.optString("operationId", "")?.trim()?.takeIf { it.isNotEmpty() }
        }

        internal fun parseOperationReceiptFields(
            opSessionId: String = "",
            resSessionId: String = "",
            opReceiptState: String = "",
            opState: String = "",
            opStatus: String = "",
            resReceiptState: String = "",
            resState: String = "",
            resStatus: String = "",
            opQueueDisposition: String = "",
            resQueueDisposition: String = "",
            opReference: String = "",
            resReference: String = "",
            resDetail: String = "",
            opDetail: String = "",
            fallbackState: String = "uncertain"
        ): ParsedOperationReceipt {
            val sessionId = opSessionId.trim().ifEmpty { resSessionId.trim() }
            val cleanOpQueueDisp = opQueueDisposition.trim()
            val cleanResQueueDisp = resQueueDisposition.trim()
            val queueDisposition = cleanOpQueueDisp.ifEmpty { cleanResQueueDisp }
            val nestedOpState = listOf(opReceiptState, opState, opStatus)
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
            val topLevelState = listOf(resReceiptState, resState, resStatus)
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
            val state = when {
                nestedOpState.isNotEmpty() -> nestedOpState
                cleanOpQueueDisp in KNOWN_QUEUE_DISPOSITION_STATES -> cleanOpQueueDisp
                topLevelState.isNotEmpty() -> topLevelState
                cleanResQueueDisp in KNOWN_QUEUE_DISPOSITION_STATES -> cleanResQueueDisp
                else -> fallbackState
            }
            val reference = opReference.trim().ifEmpty { resReference.trim() }
            val detail = resDetail.trim().ifEmpty { opDetail.trim() }
            return ParsedOperationReceipt(
                sessionId = sessionId,
                state = state,
                reference = reference,
                queueDisposition = queueDisposition,
                detail = detail
            )
        }

        internal fun resolveQueueActionReceiptState(
            action: String,
            parsed: ParsedOperationReceipt
        ): String {
            val disp = parsed.queueDisposition.trim().lowercase(Locale.ROOT)
            val st = parsed.state.trim().lowercase(Locale.ROOT)
            if (disp == "skipped") return "skipped"
            if (disp == "cancelled") return "cancelled"
            if (action == "skip" && (st == "completed" || st.isEmpty())) return "skipped"
            if (action == "cancel" && (st == "completed" || st.isEmpty())) return "cancelled"
            return st.ifEmpty { "uncertain" }
        }

        internal fun parseOperationReceipt(
            res: JSONObject,
            fallbackState: String = "uncertain"
        ): ParsedOperationReceipt {
            val op = res.optJSONObject("operation") ?: res
            return parseOperationReceiptFields(
                opSessionId = optNonNullString(op, "sessionId"),
                resSessionId = optNonNullString(res, "sessionId"),
                opReceiptState = optNonNullString(op, "receiptState"),
                opState = optNonNullString(op, "state"),
                opStatus = optNonNullString(op, "status"),
                resReceiptState = optNonNullString(res, "receiptState"),
                resState = optNonNullString(res, "state"),
                resStatus = optNonNullString(res, "status"),
                opQueueDisposition = optNonNullString(op, "queueDisposition"),
                resQueueDisposition = optNonNullString(res, "queueDisposition"),
                opReference = optNonNullString(op, "reference"),
                resReference = optNonNullString(res, "reference"),
                resDetail = optNonNullString(res, "detail"),
                opDetail = optNonNullString(op, "detail"),
                fallbackState = fallbackState
            )
        }

        internal fun formatSendReceiptStatusExtra(
            fallbackLabel: String,
            displayRef: String,
            waitReason: String?,
            reasonCode: String?
        ): String {
            val waitingForActiveTurn = waitReason?.trim() == "WAITING_FOR_ACTIVE_TURN" ||
                reasonCode?.trim() == "WAITING_FOR_ACTIVE_TURN"
            if (waitingForActiveTurn) {
                return if (displayRef.isNotBlank()) {
                    "已暂存队列 · 等待当前前台回复结束 · $displayRef"
                } else {
                    "已暂存队列 · 等待当前前台回复结束"
                }
            }
            return "$fallbackLabel · $displayRef"
        }

        internal suspend fun readOperationReceipt(read: () -> JSONObject): JSONObject? {
            repeat(2) { attempt ->
                try {
                    return read()
                } catch (error: PocketHttp.ApiError) {
                    if (error.status != 404) throw error
                    if (error.code == "OPERATION_NOT_FOUND") return null
                    if (error.retryable) throw error
                    if (attempt == 0) delay(350L)
                }
            }
            return null
        }

        internal fun unlockMissingDraft(
            draft: WorkbenchModels.SessionDraft, operationId: String, sendingOperationId: String?
        ): WorkbenchModels.SessionDraft? {
            if (draft.pendingOperationId != operationId || sendingOperationId == operationId) return null
            return draft.copy(pendingOperationId = null, pendingSubmitRevision = null)
        }

        internal fun buildStopRequestBody(
            operationId: String,
            capabilities: Collection<String>?,
            currentTurnId: String?,
            clearQueue: Boolean = false
        ): JSONObject {
            val isInterrupt = capabilities != null && "interruptTurn" in capabilities
            val body = JSONObject().put("operationId", operationId)
            if (isInterrupt) {
                body.put("mode", "interrupt_turn")
                val trimmedTurn = currentTurnId?.trim().orEmpty()
                if (trimmedTurn.isNotEmpty()) {
                    body.put("expectedTurnId", trimmedTurn)
                }
                body.put("clearQueue", clearQueue)
            } else {
                body.put("mode", "emergency_stop")
            }
            return body
        }

        internal data class RecalledInput(
            val source: String,
            val operationId: String,
            val reference: String,
            val text: String,
            val rawPayload: JSONObject
        )

        internal fun parseRecalledInput(res: JSONObject): RecalledInput? = QueueResponseParser.parseRecalledInput(res)

        internal fun mergeRecalledText(existingDraft: String, recalled: String): String {
            val cleanRecalled = recalled.trim()
            val cleanExisting = existingDraft.trim()
            return when {
                cleanRecalled.isEmpty() -> existingDraft
                cleanExisting.isEmpty() -> cleanRecalled
                cleanExisting == cleanRecalled -> cleanRecalled
                else -> "$cleanRecalled\n$cleanExisting"
            }
        }

        internal data class StopOutcome(
            val stopped: Boolean,
            val effective: String,
            val toastMessage: String
        )

        internal fun parseStopResponse(res: JSONObject, isInterrupt: Boolean): StopOutcome = QueueResponseParser.parseStopResponse(res, isInterrupt)
    }
}
