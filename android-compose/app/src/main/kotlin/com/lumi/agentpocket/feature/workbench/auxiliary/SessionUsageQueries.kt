package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

internal class SessionUsageQueries(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>
) {
    @Volatile private var lastHeatmapPrewarmMs = 0L

    fun resetPrewarmTime() {
        lastHeatmapPrewarmMs = 0L
    }

    fun loadCachedUsageRecap(period: String): UsageRecapSnapshot? {
        val safe = if (period in setOf("day", "week", "month")) period else "day"
        val raw = store.get("usage_recap_cache_${safe}_json", "").trim()
        if (raw.isEmpty()) return null
        return try {
            UsageRecapModels.parse(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun loadCachedUsageHeatmap(): UsageHeatmapSnapshot? {
        val raw = store.get("usage_heatmap_cache_json", "").trim()
        if (raw.isEmpty()) return null
        return try {
            UsageHeatmapModels.parse(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun prewarmUsageHeatmapIfDue(minIntervalMs: Long) {
        val now = System.currentTimeMillis()
        if (state.value.usageHeatmapLoading || now - lastHeatmapPrewarmMs < minIntervalMs) return
        lastHeatmapPrewarmMs = now
        fetchUsageHeatmap(days = 28, silent = true)
    }

    fun fetchUsageHeatmap(days: Int, silent: Boolean) {
        val safeDays = days.coerceIn(1, 90)
        if (state.value.offlineDemoMode) {
            val demo = WorkbenchFixtures.offlineDemoUsageHeatmap(safeDays, appContext)
            state.update {
                it.copy(
                    usageHeatmap = demo,
                    usageHeatmapLoading = false,
                    usageHeatmapError = null
                )
            }
            return
        }
        if (!silent) {
            state.update { it.copy(usageHeatmapLoading = true, usageHeatmapError = null) }
        }
        scope.launch(Dispatchers.IO) {
            try {
                val cachedEtag = if (state.value.usageHeatmap != null && !state.value.usageHeatmap!!.hasCollecting) {
                    store.get("etag_usage_heatmap", "")
                } else ""
                val resp = PocketHttp.requestWithEtag(
                    appContext, store, "/api/timeline?view=usage-heatmap&days=$safeDays", cachedEtag
                )
                if (resp.notModified) {
                    state.update { it.copy(usageHeatmapLoading = false, usageHeatmapError = null) }
                    return@launch
                }
                if (resp.etag.isNotEmpty()) store.put("etag_usage_heatmap", resp.etag)
                val parsed = UsageHeatmapModels.parse(resp.body)
                var persisted: UsageHeatmapSnapshot? = null
                state.update { st ->
                    val merged = UsageHeatmapModels.merge(st.usageHeatmap, parsed)
                    if (merged != null && merged.series.any { it.points.isNotEmpty() }) {
                        persisted = merged
                    }
                    st.copy(
                        usageHeatmap = merged,
                        usageHeatmapLoading = false,
                        usageHeatmapError = if (merged == null && !silent) appContext.localizedString(R.string.usage_err_incompatible_format) else null
                    )
                }
                persisted?.let { snap ->
                    try {
                        store.put("usage_heatmap_cache_json", UsageHeatmapModels.toJson(snap).toString())
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: appContext.localizedString(R.string.usage_err_heatmap_not_enabled)
                state.update { st ->
                    st.copy(
                        usageHeatmapLoading = false,
                        usageHeatmapError = if (silent) st.usageHeatmapError else msg
                    )
                }
            }
        }
    }

    fun fetchUsageRecap(period: String, key: String?, refresh: Boolean) {
        val safePeriod = if (period in setOf("day", "week", "month")) period else "day"
        if (state.value.offlineDemoMode) {
            val demo = WorkbenchFixtures.offlineDemoUsageRecap(safePeriod, appContext)
            state.update { st ->
                st.copy(
                    usageRecapPeriod = safePeriod,
                    usageRecap = demo,
                    usageRecapLoading = false,
                    usageRecapError = null,
                    usageRecapUnsupported = false
                )
            }
            return
        }
        val cachedForPeriod = if (key.isNullOrBlank()) loadCachedUsageRecap(safePeriod) else null
        state.update { st ->
            st.copy(
                usageRecapPeriod = safePeriod,
                usageRecap = when {
                    key.isNullOrBlank() && cachedForPeriod != null && st.usageRecap?.period != safePeriod -> cachedForPeriod
                    else -> st.usageRecap
                },
                usageRecapLoading = true,
                usageRecapError = null
            )
        }
        scope.launch(Dispatchers.IO) {
            try {
                val query = buildString {
                    append("/api/timeline?view=usage-recap&period=").append(safePeriod)
                    if (!key.isNullOrBlank()) {
                        append("&key=").append(URLEncoder.encode(key.trim(), "UTF-8"))
                    }
                    if (refresh) append("&refresh=1")
                }
                val etagKey = if (key.isNullOrBlank()) "etag_usage_recap_$safePeriod" else ""
                val cachedEtag = if (!refresh && etagKey.isNotEmpty() && state.value.usageRecap?.period == safePeriod) {
                    store.get(etagKey, "")
                } else ""
                val resp = PocketHttp.requestWithEtag(appContext, store, query, cachedEtag)
                if (resp.notModified) {
                    state.update { st ->
                        if (st.usageRecapPeriod != safePeriod) return@update st
                        st.copy(usageRecapLoading = false, usageRecapError = null, usageRecapUnsupported = false)
                    }
                    return@launch
                }
                val res = resp.body ?: JSONObject()
                val parsed = UsageRecapModels.parse(res)
                if (parsed == null) {
                    // Old gateway falls through to default `/api/timeline` returning `projects[]`
                    val isOldTimelineFallback = res.has("projects") && !res.has("summary")
                    state.update { st ->
                        if (st.usageRecapPeriod != safePeriod) return@update st
                        st.copy(
                            usageRecapLoading = false,
                            usageRecapUnsupported = isOldTimelineFallback,
                            usageRecapError = if (isOldTimelineFallback) null else appContext.localizedString(R.string.usage_err_recap_incompatible)
                        )
                    }
                    return@launch
                }
                if (etagKey.isNotEmpty() && resp.etag.isNotEmpty()) store.put(etagKey, resp.etag)
                state.update { st ->
                    if (st.usageRecapPeriod != safePeriod) return@update st
                    st.copy(
                        usageRecap = parsed,
                        usageRecapLoading = false,
                        usageRecapError = null,
                        usageRecapUnsupported = false
                    )
                }
                if (key.isNullOrBlank() || parsed.key == parsed.availableKeys.keysFor(safePeriod).firstOrNull()) {
                    try {
                        store.put("usage_recap_cache_${safePeriod}_json", UsageRecapModels.toJson(parsed).toString())
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: appContext.localizedString(R.string.usage_err_recap_not_enabled)
                state.update { st ->
                    if (st.usageRecapPeriod != safePeriod) return@update st
                    st.copy(
                        usageRecapLoading = false,
                        usageRecapError = msg
                    )
                }
            }
        }
    }
}
