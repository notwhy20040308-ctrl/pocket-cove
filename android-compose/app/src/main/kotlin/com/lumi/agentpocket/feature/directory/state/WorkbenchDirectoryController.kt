package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Domain controller for the session directory, project timeline, workspace discovery,
 * session lifecycle (create/archive/rename), fixture switching, and account/context telemetry.
 */
internal class WorkbenchDirectoryController(
    internal val appContext: Context,
    internal val store: PocketStore,
    internal val scope: CoroutineScope,
    internal val state: MutableStateFlow<AgentPocketUiState>,
    internal val showToast: (String) -> Unit,
    internal val onOpenChat: (PocketModels.SessionItem) -> Unit,
    internal val onCloseChat: () -> Unit,
    internal val onCheckAutoUpdate: () -> Unit,
    internal val onConnectionReset: () -> Unit = {},
    internal val onCacheGatewayChanged: suspend () -> Unit = {},
    internal val onDirectoryRefreshed: (List<PocketModels.SessionItem>) -> Unit = {},
    internal val onArchivedSessionsMutated: () -> Unit = {}
) {
    internal val directoryRefresh = DirectoryRefreshSlot()
    internal var loadMoreSessionsJob: Job? = null
    internal val platformSessionJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    internal val platformSessionsFetchedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile internal var coldHistoryExpanded: Boolean = false
    @Volatile internal var lastLoadedSessionsSyncMs: Long = 0L
    internal var sessionSearchJob: Job? = null
    internal var lastDirectoryAccountsMs = 0L
    private val connectionGeneration = AtomicLong(1L)
    @Volatile private var chatStreamEvidence: ChatStreamConnectionEvidence? = null
    internal val directoryEpoch = ConnectionEpochGuard(connectionGeneration)
    @Volatile var accountConnectionGeneration: Int = 0
        private set
    internal var preDemoSnapshot: PreDemoLiveSnapshot? = null

    internal var cacheGatewayId = store.get(
        "settings_cache_gateway_id",
        PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
    )

    var rawSessions: JSONArray = JSONArray()
        internal set
    var serverTimeline: JSONObject? = null
        internal set
    internal val projectUpdates = Dispatchers.IO.limitedParallelism(1)
    @Volatile internal var catalogue: JSONObject? = null
    internal var scopedTimeline: JSONObject? = null
    @Volatile internal var selectedProject: String? = null
    internal var lastProjectReadMs = 0L
    @Volatile internal var projectWritesUnavailable = false
    internal val pinReadSequence = AtomicLong()
    internal val writingProjects = mutableSetOf<String>()

    private var pendingSessionCreate: Pair<String, String>? = null

    internal data class PreDemoLiveSnapshot(
        val sessions: List<PocketModels.SessionItem>,
        val projects: List<TimelineModel.ProjectGroup>,
        val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
        val sharedChanges: List<WorkbenchModels.SharedChangeItem>,
        val platformSchedules: List<WorkbenchModels.PlatformScheduleItem>,
        val connMeta: PocketModels.ConnectionMeta,
        val statusLine: String,
        val rttMs: Long,
        val fixtureScenario: WorkbenchModels.FixtureScenario,
        val hasMoreSessions: Boolean = false,
        val totalSessionCount: Int = sessions.size,
        val platformCounts: Map<String, Int> = emptyMap(),
        val platformSessionsByAgent: Map<String, List<PocketModels.SessionItem>> = emptyMap(),
    )

    data class CachedDirectorySnapshot(
        val sessions: List<PocketModels.SessionItem>,
        val projects: List<TimelineModel.ProjectGroup>,
        val serverTimelineSupported: Boolean,
        val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview> = emptyMap(),
    )

    fun resetProgressiveWindowAndRefresh() = performResetProgressiveWindowAndRefresh()

    fun currentConnectionGeneration(): Long = directoryEpoch.currentGeneration()

    internal fun recordChatStreamActivity(sessionId: String, generation: Long, elapsedMs: Long) {
        chatStreamEvidence = ChatStreamConnectionEvidence(sessionId, generation, elapsedMs)
    }

    internal fun hasFreshChatStream(sessionId: String?): Boolean =
        chatStreamEvidence?.isFresh(
            sessionId, currentConnectionGeneration(), android.os.SystemClock.elapsedRealtime()
        ) == true

    fun bumpConnectionGeneration(): Long {
        val generation = directoryEpoch.bumpGeneration()
        state.update { it.copy(activePinRow = null, pendingPins = emptyMap(), archivingSessionIds = emptySet()) }
        return generation
    }

    fun connectionScopeId(): String = buildConnectionScopeId(
        gatewayId = PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store)),
        netMode = store.get("net_mode", "auto"),
        lastGoodChannel = store.get("last_good_channel", ""),
        lastGoodBase = store.get("last_good_base", ""),
        publicBase = store.get("public_base", ""),
        lanBase = store.get("lan_base", ""),
        relayBase = store.get("relay_base", "")
    )

    fun selectProject(id: String?) {
        if (selectedProject == id) return
        selectedProject = id
        scopedTimeline = null
        refreshDirectory(includeTimeline = true)
    }

    fun loadCachedDirectory(scenario: WorkbenchModels.FixtureScenario): CachedDirectorySnapshot =
        performLoadCachedDirectory(scenario)

    fun reloadCachedDirectoryIfNewer() = performReloadCachedDirectoryIfNewer()

    fun refreshWorkspaces() = performRefreshWorkspaces()

    fun createSession(
        agent: String,
        cwd: String,
        title: String,
        initialMessage: String,
        onSuccess: (PocketModels.SessionItem) -> Unit,
        onError: (String) -> Unit,
        approvalPolicy: String = "",
        sandbox: String = ""
    ) {
        if (state.value.creatingSession) return
        state.update { it.copy(creatingSession = true) }
        scope.launch(Dispatchers.IO) {
            try {
                val payload = buildCreateSessionPayload(
                    agent = agent,
                    cwd = cwd,
                    title = title,
                    initialMessage = initialMessage,
                    approvalPolicy = approvalPolicy,
                    sandbox = sandbox
                )
                val fingerprint = payload.toString()
                val opId = pendingSessionCreate?.takeIf { it.first == fingerprint }?.second
                    ?: UUID.randomUUID().toString().also { pendingSessionCreate = fingerprint to it }
                payload.put("operationId", opId)
                val res = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions", payload)
                val sessionObj = res.optJSONObject("session")
                    ?: throw IllegalStateException(appContext.localizedString(R.string.dir_err_missing_new_session))
                val created = PocketModels.parseSession(sessionObj, store)
                pendingSessionCreate = null
                state.update { st ->
                    val nextList = listOf(created) + st.sessions.filterNot { it.id == created.id }
                    val prevAgentList = st.platformSessionsByAgent[created.agent]
                    val nextPlatformMap = if (prevAgentList != null) {
                        st.platformSessionsByAgent + (
                            created.agent to (listOf(created) + prevAgentList.filterNot { it.id == created.id })
                        )
                    } else {
                        st.platformSessionsByAgent
                    }
                    val nextCounts = if (created.agent.isNotBlank()) {
                        val existingCount = st.platformCounts[created.agent] ?: 0
                        st.platformCounts + (created.agent to maxOf(existingCount + 1, nextPlatformMap[created.agent]?.size ?: 1))
                    } else {
                        st.platformCounts
                    }
                    st.copy(
                        creatingSession = false,
                        sessions = nextList,
                        platformSessionsByAgent = nextPlatformMap,
                        platformCounts = nextCounts,
                    )
                }
                refreshDirectory(includeTimeline = true)
                withContext(Dispatchers.Main) {
                    onSuccess(created)
                    onOpenChat(created)
                    showToast(appContext.localizedString(R.string.dir_toast_created, created.displayTitle))
                }
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: appContext.localizedString(R.string.dir_err_create_failed)
                state.update { it.copy(creatingSession = false) }
                withContext(Dispatchers.Main) { onError(msg) }
            }
        }
    }

    fun changeSessionProject(session: PocketModels.SessionItem, action: String, target: String?) =
        performChangeSessionProject(session, action, target)

    fun refreshChatPin() = performRefreshChatPin()

    fun setSessionPin(sid: String, pinned: Boolean) = performSetSessionPin(sid, pinned)

    fun archiveSession(session: PocketModels.SessionItem) = performArchiveSession(session)

    fun unarchiveSession(
        sessionId: String,
        displayTitle: String = "",
        timestampMs: Long = 0L,
        onResult: (Result<Unit>) -> Unit = {},
    ) = performUnarchiveSession(sessionId, displayTitle, timestampMs, onResult)

    fun refreshDirectoryAfterRestore(restoredTimestampMs: Long = 0L) =
        performRefreshDirectoryAfterRestore(restoredTimestampMs)

    fun renameActiveSession(alias: String) = performRenameActiveSession(alias)

    fun enterOfflineDemo(notifyToast: Boolean = true) = performEnterOfflineDemo(notifyToast)

    fun resetOfflineDemo(
        onClearDemoState: () -> Unit = {},
        onReopenActiveDemoSession: (PocketModels.SessionItem) -> Unit = {}
    ) = performResetOfflineDemo(onClearDemoState, onReopenActiveDemoSession)

    fun exitOfflineDemo(
        onClearDemoConversations: () -> Unit = {},
        refreshLive: Boolean = true,
        notifyToast: Boolean = true
    ) = performExitOfflineDemo(onClearDemoConversations, refreshLive, notifyToast)

    fun setFixtureScenario(scenario: WorkbenchModels.FixtureScenario) =
        performSetFixtureScenario(scenario)

    fun mergeFixtureSessionsIfNeeded(
        real: List<PocketModels.SessionItem>,
        scenario: WorkbenchModels.FixtureScenario
    ): List<PocketModels.SessionItem> = performMergeFixtureSessionsIfNeeded(real, scenario)

    fun parseSessions(arr: JSONArray): List<PocketModels.SessionItem> = performParseSessions(arr)

    fun buildProjects(arr: JSONArray, srvTl: JSONObject?): List<TimelineModel.ProjectGroup> =
        projectGroups(arr, srvTl, catalogue, scopedTimeline)

    fun syncSessionsArray(list: JSONArray): List<PocketModels.SessionItem> = performSyncSessionsArray(list)

    fun refreshDirectory(includeTimeline: Boolean, reuseActive: Boolean = false) {
        if (state.value.offlineDemoMode) return
        directoryRefresh.start(currentConnectionGeneration(), includeTimeline, reuseActive) {
            if (includeTimeline) scope.launch(Dispatchers.IO) { V3CatalogRuntime.refreshFromGateway(appContext, store) }
            performRefreshDirectory(includeTimeline)
        }
    }

    fun loadMoreSessions() = performLoadMoreSessions()

    fun loadPlatformSessions(platform: String, force: Boolean = false) =
        performLoadPlatformSessions(platform, force)

    fun launchPlatformBrowserBridge(platform: String) =
        performLaunchPlatformBrowserBridge(platform)

    fun searchSessions(rawQuery: String) = performSearchSessions(rawQuery)

    fun findSessionItem(sid: String): PocketModels.SessionItem? = performFindSessionItem(sid)

    fun findOrBuildSessionItem(sid: String): PocketModels.SessionItem? = performFindOrBuildSessionItem(sid)

    fun sessionsForProject(
        group: TimelineModel.ProjectGroup,
        agentFilter: String? = null
    ): List<PocketModels.SessionItem> = performSessionsForProject(group, agentFilter)

    fun fetchCandidateStatusIfCapable(targetSession: PocketModels.SessionItem? = null) =
        performFetchCandidateStatusIfCapable(targetSession)

    internal fun shouldStopCodexQuotaRetry(
        parsed: WorkbenchModels.AccountQuotaOverview?,
        attempt: Int
    ): Boolean =
        attempt > 0 ||
            parsed?.isSignedOut == true ||
            parsed?.status == WorkbenchModels.ObservationStatus.UNSUPPORTED ||
            (parsed?.status == WorkbenchModels.ObservationStatus.AVAILABLE &&
                WorkbenchModels.selectLowestApplicableWindow(parsed, null) != null)

    internal fun effectiveQuotaGatewayId(): String {
        val activeKnown = PocketHttp.cleanGatewayId(
            PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
        )
        if (activeKnown.isNotEmpty()) return activeKnown
        return PocketHttp.cleanGatewayId(cacheGatewayId)
    }

    internal fun loadCachedDirectoryAccounts(
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, WorkbenchModels.AccountQuotaOverview> {
        val raw = store.get(AccountQuotaCache.STORE_KEY, "")
        if (raw.isBlank()) return emptyMap()
        val gatewayId = effectiveQuotaGatewayId()
        val scopeId = connectionScopeId()
        val decoded = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = raw,
            expectedGatewayId = gatewayId,
            expectedConnectionScope = scopeId,
            nowMs = nowMs,
            markRestoredAsStale = true,
        )
        if (decoded.needsPrune) {
            val pruned = AccountQuotaCache.encodeEnvelope(gatewayId, scopeId, decoded.accounts, nowMs)
            store.put(AccountQuotaCache.STORE_KEY, pruned)
        }
        return decoded.accounts
    }

    internal fun persistAccountQuotaUpdates(
        updates: Map<String, WorkbenchModels.AccountQuotaOverview>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (updates.isEmpty() || state.value.offlineDemoMode || state.value.fixtureScenario != WorkbenchModels.FixtureScenario.LIVE) {
            return
        }
        val gatewayId = effectiveQuotaGatewayId()
        val scopeId = connectionScopeId()
        synchronized(store) {
            val existing = store.get(AccountQuotaCache.STORE_KEY, "")
            val updated = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
                existingRawJson = existing,
                gatewayId = gatewayId,
                connectionScope = scopeId,
                updates = updates,
                nowMs = nowMs,
            )
            if (updated != existing) {
                store.put(AccountQuotaCache.STORE_KEY, updated)
            }
        }
    }

    internal fun persistIncomingAccountQuotaAsync(
        incoming: WorkbenchModels.AccountQuotaOverview,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val ref = incoming.accountRef.trim()
        if (ref.isEmpty() || incoming.isFixture || state.value.offlineDemoMode) return
        val generation = accountConnectionGeneration
        val connGen = currentConnectionGeneration()
        scope.launch(Dispatchers.IO) {
            if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return@launch
            persistAccountQuotaUpdates(mapOf(ref to incoming), nowMs)
        }
    }

    internal fun pruneExpiredAccountQuotaCache(nowMs: Long = System.currentTimeMillis()) {
        val gatewayId = effectiveQuotaGatewayId()
        val scopeId = connectionScopeId()
        synchronized(store) {
            val existing = store.get(AccountQuotaCache.STORE_KEY, "")
            if (existing.isBlank()) return
            val decoded = AccountQuotaCache.decodeEnvelopeForScope(
                rawJson = existing,
                expectedGatewayId = gatewayId,
                expectedConnectionScope = scopeId,
                nowMs = nowMs,
                markRestoredAsStale = false,
            )
            if (decoded.needsPrune) {
                store.put(
                    AccountQuotaCache.STORE_KEY,
                    AccountQuotaCache.encodeEnvelope(gatewayId, scopeId, decoded.accounts, nowMs),
                )
            }
        }
    }

    internal fun clearPersistedAccountQuotaCache() {
        synchronized(store) {
            if (store.get(AccountQuotaCache.STORE_KEY, "").isNotEmpty()) {
                store.put(AccountQuotaCache.STORE_KEY, "")
            }
        }
    }

    fun withCodexQuota(
        st: AgentPocketUiState,
        sid: String,
        incoming: WorkbenchModels.AccountQuotaOverview?
    ): AgentPocketUiState {
        val merged = WorkbenchModels.mergeCodexQuota(st.directoryAccounts["codex:local"], incoming)
        val next = if (merged == null) st.directoryAccounts - "codex:local" else st.directoryAccounts + ("codex:local" to merged)
        return st.copy(directoryAccounts = next, accountQuota = if (st.activeSession?.id == sid) merged else st.accountQuota)
    }

    internal fun applyLiveAccountQuota(
        st: AgentPocketUiState,
        sid: String,
        incoming: WorkbenchModels.AccountQuotaOverview,
        nowMs: Long = System.currentTimeMillis()
    ): AgentPocketUiState {
        if (incoming.accountRef == "codex:local" || (st.activeSession?.id == sid && st.activeSession.agent == "codex" && incoming.accountRef.isBlank())) {
            return withCodexQuota(st, sid, incoming)
        }
        val ref = incoming.accountRef.trim()
        val prev = if (ref.isNotEmpty()) st.directoryAccounts[ref] else st.accountQuota
        val merged = AccountQuotaCache.mergeAccountQuota(prev, incoming, nowMs)
        val nextDir = when {
            ref.isEmpty() -> st.directoryAccounts
            merged == null -> st.directoryAccounts - ref
            else -> st.directoryAccounts + (ref to merged)
        }
        val nextActive = if (st.activeSession?.id == sid) merged else st.accountQuota
        return st.copy(directoryAccounts = nextDir, accountQuota = nextActive)
    }

    fun saveConnection(
        mode: String,
        pubUrl: String,
        lanUrl: String,
        relayUrl: String,
        relayInvite: String,
        appKey: String? = null,
        tailscaleUrl: String? = null
    ) {
        scope.launch(Dispatchers.IO) {
            saveConnectionSuspend(mode, pubUrl, lanUrl, relayUrl, relayInvite, appKey, tailscaleUrl)
        }
    }

    suspend fun saveConnectionSuspend(
        mode: String,
        pubUrl: String,
        lanUrl: String,
        relayUrl: String,
        relayInvite: String,
        appKey: String? = null,
        tailscaleUrl: String? = null
    ): Boolean {
        val values = linkedMapOf(
            "public_base" to PocketHttp.cleanUrl(pubUrl),
            "lan_base" to PocketHttp.cleanUrl(lanUrl),
            "relay_base" to PocketHttp.cleanUrl(relayUrl),
            "relay_invite" to relayInvite.trim(),
            "net_mode" to mode
        )
        if (tailscaleUrl != null) {
            values["tailscale_base"] = PocketHttp.cleanUrl(tailscaleUrl)
        }
        if (appKey != null) {
            values["app_key"] = appKey.trim()
        }
        val defaultPub = if (store.hostId == HostIndex.DEFAULT) BuildConfigLocal.PUBLIC_BASE_URL else ""
        val defaultLan = if (store.hostId == HostIndex.DEFAULT) BuildConfigLocal.LAN_BASE_URL else ""
        val defaults = mapOf(
            "public_base" to defaultPub,
            "lan_base" to defaultLan,
            "tailscale_base" to "",
            "net_mode" to "auto",
            "app_key" to ""
        )
        val persistedAndPaired = withContext(Dispatchers.IO) {
            synchronized(store) {
                if (values.all { (key, value) -> store.get(key, defaults[key].orEmpty()) == value }) {
                    return@withContext null
                }
                val endpointOrAuthChanged = listOf("public_base", "lan_base", "tailscale_base", "relay_base", "relay_invite", "app_key")
                    .any { key -> key in values && store.get(key, defaults[key].orEmpty()) != values[key] }
                accountConnectionGeneration++
                bumpConnectionGeneration()
                val batch = LinkedHashMap<String, String>(values.size + 4).apply {
                    putAll(values)
                    put("last_good_base", "")
                    put("last_good_channel", "")
                }
                store.putAll(batch)
                PocketHttp.clearPreferredLan(store)
                PocketHttp.bumpPairingVersion(store)
                PocketHttp.invalidateLanAdmissionForManualRetry(store)
                if (endpointOrAuthChanged) {
                    val nextKnownGw = PocketHttp.cleanGatewayId(
                        PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
                    )
                    if (nextKnownGw.isEmpty() || nextKnownGw != PocketHttp.cleanGatewayId(cacheGatewayId)) {
                        store.put(AccountQuotaCache.STORE_KEY, "")
                        store.put("settings_cache_gateway_id", nextKnownGw)
                        cacheGatewayId = nextKnownGw
                    }
                }
                PairedHostRegistry(appContext).computeHasPairedHost(store)
            }
        }
        if (persistedAndPaired == null) return false
        val hasPairedAfterSave = persistedAndPaired
        withContext(Dispatchers.Main.immediate) {
            projectWritesUnavailable = false
            catalogue = null
            scopedTimeline = null
            lastProjectReadMs = 0L
            writingProjects.clear()
            state.update { it.copy(selectableProjects = emptySet(), projectEditingSupported = false) }
            directoryRefresh.cancel()
            loadMoreSessionsJob?.cancel()
            platformSessionJobs.values.forEach { it.cancel() }
            platformSessionJobs.clear()
            platformSessionsFetchedAtMs.clear()
            sessionSearchJob?.cancel()
            lastDirectoryAccountsMs = 0
            state.update {
                it.copy(
                    hasPairedHost = hasPairedAfterSave,
                    directoryAccounts = emptyMap(),
                    platformDescriptors = emptyMap(),
                    platformCounts = emptyMap(),
                    platformSessionsByAgent = emptyMap(),
                    loadingPlatformAgents = emptySet(),
                    launchingBridgePlatforms = emptySet(),
                    accountQuota = null,
                    sessionContext = null,
                    hasMoreSessions = false,
                    loadingMoreSessions = false,
                    sessionSearchQuery = "",
                    sessionSearchRemoteResults = emptyList(),
                    sessionSearchLoading = false
                )
            }
            // Notify reset AFTER new connection settings are persisted so active chat snapshot/SSE
            // resubscribes immediately under the new connection generation and scope.
            if (state.value.offlineDemoMode) {
                exitOfflineDemo(refreshLive = false, notifyToast = false)
            }
            onConnectionReset()
            refreshDirectory(includeTimeline = true)
        }
        return true
    }

    companion object {
        internal fun capturePreDemoSnapshot(state: AgentPocketUiState): PreDemoLiveSnapshot =
            capturePreDemoLiveSnapshot(state)

        internal fun applyOfflineDemoEnterState(
            current: AgentPocketUiState,
            demoSessions: List<PocketModels.SessionItem>,
            demoProjects: List<TimelineModel.ProjectGroup>,
            demoAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
            demoStatusLine: String
        ): AgentPocketUiState = buildOfflineDemoEnterState(
            current = current,
            demoSessions = demoSessions,
            demoProjects = demoProjects,
            demoAccounts = demoAccounts,
            demoStatusLine = demoStatusLine
        )

        internal fun applyOfflineDemoExitState(
            current: AgentPocketUiState,
            snapshot: PreDemoLiveSnapshot?
        ): AgentPocketUiState = buildOfflineDemoExitState(current = current, snapshot = snapshot)

        internal fun sanitizeScopeToken(raw: String): String {
            return raw.trim()
                .replace('|', '_')
                .replace('\n', '_')
                .replace('\r', '_')
                .replace(Regex("\\s+"), "_")
        }

        internal fun buildConnectionScopeId(
            gatewayId: String = "",
            netMode: String = "auto",
            lastGoodChannel: String = "",
            lastGoodBase: String = "",
            publicBase: String = "",
            lanBase: String = "",
            relayBase: String = ""
        ): String {
            val cleanGw = sanitizeScopeToken(gatewayId)
            if (cleanGw.isNotEmpty()) return "gw:$cleanGw"

            val mode = netMode.trim().lowercase(Locale.ROOT).ifEmpty { "auto" }
            val cleanPub = PocketHttp.cleanUrl(publicBase)
            val cleanLan = PocketHttp.cleanUrl(lanBase)
            val cleanRelay = PocketHttp.cleanUrl(relayBase)
            val cleanLast = PocketHttp.cleanUrl(lastGoodBase)
            val cleanLastCh = sanitizeScopeToken(lastGoodChannel)

            val rawScope = when (mode) {
                "lan" -> if (cleanLan.isNotEmpty()) "lan:$cleanLan" else "lan"
                "public" -> if (cleanPub.isNotEmpty()) "direct_mtls:$cleanPub" else "direct_mtls"
                "relay" -> if (cleanRelay.isNotEmpty()) "relay:$cleanRelay" else "relay"
                else -> when {
                    cleanLast.isNotEmpty() -> "${cleanLastCh.ifEmpty { "auto" }}:$cleanLast"
                    cleanPub.isNotEmpty() -> "direct_mtls:$cleanPub"
                    cleanLan.isNotEmpty() -> "lan:$cleanLan"
                    cleanRelay.isNotEmpty() -> "relay:$cleanRelay"
                    else -> "default"
                }
            }
            return sanitizeScopeToken(rawScope).ifEmpty { "default" }
        }
    }
}

internal data class ChatStreamConnectionEvidence(
    val sessionId: String,
    val generation: Long,
    val activityElapsedMs: Long
) {
    fun isFresh(activeSessionId: String?, currentGeneration: Long, nowElapsedMs: Long): Boolean =
        sessionId == activeSessionId && generation == currentGeneration &&
            nowElapsedMs - activityElapsedMs in 0 until FRESH_WINDOW_MS

    companion object {
        internal const val FRESH_WINDOW_MS = 26_000L
    }
}
