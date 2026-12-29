package com.lumi.agentpocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.Locale

internal class SessionStreamEventProcessor(
    private val history: SessionHistoryState,
    private val sid: String,
    private val expectedConnGen: Long,
    private val expectedChatGen: Long,
    private val accountGeneration: Int,
    private val streamScopeId: () -> String,
    private val isStreamCurrent: () -> Boolean
) {
    private var lastAssistantContextSyncAtMs = 0L
    private val deferredCompletionNotify = java.util.concurrent.atomic.AtomicReference<Pair<PocketModels.SessionItem, Boolean>?>(null)

    // Each stream update or new read supersedes an older in-flight status request.
    private val taskReadVersion = AtomicLong()

    // Frame-coalesce rapid SSE "delta" publications (~16ms) while preserving immediate token buffering
    // and deterministic ordering before barrier events (message/correction/status/progress/reset/error).
    private val deltaCoalesceLock = Any()
    private var deltaDirty = false
    private var deltaRequiresFullRebuild = false
    private var deltaPureTailMessageId: String? = null
    private var deltaFlushJob: Job? = null
    private var deltaBarrierEpoch = 0L

    internal fun flushPendingDelta(advanceBarrier: Boolean = false) {
        val shouldFlush: Boolean
        val pureTailId: String?
        val jobToCancel: Job?
        val capturedEpoch: Long
        synchronized(deltaCoalesceLock) {
            shouldFlush = deltaDirty
            pureTailId = if (deltaRequiresFullRebuild) null else deltaPureTailMessageId
            deltaDirty = false
            deltaRequiresFullRebuild = false
            deltaPureTailMessageId = null
            jobToCancel = deltaFlushJob
            deltaFlushJob = null
            if (advanceBarrier) {
                deltaBarrierEpoch++
            }
            capturedEpoch = deltaBarrierEpoch
        }
        jobToCancel?.cancel()
        if (shouldFlush) {
            publishDeltaMapSnapshot(expectedEpoch = capturedEpoch, pureTailMessageId = pureTailId)
        }
    }

    private fun flushCoalescedDeltaFromTimer(scheduledEpoch: Long) {
        val pureTailId: String?
        val shouldFlush = synchronized(deltaCoalesceLock) {
            if (!deltaDirty || deltaBarrierEpoch != scheduledEpoch) {
                deltaFlushJob = null
                return
            }
            pureTailId = if (deltaRequiresFullRebuild) null else deltaPureTailMessageId
            deltaDirty = false
            deltaRequiresFullRebuild = false
            deltaPureTailMessageId = null
            deltaFlushJob = null
            true
        }
        if (shouldFlush) {
            publishDeltaMapSnapshot(expectedEpoch = scheduledEpoch, pureTailMessageId = pureTailId)
        }
    }

    private fun buildDeltaMapSnapshotIfCurrent(
        current: AgentPocketUiState,
        expectedEpoch: Long,
        pureTailMessageId: String?,
    ): PocketModels.ConversationMapData? {
        if (!isStreamCurrent()) return null
        val epochCurrent = synchronized(deltaCoalesceLock) { deltaBarrierEpoch == expectedEpoch }
        if (!epochCurrent) return null
        return with(history) {
            if (pureTailMessageId != null) {
                synchronized(controller) {
                    if (current.activeSession?.id == sid) {
                        tryBuildIncrementalTailMapData(
                            prevMap = current.mapData,
                            sid = sid,
                            tailMessage = activeMessages.lastOrNull(),
                            expectedMessageId = pureTailMessageId
                        )
                    } else null
                } ?: controller.buildMapData(sid)
            } else {
                controller.buildMapData(sid)
            }
        }
    }

    private fun publishDeltaMapSnapshot(expectedEpoch: Long, pureTailMessageId: String? = null) {
        with(history) {
            val publisher = state as? PocketUiStatePublisher
            if (publisher != null) {
                publisher.publishStreamMapDelta { current ->
                    buildDeltaMapSnapshotIfCurrent(current, expectedEpoch, pureTailMessageId)
                }
            } else {
                state.update { current ->
                    val nextMapData = buildDeltaMapSnapshotIfCurrent(current, expectedEpoch, pureTailMessageId)
                        ?: return@update current
                    current.copy(
                        mapData = nextMapData,
                        chatStatus = "streaming"
                    )
                }
            }
        }
    }

    fun refreshScheduledTasks() {
        val version = taskReadVersion.incrementAndGet()
        markScheduledTasksStale()
        history.scope.launch(Dispatchers.IO) {
            if (!isStreamCurrent()) return@launch
            val encoded = URLEncoder.encode(sid, "UTF-8")
            val response = try {
                PocketHttp.request(history.appContext, history.store, "GET",
                    "/api/agents/sessions/$encoded/status?include=scheduledTasks", null)
            } catch (_: Exception) {
                return@launch
            }
            val incomingCanClearGoal: Boolean? = when {
                response.has("canClearGoal") && !response.isNull("canClearGoal") -> response.optBoolean("canClearGoal", false)
                response.optJSONObject("session")?.let { it.has("canClearGoal") && !it.isNull("canClearGoal") } == true ->
                    response.optJSONObject("session")?.optBoolean("canClearGoal", false)
                else -> null
            }
            applyScheduledTasks(version, response.optJSONObject("scheduledTasks"), incomingCanClearGoal)
        }
    }

    fun markScheduledTasksStale() {
        flushPendingDelta(advanceBarrier = true)
        history.state.update {
            if (isStreamCurrent() && it.activeSession?.id == sid) it.copy(scheduledTasks = it.scheduledTasks?.asStale()) else it
        }
    }

    private fun applyScheduledTasks(version: Long, payload: JSONObject?, canClearGoal: Boolean? = null) {
        history.state.update {
            if (isStreamCurrent() && taskReadVersion.get() == version && it.activeSession?.id == sid) {
                it.copy(
                    scheduledTasks = SessionScheduledTasks.read(sid, payload, it.scheduledTasks),
                    sessionCanClearGoal = canClearGoal ?: it.sessionCanClearGoal
                )
            } else it
        }
    }

    fun process(eventType: String, payload: JSONObject) {
        with(history) {
            when (eventType) {
                "message" -> {
                    flushPendingDelta(advanceBarrier = true)
                    applyStreamMessage(payload)
                }
                "messageCorrection" -> {
                    flushPendingDelta(advanceBarrier = true)
                    val updated = applyMessageCorrection(payload, sid)
                    if (updated) {
                        controller.persistActiveMessagesCache(sid)
                        state.update {
                            if (!isStreamCurrent()) return@update it
                            it.copy(mapData = controller.buildMapData(sid))
                        }
                    }
                }
                "delta" -> {
                    val applyResult = applyDelta(payload, sid)
                    if (applyResult === DeltaApplyResult.Ignored) return
                    val isFirstStreamingFrame = state.value.chatStatus != "streaming"
                    if (isFirstStreamingFrame) {
                        val capturedEpoch: Long
                        val pureTailId: String?
                        val jobToCancel: Job?
                        synchronized(deltaCoalesceLock) {
                            recordDeltaApplyLocked(applyResult)
                            pureTailId = if (deltaRequiresFullRebuild) null else deltaPureTailMessageId
                            deltaDirty = false
                            deltaRequiresFullRebuild = false
                            deltaPureTailMessageId = null
                            jobToCancel = deltaFlushJob
                            deltaFlushJob = null
                            capturedEpoch = deltaBarrierEpoch
                        }
                        jobToCancel?.cancel()
                        publishDeltaMapSnapshot(expectedEpoch = capturedEpoch, pureTailMessageId = pureTailId)
                    } else {
                        synchronized(deltaCoalesceLock) {
                            deltaDirty = true
                            recordDeltaApplyLocked(applyResult)
                            if (deltaFlushJob?.isActive != true) {
                                val scheduledEpoch = deltaBarrierEpoch
                                deltaFlushJob = scope.launch(Dispatchers.Default) {
                                    delay(DELTA_COALESCE_WINDOW_MS)
                                    flushCoalescedDeltaFromTimer(scheduledEpoch)
                                }
                            }
                        }
                    }
                }
                "scheduledTasks" -> applyScheduledTasks(taskReadVersion.incrementAndGet(), payload)
                "browserViewport" -> state.update {
                    if (isStreamCurrent() && it.activeSession?.id == sid && payload.optString("sessionId") == sid)
                        it.copy(browserViewport = BrowserViewport.read(sid, payload)) else it
                }
                "slashCatalogChanged" -> state.update {
                    if (isStreamCurrent() && it.activeSession?.id == sid)
                        it.copy(slashHint = SlashCatalogHint.readScope(sid, payload) ?: it.slashHint) else it
                }
                "status" -> {
                    flushPendingDelta(advanceBarrier = true)
                    applyStreamStatus(payload)
                }
                "activity" -> {
                    if (payload.optString("sessionId", sid) != sid) return
                    val items = payload.optJSONArray("items") ?: return
                    state.update { current ->
                        if (!isStreamCurrent()) return@update current
                        val tools = current.liveTools.associateBy { it.id }.toMutableMap()
                        for (i in 0 until items.length()) {
                            val item = items.optJSONObject(i) ?: continue
                            val toolId = item.optString("id")
                            if (toolId.isBlank()) continue
                            val previous = tools[toolId]
                            val child = item.optBoolean("isSubagent", previous?.isSubagent ?: false)
                            val dur = if (item.has("durationMs") && !item.isNull("durationMs")) item.optLong("durationMs") else tools[toolId]?.durationMs
                            val ordinal = if (item.has("activityOrdinal") && !item.isNull("activityOrdinal")) {
                                item.optInt("activityOrdinal").takeIf { it > 0 } ?: previous?.activityOrdinal
                            } else previous?.activityOrdinal
                            tools[toolId] = LiveToolActivity(
                                id = toolId,
                                name = item.optString("title").ifBlank { tools[toolId]?.name ?: item.optString("name", "工具") },
                                state = RunProgressModels.activityStateAfterReplay(previous?.state, item.optString("state")),
                                summary = item.optString("summary", tools[toolId]?.summary ?: ""),
                                detailSummary = item.optString("detailSummary", previous?.detailSummary.orEmpty()),
                                toolKind = item.optString("toolKind", previous?.toolKind.orEmpty()),
                                target = item.optString("target", previous?.target.orEmpty()),
                                exitCode = if (item.isNull("exitCode")) previous?.exitCode else item.optInt("exitCode"),
                                isSubagent = child,
                                subagentRole = if (!child) null else if (item.has("subagentRole")) RunProgressModels.shortRole(item.optString("subagentRole")) else previous?.subagentRole,
                                detailAvailable = item.optBoolean("detailAvailable", previous?.detailAvailable ?: false),
                                subagentLink = SubagentLink.fromActivity(item, previous?.subagentLink),
                                durationMs = dur,
                                activityOrdinal = ordinal
                            )
                        }
                        val mergedTools = tools.values.toList()
                        val platform = current.activeSession?.agent.orEmpty()
                        val updatedProgress = RunProgressModels.mergeLegacyActivities(current.runProgress, platform, mergedTools).copy(sessionId = sid)
                        progressCache.saveRunProgressCache(sid, updatedProgress)
                        current.copy(
                            liveTools = updatedProgress.activities,
                            runProgress = updatedProgress
                        )
                    }
                }
                "plan" -> {
                    val arr = payload.optJSONArray("steps") ?: payload.optJSONArray("items") ?: return
                    val steps = mutableListOf<WorkbenchModels.PlanStepItem>()
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        steps.add(
                            WorkbenchModels.PlanStepItem(
                                id = s.optString("id", "step-$i"),
                                title = s.optString("title", s.optString("step", "步骤 ${i + 1}")),
                                state = s.optString("state", s.optString("status", "pending"))
                            )
                        )
                    }
                    state.update { current ->
                        if (!isStreamCurrent()) return@update current
                        val platform = current.activeSession?.agent.orEmpty()
                        val updatedProgress = RunProgressModels.mergeLegacyPlan(current.runProgress, platform, steps)
                        progressCache.saveRunProgressCache(sid, updatedProgress)
                        current.copy(
                            planSteps = steps,
                            runProgress = updatedProgress
                        )
                    }
                }
                "progress" -> {
                    if (payload.has("sessionId") && payload.optString("sessionId", sid) != sid) return
                    flushPendingDelta(advanceBarrier = true)
                    var shouldReconcileQueued = false
                    state.update { current ->
                        if (!isStreamCurrent()) return@update current
                        val outcome = applyProgressEventState(
                            current = current,
                            sid = sid,
                            payload = payload,
                            onSaveRunProgress = { progressCache.saveRunProgressCache(sid, it) }
                        )
                        if (outcome.shouldReconcileQueued) shouldReconcileQueued = true
                        outcome.state
                    }
                    if (shouldReconcileQueued && isStreamCurrent()) {
                        scheduleDebouncedPendingReconcile(sid, expectedConnGen, expectedChatGen)
                    }
                }
                "session" -> {
                    if (payload.has("id") && payload.optString("id", sid) != sid) return
                    if (payload.has("sessionId") && payload.optString("sessionId", sid) != sid) return
                    state.update { current ->
                        if (!isStreamCurrent()) return@update current
                        applySessionEventState(current, sid, payload)
                    }
                }
                "context", "tokenUsage" -> {
                    val parsed = WorkbenchModels.parseSessionContext(payload)
                    state.update {
                        if (!isStreamCurrent()) return@update it
                        val nextCtx = selectFreshestSessionContext(it.sessionContext, parsed) ?: parsed
                        val nextTelemetry = it.sessionTelemetry
                            ?.takeIf { t -> t.sessionId == sid }
                            ?.let { t ->
                                val freshest = selectFreshestSessionContext(t.overview, nextCtx) ?: nextCtx
                                if (freshest !== t.overview) t.copy(overview = freshest, alerts = freshest.alerts) else t
                            }
                            ?: it.sessionTelemetry
                        it.copy(sessionContext = nextCtx, sessionTelemetry = nextTelemetry)
                    }
                }
                "account", "rateLimits" -> {
                    val parsed = WorkbenchModels.parseAccountQuota(payload)
                    state.update { st ->
                        if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return@update st
                        directory.applyLiveAccountQuota(st, sid, parsed)
                    }
                    if (isStreamCurrent() && accountGeneration == directory.accountConnectionGeneration) {
                        directory.persistIncomingAccountQuotaAsync(parsed)
                    }
                }
                "appUpdate" -> updates.applyIncomingReleaseJson(payload, manual = false, fromSse = true)
                "v3Catalog" -> V3CatalogRuntime.applyIncomingCatalogJson(payload)
                "telemetry" -> {
                    val cps = payload.optDouble("charsPerSec", 0.0)
                    val ttfb = payload.optLong("ttfbMs", 0L)
                    val lbl = if (cps > 0.5) String.format(Locale.US, "%.0f字/s", cps)
                    else if (ttfb > 0) "TTFB ${ttfb}ms" else "⚡"
                    state.update {
                        if (!isStreamCurrent()) return@update it
                        it.copy(lastTelemetry = payload, telemetryLabel = lbl)
                    }
                }
            }
        }
    }

    private fun SessionHistoryState.applyStreamMessage(payload: JSONObject) {
        val incomingSig = toMessageSig(payload)
        val isFormalUser = !incomingSig.isLocalOptimistic && payload.optString("role") == "user"
        val newInput = payload.optString("role") == "user" &&
            synchronized(controller) {
                state.value.activeSession?.id == sid &&
                    activeMessages.none { it.optString("id") == payload.optString("id") }
            }
        controller.upsertMessage(payload, sid)
        var hasRemainingLocalPendingUser = false
        var formalSigs: List<MessageReconcile.MessageSig> = emptyList()
        if (isFormalUser) {
            synchronized(controller) {
                if (state.value.activeSession?.id == sid) {
                    hasRemainingLocalPendingUser = activeMessages.any { m ->
                        val mid = m.optString("id", "")
                        val mRole = m.optString("role", "")
                        mRole == "user" && (mid.startsWith("local-") || mid.startsWith("pending-"))
                    }
                    formalSigs = activeMessages
                        .map { toMessageSig(it) }
                        .filter { !it.isLocalOptimistic && !it.id.startsWith("pending-") }
                }
            }
        }
        controller.persistActiveMessagesCache(sid)
        if (newInput) progressCache.clearRunProgressCache(sid)
        val prunedOpIds = mutableListOf<String>()
        state.update {
            if (!isStreamCurrent()) return@update it
            prunedOpIds.clear()
            val nextQueued = if (isFormalUser && it.queuedOperations.isNotEmpty()) {
                val after = QueuedOperationsLogic.pruneCommittedByFormalMessage(
                    existing = it.queuedOperations,
                    formalSig = incomingSig,
                    allFormalSigs = formalSigs,
                    allowFifoEchoFallback = newInput
                )
                val remainingIds = after.map { q -> q.operationId }.toSet()
                it.queuedOperations.forEach { q ->
                    if (q.operationId !in remainingIds) prunedOpIds.add(q.operationId)
                }
                after
            } else it.queuedOperations
            applyMessageEventState(
                current = it,
                mapData = controller.buildMapData(sid),
                nextQueued = nextQueued,
                newInput = newInput
            )
        }
        if (prunedOpIds.isNotEmpty()) {
            val localOpsById = store.pendingOperations(sid).associateBy { it.optString("operationId", "").trim() }
            prunedOpIds.distinct().forEach { prunedId ->
                val existingOp = localOpsById[prunedId] ?: JSONObject().put("operationId", prunedId)
                runCatching { store.upsertOperation(prunedId, sid, "completed", existingOp) }
                onObservedSubmission(sid, prunedId)
            }
        }
        if (hasRemainingLocalPendingUser || (isFormalUser && state.value.queuedOperations.isNotEmpty())) {
            reconcilePendingOpsWithServerAuthoritative(sid, expectedConnGen, expectedChatGen)
        }
        val isFormalAssistant = !incomingSig.isLocalOptimistic &&
            payload.optString("role") == "assistant" &&
            payload.optString("status") != "streaming"
        if (isFormalAssistant && isStreamCurrent()) {
            val isCommentary = payload.optJSONObject("meta")?.optString("phase").orEmpty() == "commentary"
            val curStatus = state.value.chatStatus.lowercase()
            if (!isCommentary && curStatus !in setOf("running", "streaming", "waiting", "unknown")) {
                idleTailReconcileJob?.cancel()
                idleTailReconcileJob = null
                deferredCompletionNotify.getAndSet(null)?.let { (sess, asError) ->
                    val freshPreview = payload.optString("text", "").trim()
                    TaskNotifications.notifySessionFinishedInBackground(
                        appContext, store, sess, freshPreview.take(120), asError
                    )
                }
            }
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastAssistantContextSyncAtMs >= 2_500L) {
                lastAssistantContextSyncAtMs = nowMs
                state.value.activeSession?.takeIf { it.id == sid }?.let { activeSess ->
                    directory.fetchCandidateStatusIfCapable(activeSess)
                }
            }
        }
    }

    private fun SessionHistoryState.applyStreamStatus(payload: JSONObject) {
        val nextTurnId = if (payload.has("currentTurnId")) {
            if (payload.isNull("currentTurnId")) "" else payload.optString("currentTurnId")
        } else {
            if (payload.isNull("turnId")) null else payload.optString("turnId", "").ifBlank { null }
        }
        val incomingSendModes = WorkbenchModels.parseSendModes(payload.optJSONObject("sendModes"))
        val incomingPendingArr = payload.optJSONArray("pendingOperations")
        val authoritativeQueuedFromStatus: List<QueuedOperationItem>? = if (incomingPendingArr != null) {
            val formalSigs = synchronized(controller) {
                if (state.value.activeSession?.id == sid) {
                    activeMessages
                        .map { toMessageSig(it) }
                        .filter { !it.isLocalOptimistic && !it.id.startsWith("pending-") }
                } else emptyList()
            }
            val localPendingOps = store.pendingOperations(sid)
            reconcileQueuedFromStatusPayload(payload, localPendingOps, formalSigs)
        } else null
        val incomingCapabilities: LinkedHashSet<String>? = if (payload.has("capabilities") && !payload.isNull("capabilities")) {
            payload.optJSONArray("capabilities")?.let { arr ->
                LinkedHashSet<String>().apply {
                    for (i in 0 until arr.length()) {
                        val cap = arr.optString(i, "").trim()
                        if (cap.isNotEmpty()) add(cap)
                    }
                }
            }
        } else null
        val incomingExtensions = payload.optJSONObject("extensions")
        val incomingBackgroundActive: Boolean? = when {
            incomingExtensions != null && incomingExtensions.has("backgroundActive") && !incomingExtensions.isNull("backgroundActive") ->
                incomingExtensions.optBoolean("backgroundActive")
            payload.has("backgroundActive") && !payload.isNull("backgroundActive") ->
                payload.optBoolean("backgroundActive")
            else -> null
        }
        val incomingBackgroundTaskCount: Int? = when {
            incomingExtensions != null && incomingExtensions.has("backgroundTaskCount") && !incomingExtensions.isNull("backgroundTaskCount") ->
                incomingExtensions.optInt("backgroundTaskCount").coerceAtLeast(0)
            payload.has("backgroundTaskCount") && !payload.isNull("backgroundTaskCount") ->
                payload.optInt("backgroundTaskCount").coerceAtLeast(0)
            incomingBackgroundActive == false -> 0
            else -> null
        }
        val incomingActiveSubagents: Int? = when {
            incomingExtensions != null && incomingExtensions.has("activeSubagentCount") && !incomingExtensions.isNull("activeSubagentCount") ->
                incomingExtensions.optInt("activeSubagentCount").coerceAtLeast(0)
            payload.has("activeSubagentCount") && !payload.isNull("activeSubagentCount") ->
                payload.optInt("activeSubagentCount").coerceAtLeast(0)
            else -> null
        }
        val incomingTotalSubagents: Int? = when {
            incomingExtensions != null && incomingExtensions.has("subagentCount") && !incomingExtensions.isNull("subagentCount") ->
                incomingExtensions.optInt("subagentCount").coerceAtLeast(0)
            payload.has("subagentCount") && !payload.isNull("subagentCount") ->
                payload.optInt("subagentCount").coerceAtLeast(0)
            else -> null
        }
        var becameInactive = false
        var transitionedFromActive = false
        var becameActive = false
        var turnChanged = false
        var finishedAsError = false
        val retiredByStatusOpIds = mutableListOf<String>()
        state.update {
            if (!isStreamCurrent()) return@update it
            retiredByStatusOpIds.clear()
            val outcome = applyStatusEventState(
                current = it,
                sid = sid,
                payload = payload,
                nextTurnId = nextTurnId,
                incomingSendModes = incomingSendModes,
                authoritativeQueuedFromStatus = authoritativeQueuedFromStatus,
                incomingCapabilities = incomingCapabilities,
                incomingBackgroundActive = incomingBackgroundActive,
                incomingBackgroundTaskCount = incomingBackgroundTaskCount,
                incomingActiveSubagents = incomingActiveSubagents,
                incomingTotalSubagents = incomingTotalSubagents,
                loadCachedRunProgress = { progressCache.loadCachedRunProgress(sid) },
                onSaveRunProgress = { progressCache.saveRunProgressCache(sid, it) }
            )
            becameInactive = outcome.becameInactive
            transitionedFromActive = outcome.transitionedFromActive
            becameActive = outcome.becameActive
            turnChanged = outcome.turnChanged
            finishedAsError = outcome.finishedAsError
            retiredByStatusOpIds.addAll(outcome.retiredOpIds)
            outcome.state
        }
        if (authoritativeQueuedFromStatus != null) {
            lastPendingReconcileAtMs.set(System.currentTimeMillis())
            if (retiredByStatusOpIds.isNotEmpty()) {
                val localOpsById = store.pendingOperations(sid).associateBy { it.optString("operationId", "").trim() }
                retiredByStatusOpIds.distinct().forEach { retiredId ->
                    val existingOp = localOpsById[retiredId] ?: JSONObject().put("operationId", retiredId)
                    runCatching { store.upsertOperation(retiredId, sid, "completed", existingOp) }
                    onObservedSubmission(sid, retiredId)
                }
            }
        }
        if (becameActive) {
            deferredCompletionNotify.set(null)
        }
        if (becameInactive && isStreamCurrent()) {
            var finalizedTail = false
            synchronized(controller) {
                if (state.value.activeSession?.id == sid) {
                    for (m in activeMessages) {
                        if (m.optString("status") == "streaming") {
                            m.put("status", "final")
                            finalizedTail = true
                        }
                    }
                }
            }
            if (finalizedTail) {
                state.update {
                    if (isStreamCurrent()) it.copy(mapData = controller.buildMapData(sid)) else it
                }
            }
            controller.persistActiveMessagesCache(sid)
            if (transitionedFromActive) {
                if (authoritativeQueuedFromStatus == null && state.value.queuedOperations.isNotEmpty()) {
                    pendingReconcileJob?.cancel()
                    pendingReconcileJob = null
                    reconcilePendingOpsWithServerAuthoritative(sid, expectedConnGen, expectedChatGen)
                }
                val activeSess = state.value.activeSession
                val (hasFinalForTurn, latestPreview) = synchronized(controller) {
                    val hasFinal = hasFinalAssistantReplyForLatestTurn(activeMessages)
                    val preview = activeMessages.lastOrNull { it.optString("role") == "assistant" }
                        ?.optString("text", "")?.trim().orEmpty()
                    hasFinal to preview
                }
                val deferNotify = if (activeSess != null && !hasFinalForTurn) activeSess to finishedAsError else null
                deferredCompletionNotify.set(deferNotify)
                scheduleIdleTailReconcile(
                    sid = sid,
                    expectedConnGen = expectedConnGen,
                    expectedChatGen = expectedChatGen,
                    consumePendingCompletionNotify = { deferredCompletionNotify.getAndSet(null) }
                )
                controller.refreshDirectoryAfterChatUpdate()
                activeSess?.let { sess ->
                    directory.fetchCandidateStatusIfCapable(sess)
                    if (deferNotify == null) {
                        TaskNotifications.notifySessionFinishedInBackground(
                            appContext, store, sess, latestPreview.take(120), finishedAsError
                        )
                    }
                }
            }
        } else if (authoritativeQueuedFromStatus == null &&
            isStreamCurrent() &&
            state.value.queuedOperations.isNotEmpty() &&
            (becameActive || turnChanged)
        ) {
            scheduleDebouncedPendingReconcile(sid, expectedConnGen, expectedChatGen)
        }
    }

    fun reset(newLatestId: String, serverSourceId: String): Boolean = with(history) {
        if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return@with true
        flushPendingDelta(advanceBarrier = true)
        val currentActiveSource = synchronized(controller) { activeEventSourceId }
        val decision = cursorManager.onHttp410(
            scopeId = streamScopeId(),
            sessionId = sid,
            activeSourceId = currentActiveSource,
            serverSourceId = serverSourceId,
            nowMs = System.currentTimeMillis()
        )
        synchronized(controller) {
            latestEventId = newLatestId
            activeEventSourceId = decision.effectiveSourceId
        }
        val statusLine = appContext.localizedString(
            if (decision.shouldRefreshSnapshot) R.string.chat_stream_cursor_reset_syncing
            else R.string.chat_stream_pull_to_sync
        )
        val noticeKind = if (decision.shouldRefreshSnapshot) {
            StreamCursorNoticeKind.CURSOR_RESET
        } else {
            StreamCursorNoticeKind.MANUAL_REFRESH_REQUIRED
        }
        state.update {
            if (!isStreamCurrent()) return@update it
            it.copy(
                chatStatusExtra = statusLine,
                streamCursorStatus = statusLine,
                streamCursorNotice = noticeKind
            )
        }
        if (decision.shouldRefreshSnapshot) {
            fetchSessionMapAndLatestInternal(sid, expectedConnGen, expectedChatGen)
        }
        true
    }

    private fun recordDeltaApplyLocked(result: DeltaApplyResult) {
        when (result) {
            DeltaApplyResult.Ignored -> Unit
            DeltaApplyResult.FullRebuild -> {
                deltaRequiresFullRebuild = true
                deltaPureTailMessageId = null
            }
            is DeltaApplyResult.PureTailAppend -> {
                if (!deltaRequiresFullRebuild) {
                    val existing = deltaPureTailMessageId
                    if (existing == null || existing == result.messageId) {
                        deltaPureTailMessageId = result.messageId
                    } else {
                        deltaRequiresFullRebuild = true
                        deltaPureTailMessageId = null
                    }
                }
            }
        }
    }

    companion object {
        private const val DELTA_COALESCE_WINDOW_MS = 16L
        private val SHORT_LABEL_HEADING_PREFIX = Regex("^#+\\s*")
        private val SHORT_LABEL_WHITESPACE = Regex("\\s+")

        /**
         * O(1) incremental tail-row update for pure text-append streaming deltas:
         * reuses all preceding N-1 [PocketModels.TurnNode] instances and only rebuilds the single
         * active tail node when structure, role, status, metadata, attachments, and refs are unchanged.
         * Returns `null` on any structural change so the caller falls back to full `buildMapData`.
         */
        internal fun tryBuildIncrementalTailMapData(
            prevMap: PocketModels.ConversationMapData?,
            sid: String,
            tailMessage: JSONObject?,
            expectedMessageId: String,
        ): PocketModels.ConversationMapData? {
            if (prevMap == null || tailMessage == null || expectedMessageId.isEmpty()) return null
            if (prevMap.sessionId != sid || prevMap.turns.isEmpty()) return null
            val lastIdx = prevMap.turns.size - 1
            val prevTail = prevMap.turns[lastIdx]
            if (prevTail.id != expectedMessageId) return null
            if (prevTail.role != "assistant" || prevTail.status != "streaming") return null
            if (prevTail.requiresSemanticContent) return null
            if (prevTail.hasAttachment || prevTail.attachments.isNotEmpty()) return null
            if (prevTail.richRefs.isNotEmpty() || prevTail.documentRefs.isNotEmpty() || prevTail.hasServerDocumentRefs) return null
            if (!prevTail.kind.isNullOrEmpty() || !prevTail.reference.isNullOrEmpty()) return null

            if (tailMessage.optString("id") != expectedMessageId) return null
            if (tailMessage.optString("role", "assistant") != prevTail.role) return null
            if (tailMessage.optString("status", "final") != "streaming") return null
            if (tailMessage.has("receiptState")) return null
            if (tailMessage.optJSONObject("meta") !== prevTail.meta) return null
            if (tailMessage.optJSONArray("richRefs") != null) return null
            if (tailMessage.optJSONArray("attachments") != null) return null
            if (tailMessage.has("documentRefs") && !tailMessage.isNull("documentRefs")) return null
            if (tailMessage.has("toolStats") && !tailMessage.isNull("toolStats")) return null
            if (tailMessage.optString("kind", "").isNotEmpty()) return null
            if (!tailMessage.isNull("reference") && tailMessage.optString("reference", "").isNotEmpty()) return null
            if (tailMessage.optBoolean("truncated", false) != prevTail.truncated) return null

            val cleaned = PocketModels.cleanMessageText(tailMessage.optString("text", ""))
            if (cleaned.isEmpty()) return null
            if (cleaned == prevTail.fullText) return prevMap

            val nextShortLabel = deriveTailShortLabel(cleaned)
            val lastChapter = prevMap.chapters.lastOrNull()
            if (nextShortLabel != prevTail.shortLabel && lastChapter != null && lastChapter.startTurn == prevTail.turnIndex) {
                return null
            }

            val nextTail = PocketModels.TurnNode().apply {
                turnIndex = prevTail.turnIndex
                id = prevTail.id
                turnId = prevTail.turnId
                requiresSemanticContent = false
                role = prevTail.role
                kind = prevTail.kind
                shortLabel = nextShortLabel
                fullText = cleaned
                createdAt = prevTail.createdAt
                timestampMs = prevTail.timestampMs
                chapterId = prevTail.chapterId
                status = prevTail.status
                operationId = prevTail.operationId
                reference = prevTail.reference
                reasonCode = prevTail.reasonCode
                truncated = prevTail.truncated
                hasAttachment = false
                hasServerDocumentRefs = false
                meta = prevTail.meta
                raw = tailMessage
                tools.readCount = prevTail.tools.readCount
                tools.editCount = prevTail.tools.editCount
                tools.cmdCount = prevTail.tools.cmdCount
                tools.errorCount = prevTail.tools.errorCount
                tools.highlights.addAll(prevTail.tools.highlights)
            }

            return PocketModels.ConversationMapData().apply {
                sessionId = prevMap.sessionId
                totalTurns = prevMap.totalTurns
                fromServerMap = prevMap.fromServerMap
                chapters.ensureCapacity(prevMap.chapters.size)
                chapters.addAll(prevMap.chapters)
                turns.ensureCapacity(prevMap.turns.size)
                for (i in 0 until lastIdx) {
                    turns.add(prevMap.turns[i])
                }
                turns.add(nextTail)
            }
        }

        private fun deriveTailShortLabel(cleaned: String): String {
            val nlIdx = cleaned.indexOf('\n')
            val rawFirstLine = if (nlIdx >= 0) cleaned.substring(0, nlIdx) else cleaned
            val firstLine = SHORT_LABEL_HEADING_PREFIX.replaceFirst(rawFirstLine, "")
                .replace("**", "")
                .trim()
                .ifEmpty { SHORT_LABEL_WHITESPACE.replace(cleaned, " ").trim() }
            return PocketModels.truncate(firstLine, 26)
        }

        internal data class ProgressEventOutcome(
            val state: AgentPocketUiState,
            val shouldReconcileQueued: Boolean
        )

        internal data class StatusEventOutcome(
            val state: AgentPocketUiState,
            val becameInactive: Boolean,
            val transitionedFromActive: Boolean,
            val becameActive: Boolean,
            val turnChanged: Boolean,
            val finishedAsError: Boolean,
            val retiredOpIds: List<String>
        )

        internal fun applyProgressEventState(
            current: AgentPocketUiState,
            sid: String,
            payload: JSONObject,
            onSaveRunProgress: (RunProgressModels.RunProgressSnapshot) -> Unit = {}
        ): ProgressEventOutcome {
            if (current.activeSession?.id != sid) {
                return ProgressEventOutcome(current, shouldReconcileQueued = false)
            }
            val platform = current.activeSession.agent
            val frame = RunProgressModels.parseProgressJson(payload, platform, current.runProgress)
            val prior = current.recentCompaction
            val event = frame.compaction
            val sameKey = prior != null && event != null && event.eventKey(sid).isNotBlank() &&
                event.eventKey(sid) == prior.eventKey(sid)
            val parsed = when {
                !sameKey || prior == null || event == null -> frame
                !prior.isActive && event.isActive -> frame.copy(compaction = prior)
                else -> frame.copy(compaction = event.copy(
                    startedAt = event.startedAt.ifBlank { prior.startedAt },
                    beforeTokens = event.beforeTokens ?: prior.beforeTokens,
                    afterTokens = event.afterTokens ?: prior.afterTokens,
                    beforePercent = event.beforePercent ?: prior.beforePercent,
                    afterPercent = event.afterPercent ?: prior.afterPercent,
                    durationMs = event.durationMs ?: prior.durationMs
                ))
            }
            onSaveRunProgress(parsed)
            val incomingGoalField = resolveIncomingSessionGoalField(
                snapshotObj = null,
                progressObj = payload,
                refreshed = null
            )
            val incomingPastGoalsField = resolveIncomingSessionPastGoalsField(
                snapshotObj = null,
                progressObj = payload,
                refreshed = null
            )
            val nextSessionGoal = mergeSessionGoal(
                current = current.sessionGoal,
                incoming = incomingGoalField.goal,
                hasGoalField = incomingGoalField.present,
                sessionChanged = false,
                incomingPastGoals = incomingPastGoalsField.pastGoals
            )
            val nextSessionPastGoals = mergeSessionPastGoals(
                current = current.sessionPastGoals,
                incoming = incomingPastGoalsField.pastGoals,
                hasPastGoalsField = incomingPastGoalsField.present,
                previousGoal = current.sessionGoal,
                nextGoal = nextSessionGoal,
                sessionChanged = false
            )
            val normalizedParsedStatus = parsed.status.trim().lowercase(Locale.ROOT)
            val normalizedCurrentStatus = current.chatStatus.trim().lowercase(Locale.ROOT)
            val currentActive = normalizedCurrentStatus in setOf("running", "waiting", "streaming")
            val explicitStatus = payload.optString("status").isNotBlank()
            val progressActive = normalizedParsedStatus in setOf("running", "waiting", "streaming") &&
                (parsed.compaction == null || currentActive || explicitStatus)
            val idleSettlement = parsed.compaction?.isActive == false &&
                (isConfirmedIdleSessionStatus(normalizedParsedStatus) || !explicitStatus && !currentActive)
            val nextStatus = when {
                idleSettlement -> if (explicitStatus) parsed.status else current.chatStatus
                progressActive && !currentActive -> parsed.status
                else -> current.chatStatus
            }
            val progressInactive = idleSettlement || !progressActive && !currentActive &&
                isConfirmedIdleSessionStatus(normalizedParsedStatus)
            val nextTurnId = if (progressInactive) "" else parsed.turnId.ifBlank { current.currentTurnId }
            val nextSendModes = reconcileSendModesWithLiveTurn(
                sendModes = current.liveSendModes,
                active = progressActive || currentActive && !idleSettlement,
                liveTurnId = nextTurnId,
                confirmedInactive = progressInactive,
                authoritativePayload = false,
            )
            val nextLiveSteerAvailable = if (nextSendModes !== current.liveSendModes) {
                nextSendModes?.immediate?.available ?: current.liveSteerAvailable
            } else {
                current.liveSteerAvailable
            }
            val hasBackgroundTasks = RunProgressModels.hasActiveBackgroundTasks(parsed) ||
                RunProgressModels.hasActiveWaitTimers(parsed)
            val effectiveRunProgress = when {
                progressActive || hasBackgroundTasks || parsed.isCompacting -> parsed
                idleSettlement -> null
                currentActive -> parsed
                else -> null
            }
            val effectiveArchived = if (progressInactive && !hasBackgroundTasks && !parsed.isCompacting && parsed.hasRichContent) {
                parsed
            } else current.lastCompletedRunProgress
            val compatSteps = if (effectiveRunProgress != null && effectiveRunProgress.steps.isNotEmpty()) {
                effectiveRunProgress.steps.map { WorkbenchModels.PlanStepItem(it.id, it.title, it.status) }
            } else if (effectiveRunProgress == null) emptyList() else current.planSteps
            val compatTools = if (effectiveRunProgress != null && effectiveRunProgress.activities.isNotEmpty()) {
                effectiveRunProgress.activities
            } else if (effectiveRunProgress == null) emptyList() else current.liveTools
            val syncedSessions = if (nextStatus != current.chatStatus && current.sessions.any { it.id == sid && it.status != nextStatus }) {
                current.sessions.map { s -> if (s.id == sid) s.withStatusUpdate(nextStatus, null, null, null, null) else s }
            } else current.sessions
            val syncedActive = current.activeSession.let { a ->
                if (a.id == sid && a.status != nextStatus) a.withStatusUpdate(nextStatus, null, null, null, null) else a
            }
            val nextState = current.copy(
                sessions = syncedSessions,
                activeSession = syncedActive,
                chatStatus = nextStatus,
                currentTurnId = nextTurnId,
                liveSteerAvailable = nextLiveSteerAvailable,
                liveSendModes = nextSendModes,
                runProgress = effectiveRunProgress,
                recentCompaction = parsed.compaction,
                lastCompletedRunProgress = effectiveArchived,
                sessionGoal = nextSessionGoal,
                sessionPastGoals = nextSessionPastGoals,
                planSteps = compatSteps,
                liveTools = compatTools
            )
            return ProgressEventOutcome(
                state = nextState,
                shouldReconcileQueued = progressActive && current.queuedOperations.isNotEmpty()
            )
        }

        internal fun applySessionEventState(
            current: AgentPocketUiState,
            sid: String,
            payload: JSONObject
        ): AgentPocketUiState {
            if (current.activeSession?.id != sid) return current
            val sessionObj = payload.optJSONObject("session") ?: payload
            val incomingGoalField = resolveIncomingSessionGoalField(
                snapshotObj = sessionObj,
                progressObj = null,
                refreshed = null
            )
            val incomingPastGoalsField = resolveIncomingSessionPastGoalsField(
                snapshotObj = sessionObj,
                progressObj = null,
                refreshed = null
            )
            val nextSessionGoal = mergeSessionGoal(
                current = current.sessionGoal,
                incoming = incomingGoalField.goal,
                hasGoalField = incomingGoalField.present,
                sessionChanged = false,
                incomingPastGoals = incomingPastGoalsField.pastGoals
            )
            val nextSessionPastGoals = mergeSessionPastGoals(
                current = current.sessionPastGoals,
                incoming = incomingPastGoalsField.pastGoals,
                hasPastGoalsField = incomingPastGoalsField.present,
                previousGoal = current.sessionGoal,
                nextGoal = nextSessionGoal,
                sessionChanged = false
            )
            return if (nextSessionGoal == current.sessionGoal && nextSessionPastGoals == current.sessionPastGoals) {
                current
            } else {
                current.copy(sessionGoal = nextSessionGoal, sessionPastGoals = nextSessionPastGoals)
            }
        }

        internal fun applyMessageEventState(
            current: AgentPocketUiState,
            mapData: PocketModels.ConversationMapData,
            nextQueued: List<QueuedOperationItem>,
            newInput: Boolean
        ): AgentPocketUiState = current.copy(
            mapData = mapData,
            queuedOperations = nextQueued,
            steerConflict = if (newInput) null else current.steerConflict,
            liveTools = if (newInput) emptyList() else current.liveTools,
            planSteps = if (newInput) emptyList() else current.planSteps,
            runProgress = if (newInput) null else current.runProgress,
            recentCompaction = if (newInput) null else current.recentCompaction,
                lastCompletedRunProgress = if (newInput) null else current.lastCompletedRunProgress
            // Note: sessionGoal is intentionally preserved on follow-up / /compact newInput!
        )

        internal fun applyStatusEventState(
            current: AgentPocketUiState,
            sid: String,
            payload: JSONObject,
            nextTurnId: String? = if (payload.has("currentTurnId")) {
                if (payload.isNull("currentTurnId")) "" else payload.optString("currentTurnId")
            } else {
                if (payload.isNull("turnId")) null else payload.optString("turnId", "").ifBlank { null }
            },
            incomingSendModes: WorkbenchModels.SendModesSnapshot? = WorkbenchModels.parseSendModes(payload.optJSONObject("sendModes")),
            authoritativeQueuedFromStatus: List<QueuedOperationItem>? = null,
            incomingCapabilities: LinkedHashSet<String>? = null,
            incomingBackgroundActive: Boolean? = null,
            incomingBackgroundTaskCount: Int? = null,
            incomingActiveSubagents: Int? = null,
            incomingTotalSubagents: Int? = null,
            loadCachedRunProgress: () -> RunProgressModels.RunProgressSnapshot? = { null },
            onSaveRunProgress: (RunProgressModels.RunProgressSnapshot) -> Unit = {}
        ): StatusEventOutcome {
            val prevStatus = current.chatStatus.trim().lowercase(Locale.ROOT)
            val wasActive = prevStatus in setOf("running", "waiting", "streaming")
            val hadUnfinishedWork = wasActive || (prevStatus == "unknown" && current.runProgress != null)
            val status = payload.optString("status", current.chatStatus)
            val normalizedStatus = status.trim().lowercase(Locale.ROOT)
            val active = normalizedStatus in setOf("running", "waiting", "streaming")
            val isUnknown = normalizedStatus == "unknown"
            val isTerminalStopped = normalizedStatus in setOf("error", "failed", "stopped", "cancelled")
            // Only authoritative idle/completed/done statuses confirm inactive for sendModes reconciliation;
            // "queued" and "unknown" legitimately carry TURN_SYNCING from gateway/application/send-modes.mjs.
            val confirmedInactive = !active && isConfirmedIdleSessionStatus(normalizedStatus)
            val runFinished = confirmedInactive || isTerminalStopped
            val archivedProgress = if (runFinished) {
                val candidate = current.runProgress ?: if (current.liveTools.isNotEmpty() || current.planSteps.isNotEmpty()) {
                    RunProgressModels.RunProgressSnapshot(
                        platform = current.activeSession?.agent.orEmpty(),
                        status = "completed",
                        steps = current.planSteps.map { s -> RunProgressModels.RunStepItem(s.id, s.title, s.state) },
                        activities = current.liveTools
                    )
                } else null
                candidate?.copy(status = if (normalizedStatus == "error") "error" else "completed", waitTimers = emptyList()) ?: current.lastCompletedRunProgress
            } else current.lastCompletedRunProgress
            val explicitTurnId = if (confirmedInactive || isTerminalStopped) {
                null
            } else {
                incomingSendModes?.immediate?.expectedTurnId?.trim()?.ifBlank { null }
                    ?: nextTurnId?.trim()?.ifBlank { null }
            }
            val resolvedTurnId = when {
                confirmedInactive || isTerminalStopped -> ""
                explicitTurnId != null -> explicitTurnId
                isUnknown -> current.currentTurnId
                nextTurnId != null -> ""
                normalizedStatus !in setOf("running", "streaming") -> ""
                else -> current.currentTurnId
            }
            val turnChanged = resolvedTurnId.isNotBlank() && resolvedTurnId != current.currentTurnId
            val restoredOnResume = if (active && current.runProgress == null) {
                val candidate = current.lastCompletedRunProgress ?: loadCachedRunProgress()
                if (candidate != null && RunProgressModels.isSameTurn(candidate, resolvedTurnId, "")) {
                    candidate.copy(status = status)
                } else null
            } else null
            val resolvedBackgroundActive = incomingBackgroundActive
                ?: incomingBackgroundTaskCount?.let { it > 0 }
                ?: current.activeSession?.backgroundActive
                ?: false
            val backgroundStillActive = !active && resolvedBackgroundActive &&
                RunProgressModels.hasActiveBackgroundTasks(current.runProgress, current.liveTools)
            val effectiveRunProgress = when {
                active -> current.runProgress ?: restoredOnResume?.copy(compaction = null)
                normalizedStatus == "idle" && current.runProgress?.isCompacting == true -> current.runProgress
                isTerminalStopped -> current.runProgress?.takeIf { backgroundStillActive }?.copy(waitTimers = emptyList(), compaction = null)
                isUnknown || backgroundStillActive -> current.runProgress
                normalizedStatus == "idle" && current.runProgress?.status == "idle" && incomingBackgroundActive != false &&
                    incomingBackgroundTaskCount != 0 && RunProgressModels.hasActiveWaitTimers(current.runProgress) -> current.runProgress
                else -> null
            }
            val effectiveTools = when {
                active -> current.liveTools.ifEmpty { effectiveRunProgress?.activities.orEmpty() }
                isUnknown || backgroundStillActive -> current.liveTools
                else -> emptyList()
            }
            val effectiveSteps = when {
                active -> current.planSteps.ifEmpty {
                    effectiveRunProgress?.steps?.map { s -> WorkbenchModels.PlanStepItem(s.id, s.title, s.status) }.orEmpty()
                }
                isUnknown -> current.planSteps
                else -> emptyList()
            }
            if (archivedProgress != null && runFinished) onSaveRunProgress(archivedProgress)
            val incomingGoalField = resolveIncomingSessionGoalField(
                snapshotObj = payload.optJSONObject("session") ?: payload.takeIf { it.has("goal") },
                progressObj = payload.optJSONObject("progress"),
                refreshed = null
            )
            val incomingPastGoalsField = resolveIncomingSessionPastGoalsField(
                snapshotObj = payload.optJSONObject("session") ?: payload.takeIf { it.has("pastGoals") },
                progressObj = payload.optJSONObject("progress"),
                refreshed = null
            )
            val nextSessionGoal = mergeSessionGoal(
                current = current.sessionGoal,
                incoming = incomingGoalField.goal,
                hasGoalField = incomingGoalField.present,
                sessionChanged = false,
                incomingPastGoals = incomingPastGoalsField.pastGoals
            )
            val nextSessionPastGoals = mergeSessionPastGoals(
                current = current.sessionPastGoals,
                incoming = incomingPastGoalsField.pastGoals,
                hasPastGoalsField = incomingPastGoalsField.present,
                previousGoal = current.sessionGoal,
                nextGoal = nextSessionGoal,
                sessionChanged = false
            )
            val syncedSessions = if (current.sessions.any { s ->
                    s.id == sid && (
                        s.status != status ||
                            incomingCapabilities != null ||
                            (incomingBackgroundActive != null && s.backgroundActive != incomingBackgroundActive) ||
                            (incomingBackgroundTaskCount != null && s.backgroundTaskCount != incomingBackgroundTaskCount) ||
                            (incomingActiveSubagents != null && s.activeSubagentCount != incomingActiveSubagents) ||
                            (incomingTotalSubagents != null && s.subagentCount != incomingTotalSubagents)
                        )
                }
            ) {
                current.sessions.map { s ->
                    if (s.id == sid) {
                        s.withStatusUpdate(
                            status,
                            incomingCapabilities,
                            incomingBackgroundActive,
                            incomingActiveSubagents,
                            incomingTotalSubagents,
                            incomingBackgroundTaskCount
                        )
                    } else s
                }
            } else current.sessions
            val syncedActive = current.activeSession?.let { a ->
                if (a.id == sid) {
                    a.withStatusUpdate(
                        status,
                        incomingCapabilities,
                        incomingBackgroundActive,
                        incomingActiveSubagents,
                        incomingTotalSubagents,
                        incomingBackgroundTaskCount
                    )
                } else a
            }
            val retiredOpIds = mutableListOf<String>()
            val nextQueued = if (authoritativeQueuedFromStatus != null) {
                val keptIds = authoritativeQueuedFromStatus.map { q -> q.operationId }.toSet()
                current.queuedOperations.forEach { q ->
                    if (q.operationId !in keptIds) retiredOpIds.add(q.operationId)
                }
                authoritativeQueuedFromStatus
            } else current.queuedOperations
            val statusSessionObj = payload.optJSONObject("session")
            val resolvedCanClearGoal = when {
                payload.has("canClearGoal") && !payload.isNull("canClearGoal") -> payload.optBoolean("canClearGoal", false)
                statusSessionObj != null && statusSessionObj.has("canClearGoal") && !statusSessionObj.isNull("canClearGoal") ->
                    statusSessionObj.optBoolean("canClearGoal", false)
                else -> current.sessionCanClearGoal
            }
            val reconciledSendModes = reconcileSendModesWithLiveTurn(
                sendModes = incomingSendModes ?: current.liveSendModes,
                active = active,
                liveTurnId = resolvedTurnId,
                confirmedInactive = confirmedInactive,
                authoritativePayload = incomingSendModes != null,
            )
            val nextState = current.copy(
                sessions = syncedSessions,
                activeSession = syncedActive,
                chatStatus = status,
                slashHint = SlashCatalogHint.read(sid, payload) ?: current.slashHint?.takeIf { hint -> hint.session == sid },
                chatStatusExtra = payload.optString("detail", ""),
                currentTurnId = resolvedTurnId,
                liveSteerAvailable = reconciledSendModes?.immediate?.available ?: payload.optBoolean("steerAvailable"),
                liveSendModes = reconciledSendModes,
                liveTools = effectiveTools,
                planSteps = effectiveSteps,
                runProgress = effectiveRunProgress,
                recentCompaction = if (isTerminalStopped || turnChanged) null else current.recentCompaction,
                lastCompletedRunProgress = archivedProgress,
                sessionGoal = nextSessionGoal,
                sessionCanClearGoal = resolvedCanClearGoal,
                sessionPastGoals = nextSessionPastGoals,
                queuedOperations = nextQueued
            )
            return StatusEventOutcome(
                state = nextState,
                becameInactive = runFinished,
                transitionedFromActive = hadUnfinishedWork && runFinished,
                becameActive = !wasActive && active,
                turnChanged = turnChanged,
                finishedAsError = normalizedStatus == "error",
                retiredOpIds = retiredOpIds
            )
        }

        /**
         * Reconciles `queuedOperations` from an SSE `status` (or `/messages?limit=1`) payload when
         * `pendingOperations` is present (including `[]`), returning `null` if the payload omits it.
         */
        internal fun reconcileQueuedFromStatusPayload(
            payload: JSONObject,
            localPending: List<JSONObject>,
            formalSigs: List<MessageReconcile.MessageSig>
        ): List<QueuedOperationItem>? {
            val pendingArr = payload.optJSONArray("pendingOperations") ?: return null
            val serverPending = ArrayList<JSONObject>(pendingArr.length())
            for (i in 0 until pendingArr.length()) {
                pendingArr.optJSONObject(i)?.let { serverPending.add(it) }
            }
            val isTruncated = payload.optBoolean("pendingOperationsTruncated", false)
            return buildHistoryQueuedList(
                localPending = localPending,
                serverPending = serverPending,
                formalSigs = formalSigs,
                hasAuthoritativeServerList = !isTruncated
            )
        }
    }
}

private fun SessionHistoryState.applyMessageCorrection(msg: JSONObject, sid: String): Boolean = synchronized(controller) {
    if (state.value.activeSession?.id != sid) return false
    return HistoryWalk.applyMessageCorrectionInPlace(activeMessages, msg) { it.optString("id", "") }
}

private sealed interface DeltaApplyResult {
    object Ignored : DeltaApplyResult
    object FullRebuild : DeltaApplyResult
    data class PureTailAppend(val messageId: String) : DeltaApplyResult
}

private fun SessionHistoryState.applyDelta(delta: JSONObject, sid: String): DeltaApplyResult = synchronized(controller) {
    if (state.value.activeSession?.id != sid) return DeltaApplyResult.Ignored
    val id = delta.optString("id", "")
    val append = delta.optString("append", "")
    if (id.isEmpty()) return DeltaApplyResult.Ignored
    for (i in activeMessages.indices.reversed()) {
        val m = activeMessages[i]
        if (m.optString("id") == id) {
            // Never downgrade an already-finalized message back to streaming from a stale delta.
            if (m.optString("status") == "final") return DeltaApplyResult.Ignored
            val hadRichRefs = m.optJSONArray("richRefs") != null
            m.put("text", m.optString("text", "") + append)
            val nextStatus = delta.optString("status", "streaming")
            m.put("status", nextStatus)
            if (delta.has("richRefs")) {
                val refs = delta.optJSONArray("richRefs")
                if (refs != null) m.put("richRefs", refs) else m.remove("richRefs")
            } else if (append.isNotEmpty()) {
                m.remove("richRefs")
            }
            val incomingMeta = delta.optJSONObject("meta")
            if (incomingMeta != null) m.put("meta", incomingMeta)
            val isPureTailTextAppend = (i == activeMessages.lastIndex) &&
                !delta.has("richRefs") &&
                !hadRichRefs &&
                incomingMeta == null &&
                nextStatus == "streaming" &&
                m.optString("role", "assistant") == "assistant" &&
                !m.has("receiptState") &&
                m.optJSONArray("attachments") == null &&
                (!m.has("documentRefs") || m.isNull("documentRefs")) &&
                (!m.has("toolStats") || m.isNull("toolStats")) &&
                m.optString("kind", "").isEmpty() &&
                (m.isNull("reference") || m.optString("reference", "").isEmpty())
            return if (isPureTailTextAppend) {
                DeltaApplyResult.PureTailAppend(id)
            } else {
                DeltaApplyResult.FullRebuild
            }
        }
    }
    activeMessages.add(JSONObject().apply {
        put("id", id)
        put("role", delta.optString("role", "assistant"))
        put("text", append)
        put("createdAt", delta.optString("updatedAt", ""))
        put("status", delta.optString("status", "streaming"))
        delta.optJSONObject("meta")?.let { put("meta", it) }
    })
    return DeltaApplyResult.FullRebuild
}
