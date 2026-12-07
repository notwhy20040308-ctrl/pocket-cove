package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val ACCOUNT_REFRESH_INTERVAL_MS = 45_000L

private suspend fun <T> directoryRead(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

internal suspend fun <S, T, A> withDirectoryReads(
    sessions: suspend () -> S,
    timeline: suspend () -> T,
    accounts: suspend () -> A,
    apply: suspend (Result<S>, T?, Deferred<Result<A>>) -> Unit
) = coroutineScope {
    val sessionRead = async { directoryRead(sessions) }
    val timelineRead = async { directoryRead(timeline) }
    val accountRead = async { directoryRead(accounts) }
    apply(sessionRead.await(), timelineRead.await().getOrNull(), accountRead)
}

/**
 * Pure monotonic connection-generation + request-sequence guard preventing
 * pre-route-switch or out-of-order async responses from overwriting newer state.
 */
internal class ConnectionEpochGuard(
    private val connectionGeneration: AtomicLong = AtomicLong(1L)
) {
    data class RequestToken(
        val generation: Long,
        val sequence: Long
    )

    private val requestSeq = AtomicLong(0L)
    private val lastCommittedSeq = AtomicLong(0L)

    fun currentGeneration(): Long = connectionGeneration.get()

    fun bumpGeneration(): Long = connectionGeneration.incrementAndGet()

    fun lastCommittedSequence(): Long = lastCommittedSeq.get()

    fun captureToken(): RequestToken = RequestToken(
        generation = connectionGeneration.get(),
        sequence = requestSeq.incrementAndGet()
    )

    fun isCurrent(token: RequestToken): Boolean =
        token.generation == connectionGeneration.get() && token.sequence >= lastCommittedSeq.get()

    @Synchronized
    fun tryCommit(token: RequestToken): Boolean {
        if (token.generation != connectionGeneration.get()) return false
        if (token.sequence < lastCommittedSeq.get()) return false
        if (token.sequence > lastCommittedSeq.get()) {
            lastCommittedSeq.set(token.sequence)
        }
        return true
    }
}

/**
 * Domain controller for the session directory, project timeline, workspace discovery,
 * session lifecycle (create/archive/rename), fixture switching, and account/context telemetry.
 */
internal class WorkbenchDirectoryController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit,
    private val onOpenChat: (PocketModels.SessionItem) -> Unit,
    private val onCloseChat: () -> Unit,
    private val onCheckAutoUpdate: () -> Unit,
    private val onFetchUiConfig: () -> Unit,
    private val onConnectionReset: () -> Unit = {},
    private val onCacheGatewayChanged: suspend () -> Unit = {}
) {
    private var directoryRefreshJob: Job? = null
    private var loadMoreSessionsJob: Job? = null
    @Volatile private var coldHistoryExpanded: Boolean = false

    fun resetProgressiveWindowAndRefresh() {
        coldHistoryExpanded = false
        store.put("etag_sessions", "")
        refreshDirectory(includeTimeline = true)
    }

    private fun buildProgressiveSessionWindowQuery(): String {
        if (coldHistoryExpanded) return ""
        val entry = PairedHostRegistry(appContext).index().hosts
            .firstOrNull { it.hostId == store.hostId } ?: return ""
        val warmDays = entry.warmWindowDays.coerceIn(1, 365)
        val hotDays = entry.hotWindowDays.coerceIn(1, warmDays)
        // Align to the start of the current hour so ETag 304 caching stays warm across polls.
        val hourBucketMs = (System.currentTimeMillis() / 3_600_000L) * 3_600_000L
        val warmAfterMs = (hourBucketMs - warmDays * 86_400_000L).coerceAtLeast(1L)
        val hotAfterMs = (hourBucketMs - hotDays * 86_400_000L).coerceAtLeast(warmAfterMs)
        return "&updatedAfterMs=$warmAfterMs&hotAfterMs=$hotAfterMs"
    }
    private var sessionSearchJob: Job? = null
    private var lastDirectoryAccountsMs = 0L
    private val connectionGeneration = AtomicLong(1L)
    @Volatile private var chatStreamEvidence: ChatStreamConnectionEvidence? = null
    private val directoryEpoch = ConnectionEpochGuard(connectionGeneration)
    @Volatile var accountConnectionGeneration: Int = 0
        private set
    private var preDemoSnapshot: PreDemoLiveSnapshot? = null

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
        val totalSessionCount: Int = sessions.size
    )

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

    private var cacheGatewayId = store.get(
        "settings_cache_gateway_id", PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
    )

    private suspend fun observeCacheGateway(response: PocketHttp.ConditionalResult?) {
        val observed = PocketHttp.cleanGatewayId(response?.body?.optString("gatewayId").orEmpty())
        if (observed.isEmpty() || observed == cacheGatewayId) return
        if (shouldClearCachesForGatewayChange(cacheGatewayId, observed)) onCacheGatewayChanged()
        store.put("settings_cache_gateway_id", observed)
        cacheGatewayId = observed
    }

    var rawSessions: JSONArray = JSONArray()
        private set
    var serverTimeline: JSONObject? = null
        private set
    private val projectUpdates = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var catalogue: JSONObject? = null
    private var scopedTimeline: JSONObject? = null
    @Volatile private var selectedProject: String? = null
    private var lastProjectReadMs = 0L
    @Volatile private var projectWritesUnavailable = false
    private val pinReadSequence = AtomicLong()
    private val writingProjects = mutableSetOf<String>()

    fun selectProject(id: String?) {
        if (selectedProject == id) return
        selectedProject = id
        scopedTimeline = null
        refreshDirectory(includeTimeline = true)
    }

    private var pendingSessionCreate: Pair<String, String>? = null

    data class CachedDirectorySnapshot(
        val sessions: List<PocketModels.SessionItem>,
        val projects: List<TimelineModel.ProjectGroup>,
        val serverTimelineSupported: Boolean
    )

    fun loadCachedDirectory(scenario: WorkbenchModels.FixtureScenario): CachedDirectorySnapshot {
        rawSessions = store.cachedSessions()
        serverTimeline = store.cachedTimeline()
        catalogue = runCatching { JSONObject(store.get("project_catalogue:" + connectionScopeId(), "")) }
            .getOrNull()?.takeIf { it.optBoolean("apmAvailable", true) }
        val parsed = mergeFixtureSessionsIfNeeded(parseSessions(rawSessions), scenario)
        val groups = buildProjects(rawSessions, serverTimeline)
        return CachedDirectorySnapshot(
            sessions = parsed,
            projects = groups,
            serverTimelineSupported = serverTimeline?.optJSONArray("projects") != null
        )
    }

    fun refreshWorkspaces() {
        val connGen = currentConnectionGeneration()
        scope.launch(Dispatchers.IO) {
            try {
                val res = PocketHttp.request(appContext, store, "GET", "/api/agents/workspaces", null)
                if (connGen != currentConnectionGeneration()) return@launch
                val arr = res.optJSONArray("workspaces") ?: return@launch
                val remote = buildList {
                    for (i in 0 until arr.length()) {
                        val value = arr.optString(i).trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
                if (remote.isNotEmpty()) {
                    state.update { st ->
                        if (connGen != currentConnectionGeneration()) return@update st
                        val merged = (remote + st.availableWorkspaces).distinctBy { it.lowercase(Locale.ROOT) }
                        st.copy(availableWorkspaces = merged)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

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
                    st.copy(creatingSession = false, sessions = nextList)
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

    fun changeSessionProject(session: PocketModels.SessionItem, action: String, target: String?) {
        val sid = session.id
        if (!state.value.projectEditingSupported || !writingProjects.add(sid)) return
        val generation = currentConnectionGeneration()
        val pendingKey = "project_choice:" + connectionScopeId() + ":" + sid
        val body = projectOperation(action, target, store.get(pendingKey, ""))
        store.put(pendingKey, body.toString())
        scope.launch {
            try {
                val receipt = withContext(Dispatchers.IO) {
                    val key = URLEncoder.encode(sid, "UTF-8")
                    PocketHttp.request(appContext, store, "PATCH", "/api/agents/sessions/$key/project", body)
                }
                if (generation != currentConnectionGeneration()) return@launch
                withContext(projectUpdates) {
                    if (generation != currentConnectionGeneration()) return@withContext
                    directoryEpoch.tryCommit(directoryEpoch.captureToken())
                    if (!receipt.optBoolean("replayed")) applyProjectReceipt(session, receipt)
                }
                if (generation != currentConnectionGeneration()) return@launch
                store.put(pendingKey, "")
                refreshDirectory(includeTimeline = true)
                showToast(appContext.localizedString(R.string.dir_toast_project_updated))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != currentConnectionGeneration()) return@launch
                handleProjectError(e)
            } finally {
                if (generation == currentConnectionGeneration()) writingProjects.remove(sid)
            }
        }
    }

    private fun applyProjectReceipt(session: PocketModels.SessionItem, receipt: JSONObject) {
        val sid = session.id
        val current = findSessionItem(sid) ?: session
        val updated = classificationReceipt(current.raw, receipt)
        val next = PocketModels.parseSession(updated, store)
        val rows = JSONArray()
        for (i in 0 until rawSessions.length()) {
            rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
        }
        rows.put(updated)
        serverTimeline = moveProjectCounts(serverTimeline, current, next, receipt)
        scopedTimeline = moveProjectCounts(scopedTimeline, current, next, receipt)
        catalogue = moveProjectCounts(catalogue, current, next, receipt)
        serverTimeline?.let(store::saveTimeline)
        catalogue?.let { store.put("project_catalogue:" + connectionScopeId(), it.toString()) }
        store.put("etag_sessions", "")
        store.put("etag_timeline_v2", "")
        syncSessionsArray(rows)
        state.update { if (it.activeSession?.id == sid) it.copy(activeSession = next) else it }
    }

    private fun handleProjectError(e: Exception) {
        if (e is PocketHttp.ApiError && e.status == 404) {
            if (e.code == "PROJECT_NOT_FOUND") refreshDirectory(includeTimeline = true)
            else if (e.code !in setOf("SESSION_NOT_FOUND", "UNKNOWN_SESSION")) {
                projectWritesUnavailable = true
                state.update { it.copy(projectEditingSupported = false) }
            }
        }
        showToast(e.message ?: appContext.localizedString(R.string.dir_err_project_update_failed))
    }

    fun refreshChatPin() {
        val sid = state.value.activeSession?.id ?: return
        if (sid.startsWith("fixture:") || sid in state.value.pendingPins) return
        val sequence = pinReadSequence.incrementAndGet()
        val directoryRead = directoryEpoch.captureToken()
        val generation = currentConnectionGeneration()
        scope.launch {
            try {
                val facts = withContext(Dispatchers.IO) {
                    val key = URLEncoder.encode(sid, "UTF-8")
                    PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$key/pin", null)
                }
                if (facts.getString("sessionId") != sid) return@launch
                withContext(projectUpdates) {
                    val active = state.value.activeSession?.takeIf { it.id == sid } ?: return@withContext
                    if (sequence != pinReadSequence.get() || generation != currentConnectionGeneration()) return@withContext
                    val patch = JSONObject().put("id", sid).put("pinned", facts.getBoolean("pinned"))
                        .put("pinnedAt", facts.get("pinnedAt")).put("pinSource", facts.getString("pinSource"))
                        .put("capabilities", JSONArray().apply { if (facts.getBoolean("canPin")) put("pin") })
                    val merged = mergeDirectoryPins(JSONArray().put(active.raw), JSONArray().put(patch))
                        ?.getJSONObject(0) ?: active.raw
                    if (directoryEpoch.tryCommit(directoryRead)) refreshPinsFromDirectory(JSONArray().put(merged))
                    val observed = PocketModels.parseSession(merged, store)
                    state.update {
                        if (it.activeSession?.id == sid && generation == currentConnectionGeneration())
                            it.copy(activePinRow = observed) else it
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline and older gateways keep the last confirmed directory projection.
            }
        }
    }

    fun setSessionPin(sid: String, pinned: Boolean) {
        val session = state.value.pinRow(sid) ?: findSessionItem(sid) ?: return
        if (!session.canSetPin || sid in state.value.pendingPins || session.raw.optBoolean("pinned") == pinned) return
        val generation = currentConnectionGeneration()
        pinReadSequence.incrementAndGet()
        val pendingKey = "pin_operation:" + connectionScopeId() + ":" + sid
        val prior = runCatching { JSONObject(store.get(pendingKey, "")) }.getOrNull()
        val body = prior?.takeIf { it.optBoolean("pinned") == pinned } ?: JSONObject()
            .put("pinned", pinned).put("operationId", UUID.randomUUID().toString())
        store.put(pendingKey, body.toString())
        val optimistic = withPin(session, pinned, if (pinned) PocketModels.nowIsoUtc() else null)
        state.update { it.copy(pendingPins = it.pendingPins + (sid to optimistic)) }
        scope.launch {
            try {
                val receipt = withContext(Dispatchers.IO) {
                    val key = URLEncoder.encode(sid, "UTF-8")
                    PocketHttp.request(appContext, store, "PATCH", "/api/agents/sessions/$key/pin", body)
                }
                withContext(projectUpdates) {
                    if (generation != currentConnectionGeneration() || sid !in state.value.pendingPins) return@withContext
                    directoryEpoch.tryCommit(directoryEpoch.captureToken())
                    val rows = JSONArray()
                    val updated = withPin(state.value.pinRow(sid) ?: session, receipt.getBoolean("pinned"),
                        receipt.takeUnless { it.isNull("pinnedAt") }?.getString("pinnedAt"))
                    for (i in 0 until rawSessions.length()) {
                        rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
                    }
                    rows.put(updated.raw)
                    store.put("etag_sessions", "")
                    syncSessionsArray(rows)
                    state.update { if (it.activeSession?.id == sid) it.copy(activePinRow = updated) else it }
                    store.put(pendingKey, "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == currentConnectionGeneration()) showToast(e.message ?: appContext.localizedString(R.string.dir_err_pin_update_failed))
            } finally {
                if (generation == currentConnectionGeneration()) {
                    state.update { it.copy(pendingPins = it.pendingPins - sid) }
                    refreshDirectory(includeTimeline = true)
                }
            }
        }
    }

    private fun withPin(session: PocketModels.SessionItem, pinned: Boolean, at: String?): PocketModels.SessionItem =
        PocketModels.parseSession(JSONObject(session.raw.toString())
            .put("pinned", pinned).put("pinnedAt", at ?: JSONObject.NULL).put("pinSource", "mobile"), store)

    fun archiveSession(session: PocketModels.SessionItem) {
        val sid = session.id
        if (sid in state.value.archivingSessionIds) return
        val generation = currentConnectionGeneration()
        state.update { it.copy(archivingSessionIds = it.archivingSessionIds + sid) }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val payload = JSONObject().put("operationId", UUID.randomUUID().toString())
                val receipt = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encoded/archive", payload)
                check(receipt.optBoolean("archived")) { appContext.localizedString(R.string.dir_err_archive_unconfirmed) }
                if (generation != currentConnectionGeneration()) return@launch
                withContext(projectUpdates) {
                    if (generation != currentConnectionGeneration()) return@withContext
                    directoryEpoch.tryCommit(directoryEpoch.captureToken())
                    pinReadSequence.incrementAndGet()
                    val rows = JSONArray()
                    for (i in 0 until rawSessions.length()) {
                        rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
                    }
                    store.put("etag_sessions", "")
                    syncSessionsArray(rows)
                    state.update { it.copy(pendingPins = it.pendingPins - sid,
                        activePinRow = it.activePinRow?.takeUnless { row -> row.id == sid }) }
                }
                if (generation != currentConnectionGeneration()) return@launch
                val closingActive = state.value.activeSession?.id == sid
                state.update { st ->
                    st.copy(archivingSessionIds = st.archivingSessionIds - sid)
                }
                if (closingActive) {
                    withContext(Dispatchers.Main) { onCloseChat() }
                }
                refreshDirectory(includeTimeline = true)
                showToast(appContext.localizedString(R.string.dir_toast_archived, session.displayTitle))
            } catch (e: Exception) {
                if (generation != currentConnectionGeneration()) return@launch
                state.update { it.copy(archivingSessionIds = it.archivingSessionIds - sid) }
                showToast(appContext.localizedString(R.string.dir_toast_archive_failed, e.message ?: appContext.localizedString(R.string.dir_err_check_gateway)))
            }
        }
    }

    fun renameActiveSession(alias: String) {
        val cur = state.value.activeSession ?: return
        if (WorkbenchFixtures.isOfflineDemoSessionId(cur.id)) {
            val clean = alias.trim()
            val updatedRaw = JSONObject(cur.raw?.toString() ?: "{}").apply {
                put("id", cur.id)
                if (clean.isNotEmpty()) put("displayTitle", clean)
            }
            val updatedActive = PocketModels.parseSession(updatedRaw, null)
            state.update { st ->
                st.copy(
                    activeSession = updatedActive,
                    sessions = st.sessions.map { if (it.id == cur.id) updatedActive else it }
                )
            }
            return
        }
        store.put("alias:${cur.id}", alias.trim())
        val updatedList = parseSessions(rawSessions)
        val updatedActive = updatedList.firstOrNull { it.id == cur.id } ?: cur
        state.update { it.copy(sessions = updatedList, activeSession = updatedActive) }
        showToast(appContext.localizedString(if (alias.isBlank()) R.string.dir_toast_name_restored else R.string.dir_toast_nickname_saved))
    }

    fun enterOfflineDemo(notifyToast: Boolean = true) {
        val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
        directoryRefreshJob?.cancel()
        loadMoreSessionsJob?.cancel()
        sessionSearchJob?.cancel()
        val demoSessions = WorkbenchFixtures.offlineDemoSessions(appContext)
        val demoProjects = WorkbenchFixtures.offlineDemoProjects(demoSessions)
        val demoAccounts = WorkbenchFixtures.offlineDemoDirectoryAccounts(appContext)
        val demoStatus = localized.getString(R.string.demo_status_line, demoSessions.size)
        AntigravityGlobalPermissionsStore.setOfflineDemoActive(true)
        state.update { current ->
            if (!current.offlineDemoMode) {
                preDemoSnapshot = capturePreDemoSnapshot(current)
            }
            applyOfflineDemoEnterState(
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

    fun resetOfflineDemo(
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
            applyOfflineDemoEnterState(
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

    fun exitOfflineDemo(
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
            applyOfflineDemoExitState(current = current, snapshot = snapshot)
        }
        if (notifyToast) {
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.demo_toast_exited))
        }
        if (refreshLive) {
            refreshDirectory(includeTimeline = true)
        }
    }

    fun setFixtureScenario(scenario: WorkbenchModels.FixtureScenario) {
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

    fun mergeFixtureSessionsIfNeeded(
        real: List<PocketModels.SessionItem>,
        scenario: WorkbenchModels.FixtureScenario
    ): List<PocketModels.SessionItem> {
        if (scenario == WorkbenchModels.FixtureScenario.LIVE) return real
        val fixtures = WorkbenchModels.fixturePartialCapabilitySessions()
        val existingIds = fixtures.map { it.id }.toHashSet()
        return fixtures + real.filterNot { it.id in existingIds }
    }

    fun parseSessions(arr: JSONArray): List<PocketModels.SessionItem> {
        val out = ArrayList<PocketModels.SessionItem>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out.add(PocketModels.parseSession(it, store)) }
        }
        return out
    }

    fun buildProjects(arr: JSONArray, srvTl: JSONObject?): List<TimelineModel.ProjectGroup> {
        return projectGroups(arr, srvTl, catalogue, scopedTimeline)
    }

    fun syncSessionsArray(list: JSONArray): List<PocketModels.SessionItem> {
        store.saveSessions(list)
        rawSessions = list
        val parsed = parseSessions(list)
        val groups = buildProjects(list, serverTimeline)
        state.update { it.copy(sessions = parsed, projects = groups) }
        return parsed
    }

    fun refreshDirectory(includeTimeline: Boolean) {
        if (state.value.offlineDemoMode) return
        if (!includeTimeline && directoryRefreshJob?.isActive == true) return
        directoryRefreshJob?.cancel()
        val reqToken = directoryEpoch.captureToken()
        directoryRefreshJob = scope.launch(Dispatchers.IO) {
            try {
                val accountCacheDue = android.os.SystemClock.elapsedRealtime() - lastDirectoryAccountsMs >= ACCOUNT_REFRESH_INTERVAL_MS
                val prefetchAccounts = state.value.fixtureScenario == WorkbenchModels.FixtureScenario.LIVE &&
                    (includeTimeline || lastDirectoryAccountsMs == 0L || accountCacheDue)
                val projectId = selectedProject
                val readProjects = includeTimeline || lastProjectReadMs == 0L ||
                    android.os.SystemClock.elapsedRealtime() - lastProjectReadMs >= 15_000L
                val catalogueRead = async {
                    if (readProjects) directoryRead {
                        PocketHttp.request(appContext, store, "GET", "/api/workbench/projects", null)
                    } else null
                }
                val projectRead = async {
                    if (readProjects && projectId != null) directoryRead {
                        val id = URLEncoder.encode(projectId, "UTF-8")
                        PocketHttp.request(appContext, store, "GET", "/api/timeline?groupBy=project&viewVersion=2&projectId=$id&limit=100", null)
                    }.getOrNull() else null
                }
                val refreshLimit = SessionDirectoryPaging.resolveRefreshLimit(rawSessions.length())
                withDirectoryReads(
                    sessions = {
                        val windowQuery = buildProgressiveSessionWindowQuery()
                        val etag = if (rawSessions.length() > 0 && refreshLimit == HOME_SESSIONS_INITIAL_LIMIT) store.get("etag_sessions", "") else ""
                        PocketHttp.requestWithEtag(appContext, store, "/api/agents/sessions?agent=all&limit=$refreshLimit&offset=0$windowQuery", etag)
                    },
                    timeline = {
                        if (readProjects) {
                            val etag = if (serverTimeline != null) store.get("etag_timeline_v2", "") else ""
                            PocketHttp.requestWithEtag(appContext, store, "/api/timeline?groupBy=project&viewVersion=2&limit=$refreshLimit", etag)
                        } else null
                    },
                    accounts = { if (prefetchAccounts) fetchDirectoryAccountBatch() else null }
                ) { sessions, timeline, accounts ->
                    val remote = catalogueRead.await()
                    val scoped = projectRead.await()
                    val sessionResponse = sessions.getOrNull()
                    val sessionRows = sessionResponse?.body?.optJSONArray("sessions")
                        ?: rawSessions.takeIf { sessionResponse?.notModified == true }
                    val revision = sessionRows?.optJSONObject(0)?.optString("projectRevision").orEmpty()
                    val timelineBody = timeline?.body ?: serverTimeline.takeIf { timeline?.notModified == true }
                    val projectCatalogue = if (remote == null) catalogue else remote.getOrNull()
                    val consistent = revisionsAgree(listOf(revision, projectCatalogue?.optString("projectRevision").orEmpty(),
                        timelineBody?.optString("projectRevision").orEmpty(), scoped?.optString("projectRevision").orEmpty()))
                    val keepProjects = shouldKeepProjectSnapshot(consistent, timelineBody, catalogue)
                    withContext(projectUpdates) {
                        if (!directoryEpoch.isCurrent(reqToken)) return@withContext
                        if (keepProjects) lastProjectReadMs = 0L
                        if (remote != null && !keepProjects) {
                            lastProjectReadMs = android.os.SystemClock.elapsedRealtime()
                            val body = remote.getOrNull()
                            val error = remote.exceptionOrNull() as? PocketHttp.ApiError
                            if (error?.status == 404 || (body != null && !body.has("projectRevision"))) {
                                catalogue = null
                                store.put("project_catalogue:" + connectionScopeId(), "")
                            } else if (body?.optJSONArray("projects") != null && body.has("projectRevision") &&
                                body.optBoolean("apmAvailable", true)) {
                                catalogue = body
                                store.put("project_catalogue:" + connectionScopeId(), body.toString())
                            }
                            if (projectId == selectedProject && scoped != null) {
                                val matching = TimelineModel.fromServer(scoped).all { it.id == projectId }
                                if (matching) scopedTimeline = scoped
                            }
                        }
                        applyDirectoryReads(reqToken, includeTimeline, readProjects, sessions, timeline.takeUnless { keepProjects }, keepProjects) {
                            if (prefetchAccounts) accounts.await().getOrNull() else fetchDirectoryAccountBatch()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update {
                    if (directoryEpoch.isCurrent(reqToken)) it.copy(statusLine = appContext.localizedString(R.string.dir_status_refresh_failed, e.message.orEmpty())) else it
                }
            }
        }
    }

    // Pin choices remain available when the project catalogue is stale.
    private fun refreshPinsFromDirectory(remote: JSONArray) {
        val rows = mergeDirectoryPins(rawSessions, remote) ?: return
        store.put("etag_sessions", "")
        syncSessionsArray(rows)
    }

    private suspend fun applyDirectoryReads(
        reqToken: ConnectionEpochGuard.RequestToken,
        includeTimeline: Boolean,
        readProjects: Boolean,
        sessionResult: Result<PocketHttp.ConditionalResult>,
        tlResp: PocketHttp.ConditionalResult?,
        keepProjects: Boolean,
        readAccounts: suspend () -> Map<String, WorkbenchModels.AccountQuotaOverview>?
    ) {
        val sessResp = sessionResult.getOrNull()
        currentCoroutineContext().ensureActive()
        if (!directoryEpoch.isCurrent(reqToken)) return
        observeCacheGateway(sessResp)
        if (!directoryEpoch.isCurrent(reqToken)) return
        val list: JSONArray
        val directoryChanged: Boolean
        val cm: PocketModels.ConnectionMeta
        val pageMeta: SessionsPageMeta?
        if (sessResp == null) {
            list = rawSessions
            directoryChanged = false
            pageMeta = null
            cm = PocketModels.ConnectionMeta().apply {
                via = state.value.connMeta.via
                observedAt = state.value.connMeta.observedAt
                online = false
                stale = true
            }
        } else if (sessResp.notModified) {
            list = rawSessions
            directoryChanged = false
            pageMeta = null
            cm = PocketModels.ConnectionMeta().apply {
                via = store.get("last_good_channel", "").ifBlank { state.value.connMeta.via }
                observedAt = PocketModels.nowIsoUtc()
                online = true
                stale = false
            }
        } else {
            val res = sessResp.body ?: JSONObject()
            if (!directoryEpoch.isCurrent(reqToken)) return
            val rows = res.optJSONArray("sessions") ?: JSONArray()
            list = if (keepProjects) sessionsWithCachedProjects(rows, rawSessions) else rows
            store.put("etag_sessions", if (keepProjects) "" else sessResp.etag)
            directoryChanged = list.toString() != rawSessions.toString()
            if (directoryChanged) store.saveSessions(list)
            pageMeta = SessionDirectoryPaging.parsePageMeta(
                body = res,
                loadedCountAfterMerge = list.length(),
                offset = 0,
                requestedLimit = SessionDirectoryPaging.resolveRefreshLimit(list.length())
            )
            cm = PocketModels.parseConnection(res, PocketHttp.activeBase(store))
        }
        val freshChatStream = hasFreshChatStream(state.value.activeSession?.id)
        val needsHealthRead = sessResp == null || !cm.online || cm.stale
        val gatewayHealth = if (directoryEpoch.isCurrent(reqToken) &&
            shouldRunDirectoryHealthProbe(needsHealthRead, state.value.connMeta, freshChatStream)
        ) PocketHttp.pingAnyHealthyEndpoint(appContext, store) else null
        val resolvedCm = resolveDirectoryConnection(cm, state.value.connMeta, freshChatStream, gatewayHealth)

        var tl: JSONObject? = null
        var tlOk = false
        if (tlResp != null) {
            if (tlResp.notModified && serverTimeline != null) {
                tl = serverTimeline
                tlOk = true
            } else {
                val tlRes = tlResp.body
                if (tlRes != null && tlRes.optJSONArray("projects") != null) {
                    if (tlResp.etag.isNotEmpty()) store.put("etag_timeline_v2", tlResp.etag)
                    tl = tlRes
                    tlOk = true
                    store.saveTimeline(tlRes)
                }
            }
        }

        if (!directoryEpoch.tryCommit(reqToken)) return
        rawSessions = list
        if (tlOk) serverTimeline = tl
        val current = state.value
        val parsed = if (sessResp != null && (directoryChanged || includeTimeline)) {
            mergeFixtureSessionsIfNeeded(parseSessions(list), current.fixtureScenario)
        } else current.sessions
        val groups = if (directoryChanged || readProjects) buildProjects(list, serverTimeline) else current.projects
        val parsedChanges = if (tlOk) parseSharedChanges(serverTimeline) else current.sharedChanges
        val parsedSchedules = if (tlOk) parsePlatformSchedules(serverTimeline) else current.platformSchedules
        val via = appContext.localizedString(
            when (resolvedCm.via) {
                "relay_cache" -> R.string.dir_via_relay_cache
                "relay" -> R.string.dir_via_relay
                "direct_mtls" -> R.string.dir_via_direct_mtls
                else -> R.string.dir_via_lan
            }
        )
        val stale = if (resolvedCm.stale && resolvedCm.observedAt.isNotEmpty()) {
            appContext.localizedString(R.string.dir_status_observed_suffix, PocketModels.shortTime(resolvedCm.observedAt))
        } else ""
        val scenario = state.value.fixtureScenario
        val wasOffline = !state.value.connMeta.online || state.value.connMeta.stale
        state.update {
            if (!directoryEpoch.isCurrent(reqToken)) return@update it
            it.copy(
                sessions = parsed,
                hasMoreSessions = pageMeta?.hasMore ?: it.hasMoreSessions,
                totalSessionCount = pageMeta?.total ?: maxOf(it.totalSessionCount, parsed.size),
                projects = groups,
                selectableProjects = if (readProjects) TimelineModel.fromServer(catalogue).map { group -> group.id }.toSet() else it.selectableProjects,
                projectEditingSupported = catalogue?.optBoolean("apmAvailable", true) == true && !projectWritesUnavailable,
                sharedChanges = if (parsedChanges.isNotEmpty()) parsedChanges else if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixtureSharedChanges() else emptyList(),
                platformSchedules = if (parsedSchedules.isNotEmpty()) parsedSchedules else if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixturePlatformSchedules() else emptyList(),
                connMeta = if (scenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE ||
                    (sessResp == null && hasFreshChatStream(it.activeSession?.id))
                ) it.connMeta else resolvedCm,
                rttMs = PocketHttp.effectiveNetworkRttMs(),
                serverTimelineSupported = serverTimeline?.optJSONArray("projects") != null,
                directoryAccounts = if (sessResp == null) it.directoryAccounts.mapValues { (_, quota) ->
                    quota.copy(status = WorkbenchModels.ObservationStatus.STALE)
                } else it.directoryAccounts,
                accountQuota = if (sessResp == null && it.activeSession?.agent == "codex") {
                    WorkbenchModels.mergeCodexQuota(it.accountQuota, null)
                } else it.accountQuota,
                statusLine = if (sessResp == null) {
                    appContext.localizedString(
                        R.string.dir_status_local_cache_msg,
                        sessionResult.exceptionOrNull()?.message ?: appContext.localizedString(R.string.dir_status_waiting_gateway)
                    )
                } else appContext.localizedString(
                    R.string.dir_status_sessions_line,
                    via,
                    parsed.size,
                    if (tlOk) " · APM" else "",
                    stale
                )
            )
        }
        if (!directoryEpoch.isCurrent(reqToken)) return
        if (sessResp != null) onCheckAutoUpdate()
        if (includeTimeline || (wasOffline && sessResp != null)) onFetchUiConfig()
        if (scenario == WorkbenchModels.FixtureScenario.LIVE) {
            if (sessResp != null) TaskNotifications.observeSessions(
                context = appContext,
                store = store,
                sessions = parsed,
                activeForegroundSessionId = state.value.activeSession?.id,
                onInAppComplete = { alert ->
                    val lbl = DreamColors.agentLabel(alert.agent)
                    val verb = appContext.localizedString(if (alert.isError) R.string.dir_toast_task_error else R.string.dir_toast_task_done)
                    showToast(appContext.localizedString(R.string.dir_toast_task_alert, lbl, verb, alert.title))
                }
            )
            withContext(Dispatchers.IO) { refreshDirectoryAccounts(parsed, includeTimeline, readAccounts) }
        }
    }

    private suspend fun fetchDirectoryAccountBatch(): Map<String, WorkbenchModels.AccountQuotaOverview>? {
        return try {
            val response = PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=all", null)
            currentCoroutineContext().ensureActive()
            val accountsObj = response.optJSONObject("accounts")
            if (accountsObj != null) {
                val map = LinkedHashMap<String, WorkbenchModels.AccountQuotaOverview>()
                val keys = accountsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = accountsObj.optJSONObject(key) ?: continue
                    val parsed = WorkbenchModels.parseAccountQuota(obj)
                    if (parsed.accountRef.isNotBlank()) map[parsed.accountRef] = parsed
                }
                map
            } else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun refreshDirectoryAccounts(
        sessions: List<PocketModels.SessionItem>,
        force: Boolean,
        readBatch: suspend () -> Map<String, WorkbenchModels.AccountQuotaOverview>?
    ) {
        val defaultRefs = listOf("codex:local", "antigravity:local")
        val refs = (sessions.mapNotNull { session ->
            session.accountRef?.takeIf { it.isNotBlank() && SessionCapabilities.supportsAccountQuota(session.capabilities) }
        } + defaultRefs).distinct().take(16)
        val current = state.value.directoryAccounts
        val generation = accountConnectionGeneration
        val connGen = currentConnectionGeneration()
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && lastDirectoryAccountsMs > 0L && now - lastDirectoryAccountsMs < ACCOUNT_REFRESH_INTERVAL_MS && current.keys.containsAll(refs)) return
        val batchParsed = readBatch()
        currentCoroutineContext().ensureActive()

        val incoming = if (!batchParsed.isNullOrEmpty()) batchParsed else {
            coroutineScope {
                refs.map { ref ->
                    async {
                        try {
                            val encoded = URLEncoder.encode(ref, "UTF-8")
                            val response = PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=$encoded", null)
                            ensureActive()
                            WorkbenchModels.parseAccountQuota(response).takeIf { it.accountRef == ref }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            current[ref]?.takeUnless { ref == "codex:local" }?.copy(status = WorkbenchModels.ObservationStatus.STALE)
                        }
                    }
                }.awaitAll().filterNotNull().associateBy { it.accountRef }
            }
        }
        if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return
        lastDirectoryAccountsMs = now
        state.update { st ->
            if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return@update st
            val merged = (st.directoryAccounts + incoming).toMutableMap()
            val codex = WorkbenchModels.mergeCodexQuota(st.directoryAccounts["codex:local"], incoming["codex:local"])
            if (codex == null) merged.remove("codex:local") else merged["codex:local"] = codex
            st.copy(directoryAccounts = merged, accountQuota = if (st.activeSession?.agent == "codex") codex else st.accountQuota)
        }
    }

    fun loadMoreSessions() {
        val current = state.value
        if (current.offlineDemoMode) {
            state.update { it.copy(hasMoreSessions = false, loadingMoreSessions = false) }
            return
        }
        if (!current.hasMoreSessions || current.loadingMoreSessions) return
        val offset = rawSessions.length().coerceAtLeast(current.sessions.size)
        val nextLimit = SessionDirectoryPaging.resolveNextPageLimit(offset)
        if (nextLimit <= 0) {
            state.update { it.copy(hasMoreSessions = false, loadingMoreSessions = false) }
            return
        }
        loadMoreSessionsJob?.cancel()
        val connGen = currentConnectionGeneration()
        val expandingIntoCold = !coldHistoryExpanded
        if (expandingIntoCold) {
            coldHistoryExpanded = true
        }
        state.update { it.copy(loadingMoreSessions = true) }
        loadMoreSessionsJob = scope.launch(Dispatchers.IO) {
            try {
                // When expanding beyond the 21-day warm window, fetch full list cleanly without updatedAfterMs.
                val effectiveOffset = if (expandingIntoCold) 0 else offset
                val effectiveLimit = if (expandingIntoCold) (offset + nextLimit).coerceAtMost(HOME_SESSIONS_MAX_LOADED) else nextLimit
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/agents/sessions?agent=all&limit=$effectiveLimit&offset=$effectiveOffset",
                    null
                )
                if (connGen != currentConnectionGeneration()) return@launch
                val incoming = res.optJSONArray("sessions") ?: JSONArray()
                withContext(projectUpdates) {
                    if (connGen != currentConnectionGeneration()) return@withContext
                    val merged = SessionDirectoryPaging.mergeRawSessionPages(
                        existing = rawSessions,
                        incoming = incoming,
                        maxCount = HOME_SESSIONS_MAX_LOADED
                    )
                    val meta = SessionDirectoryPaging.parsePageMeta(
                        body = res,
                        loadedCountAfterMerge = merged.length(),
                        offset = offset,
                        requestedLimit = nextLimit
                    )
                    rawSessions = merged
                    store.saveSessions(merged)
                    store.put("etag_sessions", "")
                    val parsed = mergeFixtureSessionsIfNeeded(parseSessions(merged), state.value.fixtureScenario)
                    val groups = buildProjects(merged, serverTimeline)
                    state.update { st ->
                        if (connGen != currentConnectionGeneration() || st.offlineDemoMode) return@update st
                        st.copy(
                            sessions = parsed,
                            projects = groups,
                            hasMoreSessions = meta.hasMore && incoming.length() > 0,
                            totalSessionCount = maxOf(meta.total, parsed.size),
                            loadingMoreSessions = false
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.update { st ->
                    if (connGen == currentConnectionGeneration()) st.copy(loadingMoreSessions = false) else st
                }
            }
        }
    }

    fun searchSessions(rawQuery: String) {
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

    fun findSessionItem(sid: String): PocketModels.SessionItem? {
        val current = state.value
        current.sessions.firstOrNull { it.id == sid }?.let { return it }
        current.sessionSearchRemoteResults.firstOrNull { it.id == sid }?.let { return it }
        val group = current.projects.firstOrNull { g ->
            g.entries.any { it.optString("kind") == "session" && it.optString("sessionId") == sid }
        } ?: return null
        return sessionsForProject(group).firstOrNull { it.id == sid }
    }

    fun findOrBuildSessionItem(sid: String): PocketModels.SessionItem? {
        val trimmed = sid.trim()
        if (trimmed.isEmpty()) return null
        findSessionItem(trimmed)?.let { return it }
        val ag = trimmed.substringBefore(':', missingDelimiterValue = "codex").lowercase(Locale.ROOT)
        val writable = isFallbackAgentWritable(ag)
        val raw = JSONObject().apply {
            put("id", trimmed)
            put("agent", ag)
            put("title", BacklogModels.shortSessionTag(trimmed).ifBlank { trimmed })
            put("status", "idle")
            put("writable", writable)
            if (writable) {
                put("capabilities", JSONArray().put("send").put("queue").put("steer"))
            }
        }
        return PocketModels.parseSession(raw, store)
    }

    fun sessionsForProject(group: TimelineModel.ProjectGroup, agentFilter: String? = null): List<PocketModels.SessionItem> {
        val current = state.value
        val latest = current.projects.firstOrNull { it.id == group.id } ?: return emptyList()
        return projectMembers(latest, current.sessions, agentFilter) { PocketModels.parseSession(it, store) }
    }

    companion object {
        internal fun capturePreDemoSnapshot(state: AgentPocketUiState): PreDemoLiveSnapshot =
            PreDemoLiveSnapshot(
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
                totalSessionCount = state.totalSessionCount
            )

        internal fun applyOfflineDemoEnterState(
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

        internal fun applyOfflineDemoExitState(
            current: AgentPocketUiState,
            snapshot: PreDemoLiveSnapshot?
        ): AgentPocketUiState {
            if (snapshot == null) {
                val realSessions = current.sessions.filterNot { WorkbenchFixtures.isOfflineDemoSessionId(it.id) }
                return current.copy(
                    offlineDemoMode = false,
                    sessions = realSessions,
                    hasMoreSessions = false,
                    loadingMoreSessions = false,
                    totalSessionCount = realSessions.size,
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

        internal fun isFallbackAgentWritable(agent: String): Boolean {
            val norm = agent.trim().lowercase(Locale.ROOT)
            return norm != "aistudio"
        }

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

    fun fetchCandidateStatusIfCapable(targetSession: PocketModels.SessionItem? = null) {
        val session = targetSession ?: state.value.activeSession ?: return
        val sid = session.id
        if (sid.startsWith("fixture:")) return
        val connGen = currentConnectionGeneration()
        val acctRef = when {
            !session.accountRef.isNullOrBlank() -> session.accountRef
            session.agent == "codex" -> "codex:local"
            session.agent == "antigravity" -> "antigravity:local"
            else -> ""
        }
        val shouldFetchAccount = acctRef.isNotEmpty() &&
            (SessionCapabilities.supportsAccountQuota(session.capabilities) || session.agent in setOf("codex", "antigravity"))
        if (shouldFetchAccount) {
            val generation = accountConnectionGeneration
            state.value.directoryAccounts[acctRef]?.let { cached ->
                state.update { if (it.activeSession?.id == sid && it.accountQuota == null) it.copy(accountQuota = cached) else it }
            }
            scope.launch(Dispatchers.IO) {
                val encAcct = URLEncoder.encode(acctRef, "UTF-8")
                val codex = acctRef == "codex:local"
                for (attempt in 0 until (if (codex) 2 else 1)) {
                    val parsed = try {
                        WorkbenchModels.parseAccountQuota(
                            PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=$encAcct", null)
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
                    state.update { st ->
                        if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return@update st
                        if (codex) return@update withCodexQuota(st, sid, parsed)
                        if (parsed == null) return@update st
                        val nextDir = if (parsed.accountRef.isNotBlank()) st.directoryAccounts + (parsed.accountRef to parsed) else st.directoryAccounts
                        if (st.activeSession?.id == sid) st.copy(accountQuota = parsed, directoryAccounts = nextDir) else st.copy(directoryAccounts = nextDir)
                    }
                    if (!codex || attempt > 0 || parsed?.isSignedOut == true ||
                        parsed?.status == WorkbenchModels.ObservationStatus.UNSUPPORTED ||
                        (parsed?.status == WorkbenchModels.ObservationStatus.AVAILABLE && WorkbenchModels.selectLowestApplicableWindow(parsed, null) != null)) break
                    delay(4500)
                    if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration() || state.value.activeSession?.id != sid) break
                }
            }
        }
        val shouldFetchContext = SessionCapabilities.supportsSessionContext(session.capabilities) ||
            session.agent in setOf("codex", "antigravity")
        if (shouldFetchContext) {
            scope.launch(Dispatchers.IO) {
                try {
                    val encSid = URLEncoder.encode(sid, "UTF-8")
                    val prevRev = state.value.sessionContext
                        ?.takeIf { state.value.activeSession?.id == sid }
                        ?.telemetryRevision
                        ?.takeIf { it.isNotBlank() }
                    val revParam = prevRev?.let { "&ifNoneMatch=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
                    val res = try {
                        PocketHttp.requestConditional(appContext, store, "/api/timeline?view=context&sessionId=$encSid$revParam", prevRev)
                    } catch (_: Exception) {
                        PocketHttp.requestConditional(appContext, store, "/api/agents/sessions/$encSid/context", prevRev)
                    } ?: return@launch
                    if (connGen != currentConnectionGeneration()) return@launch
                    if (res.optBoolean("notModified", false)) return@launch
                    val parsed = WorkbenchModels.parseSessionContext(res)
                    val hasRealPayload = parsed.status != WorkbenchModels.ObservationStatus.UNAVAILABLE ||
                        parsed.inputTokens != null ||
                        parsed.reportedUsedPercent != null ||
                        parsed.calls != null ||
                        parsed.modelLabel != null
                    if (hasRealPayload) {
                        state.update {
                            if (connGen == currentConnectionGeneration() && it.activeSession?.id == sid) {
                                val nextTelemetry = it.sessionTelemetry
                                    ?.takeIf { t -> t.sessionId == sid }
                                    ?.let { t ->
                                        val freshest = selectFreshestSessionContext(t.overview, parsed) ?: parsed
                                        if (freshest !== t.overview) t.copy(overview = freshest, alerts = freshest.alerts) else t
                                    }
                                    ?: it.sessionTelemetry
                                it.copy(
                                    sessionContext = selectFreshestSessionContext(it.sessionContext, parsed) ?: parsed,
                                    sessionTelemetry = nextTelemetry
                                )
                            } else it
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun withCodexQuota(st: AgentPocketUiState, sid: String, incoming: WorkbenchModels.AccountQuotaOverview?): AgentPocketUiState {
        val merged = WorkbenchModels.mergeCodexQuota(st.directoryAccounts["codex:local"], incoming)
        val next = if (merged == null) st.directoryAccounts - "codex:local" else st.directoryAccounts + ("codex:local" to merged)
        return st.copy(directoryAccounts = next, accountQuota = if (st.activeSession?.id == sid) merged else st.accountQuota)
    }

    fun saveConnection(
        mode: String,
        pubUrl: String,
        lanUrl: String,
        relayUrl: String,
        relayInvite: String,
        appKey: String? = null
    ) {
        scope.launch(Dispatchers.IO) {
            saveConnectionSuspend(mode, pubUrl, lanUrl, relayUrl, relayInvite, appKey)
        }
    }

    suspend fun saveConnectionSuspend(
        mode: String,
        pubUrl: String,
        lanUrl: String,
        relayUrl: String,
        relayInvite: String,
        appKey: String? = null
    ): Boolean {
        val values = linkedMapOf(
            "public_base" to PocketHttp.cleanUrl(pubUrl),
            "lan_base" to PocketHttp.cleanUrl(lanUrl),
            "relay_base" to PocketHttp.cleanUrl(relayUrl),
            "relay_invite" to relayInvite.trim(),
            "net_mode" to mode
        )
        if (appKey != null) {
            values["app_key"] = appKey.trim()
        }
        val defaults = mapOf(
            "public_base" to BuildConfigLocal.PUBLIC_BASE_URL,
            "lan_base" to BuildConfigLocal.LAN_BASE_URL,
            "net_mode" to "auto",
            "app_key" to ""
        )
        val persisted = withContext(Dispatchers.IO) {
            synchronized(store) {
                if (values.all { (key, value) -> store.get(key, defaults[key].orEmpty()) == value }) {
                    return@withContext false
                }
                bumpConnectionGeneration()
                val batch = LinkedHashMap<String, String>(values.size + 2).apply {
                    putAll(values)
                    put("last_good_base", "")
                    put("last_good_channel", "")
                }
                store.putAll(batch)
                PocketHttp.clearPreferredLan(store)
            }
            true
        }
        if (!persisted) return false
        withContext(Dispatchers.Main.immediate) {
            projectWritesUnavailable = false
            catalogue = null
            scopedTimeline = null
            lastProjectReadMs = 0L
            writingProjects.clear()
            state.update { it.copy(selectableProjects = emptySet(), projectEditingSupported = false) }
            accountConnectionGeneration++
            directoryRefreshJob?.cancel()
            loadMoreSessionsJob?.cancel()
            sessionSearchJob?.cancel()
            lastDirectoryAccountsMs = 0
            state.update {
                it.copy(
                    directoryAccounts = emptyMap(),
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

    private fun parseSharedChanges(tl: JSONObject?): List<WorkbenchModels.SharedChangeItem> {
        val arr = tl?.optJSONArray("sharedChanges") ?: tl?.optJSONArray("shared_changes") ?: return emptyList()
        val out = mutableListOf<WorkbenchModels.SharedChangeItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val res = o.optJSONObject("resource")
            val owner = res?.takeIf { it.has("projectId") } ?: o
            val projId = if (owner.isNull("projectId")) "" else owner.optString("projectId")
            val resKey = res?.optString("key", "") ?: o.optString("resourceKey", "")
            out.add(
                WorkbenchModels.SharedChangeItem(
                    id = o.optString("id", "chg-$i"),
                    projectId = projId,
                    resourceKey = resKey,
                    revision = o.optInt("resourceRevision", o.optInt("revision", 1)),
                    state = o.optString("state", "effective"),
                    facts = o.optString("facts", o.optString("summary", "")),
                    createdAt = o.optString("createdAt", "")
                )
            )
        }
        return out
    }

    private fun parsePlatformSchedules(tl: JSONObject?): List<WorkbenchModels.PlatformScheduleItem> {
        val arr = tl?.optJSONArray("platformSchedules") ?: tl?.optJSONArray("schedules") ?: return emptyList()
        val out = mutableListOf<WorkbenchModels.PlatformScheduleItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val nextRun = if (o.has("nextRunAt") && !o.isNull("nextRunAt")) o.optLong("nextRunAt", 0L).takeIf { it > 0L } else null
            out.add(
                WorkbenchModels.PlatformScheduleItem(
                    id = o.optString("id", "sched-$i"),
                    platform = o.optString("platform", o.optString("agent", "codex")),
                    kind = o.optString("kind", "schedule"),
                    title = o.optString("title", appContext.localizedString(R.string.dir_default_platform_schedule)),
                    scheduleExpr = o.optString("scheduleExpr", o.optString("cron", "")),
                    nextRunAtSec = nextRun,
                    status = o.optString("status", "active"),
                    editable = o.optBoolean("editable", false)
                )
            )
        }
        return out
    }
}

internal fun shouldClearCachesForGatewayChange(previousGatewayId: String, confirmedGatewayId: String): Boolean =
    previousGatewayId.isNotBlank() && confirmedGatewayId.isNotBlank() && previousGatewayId != confirmedGatewayId


internal fun AgentPocketUiState.pinRow(id: String) =
    sessions.firstOrNull { it.id == id && it.raw?.has("pinned") == true }
        ?: activePinRow?.takeIf { it.id == id }
        ?: activeSession?.takeIf { it.id == id }
        ?: sessions.firstOrNull { it.id == id }

internal fun mergeDirectoryPins(cached: JSONArray, remote: JSONArray): JSONArray? {
    val current = (0 until cached.length()).mapNotNull(cached::optJSONObject)
        .associateBy { it.optString("id") }.toMutableMap()
    val pinFields = listOf("pinned", "pinnedAt", "pinSource")
    var changed = false

    // The session response is a limited page. Only rows returned by the server carry new pin facts.
    for (i in 0 until remote.length()) {
        val row = remote.optJSONObject(i) ?: continue
        val id = row.optString("id")
        if (id.isBlank()) continue
        val old = current[id]
        if (old == null) {
            if (row.optBoolean("pinned")) {
                current[id] = row
                changed = true
            }
            continue
        }

        val cachedCaps = PocketModels.sessionCapabilities(old)
        val canPin = row.optJSONArray("capabilities")?.let { caps ->
            (0 until caps.length()).any { caps.optString(it) == "pin" }
        }
        val capabilityChanged = canPin != null && canPin != ("pin" in cachedCaps)
        val fieldsChanged = pinFields.any { row.has(it) && old.opt(it) != row.opt(it) }
        if (capabilityChanged || fieldsChanged) {
            current[id] = JSONObject(old.toString()).apply {
                for (key in pinFields) if (row.has(key)) put(key, row.get(key))
                if (capabilityChanged) {
                    if (canPin == true) cachedCaps.add("pin") else cachedCaps.remove("pin")
                    put("capabilities", JSONArray(cachedCaps))
                }
            }
            changed = true
        }
    }
    return if (changed) JSONArray(current.values.toList()) else null
}

internal data class ChatStreamConnectionEvidence(
    val sessionId: String,
    val generation: Long,
    val activityElapsedMs: Long
) {
    fun isFresh(activeSessionId: String?, currentGeneration: Long, nowElapsedMs: Long): Boolean =
        sessionId == activeSessionId && generation == currentGeneration &&
            nowElapsedMs - activityElapsedMs in 0 until PocketStreamClient.READ_TIMEOUT_MS.toLong()
}

internal fun shouldRunDirectoryHealthProbe(
    needsHealthRead: Boolean,
    current: PocketModels.ConnectionMeta,
    hasFreshChatStream: Boolean
): Boolean = needsHealthRead && !(hasFreshChatStream && current.online && !current.stale)

internal fun resolveDirectoryConnection(
    directory: PocketModels.ConnectionMeta,
    current: PocketModels.ConnectionMeta,
    liveChat: Boolean,
    health: PocketHttp.PingResult?
): PocketModels.ConnectionMeta {
    if (directory.online && !directory.stale) return directory
    if (health?.ok == true) {
        return PocketModels.ConnectionMeta().apply {
            online = true
            stale = false
            via = health.channel.ifBlank { current.via }
            observedAt = PocketModels.nowIsoUtc()
        }
    }
    if (liveChat) {
        if (current.online && !current.stale) return current
        return PocketModels.ConnectionMeta().apply {
            online = true
            stale = false
            via = current.via.ifBlank { directory.via }.ifBlank { "lan" }
            observedAt = PocketModels.nowIsoUtc()
        }
    }
    return directory
}
