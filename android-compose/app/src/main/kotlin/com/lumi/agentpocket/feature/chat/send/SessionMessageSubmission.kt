package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionSendController.Companion.buildSendRequestSignature
import com.lumi.agentpocket.SessionSendController.Companion.findMatchingPendingOperationId
import com.lumi.agentpocket.SessionSendController.Companion.formatSendReceiptStatusExtra
import com.lumi.agentpocket.SessionSendController.Companion.isTurnConflictError
import com.lumi.agentpocket.SessionSendController.Companion.isUncertainSubmissionError
import com.lumi.agentpocket.SessionSendController.Companion.validateMessageLengthError
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

internal data class ResolvedSendWirePayload(
    val wireMode: String,
    val expectedTurnId: String?,
)

internal fun resolveEffectiveSendWirePayload(
    requestedMode: String,
    controls: WorkbenchModels.SendControlMatrix,
    sendModes: WorkbenchModels.SendModesSnapshot?,
): ResolvedSendWirePayload {
    val authoritativeNewTurn =
        sendModes?.immediate?.available == true && sendModes.immediate.target == "new_turn"
    val effectiveWireMode = if (
        requestedMode == "steer" &&
        controls.immediateStartsNewTurn &&
        !authoritativeNewTurn &&
        controls.canQueue
    ) {
        "queue"
    } else {
        requestedMode
    }
    val expectedTurnId = if (
        effectiveWireMode == "steer" &&
        !controls.immediateStartsNewTurn &&
        controls.expectedTurnId.isNotEmpty()
    ) {
        controls.expectedTurnId
    } else {
        null
    }
    return ResolvedSendWirePayload(
        wireMode = effectiveWireMode,
        expectedTurnId = expectedTurnId,
    )
}

internal fun shouldUnlockEditedPendingDraft(draft: WorkbenchModels.SessionDraft, sessionId: String): Boolean =
    draft.sessionId == sessionId &&
        draft.pendingOperationId != null &&
        draft.pendingSubmitRevision != null &&
        draft.revision > draft.pendingSubmitRevision

internal class SessionMessageSubmission(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val directory: WorkbenchDirectoryController,
    private val showToast: (String) -> Unit,
    private val onOpenChat: (PocketModels.SessionItem) -> Unit,
    private val drafts: SessionSendDrafts,
    private val receipts: SessionSendReceipts
) {
    private val composerEdits = SessionComposerEdits(appContext, store, scope, state, history, directory, showToast, drafts)

    fun editTurnAndResend(messageId: String, rawText: String): Boolean =
        composerEdits.editTurnAndResend(messageId, rawText)

    fun sendMessage(
        rawText: String,
        mode: String = "queue",
        explicitExpectedTurnId: String? = null,
        operationId: String? = null,
        detachFromDraft: Boolean = false,
        overrideAttachments: JSONArray? = null
    ): Boolean {
        if (WorkbenchModels.parseSendActionKind(mode)?.wireMode != mode) return false
        val session = state.value.activeSession ?: return false
        val sid = session.id
        val text = rawText.trim()
        if (sid in state.value.sendingOperations) return false
        if (!detachFromDraft && composerEdits.checkPendingReceipt(session, text)) return false
        val draft = drafts.latestDraft(sid)
        val pendingId = draft.pendingOperationId
        if (!detachFromDraft && draft.sessionId == sid && pendingId != null) {
            if (!shouldUnlockEditedPendingDraft(draft, sid)) {
                receipts.pollOperationReceipt(pendingId, expectedSid = sid)
                return false
            }
            drafts.unlockPendingDraft(sid, pendingId)
        }
        validateMessageLengthError(text)?.let {
            showToast(it)
            return false
        }
        val readyAtts = if (detachFromDraft) {
            emptyList()
        } else {
            val atts = state.value.pendingAttachments
            val attValidation = AttachmentController.validateForSubmit(atts)
            if (attValidation.blockingError != null) {
                showToast(attValidation.blockingError)
                return false
            }
            attValidation.readyAttachments
        }
        val attIds = JSONArray()
        val attObjs = JSONArray()
        val attIdList = mutableListOf<String>()
        if (detachFromDraft && overrideAttachments != null) {
            for (i in 0 until overrideAttachments.length()) {
                val obj = overrideAttachments.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isNotEmpty()) {
                    attIds.put(id)
                    attObjs.put(obj)
                    attIdList.add(id)
                }
            }
        } else {
            readyAtts.forEach {
                attIds.put(it.serverId)
                it.serverObj?.let { o -> attObjs.put(o) }
                attIdList.add(it.serverId)
            }
        }
        if (text.isEmpty() && attIds.length() == 0) return false

        val lastTurn = state.value.mapData.turns.lastOrNull()
        val lastIsSilentControl = lastTurn?.role == "user" && WorkbenchModels.isSilentControlSlashCommand(lastTurn.fullText)
        val normalizedChatStatus = state.value.chatStatus.trim().lowercase(Locale.ROOT)
        val chatIsActive = normalizedChatStatus in setOf("running", "waiting", "streaming")
        val chatConfirmedIdle = !chatIsActive && isConfirmedIdleSessionStatus(normalizedChatStatus)
        val effectiveSendModes = state.value.liveSendModes ?: reconcileSendModesWithLiveTurn(
            sendModes = WorkbenchModels.parseSendModes(session.raw?.optJSONObject("sendModes")),
            active = chatIsActive,
            liveTurnId = if (chatConfirmedIdle) "" else (explicitExpectedTurnId ?: state.value.currentTurnId),
            confirmedInactive = chatConfirmedIdle,
            authoritativePayload = false,
        )
        val controls = WorkbenchModels.resolveSendControls(
            capabilities = session.capabilities,
            writable = session.writable,
            online = state.value.connMeta.online,
            chatStatus = state.value.chatStatus,
            currentTurnId = explicitExpectedTurnId ?: state.value.currentTurnId,
            liveSteerAvailable = state.value.liveSteerAvailable,
            sendModes = effectiveSendModes,
            isSecondarySession = session.isSecondarySession(),
            hasLiveRunProgress = hasActiveLiveRunProgress(state.value.runProgress, state.value.liveTools, state.value.planSteps) ||
                (session.isSecondarySession() && isChatSessionRunning(state.value.chatStatus, session.status, state.value.runProgress)),
            lastMessageIsSilentControl = lastIsSilentControl,
        )
        // Only send immediate new_turn on the steer wire path when gateway authoritatively declared
        // immediate.available && target == "new_turn"; otherwise route fallback new-turn sends
        // (e.g. post-/compact silent control commands) via the queue wire path without any expectedTurnId.
        val resolvedWire = resolveEffectiveSendWirePayload(
            requestedMode = mode,
            controls = controls,
            sendModes = effectiveSendModes,
        )
        val effectiveWireMode = resolvedWire.wireMode
        if (effectiveWireMode == "steer" && !controls.canSend(WorkbenchModels.SendActionKind.STEER, attIds.length() > 0)) {
            val reason = controls.reason(WorkbenchModels.SendActionKind.STEER, attIds.length() > 0)
            state.update { it.copy(steerConflict = "$reason，草稿已保留。") }
            showToast(reason)
            return false
        }
        if (effectiveWireMode == "queue" && !controls.canQueue) {
            showToast(controls.queueReason)
            return false
        }

        val submitRevision = draft.revision
        val chatStatusAtSend = state.value.chatStatus
        val opId = operationId ?: UUID.randomUUID().toString()
        val shortRef = WorkbenchModels.formatShortRef(opId)
        val requestSig = buildSendRequestSignature(text, effectiveWireMode, attIdList)
        val sortedAttIdsJson = JSONArray().apply { requestSig.sortedAttachmentIds.forEach { put(it) } }
        val optimistic = JSONObject().apply {
            put("id", "local-$opId")
            put("operationId", opId)
            history.lastFormalMessageId(sid)?.let { put("precedingMessageId", it) }
            put("role", "user")
            put("text", text)
            put("mode", requestSig.mode)
            put("attachmentIds", sortedAttIdsJson)
            put("submitRevision", submitRevision)
            put("attachments", attObjs)
            put("createdAt", java.time.Instant.now().toString())
            put("status", "sending")
            put("receiptState", "sending")
        }

        state.update {
            val isActive = it.activeSession?.id == sid
            it.copy(
                sendingOperations = it.sendingOperations + (sid to opId),
                steerConflict = null,
                pendingAttachments = if (isActive && !detachFromDraft) emptyList() else it.pendingAttachments,
                pendingAttachmentsBySession = if (isActive && !detachFromDraft) it.pendingAttachmentsBySession - sid else it.pendingAttachmentsBySession
            )
        }

        scope.launch(Dispatchers.IO) {
            if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
                val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
                val wasRunning = state.value.chatStatus in setOf("running", "streaming")
                drafts.persistDraft(
                    WorkbenchModels.SessionDraft(
                        sessionId = sid,
                        text = "",
                        revision = submitRevision + 1L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                if (wasRunning && mode != "steer") {
                    val existingQueue = history.getOrInitOfflineDemoQueuedOps(sid)
                    val nextIndex = existingQueue.size + 1
                    val aheadRef = existingQueue.lastOrNull()?.reference.orEmpty()
                    val queuedItem = QueuedOperationItem(
                        operationId = opId,
                        reference = "P-1Q$nextIndex",
                        text = text,
                        receiptState = "queued",
                        waitReason = if (aheadRef.isNotBlank()) "WAITING_FOR_QUEUE_HEAD" else "WAITING_FOR_ACTIVE_TURN",
                        waitingAhead = aheadRef,
                        createdAt = PocketModels.nowIsoUtc(),
                        canCancel = true,
                        canPromote = true
                    )
                    val nextQueue = existingQueue + queuedItem
                    history.updateOfflineDemoQueuedOps(sid, nextQueue)
                    state.update {
                        val isActive = it.activeSession?.id == sid
                        it.copy(
                            sendingOperations = it.sendingOperations - sid,
                            queuedOperations = if (isActive) nextQueue else it.queuedOperations,
                            justSentNonce = if (isActive) it.justSentNonce + 1L else it.justSentNonce
                        )
                    }
                    showToast(localized.getString(R.string.demo_toast_queued_added, nextQueue.size))
                    return@launch
                }
                val userMsg = JSONObject().apply {
                    put("id", "demo-user-$opId")
                    put("operationId", opId)
                    put("role", "user")
                    put("text", text)
                    if (mode == "steer") put("mode", "steer")
                    put("createdAt", PocketModels.nowIsoUtc())
                    put("timestampMs", System.currentTimeMillis())
                    put("status", "final")
                    put("receiptState", if (mode == "steer") "applied" else "completed")
                }
                history.appendOfflineDemoMessage(sid, userMsg)
                state.update {
                    val isActive = it.activeSession?.id == sid
                    it.copy(
                        sendingOperations = it.sendingOperations - sid,
                        chatStatus = if (isActive) "running" else it.chatStatus,
                        chatStatusExtra = if (isActive) localized.getString(R.string.demo_chat_status_badge) else it.chatStatusExtra,
                        justSentNonce = if (isActive) it.justSentNonce + 1L else it.justSentNonce,
                        mapData = if (isActive) history.buildMapData(sid) else it.mapData
                    )
                }
                delay(360L)
                val replyText = WorkbenchFixtures.offlineDemoSimulatedReply(sid, session.agent, text, appContext)
                val replyMsg = JSONObject().apply {
                    put("id", "demo-reply-${UUID.randomUUID()}")
                    put("role", "assistant")
                    put("text", replyText)
                    put("createdAt", PocketModels.nowIsoUtc())
                    put("timestampMs", System.currentTimeMillis())
                    put("status", "final")
                }
                history.appendOfflineDemoMessage(sid, replyMsg)
                val finalStatus = if (wasRunning) "running" else "idle"
                state.update {
                    val isActive = it.activeSession?.id == sid
                    it.copy(
                        chatStatus = if (isActive) finalStatus else it.chatStatus,
                        chatStatusExtra = if (isActive) localized.getString(R.string.demo_chat_status_badge) else it.chatStatusExtra,
                        mapData = if (isActive) history.buildMapData(sid) else it.mapData
                    )
                }
                return@launch
            }

            // Older clients could drop the draft link after a timeout. Recover only when full request signature
            // (text, mode, sorted attachmentIds) matches so unrelated submissions are never hijacked.
            val previous = if (!sid.startsWith("fixture:")) {
                runCatching {
                    findMatchingPendingOperationId(store.pendingOperations(sid), requestSig)
                }.getOrNull()
            } else null
            if (previous != null) {
                drafts.linkSubmission(sid, draft, submitRevision, previous)
                state.update {
                    val isActive = it.activeSession?.id == sid
                    it.copy(
                        sendingOperations = it.sendingOperations - sid,
                        pendingAttachments = if (isActive && readyAtts.isNotEmpty()) {
                            val existing = it.pendingAttachments.map { a -> a.serverId }.toSet()
                            it.pendingAttachments + readyAtts.filterNot { a -> a.serverId in existing }
                        } else it.pendingAttachments
                    )
                }
                receipts.pollOperationReceipt(previous, expectedSid = sid)
                return@launch
            }

            // Persist draft link and local pending operation BEFORE network submit, always scoped by sid.
            runCatching { TaskNotifications.trackUserSent(store, sid, session.agent, session.displayTitle) }
            if (!detachFromDraft) {
                drafts.linkSubmission(sid, draft, submitRevision, opId)
            }
            receipts.bindReceiptOwner(optimistic)
            runCatching { store.upsertOperation(opId, sid, "sending", optimistic) }
            if (state.value.activeSession?.id == sid) {
                history.upsertMessage(optimistic, sid)
            }
            state.update {
                val isActive = it.activeSession?.id == sid
                it.copy(
                    justSentNonce = if (isActive) it.justSentNonce + 1L else it.justSentNonce,
                    mapData = if (isActive) history.buildMapData(sid) else it.mapData
                )
            }

            if (sid.startsWith("fixture:")) {
                val rState = if (mode == "steer") "applied" else "queued"
                val simRef = "F-${(System.currentTimeMillis() % 900) + 100}"
                val movedToTray = history.reconcileSendResponse(opId, sid, "fix-$opId", rState, simRef, optimistic, chatStatusAtSend)
                drafts.settleDraft(sid, opId, rState)
                state.update {
                    val isActive = it.activeSession?.id == sid
                    it.copy(
                        sendingOperations = it.sendingOperations - sid,
                        chatStatus = if (isActive) (if (mode == "steer") "running" else "waiting") else it.chatStatus,
                        chatStatusExtra = if (isActive) (if (movedToTray) "${receiptStatusLabel(rState)} · $simRef" else "") else it.chatStatusExtra,
                        mapData = if (isActive) history.buildMapData(sid) else it.mapData
                    )
                }
                return@launch
            }

            fun applyGatewayReceiptResponse(res: JSONObject) {
                val opObj = res.optJSONObject("operation") ?: res
                val effectiveOpId = firstNonBlankField(opObj, "operationId", res, "operationId").ifBlank { opId }
                if (effectiveOpId != opId) {
                    optimistic.put("operationId", effectiveOpId)
                    runCatching { store.upsertOperation(opId, sid, "completed", optimistic) }
                }
                val realId = firstNonBlankField(opObj, "messageId", res, "messageId").ifBlank { "local-$effectiveOpId" }
                val rState = firstNonBlankField(opObj, "receiptState", opObj, "state", res, "receiptState", res, "state")
                    .ifBlank { if (res.optBoolean("queued", true)) "queued" else "accepted" }
                val serverRef = firstNonBlankField(opObj, "reference", res, "reference")
                val displayRef = WorkbenchModels.formatDisplayRef(serverRef, effectiveOpId)
                val waitReason = firstNonBlankField(opObj, "waitReason", res, "waitReason")
                val waitingAhead = firstNonBlankField(opObj, "waitingAhead", res, "waitingAhead")
                val reasonCode = firstNonBlankField(opObj, "reasonCode", res, "reasonCode")
                if (serverRef.isNotBlank()) optimistic.put("reference", serverRef)
                if (waitReason.isNotBlank()) optimistic.put("waitReason", waitReason)
                if (waitingAhead.isNotBlank()) optimistic.put("waitingAhead", waitingAhead)
                (QueuedOperationsLogic.optNullableBoolean(opObj, "canCancel")
                    ?: QueuedOperationsLogic.optNullableBoolean(res, "canCancel"))
                    ?.let { optimistic.put("canCancel", it) }
                (QueuedOperationsLogic.optNullableBoolean(opObj, "canPromote")
                    ?: QueuedOperationsLogic.optNullableBoolean(res, "canPromote"))
                    ?.let { optimistic.put("canPromote", it) }
                val statusExtra = formatSendReceiptStatusExtra(
                    fallbackLabel = receiptStatusLabel(rState),
                    displayRef = displayRef,
                    waitReason = waitReason,
                    reasonCode = reasonCode
                )
                val movedToTray = history.reconcileSendResponse(effectiveOpId, sid, realId, rState, serverRef, optimistic, chatStatusAtSend)
                if (effectiveOpId != opId) {
                    history.removeLocalOptimisticOperation(opId, sid)
                }
                drafts.settleDraft(sid, opId, rState)
                if (rState in setOf("accepted", "queued", "uncertain")) {
                    receipts.scheduleReceiptReconcile(sid, effectiveOpId, rState == "uncertain")
                }
                if (rState == "rejected") drafts.restoreSubmittedAttachments(sid, optimistic)
                val nextStatusExtra = when {
                    movedToTray -> statusExtra
                    rState == "rejected" -> receiptStatusLabel(rState)
                    else -> ""
                }
                state.update {
                    val isActive = it.activeSession?.id == sid
                    it.copy(
                        sendingOperations = it.sendingOperations - sid,
                        steerConflict = if (isActive) null else it.steerConflict,
                        chatStatusExtra = if (isActive) nextStatusExtra else it.chatStatusExtra,
                        mapData = if (isActive) history.buildMapData(sid) else it.mapData
                    )
                }
            }

            fun settleNotForwardedSubmission(toastText: String?) {
                if (detachFromDraft) {
                    optimistic.put("status", "failed")
                    optimistic.put("receiptState", "failed")
                    runCatching { store.upsertOperation(opId, sid, "failed", optimistic) }
                    history.updateOperationMessage(opId, sid) { m ->
                        m.put("status", "failed")
                        m.put("receiptState", "failed")
                    }
                    history.persistActiveMessagesCache(sid)
                    state.update {
                        val nextSending = it.sendingOperations - sid
                        if (it.activeSession?.id != sid) {
                            it.copy(sendingOperations = nextSending)
                        } else {
                            it.copy(
                                sendingOperations = nextSending,
                                mapData = history.buildMapData(sid)
                            )
                        }
                    }
                    if (toastText != null) showToast(toastText)
                    return
                }
                optimistic.put("status", "rejected")
                optimistic.put("receiptState", "rejected")
                runCatching { store.upsertOperation(opId, sid, "rejected", optimistic) }
                val removed = history.removeLocalOptimisticOperation(opId, sid)
                if (removed) history.persistActiveMessagesCache(sid)
                drafts.settleDraft(sid, opId, "rejected")
                drafts.restoreSubmittedAttachments(sid, optimistic)
                state.update {
                    val nextSending = it.sendingOperations - sid
                    if (it.activeSession?.id != sid) {
                        it.copy(sendingOperations = nextSending)
                    } else {
                        it.copy(
                            sendingOperations = nextSending,
                            mapData = history.buildMapData(sid)
                        )
                    }
                }
                if (toastText != null) showToast(toastText)
            }

            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val body = JSONObject().put("text", text).put("operationId", opId).put("clientOpId", opId)
                body.put("mode", effectiveWireMode)
                if (!resolvedWire.expectedTurnId.isNullOrEmpty()) {
                    body.put("expectedTurnId", resolvedWire.expectedTurnId)
                }
                if (attIds.length() > 0) body.put("attachments", attIds)
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encoded/messages", body)
                applyGatewayReceiptResponse(res)
            } catch (ae: PocketHttp.ApiError) {
                val attachedReceipt = ae.detail.optJSONObject("operationReceipt")
                val attachedParsed = attachedReceipt?.let {
                    SessionSendController.parseOperationReceipt(it, fallbackState = "uncertain")
                }
                if (attachedReceipt != null && attachedParsed != null &&
                    (attachedParsed.sessionId.isBlank() || attachedParsed.sessionId == sid) &&
                    attachedParsed.state in setOf("queued", "accepted", "applied", "completed", "rejected", "cancelled")
                ) {
                    applyGatewayReceiptResponse(attachedReceipt)
                    return@launch
                }
                if (PocketHttp.wasNotForwarded(ae)) {
                    settleNotForwardedSubmission("发送未发出（$shortRef），草稿已保留")
                    return@launch
                }
                val isTurnConflict = isTurnConflictError(mode, ae)
                val isStartUnconfirmed = isUncertainSubmissionError(ae)
                val terminal = PocketHttp.wasDefinitelyRejected(ae)
                val st = if (terminal) "rejected" else "uncertain"
                optimistic.put("status", st)
                optimistic.put("receiptState", st)
                optimistic.put("reasonCode", ae.code)
                runCatching { store.upsertOperation(opId, sid, st, optimistic) }
                history.updateOperationMessage(opId, sid) { m ->
                    m.put("status", st)
                    m.put("receiptState", st)
                    m.put("reasonCode", ae.code)
                }
                drafts.settleDraft(sid, opId, st)
                if (st == "rejected") drafts.restoreSubmittedAttachments(sid, optimistic)
                if (st == "uncertain") receipts.scheduleReceiptReconcile(sid, opId, uncertain = true)
                state.update {
                    val nextSending = it.sendingOperations - sid
                    if (it.activeSession?.id != sid) {
                        it.copy(sendingOperations = nextSending)
                    } else {
                        it.copy(
                            sendingOperations = nextSending,
                            steerConflict = if (isTurnConflict) "目标轮次已变化，草稿已保留。请确认发送方式后再发。" else it.steerConflict,
                            mapData = history.buildMapData(sid)
                        )
                    }
                }
                if (isTurnConflict) history.refreshSessionSendState(sid)
                val toastMessage = when {
                    isTurnConflict -> "轮次已变化（$shortRef），草稿已保留"
                    isStartUnconfirmed -> null
                    st == "rejected" -> "已拒绝（$shortRef）：${ae.message}"
                    else -> "网络波动（$shortRef），已标为「结果待核对」"
                }
                if (toastMessage != null) showToast(toastMessage)
            } catch (error: Exception) {
                if (PocketHttp.wasNotForwarded(error)) {
                    settleNotForwardedSubmission("发送未发出（$shortRef），草稿已保留")
                    return@launch
                }
                optimistic.put("status", "uncertain")
                optimistic.put("receiptState", "uncertain")
                runCatching { store.upsertOperation(opId, sid, "uncertain", optimistic) }
                history.updateOperationMessage(opId, sid) { m ->
                    m.put("status", "uncertain")
                    m.put("receiptState", "uncertain")
                }
                state.update {
                    val nextSending = it.sendingOperations - sid
                    if (it.activeSession?.id == sid) {
                        it.copy(sendingOperations = nextSending, mapData = history.buildMapData(sid))
                    } else {
                        it.copy(sendingOperations = nextSending)
                    }
                }
                receipts.scheduleReceiptReconcile(sid, opId, uncertain = true)
                showToast("网络超时（$shortRef）· 已保留草稿并标为「结果待核对」")
            }
        }
        return true
    }

    private fun receiptStatusLabel(status: String): String = when (status) {
        "running" -> "运行中"
        "unknown" -> "状态待同步"
        "waiting" -> "等待中"
        "accepted" -> "已到 PC"
        "queued" -> "等待发送"
        "applied" -> "窗口接手"
        "uncertain" -> "结果待核对"
        "cancelled" -> "已撤回"
        "rejected", "error" -> "异常"
        "done", "verified", "completed" -> "已完成"
        else -> "空闲"
    }
}
