package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal enum class RecapHeatTier {
    ZERO,
    LOW,
    MEDIUM,
    HIGH,
    PEAK
}

internal enum class RecapTokenSegmentKind {
    FRESH_INPUT,
    CACHED_INPUT,
    OUTPUT,
    THINKING
}

internal data class RecapDailyHeatCell(
    val date: String,
    val shortDate: String,
    val dayOfMonth: Int?,
    val weekdayLabel: String,
    val requests: Long,
    val tier: RecapHeatTier,
    val sharePct: String
)

internal data class RecapHourlyBucket(
    val hour: Int,
    val label: String,
    val rangeLabel: String,
    val requests: Long,
    val tier: RecapHeatTier,
    val isPeak: Boolean
)

internal data class RecapKpiItem(
    val label: String,
    val value: String,
    val subValue: String? = null
)

internal data class RecapTokenCellSpec(
    val kind: RecapTokenSegmentKind,
    val label: String,
    val barTokens: Long,
    val displayTokens: Long,
    val valueText: String,
    val shareText: String
)

/** Semantic color helpers for Usage Recap across Liquid Glass and Paper Journal four-state skins. */
internal object RecapPalette {
    val FreshInput = Color(0xFF8B63E6)
    val CachedInput = Color(0xFF4B8AF0)
    val Output = Color(0xFF2FA880)
    val Thinking = Color(0xFFDF9634)
    private val CodexNightReadable = Color(0xFF7FA6D6)

    private fun resolveCompatTokens(paper: Boolean, night: Boolean): UiSkinTokens =
        BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night)

    fun tokenColor(kind: RecapTokenSegmentKind, tokens: UiSkinTokens): Color {
        val floating = tokens.capabilities.floatingChrome
        val night = tokens.night
        return when (kind) {
            RecapTokenSegmentKind.FRESH_INPUT -> if (!floating) (if (night) Color(0xFFB39AE8) else Color(0xFF6B4EA8)) else FreshInput
            RecapTokenSegmentKind.CACHED_INPUT -> if (!floating) (if (night) Color(0xFF83B5E0) else Color(0xFF2E5F8F)) else CachedInput
            RecapTokenSegmentKind.OUTPUT -> if (!floating) (if (night) Color(0xFF7BC49F) else Color(0xFF28644A)) else Output
            RecapTokenSegmentKind.THINKING -> if (!floating) (if (night) Color(0xFFE3B176) else Color(0xFFA86424)) else Thinking
        }
    }

    fun tokenColor(kind: RecapTokenSegmentKind, paper: Boolean, night: Boolean): Color =
        tokenColor(kind, resolveCompatTokens(paper, night))

    fun agentColor(agent: String, tokens: UiSkinTokens): Color {
        if (tokens.capabilities.floatingChrome && tokens.night && agent.trim().equals("codex", ignoreCase = true)) {
            return CodexNightReadable
        }
        return tokens.colors.platformAccent(agent)
    }

    fun agentColor(agent: String, paper: Boolean, night: Boolean): Color =
        agentColor(agent, resolveCompatTokens(paper, night))

    fun effortColor(effort: String, accent: Color, tokens: UiSkinTokens): Color {
        val floating = tokens.capabilities.floatingChrome
        val night = tokens.night
        return when (effort.trim().lowercase(Locale.ROOT)) {
            "xhigh" -> if (!floating) (if (night) Color(0xFFE591AA) else Color(0xFFA63D4E)) else Color(0xFFE05A7A)
            "high" -> if (!floating) (if (night) Color(0xFFB39AE8) else Color(0xFF5D46A0)) else Color(0xFF7B61FF)
            "medium" -> if (!floating) (if (night) Color(0xFF7BC49F) else Color(0xFF286B64)) else Color(0xFF2EA8A1)
            "low" -> if (!floating) (if (night) Color(0xFF9AC98E) else Color(0xFF3E784B)) else Color(0xFF56B870)
            "minimal" -> if (!floating) tokens.colors.inkSecondary else Color(0xFF94A3B8)
            else -> accent
        }
    }

    fun effortColor(effort: String, accent: Color, paper: Boolean, night: Boolean): Color =
        effortColor(effort, accent, resolveCompatTokens(paper, night))
}

/**
 * Pure presentation, heat-bucketing, model-slug sanitization, and KPI aggregation helpers
 * for the Usage Recap feature (JVM unit-testable without Android runtime).
 */
internal object UsageRecapPresentation {
    private val rawModelSlugRegex = Regex(
        pattern = """(?i)\b(?:models/)?(?:gemini|gpt|claude|deepseek|qwen|llama|mistral|o[134])[-_][a-z0-9._-]+\b"""
    )

    fun formatSharePct(part: Long, total: Long): String {
        if (part <= 0L || total <= 0L) return "0%"
        val pct = (part.toDouble() / total.toDouble()) * 100.0
        return if (pct < 1.0) "<1%" else "${Math.round(pct)}%"
    }

    fun cleanModelLabel(displayName: String?, modelSlug: String? = null): String {
        val primary = displayName?.trim().orEmpty()
        val fallback = modelSlug?.trim().orEmpty()
        val candidate = primary.ifBlank { fallback }
        if (candidate.isEmpty()) return ""
        return SessionCapabilities.humanizeModelSlug(candidate)
    }

    fun cleanOneLiner(oneLiner: String, models: List<RecapModelItem> = emptyList()): String {
        var text = oneLiner.trim()
        if (text.isEmpty()) return ""
        for (item in models) {
            val slug = item.model.trim()
            if (slug.length >= 4 && text.contains(slug, ignoreCase = true)) {
                val cleaned = cleanModelLabel(item.displayName, slug)
                if (cleaned.isNotBlank() && !cleaned.equals(slug, ignoreCase = true)) {
                    text = text.replace(slug, cleaned, ignoreCase = true)
                }
            }
        }
        return rawModelSlugRegex.replace(text) { match ->
            val raw = match.value
            if (raw.any { it.isUpperCase() } && !raw.startsWith("models/", ignoreCase = true)) raw
            else SessionCapabilities.humanizeModelSlug(raw)
        }
    }

    fun localizeEffortLabel(effort: String, fallback: String = ""): String {
        val fromEffort = SessionTelemetryModels.thinkingEffortLabel(effort)
        if (fromEffort.isNotBlank() && !fromEffort.equals(effort, ignoreCase = true)) return fromEffort
        val fromFallback = SessionTelemetryModels.thinkingEffortLabel(fallback)
        if (fromFallback.isNotBlank()) return fromFallback
        return fallback.ifBlank { effort }
    }

    fun heatTierFor(value: Long, maxValue: Long): RecapHeatTier {
        if (value <= 0L || maxValue <= 0L) return RecapHeatTier.ZERO
        if (value >= maxValue) return RecapHeatTier.PEAK
        val norm = sqrt(value.toDouble()) / sqrt(maxValue.toDouble())
        return when {
            norm <= 0.36 -> RecapHeatTier.LOW
            norm <= 0.64 -> RecapHeatTier.MEDIUM
            norm <= 0.86 -> RecapHeatTier.HIGH
            else -> RecapHeatTier.PEAK
        }
    }

    fun weekdayChinese(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    fun buildDailyHeatCells(dailySeries: List<RecapDailyPoint>): List<RecapDailyHeatCell> {
        if (dailySeries.isEmpty()) return emptyList()
        val maxReqs = dailySeries.maxOfOrNull { it.requests.coerceAtLeast(0L) } ?: 0L
        val totalReqs = dailySeries.sumOf { it.requests.coerceAtLeast(0L) }
        return dailySeries.map { pt ->
            val reqs = pt.requests.coerceAtLeast(0L)
            val parsed = runCatching { LocalDate.parse(pt.date.trim()) }.getOrNull()
            val shortDate = if (parsed != null) {
                String.format(Locale.US, "%02d-%02d", parsed.monthValue, parsed.dayOfMonth)
            } else {
                pt.date.trim().takeLast(5)
            }
            RecapDailyHeatCell(
                date = pt.date.trim(),
                shortDate = shortDate,
                dayOfMonth = parsed?.dayOfMonth,
                weekdayLabel = parsed?.let { weekdayChinese(it.dayOfWeek) }.orEmpty(),
                requests = reqs,
                tier = heatTierFor(reqs, maxReqs),
                sharePct = formatSharePct(reqs, totalReqs)
            )
        }
    }

    fun buildCalendarAlignedGrid(cells: List<RecapDailyHeatCell>): List<RecapDailyHeatCell?> {
        if (cells.isEmpty()) return emptyList()
        val firstDate = runCatching { LocalDate.parse(cells.first().date) }.getOrNull() ?: return cells
        val leadingNulls = (firstDate.dayOfWeek.value - 1).coerceIn(0, 6)
        val out = ArrayList<RecapDailyHeatCell?>(leadingNulls + cells.size)
        repeat(leadingNulls) { out.add(null) }
        out.addAll(cells)
        return out
    }

    fun defaultSelectedDate(cells: List<RecapDailyHeatCell>): String? {
        if (cells.isEmpty()) return null
        return cells.lastOrNull { it.requests > 0L }?.date ?: cells.last().date
    }

    fun buildHourlyBuckets(hourly: List<Long>, peakHour: Int?): List<RecapHourlyBucket> {
        val values = List(24) { idx -> hourly.getOrElse(idx) { 0L }.coerceAtLeast(0L) }
        val maxVal = values.maxOrNull() ?: 0L
        val resolvedPeak = peakHour?.takeIf { it in 0..23 && values[it] > 0L }
            ?: values.indices.maxByOrNull { values[it] }?.takeIf { values[it] > 0L }
        return values.mapIndexed { hour, count ->
            val nextHour = (hour + 1) % 24
            val startLabel = String.format(Locale.US, "%02d:00", hour)
            val endLabel = if (hour == 23) "24:00" else String.format(Locale.US, "%02d:00", nextHour)
            RecapHourlyBucket(
                hour = hour,
                label = startLabel,
                rangeLabel = "$startLabel–$endLabel",
                requests = count,
                tier = heatTierFor(count, maxVal),
                isPeak = resolvedPeak == hour && count > 0L
            )
        }
    }

    fun buildHeroKpis(
        summary: RecapSummary,
        tokenBreakdown: RecapTokenBreakdown,
        period: String
    ): List<RecapKpiItem> {
        val hasTokens = tokenBreakdown.totalTokens > 0L
        val effectiveHitRate = tokenBreakdown.cacheHitRate ?: summary.cacheHitRate
        return listOf(
            RecapKpiItem(
                label = if (hasTokens) "总 Token" else "计量请求",
                value = if (hasTokens) UsageRecapModels.formatCompact(tokenBreakdown.totalTokens)
                else UsageRecapModels.formatCompact(summary.totalRequests),
                subValue = if (hasTokens) "${UsageRecapModels.formatCompact(summary.totalRequests)} 次请求" else null
            ),
            RecapKpiItem(
                label = if (period == "day") "推进会话" else "活跃天数",
                value = if (period == "day") "${summary.activeSessions}"
                else "${summary.activeDays}/${summary.totalDays}",
                subValue = if (period == "day") "个活跃会话"
                else if (summary.activeSessions > 0) "${summary.activeSessions} 个会话" else "自然日"
            ),
            RecapKpiItem(
                label = "缓存命中",
                value = UsageRecapModels.formatPercent(effectiveHitRate),
                subValue = if (tokenBreakdown.cachedInputTokens > 0L) {
                    "复用 ${UsageRecapModels.formatCompact(tokenBreakdown.cachedInputTokens)}"
                } else null
            )
        )
    }

    fun buildTokenCells(breakdown: RecapTokenBreakdown): List<RecapTokenCellSpec> {
        val outputBar = if (breakdown.thinkingTokens > 0L && breakdown.outputTokens >= breakdown.thinkingTokens) {
            breakdown.outputTokens - breakdown.thinkingTokens
        } else {
            breakdown.outputTokens
        }
        val thinkingShare = when {
            breakdown.thinkingTokens <= 0L -> "未产生"
            breakdown.outputTokens > 0L -> "占输出 ${formatSharePct(breakdown.thinkingTokens, breakdown.outputTokens)}"
            else -> formatSharePct(breakdown.thinkingTokens, breakdown.totalTokens)
        }
        return listOf(
            RecapTokenCellSpec(
                kind = RecapTokenSegmentKind.FRESH_INPUT,
                label = "新输入",
                barTokens = breakdown.freshInputTokens,
                displayTokens = breakdown.freshInputTokens,
                valueText = UsageRecapModels.formatCompact(breakdown.freshInputTokens),
                shareText = formatSharePct(breakdown.freshInputTokens, breakdown.totalTokens)
            ),
            RecapTokenCellSpec(
                kind = RecapTokenSegmentKind.CACHED_INPUT,
                label = "缓存命中",
                barTokens = breakdown.cachedInputTokens,
                displayTokens = breakdown.cachedInputTokens,
                valueText = UsageRecapModels.formatCompact(breakdown.cachedInputTokens),
                shareText = formatSharePct(breakdown.cachedInputTokens, breakdown.totalTokens)
            ),
            RecapTokenCellSpec(
                kind = RecapTokenSegmentKind.OUTPUT,
                label = "模型输出",
                barTokens = outputBar,
                displayTokens = breakdown.outputTokens,
                valueText = UsageRecapModels.formatCompact(breakdown.outputTokens),
                shareText = formatSharePct(breakdown.outputTokens, breakdown.totalTokens)
            ),
            RecapTokenCellSpec(
                kind = RecapTokenSegmentKind.THINKING,
                label = "深度思考",
                barTokens = breakdown.thinkingTokens,
                displayTokens = breakdown.thinkingTokens,
                valueText = UsageRecapModels.formatCompact(breakdown.thinkingTokens),
                shareText = thinkingShare
            )
        )
    }

    private fun defaultAgentLabel(agent: String): String = when (agent.trim().lowercase(Locale.ROOT)) {
        "antigravity" -> "Antigravity"
        "aistudio" -> "AI Studio"
        "lumi" -> "露米"
        "apm" -> "APM"
        "codex" -> "Codex"
        else -> agent.trim().ifEmpty { "Agent" }
    }

    fun buildSessionMeta(
        session: RecapSessionItem,
        agentLabel: String = defaultAgentLabel(session.agent)
    ): String = buildList {
        add(agentLabel)
        add("${session.requests} 次")
        if (session.outputTokens > 0L) {
            add("输出 ${UsageRecapModels.formatCompact(session.outputTokens)}")
        }
        val cleanModel = cleanModelLabel(session.topModel)
        if (cleanModel.isNotBlank()) add(cleanModel)
        session.topEffort?.let { eff ->
            val cn = localizeEffortLabel(eff, eff)
            if (cn.isNotBlank()) add(cn)
        }
    }.joinToString(" · ")

    fun formatPeakHourLabel(peakHour: Int?, peakHourRequests: Long): String? {
        if (peakHour == null || peakHour !in 0..23 || peakHourRequests <= 0L) return null
        return String.format(Locale.US, "高峰 %02d:00 · %d 次", peakHour, peakHourRequests)
    }

    fun formatShareWholePct(share: Double): String {
        val clamped = share.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        return "${(clamped * 100.0).roundToInt()}%"
    }

    fun formatFooterCaption(generatedAt: String): String {
        val genLabel = generatedAt.trim().takeIf { it.isNotEmpty() }?.let { PocketModels.shortTime(it) }.orEmpty()
        return if (genLabel.isNotEmpty()) "每日 23:59 归档 · 更新于 $genLabel" else "每日 23:59 归档"
    }
}
