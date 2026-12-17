package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong

internal suspend fun <T> directoryRead(block: suspend () -> T): Result<T> = try {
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

internal fun shouldClearCachesForGatewayChange(previousGatewayId: String, confirmedGatewayId: String): Boolean =
    previousGatewayId.isNotBlank() && confirmedGatewayId.isNotBlank() && previousGatewayId != confirmedGatewayId

internal fun WorkbenchDirectoryController.performResetProgressiveWindowAndRefresh() {
    coldHistoryExpanded = false
    store.put("etag_sessions", "")
    refreshDirectory(includeTimeline = true)
}

private fun WorkbenchDirectoryController.buildProgressiveSessionWindowQuery(): String {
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

internal suspend fun WorkbenchDirectoryController.observeCacheGateway(response: PocketHttp.ConditionalResult?) {
    val observed = PocketHttp.cleanGatewayId(response?.body?.optString("gatewayId").orEmpty())
    if (observed.isEmpty() || observed == cacheGatewayId) return
    if (shouldClearCachesForGatewayChange(cacheGatewayId, observed)) {
        clearPersistedAccountQuotaCache()
        lastDirectoryAccountsMs = 0L
        state.update { it.copy(directoryAccounts = emptyMap(), accountQuota = null) }
        onCacheGatewayChanged()
    }
    store.put("settings_cache_gateway_id", observed)
    cacheGatewayId = observed
}

/** One slot per PC. Cancellation alone cannot stop a blocking HTTP read. */
internal class DirectoryRefreshSlot {
    private var job: Job? = null
    private var generation = -1L
    private var full = false

    @Synchronized
    fun start(epoch: Long, includeTimeline: Boolean, reuseActive: Boolean, launch: () -> Job) {
        if (job?.isActive == true && epoch == generation && (!includeTimeline || (reuseActive && full))) return
        job?.cancel()
        generation = epoch
        full = includeTimeline
        job = launch()
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
        job = null
    }
}

internal fun WorkbenchDirectoryController.performRefreshDirectory(includeTimeline: Boolean): Job {
    val reqToken = directoryEpoch.captureToken()
    return scope.launch(Dispatchers.IO) {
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
            if (includeTimeline || state.value.platformDescriptors.isEmpty()) launch {
                val result = directoryRead {
                    val response = PocketHttp.request(appContext, store, "GET", MobileWireRoutes.PLATFORMS + "?readonly=1", null)
                    PlatformDescriptor.parseCatalogue(response.toString())
                }.getOrNull()
                if (result != null) state.update {
                    if (directoryEpoch.isCurrent(reqToken)) it.copy(platformDescriptors = result) else it
                }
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
                val connection = sessionResponse?.body?.let {
                    PocketModels.parseConnection(it, PocketHttp.activeBase(store))
                }
                val needsHealthRead = sessionResponse == null || connection?.let { !it.online || it.stale } == true
                val freshChatStream = hasFreshChatStream(state.value.activeSession?.id)
                val gatewayHealth = if (directoryEpoch.isCurrent(reqToken) &&
                    shouldRunDirectoryHealthProbe(needsHealthRead, state.value.connMeta, freshChatStream)
                ) PocketHttp.pingAnyHealthyEndpoint(appContext, store) else null
                val sessionRows = sessionResponse?.body?.optJSONArray("sessions")
                    ?: rawSessions.takeIf { sessionResponse?.notModified == true }
                val revision = sessionRows?.optJSONObject(0)?.optString("projectRevision").orEmpty()
                val timelineBody = timeline?.body ?: serverTimeline.takeIf { timeline?.notModified == true }
                val projectCatalogue = if (remote == null) catalogue else remote.getOrNull()
                val consistent = revisionsAgree(
                    listOf(
                        revision,
                        projectCatalogue?.optString("projectRevision").orEmpty(),
                        timelineBody?.optString("projectRevision").orEmpty(),
                        scoped?.optString("projectRevision").orEmpty()
                    )
                )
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
                            body.optBoolean("apmAvailable", true)
                        ) {
                            catalogue = body
                            store.put("project_catalogue:" + connectionScopeId(), body.toString())
                        }
                        if (projectId == selectedProject && scoped != null) {
                            val matching = TimelineModel.fromServer(scoped).all { it.id == projectId }
                            if (matching) scopedTimeline = scoped
                        }
                    }
                    applyDirectoryReads(
                        reqToken,
                        includeTimeline,
                        readProjects,
                        sessions,
                        timeline.takeUnless { keepProjects },
                        keepProjects,
                        gatewayHealth
                    ) {
                        if (prefetchAccounts) accounts.await().getOrNull() else fetchDirectoryAccountBatch()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update {
                if (directoryEpoch.isCurrent(reqToken)) {
                    it.copy(statusLine = appContext.localizedString(R.string.dir_status_refresh_failed, e.message.orEmpty()))
                } else it
            }
        }
    }
}

private suspend fun WorkbenchDirectoryController.applyDirectoryReads(
    reqToken: ConnectionEpochGuard.RequestToken,
    includeTimeline: Boolean,
    readProjects: Boolean,
    sessionResult: Result<PocketHttp.ConditionalResult>,
    tlResp: PocketHttp.ConditionalResult?,
    keepProjects: Boolean,
    gatewayHealth: PocketHttp.PingResult?,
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
    val parsedPlatformCounts: Map<String, Int>?
    if (sessResp == null) {
        list = rawSessions
        directoryChanged = false
        pageMeta = null
        parsedPlatformCounts = null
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
        parsedPlatformCounts = null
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
        if (directoryChanged) {
            store.saveSessions(list)
            lastLoadedSessionsSyncMs = store.sessionsSyncTimestampMs()
        }
        pageMeta = SessionDirectoryPaging.parsePageMeta(
            body = res,
            loadedCountAfterMerge = list.length(),
            offset = 0,
            requestedLimit = SessionDirectoryPaging.resolveRefreshLimit(list.length())
        )
        parsedPlatformCounts = SessionDirectoryPaging.parsePlatformCounts(res)
        cm = PocketModels.parseConnection(res, PocketHttp.activeBase(store)).also {
            if (it.observedAt.isEmpty()) it.observedAt = PocketModels.nowIsoUtc()
        }
    }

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
        when (cm.via) {
            "relay_cache" -> R.string.dir_via_relay_cache
            "relay" -> R.string.dir_via_relay
            "direct_mtls" -> R.string.dir_via_direct_mtls
            else -> R.string.dir_via_lan
        }
    )
    val stale = if (cm.stale && cm.observedAt.isNotEmpty()) {
        appContext.localizedString(R.string.dir_status_observed_suffix, PocketModels.shortTime(cm.observedAt))
    } else ""
    val scenario = state.value.fixtureScenario
    val wasOffline = !state.value.connMeta.online || state.value.connMeta.stale
    val checkedConnection = resolveDirectoryConnection(
        cm, state.value.connMeta, hasFreshChatStream(state.value.activeSession?.id), gatewayHealth
    )
    val nowOffline = !checkedConnection.online || checkedConnection.stale
    if (scenario != WorkbenchModels.FixtureScenario.OFFLINE_STALE && wasOffline != nowOffline) {
        if (nowOffline) {
            val err = sessionResult.exceptionOrNull()
            AppLogManager.log(
                "net_conn",
                "dir_went_offline via=${cm.via} err=${err?.javaClass?.simpleName ?: "null"}: ${err?.message.orEmpty()}"
            )
        } else {
            AppLogManager.log("net_conn", "dir_recovered_online via=${cm.via} sessions=${parsed.size}")
        }
    }
    state.update {
        if (!directoryEpoch.isCurrent(reqToken)) return@update it
        it.copy(
            sessions = parsed,
            hasMoreSessions = pageMeta?.hasMore ?: it.hasMoreSessions,
            totalSessionCount = pageMeta?.total ?: maxOf(it.totalSessionCount, parsed.size),
            platformCounts = parsedPlatformCounts ?: it.platformCounts,
            projects = groups,
            selectableProjects = if (readProjects) TimelineModel.fromServer(catalogue).map { group -> group.id }.toSet() else it.selectableProjects,
            projectEditingSupported = catalogue?.optBoolean("apmAvailable", true) == true && !projectWritesUnavailable,
            sharedChanges = if (parsedChanges.isNotEmpty()) parsedChanges else if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixtureSharedChanges() else emptyList(),
            platformSchedules = if (parsedSchedules.isNotEmpty()) parsedSchedules else if (scenario != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixturePlatformSchedules() else emptyList(),
            connMeta = if (scenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) it.connMeta
            else resolveDirectoryConnection(cm, it.connMeta, hasFreshChatStream(it.activeSession?.id), gatewayHealth),
            hasPairedHost = it.hasPairedHost || sessResp != null,
            rttMs = PocketHttp.effectiveNetworkRttMs(),
            serverTimelineSupported = serverTimeline?.optJSONArray("projects") != null,
            directoryAccounts = if (sessResp == null) {
                AccountQuotaCache.degradeDirectoryAccountsOffline(it.directoryAccounts)
            } else it.directoryAccounts,
            accountQuota = if (sessResp == null) {
                if (it.activeSession?.agent == "codex") {
                    WorkbenchModels.mergeCodexQuota(it.accountQuota, null)
                } else {
                    AccountQuotaCache.mergeAccountQuota(it.accountQuota, null)
                }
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
    if (scenario == WorkbenchModels.FixtureScenario.LIVE) {
        if (sessResp != null) TaskNotifications.observeSessions(
            context = appContext,
            store = store,
            sessions = parsed,
            activeForegroundSessionId = state.value.activeSession?.id,
            onInAppComplete = { alert ->
                val lbl = resolvePlatformLabel(
                    agent = alert.agent,
                    context = appContext,
                    descriptors = state.value.platformDescriptors,
                ).ifBlank { "Agent" }
                val verb = appContext.localizedString(if (alert.isError) R.string.dir_toast_task_error else R.string.dir_toast_task_done)
                showToast(appContext.localizedString(R.string.dir_toast_task_alert, lbl, verb, alert.title))
            }
        )
        if (sessResp != null) onDirectoryRefreshed(parsed)
        withContext(Dispatchers.IO) { refreshDirectoryAccounts(parsed, includeTimeline, readAccounts) }
    }
}

internal fun WorkbenchDirectoryController.performLoadMoreSessions() {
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
                val parsedCounts = SessionDirectoryPaging.parsePlatformCounts(res)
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
                        platformCounts = parsedCounts ?: st.platformCounts,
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

internal fun WorkbenchDirectoryController.performLoadPlatformSessions(
    platform: String,
    force: Boolean = false,
) {
    val agent = platform.trim()
    if (agent.isEmpty()) return
    val current = state.value
    if (current.offlineDemoMode || !current.connMeta.online || current.connMeta.stale) return
    if (!force && agent in current.loadingPlatformAgents) return
    val nowMs = android.os.SystemClock.elapsedRealtime()
    val lastFetched = platformSessionsFetchedAtMs[agent] ?: 0L
    if (!force && agent in current.platformSessionsByAgent && nowMs - lastFetched < 15_000L) return
    platformSessionJobs[agent]?.cancel()
    val connGen = currentConnectionGeneration()
    state.update { it.copy(loadingPlatformAgents = it.loadingPlatformAgents + agent) }
    val job = scope.launch(Dispatchers.IO) {
        try {
            val encodedAgent = URLEncoder.encode(agent, "UTF-8")
            val res = PocketHttp.request(
                appContext,
                store,
                "GET",
                "/api/agents/sessions?agent=$encodedAgent&limit=$HOME_SESSIONS_INITIAL_LIMIT&offset=0",
                null
            )
            if (connGen != currentConnectionGeneration()) return@launch
            val rows = res.optJSONArray("sessions") ?: JSONArray()
            val parsed = parseSessions(rows)
            val totalForAgent = res.optInt("total", parsed.size).coerceAtLeast(parsed.size)
            val serverCounts = SessionDirectoryPaging.parsePlatformCounts(res)
            platformSessionsFetchedAtMs[agent] = android.os.SystemClock.elapsedRealtime()
            state.update { st ->
                if (connGen != currentConnectionGeneration() || st.offlineDemoMode) return@update st
                val nextCounts = LinkedHashMap<String, Int>(st.platformCounts).apply {
                    serverCounts?.forEach { (k, v) -> put(k, v) }
                    put(agent, maxOf(totalForAgent, parsed.size))
                }
                st.copy(
                    platformSessionsByAgent = st.platformSessionsByAgent + (agent to parsed),
                    platformCounts = nextCounts,
                    loadingPlatformAgents = st.loadingPlatformAgents - agent,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.update { st ->
                if (connGen == currentConnectionGeneration()) {
                    st.copy(loadingPlatformAgents = st.loadingPlatformAgents - agent)
                } else st
            }
        }
    }
    platformSessionJobs[agent] = job
}

internal fun WorkbenchDirectoryController.performLaunchPlatformBrowserBridge(platform: String) {
    val agent = platform.trim()
    if (agent.isEmpty()) return
    val current = state.value
    if (current.offlineDemoMode || !current.connMeta.online || agent in current.launchingBridgePlatforms) return
    val connGen = currentConnectionGeneration()
    val label = resolvePlatformLabel(
        agent = agent,
        context = appContext,
        descriptors = current.platformDescriptors,
    ).ifBlank { agent }
    state.update { it.copy(launchingBridgePlatforms = it.launchingBridgePlatforms + agent) }
    scope.launch(Dispatchers.IO) {
        try {
            val encodedAgent = URLEncoder.encode(agent, "UTF-8")
            PocketHttp.request(
                appContext,
                store,
                "POST",
                "/api/agents/platforms/$encodedAgent/launch-bridge",
                JSONObject()
            )
            if (connGen != currentConnectionGeneration()) return@launch
            showToast(appContext.localizedString(R.string.home_browser_bridge_launched_toast, label))
            suspend fun refreshBridgeDescriptor(): Boolean {
                val descriptors = directoryRead {
                    val response = PocketHttp.request(
                        appContext,
                        store,
                        "GET",
                        MobileWireRoutes.PLATFORMS + "?readonly=1",
                        null
                    )
                    PlatformDescriptor.parseCatalogue(response.toString())
                }.getOrNull() ?: return false
                if (connGen != currentConnectionGeneration()) return false
                state.update { st ->
                    if (connGen == currentConnectionGeneration()) st.copy(platformDescriptors = descriptors) else st
                }
                return descriptors[agent]?.browserBridgeConnected == true
            }
            delay(1_500L)
            if (connGen != currentConnectionGeneration()) return@launch
            val connectedNow = refreshBridgeDescriptor()
            loadPlatformSessions(agent, force = true)
            if (!connectedNow) {
                delay(2_500L)
                if (connGen != currentConnectionGeneration()) return@launch
                refreshBridgeDescriptor()
                loadPlatformSessions(agent, force = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (connGen == currentConnectionGeneration()) {
                val detail = e.message?.takeIf { it.isNotBlank() }
                    ?: appContext.localizedString(R.string.dir_err_check_gateway)
                showToast(appContext.localizedString(R.string.home_browser_bridge_launch_failed_toast, label, detail))
            }
        } finally {
            state.update { st ->
                if (connGen == currentConnectionGeneration()) {
                    st.copy(launchingBridgePlatforms = st.launchingBridgePlatforms - agent)
                } else st
            }
        }
    }
}

private fun directoryAgentLabel(agent: String): String =
    resolvePlatformLabel(agent).ifBlank { "Agent" }
