package com.lumi.agentpocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import com.lumi.agentpocket.SessionHistoryController.Companion.SendReconcileOutcome

internal object SessionPendingReconciler {
    private val BUSY_CHAT_STATUSES = setOf("running", "streaming", "waiting")
    private val EXPLICIT_QUEUE_WAIT_REASONS = setOf(
        "WAITING_FOR_ACTIVE_TURN",
        "WAITING_FOR_QUEUE_HEAD"
    )

    fun isSteer(op: JSONObject?): Boolean =
        op?.optString("requestedMode").equals("steer", ignoreCase = true) ||
            op?.optString("mode").equals("steer", ignoreCase = true)

    private fun isApplied(op: JSONObject): Boolean =
        op.optString("receiptState").ifBlank { op.optString("status") } == "applied"

    fun staysInline(op: JSONObject?): Boolean = op != null && (isSteer(op) || isApplied(op))

    fun receiptStateAfterSend(op: JSONObject, incoming: String): String =
        if (isApplied(op) && QueuedOperationsLogic.isQueuedWaitState(incoming, incoming)) "applied" else incoming

    /**
     * ISS-074: Distinguishes a message genuinely waiting behind an active turn/queue head
     * from an idle-session send whose gateway receipt is `queued`/`accepted` while starting immediately.
     */
    internal fun shouldMoveToQueuedTray(
        receiptState: String,
        chatStatus: String,
        waitReason: String = "",
        waitingAhead: String = "",
        steer: Boolean = false
    ): Boolean {
        if (steer || !QueuedOperationsLogic.isQueuedWaitState(receiptState, receiptState)) return false
        if (waitingAhead.trim().isNotEmpty()) return true
        val normalizedReason = waitReason.trim().uppercase(Locale.ROOT)
        if (normalizedReason in EXPLICIT_QUEUE_WAIT_REASONS ||
            "ACTIVE_TURN" in normalizedReason ||
            "QUEUE_HEAD" in normalizedReason ||
            "等待本轮" in waitReason ||
            "等待当前" in waitReason ||
            "排在" in waitReason
        ) {
            return true
        }
        val normalizedStatus = chatStatus.trim().lowercase(Locale.ROOT)
        return normalizedStatus in BUSY_CHAT_STATUSES
    }

    internal fun reconcileSendResponseInMemory(
        messages: MutableList<JSONObject>,
        queuedOperations: List<QueuedOperationItem>,
        opId: String,
        realId: String,
        rState: String,
        serverRef: String,
        optimistic: JSONObject,
        chatStatusAtSend: String,
        sigOf: (JSONObject) -> MessageReconcile.MessageSig
    ): SendReconcileOutcome {
        val receiptState = receiptStateAfterSend(optimistic, rState)
        if (serverRef.isNotBlank()) optimistic.put("reference", serverRef)
        val effectiveId = realId.ifBlank { "local-$opId" }
        val waitReason = optimistic.optString("waitReason", "").trim()
        val waitingAhead = optimistic.optString("waitingAhead", "").trim()
        val pending = sigOf(optimistic).copy(id = effectiveId)
        val (otherPending, formal) = messages.filter { it !== optimistic }.map(sigOf)
            .partition { it.isLocalOptimistic || it.id.startsWith("pending-") }
        val formalAlreadyInList = MessageReconcile.isPendingAlreadyCommitted(
            formal, pending, otherPending
        )
        if (formalAlreadyInList) {
            messages.removeAll { row ->
                row === optimistic || (row.optString("operationId") == opId &&
                    (sigOf(row).isLocalOptimistic || row.optString("id").startsWith("pending-")))
            }
            optimistic.put("id", effectiveId)
            optimistic.put("status", "completed")
            optimistic.put("receiptState", "completed")
            optimistic.put("keepInStream", false)
            return SendReconcileOutcome(
                movedToQueuedTray = false,
                persistedState = "completed",
                queuedOperations = QueuedOperationsLogic.removeQueuedItem(queuedOperations, opId)
            )
        }
        val moveToTray = shouldMoveToQueuedTray(
            receiptState = receiptState,
            chatStatus = chatStatusAtSend,
            waitReason = waitReason,
            waitingAhead = waitingAhead,
            steer = isSteer(optimistic)
        )
        if (moveToTray) {
            messages.removeAll {
                it === optimistic ||
                    (it.optString("operationId") == opId &&
                        (it.optString("id").startsWith("local-") || it.optString("id").startsWith("pending-")))
            }
            optimistic.put("id", effectiveId)
            optimistic.put("status", receiptState)
            optimistic.put("receiptState", receiptState)
            optimistic.put("keepInStream", false)
            val queuedItem = QueuedOperationsLogic.fromJson(optimistic) ?: QueuedOperationItem(
                operationId = opId,
                reference = serverRef,
                text = optimistic.optString("text", "").trim(),
                receiptState = receiptState,
                waitReason = waitReason,
                waitingAhead = waitingAhead,
                createdAt = optimistic.optString("createdAt", "").trim()
            )
            return SendReconcileOutcome(
                movedToQueuedTray = true,
                persistedState = receiptState,
                queuedOperations = QueuedOperationsLogic.upsertQueuedItem(queuedOperations, queuedItem)
            )
        }
        val keepInStream = QueuedOperationsLogic.isQueuedWaitState(receiptState, receiptState)
        optimistic.put("id", effectiveId)
        optimistic.put("status", receiptState)
        optimistic.put("receiptState", receiptState)
        optimistic.put("keepInStream", keepInStream)
        var foundInActive = false
        for (m in messages) {
            if (m === optimistic || (m.optString("operationId") == opId && sigOf(m).isLocalOptimistic)) {
                foundInActive = true
                if (m !== optimistic) {
                    if (serverRef.isNotBlank()) m.put("reference", serverRef)
                    m.put("id", effectiveId)
                    m.put("status", receiptState)
                    m.put("receiptState", receiptState)
                    m.put("keepInStream", keepInStream)
                }
            }
        }
        if (!foundInActive) messages.add(optimistic)
        return SendReconcileOutcome(
            movedToQueuedTray = false,
            persistedState = receiptState,
            queuedOperations = QueuedOperationsLogic.removeQueuedItem(queuedOperations, opId)
        )
    }
}

internal fun buildHistoryQueuedList(
    localPending: List<JSONObject>,
    serverPending: List<JSONObject>,
    formalSigs: List<MessageReconcile.MessageSig>,
    hasAuthoritativeServerList: Boolean
): List<QueuedOperationItem> {
    val inlineIds = (localPending.asSequence() + serverPending.asSequence())
        .filter(SessionPendingReconciler::staysInline)
        .map { it.optString("operationId", it.optString("id")) }
        .toSet()
    return QueuedOperationsLogic.buildQueuedList(localPending, serverPending, formalSigs, hasAuthoritativeServerList)
        .filterNot { it.operationId in inlineIds }
}

internal const val PENDING_RECONCILE_DEBOUNCE_MS = 2_000L
internal const val MAX_STALE_RECEIPT_PROBES_PER_SYNC = 4

internal fun SessionHistoryState.scheduleDebouncedPendingReconcile(
    sid: String,
    expectedConnGen: Long,
    expectedChatGen: Long,
    minIntervalMs: Long = PENDING_RECONCILE_DEBOUNCE_MS
) {
    if (sid.isBlank() || sid.startsWith("fixture:")) return
    val now = System.currentTimeMillis()
    val elapsed = now - lastPendingReconcileAtMs.get()
    if (elapsed >= minIntervalMs) {
        pendingReconcileJob?.cancel()
        pendingReconcileJob = null
        reconcilePendingOpsWithServerAuthoritative(sid, expectedConnGen, expectedChatGen)
        return
    }
    if (pendingReconcileJob?.isActive == true) return
    val waitMs = (minIntervalMs - elapsed).coerceIn(250L, minIntervalMs)
    pendingReconcileJob = scope.launch(Dispatchers.IO) {
        delay(waitMs)
        if (expectedConnGen != directory.currentConnectionGeneration() ||
            expectedChatGen != chatGeneration.get() ||
            state.value.activeSession?.id != sid
        ) {
            return@launch
        }
        val hasInlineUnconfirmed = synchronized(controller) {
            state.value.activeSession?.id == sid && activeMessages.any { m ->
                val mid = m.optString("id", "")
                val st = m.optString("receiptState", m.optString("status", "")).trim().lowercase()
                (mid.startsWith("local-") || mid.startsWith("pending-")) && (st == "uncertain" || st == "sending")
            }
        }
        val hasLockedDraft = state.value.activeDraft.let { it.sessionId == sid && !it.pendingOperationId.isNullOrBlank() }
        if (state.value.queuedOperations.isEmpty() && !hasInlineUnconfirmed && !hasLockedDraft) return@launch
        reconcilePendingOpsWithServerAuthoritative(sid, expectedConnGen, expectedChatGen)
    }
}

internal fun SessionHistoryState.reconcilePendingOpsWithServerAuthoritative(
    sid: String,
    expectedConnGen: Long,
    expectedChatGen: Long
) {
    if (sid.isBlank() || sid.startsWith("fixture:")) return
    lastPendingReconcileAtMs.set(System.currentTimeMillis())
    scope.launch(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(sid, "UTF-8")
            val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages?limit=1", null)
            if (expectedConnGen != directory.currentConnectionGeneration() ||
                expectedChatGen != chatGeneration.get() ||
                state.value.activeSession?.id != sid
            ) {
                return@launch
            }
            val pendingArr = res.optJSONArray("pendingOperations") ?: return@launch
            val pendingListTruncated = res.optBoolean("pendingOperationsTruncated", false)
            val authoritativeList = !pendingListTruncated
            val serverPendingOps = mutableListOf<JSONObject>()
            val serverPendingOpIds = mutableSetOf<String>()
            for (i in 0 until pendingArr.length()) {
                val srv = pendingArr.optJSONObject(i) ?: continue
                serverPendingOps.add(srv)
                val id = srv.optString("operationId", srv.optString("id", "")).trim()
                if (id.isNotEmpty()) serverPendingOpIds.add(id)
            }
            val extraFormalFromRes = mutableListOf<MessageReconcile.MessageSig>()
            val resMessages = res.optJSONArray("messages")
            if (resMessages != null) {
                for (i in 0 until resMessages.length()) {
                    val m = resMessages.optJSONObject(i) ?: continue
                    val sig = toMessageSig(m)
                    if (!sig.isLocalOptimistic && !sig.id.startsWith("pending-")) {
                        extraFormalFromRes.add(sig)
                    }
                }
            }
            val retiredOpIds = mutableListOf<String>()
            val failedOpIds = mutableListOf<String>()
            val staleUncertainProbeOpIds = LinkedHashSet<String>()
            val handledOpIds = HashSet<String>()
            val activeSendingOpId = state.value.sendingOperations[sid]
            val reconcileNowMs = System.currentTimeMillis()
            var mutatedActiveMessages = false
            var formalSigs: List<MessageReconcile.MessageSig> = emptyList()
            var latestFormalMs = 0L
            synchronized(controller) {
                if (state.value.activeSession?.id != sid) return@launch
                val existingFormals = activeMessages
                    .filter { !toMessageSig(it).isLocalOptimistic && !it.optString("id", "").startsWith("pending-") }
                    .map { toMessageSig(it) }
                val existingIds = existingFormals.mapNotNull { it.id.ifBlank { null } }.toSet()
                formalSigs = existingFormals + extraFormalFromRes.filter { it.id.isBlank() || it.id !in existingIds }
                latestFormalMs = maxOf(
                    activeMessages
                        .filter { !toMessageSig(it).isLocalOptimistic && !it.optString("id", "").startsWith("pending-") }
                        .maxOfOrNull { m -> m.optLong("timestampMs", PocketModels.parseIsoMs(m.optString("createdAt", ""))) }
                        ?: 0L,
                    extraFormalFromRes.maxOfOrNull { it.timestampMs } ?: 0L
                )
                val iter = activeMessages.iterator()
                while (iter.hasNext()) {
                    val m = iter.next()
                    val mid = m.optString("id", "")
                    if (!mid.startsWith("local-") && !mid.startsWith("pending-")) continue
                    val opId = m.optString("operationId", "").trim()
                    val opRef = if (m.isNull("reference")) "" else m.optString("reference", "").trim()
                    val alreadyCommitted = MessageReconcile.isPendingAlreadyCommitted(formalSigs, toMessageSig(m))
                    val rawCreatedTs = m.optLong("timestampMs", 0L)
                    val createdMs = if (rawCreatedTs > 0L) rawCreatedTs else PocketModels.parseIsoMs(m.optString("createdAt", ""))
                    val decision = if (alreadyCommitted) {
                        MessageReconcile.PendingSyncDecision.MARK_COMPLETED
                    } else {
                        MessageReconcile.reconcileLocalPendingWithServerTruth(
                            opId = opId,
                            opStatus = m.optString("status", ""),
                            opReceiptState = m.optString("receiptState", ""),
                            opCreatedAtMs = createdMs,
                            hasAuthoritativePendingList = authoritativeList,
                            serverPendingOpIds = serverPendingOpIds,
                            latestFormalMessageMs = latestFormalMs,
                            nowMs = reconcileNowMs,
                            keepInStream = m.optBoolean("keepInStream", false),
                            pendingListTruncated = pendingListTruncated,
                            opReference = opRef,
                            isActivelySending = opId.isNotEmpty() && opId == activeSendingOpId
                        )
                    }
                    when (decision) {
                        MessageReconcile.PendingSyncDecision.MARK_COMPLETED -> {
                            iter.remove()
                            mutatedActiveMessages = true
                            if (opId.isNotEmpty()) {
                                handledOpIds.add(opId)
                                retiredOpIds.add(opId)
                                runCatching { store.upsertOperation(opId, sid, "completed", m) }
                            }
                        }
                        MessageReconcile.PendingSyncDecision.MARK_FAILED -> {
                            m.put("status", "failed")
                            m.put("receiptState", "failed")
                            mutatedActiveMessages = true
                            if (opId.isNotEmpty()) {
                                handledOpIds.add(opId)
                                failedOpIds.add(opId)
                                runCatching { store.upsertOperation(opId, sid, "failed", m) }
                            }
                        }
                        MessageReconcile.PendingSyncDecision.RETAIN -> {
                            if (opId.isNotEmpty() && MessageReconcile.classifyMissingUncertainReceipt(
                                    opId = opId,
                                    opStatus = m.optString("status", ""),
                                    opReceiptState = m.optString("receiptState", ""),
                                    opReference = opRef,
                                    opCreatedAtMs = createdMs,
                                    hasAuthoritativePendingList = authoritativeList,
                                    pendingListTruncated = pendingListTruncated,
                                    serverPendingOpIds = serverPendingOpIds,
                                    isActivelySending = opId == activeSendingOpId,
                                    nowMs = reconcileNowMs
                                ) == MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT
                            ) {
                                staleUncertainProbeOpIds.add(opId)
                            }
                        }
                    }
                }
            }
            val localPendingOps = store.pendingOperations(sid)
            for (op in localPendingOps) {
                val opId = op.optString("operationId", "").trim()
                if (opId.isEmpty() || opId in serverPendingOpIds) continue
                val opRef = if (op.isNull("reference")) "" else op.optString("reference", "").trim()
                val alreadyCommitted = MessageReconcile.isPendingAlreadyCommitted(formalSigs, toMessageSig(op))
                val rawCreatedTs = op.optLong("timestampMs", 0L)
                val createdMs = if (rawCreatedTs > 0L) rawCreatedTs else PocketModels.parseIsoMs(op.optString("createdAt", ""))
                val decision = if (alreadyCommitted) {
                    MessageReconcile.PendingSyncDecision.MARK_COMPLETED
                } else {
                    MessageReconcile.reconcileLocalPendingWithServerTruth(
                        opId = opId,
                        opStatus = op.optString("status", ""),
                        opReceiptState = op.optString("receiptState", ""),
                        opCreatedAtMs = createdMs,
                        hasAuthoritativePendingList = authoritativeList,
                        serverPendingOpIds = serverPendingOpIds,
                        latestFormalMessageMs = latestFormalMs,
                        nowMs = reconcileNowMs,
                        keepInStream = op.optBoolean("keepInStream", false),
                        pendingListTruncated = pendingListTruncated,
                        opReference = opRef,
                        isActivelySending = opId == activeSendingOpId
                    )
                }
                when (decision) {
                    MessageReconcile.PendingSyncDecision.MARK_COMPLETED -> {
                        handledOpIds.add(opId)
                        retiredOpIds.add(opId)
                        runCatching { store.upsertOperation(opId, sid, "completed", op) }
                    }
                    MessageReconcile.PendingSyncDecision.MARK_FAILED -> {
                        op.put("status", "failed")
                        op.put("receiptState", "failed")
                        handledOpIds.add(opId)
                        failedOpIds.add(opId)
                        runCatching { store.upsertOperation(opId, sid, "failed", op) }
                    }
                    MessageReconcile.PendingSyncDecision.RETAIN -> {
                        if (MessageReconcile.classifyMissingUncertainReceipt(
                                opId = opId,
                                opStatus = op.optString("status", ""),
                                opReceiptState = op.optString("receiptState", ""),
                                opReference = opRef,
                                opCreatedAtMs = createdMs,
                                hasAuthoritativePendingList = authoritativeList,
                                pendingListTruncated = pendingListTruncated,
                                serverPendingOpIds = serverPendingOpIds,
                                isActivelySending = opId == activeSendingOpId,
                                nowMs = reconcileNowMs
                            ) == MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT
                        ) {
                            staleUncertainProbeOpIds.add(opId)
                        }
                    }
                }
            }
            if (authoritativeList && !pendingListTruncated) {
                val currentDraft = state.value.activeDraft.takeIf { it.sessionId == sid } ?: loadDraft(sid)
                val draftOpId = currentDraft.pendingOperationId?.trim().orEmpty()
                if (draftOpId.isNotEmpty() && draftOpId !in handledOpIds &&
                    MessageReconcile.classifyLockedDraftMissingPending(
                        pendingOperationId = draftOpId,
                        draftUpdatedAtMs = currentDraft.updatedAtMs,
                        hasAuthoritativePendingList = authoritativeList,
                        pendingListTruncated = pendingListTruncated,
                        serverPendingOpIds = serverPendingOpIds,
                        activeSendingOpId = activeSendingOpId,
                        nowMs = reconcileNowMs
                    ) == MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT
                ) {
                    staleUncertainProbeOpIds.add(draftOpId)
                }
            }
            val nextQueued = buildHistoryQueuedList(
                localPending = localPendingOps,
                serverPending = serverPendingOps,
                formalSigs = formalSigs,
                hasAuthoritativeServerList = authoritativeList
            )
            for (opId in retiredOpIds.distinct()) {
                onObservedSubmission(sid, opId)
            }
            for (opId in failedOpIds.distinct()) {
                onFailedSubmission(sid, opId)
            }
            if (mutatedActiveMessages) {
                controller.persistActiveMessagesCache(sid)
            }
            state.update { st ->
                if (expectedConnGen == directory.currentConnectionGeneration() &&
                    expectedChatGen == chatGeneration.get() &&
                    st.activeSession?.id == sid
                ) {
                    if (mutatedActiveMessages || st.queuedOperations != nextQueued) {
                        st.copy(
                            mapData = if (mutatedActiveMessages) controller.buildMapData(sid) else st.mapData,
                            queuedOperations = nextQueued
                        )
                    } else st
                } else st
            }
            if (staleUncertainProbeOpIds.isNotEmpty() &&
                expectedConnGen == directory.currentConnectionGeneration() &&
                expectedChatGen == chatGeneration.get() &&
                state.value.activeSession?.id == sid
            ) {
                staleUncertainProbeOpIds.take(MAX_STALE_RECEIPT_PROBES_PER_SYNC).forEach { opId ->
                    onStaleUncertainReceipt(sid, opId)
                }
            }
        } catch (_: Exception) {
        }
    }
}

internal fun SessionHistoryState.reconcileSendResponseLocked(
    opId: String,
    sid: String,
    realId: String,
    rState: String,
    serverRef: String,
    optimistic: JSONObject,
    chatStatusAtSend: String
): Boolean {
    if (serverRef.isNotBlank()) optimistic.put("reference", serverRef)
    val receiptState = SessionPendingReconciler.receiptStateAfterSend(optimistic, rState)
    val effectiveId = realId.ifBlank { "local-$opId" }
    val waitReason = optimistic.optString("waitReason", "").trim()
    val waitingAhead = optimistic.optString("waitingAhead", "").trim()
    val moveToTray = SessionPendingReconciler.shouldMoveToQueuedTray(
        receiptState = receiptState,
        chatStatus = chatStatusAtSend,
        waitReason = waitReason,
        waitingAhead = waitingAhead,
        steer = SessionPendingReconciler.isSteer(optimistic)
    )
    if (state.value.activeSession?.id != sid) {
        // User switched away from sid: never touch another session's activeMessages,
        // but ALWAYS persist sid's authoritative operation receipt so it is never dropped.
        optimistic.put("id", effectiveId)
        optimistic.put("status", receiptState)
        optimistic.put("receiptState", receiptState)
        optimistic.put("keepInStream", !moveToTray && QueuedOperationsLogic.isQueuedWaitState(receiptState, receiptState))
        runCatching { store.upsertOperation(opId, sid, receiptState, optimistic) }
        return moveToTray
    }
    val outcome = SessionPendingReconciler.reconcileSendResponseInMemory(
        messages = activeMessages,
        queuedOperations = state.value.queuedOperations,
        opId = opId,
        realId = realId,
        rState = rState,
        serverRef = serverRef,
        optimistic = optimistic,
        chatStatusAtSend = chatStatusAtSend,
        sigOf = ::toMessageSig
    )
    runCatching { store.upsertOperation(opId, sid, outcome.persistedState, optimistic) }
    state.update { st ->
        if (st.activeSession?.id == sid && st.queuedOperations != outcome.queuedOperations) {
            st.copy(queuedOperations = outcome.queuedOperations)
        } else st
    }
    return outcome.movedToQueuedTray
}
