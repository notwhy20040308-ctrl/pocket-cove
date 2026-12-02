package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.sqrt


/**
 * 28-day natural-day Usage Heatmap domain models, parser, calendar grid builder, and Liquid Glass Sheet
 * aligned with P-3J (`GET /api/timeline?view=usage-heatmap&days=28`).
 */
data class UsageHeatmapPoint(
    val date: String,
    val requests: Long? = null,
    val measuredRequests: Long? = null,
    val inputTokens: Long? = null,
    val cachedInputTokens: Long? = null,
    val outputTokens: Long? = null
) {
    /** Primary coloring metric: prefers `measuredRequests`, falls back to `requests`. Preserves literal 0. */
    fun primaryCount(): Long? = measuredRequests ?: requests
}

data class UsageHeatmapSeries(
    val agent: String,
    val source: String,
    val coverage: String,      // local_measurements | source_days | none
    val inputBasis: String,    // includes_cache_read | as_reported | unknown
    val status: String,        // available | collecting | stale | unavailable | unsupported
    val points: List<UsageHeatmapPoint> = emptyList(),
    val observedAt: String? = null
)

data class UsageHeatmapSnapshot(
    val schemaVersion: Int = 1,
    val granularity: String = "day",
    val timeZone: String = "Asia/Shanghai",
    val from: String = "",
    val to: String = "",
    val retryAfterMs: Long? = null,
    val series: List<UsageHeatmapSeries> = emptyList()
) {
    val hasCollecting: Boolean
        get() = series.any { it.status == "collecting" }
}

enum class HeatmapCellState {
    MISSING,
    ZERO,
    LEVEL_1,
    LEVEL_2,
    LEVEL_3,
    LEVEL_4
}

data class HeatmapDayCell(
    val date: String,
    val dayOfMonth: Int,
    val dayOfWeek: DayOfWeek,
    val state: HeatmapCellState,
    val point: UsageHeatmapPoint?
)

object UsageHeatmapModels {
    private val weekdayLabels = listOf("一", "二", "三", "四", "五", "六", "日")

    fun weekdayHeaders(): List<String> = weekdayLabels

    private fun JSONObject.optLongOrNull(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        val v = opt(key)
        return when (v) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().ifEmpty { null }
    }

    fun parse(json: JSONObject?): UsageHeatmapSnapshot? {
        if (json == null) return null
        val arr = json.optJSONArray("series") ?: return null
        val seriesList = mutableListOf<UsageHeatmapSeries>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val agent = s.optStringOrNull("agent") ?: continue
            val ptsArr = s.optJSONArray("points")
            val pts = mutableListOf<UsageHeatmapPoint>()
            if (ptsArr != null) {
                for (j in 0 until ptsArr.length()) {
                    val p = ptsArr.optJSONObject(j) ?: continue
                    val date = p.optStringOrNull("date") ?: continue
                    pts.add(
                        UsageHeatmapPoint(
                            date = date,
                            requests = p.optLongOrNull("requests"),
                            measuredRequests = p.optLongOrNull("measuredRequests"),
                            inputTokens = p.optLongOrNull("inputTokens"),
                            cachedInputTokens = p.optLongOrNull("cachedInputTokens"),
                            outputTokens = p.optLongOrNull("outputTokens")
                        )
                    )
                }
            }
            seriesList.add(
                UsageHeatmapSeries(
                    agent = agent,
                    source = s.optStringOrNull("source").orEmpty(),
                    coverage = s.optStringOrNull("coverage") ?: "none",
                    inputBasis = s.optStringOrNull("inputBasis") ?: "unknown",
                    status = s.optStringOrNull("status") ?: "unavailable",
                    points = pts.sortedBy { it.date },
                    observedAt = s.optStringOrNull("observedAt")
                )
            )
        }
        return UsageHeatmapSnapshot(
            schemaVersion = json.optInt("schemaVersion", 1),
            granularity = json.optStringOrNull("granularity") ?: "day",
            timeZone = json.optStringOrNull("timeZone") ?: ZoneId.systemDefault().id,
            from = json.optStringOrNull("from").orEmpty(),
            to = json.optStringOrNull("to").orEmpty(),
            retryAfterMs = json.optLongOrNull("retryAfterMs"),
            series = seriesList
        )
    }

    fun toJson(snapshot: UsageHeatmapSnapshot): JSONObject {
        val seriesArr = org.json.JSONArray()
        snapshot.series.forEach { s ->
            val ptsArr = org.json.JSONArray()
            s.points.forEach { p ->
                val po = JSONObject().put("date", p.date)
                p.requests?.let { po.put("requests", it) }
                p.measuredRequests?.let { po.put("measuredRequests", it) }
                p.inputTokens?.let { po.put("inputTokens", it) }
                p.cachedInputTokens?.let { po.put("cachedInputTokens", it) }
                p.outputTokens?.let { po.put("outputTokens", it) }
                ptsArr.put(po)
            }
            val so = JSONObject()
                .put("agent", s.agent)
                .put("source", s.source)
                .put("coverage", s.coverage)
                .put("inputBasis", s.inputBasis)
                .put("status", s.status)
                .put("points", ptsArr)
            s.observedAt?.let { so.put("observedAt", it) }
            seriesArr.put(so)
        }
        return JSONObject()
            .put("schemaVersion", snapshot.schemaVersion)
            .put("granularity", snapshot.granularity)
            .put("timeZone", snapshot.timeZone)
            .put("from", snapshot.from)
            .put("to", snapshot.to)
            .put("series", seriesArr)
    }

    /**
     * Retains previously displayed points when a series enters `collecting`, `stale`, or `unavailable`
     * with an empty or partial points array, preventing blank "未采集" flashes across refreshes/restarts.
     */
    fun merge(previous: UsageHeatmapSnapshot?, incoming: UsageHeatmapSnapshot?): UsageHeatmapSnapshot? {
        if (incoming == null) return previous
        if (previous == null) return incoming
        val prevByAgent = previous.series.associateBy { it.agent }
        val mergedSeries = incoming.series.map { cur ->
            val prev = prevByAgent[cur.agent]
            val shouldRetainPrev = prev != null &&
                prev.points.isNotEmpty() &&
                cur.status in setOf("collecting", "stale", "unavailable")
            if (shouldRetainPrev && cur.points.isEmpty()) {
                cur.copy(
                    points = prev!!.points,
                    observedAt = cur.observedAt ?: prev.observedAt
                )
            } else if (shouldRetainPrev && cur.points.size < prev!!.points.size) {
                val byDate = LinkedHashMap<String, UsageHeatmapPoint>()
                prev.points.forEach { byDate[it.date] = it }
                cur.points.forEach { byDate[it.date] = it }
                cur.copy(
                    points = byDate.values.sortedBy { it.date },
                    observedAt = cur.observedAt ?: prev.observedAt
                )
            } else {
                cur
            }
        }
        return incoming.copy(series = mergedSeries)
    }

    /**
     * Builds a Mon..Sun aligned natural-day calendar grid from `from` to `to` (inclusive) in `snapshot.timeZone`.
     * Leading null slots pad the first row to align columns strictly to Mon..Sun.
     * Distinguishes `MISSING` (no record for that date) vs `ZERO` (explicit 0) vs `LEVEL_1..LEVEL_4`.
     */
    fun buildCalendarGrid(snapshot: UsageHeatmapSnapshot, series: UsageHeatmapSeries): List<HeatmapDayCell?> {
        val zone = runCatching { ZoneId.of(snapshot.timeZone) }.getOrElse { ZoneId.systemDefault() }
        val endDate = runCatching { LocalDate.parse(snapshot.to) }.getOrElse { LocalDate.now(zone) }
        val startDate = runCatching { LocalDate.parse(snapshot.from) }.getOrElse { endDate.minusDays(27) }
        val totalDays = ChronoUnit.DAYS.between(startDate, endDate).coerceIn(0L, 95L).toInt() + 1

        val byDate = series.points.associateBy { it.date }
        val maxVal = series.points.mapNotNull { it.primaryCount() }.filter { it > 0L }.maxOrNull() ?: 0L

        val leadingBlanks = startDate.dayOfWeek.value - 1 // Monday=1 -> 0 blanks
        val cells = ArrayList<HeatmapDayCell?>(leadingBlanks + totalDays)
        repeat(leadingBlanks) { cells.add(null) }

        for (offset in 0 until totalDays) {
            val d = startDate.plusDays(offset.toLong())
            val key = d.toString()
            val pt = byDate[key]
            val metric = pt?.primaryCount()
            val cellState = when {
                pt == null || metric == null -> HeatmapCellState.MISSING
                metric <= 0L -> HeatmapCellState.ZERO
                maxVal <= 0L -> HeatmapCellState.LEVEL_1
                else -> {
                    val ratio = sqrt(metric.toDouble() / maxVal.toDouble())
                    when {
                        ratio >= 0.78 -> HeatmapCellState.LEVEL_4
                        ratio >= 0.52 -> HeatmapCellState.LEVEL_3
                        ratio >= 0.28 -> HeatmapCellState.LEVEL_2
                        else -> HeatmapCellState.LEVEL_1
                    }
                }
            }
            cells.add(
                HeatmapDayCell(
                    date = key,
                    dayOfMonth = d.dayOfMonth,
                    dayOfWeek = d.dayOfWeek,
                    state = cellState,
                    point = pt
                )
            )
        }
        return cells
    }

    fun statusLabel(status: String): String = when (status.lowercase(Locale.ROOT)) {
        "available" -> "已就绪"
        "collecting" -> "采集中…"
        "stale" -> "旧快照"
        "unsupported" -> "暂不支持"
        else -> "暂不可读"
    }

    fun coverageLabel(coverage: String): String = when (coverage) {
        "local_measurements" -> "本机已计量记录"
        "source_days" -> "平台按日统计"
        else -> "暂无用量来源"
    }

    fun inputBasisLabel(inputBasis: String): String = when (inputBasis) {
        "includes_cache_read" -> "输入含缓存读"
        "as_reported" -> "按平台原报口径"
        else -> "口径未声明"
    }

    fun weekdayChinese(dow: DayOfWeek): String = when (dow) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
}
