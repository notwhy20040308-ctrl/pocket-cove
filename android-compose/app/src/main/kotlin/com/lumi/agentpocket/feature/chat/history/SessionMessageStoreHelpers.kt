package com.lumi.agentpocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

internal data class ActiveMessagesPersistSnapshot(
    val sid: String,
    val messages: List<JSONObject>,
    val nextBefore: String?,
    val savedAtMs: Long,
    val gatewayScope: String,
    val eventSourceId: String
)

internal fun SessionHistoryState.snapshotActiveMessagesForPersist(sid: String?): ActiveMessagesPersistSnapshot? {
    if (sid.isNullOrBlank() || sid.startsWith("fixture:")) return null
    return synchronized(controller) {
        if (state.value.activeSession?.id != sid) return null
        if (activeMessages.isEmpty() && messageGatewayScope.isEmpty()) return null
        ActiveMessagesPersistSnapshot(
            sid = sid,
            messages = activeMessages.toList(),
            nextBefore = nextBeforeCursor,
            savedAtMs = System.currentTimeMillis(),
            gatewayScope = messageGatewayScope,
            eventSourceId = messageEventSourceId
        )
    }
}

internal fun SessionHistoryState.writeActiveMessagesSnapshot(snapshot: ActiveMessagesPersistSnapshot) {
    val arr = JSONArray()
    snapshot.messages.forEach { arr.put(it) }
    val payload = JSONObject().apply {
        put("messages", arr)
        put("nextBefore", snapshot.nextBefore ?: JSONObject.NULL)
        put("savedAtMs", snapshot.savedAtMs)
        put("gatewayScope", snapshot.gatewayScope)
        put("eventSourceId", snapshot.eventSourceId)
    }
    runCatching { store.saveSessionMessages(snapshot.sid, payload) }
}

internal fun SessionHistoryState.restoreCachedHistory(
    session: PocketModels.SessionItem,
    sessionIsActive: Boolean,
    isOnline: Boolean,
    isOpenStillCurrent: () -> Boolean
): Boolean {
    val scopeId = directory.connectionScopeId()
    val persistedSource = cursorManager.loadLastSource(scopeId, session.id)
    val persistedCursor = cursorManager.loadCursor(scopeId, persistedSource, session.id)
    val cachedMsgs = store.cachedSessionMessages(session.id)
    val pendingOps = store.pendingOperations(session.id)
    val cachedProgress = progressCache.loadCachedRunProgress(session.id)

    if (!isOpenStillCurrent()) return false

    val cachedList = mutableListOf<JSONObject>()
    val arr = cachedMsgs.optJSONArray("messages")
    var cachedLatestMsgMs = 0L
    if (arr != null) {
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { msg ->
                if (!sessionIsActive && msg.optString("status") == "streaming") {
                    msg.put("status", "final")
                }
                cachedList.add(msg)
                val ts = msg.optLong("timestampMs", PocketModels.parseIsoMs(msg.optString("createdAt", "")))
                if (ts > cachedLatestMsgMs) cachedLatestMsgMs = ts
            }
        }
    }
    val cachedSavedAtMs = cachedMsgs.optLong("savedAtMs", 0L)
    val storedScope = cachedMsgs.optString("gatewayScope")
    val scopeMatches = storedScope.isEmpty() || storedScope == scopeId
    val useCachedNow = scopeMatches && MessageReconcile.isCacheFreshForOpen(
        cachedCount = cachedList.size,
        cachedSavedAtMs = cachedSavedAtMs,
        cachedLatestMsgMs = cachedLatestMsgMs,
        sessionUpdatedMs = session.timestampMs,
        isOnline = isOnline
    )

    val visibleCache = when {
        useCachedNow -> cachedList
        scopeMatches && storedScope.startsWith("gw:") -> cachedList.filter(::isFormalHistoryRow)
        else -> emptyList()
    }
    var hydratedHasOlder = false
    var hydratedEmpty = true
    var hydratedQueued: List<QueuedOperationItem> = emptyList()
    val appliedCache = synchronized(controller) {
        if (!isOpenStillCurrent()) {
            false
        } else {
            activeCursorScope = scopeId
            activeEventSourceId = persistedSource
            latestEventId = persistedCursor
            if (visibleCache.isNotEmpty()) {
                if (activeMessages.isEmpty()) {
                    messageGatewayScope = storedScope
                    messageEventSourceId = cachedMsgs.optString("eventSourceId")
                    activeMessages.addAll(visibleCache)
                } else {
                    val inFlight = activeMessages.toList()
                    activeMessages.clear()
                    activeMessages.addAll(visibleCache)
                    inFlight.forEach { controller.upsertMessage(it, session.id) }
                }
                nextBeforeCursor = if (cachedMsgs.isNull("nextBefore")) null else cachedMsgs.optString("nextBefore", "")
                cachedHistoryTruncatedOnDisk = cachedMsgs.optBoolean("truncatedOnDisk", false)
            }
            val cachedSigs = activeMessages.map { toMessageSig(it) }
            hydratedQueued = buildHistoryQueuedList(
                localPending = pendingOps,
                serverPending = emptyList(),
                formalSigs = cachedSigs,
                hasAuthoritativeServerList = false
            )
            val pendingSigs = pendingOps.map { toMessageSig(it) }
            for ((index, op) in pendingOps.withIndex()) {
                val alreadyInCache = MessageReconcile.isPendingAlreadyCommitted(cachedSigs, pendingSigs[index], pendingSigs)
                val rawCreatedTs = op.optLong("timestampMs", 0L)
                val createdMs = if (rawCreatedTs > 0L) rawCreatedTs else PocketModels.parseIsoMs(op.optString("createdAt", ""))
                val inlineSend = SessionPendingReconciler.staysInline(op) && !alreadyInCache && (useCachedNow || !isOnline)
                val recentAcceptedInline = MessageReconcile.shouldOverlayRecentAcceptedInlineOnOpen(
                    opStatus = op.optString("status", ""),
                    opReceiptState = op.optString("receiptState", ""),
                    keepInStream = op.optBoolean("keepInStream", false),
                    opCreatedAtMs = createdMs,
                    hasDisplayedCache = useCachedNow,
                    alreadyInCache = alreadyInCache,
                    isOnline = isOnline
                )
                if (inlineSend || recentAcceptedInline || MessageReconcile.shouldOverlayPendingOnOpen(
                        opStatus = op.optString("status", ""),
                        opReceiptState = op.optString("receiptState", ""),
                        hasDisplayedCache = useCachedNow,
                        alreadyInCache = alreadyInCache,
                        isOnline = isOnline
                    )
                ) {
                    controller.upsertMessage(op, session.id)
                }
            }
            hydratedHasOlder = !nextBeforeCursor.isNullOrEmpty() || cachedMsgs.optBoolean("hasMore", false)
            hydratedEmpty = activeMessages.isEmpty()
            true
        }
    }
    if (!appliedCache || !isOpenStillCurrent()) return false

    val hydratedMapData = controller.buildMapData(session.id)
    val hydratedProgress = if (sessionIsActive) {
        when {
            cachedProgress != null && RunProgressModels.isSameTurn(cachedProgress, session.currentTurnId.orEmpty(), session.turnStartedAt) ->
                cachedProgress.copy(
                    status = session.status,
                    turnId = session.currentTurnId.orEmpty().ifBlank { cachedProgress.turnId },
                    turnStartedAt = session.turnStartedAt.ifBlank { cachedProgress.turnStartedAt },
                    headline = session.runHeadline.ifBlank { cachedProgress.headline }
                )
            session.runHeadline.isNotBlank() || session.turnStartedAt.isNotBlank() ->
                RunProgressModels.RunProgressSnapshot(
                    schemaVersion = 2,
                    platform = session.agent,
                    turnId = session.currentTurnId.orEmpty(),
                    status = session.status,
                    turnStartedAt = session.turnStartedAt,
                    headline = session.runHeadline
                )
            else -> cachedProgress?.copy(status = session.status)
        }
    } else null
    val hydratedCompletedProgress = if (!sessionIsActive && cachedProgress != null) {
        cachedProgress.copy(status = if (session.status == "error") "error" else "completed")
    } else null

    state.update { st ->
        if (!isOpenStillCurrent()) return@update st
        val nextProgress = hydratedProgress ?: st.runProgress
        val nextCompleted = hydratedCompletedProgress ?: st.lastCompletedRunProgress
        val cachedLongGoal = cachedProgress?.goal?.takeIf { it.isLongGoal }
        val nextSessionGoal = if (st.sessionGoal == null && !session.hasGoalField && cachedLongGoal != null) {
            cachedLongGoal
        } else {
            st.sessionGoal
        }
        val cachedPastGoals = cachedProgress?.pastGoals.orEmpty()
        val nextSessionPastGoals = if (st.sessionPastGoals.isEmpty() && !session.hasPastGoalsField && cachedPastGoals.isNotEmpty()) {
            cachedPastGoals
        } else {
            st.sessionPastGoals
        }
        val nextTools = nextProgress?.activities ?: st.liveTools
        val nextPlanSteps = nextProgress?.steps?.map { s -> WorkbenchModels.PlanStepItem(s.id, s.title, s.status) } ?: st.planSteps
        st.copy(
            mapData = hydratedMapData,
            queuedOperations = hydratedQueued,
            hasOlderMessages = hydratedHasOlder,
            loadingHistory = hydratedEmpty,
            loadingHistoryHint = if (hydratedEmpty) "正在载入最新对话…" else "",
            runProgress = nextProgress,
            lastCompletedRunProgress = nextCompleted,
            sessionGoal = nextSessionGoal,
            sessionPastGoals = nextSessionPastGoals,
            liveTools = nextTools,
            planSteps = nextPlanSteps
        )
    }
    return true
}

internal fun SessionHistoryState.loadOlderHistoryPage(): kotlinx.coroutines.Job? {
    val sid = state.value.activeSession?.id ?: return null
    val startCursor = HistoryWalk.normalizeCursor(nextBeforeCursor) ?: return null
    if (state.value.loadingHistory) return null
    val reqToken = snapshotGuard.capture(directory.currentConnectionGeneration(), chatGeneration.get())
    return scope.launch(Dispatchers.IO) {
        try {
            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    it.copy(
                        loadingHistory = true,
                        loadingHistoryHint = "正在加载更早正文…"
                    )
                } else it
            }
            val encoded = URLEncoder.encode(sid, "UTF-8")
            var olderPagesFetched = 0
            val walk = HistoryWalk.walkUntilVisible(
                startCursor = startCursor,
                preserveAnchor = latestEventId,
                isCancelled = { !isHistoryTokenCurrent(reqToken, sid) },
                stopWhen = { collected ->
                    // Pull up to 3 pages (150 raw rows) until at least 8 substantive turns arrive,
                    // eliminating the "load-more only yields 1-2 bubbles" frustration (P-2H6).
                    if (collected.isEmpty()) false
                    else olderPagesFetched >= 3 || HistoryWalk.countSubstantiveTurns(collected) >= 8
                },
                onStep = { pageNum ->
                    olderPagesFetched = pageNum
                    if (pageNum > 1 && isHistoryTokenCurrent(reqToken, sid)) {
                        state.update {
                            if (isHistoryTokenCurrent(reqToken, sid)) {
                                it.copy(loadingHistoryHint = "正在批量加载更早对话（第 ${pageNum} 页）…")
                            } else it
                        }
                    }
                },
                fetchPage = { cursor ->
                    val q = "?limit=50&before=${URLEncoder.encode(cursor ?: "", "UTF-8")}"
                    val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages$q", null)
                    val arr = res.optJSONArray("messages")
                    val items = mutableListOf<JSONObject>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
                    }
                    val nextBefore = if (res.isNull("nextBefore")) null else res.optString("nextBefore", "")
                    HistoryWalk.PageData(
                        messages = items,
                        nextBefore = nextBefore,
                        latestEventId = res.optString("latestEventId", "")
                    )
                }
            )
            if (!tryCommitHistoryToken(reqToken, sid)) return@launch

            var shouldResubscribeForRepair = false
            synchronized(controller) {
                val merged = HistoryWalk.mergeOlder(walk.messages, activeMessages) { it.optString("id", "") }
                activeMessages.clear()
                activeMessages.addAll(merged)
                nextBeforeCursor = walk.nextBefore
                val nextRepair = HistoryWalk.mergeRepairFromTokens(repairFromTokens, walk.olderPageEventIds)
                if (nextRepair != repairFromTokens) {
                    repairFromTokens = nextRepair
                    shouldResubscribeForRepair = nextRepair.isNotEmpty()
                }
            }

            controller.persistActiveMessagesCache(sid)

            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    it.copy(
                        mapData = controller.buildMapData(sid),
                        hasOlderMessages = !nextBeforeCursor.isNullOrEmpty(),
                        loadingHistory = false,
                        loadingHistoryHint = ""
                    )
                } else it
            }
            if (shouldResubscribeForRepair && isHistoryTokenCurrent(reqToken, sid)) {
                startStream(sid, reqToken.connectionGeneration, reqToken.chatGeneration, directory.connectionScopeId())
            }
            if (isHistoryTokenCurrent(reqToken, sid) && walk.messages.isEmpty() && nextBeforeCursor.isNullOrEmpty()) {
                showToast("已到最早一条正文记录")
            }
        } catch (e: Exception) {
            if (!isHistoryTokenCurrent(reqToken, sid)) return@launch
            state.update {
                if (isHistoryTokenCurrent(reqToken, sid)) {
                    it.copy(loadingHistory = false, loadingHistoryHint = "")
                } else it
            }
            showToast("加载失败：${e.message}")
        }
    }
}

internal val IDLE_TAIL_RECONCILE_DELAYS_MS = longArrayOf(80L, 320L, 800L, 1600L)

/**
 * ISS-320: Returns true if the current message list already has a finalized assistant reply
 * after the latest user message (or no user message exists), so completion notification won't
 * prematurely fire with stale text from an earlier turn.
 */
internal fun hasFinalAssistantReplyForLatestTurn(messages: List<JSONObject>): Boolean {
    val lastUserIdx = messages.indexOfLast { it.optString("role") == "user" }
    val slice = if (lastUserIdx >= 0) messages.subList(lastUserIdx + 1, messages.size) else messages
    return slice.any { m ->
        m.optString("role") == "assistant" &&
            m.optString("status") != "streaming" &&
            m.optString("text", "").isNotBlank() &&
            m.optJSONObject("meta")?.optString("phase").orEmpty() != "commentary"
    }
}

internal fun SessionHistoryState.scheduleIdleTailReconcile(
    sid: String,
    expectedConnGen: Long,
    expectedChatGen: Long,
    consumePendingCompletionNotify: () -> Pair<PocketModels.SessionItem, Boolean>? = { null }
) {
    if (sid.isBlank() || sid.startsWith("fixture:")) return
    idleTailReconcileJob?.cancel()
    idleTailReconcileJob = scope.launch(Dispatchers.IO) {
        val encoded = URLEncoder.encode(sid, "UTF-8")
        for (waitMs in IDLE_TAIL_RECONCILE_DELAYS_MS) {
            delay(waitMs)
            if (expectedConnGen != directory.currentConnectionGeneration() ||
                expectedChatGen != chatGeneration.get() ||
                state.value.activeSession?.id != sid
            ) {
                return@launch
            }
            if (state.value.chatStatus in setOf("running", "streaming", "waiting")) {
                return@launch
            }
            val res = runCatching {
                PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages?limit=6", null)
            }.getOrNull() ?: continue
            if (expectedConnGen != directory.currentConnectionGeneration() ||
                expectedChatGen != chatGeneration.get() ||
                state.value.activeSession?.id != sid
            ) {
                return@launch
            }
            val gatewayId = PocketHttp.cleanGatewayId(res.optString("gatewayId"))
            if (gatewayId.isNotEmpty() && synchronized(controller) { activeCursorScope != "gw:$gatewayId" }) {
                fetchSessionMapAndLatestInternal(sid, expectedConnGen, expectedChatGen)
                return@launch
            }
            val arr = res.optJSONArray("messages") ?: continue
            var changed = false
            var latestPreview = ""
            var hasFinalForTurn = false
            synchronized(controller) {
                if (state.value.activeSession?.id != sid) return@launch
                val existingById = activeMessages.associateBy { it.optString("id") }
                for (i in 0 until arr.length()) {
                    val incoming = arr.optJSONObject(i) ?: continue
                    val mid = incoming.optString("id")
                    if (mid.isBlank()) continue
                    val prev = existingById[mid]
                    val prevText = prev?.optString("text").orEmpty()
                    val nextText = incoming.optString("text").orEmpty()
                    val prevStatus = prev?.optString("status").orEmpty()
                    val nextStatus = incoming.optString("status").orEmpty()
                    val prevMeta = prev?.optJSONObject("meta")?.toString().orEmpty()
                    val nextMeta = incoming.optJSONObject("meta")?.toString().orEmpty()
                    val prevRich = prev?.optJSONArray("richRefs")?.toString().orEmpty()
                    val nextRich = incoming.optJSONArray("richRefs")?.toString().orEmpty()
                    if (prev == null || nextText.length > prevText.length || nextText != prevText || prevMeta != nextMeta || prevRich != nextRich || (prevStatus == "streaming" && nextStatus != "streaming")) {
                        controller.upsertMessage(incoming, sid)
                        changed = true
                    }
                }
                val serverCursor = res.optString("latestEventId", "").trim()
                if (serverCursor.isNotEmpty() && serverCursor != latestEventId) {
                    latestEventId = serverCursor
                    cursorManager.saveCursor(activeCursorScope, activeEventSourceId, sid, serverCursor)
                }
                hasFinalForTurn = hasFinalAssistantReplyForLatestTurn(activeMessages)
                latestPreview = activeMessages.lastOrNull { it.optString("role") == "assistant" }
                    ?.optString("text", "")?.trim().orEmpty()
            }
            if (changed) {
                controller.persistActiveMessagesCache(sid)
                controller.refreshDirectoryAfterChatUpdate()
                state.update { st ->
                    if (st.activeSession?.id == sid &&
                        expectedConnGen == directory.currentConnectionGeneration() &&
                        expectedChatGen == chatGeneration.get()
                    ) {
                        st.copy(mapData = controller.buildMapData(sid))
                    } else st
                }
                if (hasFinalForTurn) {
                    consumePendingCompletionNotify()?.let { (sess, asError) ->
                        TaskNotifications.notifySessionFinishedInBackground(
                            appContext, store, sess, latestPreview.take(120), asError
                        )
                    }
                    return@launch
                }
            }
        }
        // Fallback: if turn completed with no new text reply after all probes, still emit notice once.
        consumePendingCompletionNotify()?.let { (sess, asError) ->
            val preview = synchronized(controller) {
                activeMessages.lastOrNull { it.optString("role") == "assistant" }
                    ?.optString("text", "")?.trim().orEmpty()
            }
            TaskNotifications.notifySessionFinishedInBackground(
                appContext, store, sess, preview.take(120), asError
            )
        }
    }
}

internal fun toMessageSig(msg: JSONObject): MessageReconcile.MessageSig {
    val id = msg.optString("id", "")
    val opId = msg.optString("operationId", msg.optString("clientOpId", ""))
    val role = msg.optString("role", "assistant")
    val text = PocketModels.cleanMessageText(msg.optString("text", ""))
    val status = msg.optString("status", "")
    val receipt = msg.optString("receiptState", "")
    val attIds = mutableListOf<String>()
    val arr = msg.optJSONArray("attachments")
    if (arr != null) {
        for (i in 0 until arr.length()) {
            val aid = arr.optJSONObject(i)?.optString("id", "").orEmpty()
            if (aid.isNotEmpty()) attIds.add(aid)
        }
    }
    return MessageReconcile.MessageSig(
        id = id,
        operationId = opId,
        role = role,
        text = text,
        attachmentIds = attIds,
        isLocalOptimistic = MessageReconcile.isLocalOptimistic(id, opId, status, receipt),
        timestampMs = msg.optLong("timestampMs").takeIf { it > 0L } ?: PocketModels.parseIsoMs(msg.optString("createdAt")),
        precedingMessageId = msg.optString("precedingMessageId"),
        reference = MessageReconcile.receiptReference(if (msg.isNull("reference")) "" else msg.optString("reference"), text),
        textTruncated = msg.optBoolean("textTruncated", false)
    )
}

internal fun SessionHistoryState.upsertMessageLocked(msg: JSONObject, sessionId: String?) {
    val activeSid = state.value.activeSession?.id
    val targetSid = sessionId ?: activeSid
    val incomingSig = toMessageSig(msg)
    if (targetSid.isNullOrBlank() || activeSid != targetSid) {
        // Never contaminate another session's activeMessages; still persist sid's receipt ledger.
        if (!targetSid.isNullOrBlank() && incomingSig.operationId.isNotEmpty()) {
            val opState = if (!incomingSig.isLocalOptimistic) {
                "completed"
            } else {
                msg.optString("receiptState", msg.optString("status", "sending")).ifBlank { "sending" }
            }
            runCatching { store.upsertOperation(incomingSig.operationId, targetSid, opState, msg) }
            if (!incomingSig.isLocalOptimistic) {
                onObservedSubmission(targetSid, incomingSig.operationId)
            }
        }
        return
    }
    val existingSigs = activeMessages.map { toMessageSig(it) }
    val replaceIdx = MessageReconcile.findReplacementIndex(existingSigs, incomingSig)
    if (replaceIdx >= 0) {
        val prev = activeMessages[replaceIdx]
        activeMessages[replaceIdx] = msg
        if (!incomingSig.isLocalOptimistic) {
            val prevOpId = prev.optString("operationId", "")
            if (prevOpId.isNotEmpty()) {
                store.upsertOperation(prevOpId, targetSid, "completed", msg)
                onObservedSubmission(targetSid, prevOpId)
            }
        }
        return
    }
    activeMessages.add(msg)
}
