package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal data class InitialSessionSendState(
    val turnId: String,
    val sendModes: WorkbenchModels.SendModesSnapshot?,
)

internal fun resolveInitialSessionSendState(
    session: PocketModels.SessionItem,
): InitialSessionSendState {
    val normalizedStatus = session.status.trim().lowercase(Locale.ROOT)
    val isActive = normalizedStatus in setOf("running", "waiting", "streaming")
    val isSteerableRunning = normalizedStatus in setOf("running", "streaming")
    val confirmedIdle = !isActive && isConfirmedIdleSessionStatus(normalizedStatus)
    val rawSendModes = WorkbenchModels.parseSendModes(session.raw?.optJSONObject("sendModes"))
    val explicitCurrentTurnId = session.currentTurnId?.trim()?.ifBlank { null }
    val initTurnId = when {
        confirmedIdle -> ""
        !isSteerableRunning -> ""
        else -> rawSendModes?.immediate?.expectedTurnId?.trim()?.ifBlank { null }
            ?: explicitCurrentTurnId
            ?: ""
    }
    val reconciledSendModes = reconcileSendModesWithLiveTurn(
        sendModes = rawSendModes,
        active = isActive,
        liveTurnId = initTurnId,
        confirmedInactive = confirmedIdle,
        authoritativePayload = false,
    )
    return InitialSessionSendState(
        turnId = initTurnId,
        sendModes = reconciledSendModes,
    )
}

/**
 * Domain controller for active chat history loading, pagination, SQLite message caching,
 * optimistic message reconciliation, and live SSE streaming.
 */
internal class SessionHistoryController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val directory: WorkbenchDirectoryController,
    private val updates: AppUpdateController,
    private val aux: SessionAuxController,
    private val showToast: (String) -> Unit,
    private val loadDraft: (String) -> WorkbenchModels.SessionDraft,
    private val onObservedSubmission: (String, String) -> Unit,
    private val persistWorkbenchActiveSession: Boolean = true,
    private val refreshWorkbenchAfterStreamRecovery: () -> Unit = { directory.refreshDirectory(includeTimeline = false) },
    private val onFailedSubmission: (String, String) -> Unit = { _, _ -> },
    private val onStaleUncertainReceipt: (String, String) -> Unit = { _, _ -> },
) {
    private val streamLock = Any()
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var backgroundGraceActive: Boolean = false
    private var backgroundGraceJob: Job? = null
    private var streamStopFlag: AtomicBoolean? = null
    private var activeStreamHandle: PocketStreamClient.StreamHandle? = null
    private var activeStreamSessionId: String? = null
    private var messageSearchJob: Job? = null
    @Volatile
    private var lastBackgroundedElapsedMs: Long = 0L
    @Volatile
    private var lastBackgroundDurationMs: Long = 0L
    @Volatile
    private var lastForegroundSyncSid: String? = null
    @Volatile
    private var lastForegroundSyncElapsedMs: Long = 0L
    private val mediaRefreshOnceKeys = java.util.Collections.synchronizedSet(HashSet<String>())
    private val offlineDemoConversations = ConcurrentHashMap<String, MutableList<JSONObject>>()
    private val offlineDemoQueuedOps = ConcurrentHashMap<String, List<QueuedOperationItem>>()
    private val history = SessionHistoryState(
        this, appContext, store, scope, state, directory, updates, aux, showToast, onObservedSubmission, ::startStream, onFailedSubmission, loadDraft, onStaleUncertainReceipt
    )
    private val prewarm = SessionPrewarmController.create(
        appContext = appContext,
        store = store,
        scope = scope,
        directory = directory,
        activeSessionIdProvider = { state.value.activeSession?.id }
    )

    internal fun hasRecentForegroundSync(sid: String?, windowMs: Long = 4_000L): Boolean {
        if (sid.isNullOrBlank() || lastForegroundSyncSid != sid) return false
        val started = lastForegroundSyncElapsedMs
        if (started <= 0L) return false
        val age = android.os.SystemClock.elapsedRealtime() - started
        return age in 0L..windowMs
    }

    internal fun refreshDirectoryAfterChatUpdate() = refreshWorkbenchAfterStreamRecovery()

    fun onDirectoryRefreshed(sessions: List<PocketModels.SessionItem>) {
        if (!appInForeground) return
        val cur = state.value
        val isOnline = cur.connMeta.online && !cur.connMeta.stale
        prewarm.schedulePrewarm(
            sessions = sessions,
            activeSessionId = cur.activeSession?.id,
            online = isOnline,
            offlineDemoMode = cur.offlineDemoMode,
            budget = PocketPerformanceHost.currentProfile().sessionPrewarm,
        )
    }

    fun clearOfflineDemoConversations() {
        offlineDemoConversations.clear()
        offlineDemoQueuedOps.clear()
    }

    fun getOrInitOfflineDemoQueuedOps(sid: String): List<QueuedOperationItem> =
        offlineDemoQueuedOps.getOrPut(sid) {
            WorkbenchFixtures.offlineDemoInitialQueuedOperations(sid, appContext)
        }

    fun updateOfflineDemoQueuedOps(sid: String, items: List<QueuedOperationItem>) {
        offlineDemoQueuedOps[sid] = items
    }

    @Synchronized
    fun appendOfflineDemoMessage(sid: String, message: JSONObject) {
        val list = offlineDemoConversations.getOrPut(sid) {
            WorkbenchFixtures.offlineDemoMessages(sid, appContext).toMutableList()
        }
        list.add(message)
        if (state.value.activeSession?.id == sid) {
            history.activeMessages.add(message)
        }
    }

    internal fun isActiveSessionBusyNow(): Boolean {
        val st = state.value
        val active = st.activeSession ?: return false
        if (active.status in setOf("running", "streaming", "waiting")) return true
        if (active.activeSubagentCount > 0 || active.backgroundActive) return true
        if (st.queuedOperations.isNotEmpty()) return true
        val progress = st.runProgress
        return progress != null && progress.status in setOf("running", "streaming", "waiting")
    }

    fun setForeground(foreground: Boolean) {
        appInForeground = foreground
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (foreground) {
            val bgStart = lastBackgroundedElapsedMs
            lastBackgroundDurationMs = if (bgStart > 0L) (nowElapsed - bgStart).coerceAtLeast(0L) else 0L
            lastBackgroundedElapsedMs = 0L
            backgroundGraceJob?.cancel()
            backgroundGraceJob = null
            backgroundGraceActive = false
            return
        }
        lastBackgroundedElapsedMs = nowElapsed
        prewarm.cancelForForeground()
        val hasOpenStream = synchronized(streamLock) {
            activeStreamHandle?.isClosed == false && streamStopFlag?.get() == false
        }
        if (hasOpenStream && isActiveSessionBusyNow()) {
            backgroundGraceActive = true
            backgroundGraceJob?.cancel()
            backgroundGraceJob = scope.launch {
                delay(BUSY_BACKGROUND_GRACE_MS)
                if (!appInForeground) {
                    backgroundGraceActive = false
                    stopStream()
                }
            }
        } else {
            backgroundGraceJob?.cancel()
            backgroundGraceJob = null
            backgroundGraceActive = false
            stopStream()
        }
    }

    internal fun isForegroundEligibleForStream(): Boolean = appInForeground

    @Synchronized
    fun buildMapData(sid: String): PocketModels.ConversationMapData =
        PocketModels.buildMapFromMessages(sid, history.activeMessages)

    @Synchronized
    fun updateOperationMessage(
        operationId: String,
        sid: String,
        skipStudioPrefix: Boolean,
        mutate: (JSONObject) -> Unit
    ) {
        if (state.value.activeSession?.id != sid) return
        for (m in history.activeMessages) {
            if (m.optString("operationId") == operationId) {
                if (skipStudioPrefix && m.optString("id").startsWith("studio-")) break
                mutate(m)
                break
            }
        }
    }

    @Synchronized
    fun removeLocalOptimisticOperation(operationId: String, sid: String): Boolean {
        if (operationId.isBlank() || state.value.activeSession?.id != sid) return false
        val before = history.activeMessages.size
        history.activeMessages.removeAll { m ->
            val mid = m.optString("id", "")
            m.optString("operationId") == operationId &&
                (mid.startsWith("local-") || mid.startsWith("pending-"))
        }
        return history.activeMessages.size != before
    }

    fun persistActiveMessagesCache(sid: String) {
        val snapshot = history.snapshotActiveMessagesForPersist(sid) ?: return
        history.writeActiveMessagesSnapshot(snapshot)
    }

    fun openChat(session: PocketModels.SessionItem) {
        prewarm.cancelForForeground()
        val curState = state.value
        val prevSid = curState.activeSession?.id
        val prevMessagesSnapshot = if (!prevSid.isNullOrBlank() && prevSid != session.id) {
            history.snapshotActiveMessagesForPersist(prevSid)
        } else null

        val openChatGen = history.chatGeneration.incrementAndGet()
        val openConnGen = directory.currentConnectionGeneration()
        history.idleTailReconcileJob?.cancel()
        history.idleTailReconcileJob = null
        history.pendingReconcileJob?.cancel()
        history.pendingReconcileJob = null
        messageSearchJob?.cancel()
        messageSearchJob = null
        history.lastPendingReconcileAtMs.set(0L)
        stopActiveStreamOnly()
        history.hasSyncedCapabilitiesForCurrentChat = false
        history.cursorManager.resetTransientState()
        synchronized(this) {
            history.activeMessages.clear()
            history.messageGatewayScope = ""
            history.messageEventSourceId = ""
            history.nextBeforeCursor = null
            history.latestEventId = ""
            history.activeEventSourceId = ""
            history.activeCursorScope = ""
            history.repairFromTokens = emptyList()
            mediaRefreshOnceKeys.clear()
        }

        val scenario = curState.fixtureScenario
        val isOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(session.id)
        val isFixtureSession = session.id.startsWith("fixture:")
        val effectiveScenario = when {
            isOfflineDemo -> WorkbenchModels.FixtureScenario.LIVE
            !isFixtureSession -> WorkbenchModels.FixtureScenario.LIVE
            scenario == WorkbenchModels.FixtureScenario.LIVE -> WorkbenchModels.FixtureScenario.PARTIAL_CAPABILITIES
            else -> scenario
        }
        val isOnline = curState.connMeta.online && !curState.connMeta.stale
        if (!isOfflineDemo && !isFixtureSession && !isOnline && curState.fixtureScenario != WorkbenchModels.FixtureScenario.OFFLINE_STALE) {
            PocketHttp.clearRouteCooldowns()
            AppLogManager.log("net_conn", "openChat_while_offline sid=${session.id} online=${curState.connMeta.online} stale=${curState.connMeta.stale} via=${curState.connMeta.via}")
            if (persistWorkbenchActiveSession) {
                directory.refreshDirectory(includeTimeline = true)
            }
        }
        val localized = if (isOfflineDemo) runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext) else appContext

        if (isOfflineDemo) {
            val demoMessages = offlineDemoConversations.getOrPut(session.id) {
                WorkbenchFixtures.offlineDemoMessages(session.id, appContext).toMutableList()
            }
            synchronized(this) {
                history.activeMessages.addAll(demoMessages)
            }
        } else if (isFixtureSession) {
            synchronized(this) {
                history.activeMessages.add(JSONObject().apply {
                    put("id", "fix-msg-1")
                    put("role", "assistant")
                    put("text", "当前为联调示例会话（${session.displayTitle}）。\n\n已声明能力：`${session.capabilities.joinToString(", ")}`。\n可直接测试草稿持久化、长文编辑、排队与插入分立提交以及顶部模型/额度/上下文面板。")
                    put("createdAt", PocketModels.nowIsoUtc())
                    put("status", "final")
                })
            }
        }

        val mapData = buildMapData(session.id)

        val initAccount = if (isOfflineDemo) {
            curState.directoryAccounts[session.accountRef]
                ?: WorkbenchFixtures.offlineDemoDirectoryAccounts(appContext)[session.accountRef]
        } else if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE) {
            WorkbenchModels.fixtureAccountOverview(effectiveScenario, session.agent)
        } else if (session.agent == "codex") {
            WorkbenchModels.mergeCodexQuota(curState.directoryAccounts["codex:local"], null)
        } else null
        val initContext = if (isOfflineDemo) {
            WorkbenchFixtures.offlineDemoContextSnapshot(session.id, session.agent, session.modelId.ifBlank { null })
        } else if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE) {
            WorkbenchModels.fixtureContextSnapshot(effectiveScenario, session.modelId.ifBlank { null })
        } else null
        val initTelemetry = if (isOfflineDemo) {
            WorkbenchFixtures.offlineDemoTelemetry(session.id, session.agent, session.modelId.ifBlank { null }, appContext)
        } else if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE) {
            SessionTelemetryModels.fixtureTelemetry(effectiveScenario, session.id, session.agent, session.modelId.ifBlank { null })
        } else null
        val initModelSettings = if (isOfflineDemo && SessionCapabilities.supportsModelSettings(session.capabilities)) {
            WorkbenchFixtures.offlineDemoModelSettings(session.id, session.agent, appContext)
        } else if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE && SessionCapabilities.supportsModelSettings(session.capabilities)) {
            WorkbenchModels.fixtureModelSettings(effectiveScenario, session.id)
        } else null
        val initPlan = if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE && session.status == "running") {
            WorkbenchModels.fixturePlanSteps()
        } else emptyList()
        val sessionIsActive = session.status in setOf("running", "streaming", "waiting")
        val initProgress = if (isOfflineDemo) {
            WorkbenchFixtures.offlineDemoRunProgress(session.id, appContext)
        } else if (effectiveScenario != WorkbenchModels.FixtureScenario.LIVE && session.status == "running") {
            RunProgressModels.fixtureProgress(session.agent)
        } else if (sessionIsActive && (session.runHeadline.isNotBlank() || session.turnStartedAt.isNotBlank())) {
            RunProgressModels.RunProgressSnapshot(
                schemaVersion = 2,
                platform = session.agent,
                turnId = session.currentTurnId.orEmpty(),
                status = session.status,
                turnStartedAt = session.turnStartedAt,
                headline = session.runHeadline
            )
        } else null
        val initQueuedOps = if (isOfflineDemo) getOrInitOfflineDemoQueuedOps(session.id) else emptyList()
        val initTools = initProgress?.activities ?: emptyList()
        val parsedSessionGoal = resolveIncomingSessionGoalField(
            snapshotObj = session.raw,
            progressObj = null,
            refreshed = session
        )
        val parsedSessionPastGoals = resolveIncomingSessionPastGoalsField(
            snapshotObj = session.raw,
            progressObj = null,
            refreshed = session
        )
        val initSessionGoal = mergeSessionGoal(
            current = curState.sessionGoal,
            incoming = parsedSessionGoal.goal ?: initProgress?.goal?.takeIf { it.isLongGoal },
            hasGoalField = parsedSessionGoal.present || initProgress?.goal?.isLongGoal == true,
            sessionChanged = prevSid != session.id,
            incomingPastGoals = parsedSessionPastGoals.pastGoals.ifEmpty { initProgress?.pastGoals.orEmpty() }
        )
        val initSessionPastGoals = mergeSessionPastGoals(
            current = curState.sessionPastGoals,
            incoming = parsedSessionPastGoals.pastGoals.ifEmpty { initProgress?.pastGoals.orEmpty() },
            hasPastGoalsField = parsedSessionPastGoals.present || !initProgress?.pastGoals.isNullOrEmpty(),
            previousGoal = curState.sessionGoal,
            nextGoal = initSessionGoal,
            sessionChanged = prevSid != session.id
        )

        val initialDraft = curState.activeDraft
            .takeIf { it.sessionId == session.id }
            ?: WorkbenchModels.SessionDraft(sessionId = session.id)

        val initialSendState = resolveInitialSessionSendState(session)
        val initSendModes = initialSendState.sendModes
        val initTurnId = initialSendState.turnId
        state.update {
            val prevActiveSid = it.activeSession?.id
            val nextAttachmentsBySession = if (!prevActiveSid.isNullOrBlank()) {
                if (it.pendingAttachments.isEmpty()) it.pendingAttachmentsBySession - prevActiveSid
                else it.pendingAttachmentsBySession + (prevActiveSid to it.pendingAttachments)
            } else {
                it.pendingAttachmentsBySession
            }
            val restoredAttachments = nextAttachmentsBySession[session.id].orEmpty()
            it.copy(
                activeSession = session,
                currentTurnId = initTurnId,
                liveSteerAvailable = isOfflineDemo && session.status in setOf("running", "streaming") && initSendModes?.immediate?.available == true,
                liveSendModes = initSendModes,
                activeDraft = initialDraft,
                steerConflict = null,
                fridgeSheetOpen = false,
                mapData = mapData,
                remoteOutline = null,
                outlineLoading = false,
                modelSettings = initModelSettings,
                modelSettingsLoading = false,
                modelSettingsSaving = false,
                modelSettingsConflict = null,
                modelSettingsError = null,
                accountQuota = initAccount,
                sessionContext = initContext,
                sessionTelemetry = initTelemetry,
                sessionTelemetryLoading = false,
                sessionTelemetryLoadingMore = false,
                sessionTelemetryError = null,
                sessionTelemetryAgentScope = "all",
                chatStatus = session.status,
                chatStatusExtra = when {
                    isOfflineDemo -> localized.getString(R.string.demo_chat_status_badge)
                    isFixtureSession -> "联调示例"
                    else -> "同步中…"
                },
                streamCursorStatus = when {
                    isOfflineDemo -> localized.getString(R.string.demo_chat_stream_ready)
                    isFixtureSession -> "示例流就绪"
                    else -> ""
                },
                streamCursorNotice = StreamCursorNoticeKind.NONE,
                liveTools = initTools,
                planSteps = initProgress?.steps?.map { s -> WorkbenchModels.PlanStepItem(s.id, s.title, s.status) } ?: initPlan,
                runProgress = initProgress,
                lastCompletedRunProgress = null,
                scheduledTasks = null,
                sessionGoal = initSessionGoal,
                sessionCanClearGoal = session.canClearGoal,
                clearingSessionGoal = false,
                sessionPastGoals = initSessionPastGoals,
                pendingAttachments = restoredAttachments,
                pendingAttachmentsBySession = nextAttachmentsBySession,
                queuedOperations = initQueuedOps,
                hasOlderMessages = false,
                loadingHistory = !isFixtureSession,
                loadingHistoryHint = if (!isFixtureSession) "正在载入最新对话…" else "",
                chatMessageSearch = ChatRemoteSearchState(sessionId = session.id),
                chatOpenNonce = it.chatOpenNonce + 1L,
                telemetryLabel = PocketHttp.effectiveNetworkRttMs().let { r -> if (r > 0) "⚡ ${r}ms" else "⚡" }
            )
        }

        scope.launch(Dispatchers.IO) {
            if (prevMessagesSnapshot != null && !WorkbenchFixtures.isOfflineDemoSessionId(prevSid)) {
                history.writeActiveMessagesSnapshot(prevMessagesSnapshot)
            }
            if (persistWorkbenchActiveSession && !isOfflineDemo && history.chatGeneration.get() == openChatGen) {
                runCatching { store.put("active_session_id", session.id) }
            }

            fun isOpenStillCurrent(): Boolean =
                openChatGen == history.chatGeneration.get() &&
                    openConnGen == directory.currentConnectionGeneration() &&
                    state.value.activeSession?.id == session.id

            // A local draft belongs to the open session even while the connection or history refreshes.
            val savedDraft = loadDraft(session.id)
            state.update { st ->
                if (openChatGen == history.chatGeneration.get() && st.activeSession?.id == session.id &&
                    st.activeDraft == initialDraft && savedDraft != initialDraft
                ) st.copy(activeDraft = savedDraft) else st
            }
            if (isFixtureSession || !isOpenStillCurrent()) return@launch

            if (!history.restoreCachedHistory(session, sessionIsActive, isOnline, ::isOpenStillCurrent)) return@launch

            if (!isOpenStillCurrent()) return@launch
            // High-priority parallel sync: kick off context/quota & model settings before waiting on full message history.
            directory.fetchCandidateStatusIfCapable(session)
            if (SessionCapabilities.supportsModelSettings(session.capabilities)) {
                aux.fetchModelSettings(session.id)
            }
            history.fetchSessionMapAndLatestInternal(session.id, openConnGen, openChatGen)
        }
    }

    fun closeChat() {
        val curState = state.value
        val closingSid = curState.activeSession?.id
        val messagesSnapshot = history.snapshotActiveMessagesForPersist(closingSid)
        val progressToSave = curState.runProgress ?: curState.lastCompletedRunProgress
        val progressSavedAtMs = if (!closingSid.isNullOrBlank()) {
            history.progressCache.rememberRunProgressInMemory(closingSid, progressToSave)
        } else null

        val closeChatGen = history.chatGeneration.incrementAndGet()
        history.idleTailReconcileJob?.cancel()
        history.idleTailReconcileJob = null
        history.pendingReconcileJob?.cancel()
        history.pendingReconcileJob = null
        messageSearchJob?.cancel()
        messageSearchJob = null
        history.lastPendingReconcileAtMs.set(0L)
        stopActiveStreamOnly()
        history.hasSyncedCapabilitiesForCurrentChat = false
        history.cursorManager.resetTransientState()
        synchronized(this) {
            history.repairFromTokens = emptyList()
            history.activeEventSourceId = ""
        }
        state.update {
            val prevActiveSid = it.activeSession?.id
            val nextAttachmentsBySession = if (!prevActiveSid.isNullOrBlank()) {
                if (it.pendingAttachments.isEmpty()) it.pendingAttachmentsBySession - prevActiveSid
                else it.pendingAttachmentsBySession + (prevActiveSid to it.pendingAttachments)
            } else {
                it.pendingAttachmentsBySession
            }
            it.copy(
                activeSession = null,
                currentTurnId = "",
                liveSteerAvailable = false,
                liveSendModes = null,
                steerConflict = null,
                landscapeMap = false,
                remoteOutline = null,
                outlineLoading = false,
                modelSettings = null,
                modelSettingsLoading = false,
                modelSettingsSaving = false,
                modelSettingsConflict = null,
                modelSettingsError = null,
                accountQuota = null,
                sessionContext = null,
                sessionTelemetry = null,
                sessionTelemetryLoading = false,
                sessionTelemetryLoadingMore = false,
                sessionTelemetryError = null,
                sessionTelemetryAgentScope = "all",
                planSteps = emptyList(),
                runProgress = null,
                lastCompletedRunProgress = null,
                scheduledTasks = null,
                sessionGoal = null,
                sessionCanClearGoal = false,
                clearingSessionGoal = false,
                sessionPastGoals = emptyList(),
                streamCursorStatus = "",
                streamCursorNotice = StreamCursorNoticeKind.NONE,
                pendingAttachments = emptyList(),
                pendingAttachmentsBySession = nextAttachmentsBySession,
                queuedOperations = emptyList(),
                chatMessageSearch = ChatRemoteSearchState()
            )
        }
        val closingOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(closingSid)
        if (!closingOfflineDemo) {
            scope.launch(Dispatchers.IO) {
                if (messagesSnapshot != null) {
                    history.writeActiveMessagesSnapshot(messagesSnapshot)
                }
                if (!closingSid.isNullOrBlank() && progressSavedAtMs != null) {
                    history.progressCache.writeRunProgressCacheToStore(closingSid, progressToSave, progressSavedAtMs)
                }
                if (persistWorkbenchActiveSession && history.chatGeneration.get() == closeChatGen && state.value.activeSession == null) {
                    runCatching { store.put("active_session_id", "") }
                }
            }
        }
        if (persistWorkbenchActiveSession) directory.refreshDirectory(includeTimeline = true)
    }

    fun loadMessagesAround(messageId: String, onLoaded: (Boolean) -> Unit = {}) {
        val generation = history.chatGeneration.get()
        val connection = directory.currentConnectionGeneration()
        fun sameChat() = generation == history.chatGeneration.get() && connection == directory.currentConnectionGeneration()
        fun found() = synchronized(this) { hasLoadedAnchor(history.activeMessages, messageId) }
        scope.launch {
            val seen = mutableSetOf<String>()
            while (sameChat() && !found()) {
                val cursor = history.nextBeforeCursor ?: break
                if (!seen.add(cursor)) break
                history.loadOlderHistoryPage()?.join() ?: break
            }
            val ready = sameChat() && found()
            if (!ready && sameChat()) showToast("暂时找不到这条消息")
            onLoaded(ready)
        }
    }

    fun refreshSessionSendState(sid: String) {
        history.rereadSessionCapabilities(sid, directory.currentConnectionGeneration(), history.chatGeneration.get())
    }

    fun fetchSessionMapAndLatest(sid: String) {
        prewarm.cancelForForeground()
        history.fetchSessionMapAndLatestInternal(
            sid = sid,
            expectedConnGen = directory.currentConnectionGeneration(),
            expectedChatGen = history.chatGeneration.get()
        )
    }

    /**
     * Triggers at most one source-message refresh for a given (sessionId, mediaId, revision)
     * when a media endpoint responds with 410 MEDIA_GONE or 404 MEDIA_NOT_FOUND, preventing loops.
     */
    fun refreshSourceMessageOnceForMedia(sid: String, refKey: String): Boolean {
        if (sid.isBlank() || refKey.isBlank() || sid.startsWith("fixture:")) return false
        if (state.value.activeSession?.id != sid) return false
        val token = "${history.chatGeneration.get()}|$sid|$refKey"
        if (!mediaRefreshOnceKeys.add(token)) return false
        fetchSessionMapAndLatest(sid)
        return true
    }

    fun loadOlderMessages() {
        prewarm.cancelForForeground()
        history.loadOlderHistoryPage()
    }

    fun searchSessionMessages(rawQuery: String, forceImmediate: Boolean = false) {
        messageSearchJob?.cancel()
        val active = state.value.activeSession ?: return
        val sid = active.id
        val trimmed = rawQuery.trim()
        val prevUnsupported = state.value.chatMessageSearch.takeIf { it.sessionId == sid }?.unsupported == true
        if (trimmed.isEmpty()) {
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(chatMessageSearch = ChatRemoteSearchState(sessionId = sid, unsupported = prevUnsupported))
                } else it
            }
            return
        }
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            val demoSnapshot = synchronized(this) { history.activeMessages.toList() }
            val result = WorkbenchFixtures.offlineDemoSearchMessages(
                sessionId = sid,
                query = trimmed,
                limit = 30,
                context = appContext,
                extraMessages = demoSnapshot
            )
            state.update {
                if (it.activeSession?.id == sid) it.copy(chatMessageSearch = result) else it
            }
            return
        }
        if (sid.startsWith("fixture:") || !state.value.connMeta.online || state.value.connMeta.stale) {
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        chatMessageSearch = ChatRemoteSearchState(
                            sessionId = sid,
                            query = trimmed,
                            loading = false,
                            unsupported = prevUnsupported
                        )
                    )
                } else it
            }
            return
        }
        if (prevUnsupported) return
        if (!forceImmediate && trimmed.length < 2) {
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(chatMessageSearch = ChatRemoteSearchState(sessionId = sid, query = trimmed))
                } else it
            }
            return
        }
        val chatGen = history.chatGeneration.get()
        val connGen = directory.currentConnectionGeneration()
        state.update {
            if (it.activeSession?.id == sid) {
                it.copy(
                    chatMessageSearch = ChatRemoteSearchState(
                        sessionId = sid,
                        query = trimmed,
                        loading = true
                    )
                )
            } else it
        }
        messageSearchJob = scope.launch(Dispatchers.IO) {
            try {
                if (!forceImmediate) delay(350L)
                if (chatGen != history.chatGeneration.get() ||
                    connGen != directory.currentConnectionGeneration() ||
                    state.value.activeSession?.id != sid
                ) return@launch
                val encodedSid = URLEncoder.encode(sid, "UTF-8")
                val encodedQ = URLEncoder.encode(trimmed, "UTF-8")
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/agents/sessions/$encodedSid/messages/search?q=$encodedQ&limit=30",
                    null
                )
                if (chatGen != history.chatGeneration.get() ||
                    connGen != directory.currentConnectionGeneration() ||
                    state.value.activeSession?.id != sid
                ) return@launch
                val parsed = ChatMessageSearchEngine.parseRemoteSearchResponse(
                    json = res,
                    fallbackSessionId = sid,
                    fallbackQuery = trimmed
                )
                state.update { st ->
                    if (chatGen == history.chatGeneration.get() &&
                        connGen == directory.currentConnectionGeneration() &&
                        st.activeSession?.id == sid
                    ) {
                        st.copy(chatMessageSearch = parsed)
                    } else st
                }
            } catch (e: CancellationException) {
                throw e
            } catch (ae: PocketHttp.ApiError) {
                val is404 = ae.status == 404
                state.update { st ->
                    if (chatGen == history.chatGeneration.get() &&
                        connGen == directory.currentConnectionGeneration() &&
                        st.activeSession?.id == sid
                    ) {
                        st.copy(
                            chatMessageSearch = ChatRemoteSearchState(
                                sessionId = sid,
                                query = trimmed,
                                loading = false,
                                unsupported = is404
                            )
                        )
                    } else st
                }
            } catch (_: Exception) {
                state.update { st ->
                    if (chatGen == history.chatGeneration.get() &&
                        connGen == directory.currentConnectionGeneration() &&
                        st.activeSession?.id == sid
                    ) {
                        st.copy(
                            chatMessageSearch = ChatRemoteSearchState(
                                sessionId = sid,
                                query = trimmed,
                                loading = false
                            )
                        )
                    } else st
                }
            }
        }
    }

    fun resumeStreamIfActive() {
        if (!appInForeground) return
        if (persistWorkbenchActiveSession) {
            updates.clearInstallPermissionFlagIfGranted()
            updates.checkIfDue(minIntervalMs = 15_000L)
        }
        val session = state.value.activeSession
        if (session != null) {
            val sid = session.id
            if (sid.startsWith("fixture:")) return
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val wasBackgroundedMs = lastBackgroundDurationMs
            lastBackgroundDurationMs = 0L
            val (streamAlreadyLive, sseSilenceMs) = synchronized(streamLock) {
                val handle = activeStreamHandle
                val live = activeStreamSessionId == sid &&
                    handle?.isClosed == false &&
                    streamStopFlag?.get() == false
                live to (handle?.lastActivityAgeMs(nowElapsed) ?: Long.MAX_VALUE)
            }
            val curState = state.value
            val isOfflineOrStale = !curState.offlineDemoMode &&
                curState.fixtureScenario != WorkbenchModels.FixtureScenario.OFFLINE_STALE &&
                (!curState.connMeta.online || curState.connMeta.stale)
            val hasStreamNotice = curState.streamCursorNotice != StreamCursorNoticeKind.NONE
            if (!shouldForceForegroundSyncOnResume(
                    streamAlreadyLive = streamAlreadyLive,
                    isOfflineOrStale = isOfflineOrStale,
                    hasStreamNotice = hasStreamNotice,
                    wasBackgroundedMs = wasBackgroundedMs,
                    sseSilenceMs = sseSilenceMs,
                )
            ) {
                // A stream that kept delivering bytes while Android showed another activity can continue
                // from its current cursor. A long silence or background visit with no bytes still catches up.
                return
            }
            val showReconnectingBeforeProbe = shouldShowReconnectingBeforeResumeProbe(
                isOfflineOrStale = isOfflineOrStale,
                hasStreamNotice = hasStreamNotice,
            )
            if (streamAlreadyLive) {
                AppLogManager.log(
                    "net_conn",
                    "resumeStream_fast_catchup sid=$sid bgMs=$wasBackgroundedMs sseSilenceMs=$sseSilenceMs"
                )
                stopActiveStreamOnly()
            }
            if (isOfflineOrStale) {
                PocketHttp.clearRouteCooldowns()
                AppLogManager.log(
                    "net_conn",
                    "resumeStream_recover_offline sid=$sid live=$streamAlreadyLive notice=$hasStreamNotice"
                )
            }
            prewarm.cancelForForeground()
            directory.bumpConnectionGeneration()
            lastForegroundSyncSid = sid
            lastForegroundSyncElapsedMs = nowElapsed
            if (isOfflineOrStale && persistWorkbenchActiveSession) {
                directory.refreshDirectory(includeTimeline = true)
            }
            val connGen = directory.currentConnectionGeneration()
            val chatGen = history.chatGeneration.get()
            if (showReconnectingBeforeProbe) {
                val reconnectText = appContext.localizedString(R.string.chat_stream_reconnecting)
                state.update {
                    if (it.activeSession?.id == sid) {
                        it.copy(
                            loadingHistory = false,
                            loadingHistoryHint = "",
                            streamCursorStatus = reconnectText,
                            streamCursorNotice = StreamCursorNoticeKind.RECONNECTING
                        )
                    } else it
                }
            }
            scope.launch(Dispatchers.IO) {
                fun current() = chatGen == history.chatGeneration.get() &&
                    connGen == directory.currentConnectionGeneration() && state.value.activeSession?.id == sid
                if (!current()) return@launch
                if (synchronized(this@SessionHistoryController) { history.activeMessages.isEmpty() }) {
                    val conn = state.value.connMeta
                    if (!history.restoreCachedHistory(session, session.status in setOf("running", "streaming", "waiting"),
                            conn.online && !conn.stale, ::current)) return@launch
                }
                // Fetch the latest message page immediately over a fresh socket (non-destructive merge via historyRefreshPage)
                // and attach SSE right after, instead of stalling 10+s waiting on /api/health + SSE replay.
                history.fetchSessionMapAndLatestInternal(sid, connGen, chatGen)
            }
        } else {
            directory.bumpConnectionGeneration()
            if (persistWorkbenchActiveSession) directory.refreshDirectory(includeTimeline = true)
        }
    }

    private fun detachActiveStreamLocked(): PocketStreamClient.StreamHandle? {
        streamStopFlag?.set(true)
        streamStopFlag = null
        activeStreamSessionId = null
        val handleToClose = activeStreamHandle
        activeStreamHandle = null
        return handleToClose
    }

    private fun stopActiveStreamOnly() {
        val handleToClose = synchronized(streamLock) {
            detachActiveStreamLocked()
        }
        handleToClose?.close()
    }

    fun stopStream() {
        prewarm.cancelForForeground()
        val handleToClose = synchronized(streamLock) {
            directory.bumpConnectionGeneration()
            detachActiveStreamLocked()
        }
        handleToClose?.close()
    }

    fun onConnectionChanged() {
        prewarm.reset()
        stopActiveStreamOnly()
        state.update { it.copy(scheduledTasks = null) }
        history.hasSyncedCapabilitiesForCurrentChat = false
        history.cursorManager.resetTransientState()
        if (!appInForeground) return
        val activeSession = state.value.activeSession
        val sid = activeSession?.id
        val previousScope = synchronized(this) { history.activeCursorScope }
        if (!sid.isNullOrBlank() && !sid.startsWith("fixture:")) {
            val reconnectText = appContext.localizedString(R.string.chat_stream_route_reconnecting)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        chatStatusExtra = reconnectText,
                        streamCursorStatus = reconnectText,
                        streamCursorNotice = StreamCursorNoticeKind.RECONNECTING
                    )
                } else it
            }
            val connGen = directory.currentConnectionGeneration()
            val chatGen = history.chatGeneration.get()
            reconnectWithSnapshotFallback(sid, connGen, chatGen, previousScope)
            if (SessionCapabilities.supportsModelSettings(activeSession.capabilities)) {
                aux.fetchModelSettings(sid)
            }
            directory.fetchCandidateStatusIfCapable(activeSession)
        }
    }

    private fun reconnectWithSnapshotFallback(sid: String, connGen: Long, chatGen: Long, previousScope: String) {
        if (!appInForeground) return
        scope.launch(Dispatchers.IO) {
            if (!appInForeground) return@launch
            // A saved address may now lead to another gateway; use fast fresh-socket probe (<=2.5s).
            val gatewayId = if (previousScope.startsWith("gw:")) {
                PocketHttp.probeGatewayIdFast(appContext, store)
            } else null
            if (!appInForeground ||
                connGen != directory.currentConnectionGeneration() ||
                chatGen != history.chatGeneration.get() ||
                state.value.activeSession?.id != sid
            ) return@launch
            val canResume = synchronized(this@SessionHistoryController) {
                history.activeCursorScope == previousScope && history.cursorManager.canResumeOnGateway(previousScope, gatewayId, history.latestEventId)
            }
            if (canResume) {
                // The first successful SSE connection refreshes capabilities and queued operations.
                history.hasSyncedCapabilitiesForCurrentChat = false
                startStream(sid, connGen, chatGen, previousScope)
            } else history.fetchSessionMapAndLatestInternal(sid, connGen, chatGen)
        }
    }

    private fun startStream(
        sid: String,
        expectedConnGen: Long = directory.currentConnectionGeneration(),
        expectedChatGen: Long = history.chatGeneration.get(),
        cursorScope: String = directory.connectionScopeId()
    ) {
        if (!appInForeground) return
        val accountGeneration = directory.accountConnectionGeneration
        var previousHandle: PocketStreamClient.StreamHandle? = null
        val installed = synchronized(streamLock) {
            if (!canInstallStream(
                    appInForeground = appInForeground,
                    expectedConnGen = expectedConnGen,
                    currentConnGen = directory.currentConnectionGeneration(),
                    expectedChatGen = expectedChatGen,
                    currentChatGen = history.chatGeneration.get(),
                    activeSessionId = state.value.activeSession?.id,
                    targetSessionId = sid
                )
            ) {
                return
            }
            previousHandle = detachActiveStreamLocked()
            val stop = AtomicBoolean(false)
            val handle = PocketStreamClient.StreamHandle(stop)
            streamStopFlag = stop
            activeStreamHandle = handle
            activeStreamSessionId = sid
            handle to stop
        }
        previousHandle?.close()
        val handle = installed.first
        val stop = installed.second
        val onlineRecoveryTriggered = AtomicBoolean(false)
        val snapshotCatchupTriggered = AtomicBoolean(false)
        var streamScopeId = cursorScope
        val repairSnapshot: List<String>
        val initialSourceId: String
        val initialCursor: String
        synchronized(this) {
            if (history.activeCursorScope != streamScopeId) {
                history.latestEventId = ""
                history.activeEventSourceId = ""
                history.repairFromTokens = emptyList()
            }
            history.activeCursorScope = streamScopeId
            repairSnapshot = history.repairFromTokens.toList()
            val storedSource = history.cursorManager.loadLastSource(streamScopeId, sid)
            initialSourceId = history.activeEventSourceId.ifBlank { storedSource }
            history.activeEventSourceId = initialSourceId
            initialCursor = history.latestEventId.ifBlank {
                history.cursorManager.loadCursor(streamScopeId, initialSourceId, sid)
            }
            if (initialCursor.isNotBlank()) {
                history.latestEventId = initialCursor
            }
        }
        fun isStreamCurrent(): Boolean =
            (appInForeground || backgroundGraceActive) &&
                !stop.get() &&
                !handle.isClosed &&
                expectedConnGen == directory.currentConnectionGeneration() &&
                expectedChatGen == history.chatGeneration.get() &&
                state.value.activeSession?.id == sid

        fun markOnlineFromLiveStream(channel: String = "") {
            if (!isStreamCurrent()) return
            val cur = state.value
            if (cur.offlineDemoMode || cur.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) return
            if (cur.connMeta.online && !cur.connMeta.stale) return
            val resolvedVia = channel.ifBlank {
                store.get("last_good_channel", "").ifBlank { cur.connMeta.via.ifBlank { "lan" } }
            }
            val recovered = PocketModels.ConnectionMeta().apply {
                online = true
                stale = false
                via = resolvedVia
                observedAt = PocketModels.nowIsoUtc()
            }
            AppLogManager.log("net_conn", "sse_recovered_online sid=$sid via=$resolvedVia")
            state.update {
                if (!isStreamCurrent()) return@update it
                if (it.offlineDemoMode || it.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) return@update it
                it.copy(connMeta = recovered)
            }
        }

        fun maybeRecoverOnline(channel: String = "") {
            if (expectedConnGen != directory.currentConnectionGeneration() ||
                expectedChatGen != history.chatGeneration.get()
            ) {
                return
            }
            val wasOffline = !state.value.connMeta.online || state.value.connMeta.stale
            markOnlineFromLiveStream(channel)
            if (shouldRecoverOnlineOnSse(
                    isStopped = stop.get() || handle.isClosed,
                    isOnline = !wasOffline,
                    activeSessionId = state.value.activeSession?.id,
                    streamSessionId = sid,
                    streamAccountGeneration = accountGeneration,
                    currentAccountGeneration = directory.accountConnectionGeneration,
                    recoveryTriggered = onlineRecoveryTriggered
                )
            ) {
                if (persistWorkbenchActiveSession) {
                    directory.refreshDirectory(includeTimeline = true)
                } else {
                    refreshDirectoryAfterChatUpdate()
                }
            }
        }

        fun triggerSourceMismatchRecovery(effectiveSourceId: String) {
            synchronized(this@SessionHistoryController) {
                history.activeEventSourceId = effectiveSourceId
                history.latestEventId = ""
            }
            handle.close()
            if (expectedConnGen != directory.currentConnectionGeneration() ||
                expectedChatGen != history.chatGeneration.get() ||
                state.value.activeSession?.id != sid
            ) {
                return
            }
            val decision = history.cursorManager.onHttp410(
                scopeId = streamScopeId,
                sessionId = sid,
                activeSourceId = effectiveSourceId,
                serverSourceId = effectiveSourceId,
                nowMs = System.currentTimeMillis()
            )
            val statusLine = appContext.localizedString(
                if (decision.shouldRefreshSnapshot) R.string.chat_stream_event_source_syncing
                else R.string.chat_stream_pull_to_sync
            )
            val noticeKind = if (decision.shouldRefreshSnapshot) {
                StreamCursorNoticeKind.EVENT_SOURCE_CHANGED
            } else {
                StreamCursorNoticeKind.MANUAL_REFRESH_REQUIRED
            }
            state.update {
                if (expectedConnGen == directory.currentConnectionGeneration() &&
                    expectedChatGen == history.chatGeneration.get() &&
                    it.activeSession?.id == sid
                ) {
                    it.copy(
                        chatStatusExtra = statusLine,
                        streamCursorStatus = statusLine,
                        streamCursorNotice = noticeKind
                    )
                } else it
            }
            if (decision.shouldRefreshSnapshot) {
                history.fetchSessionMapAndLatestInternal(sid, expectedConnGen, expectedChatGen)
            }
        }

        val events = SessionStreamEventProcessor(
            history, sid, expectedConnGen, expectedChatGen, accountGeneration,
            streamScopeId = { streamScopeId }, isStreamCurrent = ::isStreamCurrent
        )
        events.refreshScheduledTasks()
        scope.launch(Dispatchers.IO) {
            if (!isStreamCurrent()) return@launch
            val encoded = URLEncoder.encode(sid, "UTF-8")
            PocketStreamClient.streamSession(appContext, store, encoded, initialCursor, repairSnapshot, handle, object : PocketStreamClient.SseListener {
                override fun onGatewayObserved(gatewayId: String, endpoint: PocketHttp.Endpoint) {
                    if (!isStreamCurrent()) return
                    val observedScope = WorkbenchDirectoryController.buildConnectionScopeId(
                        gatewayId = gatewayId, lastGoodChannel = endpoint.channel, lastGoodBase = endpoint.baseUrl
                    )
                    if (observedScope == streamScopeId) return
                    streamScopeId = observedScope
                    synchronized(this@SessionHistoryController) {
                        history.activeCursorScope = observedScope
                        history.repairFromTokens = emptyList()
                    }
                    triggerSourceMismatchRecovery(CursorStoreKey.DEFAULT_SOURCE_ID)
                }

                override fun onConnected(isReconnect: Boolean, eventSourceId: String, channel: String) {
                    if (!isStreamCurrent()) return
                    val currentExpectedSource = synchronized(this@SessionHistoryController) { history.activeEventSourceId }
                    val sourceCheck = history.cursorManager.onSourceObserved(
                        scopeId = streamScopeId,
                        sessionId = sid,
                        sentCursor = history.latestEventId,
                        expectedSourceId = currentExpectedSource,
                        observedSourceId = eventSourceId
                    )
                    if (sourceCheck.mismatched) {
                        triggerSourceMismatchRecovery(sourceCheck.effectiveSourceId)
                        return
                    }
                    synchronized(this@SessionHistoryController) {
                        history.activeEventSourceId = sourceCheck.effectiveSourceId
                        if (history.messageGatewayScope == streamScopeId &&
                            history.messageEventSourceId == CursorStoreKey.DEFAULT_SOURCE_ID) {
                            history.messageEventSourceId = sourceCheck.effectiveSourceId
                        }
                        if (history.latestEventId.isNotEmpty()) {
                            history.cursorManager.saveCursor(streamScopeId, sourceCheck.effectiveSourceId, sid, history.latestEventId)
                        }
                    }
                    val needsSnapshotCatchup = !history.hasSyncedCapabilitiesForCurrentChat &&
                        snapshotCatchupTriggered.compareAndSet(false, true)
                    maybeRecoverOnline(channel)
                    if (isReconnect) events.refreshScheduledTasks()
                    val needCapabilityReread = isReconnect ||
                        !history.hasSyncedCapabilitiesForCurrentChat ||
                        !state.value.connMeta.online ||
                        state.value.connMeta.stale
                    if (needsSnapshotCatchup) {
                        history.fetchSessionMapAndLatestInternal(sid, expectedConnGen, expectedChatGen)
                    } else if (needCapabilityReread) {
                        history.rereadSessionCapabilities(sid, expectedConnGen, expectedChatGen)
                    }
                }

                override fun onActivity(elapsedRealtimeMs: Long, channel: String) {
                    if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return
                    directory.recordChatStreamActivity(sid, expectedConnGen, elapsedRealtimeMs)
                    maybeRecoverOnline(channel)
                }

                override fun onEvent(eventType: String, id: String, payload: JSONObject) {
                    if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return
                    val payloadSource = payload.optString("eventSourceId", "").trim()
                    if (payloadSource.isNotEmpty()) {
                        val currentExpectedSource = synchronized(this@SessionHistoryController) { history.activeEventSourceId }
                        val check = history.cursorManager.onSourceObserved(
                            scopeId = streamScopeId,
                            sessionId = sid,
                            sentCursor = history.latestEventId,
                            expectedSourceId = currentExpectedSource,
                            observedSourceId = payloadSource
                        )
                        if (check.mismatched) {
                            triggerSourceMismatchRecovery(check.effectiveSourceId)
                            return
                        }
                        synchronized(this@SessionHistoryController) {
                            history.activeEventSourceId = check.effectiveSourceId
                        }
                    }
                    val dedupKey = if (id.isNotEmpty()) {
                        if (eventType == "message" || eventType == "messageCorrection") {
                            val mid = payload.optString("id", "")
                            val tLen = payload.optString("text", "").length
                            val mst = payload.optString("status", "")
                            val metaObj = payload.optJSONObject("meta")
                            val thLen = metaObj?.optString("thoughts", "")?.length ?: 0
                            val thStr = if (metaObj?.optBoolean("thoughtsStreaming", false) == true) "1" else "0"
                            val qaHash = metaObj?.optJSONObject("questionAnswer")?.toString()?.hashCode() ?: 0
                            val richHash = payload.optJSONArray("richRefs")?.toString()?.hashCode() ?: 0
                            "${ScopedSseCursorManager.buildEventDedupKey(eventType, id)}|$mid|$tLen|$mst|$thLen|$thStr|$qaHash|$richHash"
                        } else {
                            ScopedSseCursorManager.buildEventDedupKey(eventType, id)
                        }
                    } else ""
                    if (dedupKey.isNotEmpty() && !history.cursorManager.recordEventIdIfNew(dedupKey)) {
                        return
                    }
                    history.cursorManager.recordHealthyEvent()
                    maybeRecoverOnline()
                    if (state.value.streamCursorNotice != StreamCursorNoticeKind.NONE) {
                        val connectedText = appContext.localizedString(R.string.chat_stream_connected)
                        state.update {
                            if (!isStreamCurrent()) return@update it
                            it.copy(
                                chatStatusExtra = connectedText,
                                streamCursorStatus = connectedText,
                                streamCursorNotice = StreamCursorNoticeKind.NONE
                            )
                        }
                    }
                    if (id.isNotEmpty()) {
                        val effectiveSource = synchronized(this@SessionHistoryController) {
                            history.latestEventId = id
                            history.activeEventSourceId
                        }
                        history.cursorManager.saveCursor(streamScopeId, effectiveSource, sid, id)
                    }
                    events.process(eventType, payload)
                }

                override fun onHttpStatusReset(httpStatus: Int, newLatestId: String, serverSourceId: String): Boolean {
                    return events.reset(newLatestId, serverSourceId)
                }

                override fun onCursorExpired(newLatestId: String) {
                    onHttpStatusReset(200, newLatestId, "")
                }

                override fun onStatus(statusText: String) {
                    if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return
                    val isConnected = statusText == SSE_CONNECTED_STATUS
                    val noticeKind = classifyStreamStatusNotice(statusText)
                    if (noticeKind != StreamCursorNoticeKind.NONE) events.markScheduledTasksStale()
                    val displayStatus = if (isConnected) {
                        appContext.localizedString(R.string.chat_stream_connected)
                    } else if (statusText == SSE_RECONNECTING_STATUS) {
                        appContext.localizedString(R.string.chat_stream_reconnecting)
                    } else {
                        statusText
                    }
                    state.update {
                        if (!isStreamCurrent()) return@update it
                        it.copy(
                            chatStatusExtra = displayStatus,
                            streamCursorStatus = displayStatus,
                            streamCursorNotice = noticeKind
                        )
                    }
                    if (isConnected) {
                        maybeRecoverOnline()
                    }
                }

                override fun onError(message: String) {
                    if (!isStreamCurrent() || accountGeneration != directory.accountConnectionGeneration) return
                    AppLogManager.log("net_conn", "sse_error sid=$sid msg=$message")
                    events.markScheduledTasksStale()
                    state.update {
                        if (!isStreamCurrent()) return@update it
                        it.copy(
                            chatStatusExtra = message,
                            streamCursorStatus = message,
                            streamCursorNotice = StreamCursorNoticeKind.STREAM_ERROR
                        )
                    }
                }
            })
        }
    }

    @Synchronized
    fun lastFormalMessageId(sid: String): String? {
        if (state.value.activeSession?.id != sid) return null
        return history.activeMessages.lastOrNull {
            val id = it.optString("id")
            id.isNotBlank() && !id.startsWith("pending-") &&
                !MessageReconcile.isLocalOptimistic(id, it.optString("operationId"), it.optString("status"), it.optString("receiptState"))
        }?.optString("id")
    }

    @Synchronized
    fun upsertMessage(msg: JSONObject, sessionId: String? = null) {
        history.upsertMessageLocked(msg, sessionId)
    }

    @Synchronized
    fun reconcileSendResponse(
        opId: String,
        sid: String,
        realId: String,
        rState: String,
        serverRef: String,
        optimistic: JSONObject,
        chatStatusAtSend: String = state.value.chatStatus
    ): Boolean =
        history.reconcileSendResponseLocked(opId, sid, realId, rState, serverRef, optimistic, chatStatusAtSend)

    companion object {
        internal fun shouldMoveToQueuedTray(
            receiptState: String,
            chatStatus: String,
            waitReason: String = "",
            waitingAhead: String = ""
        ): Boolean = SessionPendingReconciler.shouldMoveToQueuedTray(receiptState, chatStatus, waitReason, waitingAhead)

        internal data class SendReconcileOutcome(
            val movedToQueuedTray: Boolean,
            val persistedState: String,
            val queuedOperations: List<QueuedOperationItem>
        )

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
        ): SendReconcileOutcome = SessionPendingReconciler.reconcileSendResponseInMemory(
            messages, queuedOperations, opId, realId, rState, serverRef, optimistic, chatStatusAtSend, sigOf
        )

        internal fun hasLoadedAnchor(messages: List<JSONObject>, messageId: String): Boolean =
            messageId.isNotBlank() && messages.any { it.optString("id") == messageId }

        internal const val BUSY_BACKGROUND_GRACE_MS = 90_000L
        internal const val FOREGROUND_RESUME_SILENT_SKIP_MAX_BG_MS = 1_500L
        internal const val FOREGROUND_RESUME_SSE_FRESH_MS = 26_000L

        internal fun shouldForceForegroundSyncOnResume(
            streamAlreadyLive: Boolean,
            isOfflineOrStale: Boolean,
            hasStreamNotice: Boolean,
            wasBackgroundedMs: Long,
            sseSilenceMs: Long,
        ): Boolean {
            if (!streamAlreadyLive || isOfflineOrStale || hasStreamNotice) return true
            if (sseSilenceMs >= FOREGROUND_RESUME_SSE_FRESH_MS) return true
            return wasBackgroundedMs >= FOREGROUND_RESUME_SILENT_SKIP_MAX_BG_MS && sseSilenceMs >= wasBackgroundedMs
        }
        internal fun shouldShowReconnectingBeforeResumeProbe(
            isOfflineOrStale: Boolean,
            hasStreamNotice: Boolean,
        ): Boolean = isOfflineOrStale || hasStreamNotice

        internal fun classifyStreamStatusNotice(statusText: String): StreamCursorNoticeKind {
            val trimmed = statusText.trim()
            if (trimmed.isEmpty() || trimmed == SSE_CONNECTED_STATUS) {
                return StreamCursorNoticeKind.NONE
            }
            if (trimmed == SSE_RECONNECTING_STATUS ||
                trimmed.contains("重连") ||
                trimmed.contains("reconnect", ignoreCase = true)
            ) {
                return StreamCursorNoticeKind.RECONNECTING
            }
            return StreamCursorNoticeKind.NONE
        }

        internal const val SSE_CONNECTED_STATUS = "已实时连接"
        internal const val SSE_RECONNECTING_STATUS = "实时更新重连中…"
        internal const val RUN_PROGRESS_CACHE_MAX_ENTRIES = 24
        internal const val RUN_PROGRESS_CACHE_MAX_AGE_MS = 30L * 60L * 1000L

        internal fun canInstallStream(
            appInForeground: Boolean,
            expectedConnGen: Long,
            currentConnGen: Long,
            expectedChatGen: Long,
            currentChatGen: Long,
            activeSessionId: String?,
            targetSessionId: String
        ): Boolean = appInForeground &&
            expectedConnGen == currentConnGen &&
            expectedChatGen == currentChatGen &&
            activeSessionId == targetSessionId

        internal fun shouldRecoverOnlineOnSse(
            isStopped: Boolean,
            isOnline: Boolean,
            activeSessionId: String?,
            streamSessionId: String,
            streamAccountGeneration: Int,
            currentAccountGeneration: Int,
            recoveryTriggered: AtomicBoolean
        ): Boolean {
            if (isStopped || isOnline) return false
            if (activeSessionId != streamSessionId) return false
            if (streamAccountGeneration != currentAccountGeneration) return false
            return recoveryTriggered.compareAndSet(false, true)
        }
    }
}
