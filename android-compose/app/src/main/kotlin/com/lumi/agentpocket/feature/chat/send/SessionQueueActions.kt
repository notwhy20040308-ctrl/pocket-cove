package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionSendController.Companion.QUEUE_ACTION_CONFLICT_TOAST
import com.lumi.agentpocket.SessionSendController.Companion.buildQueueActionRequestBody
import com.lumi.agentpocket.SessionSendController.Companion.isQueueActionConflict
import com.lumi.agentpocket.SessionSendController.Companion.mergeRecalledText
import com.lumi.agentpocket.SessionSendController.Companion.parseOperationReceipt
import com.lumi.agentpocket.SessionSendController.Companion.parsePromoteErrorRecovery
import com.lumi.agentpocket.SessionSendController.Companion.parsePromoteResponse
import com.lumi.agentpocket.SessionSendController.Companion.resolveQueueActionReceiptState
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun shouldTreatQueueSkipNotFoundAsLocalCleanup(error: PocketHttp.ApiError): Boolean =
    error.status == 404 && !error.retryable

internal class SessionQueueActions(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val showToast: (String) -> Unit,
    private val drafts: SessionSendDrafts
) {
    fun cancelQueuedOperation(operationId: String) = performQueueAction(operationId, "cancel")

    fun markQueuedOperationBusy(operationId: String, action: String): Boolean {
        val clean = operationId.trim()
        if (clean.isEmpty()) return false
        var acquired = false
        state.update { st ->
            if (clean in st.busyQueuedOperations) {
                st
            } else {
                acquired = true
                st.copy(busyQueuedOperations = st.busyQueuedOperations + (clean to action))
            }
        }
        return acquired
    }

    fun clearQueuedOperationBusy(operationId: String) {
        val clean = operationId.trim()
        if (clean.isEmpty()) return
        state.update { st ->
            if (clean !in st.busyQueuedOperations) st
            else st.copy(busyQueuedOperations = st.busyQueuedOperations - clean)
        }
    }

    /**
     * ISS-091: Pure cancel/delete for a queued message — removes it from the queue and local pending store
     * WITHOUT restoring the cancelled text or attachments back into the composer input box.
     */
    fun cancelQueuedOnly(item: QueuedOperationItem) {
        val session = state.value.activeSession ?: return
        val sid = session.id
        val opId = item.operationId.trim()
        if (opId.isEmpty()) return
        val effectiveCanCancel = item.canCancel ?: SessionCapabilities.supportsCancelQueued(session.capabilities)
        if (!effectiveCanCancel) {
            showToast("当前会话未开放撤回等待能力")
            return
        }
        if (sid.startsWith("fixture:")) {
            val isOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(sid)
            var updatedOpCopy: JSONObject? = null
            history.updateOperationMessage(opId, sid, skipStudioPrefix = false) { m ->
                m.put("receiptState", "cancelled")
                m.put("status", "cancelled")
                updatedOpCopy = JSONObject(m.toString())
            }
            val nextQueue = QueuedOperationsLogic.removeQueuedItem(state.value.queuedOperations, opId)
            if (isOfflineDemo) {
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
            val localized = runCatching { com.lumi.agentpocket.core.theme.AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.demo_toast_queued_cancelled))
            if (!isOfflineDemo) {
                updatedOpCopy?.let { snapshot ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { store.upsertOperation(opId, sid, "completed", snapshot) }
                    }
                }
            }
            return
        }
        if (!markQueuedOperationBusy(opId, "cancel")) return
        scope.launch(Dispatchers.IO) {
            try {
                val encodedSid = URLEncoder.encode(sid, "UTF-8")
                val actionOpId = UUID.randomUUID().toString()
                val body = buildQueueActionRequestBody(actionOpId, opId, "cancel")
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encodedSid/messages", body)
                val parsed = parseOperationReceipt(res, fallbackState = "cancelled")
                val st = resolveQueueActionReceiptState("cancel", parsed)
                val storeState = if (st in setOf("cancelled", "skipped", "completed")) "completed" else st
                val existingPending = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == opId }
                val opRecord = (existingPending ?: JSONObject().put("operationId", opId)).apply {
                    put("receiptState", st)
                    put("status", st)
                    if (parsed.queueDisposition.isNotBlank()) put("queueDisposition", parsed.queueDisposition)
                    if (parsed.reference.isNotBlank()) put("reference", parsed.reference)
                }
                runCatching { store.upsertOperation(opId, sid, storeState, opRecord) }
                history.updateOperationMessage(opId, sid, skipStudioPrefix = false) { m ->
                    m.put("receiptState", st)
                    m.put("status", st)
                    if (parsed.queueDisposition.isNotBlank()) m.put("queueDisposition", parsed.queueDisposition)
                    if (parsed.reference.isNotBlank()) m.put("reference", parsed.reference)
                }
                drafts.settleDraft(sid, opId, st)
                state.update {
                    if (it.activeSession?.id == sid) {
                        it.copy(
                            queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId),
                            mapData = history.buildMapData(sid)
                        )
                    } else it
                }
                showToast("已撤销排队消息")
                if (state.value.activeSession?.id == sid) {
                    history.fetchSessionMapAndLatest(sid)
                }
            } catch (ae: PocketHttp.ApiError) {
                if (isQueueActionConflict(ae)) {
                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId))
                        } else it
                    }
                    showToast(QUEUE_ACTION_CONFLICT_TOAST)
                    if (state.value.activeSession?.id == sid) {
                        history.fetchSessionMapAndLatest(sid)
                    }
                } else {
                    showToast("撤销失败：${ae.message}")
                }
            } catch (e: Exception) {
                showToast("撤销失败：${e.message}")
            } finally {
                clearQueuedOperationBusy(opId)
            }
        }
    }

    /**
     * ISS-091: Promote a queued message to immediate delivery (`queueAction.action = "promote"`).
     * - On success: removes the queued item, reflects the promoted message in the stream, refreshes history,
     *   and NEVER puts the text back into the composer input box.
     * - On 409 QUEUE_ACTION_CONFLICT: notifies "该消息已开始处理" and refreshes.
     * - On partial failure where the original queued op was already cancelled and `recalledInput` is returned:
     *   restores the text (+ attachments) into the composer draft so the user never loses their message.
     */
    fun promoteQueuedOperation(item: QueuedOperationItem) {
        val session = state.value.activeSession ?: return
        val sid = session.id
        val opId = item.operationId.trim()
        if (opId.isEmpty()) return
        val controls = state.value.currentSendControls()
        val effectiveCanCancel = item.canCancel ?: SessionCapabilities.supportsCancelQueued(session.capabilities)
        val effectiveCanPromote = item.canPromote ?: (effectiveCanCancel && controls.steerDeclared)
        if (!effectiveCanPromote) {
            showToast("当前排队消息暂不支持立即发送")
            return
        }

        fun restoreDraftAfterFailedPromote(recalledText: String, attachmentSource: JSONObject?) {
            if (attachmentSource != null) {
                drafts.restoreSubmittedAttachments(sid, attachmentSource)
            }
            val merged = mergeRecalledText(
                existingDraft = drafts.latestDraft(sid).text,
                recalled = recalledText
            )
            if (merged.isNotBlank()) {
                drafts.updateActiveDraft(merged)
            }
        }

        if (sid.startsWith("fixture:")) {
            val isOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(sid)
            val promotedOpId = UUID.randomUUID().toString()
            val promotedMsg = JSONObject().apply {
                put("id", "fix-$promotedOpId")
                put("operationId", promotedOpId)
                put("role", "user")
                put("text", item.text)
                put("mode", "steer")
                put("createdAt", PocketModels.nowIsoUtc())
                put("timestampMs", System.currentTimeMillis())
                put("status", "applied")
                put("receiptState", "applied")
                put("keepInStream", true)
            }
            if (item.text.isNotBlank()) {
                if (isOfflineDemo) history.appendOfflineDemoMessage(sid, promotedMsg)
                else history.upsertMessage(promotedMsg, sid)
            }
            val nextQueue = QueuedOperationsLogic.removeQueuedItem(state.value.queuedOperations, opId)
            if (isOfflineDemo) {
                history.updateOfflineDemoQueuedOps(sid, nextQueue)
            }
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        queuedOperations = nextQueue,
                        justSentNonce = it.justSentNonce + 1L,
                        mapData = history.buildMapData(sid)
                    )
                } else it
            }
            val localized = runCatching { com.lumi.agentpocket.core.theme.AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.demo_toast_queued_promoted))
            if (isOfflineDemo && item.text.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    kotlinx.coroutines.delay(320L)
                    val replyText = WorkbenchFixtures.offlineDemoSimulatedReply(sid, session.agent, item.text, appContext)
                    val replyMsg = JSONObject().apply {
                        put("id", "demo-steer-reply-${UUID.randomUUID()}")
                        put("role", "assistant")
                        put("text", replyText)
                        put("createdAt", PocketModels.nowIsoUtc())
                        put("timestampMs", System.currentTimeMillis())
                        put("status", "final")
                    }
                    history.appendOfflineDemoMessage(sid, replyMsg)
                    state.update { st ->
                        if (st.activeSession?.id == sid) st.copy(mapData = history.buildMapData(sid)) else st
                    }
                }
            }
            return
        }

        if (!markQueuedOperationBusy(opId, "promote")) return
        scope.launch(Dispatchers.IO) {
            val existingPending = runCatching {
                store.pendingOperations(sid).firstOrNull { it.optString("operationId") == opId }
            }.getOrNull()
            try {
                val encodedSid = URLEncoder.encode(sid, "UTF-8")
                val actionOpId = UUID.randomUUID().toString()
                val body = buildQueueActionRequestBody(actionOpId, opId, "promote")
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encodedSid/messages", body)
                val outcome = parsePromoteResponse(
                    res = res,
                    fallbackText = existingPending?.optString("text", "")?.trim().orEmpty().ifBlank { item.text },
                    fallbackActionOpId = actionOpId
                )

                if (outcome.succeeded) {
                    val cancelledRecord = (existingPending ?: JSONObject().put("operationId", opId)).apply {
                        put("receiptState", "cancelled")
                        put("status", "cancelled")
                        put("queueDisposition", "promoted")
                    }
                    runCatching { store.upsertOperation(opId, sid, "completed", cancelledRecord) }
                    drafts.settleDraft(sid, opId, "cancelled")

                    val promotedAtts = outcome.promotedObj?.optJSONArray("attachments")
                        ?: outcome.recalledInput?.rawPayload?.optJSONArray("attachments")
                        ?: existingPending?.optJSONArray("attachments")
                    val hasPromotedContent = outcome.promotedText.isNotBlank() || (promotedAtts?.length() ?: 0) > 0
                    if (hasPromotedContent) {
                        val promotedMsg = JSONObject().apply {
                            put("id", outcome.promotedMessageId)
                            put("operationId", outcome.promotedOperationId)
                            if (outcome.promotedReference.isNotBlank()) put("reference", outcome.promotedReference)
                            put("role", "user")
                            put("text", outcome.promotedText)
                            put("mode", "steer")
                            if (promotedAtts != null && promotedAtts.length() > 0) put("attachments", promotedAtts)
                            put("createdAt", outcome.promotedCreatedAt.ifBlank { PocketModels.nowIsoUtc() })
                            put("status", outcome.promotedState)
                            put("receiptState", outcome.promotedState)
                            put("keepInStream", true)
                        }
                        val persistState = if (outcome.promotedState in setOf("completed", "cancelled", "rejected", "skipped")) {
                            "completed"
                        } else {
                            outcome.promotedState
                        }
                        runCatching { store.upsertOperation(outcome.promotedOperationId, sid, persistState, promotedMsg) }
                        if (state.value.activeSession?.id == sid) {
                            history.upsertMessage(promotedMsg, sid)
                        }
                    }

                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(
                                queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId),
                                justSentNonce = it.justSentNonce + 1L,
                                mapData = history.buildMapData(sid)
                            )
                        } else it
                    }
                    showToast("已立即发送")
                    if (state.value.activeSession?.id == sid) {
                        history.fetchSessionMapAndLatest(sid)
                    }
                } else if (outcome.operationCancelled) {
                    val cancelledRecord = (existingPending ?: JSONObject().put("operationId", opId)).apply {
                        put("receiptState", "cancelled")
                        put("status", "cancelled")
                    }
                    runCatching { store.upsertOperation(opId, sid, "completed", cancelledRecord) }
                    drafts.settleDraft(sid, opId, "cancelled")
                    val recalledText = outcome.recalledInput?.text?.takeIf { it.isNotBlank() }
                        ?: existingPending?.optString("text", "")?.trim()?.takeIf { it.isNotBlank() }
                        ?: item.text.trim()
                    restoreDraftAfterFailedPromote(
                        recalledText = recalledText,
                        attachmentSource = outcome.recalledInput?.rawPayload ?: existingPending
                    )
                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(
                                queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId),
                                mapData = history.buildMapData(sid)
                            )
                        } else it
                    }
                    val detailSuffix = outcome.detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
                    showToast("立即发送失败，原消息已撤回并回填输入框$detailSuffix")
                    if (state.value.activeSession?.id == sid) {
                        history.fetchSessionMapAndLatest(sid)
                    }
                } else {
                    showToast("立即发送失败：${outcome.detail.ifBlank { "请稍后重试" }}")
                }
            } catch (ae: PocketHttp.ApiError) {
                if (isQueueActionConflict(ae)) {
                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId))
                        } else it
                    }
                    showToast(QUEUE_ACTION_CONFLICT_TOAST)
                    if (state.value.activeSession?.id == sid) {
                        history.fetchSessionMapAndLatest(sid)
                    }
                } else {
                    val recovery = parsePromoteErrorRecovery(
                        error = ae,
                        fallbackText = existingPending?.optString("text", "")?.trim().orEmpty().ifBlank { item.text }
                    )
                    if (recovery != null) {
                        val cancelledRecord = (existingPending ?: JSONObject().put("operationId", opId)).apply {
                            put("receiptState", "cancelled")
                            put("status", "cancelled")
                        }
                        runCatching { store.upsertOperation(opId, sid, "completed", cancelledRecord) }
                        drafts.settleDraft(sid, opId, "cancelled")
                        restoreDraftAfterFailedPromote(
                            recalledText = recovery.recalledText,
                            attachmentSource = recovery.attachmentSource ?: existingPending
                        )
                        state.update {
                            if (it.activeSession?.id == sid) {
                                it.copy(
                                    queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, opId),
                                    mapData = history.buildMapData(sid)
                                )
                            } else it
                        }
                        showToast("立即发送失败，原消息已撤回并回填输入框：${ae.message}")
                        if (state.value.activeSession?.id == sid) {
                            history.fetchSessionMapAndLatest(sid)
                        }
                    } else {
                        showToast("立即发送失败：${ae.message}")
                    }
                }
            } catch (e: Exception) {
                showToast("立即发送失败：${e.message}")
            } finally {
                clearQueuedOperationBusy(opId)
            }
        }
    }

    fun dismissFailedOperation(operationId: String) {
        val sid = state.value.activeSession?.id ?: return
        val cleanId = operationId.trim()
        if (cleanId.isEmpty()) return
        val shortRef = WorkbenchModels.formatShortRef(cleanId)
        scope.launch(Dispatchers.IO) {
            val existing = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == cleanId }
            val closed = (existing ?: JSONObject().put("operationId", cleanId)).apply {
                put("status", "rejected")
                put("receiptState", "rejected")
            }
            runCatching { store.upsertOperation(cleanId, sid, "rejected", closed) }
            drafts.unlockPendingDraft(sid, cleanId)
            val removed = history.removeLocalOptimisticOperation(cleanId, sid)
            if (removed) history.persistActiveMessagesCache(sid)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, cleanId),
                        mapData = history.buildMapData(sid)
                    )
                } else it
            }
            showToast("已清除未发送消息 $shortRef")
        }
    }

    fun retryFailedOperation(operationId: String, submission: SessionMessageSubmission) {
        val currentState = state.value
        val session = currentState.activeSession ?: return
        val sid = session.id
        val cleanId = operationId.trim()
        if (cleanId.isEmpty()) return
        if (!currentState.connMeta.online) {
            showToast("当前离线，恢复连接后可重新发送")
            return
        }
        if (!session.writable) {
            showToast("当前会话不可发送")
            return
        }
        scope.launch(Dispatchers.IO) {
            val existing = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == cleanId }
            val fallbackNode = state.value.mapData.turns.lastOrNull { it.operationId == cleanId }
            val retryText = existing?.optString("text", "")?.trim().orEmpty()
                .ifBlank { fallbackNode?.fullText?.trim().orEmpty() }
            val retryAttachments = existing?.optJSONArray("attachments")?.takeIf { it.length() > 0 }
            if (retryText.isEmpty() && retryAttachments == null) {
                showToast("未找到可重发的原消息内容")
                return@launch
            }
            val preferredMode = existing?.optString("mode", "")?.trim().orEmpty()
            val retryMode = if (preferredMode == "steer" && state.value.liveSteerAvailable == true) "steer" else "queue"
            drafts.unlockPendingDraft(sid, cleanId)
            val started = submission.sendMessage(
                rawText = retryText,
                mode = retryMode,
                detachFromDraft = true,
                overrideAttachments = retryAttachments
            )
            if (started) {
                val closed = (existing ?: JSONObject().put("operationId", cleanId)).apply {
                    put("status", "rejected")
                    put("receiptState", "rejected")
                }
                runCatching { store.upsertOperation(cleanId, sid, "rejected", closed) }
                val removed = history.removeLocalOptimisticOperation(cleanId, sid)
                if (removed) history.persistActiveMessagesCache(sid)
                state.update {
                    if (it.activeSession?.id == sid) {
                        it.copy(
                            queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, cleanId),
                            mapData = history.buildMapData(sid)
                        )
                    } else it
                }
            }
        }
    }

    fun skipPendingOperation(operationId: String) = performQueueAction(operationId, "skip")

    fun performQueueAction(operationId: String, action: String) {
        val session = state.value.activeSession ?: return
        val sid = session.id
        if (action == "cancel" && !SessionCapabilities.supportsCancelQueued(session.capabilities)) {
            showToast("当前会话未开放撤回等待能力")
            return
        }
        val shortRef = WorkbenchModels.formatShortRef(operationId)
        val actionLabel = when (action) {
            "cancel" -> "撤回"
            "skip" -> "放行"
            else -> "核对"
        }
        if (sid.startsWith("fixture:")) {
            val nextSt = if (action == "cancel") "cancelled" else "skipped"
            var updatedOpCopy: JSONObject? = null
            history.updateOperationMessage(operationId, sid, skipStudioPrefix = false) { m ->
                m.put("receiptState", nextSt)
                m.put("status", nextSt)
                updatedOpCopy = JSONObject(m.toString())
            }
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, operationId),
                        mapData = history.buildMapData(sid)
                    )
                } else it
            }
            showToast("示例：已${actionLabel}操作 $shortRef")
            updatedOpCopy?.let { snapshot ->
                scope.launch(Dispatchers.IO) {
                    runCatching { store.upsertOperation(operationId, sid, "completed", snapshot) }
                }
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encodedSid = URLEncoder.encode(sid, "UTF-8")
                val actionOpId = UUID.randomUUID().toString()
                val body = JSONObject()
                    .put("operationId", actionOpId)
                    .put("clientOpId", actionOpId)
                    .put(
                        "queueAction",
                        JSONObject()
                            .put("operationId", operationId)
                            .put("action", action)
                    )
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encodedSid/messages", body)
                val parsed = parseOperationReceipt(res, fallbackState = "uncertain")
                val st = resolveQueueActionReceiptState(action, parsed)
                val storeState = if (st in setOf("cancelled", "skipped", "completed")) "completed" else st
                val existingPending = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
                val opRecord = (existingPending ?: JSONObject().put("operationId", operationId)).apply {
                    put("receiptState", st)
                    put("status", st)
                    if (parsed.queueDisposition.isNotBlank()) put("queueDisposition", parsed.queueDisposition)
                    if (parsed.reference.isNotBlank()) put("reference", parsed.reference)
                }
                runCatching { store.upsertOperation(operationId, sid, storeState, opRecord) }
                history.updateOperationMessage(operationId, sid, skipStudioPrefix = false) { m ->
                    m.put("receiptState", st)
                    m.put("status", st)
                    if (parsed.queueDisposition.isNotBlank()) m.put("queueDisposition", parsed.queueDisposition)
                    if (parsed.reference.isNotBlank()) m.put("reference", parsed.reference)
                }
                drafts.settleDraft(sid, operationId, st)
                val shouldRemoveQueued = action == "cancel" ||
                    action == "skip" ||
                    st in setOf("completed", "cancelled", "rejected", "skipped")
                state.update {
                    if (it.activeSession?.id == sid) {
                        it.copy(
                            queuedOperations = if (shouldRemoveQueued) {
                                QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, operationId)
                            } else it.queuedOperations,
                            mapData = history.buildMapData(sid)
                        )
                    } else it
                }
                showToast("操作 $shortRef：${parsed.detail.ifBlank { SessionDisplayStatusResolver.statusLabel(st) }}")
                if ((action == "skip" || action == "cancel") && state.value.activeSession?.id == sid) {
                    history.fetchSessionMapAndLatest(sid)
                }
            } catch (ae: PocketHttp.ApiError) {
                if (action == "skip" && shouldTreatQueueSkipNotFoundAsLocalCleanup(ae)) {
                    val existing = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
                    val closed = (existing ?: JSONObject().put("operationId", operationId)).apply {
                        put("receiptState", "skipped")
                        put("status", "skipped")
                    }
                    runCatching { store.upsertOperation(operationId, sid, "completed", closed) }
                    drafts.settleDraft(sid, operationId, "skipped")
                    val removed = history.removeLocalOptimisticOperation(operationId, sid)
                    if (removed) history.persistActiveMessagesCache(sid)
                    state.update {
                        if (it.activeSession?.id == sid) {
                            it.copy(
                                queuedOperations = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, operationId),
                                mapData = history.buildMapData(sid)
                            )
                        } else it
                    }
                    showToast("已清除本地未送达记录 $shortRef")
                } else {
                    showToast("${actionLabel} $shortRef 失败：${ae.message}")
                }
            } catch (e: Exception) {
                showToast("${actionLabel} $shortRef 失败：${e.message}")
            }
        }
    }
}
