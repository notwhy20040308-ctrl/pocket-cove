package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.SessionTelemetryModels.SessionTelemetrySnapshot as Snapshot
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId

internal fun selectFreshestSessionContext(
    first: WorkbenchModels.SessionContextSnapshot?,
    second: WorkbenchModels.SessionContextSnapshot?
): WorkbenchModels.SessionContextSnapshot? {
    if (first == null) return second
    if (second == null) return first
    if (first.status == WorkbenchModels.ObservationStatus.UNAVAILABLE &&
        second.status != WorkbenchModels.ObservationStatus.UNAVAILABLE
    ) return second
    if (second.status == WorkbenchModels.ObservationStatus.UNAVAILABLE &&
        first.status != WorkbenchModels.ObservationStatus.UNAVAILABLE
    ) return first
    val t1 = first.observedAt.trim()
    val t2 = second.observedAt.trim()
    return when {
        t2.isNotEmpty() && t1.isEmpty() -> second
        t1.isNotEmpty() && t2.isEmpty() -> first
        t2.isNotEmpty() && t1.isNotEmpty() && t2 >= t1 -> second
        t2.isNotEmpty() && t1.isNotEmpty() -> first
        else -> second
    }
}

internal fun isUnactionableTelemetryAlert(
    alert: SessionTelemetryModels.TelemetryAlert,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): Boolean = visualPolicy.isAlertSuppressed(alert.code)

internal fun filterHeaderBannerAlerts(
    alerts: List<SessionTelemetryModels.TelemetryAlert>,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): List<SessionTelemetryModels.TelemetryAlert> = alerts.filterNot { isUnactionableTelemetryAlert(it, visualPolicy) }

/**
 * Single source of truth for session alerts shared across the chat top bar and telemetry sheet.
 * Respects hot-reloadable [UiVisualPolicy.suppressedAlertCodes] (default: `cache_drop`, `near_compaction`).
 */
internal fun selectFreshestSessionAlerts(
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    ctx: WorkbenchModels.SessionContextSnapshot?,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): List<SessionTelemetryModels.TelemetryAlert> {
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)
    val rawAlerts = when {
        activeCtx == null -> telemetry?.alerts.orEmpty()
        telemetry?.overview != null && activeCtx === telemetry.overview ->
            telemetry.alerts.ifEmpty { activeCtx.alerts }
        else -> activeCtx.alerts
    }
    if (activeCtx?.status == WorkbenchModels.ObservationStatus.STALE) return emptyList()
    val pct = activeCtx?.occupancyPercent()
    return rawAlerts.filterNot { alert ->
        isUnactionableTelemetryAlert(alert, visualPolicy) ||
            (alert.code.equals("near_compaction", ignoreCase = true) && pct != null && pct < CONTEXT_WARN_THRESHOLD_PCT)
    }
}

internal class SessionTelemetryQueries(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    private val initialStepLimit = 40
    private class Entry {
        val mutex = Mutex()
        var snapshot: Snapshot? = null
        var verifiedAt: Long? = null
        var headBusy = false
        var pageBusy = false
    }

    // Entry state belongs to the ViewModel's main scope. HTTP and file work run on IO.
    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val disk = SessionTelemetryDiskCache(appContext.noBackupFilesDir, legacyCacheDir = appContext.cacheDir)

    init {
        scope.launch {
            state.map { Triple(it.activeSession?.id, it.sessionTelemetryAgentScope, it.connMeta.online) }
                .distinctUntilChanged()
                .collectLatest { (sid, agentScope, online) ->
                    if (sid == null || sid.startsWith("fixture:")) return@collectLatest
                    val key = "$sid::$agentScope"
                    if (cache[key]?.let { it.snapshot != null || it.headBusy } != true) {
                        val epoch = disk.generation
                        val saved = withContext(Dispatchers.IO) { disk.read(key) }
                        if (saved != null && epoch == disk.generation) {
                            val entry = cache.getOrPut(key) { Entry() }
                            if (entry.snapshot == null) {
                                entry.snapshot = saved
                                publish(sid, agentScope, entry)
                            }
                            trim()
                        }
                    }
                    // High-priority background sync on open so context occupancy is fresh without tapping the card.
                    if (online && !WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
                        val active = state.value.activeSession
                        if (active != null && active.id == sid &&
                            (SessionCapabilities.supportsSessionTelemetry(active.capabilities) ||
                                state.value.platformDescriptors[active.agent]?.capabilities?.contains("supportsTelemetry") == true)
                        ) {
                            fetchHead(agentScope, forceRefresh = false)
                        }
                    }
                }
        }
    }

    fun clearCache() {
        cache.clear()
        disk.clear()
        state.update { it.copy(sessionTelemetry = null, sessionTelemetryLoading = false,
            sessionTelemetryLoadingMore = false, sessionTelemetryError = null) }
    }

    private fun trim() {
        val entries = cache.entries.iterator()
        while (cache.size > 16 && entries.hasNext()) {
            val entry = entries.next().value
            if (!entry.headBusy && !entry.pageBusy) entries.remove()
        }
    }

    fun fetchSessionTelemetry(agentScope: String, forceRefresh: Boolean) {
        scope.launch { fetchHead(agentScope, forceRefresh) }
    }

    private suspend fun fetchHead(agentScope: String, forceRefresh: Boolean) {
        val session = state.value.activeSession ?: return
        val sid = session.id
        val safeScope = agentScope.trim().ifEmpty { "all" }
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            val activeModelId = state.value.modelSettings?.currentModelId?.ifBlank { session.modelId }
                ?: session.modelId.ifBlank { null }
            val demoTelemetry = WorkbenchFixtures.offlineDemoTelemetry(sid, session.agent, activeModelId, appContext)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        sessionTelemetry = demoTelemetry,
                        sessionContext = demoTelemetry.overview ?: it.sessionContext,
                        sessionTelemetryLoading = false,
                        sessionTelemetryError = null,
                        sessionTelemetryAgentScope = safeScope
                    )
                } else it
            }
            return
        }
        if (sid.startsWith("fixture:")) {
            val sc = state.value.fixtureScenario.let {
                if (it == WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.FixtureScenario.DUAL_WINDOW else it
            }
            val fix = SessionTelemetryModels.fixtureTelemetry(sc, sid, session.agent, session.modelId.ifBlank { null })
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        sessionTelemetry = fix,
                        sessionTelemetryLoading = false,
                        sessionTelemetryError = null,
                        sessionTelemetryAgentScope = safeScope
                    )
                } else it
            }
            return
        }
        val key = "$sid::$safeScope"
        val epoch = disk.generation
        val entry = cache.getOrPut(key) { Entry() }
        if (entry.snapshot == null) {
            entry.snapshot = state.value.sessionTelemetry?.takeIf { it.sessionId == sid && it.agentScope == safeScope }
        }
        val fresh = !forceRefresh && entry.verifiedAt?.let { SystemClock.elapsedRealtime() - it < 10_000 } == true
        state.update {
            if (it.activeSession?.id != sid) it else it.copy(
                sessionTelemetryAgentScope = safeScope,
                sessionTelemetry = entry.snapshot,
                sessionTelemetryLoading = entry.headBusy || !fresh,
                sessionTelemetryLoadingMore = entry.pageBusy,
                sessionTelemetryError = null
            )
        }
        if (entry.headBusy) return
        if (entry.snapshot != null) scope.launch(Dispatchers.IO) { disk.markRead(key, epoch) }
        if (fresh) return
        entry.headBusy = true
        try {
            entry.mutex.withLock {
                if (epoch != disk.generation) return
                if (entry.snapshot == null) {
                    entry.snapshot = withContext(Dispatchers.IO) { disk.read(key) }
                    if (epoch != disk.generation) return
                    publish(sid, safeScope, entry)
                }
                val cached = entry.snapshot
                val merged = withContext(Dispatchers.IO) {
                    val revision = cached?.telemetryRevision?.takeIf {
                        it.isNotBlank() && !forceRefresh && cached.stepsPage?.let { page ->
                            !page.hasMore || page.returnedCount >= initialStepLimit
                        } != false
                    }
                    val incoming = readHead(sid, safeScope, revision)
                    incoming?.let { SessionTelemetryModels.mergeNewerTelemetryHead(cached, it) }
                }
                if (epoch != disk.generation) return
                if (merged != null) {
                    entry.snapshot = merged
                    publish(sid, safeScope, entry)
                    withContext(Dispatchers.IO) { disk.write(key, merged, epoch) }
                }
                entry.verifiedAt = SystemClock.elapsedRealtime()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (epoch == disk.generation) updateVisible(sid, safeScope) {
                it.copy(sessionTelemetryError = e.message ?: appContext.localizedString(R.string.telemetry_err_fetch_failed))
            }
        } finally {
            entry.headBusy = false
            if (epoch == disk.generation) publish(sid, safeScope, entry)
            trim()
        }
    }

    private fun readHead(sid: String, agentScope: String, revision: String?): Snapshot? {
        val encSid = encode(sid)
        val tzOffset = ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds / 60
        val params = "include=overview,buckets,steps,agents,models&agentScope=${encode(agentScope)}&limit=$initialStepLimit&tzOffsetMinutes=$tzOffset" +
            revision?.let { "&ifNoneMatch=${encode(it)}" }.orEmpty()
        val res = try {
            PocketHttp.requestConditional(appContext, store, "/api/timeline?view=session-telemetry&sessionId=$encSid&$params", revision)
        } catch (e: PocketHttp.ApiError) {
            if (e.status != 404 && e.status != 400) throw e
            PocketHttp.requestConditional(appContext, store, "/api/agents/sessions/$encSid/telemetry?$params", revision)
        }
        if (res == null || res.optBoolean("notModified")) return null
        return SessionTelemetryModels.parseSessionTelemetry(res).also {
            require(it.sessionId == sid && it.agentScope == agentScope) { appContext.localizedString(R.string.telemetry_err_mismatch_status) }
        }
    }

    fun loadMoreTelemetrySteps() {
        scope.launch {
            val st = state.value
            val sid = st.activeSession?.id ?: return@launch
            val agentScope = st.sessionTelemetryAgentScope
            val key = "$sid::$agentScope"
            val entry = cache[key] ?: return@launch
            val current = entry.snapshot ?: return@launch
            val cursor = current.stepsPage?.loadCursor ?: return@launch
            if (entry.headBusy || entry.pageBusy) return@launch
            val epoch = disk.generation
            entry.pageBusy = true
            publish(sid, agentScope, entry)
            try {
                entry.mutex.withLock {
                    val merged = withContext(Dispatchers.IO) {
                        val path = "/api/timeline?view=session-telemetry&sessionId=${encode(sid)}" +
                            "&include=steps&agentScope=${encode(agentScope)}&limit=50&beforeStep=${encode(cursor)}"
                        val response = SessionTelemetryModels.parseSessionTelemetry(PocketHttp.request(appContext, store, "GET", path, null))
                        require(response.sessionId == sid && response.agentScope == agentScope && response.stepsPage != null) {
                            appContext.localizedString(R.string.telemetry_err_mismatch_calls)
                        }
                        requireNotNull(SessionTelemetryModels.mergeOlderSteps(current, response.stepsPage))
                    }
                    if (epoch != disk.generation) return@launch
                    entry.snapshot = merged
                    publish(sid, agentScope, entry)
                    withContext(Dispatchers.IO) { disk.write(key, merged, epoch) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == disk.generation && state.value.activeSession?.id == sid &&
                    state.value.sessionTelemetryAgentScope == agentScope) {
                    showToast(
                        appContext.localizedString(
                            R.string.telemetry_err_load_older_failed,
                            e.message ?: appContext.localizedString(R.string.common_retry)
                        )
                    )
                }
            } finally {
                entry.pageBusy = false
                if (epoch == disk.generation) publish(sid, agentScope, entry)
                trim()
            }
        }
    }

    private fun publish(sid: String, agentScope: String, entry: Entry) = updateVisible(sid, agentScope) {
        val freshestOverview = selectFreshestSessionContext(entry.snapshot?.overview, it.sessionContext)
        val mergedTelemetry = entry.snapshot?.let { snap ->
            if (freshestOverview != null && freshestOverview !== snap.overview) {
                val quote = snap.overview?.cost?.apiEstimate
                val overview = if (quote != null && freshestOverview.cost?.apiEstimate == null) {
                    val cost = freshestOverview.cost ?: SessionTelemetryModels.TelemetryCost(basis = "catalog_estimate")
                    freshestOverview.copy(cost = cost.copy(apiEstimate = quote))
                } else freshestOverview
                snap.copy(overview = overview, alerts = overview.alerts)
            } else {
                snap
            }
        }
        it.copy(
            sessionTelemetry = mergedTelemetry,
            sessionContext = freshestOverview ?: it.sessionContext,
            sessionTelemetryLoading = entry.headBusy,
            sessionTelemetryLoadingMore = entry.pageBusy
        )
    }

    private fun updateVisible(sid: String, agentScope: String, change: (AgentPocketUiState) -> AgentPocketUiState) {
        state.update { if (it.activeSession?.id == sid && it.sessionTelemetryAgentScope == agentScope) change(it) else it }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
}
