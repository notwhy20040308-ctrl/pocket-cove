package com.lumi.agentpocket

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

    fun process(eventType: String, payload: JSONObject) {
        with(history) {
            when (eventType) {
                "message" -> applyStreamMessage(payload)
                "messageCorrection" -> {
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
                    applyDelta(payload, sid)
                    state.update {
                        if (!isStreamCurrent()) return@update it
                        it.copy(
                            mapData = controller.buildMapData(sid),
                            chatStatus = "streaming"
                        )
                    }
                }
                "slashCatalogChanged" -> state.update {
                    if (isStreamCurrent() && it.activeSession?.id == sid)
                        it.copy(slashHint = SlashCatalogHint.readScope(sid, payload) ?: it.slashHint) else it
                }
                "status" -> applyStreamStatus(payload)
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
                        if (st.activeSession?.agent == "codex") directory.withCodexQuota(st, sid, parsed) else st.copy(accountQuota = parsed)
                    }
                }
                "appUpdate" -> updates.applyIncomingReleaseJson(payload, manual = false, fromSse = true)
                "uiConfig" -> updates.applyIncomingUiConfig(payload, source = "chat_sse")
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
                scheduleIdleTailReconcile(sid, expectedConnGen, expectedChatGen)
                directory.refreshDirectory(includeTimeline = false)
                state.value.activeSession?.let { activeSess ->
                    directory.fetchCandidateStatusIfCapable(activeSess)
                    val latestPreview = synchronized(controller) {
                        activeMessages.lastOrNull { it.optString("role") == "assistant" }
                            ?.optString("text", "")?.trim().orEmpty()
                    }
                    TaskNotifications.notifySessionFinishedInBackground(
                        appContext, store, activeSess, latestPreview.take(120), finishedAsError
                    )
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

    companion object {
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
            val parsed = RunProgressModels.parseProgressJson(payload, platform, current.runProgress)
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
            val progressActive = parsed.status in setOf("running", "waiting", "streaming")
            val currentActive = current.chatStatus in setOf("running", "waiting", "streaming")
            val nextStatus = if (progressActive && !currentActive) parsed.status else current.chatStatus
            val nextTurnId = parsed.turnId.ifBlank { current.currentTurnId }
            val effectiveRunProgress = if (progressActive || currentActive) parsed else null
            val effectiveArchived = if (!progressActive && !currentActive && parsed.hasRichContent) parsed else current.lastCompletedRunProgress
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
                runProgress = effectiveRunProgress,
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
            incomingActiveSubagents: Int? = null,
            incomingTotalSubagents: Int? = null,
            loadCachedRunProgress: () -> RunProgressModels.RunProgressSnapshot? = { null },
            onSaveRunProgress: (RunProgressModels.RunProgressSnapshot) -> Unit = {}
        ): StatusEventOutcome {
            val wasActive = current.chatStatus in setOf("running", "waiting", "streaming")
            val status = payload.optString("status", current.chatStatus)
            val active = status in setOf("running", "waiting", "streaming")
            val archivedProgress = if (!active) {
                val candidate = current.runProgress ?: if (current.liveTools.isNotEmpty() || current.planSteps.isNotEmpty()) {
                    RunProgressModels.RunProgressSnapshot(
                        platform = current.activeSession?.agent.orEmpty(),
                        status = "completed",
                        steps = current.planSteps.map { s -> RunProgressModels.RunStepItem(s.id, s.title, s.state) },
                        activities = current.liveTools
                    )
                } else null
                candidate?.copy(status = if (status == "error") "error" else "completed") ?: current.lastCompletedRunProgress
            } else current.lastCompletedRunProgress
            val explicitTurnId = incomingSendModes?.immediate?.expectedTurnId?.ifBlank { null }
                ?: nextTurnId?.ifBlank { null }
            val resolvedTurnId = when {
                explicitTurnId != null -> explicitTurnId
                nextTurnId != null -> ""
                status !in setOf("running", "streaming") -> ""
                else -> current.currentTurnId
            }
            val turnChanged = resolvedTurnId.isNotBlank() && resolvedTurnId != current.currentTurnId
            val restoredOnResume = if (active && current.runProgress == null) {
                val candidate = current.lastCompletedRunProgress ?: loadCachedRunProgress()
                if (candidate != null && RunProgressModels.isSameTurn(candidate, resolvedTurnId, "")) {
                    candidate.copy(status = status)
                } else null
            } else null
            val effectiveRunProgress = if (active) (current.runProgress ?: restoredOnResume) else null
            val effectiveTools = if (active) {
                current.liveTools.ifEmpty { effectiveRunProgress?.activities.orEmpty() }
            } else emptyList()
            val effectiveSteps = if (active) {
                current.planSteps.ifEmpty {
                    effectiveRunProgress?.steps?.map { s -> WorkbenchModels.PlanStepItem(s.id, s.title, s.status) }.orEmpty()
                }
            } else emptyList()
            if (archivedProgress != null && !active) onSaveRunProgress(archivedProgress)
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
                            incomingTotalSubagents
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
                        incomingTotalSubagents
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
            val nextState = current.copy(
                sessions = syncedSessions,
                activeSession = syncedActive,
                chatStatus = status,
                slashHint = SlashCatalogHint.read(sid, payload) ?: current.slashHint?.takeIf { hint -> hint.session == sid },
                chatStatusExtra = payload.optString("detail", ""),
                currentTurnId = resolvedTurnId,
                liveSteerAvailable = incomingSendModes?.immediate?.available ?: payload.optBoolean("steerAvailable"),
                liveSendModes = incomingSendModes ?: current.liveSendModes,
                liveTools = effectiveTools,
                planSteps = effectiveSteps,
                runProgress = effectiveRunProgress,
                lastCompletedRunProgress = archivedProgress,
                sessionGoal = nextSessionGoal,
                sessionPastGoals = nextSessionPastGoals,
                queuedOperations = nextQueued
            )
            return StatusEventOutcome(
                state = nextState,
                becameInactive = !active,
                transitionedFromActive = wasActive && !active,
                becameActive = !wasActive && active,
                turnChanged = turnChanged,
                finishedAsError = status == "error",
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
            return buildHistoryQueuedList(
                localPending = localPending,
                serverPending = serverPending,
                formalSigs = formalSigs,
                hasAuthoritativeServerList = true
            )
        }
    }
}

private fun SessionHistoryState.applyMessageCorrection(msg: JSONObject, sid: String): Boolean = synchronized(controller) {
    if (state.value.activeSession?.id != sid) return false
    return HistoryWalk.applyMessageCorrectionInPlace(activeMessages, msg) { it.optString("id", "") }
}

private fun SessionHistoryState.applyDelta(delta: JSONObject, sid: String): Unit = synchronized(controller) {
    if (state.value.activeSession?.id != sid) return
    val id = delta.optString("id", "")
    val append = delta.optString("append", "")
    if (id.isEmpty()) return
    for (i in activeMessages.indices.reversed()) {
        val m = activeMessages[i]
        if (m.optString("id") == id) {
            // Never downgrade an already-finalized message back to streaming from a stale delta.
            if (m.optString("status") == "final") return
            m.put("text", m.optString("text", "") + append)
            m.put("status", delta.optString("status", "streaming"))
            if (delta.has("richRefs")) {
                val refs = delta.optJSONArray("richRefs")
                if (refs != null) m.put("richRefs", refs) else m.remove("richRefs")
            } else if (append.isNotEmpty()) {
                m.remove("richRefs")
            }
            delta.optJSONObject("meta")?.let { m.put("meta", it) }
            return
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
}
