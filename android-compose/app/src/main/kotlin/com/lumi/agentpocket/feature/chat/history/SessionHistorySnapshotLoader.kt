package com.lumi.agentpocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic request guard combining connectionGeneration, chatGeneration, and requestSequence
 * so stale/background or out-of-order history/capability responses can never overwrite active state.
 */
internal class SessionRequestGuard {
    data class Token(
        val connectionGeneration: Long,
        val chatGeneration: Long,
        val sequence: Long
    )

    private val requestSeq = AtomicLong(0L)
    private val lastCommittedSeq = AtomicLong(0L)

    fun capture(connectionGeneration: Long, chatGeneration: Long): Token = Token(
        connectionGeneration = connectionGeneration,
        chatGeneration = chatGeneration,
        sequence = requestSeq.incrementAndGet()
    )

    fun isCurrent(token: Token, currentConnGen: Long, currentChatGen: Long): Boolean =
        token.connectionGeneration == currentConnGen &&
            token.chatGeneration == currentChatGen &&
            token.sequence >= lastCommittedSeq.get()

    @Synchronized
    fun tryCommit(token: Token, currentConnGen: Long, currentChatGen: Long): Boolean {
        if (token.connectionGeneration != currentConnGen) return false
        if (token.chatGeneration != currentChatGen) return false
        if (token.sequence < lastCommittedSeq.get()) return false
        if (token.sequence > lastCommittedSeq.get()) {
            lastCommittedSeq.set(token.sequence)
        }
        return true
    }
}

internal fun SessionHistoryState.isHistoryTokenCurrent(token: SessionRequestGuard.Token, sid: String): Boolean =
    state.value.activeSession?.id == sid &&
        snapshotGuard.isCurrent(token, directory.currentConnectionGeneration(), chatGeneration.get())

internal fun SessionHistoryState.tryCommitHistoryToken(token: SessionRequestGuard.Token, sid: String): Boolean {
    if (state.value.activeSession?.id != sid) return false
    return snapshotGuard.tryCommit(token, directory.currentConnectionGeneration(), chatGeneration.get())
}

internal fun SessionHistoryState.fetchSessionMapAndLatestInternal(
    sid: String,
    expectedConnGen: Long,
    expectedChatGen: Long
) {
    val reqToken = snapshotGuard.capture(expectedConnGen, expectedChatGen)
    if (!isHistoryTokenCurrent(reqToken, sid)) return
    scope.launch(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(sid, "UTF-8")
            val isEmptyNow = synchronized(controller) { activeMessages.isEmpty() }
            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    it.copy(
                        loadingHistory = isEmptyNow,
                        loadingHistoryHint = if (isEmptyNow) "正在载入最新对话…" else ""
                    )
                } else it
            }

            var serverPendingOps = emptyList<JSONObject>()
            var hasAuthoritativePendingList = false
            var pendingListTruncated = false
            var snapshotScope = directory.connectionScopeId()
            var snapshotEventSourceId = ""
            var pagesFetchedSoFar = 0
            val walk = HistoryWalk.walkUntilVisible(
                startCursor = null,
                isCancelled = { !isHistoryTokenCurrent(reqToken, sid) },
                stopWhen = { collected ->
                    // Fetch up to 3 pages (150 raw rows) so commentary-heavy turns still open
                    // with a generous multi-turn conversation window instead of 1-2 visible bubbles (P-2H6).
                    if (collected.isEmpty()) false
                    else pagesFetchedSoFar >= 3 || HistoryWalk.countSubstantiveTurns(collected) >= 10
                },
                onStep = { pageNum ->
                    pagesFetchedSoFar = pageNum
                    if (pageNum > 1 && isHistoryTokenCurrent(reqToken, sid)) {
                        val hint = "正在载入更多历史正文（第 ${pageNum} 页）…"
                        state.update {
                            if (isHistoryTokenCurrent(reqToken, sid)) {
                                it.copy(loadingHistory = it.mapData.turns.isEmpty(), loadingHistoryHint = hint, chatStatusExtra = hint)
                            } else it
                        }
                    }
                },
                fetchPage = { cursor ->
                    val q = if (cursor == null) "?limit=50" else "?limit=50&before=${URLEncoder.encode(cursor, "UTF-8")}"
                    val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages$q", null)
                    val arr = res.optJSONArray("messages")
                    val items = mutableListOf<JSONObject>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
                    }
                    val nextBefore = if (res.isNull("nextBefore")) null else res.optString("nextBefore", "")
                    val evId = res.optString("latestEventId", "")
                    if (cursor == null && isHistoryTokenCurrent(reqToken, sid)) {
                        snapshotScope = PocketHttp.cleanGatewayId(res.optString("gatewayId")).takeIf { it.isNotEmpty() }
                            ?.let { "gw:$it" } ?: directory.connectionScopeId()
                        snapshotEventSourceId = res.optString("eventSourceId", "").trim()
                            .ifEmpty { res.optJSONObject("connection")?.optString("eventSourceId", "").orEmpty().trim() }
                        val pendingArr = res.optJSONArray("pendingOperations")
                        if (pendingArr != null) {
                            pendingListTruncated = res.optBoolean("pendingOperationsTruncated", false)
                            hasAuthoritativePendingList = !pendingListTruncated
                            val parsedPending = mutableListOf<JSONObject>()
                            for (i in 0 until pendingArr.length()) {
                                pendingArr.optJSONObject(i)?.let { parsedPending.add(it) }
                            }
                            serverPendingOps = parsedPending
                        }
                        val snapshotObj = res.optJSONObject("session")
                        val progressObj = res.optJSONObject("progress")
                        val refreshed = parseSnapshotSession(snapshotObj, sid, store)
                        val hasTopStatus = !res.isNull("status") && res.optString("status", "").isNotBlank()
                        val hasTopTurnId = !res.isNull("currentTurnId") && res.optString("currentTurnId", "").isNotBlank()
                        if (refreshed != null || progressObj != null || hasTopStatus || hasTopTurnId) {
                            state.update { st ->
                                if (isHistoryTokenCurrent(reqToken, sid)) {
                                    applySessionSnapshotToState(st, sid, res, snapshotObj, progressObj, refreshed)
                                } else st
                            }
                        }
                    }
                    HistoryWalk.PageData(
                        messages = items,
                        nextBefore = nextBefore,
                        latestEventId = evId
                    )
                }
            )

            if (!tryCommitHistoryToken(reqToken, sid)) return@launch
            val formalSigs = synchronized(controller) {
                if (!isHistoryTokenCurrent(reqToken, sid)) return@launch
                // Current gateways identify snapshots by gateway header; the stream supplies the optional event source.
                val source = snapshotEventSourceId.ifBlank {
                    if (snapshotScope == activeCursorScope) activeEventSourceId else ""
                }.ifBlank { CursorStoreKey.DEFAULT_SOURCE_ID }
                val sameSource = snapshotScope.startsWith("gw:") && snapshotScope == messageGatewayScope &&
                    source == messageEventSourceId
                val allowRetainOlder = sameSource && (!cachedHistoryTruncatedOnDisk || walk.messages.isEmpty())
                val refreshed = historyRefreshPage(activeMessages, walk.messages, !walk.nextBefore.isNullOrEmpty(), allowRetainOlder)
                if (!refreshed.retainedOlderPage || walk.messages.isEmpty() && nextBeforeCursor == null) {
                    nextBeforeCursor = walk.nextBefore
                }
                if (walk.messages.isNotEmpty()) {
                    cachedHistoryTruncatedOnDisk = false
                }
                val repair = if (refreshed.retainedOlderPage) repairFromTokens else emptyList()
                activeMessages.clear()
                activeMessages.addAll(refreshed.messages)
                messageGatewayScope = snapshotScope
                messageEventSourceId = source
                repairFromTokens = HistoryWalk.mergeRepairFromTokens(repair, walk.olderPageEventIds)
                activeMessages.map { toMessageSig(it) }
            }
            val serverPendingOpIds = serverPendingOps
                .mapNotNull { it.optString("operationId", it.optString("id", "")).trim().ifEmpty { null } }
                .toSet()
            val latestFormalMessageMs = walk.messages.maxOfOrNull { m ->
                m.optLong("timestampMs", PocketModels.parseIsoMs(m.optString("createdAt", "")))
            } ?: 0L
            val localPendingOps = store.pendingOperations(sid)
            val pendingSigs = localPendingOps.map { toMessageSig(it) }
            val inlineLocalIds = localPendingOps.filter(SessionPendingReconciler::staysInline)
                .map { it.optString("operationId") }.toSet()
            val overlaidOpIds = mutableSetOf<String>()
            val activeSendingOpId = state.value.sendingOperations[sid]
            val reconcileNowMs = System.currentTimeMillis()
            var earliestOrphanGraceDelayMs = Long.MAX_VALUE
            val staleUncertainProbeOpIds = LinkedHashSet<String>()
            val handledOpIds = HashSet<String>()
            for ((index, op) in localPendingOps.withIndex()) {
                val opId = op.optString("operationId", "")
                if (opId !in serverPendingOpIds && MessageReconcile.isPendingAlreadyCommitted(formalSigs, pendingSigs[index], pendingSigs)) {
                    if (opId.isNotEmpty()) {
                        handledOpIds.add(opId)
                        store.upsertOperation(opId, sid, "completed", op)
                        onObservedSubmission(sid, opId)
                    }
                    continue
                }
                val rawCreatedTs = op.optLong("timestampMs", 0L)
                val createdMs = if (rawCreatedTs > 0L) rawCreatedTs else PocketModels.parseIsoMs(op.optString("createdAt", ""))
                val opRef = if (op.isNull("reference")) "" else op.optString("reference", "").trim()
                val decision = MessageReconcile.reconcileLocalPendingWithServerTruth(
                    opId = opId,
                    opStatus = op.optString("status", ""),
                    opReceiptState = op.optString("receiptState", ""),
                    opCreatedAtMs = createdMs,
                    hasAuthoritativePendingList = hasAuthoritativePendingList,
                    serverPendingOpIds = serverPendingOpIds,
                    latestFormalMessageMs = latestFormalMessageMs,
                    nowMs = reconcileNowMs,
                    keepInStream = op.optBoolean("keepInStream", false),
                    pendingListTruncated = pendingListTruncated,
                    opReference = opRef,
                    isActivelySending = opId.isNotEmpty() && opId == activeSendingOpId
                )
                if (decision == MessageReconcile.PendingSyncDecision.MARK_COMPLETED) {
                    if (opId.isNotEmpty()) {
                        handledOpIds.add(opId)
                        store.upsertOperation(opId, sid, "completed", op)
                        onObservedSubmission(sid, opId)
                    }
                    continue
                }
                if (decision == MessageReconcile.PendingSyncDecision.MARK_FAILED) {
                    op.put("status", "failed")
                    op.put("receiptState", "failed")
                    if (opId.isNotEmpty()) {
                        handledOpIds.add(opId)
                        store.upsertOperation(opId, sid, "failed", op)
                        onFailedSubmission(sid, opId)
                    }
                }
                val opSt = op.optString("status", "")
                val opRState = op.optString("receiptState", "")
                if (decision == MessageReconcile.PendingSyncDecision.RETAIN && opId.isNotEmpty()) {
                    when (MessageReconcile.classifyMissingUncertainReceipt(
                        opId = opId,
                        opStatus = opSt,
                        opReceiptState = opRState,
                        opReference = opRef,
                        opCreatedAtMs = createdMs,
                        hasAuthoritativePendingList = hasAuthoritativePendingList,
                        pendingListTruncated = pendingListTruncated,
                        serverPendingOpIds = serverPendingOpIds,
                        isActivelySending = opId == activeSendingOpId,
                        nowMs = reconcileNowMs
                    )) {
                        MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT -> {
                            staleUncertainProbeOpIds.add(opId)
                        }
                        MessageReconcile.StaleUncertainReceiptAction.WAIT_GRACE -> {
                            val remaining = (MessageReconcile.UNCERTAIN_SUPERSEDED_GRACE_MS - (reconcileNowMs - createdMs))
                                .coerceIn(500L, MessageReconcile.UNCERTAIN_SUPERSEDED_GRACE_MS) + 500L
                            if (remaining < earliestOrphanGraceDelayMs) {
                                earliestOrphanGraceDelayMs = remaining
                            }
                        }
                        MessageReconcile.StaleUncertainReceiptAction.NONE -> Unit
                    }
                }
                val srvMatch = serverPendingOps.firstOrNull {
                    it.optString("operationId", it.optString("id", "")).trim() == opId
                }
                val effWaitReason = srvMatch?.takeIf { !it.isNull("waitReason") }?.optString("waitReason", "").orEmpty().trim()
                    .ifBlank { op.optString("waitReason", "").trim() }
                val effWaitingAhead = srvMatch?.takeIf { !it.isNull("waitingAhead") }?.optString("waitingAhead", "").orEmpty().trim()
                    .ifBlank { op.optString("waitingAhead", "").trim() }
                val effState = opRState.ifBlank { opSt }.trim().lowercase(Locale.ROOT)
                if (hasAuthoritativePendingList && !pendingListTruncated &&
                    opId !in serverPendingOpIds &&
                    opRef.isEmpty() &&
                    (effState == "uncertain" || effState == "sending") &&
                    opId != activeSendingOpId &&
                    createdMs > 0L
                ) {
                    val remaining = (MessageReconcile.ORPHAN_LOCAL_UNCERTAIN_GRACE_MS - (reconcileNowMs - createdMs))
                        .coerceAtLeast(500L) + 500L
                    if (remaining < earliestOrphanGraceDelayMs) {
                        earliestOrphanGraceDelayMs = remaining
                    }
                }
                val inlineSend = SessionPendingReconciler.staysInline(op) || SessionPendingReconciler.staysInline(srvMatch)
                val awaitingEchoInline = effState == "accepted" && opId !in serverPendingOpIds &&
                    effWaitReason.isEmpty() && effWaitingAhead.isEmpty()
                val keepInline = inlineSend || awaitingEchoInline || (op.optBoolean("keepInStream", false) &&
                    !SessionPendingReconciler.shouldMoveToQueuedTray(
                        receiptState = opRState.ifBlank { opSt },
                        chatStatus = "idle",
                        waitReason = effWaitReason,
                        waitingAhead = effWaitingAhead
                    ))
                // ISS-037 / ISS-074: Queued/accepted operations live in QueuedMessagesTray unless
                // explicitly kept inline as an active idle-started turn or awaiting echo (ISS-319).
                if (QueuedOperationsLogic.isQueuedWaitState(opSt, opRState) && !keepInline) {
                    continue
                }
                if (effState == "sending" || effState == "uncertain" || effState == "failed" || keepInline) {
                    if (opId.isNotEmpty()) overlaidOpIds.add(opId)
                    controller.upsertMessage(op, sid)
                }
            }
            if (hasAuthoritativePendingList && !pendingListTruncated) {
                val currentDraft = state.value.activeDraft.takeIf { it.sessionId == sid } ?: loadDraft(sid)
                val draftOpId = currentDraft.pendingOperationId?.trim().orEmpty()
                if (draftOpId.isNotEmpty() && draftOpId !in handledOpIds) {
                    when (MessageReconcile.classifyLockedDraftMissingPending(
                        pendingOperationId = draftOpId,
                        draftUpdatedAtMs = currentDraft.updatedAtMs,
                        hasAuthoritativePendingList = hasAuthoritativePendingList,
                        pendingListTruncated = pendingListTruncated,
                        serverPendingOpIds = serverPendingOpIds,
                        activeSendingOpId = activeSendingOpId,
                        nowMs = reconcileNowMs
                    )) {
                        MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT -> {
                            staleUncertainProbeOpIds.add(draftOpId)
                        }
                        MessageReconcile.StaleUncertainReceiptAction.WAIT_GRACE -> {
                            val remaining = (MessageReconcile.UNCERTAIN_SUPERSEDED_GRACE_MS - (reconcileNowMs - currentDraft.updatedAtMs))
                                .coerceIn(500L, MessageReconcile.UNCERTAIN_SUPERSEDED_GRACE_MS) + 500L
                            if (remaining < earliestOrphanGraceDelayMs) {
                                earliestOrphanGraceDelayMs = remaining
                            }
                        }
                        MessageReconcile.StaleUncertainReceiptAction.NONE -> Unit
                    }
                }
            }
            // Hydrate authoritative server pendingOperations (non-queued e.g. sending/uncertain only)
            for (srv in serverPendingOps) {
                val opId = srv.optString("operationId", srv.optString("id", "")).trim()
                if (opId.isEmpty()) continue
                val ref = if (srv.isNull("reference")) "" else srv.optString("reference", "").trim()
                val rState = srv.optString("receiptState", "queued").ifBlank { "queued" }
                val waitReason = if (srv.isNull("waitReason")) "" else srv.optString("waitReason", "").trim()
                val waitingAhead = if (srv.isNull("waitingAhead")) "" else srv.optString("waitingAhead", "").trim()
                val inlineSend = opId in inlineLocalIds || SessionPendingReconciler.staysInline(srv)
                if (!inlineSend && QueuedOperationsLogic.isQueuedWaitState(rState, rState)) {
                    val moveSrvToTray = opId !in overlaidOpIds ||
                        SessionPendingReconciler.shouldMoveToQueuedTray(rState, "idle", waitReason, waitingAhead)
                    if (moveSrvToTray) {
                        synchronized(controller) {
                            if (state.value.activeSession?.id == sid) {
                                activeMessages.removeAll { m ->
                                    val mid = m.optString("id", "")
                                    m.optString("operationId", "") == opId &&
                                        (mid.startsWith("local-") || mid.startsWith("pending-"))
                                }
                            }
                        }
                        overlaidOpIds.remove(opId)
                    }
                    continue
                }
                if (opId in overlaidOpIds) {
                    controller.updateOperationMessage(opId, sid) { existing ->
                        existing.put("status", rState)
                        existing.put("receiptState", rState)
                        if (ref.isNotEmpty()) existing.put("reference", ref)
                        if (waitReason.isNotEmpty()) existing.put("waitReason", waitReason)
                        if (waitingAhead.isNotEmpty()) existing.put("waitingAhead", waitingAhead)
                    }
                    continue
                }
                val effSrv = rState.trim().lowercase(Locale.ROOT)
                if (effSrv != "sending" && effSrv != "uncertain" &&
                    !(inlineSend && (effSrv == "applied" || QueuedOperationsLogic.isQueuedWaitState(rState, rState)))
                ) continue
                val rawText = if (srv.isNull("text")) "" else srv.optString("text", "")
                val displayText = rawText.ifBlank {
                    val tag = ref.ifBlank { WorkbenchModels.formatShortRef(opId) }
                    "结果待核对（$tag）"
                }
                val synthetic = JSONObject().apply {
                    put("id", "pending-$opId")
                    if (SessionPendingReconciler.isSteer(srv)) put("mode", "steer")
                    put("operationId", opId)
                    if (ref.isNotEmpty()) put("reference", ref)
                    put("role", "user")
                    put("text", displayText)
                    put("createdAt", srv.optString("createdAt"))
                    put("status", rState)
                    put("receiptState", rState)
                    if (srv.optBoolean("textTruncated", false)) put("textTruncated", true)
                    srv.optJSONArray("attachments")?.takeIf { it.length() > 0 }?.let { put("attachments", it) }
                    if (waitReason.isNotEmpty()) put("waitReason", waitReason)
                    if (waitingAhead.isNotEmpty()) put("waitingAhead", waitingAhead)
                }
                if (!MessageReconcile.isPendingAlreadyCommitted(formalSigs, toMessageSig(synthetic))) {
                    controller.upsertMessage(synthetic, sid)
                }
            }
            val nextQueued = buildHistoryQueuedList(
                localPending = localPendingOps,
                serverPending = serverPendingOps,
                formalSigs = formalSigs,
                hasAuthoritativeServerList = hasAuthoritativePendingList
            ).filterNot { it.operationId in overlaidOpIds }
            if (hasAuthoritativePendingList) {
                lastPendingReconcileAtMs.set(System.currentTimeMillis())
            }
            val scopeId = snapshotScope
            synchronized(controller) {
                if (!isHistoryTokenCurrent(reqToken, sid)) return@launch
                if (activeCursorScope != scopeId) {
                    latestEventId = ""
                    activeEventSourceId = cursorManager.loadLastSource(scopeId, sid)
                }
                activeCursorScope = scopeId
                if (snapshotEventSourceId.isNotEmpty()) {
                    activeEventSourceId = snapshotEventSourceId
                    cursorManager.saveLastSource(scopeId, sid, snapshotEventSourceId)
                }
                if (walk.anchorLatestEventId.isNotEmpty()) {
                    latestEventId = walk.anchorLatestEventId
                    cursorManager.saveCursor(scopeId, activeEventSourceId, sid, walk.anchorLatestEventId)
                }
            }
            hasSyncedCapabilitiesForCurrentChat = true

            controller.persistActiveMessagesCache(sid)

            val mapData = controller.buildMapData(sid)
            val emptyAfter = synchronized(controller) { activeMessages.isEmpty() }
            val extra = when {
                emptyAfter && !nextBeforeCursor.isNullOrEmpty() -> "当前区间为工具记录，可继续向前查找"
                walk.pagesFetched > 1 -> "已定位最近可见正文"
                else -> ""
            }
            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    val recoveredConn = if (!it.offlineDemoMode &&
                        it.fixtureScenario != WorkbenchModels.FixtureScenario.OFFLINE_STALE &&
                        (!it.connMeta.online || it.connMeta.stale)
                    ) {
                        PocketModels.ConnectionMeta().apply {
                            online = true
                            stale = false
                            via = store.get("last_good_channel", "").ifBlank { it.connMeta.via.ifBlank { "lan" } }
                            observedAt = PocketModels.nowIsoUtc()
                        }
                    } else it.connMeta
                    it.copy(
                        connMeta = recoveredConn,
                        mapData = mapData,
                        queuedOperations = nextQueued,
                        hasOlderMessages = !nextBeforeCursor.isNullOrEmpty(),
                        loadingHistory = false,
                        loadingHistoryHint = "",
                        chatStatusExtra = extra,
                        chatLoadedNonce = it.chatLoadedNonce + 1L
                    )
                } else it
            }
            startStream(sid, reqToken.connectionGeneration, reqToken.chatGeneration, snapshotScope)
            if (staleUncertainProbeOpIds.isNotEmpty() && isHistoryTokenCurrent(reqToken, sid)) {
                staleUncertainProbeOpIds.take(MAX_STALE_RECEIPT_PROBES_PER_SYNC).forEach { opId ->
                    onStaleUncertainReceipt(sid, opId)
                }
            }
            if (earliestOrphanGraceDelayMs < Long.MAX_VALUE) {
                scheduleDebouncedPendingReconcile(
                    sid = sid,
                    expectedConnGen = reqToken.connectionGeneration,
                    expectedChatGen = reqToken.chatGeneration,
                    minIntervalMs = earliestOrphanGraceDelayMs
                )
            }
        } catch (e: Exception) {
            if (!isHistoryTokenCurrent(reqToken, sid)) return@launch
            AppLogManager.log("net_conn", "fetch_messages_failed sid=$sid err=${e.javaClass.simpleName}: ${e.message}")
            val msg = e.message.orEmpty()
            val cleanErr = if ("unexpected" in msg || "Unable to" in msg || "Failed to connect" in msg || "Socket" in msg) {
                "离线缓存"
            } else msg.ifBlank { "离线缓存" }
            var fallbackMap: PocketModels.ConversationMapData? = null
            val offlinePendingOps = store.pendingOperations(sid)
            if (isHistoryTokenCurrent(reqToken, sid) && synchronized(controller) { activeMessages.isEmpty() }) {
                val cachedMsgs = store.cachedSessionMessages(sid)
                val cachedScope = cachedMsgs.optString("gatewayScope")
                val arr = cachedMsgs.optJSONArray("messages")?.takeIf {
                    cachedScope.isEmpty() || cachedScope == directory.connectionScopeId()
                }
                if (arr != null) {
                    synchronized(controller) {
                        if (activeMessages.isEmpty() && isHistoryTokenCurrent(reqToken, sid)) {
                            messageGatewayScope = cachedScope
                            messageEventSourceId = cachedMsgs.optString("eventSourceId")
                            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { activeMessages.add(it) }
                            nextBeforeCursor = if (cachedMsgs.isNull("nextBefore")) null else cachedMsgs.optString("nextBefore", "")
                            cachedHistoryTruncatedOnDisk = cachedMsgs.optBoolean("truncatedOnDisk", false)
                        }
                    }
                }
                val cachedSigs = synchronized(controller) { activeMessages.map { toMessageSig(it) } }
                val pendingSigs = offlinePendingOps.map { toMessageSig(it) }
                for ((index, op) in offlinePendingOps.withIndex()) {
                    if (!MessageReconcile.isPendingAlreadyCommitted(cachedSigs, pendingSigs[index], pendingSigs) &&
                        (SessionPendingReconciler.staysInline(op) || op.optString("receiptState") == "uncertain" || op.optString("status") == "sending")
                    ) {
                        controller.upsertMessage(op, sid)
                    }
                }
                if (synchronized(controller) { activeMessages.isNotEmpty() }) {
                    fallbackMap = controller.buildMapData(sid)
                }
            }
            val offlineSigs = synchronized(controller) { activeMessages.map { toMessageSig(it) } }
            val fallbackQueued = buildHistoryQueuedList(
                localPending = offlinePendingOps,
                serverPending = emptyList(),
                formalSigs = offlineSigs,
                hasAuthoritativeServerList = false
            )
            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    it.copy(
                        mapData = fallbackMap ?: it.mapData,
                        queuedOperations = fallbackQueued,
                        hasOlderMessages = !nextBeforeCursor.isNullOrEmpty(),
                        loadingHistory = false,
                        loadingHistoryHint = "",
                        chatStatusExtra = cleanErr,
                        chatLoadedNonce = it.chatLoadedNonce + 1L
                    )
                } else it
            }
            if (isHistoryTokenCurrent(reqToken, sid)) {
                startStream(sid, reqToken.connectionGeneration, reqToken.chatGeneration, directory.connectionScopeId())
            }
        }
    }
}

internal fun parseSnapshotSession(
    snapshotObj: JSONObject?,
    sid: String,
    store: PocketStore?
): PocketModels.SessionItem? {
    val obj = snapshotObj ?: return null
    val parsed = PocketModels.parseSession(obj, store)
    if (parsed.id.isBlank()) {
        parsed.id = sid
    }
    return parsed.takeIf { it.id == sid }
}

internal val CONFIRMED_IDLE_SESSION_STATUSES = setOf("idle", "completed", "done")

internal fun isConfirmedIdleSessionStatus(status: String?): Boolean =
    status?.trim()?.lowercase(Locale.ROOT) in CONFIRMED_IDLE_SESSION_STATUSES

internal fun reconcileSendModesWithLiveTurn(
    sendModes: WorkbenchModels.SendModesSnapshot?,
    active: Boolean,
    liveTurnId: String,
    confirmedInactive: Boolean = false,
    authoritativePayload: Boolean = false,
): WorkbenchModels.SendModesSnapshot? {
    if (sendModes == null) return null
    val imm = sendModes.immediate
    if (!imm.supported) return sendModes
    if (confirmedInactive || !active) {
        if (!confirmedInactive) return sendModes
        // Respect fresh authoritative gateway sendModes returned in the SAME payload
        // (e.g. explicit TURN_IDLE / OWNER_OFFLINE / TURN_SYNCING); only scrub a contradictory
        // expectedTurnId when confirmed idle with no live turn.
        if (authoritativePayload) {
            if (liveTurnId.isBlank() && !imm.expectedTurnId.isNullOrBlank()) {
                val keepNewTurn = imm.available && imm.target == "new_turn"
                return sendModes.copy(
                    immediate = imm.copy(
                        available = keepNewTurn,
                        target = if (keepNewTurn) "new_turn" else null,
                        expectedTurnId = null,
                        reasonCode = if (keepNewTurn) null else imm.reasonCode ?: "TURN_IDLE",
                    )
                )
            }
            return sendModes
        }
        // Carried-over (stale) sendModes while the session is now confirmed idle/completed:
        // scrub stale TURN_SYNCING lock and stale expectedTurnId from the finished turn
        // without fabricating unauthorized immediate target = "new_turn" (gateway/application/send-modes.mjs).
        val hasStaleSync = imm.reasonCode == "TURN_SYNCING"
        val hasStaleTurn = liveTurnId.isBlank() && !imm.expectedTurnId.isNullOrBlank()
        if (!hasStaleSync && !hasStaleTurn) return sendModes
        val preservesAuthoritativeNewTurn = imm.available && imm.target == "new_turn" && !hasStaleSync
        return if (preservesAuthoritativeNewTurn) {
            sendModes.copy(
                immediate = imm.copy(
                    expectedTurnId = null,
                    reasonCode = null,
                )
            )
        } else {
            sendModes.copy(
                immediate = imm.copy(
                    available = false,
                    target = null,
                    expectedTurnId = null,
                    reasonCode = "TURN_IDLE",
                )
            )
        }
    }
    if (liveTurnId.isBlank() || imm.target == "new_turn") return sendModes
    val staleSync = !imm.available && (imm.reasonCode == "TURN_SYNCING" || imm.reasonCode == "TURN_IDLE")
    val missingExpectedTurn = imm.available && imm.expectedTurnId.isNullOrBlank()
    if (!staleSync && !missingExpectedTurn) return sendModes
    return sendModes.copy(
        immediate = imm.copy(
            available = true,
            expectedTurnId = liveTurnId,
            reasonCode = null,
        )
    )
}

internal fun applySessionSnapshotMetadata(
    st: AgentPocketUiState,
    sid: String,
    res: JSONObject,
    snapshotObj: JSONObject?,
    progressObj: JSONObject?,
    refreshed: PocketModels.SessionItem?,
    fallbackBase: String = "",
    onSaveRunProgress: (RunProgressModels.RunProgressSnapshot) -> Unit = {}
): AgentPocketUiState {
    if (st.activeSession?.id != sid) return st
    val snapSendModes = snapshotObj?.let { WorkbenchModels.parseSendModes(it.optJSONObject("sendModes")) }
        ?: res.optJSONObject("sendModes")?.let { WorkbenchModels.parseSendModes(it) }
    val effectivePlatform = refreshed?.agent ?: st.activeSession.agent
    val hydratedProgress = progressObj?.let {
        RunProgressModels.parseProgressJson(it, effectivePlatform, st.runProgress)
    } ?: st.runProgress
    val incomingGoalField = resolveIncomingSessionGoalField(snapshotObj, progressObj, refreshed)
    val incomingPastGoalsField = resolveIncomingSessionPastGoalsField(snapshotObj, progressObj, refreshed)
    val nextSessionGoal = mergeSessionGoal(
        current = st.sessionGoal,
        incoming = incomingGoalField.goal,
        hasGoalField = incomingGoalField.present,
        sessionChanged = false,
        incomingPastGoals = incomingPastGoalsField.pastGoals
    )
    val nextSessionPastGoals = mergeSessionPastGoals(
        current = st.sessionPastGoals,
        incoming = incomingPastGoalsField.pastGoals,
        hasPastGoalsField = incomingPastGoalsField.present,
        previousGoal = st.sessionGoal,
        nextGoal = nextSessionGoal,
        sessionChanged = false
    )
    val hydratedSteps = if (hydratedProgress != null && hydratedProgress.steps.isNotEmpty()) {
        hydratedProgress.steps.map { s -> WorkbenchModels.PlanStepItem(s.id, s.title, s.status) }
    } else st.planSteps
    val hydratedTools = if (hydratedProgress != null && hydratedProgress.activities.isNotEmpty()) {
        hydratedProgress.activities
    } else st.liveTools
    val topStatus = if (res.isNull("status")) "" else res.optString("status", "").trim()
    val topTurnId = if (res.isNull("currentTurnId")) "" else res.optString("currentTurnId", "").trim()
    val effectiveStatus = refreshed?.status?.ifBlank { null }
        ?: topStatus.ifBlank { null }
        ?: hydratedProgress?.status?.ifBlank { null }
        ?: st.chatStatus
    val normalizedEffectiveStatus = effectiveStatus.trim().lowercase(Locale.ROOT)
    val isSnapActive = normalizedEffectiveStatus in setOf("running", "waiting", "streaming")
    val confirmedSnapIdle = !isSnapActive && isConfirmedIdleSessionStatus(normalizedEffectiveStatus)
    val hasActiveBackground = !isSnapActive &&
        RunProgressModels.hasActiveBackgroundTasks(hydratedProgress) &&
        (refreshed == null || refreshed.backgroundActive || (hydratedProgress?.backgroundTaskCount ?: 0) > 0)
    val hasLiveSchedule = progressObj?.has("waitTimers") == true && RunProgressModels.hasActiveWaitTimers(hydratedProgress)
    val effectiveProgress = if (isSnapActive || hasActiveBackground || hasLiveSchedule) hydratedProgress else null
    val effectiveSteps = if (isSnapActive) hydratedSteps else emptyList()
    val effectiveTools = if (isSnapActive || hasActiveBackground) hydratedTools else emptyList()
    val archivedCompleted = if (effectiveProgress == null) {
        val richCandidate = hydratedProgress?.takeIf { it.hasRichContent } ?: st.runProgress?.takeIf { it.hasRichContent }
        richCandidate?.copy(
            status = if (effectiveStatus == "error") "error" else "completed"
        ) ?: st.lastCompletedRunProgress
    } else st.lastCompletedRunProgress
    if (effectiveProgress != null) onSaveRunProgress(effectiveProgress)
    else if (archivedCompleted != null && !isSnapActive) onSaveRunProgress(archivedCompleted)
    val resolvedBgTaskCount = refreshed?.backgroundTaskCount?.takeIf { it > 0 }
        ?: hydratedProgress?.backgroundTaskCount?.takeIf { it > 0 }
        ?: (if (refreshed?.backgroundActive == false) 0 else null)
    val syncedSessions = if (st.sessions.any { s ->
            s.id == sid && (
                s.status != effectiveStatus ||
                    (refreshed != null && (
                        s.backgroundActive != refreshed.backgroundActive ||
                            s.backgroundTaskCount != (resolvedBgTaskCount ?: refreshed.backgroundTaskCount) ||
                            s.activeSubagentCount != refreshed.activeSubagentCount ||
                            s.subagentCount != refreshed.subagentCount
                        ))
                )
        }
    ) {
        st.sessions.map { s ->
            if (s.id == sid) {
                s.withStatusUpdate(
                    effectiveStatus,
                    null,
                    refreshed?.backgroundActive,
                    refreshed?.activeSubagentCount,
                    refreshed?.subagentCount,
                    resolvedBgTaskCount ?: refreshed?.backgroundTaskCount
                )
            } else s
        }
    } else st.sessions
    val updatedActiveSession = (refreshed ?: st.activeSession).let { base ->
        val nextBgActive = if (hasActiveBackground) true else refreshed?.backgroundActive
        val nextBgCount = resolvedBgTaskCount ?: refreshed?.backgroundTaskCount
        if (base.status != effectiveStatus ||
            (nextBgActive != null && base.backgroundActive != nextBgActive) ||
            (nextBgCount != null && base.backgroundTaskCount != nextBgCount)
        ) {
            base.withStatusUpdate(effectiveStatus, null, nextBgActive, null, null, nextBgCount)
        } else base
    }
    val explicitSnapTurnId = snapSendModes?.immediate?.expectedTurnId?.ifBlank { null }
        ?: refreshed?.currentTurnId?.ifBlank { null }
        ?: topTurnId.ifBlank { null }
    val progressSnapTurnId = if (progressObj != null && isSnapActive) {
        hydratedProgress?.turnId?.ifBlank { null }
    } else {
        null
    }
    val resolvedSnapTurnId = when {
        !isSnapActive && normalizedEffectiveStatus != "unknown" -> ""
        explicitSnapTurnId != null -> explicitSnapTurnId
        progressSnapTurnId != null -> progressSnapTurnId
        snapshotObj?.has("currentTurnId") == true || res.has("currentTurnId") -> ""
        else -> st.currentTurnId
    }
    val effectiveSnapSendModes = reconcileSendModesWithLiveTurn(
        sendModes = snapSendModes ?: st.liveSendModes,
        active = isSnapActive,
        liveTurnId = resolvedSnapTurnId,
        confirmedInactive = confirmedSnapIdle,
        authoritativePayload = snapSendModes != null,
    )
    val resolvedCanClearGoal = when {
        res.has("canClearGoal") && !res.isNull("canClearGoal") -> res.optBoolean("canClearGoal", false)
        snapshotObj != null && snapshotObj.has("canClearGoal") && !snapshotObj.isNull("canClearGoal") ->
            snapshotObj.optBoolean("canClearGoal", false)
        refreshed != null -> refreshed.canClearGoal
        else -> st.sessionCanClearGoal
    }
    return st.copy(
        sessions = syncedSessions,
        activeSession = updatedActiveSession,
        slashHint = SlashCatalogHint.read(sid, snapshotObj) ?: st.slashHint?.takeIf { it.session == sid },
        connMeta = if (refreshed != null) PocketModels.parseConnection(res, fallbackBase) else st.connMeta,
        chatStatus = effectiveStatus,
        currentTurnId = resolvedSnapTurnId,
        liveSteerAvailable = if (refreshed != null || effectiveSnapSendModes != null) (effectiveSnapSendModes?.immediate?.available ?: false) else st.liveSteerAvailable,
        liveSendModes = effectiveSnapSendModes,
        runProgress = effectiveProgress,
        lastCompletedRunProgress = archivedCompleted,
        sessionGoal = nextSessionGoal,
        sessionCanClearGoal = resolvedCanClearGoal,
        sessionPastGoals = nextSessionPastGoals,
        planSteps = effectiveSteps,
        liveTools = effectiveTools
    )
}

private fun SessionHistoryState.applySessionSnapshotToState(
    st: AgentPocketUiState,
    sid: String,
    res: JSONObject,
    snapshotObj: JSONObject?,
    progressObj: JSONObject?,
    refreshed: PocketModels.SessionItem?
): AgentPocketUiState = applySessionSnapshotMetadata(
    st = st,
    sid = sid,
    res = res,
    snapshotObj = snapshotObj,
    progressObj = progressObj,
    refreshed = refreshed,
    fallbackBase = PocketHttp.activeBase(store),
    onSaveRunProgress = { progressCache.saveRunProgressCache(sid, it) }
)

internal fun SessionHistoryState.rereadSessionCapabilities(sid: String, expectedConnGen: Long, expectedChatGen: Long) {
    val capToken = capabilityGuard.capture(expectedConnGen, expectedChatGen)
    if (state.value.activeSession?.id != sid ||
        !capabilityGuard.isCurrent(capToken, directory.currentConnectionGeneration(), chatGeneration.get())
    ) {
        return
    }
    scope.launch(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(sid, "UTF-8")
            val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages?limit=1", null)
            if (state.value.activeSession?.id != sid) return@launch
            if (!capabilityGuard.tryCommit(capToken, directory.currentConnectionGeneration(), chatGeneration.get())) return@launch
            val snapshotObj = res.optJSONObject("session")
            val progressObj = res.optJSONObject("progress")
            val refreshed = parseSnapshotSession(snapshotObj, sid, store)
            val hasTopStatus = !res.isNull("status") && res.optString("status", "").isNotBlank()
            val hasTopTurnId = !res.isNull("currentTurnId") && res.optString("currentTurnId", "").isNotBlank()
            val authoritativeQueued = if (res.optJSONArray("pendingOperations") != null) {
                val formalSigs = synchronized(controller) {
                    if (state.value.activeSession?.id == sid) {
                        activeMessages
                            .map { toMessageSig(it) }
                            .filter { !it.isLocalOptimistic && !it.id.startsWith("pending-") }
                    } else emptyList()
                }
                SessionStreamEventProcessor.reconcileQueuedFromStatusPayload(
                    payload = res,
                    localPending = store.pendingOperations(sid),
                    formalSigs = formalSigs
                )
            } else null
            hasSyncedCapabilitiesForCurrentChat = true
            if (refreshed != null || progressObj != null || hasTopStatus || hasTopTurnId || authoritativeQueued != null) {
                state.update { st ->
                    if (st.activeSession?.id == sid &&
                        capabilityGuard.isCurrent(capToken, directory.currentConnectionGeneration(), chatGeneration.get())
                    ) {
                        val updated = if (refreshed != null || progressObj != null || hasTopStatus || hasTopTurnId) {
                            applySessionSnapshotToState(st, sid, res, snapshotObj, progressObj, refreshed)
                        } else st
                        if (authoritativeQueued != null) {
                            updated.copy(queuedOperations = authoritativeQueued)
                        } else updated
                    } else st
                }
                if (authoritativeQueued != null) {
                    lastPendingReconcileAtMs.set(System.currentTimeMillis())
                }
                if (refreshed != null &&
                    SessionCapabilities.supportsModelSettings(refreshed.capabilities) &&
                    state.value.modelSettings == null &&
                    state.value.activeSession?.id == sid
                ) {
                    aux.fetchModelSettings(sid)
                }
            }
        } catch (_: Exception) {
        }
    }
}
