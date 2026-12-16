package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Domain models & parser for Usage Recap (`GET /api/timeline?view=usage-recap&period=day|week|month`).
 * Supports 0ms local platform filtering via `byPlatform` slices and instant-open disk caching via `toJson`.
 */
data class RecapSummary(
    val title: String,
    val badge: String,
    val oneLiner: String,
    val totalRequests: Long,
    val activeSessions: Int,
    val activeDays: Int,
    val totalDays: Int,
    val peakHour: Int?,
    val peakHourRequests: Long,
    val cacheHitRate: Double?,
    val deltaRequestsPct: Double?,
    val apiEstimate: ApiTokenEstimate? = null
)

data class RecapTokenBreakdown(
    val freshInputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val thinkingTokens: Long,
    val totalInputTokens: Long,
    val totalTokens: Long,
    val cacheHitRate: Double?
)

enum class RecapPlatformMetric(val label: String) {
    TOTAL_TOKENS("总 Token"),
    OUTPUT_TOKENS("输出"),
    REQUESTS("请求")
}

data class RecapPlatformShareRow(
    val item: RecapPlatformItem,
    val breakdown: RecapTokenBreakdown,
    val value: Long,
    val share: Double
)

data class RecapPlatformItem(
    val agent: String,
    val requests: Long,
    val share: Double,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val thinkingTokens: Long,
    val cacheHitRate: Double?,
    val activeSessions: Int,
    val inputBasis: String
) {
    fun tokenBreakdown(): RecapTokenBreakdown {
        val normBasis = inputBasis.trim().lowercase(Locale.ROOT)
        val rawInput = inputTokens.coerceAtLeast(0L)
        val rawCached = cachedInputTokens.coerceAtLeast(0L)
        val output = outputTokens.coerceAtLeast(0L)
        val thinking = thinkingTokens.coerceAtLeast(0L)

        val freshInput: Long
        val cachedInput: Long
        val totalInput: Long
        if (normBasis == "as_reported" || normBasis == "excludes_cache_read") {
            freshInput = rawInput
            cachedInput = rawCached
            totalInput = freshInput + cachedInput
        } else {
            cachedInput = rawCached.coerceIn(0L, rawInput)
            freshInput = (rawInput - cachedInput).coerceAtLeast(0L)
            totalInput = rawInput
        }
        val totalTokens = totalInput + output
        val hitRate = if (totalInput > 0L) {
            (cachedInput.toDouble() / totalInput.toDouble()).coerceIn(0.0, 1.0)
        } else {
            cacheHitRate?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        }
        return RecapTokenBreakdown(
            freshInputTokens = freshInput,
            cachedInputTokens = cachedInput,
            outputTokens = output,
            thinkingTokens = thinking,
            totalInputTokens = totalInput,
            totalTokens = totalTokens,
            cacheHitRate = hitRate
        )
    }
}

data class RecapModelItem(
    val model: String,
    val displayName: String,
    val requests: Long,
    val share: Double,
    val outputTokens: Long,
    val agents: List<String>
)

data class RecapEffortItem(
    val effort: String,
    val label: String,
    val requests: Long,
    val share: Double,
    val agents: List<String>
)

data class RecapThinkingCoverage(
    val reportedRequests: Long,
    val totalRequests: Long
)

data class RecapDailyPoint(
    val date: String,
    val requests: Long
)

data class RecapSessionItem(
    val sessionId: String,
    val agent: String,
    val title: String,
    val requests: Long,
    val outputTokens: Long,
    val lastActiveAt: String?,
    val topModel: String?,
    val topEffort: String?,
    val projectHint: String
)

data class RecapSlice(
    val summary: RecapSummary,
    val platforms: List<RecapPlatformItem>,
    val topModels: List<RecapModelItem>,
    val thinkingEfforts: List<RecapEffortItem>,
    val thinkingCoverage: RecapThinkingCoverage,
    val hourly: List<Long>,
    val dailySeries: List<RecapDailyPoint>,
    val topSessions: List<RecapSessionItem>
)

data class RecapAvailableKeys(
    val day: List<String> = emptyList(),
    val week: List<String> = emptyList(),
    val month: List<String> = emptyList()
) {
    fun keysFor(period: String): List<String> = when (period) {
        "week" -> week
        "month" -> month
        else -> day
    }
}

data class UsageRecapSnapshot(
    val schemaVersion: Int = 1,
    val period: String = "day",
    val key: String = "",
    val label: String = "",
    val from: String = "",
    val to: String = "",
    val timeZone: String = "Asia/Shanghai",
    val status: String = "live",
    val generatedAt: String = "",
    val availableKeys: RecapAvailableKeys = RecapAvailableKeys(),
    val overall: RecapSlice,
    val byPlatform: Map<String, RecapSlice> = emptyMap()
) {
    fun sliceFor(agentFilter: String): RecapSlice {
        val norm = agentFilter.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty() || norm == "all") return overall
        return byPlatform[norm] ?: overall
    }
}

object UsageRecapModels {
    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().ifEmpty { null }
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = opt(key)
        return when (v) {
            is Number -> v.toDouble().takeIf { it.isFinite() }
            is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
    }

    private fun JSONObject.optIntOrNull(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val v = opt(key)
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun parseSlice(obj: JSONObject?): RecapSlice? {
        if (obj == null) return null
        val s = obj.optJSONObject("summary") ?: return null
        val summary = RecapSummary(
            title = s.optString("title", "用量回顾"),
            badge = s.optString("badge", ""),
            oneLiner = s.optString("oneLiner", ""),
            totalRequests = s.optLong("totalRequests", 0L),
            activeSessions = s.optInt("activeSessions", 0),
            activeDays = s.optInt("activeDays", 0),
            totalDays = s.optInt("totalDays", 1).coerceAtLeast(1),
            peakHour = s.optIntOrNull("peakHour"),
            peakHourRequests = s.optLong("peakHourRequests", 0L),
            cacheHitRate = s.optDoubleOrNull("cacheHitRate"),
            deltaRequestsPct = s.optDoubleOrNull("deltaRequestsPct"),
            apiEstimate = ApiTokenEstimate.parse(s.optJSONObject("apiEstimate"))
        )

        val platformsArr = obj.optJSONArray("platforms")
        val platforms = ArrayList<RecapPlatformItem>()
        if (platformsArr != null) {
            for (i in 0 until platformsArr.length()) {
                val p = platformsArr.optJSONObject(i) ?: continue
                val agent = p.optStringOrNull("agent") ?: continue
                platforms.add(
                    RecapPlatformItem(
                        agent = agent,
                        requests = p.optLong("requests", 0L),
                        share = p.optDouble("share", 0.0).coerceIn(0.0, 1.0),
                        inputTokens = p.optLong("inputTokens", 0L),
                        cachedInputTokens = p.optLong("cachedInputTokens", 0L),
                        outputTokens = p.optLong("outputTokens", 0L),
                        thinkingTokens = p.optLong("thinkingTokens", 0L),
                        cacheHitRate = p.optDoubleOrNull("cacheHitRate"),
                        activeSessions = p.optInt("activeSessions", 0),
                        inputBasis = p.optString("inputBasis", "unknown")
                    )
                )
            }
        }

        val modelsArr = obj.optJSONArray("topModels")
        val topModels = ArrayList<RecapModelItem>()
        if (modelsArr != null) {
            for (i in 0 until modelsArr.length()) {
                val m = modelsArr.optJSONObject(i) ?: continue
                val model = m.optStringOrNull("model") ?: continue
                topModels.add(
                    RecapModelItem(
                        model = model,
                        displayName = m.optStringOrNull("displayName") ?: model,
                        requests = m.optLong("requests", 0L),
                        share = m.optDouble("share", 0.0).coerceIn(0.0, 1.0),
                        outputTokens = m.optLong("outputTokens", 0L),
                        agents = parseStringList(m.optJSONArray("agents"))
                    )
                )
            }
        }

        val effortsArr = obj.optJSONArray("thinkingEfforts")
        val efforts = ArrayList<RecapEffortItem>()
        if (effortsArr != null) {
            for (i in 0 until effortsArr.length()) {
                val e = effortsArr.optJSONObject(i) ?: continue
                val effort = e.optStringOrNull("effort") ?: continue
                efforts.add(
                    RecapEffortItem(
                        effort = effort,
                        label = e.optStringOrNull("label") ?: effort,
                        requests = e.optLong("requests", 0L),
                        share = e.optDouble("share", 0.0).coerceIn(0.0, 1.0),
                        agents = parseStringList(e.optJSONArray("agents"))
                    )
                )
            }
        }

        val covObj = obj.optJSONObject("thinkingCoverage")
        val thinkingCoverage = RecapThinkingCoverage(
            reportedRequests = covObj?.optLong("reportedRequests", 0L) ?: 0L,
            totalRequests = covObj?.optLong("totalRequests", summary.totalRequests) ?: summary.totalRequests
        )

        val hourlyArr = obj.optJSONArray("hourly")
        val hourly = MutableList(24) { idx ->
            if (hourlyArr != null && idx < hourlyArr.length()) hourlyArr.optLong(idx, 0L).coerceAtLeast(0L) else 0L
        }

        val dailyArr = obj.optJSONArray("dailySeries")
        val dailySeries = ArrayList<RecapDailyPoint>()
        if (dailyArr != null) {
            for (i in 0 until dailyArr.length()) {
                val d = dailyArr.optJSONObject(i) ?: continue
                val date = d.optStringOrNull("date") ?: continue
                dailySeries.add(RecapDailyPoint(date = date, requests = d.optLong("requests", 0L).coerceAtLeast(0L)))
            }
        }

        val sessionsArr = obj.optJSONArray("topSessions")
        val topSessions = ArrayList<RecapSessionItem>()
        if (sessionsArr != null) {
            for (i in 0 until sessionsArr.length()) {
                val item = sessionsArr.optJSONObject(i) ?: continue
                val sid = item.optStringOrNull("sessionId") ?: continue
                topSessions.add(
                    RecapSessionItem(
                        sessionId = sid,
                        agent = item.optString("agent", "codex"),
                        title = item.optStringOrNull("title") ?: sid,
                        requests = item.optLong("requests", 0L),
                        outputTokens = item.optLong("outputTokens", 0L),
                        lastActiveAt = item.optStringOrNull("lastActiveAt"),
                        topModel = item.optStringOrNull("topModel"),
                        topEffort = item.optStringOrNull("topEffort"),
                        projectHint = item.optString("projectHint", "")
                    )
                )
            }
        }

        return RecapSlice(
            summary = summary,
            platforms = platforms,
            topModels = topModels,
            thinkingEfforts = efforts,
            thinkingCoverage = thinkingCoverage,
            hourly = hourly,
            dailySeries = dailySeries,
            topSessions = topSessions
        )
    }

    fun parse(json: JSONObject?): UsageRecapSnapshot? {
        if (json == null) return null
        // Guard against old-gateway fallback returning projects[] timeline instead of usage-recap
        if (!json.has("summary") || !json.has("period")) return null
        val overall = parseSlice(json) ?: return null

        val availObj = json.optJSONObject("availableKeys")
        val availableKeys = RecapAvailableKeys(
            day = parseStringList(availObj?.optJSONArray("day")),
            week = parseStringList(availObj?.optJSONArray("week")),
            month = parseStringList(availObj?.optJSONArray("month"))
        )

        val byPlatObj = json.optJSONObject("byPlatform")
        val byPlatform = LinkedHashMap<String, RecapSlice>()
        if (byPlatObj != null) {
            val keys = byPlatObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                parseSlice(byPlatObj.optJSONObject(k))?.let { byPlatform[k] = it }
            }
        }

        return UsageRecapSnapshot(
            schemaVersion = json.optInt("schemaVersion", 1),
            period = json.optString("period", "day"),
            key = json.optString("key", ""),
            label = json.optString("label", ""),
            from = json.optString("from", ""),
            to = json.optString("to", ""),
            timeZone = json.optString("timeZone", "Asia/Shanghai"),
            status = json.optString("status", "live"),
            generatedAt = json.optString("generatedAt", ""),
            availableKeys = availableKeys,
            overall = overall,
            byPlatform = byPlatform
        )
    }

    private fun sliceToJson(slice: RecapSlice): JSONObject {
        val summaryObj = JSONObject()
            .put("title", slice.summary.title)
            .put("badge", slice.summary.badge)
            .put("oneLiner", slice.summary.oneLiner)
            .put("totalRequests", slice.summary.totalRequests)
            .put("activeSessions", slice.summary.activeSessions)
            .put("activeDays", slice.summary.activeDays)
            .put("totalDays", slice.summary.totalDays)
            .put("peakHourRequests", slice.summary.peakHourRequests)
        slice.summary.peakHour?.let { summaryObj.put("peakHour", it) }
        slice.summary.cacheHitRate?.let { summaryObj.put("cacheHitRate", it) }
        slice.summary.deltaRequestsPct?.let { summaryObj.put("deltaRequestsPct", it) }
        slice.summary.apiEstimate?.let { summaryObj.put("apiEstimate", it.toJson()) }

        val platArr = JSONArray()
        slice.platforms.forEach { p ->
            val o = JSONObject()
                .put("agent", p.agent)
                .put("requests", p.requests)
                .put("share", p.share)
                .put("inputTokens", p.inputTokens)
                .put("cachedInputTokens", p.cachedInputTokens)
                .put("outputTokens", p.outputTokens)
                .put("thinkingTokens", p.thinkingTokens)
                .put("activeSessions", p.activeSessions)
                .put("inputBasis", p.inputBasis)
            p.cacheHitRate?.let { o.put("cacheHitRate", it) }
            platArr.put(o)
        }

        val modelsArr = JSONArray()
        slice.topModels.forEach { m ->
            modelsArr.put(
                JSONObject()
                    .put("model", m.model)
                    .put("displayName", m.displayName)
                    .put("requests", m.requests)
                    .put("share", m.share)
                    .put("outputTokens", m.outputTokens)
                    .put("agents", JSONArray(m.agents))
            )
        }

        val effortsArr = JSONArray()
        slice.thinkingEfforts.forEach { e ->
            effortsArr.put(
                JSONObject()
                    .put("effort", e.effort)
                    .put("label", e.label)
                    .put("requests", e.requests)
                    .put("share", e.share)
                    .put("agents", JSONArray(e.agents))
            )
        }

        val hourlyArr = JSONArray()
        slice.hourly.forEach { hourlyArr.put(it) }

        val dailyArr = JSONArray()
        slice.dailySeries.forEach { d ->
            dailyArr.put(JSONObject().put("date", d.date).put("requests", d.requests))
        }

        val sessionsArr = JSONArray()
        slice.topSessions.forEach { s ->
            val o = JSONObject()
                .put("sessionId", s.sessionId)
                .put("agent", s.agent)
                .put("title", s.title)
                .put("requests", s.requests)
                .put("outputTokens", s.outputTokens)
                .put("projectHint", s.projectHint)
            s.lastActiveAt?.let { o.put("lastActiveAt", it) }
            s.topModel?.let { o.put("topModel", it) }
            s.topEffort?.let { o.put("topEffort", it) }
            sessionsArr.put(o)
        }

        return JSONObject()
            .put("summary", summaryObj)
            .put("platforms", platArr)
            .put("topModels", modelsArr)
            .put("thinkingEfforts", effortsArr)
            .put(
                "thinkingCoverage",
                JSONObject()
                    .put("reportedRequests", slice.thinkingCoverage.reportedRequests)
                    .put("totalRequests", slice.thinkingCoverage.totalRequests)
            )
            .put("hourly", hourlyArr)
            .put("dailySeries", dailyArr)
            .put("topSessions", sessionsArr)
    }

    fun toJson(snapshot: UsageRecapSnapshot): JSONObject {
        val root = sliceToJson(snapshot.overall)
            .put("schemaVersion", snapshot.schemaVersion)
            .put("period", snapshot.period)
            .put("key", snapshot.key)
            .put("label", snapshot.label)
            .put("from", snapshot.from)
            .put("to", snapshot.to)
            .put("timeZone", snapshot.timeZone)
            .put("status", snapshot.status)
            .put("generatedAt", snapshot.generatedAt)
            .put(
                "availableKeys",
                JSONObject()
                    .put("day", JSONArray(snapshot.availableKeys.day))
                    .put("week", JSONArray(snapshot.availableKeys.week))
                    .put("month", JSONArray(snapshot.availableKeys.month))
            )
        val byPlat = JSONObject()
        snapshot.byPlatform.forEach { (k, v) -> byPlat.put(k, sliceToJson(v)) }
        root.put("byPlatform", byPlat)
        return root
    }

    fun aggregateTokenBreakdown(platforms: List<RecapPlatformItem>): RecapTokenBreakdown {
        var fresh = 0L
        var cached = 0L
        var output = 0L
        var thinking = 0L
        var totalInput = 0L
        var totalTokens = 0L
        for (p in platforms) {
            val b = p.tokenBreakdown()
            fresh += b.freshInputTokens
            cached += b.cachedInputTokens
            output += b.outputTokens
            thinking += b.thinkingTokens
            totalInput += b.totalInputTokens
            totalTokens += b.totalTokens
        }
        val hitRate = if (totalInput > 0L) {
            (cached.toDouble() / totalInput.toDouble()).coerceIn(0.0, 1.0)
        } else {
            null
        }
        return RecapTokenBreakdown(
            freshInputTokens = fresh,
            cachedInputTokens = cached,
            outputTokens = output,
            thinkingTokens = thinking,
            totalInputTokens = totalInput,
            totalTokens = totalTokens,
            cacheHitRate = hitRate
        )
    }

    fun computePlatformShares(
        platforms: List<RecapPlatformItem>,
        metric: RecapPlatformMetric
    ): List<RecapPlatformShareRow> {
        if (platforms.isEmpty()) return emptyList()
        val withValues = platforms.map { p ->
            val breakdown = p.tokenBreakdown()
            val v = when (metric) {
                RecapPlatformMetric.TOTAL_TOKENS -> breakdown.totalTokens
                RecapPlatformMetric.OUTPUT_TOKENS -> breakdown.outputTokens
                RecapPlatformMetric.REQUESTS -> p.requests.coerceAtLeast(0L)
            }
            Triple(p, breakdown, v)
        }
        val sum = withValues.sumOf { it.third }
        return withValues
            .sortedByDescending { it.third }
            .map { (p, breakdown, v) ->
                val share = if (sum > 0L) (v.toDouble() / sum.toDouble()).coerceIn(0.0, 1.0) else 0.0
                RecapPlatformShareRow(item = p, breakdown = breakdown, value = v, share = share)
            }
    }

    fun formatCompact(value: Long): String = when {
        value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 10_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        value >= 1_000L -> String.format(Locale.US, "%.2fK", value / 1_000.0)
        else -> value.toString()
    }

    fun formatPercent(ratio: Double?): String {
        if (ratio == null || !ratio.isFinite()) return "—"
        return "${Math.round(ratio * 100.0)}%"
    }

    fun formatDelta(deltaPct: Double?): String? {
        if (deltaPct == null || !deltaPct.isFinite()) return null
        val sign = if (deltaPct >= 0.0) "+" else ""
        return String.format(Locale.US, "%s%.0f%%", sign, deltaPct)
    }

    fun periodLabel(period: String): String = when (period) {
        "week" -> "按周"
        "month" -> "按月"
        else -> "按日"
    }

    fun formatRangeLabel(from: String, to: String, timeZone: String): String {
        val cleanFrom = from.trim()
        val cleanTo = to.trim()
        val datePart = when {
            cleanFrom.isNotEmpty() && cleanFrom == cleanTo -> cleanFrom
            cleanFrom.isNotEmpty() && cleanTo.isNotEmpty() -> "$cleanFrom ~ $cleanTo"
            cleanFrom.isNotEmpty() -> cleanFrom
            else -> cleanTo
        }
        if (datePart.isEmpty()) return ""
        val tzLabel = when (val tz = timeZone.trim()) {
            "", "Asia/Shanghai", "Asia/Chongqing", "PRC" -> "北京时间"
            else -> tz
        }
        return "$datePart · $tzLabel"
    }
}
