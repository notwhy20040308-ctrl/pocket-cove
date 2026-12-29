package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.R
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class PocketSessionLifecycle(
    private val appContext: Context,
    private val store: PocketStore,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val scope: CoroutineScope,
    private val directory: WorkbenchDirectoryController,
    private val history: SessionHistoryController,
    private val backlog: BacklogController,
    private val offlineDemoEntitySeq: AtomicInteger,
    private val openChat: (PocketModels.SessionItem) -> Unit,
    private val closeChatToHome: () -> Unit,
    private val showToast: (String) -> Unit,
) {
    private var preferredRouteProbe: kotlinx.coroutines.Job? = null
    private var lastPreferredRouteProbeMs = -45_000L
    private val probeCoordinator = ConnectionProbeCoordinator()
    val reconnecting: StateFlow<Boolean> = probeCoordinator.reconnecting

    @Volatile
    private var appInForeground: Boolean = true

    @Volatile
    private var lastObservedRouteKind: String = ""

    @Volatile
    private var lastObservedBaseUrl: String = ""

    fun refreshWorkspaces() {
        if (state.value.offlineDemoMode) {
            state.update { st ->
                val merged = (OfflineDemoPackRepository.demoWorkspaces() + st.availableWorkspaces)
                    .distinctBy { it.lowercase(Locale.ROOT) }
                st.copy(availableWorkspaces = merged)
            }
            return
        }
        directory.refreshWorkspaces()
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
        if (state.value.offlineDemoMode) {
            val cleanAgent = agent.trim().lowercase(Locale.ROOT).ifEmpty { "codex" }
            val seq = offlineDemoEntitySeq.incrementAndGet()
            val sid = "${WorkbenchFixtures.OFFLINE_DEMO_PREFIX}$cleanAgent-custom-$seq"
            val nowMs = System.currentTimeMillis()
            val nowIso = PocketModels.nowIsoUtc()
            val projectKey = ProjectCoordinatorStore.normalizeProjectKey(
                cwd.trim().ifEmpty { OfflineDemoShowcaseData.DEMO_PROJECT_GATEWAY }
            )
            val display = title.trim().ifEmpty {
                initialMessage.trim().take(36).ifEmpty { "$cleanAgent · $projectKey" }
            }
            val caps = listOf("read", "observe", "send", "steer", "interruptTurn", "cancelQueued", "modelSettings", "sessionOutline")
            val rawObj = JSONObject().apply {
                put("id", sid)
                put("agent", cleanAgent)
                put("title", display)
                put("displayTitle", display)
                put("preview", initialMessage.trim().take(80))
                put("status", "idle")
                put("writable", true)
                put("updatedAt", nowIso)
                put("timestampMs", nowMs)
                put("cwd", cwd.trim().ifEmpty { OfflineDemoShowcaseData.DEMO_WORKSPACES.first() })
                put("modelId", if (cleanAgent == "antigravity") "gemini-3.5-pro" else "gpt-5.4")
                put("accountRef", if (cleanAgent == "antigravity") "demo:antigravity" else "demo:codex")
                put("capabilities", JSONArray(caps))
                put("slashCatalog", JSONObject().put("scopeId", "demo:$cleanAgent").put("catalogRevision", "demo-slash-v1").put("availability", "available"))
                put("project", JSONObject().put("id", projectKey).put("name", projectKey))
            }
            val created = PocketModels.SessionItem().apply {
                id = sid
                this.agent = cleanAgent
                nativeId = "demo-custom-$seq"
                displayTitle = display
                preview = initialMessage.trim().take(80)
                status = "idle"
                writable = true
                updatedAt = nowIso
                timestampMs = nowMs
                projectId = projectKey
                projectName = projectKey
                projectSource = "path"
                projectColor = 0xFF0E9F8A.toInt()
                accountRef = if (cleanAgent == "antigravity") "demo:antigravity" else "demo:codex"
                modelId = if (cleanAgent == "antigravity") "gemini-3.5-pro" else "gpt-5.4"
                capabilities.addAll(caps)
                raw = rawObj
            }
            if (initialMessage.isNotBlank()) {
                history.appendOfflineDemoMessage(
                    sid,
                    JSONObject().apply {
                        put("id", "demo-user-init-$seq")
                        put("role", "user")
                        put("text", initialMessage.trim())
                        put("createdAt", nowIso)
                        put("timestampMs", nowMs)
                        put("status", "final")
                    }
                )
                history.appendOfflineDemoMessage(
                    sid,
                    JSONObject().apply {
                        put("id", "demo-asst-init-$seq")
                        put("role", "assistant")
                        put("text", OfflineDemoPackRepository.simulatedReply(sid, cleanAgent, initialMessage.trim(), appContext))
                        put("createdAt", PocketModels.nowIsoUtc())
                        put("timestampMs", System.currentTimeMillis())
                        put("status", "final")
                    }
                )
            }
            state.update { st ->
                val nextSessions = listOf(created) + st.sessions.filterNot { it.id == sid }
                st.copy(
                    sessions = nextSessions,
                    totalSessionCount = nextSessions.size,
                    projects = WorkbenchFixtures.offlineDemoProjects(nextSessions)
                )
            }
            onSuccess(created)
            openChat(created)
            showToast(appContext.localizedString(R.string.dir_toast_created, created.displayTitle))
            return
        }
        directory.createSession(
            agent = agent,
            cwd = cwd,
            title = title,
            initialMessage = initialMessage,
            onSuccess = onSuccess,
            onError = onError,
            approvalPolicy = approvalPolicy,
            sandbox = sandbox
        )
    }

    fun setSessionPin(id: String, pinned: Boolean) {
        if (state.value.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(id)) {
            val nowIso = if (pinned) PocketModels.nowIsoUtc() else null
            state.update { st ->
                fun updateItem(item: PocketModels.SessionItem): PocketModels.SessionItem {
                    val nextRaw = JSONObject(item.raw?.toString() ?: "{}")
                        .put("id", item.id)
                        .put("pinned", pinned)
                        .put("pinnedAt", nowIso ?: JSONObject.NULL)
                        .put("pinSource", "mobile")
                    return PocketModels.parseSession(nextRaw, null)
                }
                val nextSessions = st.sessions.map { if (it.id == id) updateItem(it) else it }
                val nextActive = st.activeSession?.let { if (it.id == id) updateItem(it) else it }
                st.copy(
                    sessions = nextSessions,
                    activeSession = nextActive,
                    activePinRow = if (st.activeSession?.id == id) nextActive else st.activePinRow
                )
            }
            return
        }
        directory.setSessionPin(id, pinned)
    }

    fun archiveSession(session: PocketModels.SessionItem) {
        if (state.value.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(session.id)) {
            val sid = session.id
            val wasActive = state.value.activeSession?.id == sid
            state.update { st ->
                val nextSessions = st.sessions.filterNot { it.id == sid }
                st.copy(
                    sessions = nextSessions,
                    totalSessionCount = nextSessions.size,
                    projects = WorkbenchFixtures.offlineDemoProjects(nextSessions)
                )
            }
            if (wasActive) closeChatToHome()
            ArchivedSessionsCache.offlineDemoShared.clear()
            showToast(appContext.localizedString(R.string.dir_toast_archived, session.displayTitle))
            return
        }
        directory.archiveSession(session)
    }

    fun setAppForeground(foreground: Boolean) {
        appInForeground = foreground
        history.setForeground(foreground)
    }

    fun resumeStreamIfActive() {
        if (!appInForeground) return
        history.resumeStreamIfActive()
        if (!state.value.offlineDemoMode) {
            backlog.refreshIfStale(minIntervalMs = 3_000L, silent = true)
        }
    }

    internal fun onPrivateLanPromoted(hostId: String, binding: LanPathBinding, rttMs: Long) {
        if (!appInForeground || hostId != store.hostId) return
        scope.launch {
            if (!appInForeground) return@launch
            val snap = state.value
            if (snap.offlineDemoMode || snap.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) {
                return@launch
            }
            if (!binding.isStillValid(
                    LocalWifiTracker.snapshot(),
                    PocketHttp.expectedGatewayId(store),
                    PocketHttpRouting.pairingVersion(store),
                )
            ) {
                return@launch
            }
            val alreadySamePrivateLan = isAlreadyOnSamePrivateLan(
                online = snap.connMeta.online,
                stale = snap.connMeta.stale,
                observedRouteKind = lastObservedRouteKind,
                observedBaseUrl = lastObservedBaseUrl,
                promotedLanUrl = binding.cleanLanUrl,
            )
            lastObservedRouteKind = "lan"
            lastObservedBaseUrl = binding.cleanLanUrl
            applyProbeConnectionState(
                connected = true,
                reportedChannel = "lan",
                activeEndpointChannel = "lan",
                observedRttMs = rttMs,
            )
            AppLogManager.log(
                "net_conn",
                "lan_promoted_live mode=${binding.mode} rtt=${rttMs}ms alreadySamePrivateLan=$alreadySamePrivateLan"
            )
            if (!alreadySamePrivateLan) {
                if (snap.activeSession != null) {
                    history.onConnectionChanged()
                }
                directory.refreshDirectory(includeTimeline = true)
            }
        }
    }

    fun preferFasterConnection(
        networkRecovered: Boolean = false,
        fromForegroundResume: Boolean = false,
    ) {
        if (!appInForeground) return
        scope.launch {
            if (!appInForeground) return@launch
            val snap = state.value
            if (snap.offlineDemoMode || snap.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) {
                return@launch
            }
            val curConn = snap.connMeta
            val currentlyOffline = !curConn.online || curConn.stale
            val degradedRtt = snap.rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS
            val needsAuthoritativeCheck = shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = networkRecovered,
                currentlyOffline = currentlyOffline,
                rttMs = snap.rttMs,
                fromForegroundResume = fromForegroundResume,
            )
            val now = android.os.SystemClock.elapsedRealtime()
            val minIntervalMs = if (needsAuthoritativeCheck) 2_500L else 45_000L
            if (!networkRecovered && (preferredRouteProbe?.isActive == true ||
                    now - lastPreferredRouteProbeMs < minIntervalMs)) {
                return@launch
            }
            if (networkRecovered && preferredRouteProbe?.isActive == true) {
                preferredRouteProbe?.cancel()
            }
            lastPreferredRouteProbeMs = now
            val gen = probeCoordinator.nextGeneration()
            if (needsAuthoritativeCheck) {
                PocketHttp.clearRouteCooldowns()
                PocketHttp.markForegroundResumed()
                AppLogManager.log(
                    "net_conn",
                    "preferFasterConnection trigger recovered=$networkRecovered resume=$fromForegroundResume offline=$currentlyOffline degradedRtt=$degradedRtt via=${curConn.via}"
                )
            }
            preferredRouteProbe = scope.launch {
                if (!appInForeground) return@launch
                val probeOutcome = withContext(Dispatchers.IO) {
                    if (networkRecovered || fromForegroundResume) {
                        PocketHttp.maybeScheduleLanPromotion(appContext, store)
                    }
                    val prevEp = PocketHttp.activeEndpoint(appContext, store)
                    val beforeGw = PocketHttp.knownGatewayId(store, prevEp)
                    // Recovery already checks the paired routes. Don't wait for the same
                    // unavailable PC twice before considering a working alternative.
                    val switchedToFaster = !needsAuthoritativeCheck &&
                        PocketHttp.probeAndPreferFasterEndpoint(appContext, store)
                    val ping = if (!switchedToFaster && needsAuthoritativeCheck) {
                        PocketHttp.pingAnyHealthyEndpoint(appContext, store)
                    } else null
                    val curEp = PocketHttp.activeEndpoint(appContext, store)
                    val afterGw = PocketHttp.knownGatewayId(store, curEp)
                    val healthy = switchedToFaster || (ping?.ok == true)
                    val rttMs = when {
                        ping?.ok == true && ping.rttMs > 0L -> ping.rttMs
                        healthy -> PocketHttp.effectiveNetworkRttMs()
                        else -> -1L
                    }
                    AutoRouteProbeOutcome(
                        previous = prevEp,
                        current = curEp,
                        switchedToFaster = switchedToFaster,
                        sameGateway = beforeGw.isNotEmpty() && beforeGw == afterGw,
                        healthy = healthy,
                        reportedChannel = ping?.channel?.takeIf { it.isNotBlank() } ?: curEp?.channel,
                        observedRttMs = rttMs,
                    )
                }
                if (!appInForeground || !probeCoordinator.isLatest(gen)) return@launch
                val routeChanged = probeOutcome.previous?.channel != probeOutcome.current?.channel ||
                    probeOutcome.previous?.baseUrl != probeOutcome.current?.baseUrl ||
                    probeOutcome.previous?.bindingRouteIdentity().orEmpty() != probeOutcome.current?.bindingRouteIdentity().orEmpty()
                if (probeOutcome.healthy) {
                    probeOutcome.current?.let { ep ->
                        lastObservedRouteKind = PocketHttp.displayRouteKind(ep, store)
                        lastObservedBaseUrl = ep.baseUrl
                    }
                    val resolvedVia = probeOutcome.reportedChannel?.takeIf { it.isNotBlank() }
                        ?: store.get("last_good_channel", "").takeIf { it.isNotBlank() }
                        ?: state.value.connMeta.via
                    applyProbeConnectionState(
                        connected = true,
                        reportedChannel = resolvedVia,
                        activeEndpointChannel = probeOutcome.current?.channel,
                        observedRttMs = probeOutcome.observedRttMs,
                    )
                    AppLogManager.log(
                        "net_conn",
                        "auto_route_recovered via=$resolvedVia rtt=${probeOutcome.observedRttMs}ms switched=${probeOutcome.switchedToFaster} routeChanged=$routeChanged"
                    )
                }
                val activeSessionId = state.value.activeSession?.id
                if (probeOutcome.switchedToFaster || routeChanged) {
                    if (shouldReconnectActiveChatAfterProbe(
                            activeSessionId = activeSessionId,
                            forceReconnect = networkRecovered && routeChanged,
                            previousChannel = probeOutcome.previous?.channel,
                            previousBaseUrl = probeOutcome.previous?.baseUrl,
                            currentChannel = probeOutcome.current?.channel,
                            currentBaseUrl = probeOutcome.current?.baseUrl,
                            hasFreshChatStream = directory.hasFreshChatStream(activeSessionId),
                            previousBindingIdentity = probeOutcome.previous?.bindingRouteIdentity().orEmpty(),
                            currentBindingIdentity = probeOutcome.current?.bindingRouteIdentity().orEmpty(),
                        ) && (!probeOutcome.sameGateway || routeChanged || !directory.hasFreshChatStream(activeSessionId))
                    ) {
                        history.onConnectionChanged()
                    }
                    directory.refreshDirectory(includeTimeline = true)
                } else if (needsAuthoritativeCheck) {
                    directory.refreshDirectory(includeTimeline = true, reuseActive = !networkRecovered && !currentlyOffline)
                    val alreadySyncingFromResume = !networkRecovered && !currentlyOffline &&
                        history.hasRecentForegroundSync(activeSessionId)
                    if (activeSessionId != null && !alreadySyncingFromResume &&
                        (!directory.hasFreshChatStream(activeSessionId) || currentlyOffline || networkRecovered)
                    ) {
                        history.resumeStreamIfActive()
                    }
                }
            }
        }
    }

    suspend fun tryImmediateOfflineRecovery(): Boolean {
        if (!appInForeground) return false
        val snap = state.value
        if (snap.offlineDemoMode || snap.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) return false
        if (snap.connMeta.online && !snap.connMeta.stale) return true
        val previousGateway = PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
        val ping = withContext(Dispatchers.IO) {
            PocketHttp.clearRouteCooldowns()
            PocketHttp.markForegroundResumed()
            PocketHttp.pingAnyHealthyEndpoint(appContext, store)
        }
        if (!appInForeground || !ping.ok) return false
        lastObservedRouteKind = ping.routeKind.ifBlank {
            PocketHttp.displayRouteKind(PocketHttp.Endpoint(ping.baseUrl, ping.channel), store)
        }
        lastObservedBaseUrl = ping.baseUrl
        val recoveredChannel = ping.channel.ifBlank { store.get("last_good_channel", "").ifBlank { "lan" } }
        state.update { st ->
            if (st.offlineDemoMode || st.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) st
            else st.copy(
                connMeta = PocketModels.ConnectionMeta().apply {
                    via = recoveredChannel
                    observedAt = PocketModels.nowIsoUtc()
                    online = true
                    stale = false
                },
                rttMs = if (ping.rttMs > 0L) ping.rttMs else st.rttMs,
            )
        }
        AppLogManager.log("net_conn", "offline_auto_recovered via=$recoveredChannel rtt=${ping.rttMs}ms")
        val activeSessionId = state.value.activeSession?.id
        val observedGateway = PocketHttp.knownGatewayId(store, PocketHttp.Endpoint(ping.baseUrl, ping.channel))
        val sameGateway = previousGateway.isNotEmpty() && previousGateway == observedGateway
        if (activeSessionId != null && (!sameGateway || !directory.hasFreshChatStream(activeSessionId))) {
            history.onConnectionChanged()
        }
        directory.refreshDirectory(includeTimeline = true)
        return true
    }

    private data class AutoRouteProbeOutcome(
        val previous: PocketHttp.Endpoint?,
        val current: PocketHttp.Endpoint?,
        val switchedToFaster: Boolean,
        val sameGateway: Boolean,
        val healthy: Boolean,
        val reportedChannel: String?,
        val observedRttMs: Long,
    )

    private data class ProbeExecutionResult(
        val previous: PocketHttp.Endpoint?,
        val report: ConnectionProbe,
        val current: PocketHttp.Endpoint?,
        val observedRttMs: Long,
    )

    private fun applyProbeConnectionState(
        connected: Boolean,
        reportedChannel: String?,
        activeEndpointChannel: String?,
        observedRttMs: Long,
    ) {
        val nowObservedAt = PocketModels.nowIsoUtc()
        state.update { st ->
            if (st.offlineDemoMode || st.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) st
            else {
                val update = resolveReconnectMetaUpdate(
                    connected = connected,
                    reportedChannel = reportedChannel,
                    activeEndpointChannel = activeEndpointChannel,
                    previousVia = st.connMeta.via,
                    observedRttMs = observedRttMs,
                    previousRttMs = st.rttMs,
                    observedAt = nowObservedAt,
                )
                st.copy(
                    connMeta = PocketModels.ConnectionMeta().apply {
                        this.via = update.via
                        this.observedAt = update.observedAt
                        this.online = update.online
                        this.stale = update.stale
                    },
                    rttMs = update.rttMs,
                )
            }
        }
    }

    private fun localizedChannelLabel(channel: String): String = when (channel.trim()) {
        "relay" -> appContext.localizedString(R.string.settings_conn_transport_relay)
        "direct_mtls", "public" -> appContext.localizedString(R.string.settings_conn_transport_direct)
        "lan" -> appContext.localizedString(R.string.settings_conn_transport_lan)
        else -> appContext.localizedString(R.string.settings_conn_transport_gateway)
    }

    fun forceReconnectAndRefresh(onDone: ((ConnectionProbe) -> Unit)? = null) {
        val deferred = probeCoordinator.launchSingleFlightForced(scope) { gen ->
            preferredRouteProbe?.join()
            val outcome = withContext(Dispatchers.IO) {
                PocketHttp.clearRouteCooldowns()
                PocketHttp.invalidateLanAdmissionForManualRetry(store)
                PocketHttp.markForegroundResumed()
                val prev = PocketHttp.activeEndpoint(appContext, store)
                PocketHttp.probeAndPreferFasterEndpoint(appContext, store)
                val startedMs = android.os.SystemClock.elapsedRealtime()
                val rep = PocketHttp.probeHealth(appContext, store)
                val elapsedMs = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
                val cur = PocketHttp.activeEndpoint(appContext, store)
                val rttMs = if (rep.isConnected()) {
                    PocketHttp.effectiveNetworkRttMs().takeIf { it > 0L } ?: elapsedMs
                } else {
                    -1L
                }
                ProbeExecutionResult(prev, rep, cur, rttMs)
            }
            val connected = outcome.report.isConnected()
            val resolvedVia = outcome.current?.channel?.takeIf { it.isNotBlank() }
                ?: store.get("last_good_channel", "").takeIf { it.isNotBlank() }
                ?: state.value.connMeta.via
            if (probeCoordinator.isLatest(gen)) {
                if (connected) {
                    outcome.current?.let { ep ->
                        lastObservedRouteKind = PocketHttp.displayRouteKind(ep, store)
                        lastObservedBaseUrl = ep.baseUrl
                    }
                }
                applyProbeConnectionState(
                    connected = connected,
                    reportedChannel = resolvedVia,
                    activeEndpointChannel = outcome.current?.channel,
                    observedRttMs = outcome.observedRttMs,
                )
                AppLogManager.log(
                    "net_conn",
                    "force_reconnect ok=$connected via=$resolvedVia rtt=${outcome.observedRttMs}ms activeSession=${state.value.activeSession?.id ?: "none"}"
                )
                val activeSessionId = state.value.activeSession?.id
                if (shouldReconnectActiveChatAfterProbe(
                        activeSessionId = activeSessionId,
                        forceReconnect = true,
                        previousChannel = outcome.previous?.channel,
                        previousBaseUrl = outcome.previous?.baseUrl,
                        currentChannel = outcome.current?.channel,
                        currentBaseUrl = outcome.current?.baseUrl,
                        hasFreshChatStream = directory.hasFreshChatStream(activeSessionId),
                        previousBindingIdentity = outcome.previous?.bindingRouteIdentity().orEmpty(),
                        currentBindingIdentity = outcome.current?.bindingRouteIdentity().orEmpty(),
                    )
                ) {
                    history.onConnectionChanged()
                }
                directory.refreshDirectory(includeTimeline = true)
                val toastMsg = if (connected) {
                    val transportLabel = localizedChannelLabel(resolvedVia)
                    if (outcome.observedRttMs > 0L) {
                        appContext.localizedString(
                            R.string.conn_reconnect_toast_online_rtt,
                            transportLabel,
                            outcome.observedRttMs,
                        )
                    } else {
                        appContext.localizedString(
                            R.string.conn_reconnect_toast_online,
                            transportLabel,
                        )
                    }
                } else {
                    appContext.localizedString(R.string.conn_reconnect_toast_unreachable)
                }
                showToast(toastMsg)
            } else {
                AppLogManager.log(
                    "net_conn",
                    "force_reconnect_stale_ignored gen=$gen ok=$connected via=$resolvedVia"
                )
            }
            outcome.report
        }
        if (onDone != null) {
            scope.launch {
                onDone(deferred.await())
            }
        }
    }

    fun probeHealth(onResult: (ConnectionProbe) -> Unit) {
        val gen = probeCoordinator.nextGeneration()
        scope.launch {
            preferredRouteProbe?.join()
            val outcome = withContext(Dispatchers.IO) {
                PocketHttp.clearRouteCooldowns()
                PocketHttp.invalidateLanAdmissionForManualRetry(store)
                val prev = PocketHttp.activeEndpoint(appContext, store)
                PocketHttp.probeAndPreferFasterEndpoint(appContext, store)
                val startedMs = android.os.SystemClock.elapsedRealtime()
                val rep = PocketHttp.probeHealth(appContext, store)
                val elapsedMs = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
                val cur = PocketHttp.activeEndpoint(appContext, store)
                val rttMs = if (rep.isConnected()) {
                    PocketHttp.effectiveNetworkRttMs().takeIf { it > 0L } ?: elapsedMs
                } else {
                    -1L
                }
                ProbeExecutionResult(prev, rep, cur, rttMs)
            }
            if (probeCoordinator.isLatest(gen)) {
                if (outcome.report.isConnected()) {
                    val resolvedVia = outcome.current?.channel?.takeIf { it.isNotBlank() }
                        ?: store.get("last_good_channel", "").takeIf { it.isNotBlank() }
                        ?: state.value.connMeta.via
                    applyProbeConnectionState(
                        connected = true,
                        reportedChannel = resolvedVia,
                        activeEndpointChannel = outcome.current?.channel,
                        observedRttMs = outcome.observedRttMs,
                    )
                }
                val activeSessionId = state.value.activeSession?.id
                if (shouldReconnectActiveChatAfterProbe(
                        activeSessionId = activeSessionId,
                        forceReconnect = false,
                        previousChannel = outcome.previous?.channel,
                        previousBaseUrl = outcome.previous?.baseUrl,
                        currentChannel = outcome.current?.channel,
                        currentBaseUrl = outcome.current?.baseUrl,
                        hasFreshChatStream = directory.hasFreshChatStream(activeSessionId),
                        previousBindingIdentity = outcome.previous?.bindingRouteIdentity().orEmpty(),
                        currentBindingIdentity = outcome.current?.bindingRouteIdentity().orEmpty(),
                    )
                ) {
                    history.onConnectionChanged()
                }
                directory.refreshDirectory(includeTimeline = true)
            }
            onResult(outcome.report)
        }
    }

}

internal class ConnectionProbeCoordinator {
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val _reconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = _reconnecting.asStateFlow()

    private var activeForced: Deferred<Any?>? = null

    fun nextGeneration(): Long = generation.incrementAndGet()

    fun isLatest(gen: Long): Boolean = generation.get() == gen

    @Suppress("UNCHECKED_CAST")
    fun <T> launchSingleFlightForced(
        scope: CoroutineScope,
        block: suspend (gen: Long) -> T,
    ): Deferred<T> {
        synchronized(lock) {
            val existing = activeForced
            if (existing != null && existing.isActive) {
                return existing as Deferred<T>
            }
            val gen = nextGeneration()
            _reconnecting.value = true
            lateinit var created: Deferred<Any?>
            fun releaseIfOwned() {
                synchronized(lock) {
                    if (activeForced === created) {
                        activeForced = null
                        _reconnecting.value = false
                    }
                }
            }
            created = scope.async(start = CoroutineStart.LAZY) {
                try {
                    block(gen)
                } finally {
                    releaseIfOwned()
                }
            }
            activeForced = created
            created.invokeOnCompletion { releaseIfOwned() }
            created.start()
            return created as Deferred<T>
        }
    }
}

internal data class ReconnectMetaUpdate(
    val online: Boolean,
    val stale: Boolean,
    val via: String,
    val observedAt: String,
    val rttMs: Long,
)

internal fun resolveReconnectMetaUpdate(
    connected: Boolean,
    reportedChannel: String?,
    activeEndpointChannel: String?,
    previousVia: String,
    observedRttMs: Long,
    previousRttMs: Long,
    observedAt: String,
): ReconnectMetaUpdate {
    val resolvedVia = reportedChannel?.trim().orEmpty()
        .ifBlank { activeEndpointChannel?.trim().orEmpty() }
        .ifBlank { previousVia.trim() }
        .ifBlank { "lan" }
    val resolvedRttMs = if (connected && observedRttMs > 0L) observedRttMs else previousRttMs
    return ReconnectMetaUpdate(
        online = connected,
        stale = !connected,
        via = resolvedVia,
        observedAt = observedAt,
        rttMs = resolvedRttMs,
    )
}

internal fun shouldReconnectActiveChatAfterProbe(
    activeSessionId: String?,
    forceReconnect: Boolean,
    previousChannel: String?,
    previousBaseUrl: String?,
    currentChannel: String?,
    currentBaseUrl: String?,
    hasFreshChatStream: Boolean,
    previousBindingIdentity: String = "",
    currentBindingIdentity: String = "",
): Boolean {
    val routeChanged = previousChannel != currentChannel ||
        previousBaseUrl != currentBaseUrl ||
        previousBindingIdentity != currentBindingIdentity
    if (routeChanged) return true
    if (activeSessionId.isNullOrBlank()) return false
    return forceReconnect || !hasFreshChatStream
}

internal fun shouldTriggerAuthoritativeAutoRecovery(
    networkRecovered: Boolean,
    currentlyOffline: Boolean,
    rttMs: Long,
    fromForegroundResume: Boolean,
): Boolean = networkRecovered ||
    currentlyOffline ||
    fromForegroundResume ||
    rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS

internal fun isAlreadyOnSamePrivateLan(
    online: Boolean,
    stale: Boolean,
    observedRouteKind: String,
    observedBaseUrl: String,
    promotedLanUrl: String,
): Boolean {
    if (!online || stale) return false
    if (observedRouteKind != "lan") return false
    val cleanPromoted = PocketHttpRouting.cleanUrl(promotedLanUrl)
    val cleanObserved = PocketHttpRouting.cleanUrl(observedBaseUrl)
    return cleanPromoted.isNotEmpty() && cleanObserved == cleanPromoted
}
