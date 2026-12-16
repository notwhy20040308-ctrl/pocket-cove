package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import com.lumi.agentpocket.SessionSendController.Companion.StopOutcome
import com.lumi.agentpocket.SessionSendController.Companion.buildQueueActionRequestBody
import com.lumi.agentpocket.SessionSendController.Companion.buildStopRequestBody
import com.lumi.agentpocket.SessionSendController.Companion.isQueueActionConflict
import com.lumi.agentpocket.SessionSendController.Companion.mergeRecalledText
import com.lumi.agentpocket.SessionSendController.Companion.parseOperationReceipt
import com.lumi.agentpocket.SessionSendController.Companion.parseRecalledInput
import com.lumi.agentpocket.SessionSendController.Companion.parseStopResponse
import com.lumi.agentpocket.SessionSendController.Companion.resolveQueueActionReceiptState
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class SessionPauseActions(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val showToast: (String) -> Unit,
    private val drafts: SessionSendDrafts,
    private val queue: SessionQueueActions
) {
    private val pendingClearGoalOps = ConcurrentHashMap<String, Pair<String, String>>()

    private fun str(resId: Int, vararg args: Any): String =
        AppLanguageStore.wrapContext(appContext).getString(resId, *args)

    /**
     * ISS-271 unified "Recall / Interrupt & Re-edit Last Input":
     * - If a queued/waiting operation is targeted (and cancelQueued is supported), cancels ONLY that
     *   exact operationId and restores recalledInput text + attachments (in original order) into the
     *   composer draft without touching other queued items.
     * - If the queued op already started running (409 QUEUE_ACTION_CONFLICT) or no queued op is given
     *   and the session supports interruptTurn, interrupts the active turn with `clearQueue = false`
     *   + `expectedTurnId` so sibling queued messages are preserved, and restores recalledInput.text
     *   (or fallbackText) + attachments into the composer draft ONLY after interrupt is confirmed.
     * - If the session only supports queue control (`queue_only`) or interrupt is unconfirmed/failed,
     *   composer draft and queuedOperations remain untouched with a clear bilingual toast.
     */
    fun pauseAndEditLastInput(
        queuedOperationId: String?,
        fallbackText: String,
        onRestored: (String) -> Unit = {}
    ) {
        val session = state.value.activeSession ?: return
        val sid = session.id
        val caps = session.capabilities
        val turnId = state.value.currentTurnId
        val targetQueuedId = queuedOperationId?.trim().orEmpty()
        val targetQueuedItem = if (targetQueuedId.isNotEmpty()) {
            state.value.queuedOperations.firstOrNull { it.operationId == targetQueuedId }
        } else null
        val canCancelQueued = targetQueuedId.isNotEmpty() &&
            (targetQueuedItem?.canCancel ?: SessionCapabilities.supportsCancelQueued(caps))
        val canInterrupt = "interruptTurn" in caps

        if (!canCancelQueued && !canInterrupt) {
            showToast(str(R.string.chat_recall_unsupported))
            return
        }

        fun applyRestoredText(recalledText: String, attachmentSource: JSONObject? = null): Boolean {
            val hasAttachments = attachmentSource?.optJSONArray("attachments")?.let { it.length() > 0 } == true
            if (attachmentSource != null) {
                drafts.restoreSubmittedAttachments(sid, attachmentSource)
            }
            val merged = mergeRecalledText(
                existingDraft = drafts.latestDraft(sid).text,
                recalled = recalledText
            )
            if (merged.isNotBlank()) {
                drafts.updateActiveDraft(merged)
                scope.launch(Dispatchers.Main) {
                    onRestored(merged)
                }
                return true
            }
            return hasAttachments
        }

        if (sid.startsWith("fixture:")) {
            val isOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(sid)
            if (canCancelQueued) {
                history.updateOperationMessage(targetQueuedId, sid) { m ->
                    m.put("receiptState", "cancelled")
                    m.put("status", "cancelled")
                }
            } else {
                state.update { it.copy(chatStatus = "idle", chatStatusExtra = str(R.string.chat_recall_demo_interrupt_status)) }
            }
            applyRestoredText(fallbackText)
            val nextQueue = if (canCancelQueued) {
                QueuedOperationsLogic.removeQueuedItem(state.value.queuedOperations, targetQueuedId)
            } else state.value.queuedOperations
            if (isOfflineDemo && canCancelQueued) {
                history.updateOfflineDemoQueuedOps(sid, nextQueue)
            }
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        queuedOperations = nextQueue,
                        mapData = history.buildMapData(sid)
                    )
                } else it
            }
            showToast(
                str(
                    if (canCancelQueued) R.string.chat_recall_demo_queued_restored
                    else R.string.chat_recall_demo_interrupt_restored
                )
            )
            return
        }

        val busyKey = if (canCancelQueued) targetQueuedId else ""
        if (busyKey.isNotEmpty() && !queue.markQueuedOperationBusy(busyKey, "edit")) return

        scope.launch(Dispatchers.IO) {
            try {
                val encodedSid = URLEncoder.encode(sid, "UTF-8")

                // Path A: Try cancelling ONLY the targeted queued/waiting operation first
                var shouldFallThroughToInterrupt = !canCancelQueued
                if (canCancelQueued) {
                    val existingPending = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == targetQueuedId }
                    try {
                        val actionOpId = UUID.randomUUID().toString()
                        val body = buildQueueActionRequestBody(actionOpId, targetQueuedId, "cancel")
                        val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encodedSid/messages", body)
                        val parsed = parseOperationReceipt(res, fallbackState = "cancelled")
                        val st = resolveQueueActionReceiptState("cancel", parsed)
                        val recalled = parseRecalledInput(res)
                        val opObj = res.optJSONObject("operation") ?: res
                        val recalledText = recalled?.text?.takeIf { it.isNotBlank() }
                            ?: opObj.optString("text", "").trim().takeIf { it.isNotBlank() }
                            ?: existingPending?.optString("text", "")?.trim()?.takeIf { it.isNotBlank() }
                            ?: fallbackText.trim()
                        val storeState = if (st in setOf("cancelled", "skipped", "completed")) "completed" else st
                        val opRecord = (existingPending ?: JSONObject().put("operationId", targetQueuedId)).apply {
                            put("receiptState", st)
                            put("status", st)
                            if (parsed.queueDisposition.isNotBlank()) put("queueDisposition", parsed.queueDisposition)
                            if (parsed.reference.isNotBlank()) put("reference", parsed.reference)
                        }
                        runCatching { store.upsertOperation(targetQueuedId, sid, storeState, opRecord) }
                        history.updateOperationMessage(targetQueuedId, sid) { m ->
                            m.put("receiptState", st)
                            m.put("status", st)
                            if (parsed.queueDisposition.isNotBlank()) m.put("queueDisposition", parsed.queueDisposition)
                            if (parsed.reference.isNotBlank()) m.put("reference", parsed.reference)
                        }
                        drafts.settleDraft(sid, targetQueuedId, st)
                        val restoredAny = applyRestoredText(
                            recalledText,
                            recalled?.rawPayload ?: opObj.takeIf { it.has("attachments") } ?: existingPending
                        )
                        state.update {
                            if (it.activeSession?.id == sid) {
                                it.copy(
                                    queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, targetQueuedId),
                                    mapData = history.buildMapData(sid)
                                )
                            } else it
                        }
                        showToast(
                            str(
                                if (restoredAny) R.string.chat_recall_queued_restored
                                else R.string.chat_recall_queued_cancelled_only
                            )
                        )
                        if (state.value.activeSession?.id == sid) {
                            history.fetchSessionMapAndLatest(sid)
                        }
                        return@launch
                    } catch (ae: PocketHttp.ApiError) {
                        if (isQueueActionConflict(ae) && canInterrupt) {
                            // Queued message already started running — fall through to interruptTurn with clearQueue = false
                            shouldFallThroughToInterrupt = true
                        } else if (isQueueActionConflict(ae)) {
                            state.update {
                                if (it.activeSession?.id == sid) {
                                    it.copy(queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, targetQueuedId))
                                } else it
                            }
                            showToast(str(R.string.chat_recall_queue_already_started))
                            if (state.value.activeSession?.id == sid) {
                                history.fetchSessionMapAndLatest(sid)
                            }
                            return@launch
                        } else {
                            showToast(str(R.string.chat_recall_cancel_failed, ae.message.orEmpty()))
                            return@launch
                        }
                    } catch (e: Exception) {
                        showToast(str(R.string.chat_recall_cancel_failed, e.message.orEmpty()))
                        return@launch
                    }
                }

                // Path B: Interrupt active running turn with clearQueue = false (never wipe sibling queued items)
                if (shouldFallThroughToInterrupt && canInterrupt) {
                    try {
                        val body = buildInterruptForReeditRequestBody(
                            operationId = UUID.randomUUID().toString(),
                            capabilities = caps,
                            currentTurnId = turnId
                        )
                        val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encodedSid/stop", body)
                        val outcome = parseStopResponse(res, isInterrupt = true)
                        val recalled = parseRecalledInput(res)
                        val restoredText = recalled?.text?.takeIf { it.isNotBlank() } ?: fallbackText.trim()
                        if (isInterruptConfirmedForReedit(outcome)) {
                            val restoredAny = applyRestoredText(restoredText, recalled?.rawPayload)
                            showToast(
                                if (restoredAny) str(R.string.chat_recall_interrupt_restored)
                                else outcome.toastMessage.ifBlank { str(R.string.chat_recall_interrupt_restored) }
                            )
                        } else if (isQueueOnlyInterruptOutcome(outcome)) {
                            // Queue-only platform or unconfirmed stop: preserve composer draft and queuedOperations untouched
                            showToast(str(R.string.chat_recall_interrupt_queue_only))
                        } else {
                            showToast(str(R.string.chat_recall_interrupt_unconfirmed))
                        }
                        if (state.value.activeSession?.id == sid) {
                            history.fetchSessionMapAndLatest(sid)
                        }
                    } catch (ae: PocketHttp.ApiError) {
                        when {
                            ae.status == 404 && ae.code == "RELAY_ROUTE" ->
                                showToast(str(R.string.chat_recall_interrupt_relay_unsupported))
                            ae.status == 409 && ae.code == "TURN_CHANGED" -> {
                                showToast(str(R.string.chat_recall_interrupt_turn_changed))
                                if (state.value.activeSession?.id == sid) history.fetchSessionMapAndLatest(sid)
                            }
                            else -> showToast(str(R.string.chat_recall_interrupt_failed, ae.message.orEmpty()))
                        }
                    } catch (e: Exception) {
                        showToast(str(R.string.chat_recall_interrupt_failed, e.message.orEmpty()))
                    }
                }
            } finally {
                if (busyKey.isNotEmpty()) queue.clearQueuedOperationBusy(busyKey)
            }
        }
    }

    fun stopActiveSession() {
        val session = state.value.activeSession ?: return
        val sid = session.id
        val turnId = state.value.currentTurnId
        val isInterrupt = "interruptTurn" in session.capabilities
        if (sid.startsWith("fixture:")) {
            val statusText = if (isInterrupt) {
                str(R.string.chat_recall_demo_stop_interrupt, turnId.orEmpty())
            } else {
                str(R.string.chat_recall_demo_stop_emergency)
            }
            state.update { it.copy(chatStatus = "idle", chatStatusExtra = statusText) }
            showToast(statusText)
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val body = buildStopRequestBody(
                    operationId = UUID.randomUUID().toString(),
                    capabilities = session.capabilities,
                    currentTurnId = turnId
                )
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encoded/stop", body)
                val outcome = parseStopResponse(res, isInterrupt)
                showToast(outcome.toastMessage)
            } catch (ae: PocketHttp.ApiError) {
                if (ae.status == 404 && ae.code == "RELAY_ROUTE") {
                    showToast(str(R.string.chat_recall_interrupt_relay_unsupported))
                } else {
                    showToast(str(R.string.chat_recall_stop_failed, ae.message.orEmpty()))
                }
            } catch (e: Exception) {
                showToast(str(R.string.chat_recall_stop_failed, e.message.orEmpty()))
            }
        }
    }

    fun clearActiveSessionGoal(sid: String, dismissReceipts: () -> Unit) {
        val currentState = state.value
        val session = currentState.activeSession?.takeIf { it.id == sid } ?: return
        if (currentState.clearingSessionGoal) return
        val activeGoal = currentState.sessionGoal ?: currentState.runProgress?.goal?.takeIf(::isSessionLongGoal)
            ?: currentState.runProgress?.goal
        if (activeGoal == null) {
            // A receipt-only placeholder has no native goal to delete.
            dismissReceipts()
            return
        }
        val isRunningNow = currentState.chatStatus in setOf("running", "streaming", "waiting") ||
            currentState.runProgress?.status == "running"
        if (sid.startsWith("fixture:") || !currentState.sessionCanClearGoal || !session.writable) {
            dismissReceipts()
            GoalDismissalStore.dismiss(appContext, sid, activeGoal)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        sessionGoal = null,
                        runProgress = it.runProgress?.let { rp -> if (rp.goal != null) rp.copy(goal = null) else rp },
                        clearingSessionGoal = false
                    )
                } else it
            }
            if (isRunningNow && session.writable && currentState.connMeta.online && !sid.startsWith("fixture:")) {
                stopActiveSession()
            }
            showToast(str(R.string.goal_clear_success))
            return
        }
        val goalSignature = "${activeGoal.title}|${activeGoal.startedAt.orEmpty()}|${activeGoal.status}"
        val opId = pendingClearGoalOps.compute(sid) { _, existing ->
            if (existing != null && existing.first == goalSignature) existing
            else goalSignature to UUID.randomUUID().toString()
        }?.second ?: UUID.randomUUID().toString()
        state.update { if (it.activeSession?.id == sid) it.copy(clearingSessionGoal = true) else it }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val body = JSONObject().put("operationId", opId)
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encoded/goal/clear", body)
                val ok = res.optBoolean("ok", false)
                val cleared = res.optBoolean("cleared", false)
                if (ok && cleared) {
                    pendingClearGoalOps.remove(sid)
                    withContext(Dispatchers.Main.immediate) { dismissReceipts() }
                    GoalDismissalStore.dismiss(appContext, sid, activeGoal)
                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(
                                sessionGoal = null,
                                runProgress = it.runProgress?.let { rp -> if (rp.goal != null) rp.copy(goal = null) else rp },
                                clearingSessionGoal = false
                            )
                        } else it
                    }
                    showToast(str(R.string.goal_clear_success))
                } else {
                    state.update { if (it.activeSession?.id == sid) it.copy(clearingSessionGoal = false) else it }
                    val detail = res.optString("message", "").ifBlank { res.optString("error", "") }
                    showToast(str(R.string.goal_clear_failed, detail.ifBlank { str(R.string.goal_clear_unknown_error) }))
                }
            } catch (ae: PocketHttp.ApiError) {
                if (ae.status in 400..499 && ae.status != 408 && ae.status != 429) {
                    pendingClearGoalOps.remove(sid)
                }
                state.update { if (it.activeSession?.id == sid) it.copy(clearingSessionGoal = false) else it }
                if (ae.status == 404 && ae.code == "RELAY_ROUTE") {
                    showToast(str(R.string.goal_clear_relay_unsupported))
                } else {
                    showToast(str(R.string.goal_clear_failed, ae.message.orEmpty()))
                }
            } catch (e: Exception) {
                // Keep pendingClearGoalOps[sid] so timeout/network retry reuses the exact same operationId.
                state.update { if (it.activeSession?.id == sid) it.copy(clearingSessionGoal = false) else it }
                showToast(str(R.string.goal_clear_failed, e.message.orEmpty()))
            }
        }
    }

    companion object {
        /**
         * ISS-271: Interrupting the active turn for re-edit MUST pass `clearQueue = false`
         * so sibling queued messages in the same session are never wiped.
         */
        internal fun buildInterruptForReeditRequestBody(
            operationId: String,
            capabilities: Collection<String>?,
            currentTurnId: String?
        ): JSONObject = buildStopRequestBody(
            operationId = operationId,
            capabilities = capabilities,
            currentTurnId = currentTurnId,
            clearQueue = false
        )

        internal fun isQueueOnlyInterruptOutcome(outcome: StopOutcome): Boolean =
            outcome.effective.equals("queue_only", ignoreCase = true)

        /**
         * Only treat an interrupt response as confirmed for re-edit when the active turn was
         * actually stopped/interrupted natively. Queue-only responses or unconfirmed stops must
         * preserve the user's draft and queued messages untouched.
         */
        internal fun isInterruptConfirmedForReedit(outcome: StopOutcome): Boolean =
            !isQueueOnlyInterruptOutcome(outcome) &&
                (outcome.stopped || outcome.effective.equals("native_interrupt", ignoreCase = true))
    }
}
