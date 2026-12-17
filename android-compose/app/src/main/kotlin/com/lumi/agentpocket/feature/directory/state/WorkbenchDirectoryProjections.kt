package com.lumi.agentpocket

import com.lumi.agentpocket.core.theme.AppLanguageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

internal fun WorkbenchDirectoryController.performLoadCachedDirectory(
    scenario: WorkbenchModels.FixtureScenario
): WorkbenchDirectoryController.CachedDirectorySnapshot {
    val syncMs = store.sessionsSyncTimestampMs()
    rawSessions = store.cachedSessions()
    lastLoadedSessionsSyncMs = syncMs
    serverTimeline = store.cachedTimeline()
    catalogue = runCatching { JSONObject(store.get("project_catalogue:" + connectionScopeId(), "")) }
        .getOrNull()?.takeIf { it.optBoolean("apmAvailable", true) }
    val parsed = mergeFixtureSessionsIfNeeded(parseSessions(rawSessions), scenario)
    val groups = buildProjects(rawSessions, serverTimeline)
    val cachedAccounts = if (scenario == WorkbenchModels.FixtureScenario.LIVE) {
        loadCachedDirectoryAccounts()
    } else {
        emptyMap()
    }
    return WorkbenchDirectoryController.CachedDirectorySnapshot(
        sessions = parsed,
        projects = groups,
        serverTimelineSupported = serverTimeline?.optJSONArray("projects") != null,
        directoryAccounts = cachedAccounts
    )
}

internal fun WorkbenchDirectoryController.performReloadCachedDirectoryIfNewer() {
    if (state.value.offlineDemoMode) return
    val expectedGeneration = currentConnectionGeneration()
    scope.launch(Dispatchers.IO) {
        val syncMs = store.sessionsSyncTimestampMs()
        if (syncMs <= lastLoadedSessionsSyncMs && rawSessions.length() > 0) return@launch
        val scenario = state.value.fixtureScenario
        val cached = performLoadCachedDirectory(scenario)
        if (currentConnectionGeneration() != expectedGeneration || state.value.offlineDemoMode) return@launch
        if (cached.sessions.isEmpty() && state.value.sessions.isNotEmpty()) return@launch
        state.update { cur ->
            if (cur.offlineDemoMode) cur
            else cur.copy(
                sessions = cached.sessions,
                projects = cached.projects,
                serverTimelineSupported = cached.serverTimelineSupported,
                totalSessionCount = maxOf(cur.totalSessionCount, cached.sessions.size),
                directoryAccounts = if (cur.directoryAccounts.isEmpty() && cached.directoryAccounts.isNotEmpty()) {
                    cached.directoryAccounts
                } else {
                    cur.directoryAccounts
                }
            )
        }
        onDirectoryRefreshed(cached.sessions)
    }
}

internal fun WorkbenchDirectoryController.performMergeFixtureSessionsIfNeeded(
    real: List<PocketModels.SessionItem>,
    scenario: WorkbenchModels.FixtureScenario
): List<PocketModels.SessionItem> {
    if (scenario == WorkbenchModels.FixtureScenario.LIVE) return real
    val fixtures = WorkbenchModels.fixturePartialCapabilitySessions()
    val existingIds = fixtures.map { it.id }.toHashSet()
    return fixtures + real.filterNot { it.id in existingIds }
}

internal fun WorkbenchDirectoryController.performParseSessions(arr: JSONArray): List<PocketModels.SessionItem> {
    val out = ArrayList<PocketModels.SessionItem>(arr.length())
    for (i in 0 until arr.length()) {
        arr.optJSONObject(i)?.let { out.add(PocketModels.parseSession(it, store)) }
    }
    SessionTitleRegistry.update(store.hostId, out)
    return out
}

internal fun WorkbenchDirectoryController.performSyncSessionsArray(list: JSONArray): List<PocketModels.SessionItem> {
    store.saveSessions(list)
    lastLoadedSessionsSyncMs = store.sessionsSyncTimestampMs()
    rawSessions = list
    val parsed = parseSessions(list)
    val groups = buildProjects(list, serverTimeline)
    state.update { it.copy(sessions = parsed, projects = groups) }
    return parsed
}

internal fun WorkbenchDirectoryController.performSearchSessions(rawQuery: String) {
    sessionSearchJob?.cancel()
    val trimmed = rawQuery.trim()
    if (trimmed.isEmpty()) {
        state.update {
            it.copy(
                sessionSearchQuery = "",
                sessionSearchRemoteResults = emptyList(),
                sessionSearchLoading = false
            )
        }
        return
    }
    val current = state.value
    if (current.offlineDemoMode) {
        val demoHits = WorkbenchFixtures.offlineDemoSearchSessions(trimmed, appContext)
        state.update {
            it.copy(
                sessionSearchQuery = rawQuery,
                sessionSearchRemoteResults = demoHits,
                sessionSearchLoading = false
            )
        }
        return
    }
    if (!current.connMeta.online || current.connMeta.stale) {
        state.update {
            it.copy(
                sessionSearchQuery = rawQuery,
                sessionSearchRemoteResults = emptyList(),
                sessionSearchLoading = false
            )
        }
        return
    }
    val connGen = currentConnectionGeneration()
    state.update {
        it.copy(
            sessionSearchQuery = rawQuery,
            sessionSearchLoading = true
        )
    }
    sessionSearchJob = scope.launch(Dispatchers.IO) {
        try {
            delay(280L)
            if (connGen != currentConnectionGeneration() || state.value.sessionSearchQuery.trim() != trimmed) {
                return@launch
            }
            val encodedQ = URLEncoder.encode(trimmed, "UTF-8")
            val res = PocketHttp.request(
                appContext,
                store,
                "GET",
                "/api/agents/sessions?agent=all&limit=100&q=$encodedQ",
                null
            )
            if (connGen != currentConnectionGeneration() || state.value.sessionSearchQuery.trim() != trimmed) {
                return@launch
            }
            val arr = res.optJSONArray("sessions") ?: JSONArray()
            val parsed = parseSessions(arr)
            state.update { st ->
                if (connGen != currentConnectionGeneration() || st.sessionSearchQuery.trim() != trimmed || st.offlineDemoMode) {
                    return@update st
                }
                st.copy(
                    sessionSearchRemoteResults = parsed,
                    sessionSearchLoading = false
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.update { st ->
                if (connGen == currentConnectionGeneration() && st.sessionSearchQuery.trim() == trimmed) {
                    st.copy(sessionSearchRemoteResults = emptyList(), sessionSearchLoading = false)
                } else st
            }
        }
    }
}

internal fun WorkbenchDirectoryController.performFindSessionItem(sid: String): PocketModels.SessionItem? {
    val current = state.value
    current.sessions.firstOrNull { it.id == sid }?.let { return it }
    current.platformSessionsByAgent.values.asSequence().flatten().firstOrNull { it.id == sid }?.let { return it }
    current.sessionSearchRemoteResults.firstOrNull { it.id == sid }?.let { return it }
    val group = current.projects.firstOrNull { g ->
        g.entries.any { it.optString("kind") == "session" && it.optString("sessionId") == sid }
    } ?: return null
    return sessionsForProject(group).firstOrNull { it.id == sid }
}

internal fun WorkbenchDirectoryController.performFindOrBuildSessionItem(sid: String): PocketModels.SessionItem? {
    val trimmed = sid.trim()
    if (trimmed.isEmpty()) return null
    findSessionItem(trimmed)?.let { return it }
    val ag = trimmed.substringBefore(':', missingDelimiterValue = "").lowercase(Locale.ROOT)
    val raw = JSONObject().apply {
        put("id", trimmed)
        put("agent", ag)
        put("title", BacklogModels.shortSessionTag(trimmed).ifBlank { trimmed })
        put("status", "idle")
        put("writable", false)
    }
    return PocketModels.parseSession(raw, store)
}

internal fun WorkbenchDirectoryController.performSessionsForProject(
    group: TimelineModel.ProjectGroup,
    agentFilter: String? = null
): List<PocketModels.SessionItem> {
    val current = state.value
    val latest = current.projects.firstOrNull { it.id == group.id } ?: return emptyList()
    return projectMembers(latest, current.sessions, agentFilter) { PocketModels.parseSession(it, store) }
}

internal fun WorkbenchDirectoryController.performEnterOfflineDemo(notifyToast: Boolean = true) {
    val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
    directoryRefresh.cancel()
    loadMoreSessionsJob?.cancel()
    sessionSearchJob?.cancel()
    val demoSessions = WorkbenchFixtures.offlineDemoSessions(appContext)
    val demoProjects = WorkbenchFixtures.offlineDemoProjects(demoSessions)
    val demoAccounts = WorkbenchFixtures.offlineDemoDirectoryAccounts(appContext)
    val demoStatus = localized.getString(R.string.demo_status_line, demoSessions.size)
    AntigravityGlobalPermissionsStore.setOfflineDemoActive(true)
    state.update { current ->
        if (!current.offlineDemoMode) {
            preDemoSnapshot = capturePreDemoLiveSnapshot(current)
        }
        buildOfflineDemoEnterState(
            current = current,
            demoSessions = demoSessions,
            demoProjects = demoProjects,
            demoAccounts = demoAccounts,
            demoStatusLine = demoStatus
        )
    }
    if (notifyToast) {
        showToast(localized.getString(R.string.demo_toast_entered))
    }
}

internal fun WorkbenchDirectoryController.performResetOfflineDemo(
    onClearDemoState: () -> Unit = {},
    onReopenActiveDemoSession: (PocketModels.SessionItem) -> Unit = {}
) {
    if (!state.value.offlineDemoMode) return
    val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
    val prevActiveId = state.value.activeSession?.id?.takeIf { WorkbenchFixtures.isOfflineDemoSessionId(it) }
    onClearDemoState()
    CodexSessionPermissionsCache.clearOfflineDemo()
    AntigravityGlobalPermissionsStore.resetOfflineDemoSnapshot()
    AntigravityGlobalPermissionsStore.setOfflineDemoActive(true)
    val demoSessions = WorkbenchFixtures.offlineDemoSessions(appContext)
    val demoProjects = WorkbenchFixtures.offlineDemoProjects(demoSessions)
    val demoAccounts = WorkbenchFixtures.offlineDemoDirectoryAccounts(appContext)
    val demoStatus = localized.getString(R.string.demo_status_line, demoSessions.size)
    state.update { current ->
        buildOfflineDemoEnterState(
            current = current,
            demoSessions = demoSessions,
            demoProjects = demoProjects,
            demoAccounts = demoAccounts,
            demoStatusLine = demoStatus
        )
    }
    if (prevActiveId != null) {
        val freshSession = demoSessions.firstOrNull { it.id == prevActiveId }
        if (freshSession != null) {
            onReopenActiveDemoSession(freshSession)
        } else {
            onCloseChat()
        }
    }
    showToast(localized.getString(R.string.demo_toast_reset))
}

internal fun WorkbenchDirectoryController.performExitOfflineDemo(
    onClearDemoConversations: () -> Unit = {},
    refreshLive: Boolean = true,
    notifyToast: Boolean = true
) {
    if (!state.value.offlineDemoMode) return
    val activeDemo = WorkbenchFixtures.isOfflineDemoSessionId(state.value.activeSession?.id)
    if (activeDemo) {
        onCloseChat()
    }
    onClearDemoConversations()
    CodexSessionPermissionsCache.clearOfflineDemo()
    AntigravityGlobalPermissionsStore.setOfflineDemoActive(false)
    val snapshot = preDemoSnapshot
    preDemoSnapshot = null
    state.update { current ->
        buildOfflineDemoExitState(current = current, snapshot = snapshot)
    }
    if (notifyToast) {
        val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
        showToast(localized.getString(R.string.demo_toast_exited))
    }
    if (refreshLive) {
        refreshDirectory(includeTimeline = true)
    }
}

internal fun WorkbenchDirectoryController.performSetFixtureScenario(scenario: WorkbenchModels.FixtureScenario) {
    if (!state.value.demoTools) return
    val baseParsed = parseSessions(rawSessions)
    val mergedSessions = mergeFixtureSessionsIfNeeded(baseParsed, scenario)
    val active = state.value.activeSession?.takeIf { it.id.startsWith("fixture:") }
    val nextConn = if (scenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) {
        PocketModels.ConnectionMeta().apply {
            online = false
            via = "relay_cache"
            observedAt = "2026-11-23T02:15:00Z"
            stale = true
        }
    } else {
        PocketModels.ConnectionMeta().apply {
            online = true
            via = state.value.connMeta.via.ifBlank { "lan" }
            observedAt = PocketModels.nowIsoUtc()
            stale = false
        }
    }
    val activeModelId = state.value.modelSettings?.currentModelId?.ifBlank { active?.modelId } ?: active?.modelId
    state.update { st ->
        st.copy(
            fixtureScenario = scenario,
            connMeta = if (scenario == WorkbenchModels.FixtureScenario.LIVE) st.connMeta else nextConn,
            sessions = mergedSessions,
            sharedChanges = if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixtureSharedChanges() else st.sharedChanges,
            platformSchedules = if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixturePlatformSchedules() else st.platformSchedules,
            accountQuota = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE) {
                WorkbenchModels.fixtureAccountOverview(scenario, active.agent)
            } else if (active != null) null else st.accountQuota,
            sessionContext = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE) {
                WorkbenchModels.fixtureContextSnapshot(scenario, activeModelId)
            } else if (active != null) null else st.sessionContext,
            sessionTelemetry = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE) {
                SessionTelemetryModels.fixtureTelemetry(scenario, active.id, active.agent, activeModelId)
            } else if (active != null) null else st.sessionTelemetry,
            modelSettings = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE && st.modelSettings == null) {
                WorkbenchModels.fixtureModelSettings(scenario, active.id)
            } else st.modelSettings,
            planSteps = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE) {
                WorkbenchModels.fixturePlanSteps()
            } else if (active != null) emptyList() else st.planSteps,
            runProgress = if (active != null && scenario != WorkbenchModels.FixtureScenario.LIVE) {
                RunProgressModels.fixtureProgress(active.agent)
            } else if (active != null) null else st.runProgress,
            lastCompletedRunProgress = if (active != null) null else st.lastCompletedRunProgress
        )
    }
    showToast(appContext.localizedString(R.string.dir_toast_switched_view, scenario.label))
    if (scenario == WorkbenchModels.FixtureScenario.LIVE) {
        refreshDirectory(includeTimeline = true)
        active?.let { fetchCandidateStatusIfCapable(it) }
    }
}

internal fun capturePreDemoLiveSnapshot(
    state: AgentPocketUiState
): WorkbenchDirectoryController.PreDemoLiveSnapshot = WorkbenchDirectoryController.PreDemoLiveSnapshot(
    sessions = state.sessions,
    projects = state.projects,
    directoryAccounts = state.directoryAccounts,
    sharedChanges = state.sharedChanges,
    platformSchedules = state.platformSchedules,
    connMeta = state.connMeta,
    statusLine = state.statusLine,
    rttMs = state.rttMs,
    fixtureScenario = state.fixtureScenario,
    hasMoreSessions = state.hasMoreSessions,
    totalSessionCount = state.totalSessionCount,
    platformCounts = state.platformCounts,
    platformSessionsByAgent = state.platformSessionsByAgent,
)

internal fun buildOfflineDemoEnterState(
    current: AgentPocketUiState,
    demoSessions: List<PocketModels.SessionItem>,
    demoProjects: List<TimelineModel.ProjectGroup>,
    demoAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
    demoStatusLine: String
): AgentPocketUiState {
    val demoConn = PocketModels.ConnectionMeta().apply {
        online = true
        via = "demo"
        observedAt = PocketModels.nowIsoUtc()
        stale = false
    }
    return current.copy(
        offlineDemoMode = true,
        fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
        sessions = demoSessions,
        hasMoreSessions = false,
        loadingMoreSessions = false,
        totalSessionCount = demoSessions.size,
        platformCounts = emptyMap(),
        platformSessionsByAgent = emptyMap(),
        loadingPlatformAgents = emptySet(),
        launchingBridgePlatforms = emptySet(),
        sessionSearchQuery = "",
        sessionSearchRemoteResults = emptyList(),
        sessionSearchLoading = false,
        projects = demoProjects,
        directoryAccounts = demoAccounts,
        sharedChanges = emptyList(),
        platformSchedules = emptyList(),
        connMeta = demoConn,
        statusLine = demoStatusLine,
        rttMs = 0L
    )
}

internal fun buildOfflineDemoExitState(
    current: AgentPocketUiState,
    snapshot: WorkbenchDirectoryController.PreDemoLiveSnapshot?
): AgentPocketUiState {
    if (snapshot == null) {
        val realSessions = current.sessions.filterNot { WorkbenchFixtures.isOfflineDemoSessionId(it.id) }
        return current.copy(
            offlineDemoMode = false,
            sessions = realSessions,
            hasMoreSessions = false,
            loadingMoreSessions = false,
            totalSessionCount = realSessions.size,
            platformCounts = emptyMap(),
            platformSessionsByAgent = emptyMap(),
            loadingPlatformAgents = emptySet(),
            launchingBridgePlatforms = emptySet(),
            sessionSearchQuery = "",
            sessionSearchRemoteResults = emptyList(),
            sessionSearchLoading = false,
            directoryAccounts = current.directoryAccounts.filterKeys { !it.startsWith("demo:") }
        )
    }
    return current.copy(
        offlineDemoMode = false,
        fixtureScenario = snapshot.fixtureScenario,
        sessions = snapshot.sessions,
        hasMoreSessions = snapshot.hasMoreSessions,
        loadingMoreSessions = false,
        totalSessionCount = snapshot.totalSessionCount,
        platformCounts = snapshot.platformCounts,
        platformSessionsByAgent = snapshot.platformSessionsByAgent,
        loadingPlatformAgents = emptySet(),
        launchingBridgePlatforms = emptySet(),
        sessionSearchQuery = "",
        sessionSearchRemoteResults = emptyList(),
        sessionSearchLoading = false,
        projects = snapshot.projects,
        directoryAccounts = snapshot.directoryAccounts,
        sharedChanges = snapshot.sharedChanges,
        platformSchedules = snapshot.platformSchedules,
        connMeta = snapshot.connMeta,
        statusLine = snapshot.statusLine,
        rttMs = snapshot.rttMs
    )
}
