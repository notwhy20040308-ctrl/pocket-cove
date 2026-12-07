package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * Auxiliary workbench queries: model settings, session outline, tool traces, usage heatmap, metrics & health probe.
 */
internal class SessionAuxController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit,
    connectionGenerationProvider: () -> Long = { 0L },
    connectionScopeProvider: () -> String = { "" }
) {
    val roundUsage = SessionRoundUsageQueries(appContext, store, scope, connectionScopeProvider)
    private val telemetry = SessionTelemetryQueries(appContext, store, scope, state, showToast)
    private val usage = SessionUsageQueries(appContext, store, scope, state)
    private val modelSettings = SessionModelSettingsQueries(
        appContext, store, scope, state, showToast, connectionGenerationProvider,
        refreshTelemetry = { fetchSessionTelemetry(forceRefresh = true) }
    )
    private var toolTraceJob: Job? = null

    fun clearTelemetryCache() {
        telemetry.clearCache()
        modelSettings.clear()
        usage.resetPrewarmTime()
        store.put("usage_heatmap_cache_json", "")
        store.put("etag_usage_heatmap", "")
        store.put("usage_recap_cache_day_json", "")
        store.put("usage_recap_cache_week_json", "")
        store.put("usage_recap_cache_month_json", "")
        store.put("etag_usage_recap_day", "")
        store.put("etag_usage_recap_week", "")
        store.put("etag_usage_recap_month", "")
        store.put("etag_sessions", "")
        store.put("etag_timeline", "")
        state.update {
            it.copy(
                usageHeatmap = null,
                usageHeatmapError = null,
                usageRecap = null,
                usageRecapError = null,
                usageRecapUnsupported = false
            )
        }
    }

    fun loadCachedUsageRecap(period: String = "day"): UsageRecapSnapshot? =
        usage.loadCachedUsageRecap(period)

    fun loadCachedUsageHeatmap(): UsageHeatmapSnapshot? = usage.loadCachedUsageHeatmap()

    fun prewarmUsageHeatmapIfDue(minIntervalMs: Long = 300_000L) =
        usage.prewarmUsageHeatmapIfDue(minIntervalMs)

    fun fetchSessionTelemetry(
        agentScope: String = state.value.sessionTelemetryAgentScope,
        forceRefresh: Boolean = false
    ) = telemetry.fetchSessionTelemetry(agentScope, forceRefresh)

    fun loadMoreTelemetrySteps() = telemetry.loadMoreTelemetrySteps()

    fun fetchUsageHeatmap(days: Int = 28, silent: Boolean = false) =
        usage.fetchUsageHeatmap(days, silent)

    fun fetchUsageRecap(period: String = state.value.usageRecapPeriod, key: String? = null, refresh: Boolean = false) =
        usage.fetchUsageRecap(period, key, refresh)

    fun fetchModelSettings(targetSid: String? = null) = modelSettings.fetchModelSettings(targetSid)

    fun saveModelSettings(modelId: String, thinking: String, onDone: (Boolean) -> Unit = {}) =
        modelSettings.saveModelSettings(modelId, thinking, onDone)

    fun fetchSessionOutline() {
        val session = state.value.activeSession ?: return
        if (!SessionCapabilities.supportsSessionOutline(session.capabilities)) {
            state.update { it.copy(remoteOutline = null, outlineLoading = false) }
            return
        }
        val sid = session.id
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            state.update { it.copy(remoteOutline = null, outlineLoading = false) }
            return
        }
        state.update { it.copy(outlineLoading = true) }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/outline?limit=200", null)
                if (state.value.activeSession?.id != sid) return@launch
                val arr = res.optJSONArray("items") ?: res.optJSONArray("anchors")
                val out = OutlineIndex.readRemote(arr)
                state.update {
                    if (it.activeSession?.id == sid) it.copy(remoteOutline = out.ifEmpty { null }, outlineLoading = false)
                    else it
                }
            } catch (_: Exception) {
                state.update {
                    if (it.activeSession?.id == sid) it.copy(remoteOutline = null, outlineLoading = false)
                    else it
                }
            }
        }
    }

    fun fetchToolTrace(turnId: String, onLoaded: (TurnProcessDetail) -> Unit) {
        toolTraceJob?.cancel()
        val opened = state.value
        val sid = opened.activeSession?.id ?: return
        val visit = opened.chatOpenNonce
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            val detail = WorkbenchFixtures.offlineDemoTurnProcess(sid, turnId, appContext)
            onLoaded(detail)
            return
        }
        toolTraceJob = scope.launch(Dispatchers.IO) {
            val detail = try {
                readTurnProcess(appContext, store, sid, turnId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                TurnProcessDetail(appContext.localizedString(R.string.aux_tools_unreadable), readFailed = true, complete = false)
            }
            withContext(Dispatchers.Main) {
                val live = state.value
                if (live.activeSession?.id == sid && live.chatOpenNonce == visit) onLoaded(detail)
            }
        }
    }

    fun fetchMetrics(onResult: (String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                val m = PocketHttp.request(appContext, store, "GET", "/api/metrics", null)
                val mem = m.optJSONObject("memory")
                val http = m.optJSONObject("http")
                val streams = m.optJSONObject("streams")
                val sb = StringBuilder(appContext.localizedString(R.string.aux_metrics_uptime, m.optLong("uptimeSec", 0)))
                if (mem != null) {
                    sb.append(
                        appContext.localizedString(
                            R.string.aux_metrics_mem,
                            String.format(Locale.US, "%.1f", mem.optDouble("rssMb", 0.0)),
                            String.format(Locale.US, "%.1f", mem.optDouble("heapUsedMb", 0.0))
                        )
                    )
                }
                if (http != null) {
                    val latPart = if (http.isNull("avgLatencyMs")) appContext.localizedString(R.string.aux_metrics_no_latency)
                    else appContext.localizedString(
                        R.string.aux_metrics_latency,
                        String.format(Locale.US, "%.0f", http.optDouble("avgLatencyMs", 0.0)),
                        String.format(Locale.US, "%.0f", http.optDouble("p95LatencyMs", 0.0))
                    )
                    sb.append(appContext.localizedString(R.string.aux_metrics_http, http.optLong("totalRequests", 0), latPart))
                }
                if (streams != null) {
                    val rateVal = if (streams.isNull("avgCharsPerSec")) null else streams.optDouble("avgCharsPerSec", Double.NaN)
                    val rateLabel = SessionCapabilities.formatStreamRate(rateVal)
                    sb.append(
                        appContext.localizedString(
                            R.string.aux_metrics_sse,
                            streams.optInt("active", 0),
                            rateLabel,
                            streams.optInt("droppedFrames", 0)
                        )
                    )
                }
                onResult(sb.toString().trim())
            } catch (e: Exception) {
                onResult(
                    appContext.localizedString(
                        R.string.aux_metrics_unavailable,
                        e.message ?: appContext.localizedString(R.string.aux_metrics_wait_v02)
                    )
                )
            }
        }
    }

    fun probeHealth(onResult: (ConnectionProbe) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val report = PocketHttp.probeHealth(appContext, store)
            withContext(Dispatchers.Main) { onResult(report) }
        }
    }
}

internal enum class TurnToolAvailability {
    Recorded, Partial, Unlinked, Unavailable, NoRecord;

    companion object {
        fun fromWire(value: String): TurnToolAvailability = when (value) {
            "recorded", "available" -> Recorded
            "partial" -> Partial
            "unlinked" -> Unlinked
            "unavailable" -> Unavailable
            else -> NoRecord
        }
    }
}

internal data class TurnProcessDetail(
    val text: String,
    val tools: List<LiveToolActivity> = emptyList(),
    val readFailed: Boolean = false,
    val complete: Boolean = true,
    val confirmedEmpty: Boolean = false,
    val availability: TurnToolAvailability = TurnToolAvailability.Recorded,
) {
    val retryable: Boolean
        get() = readFailed || when (availability) {
            TurnToolAvailability.Recorded, TurnToolAvailability.Unavailable -> !complete
            TurnToolAvailability.Partial -> true
            TurnToolAvailability.Unlinked, TurnToolAvailability.NoRecord -> false
        }
    val cacheable: Boolean
        get() = complete && !readFailed && availability == TurnToolAvailability.Recorded
}

internal fun readTurnProcess(context: Context, store: PocketStore, sessionId: String, messageId: String): TurnProcessDetail {
    if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
        return WorkbenchFixtures.offlineDemoTurnProcess(sessionId, messageId, context)
    }
    val session = URLEncoder.encode(sessionId, "UTF-8")
    val message = URLEncoder.encode(messageId, "UTF-8")
    val response = PocketHttp.request(context, store, "GET", "/api/agents/sessions/$session/messages?view=tools&messageId=$message", null)
    return turnProcessDetail(sessionId, messageId, response, context)
}

internal fun turnProcessDetail(
    sessionId: String,
    messageId: String,
    res: JSONObject,
    context: Context? = null
): TurnProcessDetail {
    fun tr(resId: Int, fallback: String): String = context?.localizedString(resId) ?: fallback
    if (res.optString("sessionId") != sessionId || res.optString("messageId") != messageId) {
        return TurnProcessDetail(tr(R.string.aux_turn_process_unreadable, "Turn process trace unavailable"), readFailed = true, complete = false)
    }
    val availability = TurnToolAvailability.fromWire(res.optString("availability"))
    val complete = res.optBoolean("complete", availability == TurnToolAvailability.Recorded)
    if (availability == TurnToolAvailability.Unlinked) {
        return TurnProcessDetail(tr(R.string.aux_turn_unlinked, "Platform logs cannot be linked to this message"),
            complete = complete, availability = availability)
    }
    if (availability == TurnToolAvailability.Unavailable) {
        return TurnProcessDetail(tr(R.string.aux_turn_tools_unavailable, "Tool records are unavailable"),
            complete = complete, availability = availability)
    }
    res.optJSONObject("lumi")?.let { lumi ->
        val pipeline = RunProgressModels.parseLumiPipeline(WorkbenchModelParsers.jsonObjectToMap(lumi))
        if (pipeline.isNotEmpty()) return TurnProcessDetail(pipeline.joinToString("\n", prefix = tr(R.string.aux_turn_pipeline_header, "Turn pipeline\n")) { stage ->
            val status = when {
                stage.isDone -> tr(R.string.aux_stage_done, "Done")
                stage.isInProgress -> tr(R.string.aux_stage_in_progress, "Running")
                stage.isFailed -> tr(R.string.aux_stage_failed, "Failed")
                stage.status == "canceled" -> tr(R.string.aux_stage_canceled, "Canceled")
                else -> tr(R.string.aux_stage_pending, "Pending")
            }
            listOf(stage.label, status, RunProgressModels.formatDurationCompact(stage.durationMs))
                .filter { it.isNotEmpty() }.joinToString(" · ")
        }, complete = complete, availability = availability)
    }
    val arr = res.optJSONArray("tools")
    val tools = (0 until (arr?.length() ?: 0)).mapNotNull { index ->
        val tool = arr?.optJSONObject(index) ?: return@mapNotNull null
        val id = tool.optString("id").takeUnless { tool.isNull("id") }.orEmpty()
        val child = tool.optBoolean("isSubagent", false)
        val explicitOrdinal = if (tool.has("activityOrdinal") && !tool.isNull("activityOrdinal")) {
            tool.optInt("activityOrdinal").takeIf { it > 0 }
        } else null
        val resolvedOrdinal = explicitOrdinal ?: if (availability == TurnToolAvailability.Recorded) index + 1 else null
        LiveToolActivity(
            id = id,
            name = tool.optString("title").ifBlank { tool.optString("name", tr(R.string.aux_tool_default_name, "Tool")) },
            detailSummary = tool.optString("detailSummary"),
            summary = tool.optString("summary"),
            toolKind = tool.optString("toolKind"),
            target = tool.optString("target"),
            state = tool.optString("status"),
            durationMs = tool.optLong("durationMs").takeUnless { tool.isNull("durationMs") },
            exitCode = tool.optInt("exitCode").takeUnless { tool.isNull("exitCode") },
            isSubagent = child,
            subagentRole = if (child && tool.has("subagentRole")) RunProgressModels.shortRole(tool.optString("subagentRole")) else null,
            subagentLink = SubagentLink.fromActivity(tool),
            detailAvailable = id.isNotBlank() && tool.optBoolean("detailAvailable", true),
            activityOrdinal = resolvedOrdinal
        )
    }
    val confirmedEmpty = availability == TurnToolAvailability.Recorded && complete && arr?.length() == 0
    val resultAvailability = when {
        availability == TurnToolAvailability.Recorded && complete && tools.isEmpty() && !confirmedEmpty ->
            TurnToolAvailability.NoRecord
        availability == TurnToolAvailability.NoRecord && tools.isNotEmpty() -> TurnToolAvailability.Partial
        else -> availability
    }
    val text = when {
        confirmedEmpty -> tr(R.string.aux_turn_no_tools, "No tool calls recorded in this turn")
        resultAvailability == TurnToolAvailability.NoRecord -> tr(R.string.aux_turn_tools_not_recorded, "No tool records for this turn yet")
        (resultAvailability == TurnToolAvailability.Partial || !complete) && tools.isEmpty() ->
            tr(R.string.aux_turn_tools_incomplete, "The tool records are incomplete")
        resultAvailability == TurnToolAvailability.Partial || !complete ->
            tr(R.string.aux_turn_partial_hint, "Showing recoverable trace records")
        else -> ""
    }
    return TurnProcessDetail(text, tools, complete = complete,
        confirmedEmpty = confirmedEmpty, availability = resultAvailability)
}
