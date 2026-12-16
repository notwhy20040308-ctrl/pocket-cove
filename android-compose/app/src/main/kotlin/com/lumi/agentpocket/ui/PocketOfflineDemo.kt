package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class PocketOfflineDemo(
    private val appContext: Context,
    private val store: PocketStore,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val scope: CoroutineScope,
    private val prefDispatcher: CoroutineDispatcher,
    private val history: SessionHistoryController,
    private val sender: SessionSendController,
    private val slashCommands: SlashCommandController,
    private val directory: WorkbenchDirectoryController,
    private val pendingInteractions: PendingInteractionsController,
    private val offlineDemoEntitySeq: AtomicInteger,
    private val enterChat: (PocketModels.SessionItem) -> Unit,
    private val showToast: (String) -> Unit,
) {
    private var preDemoProjectHub: BacklogModels.ProjectHubState? = null
    private val autoEnabledDemoHandleKeys = Collections.synchronizedSet(HashSet<String>())
    private var archivedRestoreObserverJob: Job? = null

    private fun observeOfflineDemoArchivedRestores() {
        archivedRestoreObserverJob?.cancel()
        archivedRestoreObserverJob = scope.launch {
            OfflineDemoArchivedSessionStore.shared.restoredSessions.collect { restored ->
                if (restored.isEmpty()) return@collect
                state.update { st ->
                    if (!st.offlineDemoMode) {
                        st
                    } else {
                        val existingIds = st.sessions.mapTo(HashSet(st.sessions.size)) { it.id }
                        val toAdd = restored.filter { it.id !in existingIds }
                        if (toAdd.isEmpty()) {
                            st
                        } else {
                            val nextSessions = toAdd + st.sessions
                            st.copy(
                                sessions = nextSessions,
                                totalSessionCount = nextSessions.size,
                                projects = WorkbenchFixtures.offlineDemoProjects(nextSessions),
                            )
                        }
                    }
                }
            }
        }
    }

    fun enterOfflineDemo() {
        val wasInDemo = state.value.offlineDemoMode
        if (!wasInDemo) {
            preDemoProjectHub = state.value.projectHub
        }
        OfflineDemoArchivedSessionStore.shared.reset()
        ArchivedSessionsCache.offlineDemoShared.clear()
        observeOfflineDemoArchivedRestores()
        history.clearOfflineDemoConversations()
        sender.clearOfflineDemoDrafts()
        slashCommands.clearOfflineDemoState()
        SubagentInspectorCache.clear()
        enableDemoEdgeHandlesIfUnset()
        val demoPending = WorkbenchFixtures.offlineDemoPendingInteractions(appContext)
        pendingInteractions.enterOfflineDemo(demoPending) { _ ->
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.demo_toast_pending_answered))
        }
        directory.enterOfflineDemo()
        val demoHub = OfflineDemoPackRepository.projectHub(appContext)
        state.update { st ->
            st.copy(
                projectHub = demoHub,
                availableWorkspaces = OfflineDemoPackRepository.demoWorkspaces()
            )
        }
    }

    fun resetOfflineDemo() {
        val demoPending = WorkbenchFixtures.offlineDemoPendingInteractions(appContext)
        val demoHub = OfflineDemoPackRepository.projectHub(appContext)
        directory.resetOfflineDemo(
            onClearDemoState = {
                OfflineDemoArchivedSessionStore.shared.reset()
                ArchivedSessionsCache.offlineDemoShared.clear()
                history.clearOfflineDemoConversations()
                sender.clearOfflineDemoDrafts()
                slashCommands.clearOfflineDemoState()
                SubagentInspectorCache.clear()
                FileDiffEtagCache.clear()
                MarkdownDocEtagCache.clear()
                enableDemoEdgeHandlesIfUnset()
                pendingInteractions.enterOfflineDemo(demoPending) { _ ->
                    val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
                    showToast(localized.getString(R.string.demo_toast_pending_answered))
                }
            },
            onReopenActiveDemoSession = { freshSession ->
                enterChat(freshSession)
            }
        )
        state.update { st ->
            if (st.offlineDemoMode) {
                st.copy(
                    projectHub = demoHub,
                    availableWorkspaces = OfflineDemoPackRepository.demoWorkspaces()
                )
            } else st
        }
    }

    fun exitOfflineDemo() {
        archivedRestoreObserverJob?.cancel()
        archivedRestoreObserverJob = null
        OfflineDemoArchivedSessionStore.shared.reset()
        ArchivedSessionsCache.offlineDemoShared.clear()
        val restoredHub = preDemoProjectHub
        preDemoProjectHub = null
        restoreAutoEnabledDemoEdgeHandles()
        directory.exitOfflineDemo(
            onClearDemoConversations = {
                history.clearOfflineDemoConversations()
                sender.clearOfflineDemoDrafts()
                slashCommands.clearOfflineDemoState()
                SubagentInspectorCache.clear()
                pendingInteractions.exitOfflineDemo()
            }
        )
        if (restoredHub != null) {
            state.update { st -> if (!st.offlineDemoMode) st.copy(projectHub = restoredHub) else st }
        }
    }

    private fun enableDemoEdgeHandlesIfUnset() {
        scope.launch(prefDispatcher) {
            runCatching {
                for (projectKey in OfflineDemoPackRepository.demoProjectHandleKeys()) {
                    val prefKey = "idea_panel_enabled:$projectKey"
                    if (store.get(prefKey, "").isEmpty()) {
                        store.put(prefKey, "1")
                        autoEnabledDemoHandleKeys.add(prefKey)
                    }
                }
            }
        }
    }

    private fun restoreAutoEnabledDemoEdgeHandles() {
        val keys = synchronized(autoEnabledDemoHandleKeys) {
            autoEnabledDemoHandleKeys.toList().also { autoEnabledDemoHandleKeys.clear() }
        }
        if (keys.isEmpty()) return
        scope.launch(prefDispatcher) {
            runCatching {
                for (prefKey in keys) {
                    if (store.get(prefKey, "") == "1") {
                        store.put(prefKey, "")
                    }
                }
            }
        }
    }

    fun stopActiveSession() {
        sender.stopActiveSession()
        val cur = state.value
        if (cur.offlineDemoMode && cur.sessionGoal != null && isServerGoalActive(cur.sessionGoal)) {
            val nowIso = PocketModels.nowIsoUtc()
            val archived = cur.sessionGoal.copy(
                status = "paused",
                updatedAt = nowIso,
                completedAt = nowIso
            )
            state.update { st ->
                if (!st.offlineDemoMode) st
                else st.copy(
                    sessionGoal = null,
                    sessionPastGoals = RunProgressModels.dedupePastGoals(listOf(archived) + st.sessionPastGoals, limit = 5),
                    runProgress = null
                )
            }
        }
    }

    fun handleOfflineDemoSlashExecute(intent: SlashIntent) {
        val st = state.value
        val active = st.activeSession ?: return
        if (!st.offlineDemoMode || active.id != intent.sid) return
        val cmdName = intent.name.trim().lowercase(Locale.ROOT)
        val argsText = intent.body.optJSONObject("args")?.optString("text", "").orEmpty().trim()
        val nowIso = PocketModels.nowIsoUtc()
        val nowMs = System.currentTimeMillis()
        val isZh = OfflineDemoPackRepository.resolveLocaleKey(appContext) == "zh"

        if (cmdName == "goal") {
            val objective = argsText.ifBlank { active.displayTitle }
            val newGoal = RunProgressModels.RunGoal(
                id = "goal-demo-${offlineDemoEntitySeq.incrementAndGet()}",
                title = objective,
                detail = objective,
                status = "active",
                mode = "long_goal",
                startedAt = nowIso,
                updatedAt = nowIso,
                source = "demo_goal"
            )
            val steps = OfflineDemoShowcaseData.newDemoGoalSteps(objective, isZh)
            val previousActive = st.sessionGoal?.takeIf { isServerGoalActive(it) }?.copy(
                status = "completed",
                updatedAt = nowIso,
                completedAt = nowIso
            )
            val nextPast = if (previousActive != null) {
                RunProgressModels.dedupePastGoals(listOf(previousActive) + st.sessionPastGoals, limit = 5)
            } else {
                st.sessionPastGoals
            }
            val nextProgress = (st.runProgress ?: RunProgressModels.RunProgressSnapshot(
                schemaVersion = 2,
                platform = active.agent,
                turnId = "demo-goal-turn-${offlineDemoEntitySeq.incrementAndGet()}",
                status = "running",
                turnStartedAt = nowIso,
                lastEventAt = nowIso,
                updatedAt = nowIso,
                sessionId = active.id
            )).copy(
                status = "running",
                phase = "execution",
                headline = objective,
                focus = steps.firstOrNull { it.isInProgress }?.title ?: objective,
                goal = newGoal,
                pastGoals = nextPast,
                steps = steps,
                updatedAt = nowIso,
                lastEventAt = nowIso,
                hasGoalField = true
            )
            state.update { cur ->
                if (cur.activeSession?.id != active.id) cur
                else cur.copy(
                    chatStatus = "running",
                    sessionGoal = newGoal,
                    sessionPastGoals = nextPast,
                    runProgress = nextProgress,
                    planSteps = steps.map { WorkbenchModels.PlanStepItem(it.id, it.title, it.status) }
                )
            }
            return
        }

        if (cmdName == "compact") {
            state.update { cur ->
                if (cur.activeSession?.id != active.id) cur
                else {
                    val ctx = cur.sessionContext
                    val nextCtx = ctx?.copy(
                        inputTokens = ctx.inputTokens?.let { (it * 65L) / 100L },
                        compactionCount = (ctx.compactionCount ?: 0) + 1,
                        lastCompactedAt = nowIso
                    )
                    cur.copy(sessionContext = nextCtx)
                }
            }
        }

        val userCmdText = if (argsText.isNotEmpty()) "/$cmdName $argsText" else "/$cmdName"
        val replyText = OfflineDemoPackRepository.slashCommandReply(cmdName, argsText, appContext)
        history.appendOfflineDemoMessage(
            active.id,
            JSONObject().apply {
                put("id", "demo-slash-u-${UUID.randomUUID()}")
                put("role", "user")
                put("text", userCmdText)
                put("createdAt", nowIso)
                put("timestampMs", nowMs)
                put("status", "final")
            }
        )
        history.appendOfflineDemoMessage(
            active.id,
            JSONObject().apply {
                put("id", "demo-slash-a-${UUID.randomUUID()}")
                put("role", "assistant")
                put("text", replyText)
                put("createdAt", PocketModels.nowIsoUtc())
                put("timestampMs", System.currentTimeMillis())
                put("status", "final")
            }
        )
        val refreshedMap = history.buildMapData(active.id)
        state.update { cur ->
            if (cur.activeSession?.id != active.id) cur
            else cur.copy(mapData = refreshedMap, justSentNonce = cur.justSentNonce + 1L)
        }
    }

}
