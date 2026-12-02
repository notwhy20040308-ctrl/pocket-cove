package com.lumi.agentpocket

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummaries
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummary
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepItem
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepsPage
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot

internal enum class TelemetryCallRange(val label: String) {
    TODAY("今日"), WEEK("本周"), ALL("全部");

    fun start(today: LocalDate): LocalDate? = when (this) {
        TODAY -> today
        WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        ALL -> null
    }
}

internal data class CallDay(val date: LocalDate?, val steps: List<TelemetryStepItem>) {
    fun label(today: LocalDate): String = when (date) {
        null -> "日期未知"
        today -> "今日"
        today.minusDays(1) -> "昨日"
        else -> if (date.year == today.year) date.format(monthDay) else date.toString()
    }

    private companion object {
        val monthDay: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")
    }
}

internal fun groupCallDays(steps: List<TelemetryStepItem>, zone: ZoneId): List<CallDay> =
    steps.groupBy { step ->
        PocketModels.parseIsoMs(step.createdAt).takeIf { it > 0 }?.let {
            Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        }
    }.map { (date, rows) -> CallDay(date, rows) }.sortedByDescending { it.date }

internal fun List<CallDay>.inRange(range: TelemetryCallRange, today: LocalDate): List<CallDay> {
    val start = range.start(today) ?: return this
    return filter { it.date != null && it.date in start..today }
}

internal fun defaultCallRange(days: List<CallDay>, today: LocalDate): TelemetryCallRange = when {
    days.isEmpty() || days.any { it.date == today } -> TelemetryCallRange.TODAY
    days.inRange(TelemetryCallRange.WEEK, today).isNotEmpty() -> TelemetryCallRange.WEEK
    else -> TelemetryCallRange.ALL
}

internal fun defaultCallRange(
    days: List<CallDay>,
    today: LocalDate,
    serverSummaries: TelemetryRangeSummaries?
): TelemetryCallRange = if (serverSummaries != null) {
    when {
        serverSummaries.today.callCount > 0 -> TelemetryCallRange.TODAY
        serverSummaries.week.callCount > 0 -> TelemetryCallRange.WEEK
        serverSummaries.all.callCount > 0 -> TelemetryCallRange.ALL
        else -> TelemetryCallRange.TODAY
    }
} else {
    defaultCallRange(days, today)
}

internal fun TelemetryRangeSummaries.forRange(range: TelemetryCallRange): TelemetryRangeSummary = when (range) {
    TelemetryCallRange.TODAY -> today
    TelemetryCallRange.WEEK -> week
    TelemetryCallRange.ALL -> all
}

internal enum class TelemetryTokenKind(val label: String, val isPrimary: Boolean) {
    CACHED_INPUT("命中缓存", isPrimary = false),
    UNCACHED_INPUT("未命中缓存", isPrimary = false),
    TOTAL_INPUT("输入总量", isPrimary = true),
    OUTPUT("输出", isPrimary = true)
}

internal data class TelemetryTokenBreakdown(
    val cachedInputTokens: Long? = null,
    val uncachedInputTokens: Long? = null,
    val totalInputTokens: Long? = null,
    val outputTokens: Long? = null,
    val thinkingTokens: Long? = null
) {
    val hasAnyTokens: Boolean
        get() = cachedInputTokens != null || uncachedInputTokens != null || totalInputTokens != null || outputTokens != null

    val hasCacheSplit: Boolean
        get() = cachedInputTokens != null && uncachedInputTokens != null

    fun valueFor(kind: TelemetryTokenKind): Long? = when (kind) {
        TelemetryTokenKind.CACHED_INPUT -> cachedInputTokens
        TelemetryTokenKind.UNCACHED_INPUT -> uncachedInputTokens
        TelemetryTokenKind.TOTAL_INPUT -> totalInputTokens
        TelemetryTokenKind.OUTPUT -> outputTokens
    }

    fun orderedItems(): List<Pair<TelemetryTokenKind, Long?>> =
        TelemetryTokenKind.entries.map { it to valueFor(it) }

    companion object {
        fun fromTotals(totals: SessionTelemetryModels.TelemetryTotals?): TelemetryTokenBreakdown? {
            if (totals == null) return null
            val totalInput = totals.prompt.coerceAtLeast(0L)
            val cached = totals.cached?.coerceIn(0L, totalInput)
            val uncached = cached?.let { totalInput - it }
            return TelemetryTokenBreakdown(
                cachedInputTokens = cached,
                uncachedInputTokens = uncached,
                totalInputTokens = totalInput,
                outputTokens = totals.output.coerceAtLeast(0L),
                thinkingTokens = totals.thinking?.takeIf { it > 0L }
            )
        }

        fun fromRangeSummary(summary: TelemetryRangeSummary): TelemetryTokenBreakdown {
            val rawInput = summary.totalInputTokens?.takeIf { it >= 0L }
            val rawCached = summary.totalCachedInputTokens?.takeIf { it >= 0L }
            val rawUncached = summary.totalUncachedInputTokens?.takeIf { it >= 0L }
            val totalInput = rawInput ?: if (rawCached != null && rawUncached != null) rawCached + rawUncached else null
            val cached: Long?
            val uncached: Long?
            when {
                totalInput != null && rawCached != null -> {
                    val clamped = rawCached.coerceAtMost(totalInput)
                    cached = clamped
                    uncached = totalInput - clamped
                }
                totalInput != null && rawUncached != null -> {
                    val clamped = rawUncached.coerceAtMost(totalInput)
                    uncached = clamped
                    cached = totalInput - clamped
                }
                else -> {
                    cached = null
                    uncached = null
                }
            }
            return TelemetryTokenBreakdown(
                cachedInputTokens = cached,
                uncachedInputTokens = uncached,
                totalInputTokens = totalInput,
                outputTokens = summary.totalOutputTokens?.takeIf { it >= 0L }
            )
        }
    }
}

internal enum class SummaryAuthoritativeSource {
    SERVER_RANGE,
    OVERVIEW_FALLBACK,
    LOADED_FALLBACK
}

internal data class ResolvedRangeSummary(
    val count: Int,
    val averageHitPct: Double?,
    val durationMs: Long?,
    val totalOutputTokens: Long?,
    val source: SummaryAuthoritativeSource,
    val isPartial: Boolean,
    val tokens: TelemetryTokenBreakdown = TelemetryTokenBreakdown(outputTokens = totalOutputTokens)
)

/**
 * Decouples the top summary information layer from the paginated detail list below:
 * 1. Prefer exact server-aggregated `rangeSummaries[range]` whenever no sub-source filter is active.
 *    If an older gateway returned `rangeSummaries` without input/cache totals, gracefully backfill
 *    from `overview.totals` (on ALL) or complete local rows (when `!partialLoaded`).
 * 2. On legacy snapshots lacking `rangeSummaries`, fall back cleanly on `ALL` to authoritative
 *    `overview` / `stepsPage.totalCount` instead of pretending the paginated slice is the whole session.
 * 3. When a local source filter (e.g. subagent-only) or legacy non-ALL partial slice is active,
 *    summarize loaded rows (including all 4 token kinds) and mark `isPartial = true` honestly.
 */
internal fun resolveRangeSummary(
    range: TelemetryCallRange,
    serverSummaries: TelemetryRangeSummaries?,
    overview: SessionContextSnapshot?,
    page: TelemetryStepsPage,
    loadedGroups: List<CallDay>,
    sourceFilterActive: Boolean,
    partialLoaded: Boolean
): ResolvedRangeSummary {
    if (!sourceFilterActive && serverSummaries != null) {
        val exact = serverSummaries.forRange(range)
        var tokens = TelemetryTokenBreakdown.fromRangeSummary(exact)
        if (tokens.totalInputTokens == null && exact.callCount > 0) {
            val fallback = when {
                range == TelemetryCallRange.ALL -> TelemetryTokenBreakdown.fromTotals(overview?.totals)
                !partialLoaded -> summarizeCallTokens(loadedGroups).takeIf { it.hasAnyTokens }
                else -> null
            }
            if (fallback != null) {
                tokens = fallback.copy(outputTokens = tokens.outputTokens ?: fallback.outputTokens)
            }
        }
        return ResolvedRangeSummary(
            count = exact.callCount,
            averageHitPct = exact.avgCacheHitPct,
            durationMs = exact.totalDurationMs,
            totalOutputTokens = tokens.outputTokens,
            source = SummaryAuthoritativeSource.SERVER_RANGE,
            isPartial = false,
            tokens = tokens
        )
    }
    val loaded = summarizeCalls(loadedGroups)
    if (!sourceFilterActive && serverSummaries == null && range == TelemetryCallRange.ALL) {
        val knownTotal = maxOf(page.totalCount, overview?.calls?.total ?: 0, loaded.count)
        if (knownTotal > loaded.count || partialLoaded) {
            val tokens = TelemetryTokenBreakdown.fromTotals(overview?.totals) ?: TelemetryTokenBreakdown()
            return ResolvedRangeSummary(
                count = knownTotal,
                averageHitPct = overview?.cache?.sessionPct ?: loaded.averageHitPct,
                durationMs = if (partialLoaded) null else loaded.durationMs,
                totalOutputTokens = tokens.outputTokens,
                source = SummaryAuthoritativeSource.OVERVIEW_FALLBACK,
                isPartial = false,
                tokens = tokens
            )
        }
    }
    val loadedTokens = summarizeCallTokens(loadedGroups)
    return ResolvedRangeSummary(
        count = loaded.count,
        averageHitPct = loaded.averageHitPct,
        durationMs = loaded.durationMs,
        totalOutputTokens = loadedTokens.outputTokens,
        source = SummaryAuthoritativeSource.LOADED_FALLBACK,
        isPartial = partialLoaded,
        tokens = loadedTokens
    )
}

internal fun summarizeCallTokens(days: List<CallDay>): TelemetryTokenBreakdown {
    var totalSteps = 0
    var totalInput = 0L
    var totalCached = 0L
    var totalUncached = 0L
    var cacheSplitCount = 0
    var totalOutput = 0L
    var anyTokenData = false
    for (day in days) {
        for (step in day.steps) {
            totalSteps++
            val prompt = step.promptTokens.coerceAtLeast(0L)
            val output = step.outputTokens.coerceAtLeast(0L)
            val cached = step.cachedInputTokens?.takeIf { it >= 0L }
            val fresh = step.freshInputTokens?.takeIf { it >= 0L }
            if (prompt > 0L || output > 0L || cached != null || fresh != null) {
                anyTokenData = true
            }
            val effectiveInput = if (prompt == 0L && cached != null && fresh != null) cached + fresh else prompt
            totalInput += effectiveInput
            totalOutput += output
            if (cached != null) {
                val clamped = cached.coerceAtMost(effectiveInput)
                totalCached += clamped
                totalUncached += effectiveInput - clamped
                cacheSplitCount++
            } else if (fresh != null) {
                val clamped = fresh.coerceAtMost(effectiveInput)
                totalUncached += clamped
                totalCached += effectiveInput - clamped
                cacheSplitCount++
            }
        }
    }
    if (totalSteps == 0 || !anyTokenData) return TelemetryTokenBreakdown()
    val hasFullSplit = cacheSplitCount == totalSteps
    return TelemetryTokenBreakdown(
        cachedInputTokens = if (hasFullSplit) totalCached else null,
        uncachedInputTokens = if (hasFullSplit) totalUncached else null,
        totalInputTokens = totalInput,
        outputTokens = totalOutput
    )
}

internal fun formatRangeSummaryLine(summary: ResolvedRangeSummary): String {
    val countFormatted = String.format(Locale.US, "%,d", summary.count)
    val prefix = if (summary.isPartial) "已加载 " else "共 "
    val hit = summary.averageHitPct?.let { "${it.roundToInt()}%" } ?: "—"
    val duration = SessionTelemetryModels.formatSummaryDuration(summary.durationMs).ifBlank { "—" }
    return "${prefix}${countFormatted} 次 · 平均缓存命中 $hit · 累计 $duration"
}

internal data class CallSummary(val count: Int, val averageHitPct: Double?, val durationMs: Long?)

internal fun summarizeCalls(days: List<CallDay>): CallSummary {
    var count = 0
    var hits = 0
    var hitSum = 0.0
    var duration: Long? = null
    for (day in days) {
        for (step in day.steps) {
            count++
            step.cacheHitPct?.takeIf { it in 0.0..100.0 }?.let {
                hitSum += it
                hits++
            }
            step.durationMs?.takeIf { it >= 0 }?.let { duration = (duration ?: 0L) + it }
        }
    }
    return CallSummary(count, if (hits == 0) null else hitSum / hits, duration)
}

internal fun needsOlderCalls(days: List<CallDay>, range: TelemetryCallRange, today: LocalDate): Boolean {
    val start = range.start(today) ?: return true
    return days.none { it.date != null && it.date < start }
}

internal fun SessionTelemetryModels.TelemetryStepsPage.isPartialRange(
    days: List<CallDay>, range: TelemetryCallRange, today: LocalDate
): Boolean {
    val gap = gaps.keys.firstOrNull() ?: return hasMore && needsOlderCalls(days, range, today)
    val start = range.start(today) ?: return true
    val boundaryDay = days.find { day -> day.steps.any { it.stepId == gap } }?.date
    return boundaryDay == null || boundaryDay >= start
}

internal enum class CallOrigin(val label: String) {
    ALL("全部"), MAIN("主会话"), SUBAGENT("子代理")
}

internal data class CallSourceChoice(
    val origin: CallOrigin,
    val agentId: String? = null,
    val label: String = origin.label
) {
    fun accepts(step: TelemetryStepItem): Boolean = when (origin) {
        CallOrigin.ALL -> true
        CallOrigin.MAIN -> !step.isSubagent
        CallOrigin.SUBAGENT -> step.isSubagent && (agentId == null || agentId == step.agentId)
    }
}

// Derive choices before applying the source filter so the user can switch back.
internal fun callSourceChoices(days: List<CallDay>): List<CallSourceChoice> {
    val steps = days.asSequence().flatMap { it.steps }
    val children = steps.filter { it.isSubagent }.distinctBy { it.agentId }.toList()
    if (children.isEmpty()) return emptyList()
    val mixed = steps.any { !it.isSubagent }
    val namedChildren = children.filter { it.agentId.isNotBlank() && it.agentId != "main" }
        .groupBy { it.agentLabel }.values.mapNotNull { it.singleOrNull() }
    if (!mixed && namedChildren.size < 2) return emptyList()
    return buildList {
        add(CallSourceChoice(CallOrigin.ALL))
        if (mixed) {
            add(CallSourceChoice(CallOrigin.MAIN))
            add(CallSourceChoice(CallOrigin.SUBAGENT))
        }
        if (namedChildren.size > 1) namedChildren.forEach { step ->
            add(CallSourceChoice(CallOrigin.SUBAGENT, step.agentId, step.agentLabel))
        }
    }
}

internal fun List<CallDay>.fromSource(choice: CallSourceChoice?): List<CallDay> {
    if (choice == null || choice.origin == CallOrigin.ALL) return this
    return mapNotNull { day ->
        val visible = day.steps.filter(choice::accepts)
        if (visible.isEmpty()) null else day.copy(steps = visible)
    }
}
