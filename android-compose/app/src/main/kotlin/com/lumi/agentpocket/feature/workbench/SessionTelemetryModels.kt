package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import kotlinx.serialization.Serializable
import org.json.JSONObject
import java.util.Locale

/**
 * Session-level detailed telemetry domain models, pure Map/JSON parsers, pagination merger,
 * and shared display-tier classifiers aligned with:
 * docs/session-telemetry-spec.md
 */
object SessionTelemetryModels {

    enum class MetricTier {
        MUTED, GOOD, INFO, WARN, DANGER
    }

    @Serializable
    data class TelemetryCalls(
        val total: Int,
        val main: Int,
        val subagent: Int? = null,
        val compaction: Int? = null,
        val failedOrRetried: Int? = null
    )

    @Serializable
    data class TelemetryPerformance(
        val tokPerSec: Double? = null,
        val avgTokPerSec: Double? = null,
        val speedBasis: String? = null,       // generation | request_total | turn_single_call
        val speedSamples: Int? = null,
        val ttfbMs: Long? = null,
        val avgTtftMs: Long? = null,
        val ttftBasis: String? = null,        // native | turn_ttft
        val acceptLatencyMs: Long? = null,
        val charsPerSec: Double? = null,
        val totalTokPerSec: Double? = null,
        val generationMs: Long? = null,
        val turnDurationMs: Long? = null
    )

    @Serializable
    data class TelemetryCache(
        val latestPct: Double? = null,
        val sessionPct: Double? = null
    )

    @Serializable
    data class TelemetryTotals(
        val prompt: Long,
        val cached: Long? = null,
        val output: Long,
        val thinking: Long? = null
    )

    @Serializable
    data class TelemetryCost(
        val sessionUsd: Double? = null,
        val latestStepUsd: Double? = null,
        val basis: String,                    // provider | catalog_estimate
        val unpricedCalls: Int? = null
    )

    @Serializable
    data class TelemetryAvailability(
        val buckets: ObservationStatus = ObservationStatus.UNAVAILABLE,
        val steps: ObservationStatus = ObservationStatus.UNAVAILABLE,
        val subagents: ObservationStatus = ObservationStatus.UNSUPPORTED,
        val cost: ObservationStatus = ObservationStatus.UNAVAILABLE
    )

    @Serializable
    data class TelemetryEnvironment(
        val workspace: String? = null,
        val branch: String? = null,
        val worktree: Boolean = false,
        val mode: String? = null,                // default | plan
        val permission: String? = null,          // readonly | workspace | approval | full
        val permissionSource: String? = null,    // owner | rollout | creation | ide_global | gateway_global | unknown
        val permissionEffective: String? = null, // next_turn | last_turn | active_turn | at_creation | unknown
        val permissionScope: String? = null,     // session | platform
        val terminalAutoExecution: String? = null, // off | auto | sandbox | eager
        val artifactReviewMode: String? = null,  // always | auto | turbo
        val personaRevision: Int? = null
    ) {
        fun toCompactChips(english: Boolean = shouldUseEnglishModelLabels()): List<String> = buildList {
            workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (!branch.isNullOrBlank()) {
                add(if (worktree) "worktree · $branch" else branch)
            } else if (worktree) {
                add("worktree")
            }
            when (mode?.lowercase(Locale.ROOT)) {
                "plan" -> add(if (english) "Plan Mode" else "规划模式")
                "default" -> add(if (english) "Default Mode" else "默认模式")
                else -> mode?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            when (permission?.lowercase(Locale.ROOT)) {
                "readonly" -> add(if (english) "Read-only" else "只读")
                "workspace" -> add(if (english) "Workspace Write" else "工作区写入")
                "approval" -> add(if (english) "Approval Required" else "需确认")
                "full" -> add(if (english) "Full Access" else "完全权限")
                else -> permission?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            if (personaRevision != null) {
                add(if (english) "Persona v$personaRevision" else "人格 v$personaRevision")
            }
        }

        fun toCompactChips(context: Context): List<String> = buildList {
            workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (!branch.isNullOrBlank()) {
                add(if (worktree) "worktree · $branch" else branch)
            } else if (worktree) {
                add("worktree")
            }
            when (mode?.lowercase(Locale.ROOT)) {
                "plan" -> add(context.getString(R.string.chat_telemetry_mode_plan))
                "default" -> add(context.getString(R.string.chat_telemetry_mode_default))
                else -> mode?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            when (permission?.lowercase(Locale.ROOT)) {
                "readonly" -> add(context.getString(R.string.chat_telemetry_perm_readonly))
                "workspace" -> add(context.getString(R.string.chat_telemetry_perm_workspace))
                "approval" -> add(context.getString(R.string.chat_telemetry_perm_approval))
                "full" -> add(context.getString(R.string.chat_telemetry_perm_full))
                else -> permission?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            if (personaRevision != null) {
                add(context.getString(R.string.chat_telemetry_persona_rev, personaRevision))
            }
        }
    }

    @Serializable
    data class TelemetryAlert(
        val code: String,
        val label: String,
        val severity: String = "warn"      // warn | danger
    )

    @Serializable
    data class ContextBucketChild(
        val id: String,
        val label: String,
        val tokens: Long
    )

    @Serializable
    data class ContextBucketItem(
        val key: String,
        val label: String,
        val tokens: Long,
        val percent: Double,
        val children: List<ContextBucketChild> = emptyList()
    )

    @Serializable
    data class ContextBucketsSection(
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val alignedToTokens: Long? = null,
        val windowTokens: Long? = null,
        val compactionLimitTokens: Long? = null,
        val postCompactionInherited: Boolean = false,
        val items: List<ContextBucketItem> = emptyList()
    )

    @Serializable
    data class TelemetryStepAnomaly(
        val count: Int,
        val primaryKind: String,
        val severity: String,                 // warn | danger
        val totalDelaySec: Double? = null,
        val excerpt: String? = null
    )

    @Serializable
    data class TelemetryStepItem(
        val stepId: String,
        val stepIndex: Int,
        val turnIndex: Int? = null,
        val turnPromptPreview: String? = null,
        val createdAt: String,
        val agentId: String,
        val agentLabel: String,
        val agentKind: String,                // main | subagent | swarm_worker | side_question
        val purpose: String,                  // chat | compaction | background
        val modelId: String,
        val modelLabel: String,
        val responseModel: String? = null,
        val thinkingEffort: String? = null,
        val status: String,                   // done | error | canceled | interrupted | running
        val promptTokens: Long,
        val freshInputTokens: Long? = null,
        val cachedInputTokens: Long? = null,
        val outputTokens: Long,
        val thinkingTokens: Long? = null,
        val cacheHitPct: Double? = null,
        val durationMs: Long? = null,
        val ttftMs: Long? = null,
        val tokPerSec: Double? = null,
        val speedBasis: String? = null,
        val speedEligible: Boolean = false,
        val speedReason: String? = null,
        val costUsd: Double? = null,
        val costBasis: String? = null,
        val hasToolCalls: Boolean = false,
        val anomaly: TelemetryStepAnomaly? = null,
        val isSubagent: Boolean = isChildKind(agentKind),
        val subagentRole: String? = null,
        val generationMs: Long? = null,
        val totalTokPerSec: Double? = null,
        val turnDurationMs: Long? = null,
        val turnTtftMs: Long? = null
    ) {
        val subagentBadge: String?
            get() = subagentBadge(shouldUseEnglishModelLabels())

        fun subagentBadge(english: Boolean): String? = if (isSubagent) {
            subagentRole?.let { if (english) "Subagent · $it" else "子代理 · $it" }
                ?: if (english) "Subagent" else "子代理"
        } else {
            null
        }

        fun subagentBadge(context: Context): String? = if (isSubagent) {
            subagentRole?.let { context.getString(R.string.telemetry_step_subagent_role, it) }
                ?: context.getString(R.string.telemetry_origin_subagent)
        } else {
            null
        }
    }

    @Serializable
    data class TelemetryStepsPage(
        val status: ObservationStatus,
        val totalCount: Int,
        val returnedCount: Int,
        val hasMore: Boolean,
        val nextBeforeStep: String? = null,
        val items: List<TelemetryStepItem> = emptyList(),
        // A cursor after the last cached step of each disconnected newer segment.
        val gaps: Map<String, String> = emptyMap()
    ) {
        val loadCursor: String? get() = gaps.values.firstOrNull() ?: nextBeforeStep.takeIf { hasMore }
    }

    @Serializable
    data class TelemetryAgentSummary(
        val agentId: String,
        val agentKind: String,
        val shortLabel: String,
        val role: String? = null,
        val status: String,
        val callCount: Int,
        val promptTokens: Long,
        val outputTokens: Long,
        val avgTokPerSec: Double? = null,
        val costUsd: Double? = null,
        val lastActiveAt: String? = null
    )

    @Serializable
    data class TelemetryModelSummary(
        val modelId: String,
        val modelLabel: String,
        val responseModel: String? = null,
        val callCount: Int,
        val promptTokens: Long,
        val cachedInputTokens: Long? = null,
        val outputTokens: Long,
        val avgTokPerSec: Double? = null,
        val costUsd: Double? = null
    )

    @Serializable
    data class TelemetryRangeSummary(
        val callCount: Int,
        val avgCacheHitPct: Double? = null,
        val totalDurationMs: Long? = null,
        val totalOutputTokens: Long? = null,
        val totalCachedInputTokens: Long? = null,
        val totalUncachedInputTokens: Long? = null,
        val totalInputTokens: Long? = null
    )

    @Serializable
    data class TelemetryRangeSummaries(
        val today: TelemetryRangeSummary = TelemetryRangeSummary(0),
        val week: TelemetryRangeSummary = TelemetryRangeSummary(0),
        val all: TelemetryRangeSummary = TelemetryRangeSummary(0)
    )

    @Serializable
    data class SessionTelemetrySnapshot(
        val schemaVersion: Int = 2,
        val sessionId: String,
        val platform: String,
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val telemetryRevision: String,
        val agentScope: String = "all",
        val inputBasis: String = "unknown",
        val indexing: Boolean = false,
        val overview: SessionContextSnapshot? = null,
        val buckets: ContextBucketsSection? = null,
        val stepsPage: TelemetryStepsPage? = null,
        val rangeSummaries: TelemetryRangeSummaries? = null,
        val agents: List<TelemetryAgentSummary> = emptyList(),
        val models: List<TelemetryModelSummary> = emptyList(),
        val environment: TelemetryEnvironment? = null,
        val alerts: List<TelemetryAlert> = emptyList(),
        val isFixture: Boolean = false
    )

    // ---- Shared Display-Rule Tier Classifiers (aligned with telemetry-display-rules.mjs) ----

    fun classifySpeedTier(tokPerSec: Double?): MetricTier {
        if (tokPerSec == null || tokPerSec.isNaN() || tokPerSec <= 0.0) return MetricTier.MUTED
        return when {
            tokPerSec >= 60.0 -> MetricTier.GOOD
            tokPerSec >= 35.0 -> MetricTier.INFO
            tokPerSec >= 20.0 -> MetricTier.WARN
            else -> MetricTier.DANGER
        }
    }

    fun classifyCacheTier(hitPct: Double?): MetricTier {
        if (hitPct == null || hitPct.isNaN()) return MetricTier.MUTED
        return when {
            hitPct >= 85.0 -> MetricTier.GOOD
            hitPct >= 65.0 -> MetricTier.INFO
            hitPct >= 30.0 -> MetricTier.WARN
            else -> MetricTier.DANGER
        }
    }

    fun classifyTtftTier(ttftMs: Long?): MetricTier {
        if (ttftMs == null || ttftMs < 0L) return MetricTier.MUTED
        return when {
            ttftMs >= 30_000L -> MetricTier.DANGER
            ttftMs >= 18_000L -> MetricTier.WARN
            else -> MetricTier.INFO
        }
    }

    fun classifyStepCostTier(costUsd: Double?): MetricTier {
        if (costUsd == null || costUsd.isNaN() || costUsd < 0.0) return MetricTier.MUTED
        return when {
            costUsd >= 0.30 -> MetricTier.DANGER
            costUsd >= 0.15 -> MetricTier.WARN
            else -> MetricTier.MUTED
        }
    }

    fun formatCostUsd(costUsd: Double?): String {
        if (costUsd == null || costUsd.isNaN() || costUsd < 0.0) return ""
        return when {
            costUsd == 0.0 -> "$0.00"
            costUsd < 0.001 -> "<$0.001"
            costUsd < 1.0 -> String.format(Locale.US, "$%.3f", costUsd)
            costUsd < 100.0 -> String.format(Locale.US, "$%.2f", costUsd)
            else -> String.format(Locale.US, "$%.0f", costUsd)
        }
    }

    fun formatDurationMs(ms: Long?): String {
        if (ms == null || ms < 0L) return ""
        return when {
            ms < 1000L -> "${ms}ms"
            ms < 10_000L -> String.format(Locale.US, "%.2fs", ms / 1000.0)
            ms < 100_000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
            else -> "${ms / 1000L}s"
        }
    }

    /**
     * Human-friendly cumulative duration formatter for range summaries (`42.5s`, `18m20s`, `11h24m`).
     */
    fun formatSummaryDuration(ms: Long?): String {
        if (ms == null || ms < 0L) return ""
        return when {
            ms < 1000L -> "${ms}ms"
            ms < 60_000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
            ms < 3_600_000L -> {
                val mins = ms / 60_000L
                val secs = (ms % 60_000L) / 1000L
                if (secs == 0L) "${mins}m" else "${mins}m${secs}s"
            }
            else -> {
                val hours = ms / 3_600_000L
                val mins = (ms % 3_600_000L) / 60_000L
                String.format(Locale.US, "%dh%02dm", hours, mins)
            }
        }
    }

    fun formatSpeedTps(tps: Double?): String {
        if (tps == null || tps.isNaN() || tps < 0.0) return ""
        return String.format(Locale.US, "%.1f tok/s", tps)
    }

    data class DisplayRate(val value: Double, val label: String)

    fun displayRate(
        tokPerSec: Double?,
        totalTokPerSec: Double?,
        basis: String?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): DisplayRate? {
        if (totalTokPerSec != null) {
            return DisplayRate(totalTokPerSec, if (english) "E2E speed" else "全程均速")
        }
        if (tokPerSec != null) {
            val label = when (basis) {
                "request_total" -> if (english) "E2E speed" else "全程均速"
                "generation" -> if (english) "Gen speed" else "生成速率"
                else -> if (english) "Speed" else "速率"
            }
            return DisplayRate(tokPerSec, label)
        }
        return null
    }

    fun displayRate(context: Context, tokPerSec: Double?, totalTokPerSec: Double?, basis: String?): DisplayRate? {
        if (totalTokPerSec != null) {
            return DisplayRate(totalTokPerSec, context.getString(R.string.telemetry_rate_total))
        }
        if (tokPerSec != null) {
            val label = when (basis) {
                "request_total" -> context.getString(R.string.telemetry_rate_total)
                "generation" -> context.getString(R.string.telemetry_rate_gen)
                else -> context.getString(R.string.telemetry_rate_generic)
            }
            return DisplayRate(tokPerSec, label)
        }
        return null
    }

    fun speedBasisLabel(basis: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (basis?.trim()?.lowercase(Locale.ROOT)) {
            "generation" -> if (english) "Gen speed excludes TTFT wait" else "生成速率已扣除首字等待"
            "request_total" -> if (english) "End-to-end request rate" else "端到端请求口径"
            "turn_single_call" -> if (english) "Single-call reply turn" else "单调用纯回复轮口径"
            else -> ""
        }

    fun speedBasisLabel(context: Context, basis: String?): String = when (basis?.trim()?.lowercase(Locale.ROOT)) {
        "generation" -> context.getString(R.string.telemetry_basis_generation)
        "request_total" -> context.getString(R.string.telemetry_basis_request_total)
        "turn_single_call" -> context.getString(R.string.telemetry_basis_turn_single)
        else -> ""
    }

    fun costBasisLabel(basis: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (basis?.trim()?.lowercase(Locale.ROOT)) {
            "provider" -> if (english) "Provider reported" else "平台实报"
            "catalog_estimate" -> if (english) "Catalog estimate" else "目录估算"
            else -> ""
        }

    fun costBasisLabel(context: Context, basis: String?): String = when (basis?.trim()?.lowercase(Locale.ROOT)) {
        "provider" -> context.getString(R.string.telemetry_cost_provider)
        "catalog_estimate" -> context.getString(R.string.telemetry_cost_catalog)
        else -> ""
    }

    fun speedReasonLabel(reason: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (reason?.trim()?.lowercase(Locale.ROOT)) {
            "short_timing" -> if (english) "Duration < 0.5s" else "耗时<0.5s"
            "short_sample" -> if (english) "Output < 50 tok" else "输出<50tok"
            "compaction" -> if (english) "Compaction step" else "压缩步"
            "canceled" -> if (english) "Canceled" else "已取消"
            "error" -> if (english) "Call failed" else "调用失败"
            "interrupted" -> if (english) "Interrupted" else "已中断"
            "multi_call_or_tool_turn" -> if (english) "Multi-call / tool turn" else "多步/含工具轮"
            "inconsistent_timing" -> if (english) "Inconsistent timing" else "计时异常"
            "missing_ttft" -> if (english) "Missing TTFT" else "缺少首字时间"
            "incomplete_or_invalid_timing" -> if (english) "Incomplete or invalid timing" else "计时未完成或无效"
            "invalid_output_tokens" -> if (english) "Missing valid output tokens" else "缺少有效输出量"
            else -> ""
        }

    fun speedReasonLabel(context: Context, reason: String?): String = when (reason?.trim()?.lowercase(Locale.ROOT)) {
        "short_timing" -> context.getString(R.string.telemetry_reason_short_timing)
        "short_sample" -> context.getString(R.string.telemetry_reason_short_sample)
        "compaction" -> context.getString(R.string.telemetry_reason_compaction)
        "canceled" -> context.getString(R.string.telemetry_reason_canceled)
        "error" -> context.getString(R.string.telemetry_reason_error)
        "interrupted" -> context.getString(R.string.telemetry_reason_interrupted)
        "multi_call_or_tool_turn" -> context.getString(R.string.telemetry_reason_multi_call)
        "inconsistent_timing" -> context.getString(R.string.telemetry_reason_inconsistent)
        "missing_ttft" -> context.getString(R.string.telemetry_reason_missing_ttft)
        "incomplete_or_invalid_timing" -> context.getString(R.string.telemetry_reason_invalid_timing)
        "invalid_output_tokens" -> context.getString(R.string.telemetry_reason_invalid_output)
        else -> ""
    }

    internal fun canonicalThinkingEffort(effort: String?): String = when (effort?.trim()?.lowercase(Locale.ROOT)) {
        "none", "off", "关闭" -> "off"
        "minimal", "min", "最少", "极低" -> "minimal"
        "low", "低" -> "low"
        "medium", "med", "中" -> "medium"
        "high", "高" -> "high"
        "xhigh", "extra_high", "extra high", "极高" -> "xhigh"
        "max", "最高" -> "max"
        "ultra", "超强" -> "ultra"
        "auto", "dynamic", "自动" -> "auto"
        else -> effort?.trim().orEmpty()
    }

    fun thinkingEffortLabel(effort: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (canonicalThinkingEffort(effort)) {
            "off" -> if (english) "Off" else "关闭"
            "minimal" -> if (english) "Minimal" else "极低"
            "low" -> if (english) "Low" else "低"
            "medium" -> if (english) "Medium" else "中"
            "high" -> if (english) "High" else "高"
            "xhigh" -> if (english) "Extra High" else "极高"
            "max" -> if (english) "Max" else "最高"
            "ultra" -> if (english) "Ultra" else "超强"
            "auto" -> if (english) "Auto" else "自动"
            else -> effort?.trim().orEmpty()
        }

    fun thinkingEffortLabel(context: Context, effort: String?): String = when (canonicalThinkingEffort(effort)) {
        "off" -> context.getString(R.string.telemetry_effort_off)
        "minimal" -> context.getString(R.string.telemetry_effort_minimal)
        "low" -> context.getString(R.string.telemetry_effort_low)
        "medium" -> context.getString(R.string.telemetry_effort_medium)
        "high" -> context.getString(R.string.telemetry_effort_high)
        "xhigh" -> context.getString(R.string.telemetry_effort_xhigh)
        "max" -> context.getString(R.string.telemetry_effort_max)
        "ultra" -> context.getString(R.string.telemetry_effort_ultra)
        "auto" -> context.getString(R.string.telemetry_effort_auto)
        else -> effort?.trim().orEmpty()
    }

    /**
     * Compact numeric badge for the segmented Telemetry tab header so narrow 360dp screens
     * never truncate the tab label even on sessions with thousands of calls.
     */
    fun formatTabCountBadge(count: Int?): String = when {
        count == null || count <= 0 -> ""
        count > 999 -> "999+"
        else -> count.toString()
    }

    /**
     * Humanizes the top-bar actual routing model badge (e.g. `gemini-4-neon` -> `Routed · Gemini 4 Neon`).
     */
    fun formatReroutedModelBadge(
        actualModelId: String?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String {
        val raw = actualModelId?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val clean = SessionCapabilities.formatCompactModelBadge(raw).ifBlank { raw }
        return if (english) "Routed · $clean" else "实际路由 · $clean"
    }

    fun formatReroutedModelBadge(context: Context, actualModelId: String?): String {
        val raw = actualModelId?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val clean = SessionCapabilities.formatCompactModelBadge(raw).ifBlank { raw }
        return context.getString(R.string.telemetry_rerouted_dot, clean)
    }

    /**
     * Resolves a human-readable model display name from `modelLabel` / `modelId` without exposing raw slugs.
     */
    fun formatModelDisplayName(modelLabel: String?, modelId: String?): String {
        val raw = modelLabel?.trim()?.takeIf { it.isNotBlank() }
            ?: modelId?.trim()?.takeIf { it.isNotBlank() }
            ?: return ""
        return SessionCapabilities.formatCompactModelBadge(raw).ifBlank { raw }
    }

    private val MODEL_CANONICAL_SEPARATOR_REGEX = Regex("""[^a-z0-9]+""")

    private fun canonicalModelBaseKey(raw: String): String {
        val compact = SessionCapabilities.formatCompactModelBadge(raw).ifBlank { raw }
        val base = compact.substringBefore(" · ").trim()
        return base.lowercase(Locale.ROOT).replace(MODEL_CANONICAL_SEPARATOR_REGEX, "")
    }

    /**
     * Returns a cleaned response-model name only when it genuinely differs from the displayed model
     * (suppressing redundant noise like `Gemini 4 Neon · 高` -> `gemini-4-neon`,
     * or `Claude Opus 5.5 · 高` -> `Claude Opus 5.5 High` / `claude-opus-5-5-high`).
     */
    fun resolveReroutedResponseLabel(
        displayName: String,
        modelId: String?,
        responseModel: String?
    ): String? {
        val rawResp = responseModel?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (!modelId.isNullOrBlank() && rawResp.equals(modelId.trim(), ignoreCase = true)) return null
        val cleanResp = SessionCapabilities.formatCompactModelBadge(rawResp).ifBlank { rawResp }
        val baseDisplay = SessionCapabilities.formatCompactModelBadge(displayName).ifBlank { displayName }
            .substringBefore(" · ").trim()
        val baseResp = cleanResp.substringBefore(" · ").trim()
        if (baseDisplay.isNotEmpty() && baseDisplay.equals(baseResp, ignoreCase = true)) return null
        val canonDisplay = canonicalModelBaseKey(displayName)
        val canonResp = canonicalModelBaseKey(cleanResp)
        if (canonDisplay.isNotEmpty() && canonDisplay == canonResp) return null
        if (!modelId.isNullOrBlank()) {
            val canonModelId = canonicalModelBaseKey(modelId)
            if (canonModelId.isNotEmpty() && canonModelId == canonResp) return null
        }
        return cleanResp
    }

    /**
     * Resolves the top session-status reroute chip text (`实际路由 · <Model>`) only when the actual
     * routed model genuinely differs from the requested/displayed model.
     */
    fun resolveContextReroutedBadge(
        ctx: SessionContextSnapshot?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String {
        if (ctx == null || !ctx.isModelRerouted()) return ""
        val displayModel = formatModelDisplayName(ctx.modelLabel, ctx.requestedModelId)
        val rerouted = resolveReroutedResponseLabel(
            displayName = displayModel,
            modelId = ctx.requestedModelId,
            responseModel = ctx.actualModelId
        ) ?: return ""
        return if (english) "Routed · $rerouted" else "实际路由 · $rerouted"
    }

    fun resolveContextReroutedBadge(context: Context, ctx: SessionContextSnapshot?): String {
        if (ctx == null || !ctx.isModelRerouted()) return ""
        val displayModel = formatModelDisplayName(ctx.modelLabel, ctx.requestedModelId)
        val rerouted = resolveReroutedResponseLabel(
            displayName = displayModel,
            modelId = ctx.requestedModelId,
            responseModel = ctx.actualModelId
        ) ?: return ""
        return context.getString(R.string.telemetry_rerouted_dot, rerouted)
    }

    /**
     * Builds the clean expanded-row model metadata line for a telemetry step without raw slugs or duplicate effort tags.
     */
    fun formatStepModelMeta(
        step: TelemetryStepItem,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String {
        val cleanModel = formatModelDisplayName(step.modelLabel, step.modelId)
        val rerouted = resolveReroutedResponseLabel(cleanModel, step.modelId, step.responseModel)
        val effort = thinkingEffortLabel(step.thinkingEffort, english)
        val modelAlreadyHasEffort = effort.isNotEmpty() && cleanModel.endsWith("· $effort")
        val primary = buildString {
            if (cleanModel.isNotBlank()) {
                append(cleanModel)
                if (effort.isNotBlank() && !modelAlreadyHasEffort) {
                    append(" · ").append(effort)
                }
            } else if (effort.isNotBlank()) {
                append(if (english) "Thinking: " else "思考：").append(effort)
            }
            if (!rerouted.isNullOrBlank()) {
                if (isNotEmpty()) append(" → ")
                append(rerouted)
            }
        }
        return buildList {
            if (primary.isNotBlank()) add(primary)
            if (step.agentKind != "main" && step.agentLabel.isNotBlank()) add(step.agentLabel.trim())
        }.joinToString(" · ")
    }

    fun stepPurposeBadgeLabel(
        purpose: String?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String = when (purpose?.trim()?.lowercase(Locale.ROOT)) {
        "compaction" -> if (english) "Compact" else "压缩"
        "background" -> if (english) "Background" else "后台"
        else -> ""
    }

    fun stepPurposeBadgeLabel(context: Context, purpose: String?): String = when (purpose?.trim()?.lowercase(Locale.ROOT)) {
        "compaction" -> context.getString(R.string.telemetry_purpose_compaction)
        "background" -> context.getString(R.string.telemetry_purpose_background)
        else -> ""
    }

    fun stepStatusBadgeLabel(
        status: String?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String = when (status?.trim()?.lowercase(Locale.ROOT)) {
        "error" -> if (english) "Failed" else "失败"
        "canceled" -> if (english) "Canceled" else "已取消"
        "interrupted" -> if (english) "Interrupted" else "已中断"
        "running" -> if (english) "Running" else "进行中"
        else -> ""
    }

    fun stepStatusBadgeLabel(context: Context, status: String?): String = when (status?.trim()?.lowercase(Locale.ROOT)) {
        "error" -> context.getString(R.string.telemetry_status_error)
        "canceled" -> context.getString(R.string.telemetry_status_canceled)
        "interrupted" -> context.getString(R.string.telemetry_status_interrupted)
        "running" -> context.getString(R.string.telemetry_status_running)
        else -> ""
    }

    // ---- Pure Map & JSON Parsers (JVM unit-testable, preserving numeric 0, omitting missing) ----

    private fun Map<String, Any?>.optDouble(key: String): Double? {
        val raw = this[key] ?: return null
        val d = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return if (d == null || d.isNaN()) null else d
    }

    private fun Map<String, Any?>.rate(key: String): Double? =
        optDouble(key)?.takeIf { it.isFinite() && it >= 0.0 }

    private fun Map<String, Any?>.milliseconds(key: String): Long? = optLong(key)?.takeIf { it >= 0 }

    private fun Map<String, Any?>.optLong(key: String): Long? {
        val raw = this[key] ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
    }

    private fun Map<String, Any?>.optInt(key: String): Int? = optLong(key)?.toInt()

    private fun Map<String, Any?>.optBool(key: String, default: Boolean = false): Boolean {
        val raw = this[key] ?: return default
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            else -> default
        }
    }

    private fun Map<String, Any?>.optStr(key: String): String? {
        val raw = this[key] ?: return null
        val s = raw.toString().trim()
        return s.ifEmpty { null }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optMap(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.optList(key: String): List<Any?>? = this[key] as? List<Any?>

    private val genericActorRoles = setOf("assistant", "user", "system", "developer", "tool", "main", "agent")

    private fun isChildKind(value: String?): Boolean =
        when (value?.trim()?.lowercase(Locale.ROOT)) {
            "subagent", "swarm_worker" -> true
            else -> false
        }

    private fun Map<String, Any?>.roleText(key: String): String? =
        (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

    fun parseCallsMap(map: Map<String, Any?>?): TelemetryCalls? {
        if (map == null) return null
        val total = map.optInt("total") ?: return null
        val main = map.optInt("main") ?: total
        return TelemetryCalls(
            total = total,
            main = main,
            subagent = map.optInt("subagent"),
            compaction = map.optInt("compaction"),
            failedOrRetried = map.optInt("failedOrRetried")
        )
    }

    fun parsePerformanceMap(map: Map<String, Any?>?): TelemetryPerformance? {
        if (map == null) return null
        val perf = TelemetryPerformance(
            tokPerSec = map.rate("tokPerSec") ?: map.rate("latestTokPerSec"),
            avgTokPerSec = map.rate("avgTokPerSec"),
            totalTokPerSec = map.rate("totalTokPerSec"),
            turnDurationMs = map.milliseconds("turnDurationMs") ?: map.milliseconds("durationMs"),
            generationMs = map.milliseconds("generationMs"),
            speedBasis = map.optStr("speedBasis"),
            speedSamples = map.optInt("speedSamples") ?: map.optInt("speedSampleCount"),
            ttfbMs = map.milliseconds("ttftMs") ?: map.milliseconds("ttfbMs")
                ?: map.milliseconds("latestTtftMs") ?: map.milliseconds("turnTtftMs"),
            avgTtftMs = map.milliseconds("avgTtftMs"),
            ttftBasis = map.optStr("ttftBasis"),
            acceptLatencyMs = map.optLong("acceptLatencyMs"),
            charsPerSec = map.optDouble("charsPerSec")
        )
        return if (perf.tokPerSec != null || perf.avgTokPerSec != null || perf.ttfbMs != null ||
            perf.avgTtftMs != null || perf.acceptLatencyMs != null || perf.charsPerSec != null ||
            perf.totalTokPerSec != null || perf.turnDurationMs != null || perf.generationMs != null || perf.speedBasis != null
        ) perf else null
    }

    fun parseCacheMap(map: Map<String, Any?>?): TelemetryCache? {
        if (map == null) return null
        val latest = map.optDouble("latestPct") ?: map.optDouble("latestHitPct")
        val session = map.optDouble("sessionPct") ?: map.optDouble("sessionHitPct")
        return if (latest != null || session != null) TelemetryCache(latest, session) else null
    }

    fun parseTotalsMap(map: Map<String, Any?>?): TelemetryTotals? {
        if (map == null) return null
        val prompt = map.optLong("prompt") ?: map.optLong("promptTokens") ?: return null
        val output = map.optLong("output") ?: map.optLong("outputTokens") ?: 0L
        return TelemetryTotals(
            prompt = prompt,
            cached = map.optLong("cached") ?: map.optLong("cachedInputTokens"),
            output = output,
            thinking = map.optLong("thinking") ?: map.optLong("thinkingTokens")
        )
    }

    fun parseCostMap(map: Map<String, Any?>?): TelemetryCost? {
        if (map == null) return null
        val sessionUsd = map.optDouble("sessionUsd")
        val latestUsd = map.optDouble("latestStepUsd")
        val unpriced = map.optInt("unpricedCalls")
        if (sessionUsd == null && latestUsd == null && unpriced == null) return null
        return TelemetryCost(
            sessionUsd = sessionUsd,
            latestStepUsd = latestUsd,
            basis = map.optStr("basis") ?: "catalog_estimate",
            unpricedCalls = unpriced
        )
    }

    fun parseAvailabilityMap(map: Map<String, Any?>?): TelemetryAvailability? {
        if (map == null) return null
        return TelemetryAvailability(
            buckets = ObservationStatus.parse(map.optStr("buckets")),
            steps = ObservationStatus.parse(map.optStr("steps")),
            subagents = ObservationStatus.parse(map.optStr("subagents") ?: "unsupported"),
            cost = ObservationStatus.parse(map.optStr("cost"))
        )
    }

    fun parseEnvironmentMap(map: Map<String, Any?>?): TelemetryEnvironment? {
        if (map == null) return null
        val env = TelemetryEnvironment(
            workspace = map.optStr("workspace"),
            branch = map.optStr("branch"),
            worktree = map.optBool("worktree", false),
            mode = map.optStr("mode"),
            permission = map.optStr("permission"),
            permissionSource = map.optStr("permissionSource"),
            permissionEffective = map.optStr("permissionEffective"),
            permissionScope = map.optStr("permissionScope"),
            terminalAutoExecution = map.optStr("terminalAutoExecution"),
            artifactReviewMode = map.optStr("artifactReviewMode"),
            personaRevision = map.optInt("personaRevision")
        )
        return if (env.workspace != null || env.branch != null || env.worktree ||
            env.mode != null || env.permission != null || env.permissionSource != null ||
            env.permissionEffective != null || env.permissionScope != null ||
            env.terminalAutoExecution != null || env.artifactReviewMode != null ||
            env.personaRevision != null
        ) env else null
    }

    @Suppress("UNCHECKED_CAST")
    fun parseAlertsList(
        list: List<Any?>?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): List<TelemetryAlert> {
        if (list.isNullOrEmpty()) return emptyList()
        return list.mapNotNull { entry ->
            val am = entry as? Map<String, Any?> ?: return@mapNotNull null
            val code = am.optStr("code") ?: return@mapNotNull null
            val defaultLabel = when (code) {
                "cache_drop" -> if (english) "Cache drop" else "缓存跌落"
                "near_compaction" -> if (english) "Near compaction" else "逼近压缩"
                "model_rerouted" -> if (english) "Model rerouted" else "模型改路由"
                "turn_aborted" -> if (english) "Turn aborted" else "轮次中断"
                else -> code
            }
            TelemetryAlert(
                code = code,
                label = am.optStr("label") ?: defaultLabel,
                severity = am.optStr("severity") ?: if (code == "turn_aborted") "danger" else "warn"
            )
        }.take(3)
    }

    fun parseRangeSummaryMap(map: Map<String, Any?>?): TelemetryRangeSummary? {
        if (map == null) return null
        val callCount = map.optInt("callCount")?.takeIf { it >= 0 } ?: return null
        val rawInput = map.optLong("totalInputTokens")?.takeIf { it >= 0L }
        val rawCached = map.optLong("totalCachedInputTokens")?.takeIf { it >= 0L }
        val rawUncached = map.optLong("totalUncachedInputTokens")?.takeIf { it >= 0L }
        val resolvedInput = rawInput ?: if (rawCached != null && rawUncached != null) rawCached + rawUncached else null
        val resolvedCached: Long?
        val resolvedUncached: Long?
        when {
            resolvedInput != null && rawCached != null -> {
                val clamped = rawCached.coerceAtMost(resolvedInput)
                resolvedCached = clamped
                resolvedUncached = resolvedInput - clamped
            }
            resolvedInput != null && rawUncached != null -> {
                val clamped = rawUncached.coerceAtMost(resolvedInput)
                resolvedUncached = clamped
                resolvedCached = resolvedInput - clamped
            }
            else -> {
                resolvedCached = null
                resolvedUncached = null
            }
        }
        return TelemetryRangeSummary(
            callCount = callCount,
            avgCacheHitPct = map.optDouble("avgCacheHitPct")?.takeIf { it in 0.0..100.0 },
            totalDurationMs = map.milliseconds("totalDurationMs"),
            totalOutputTokens = map.optLong("totalOutputTokens")?.takeIf { it >= 0L },
            totalCachedInputTokens = resolvedCached,
            totalUncachedInputTokens = resolvedUncached,
            totalInputTokens = resolvedInput
        )
    }

    fun parseRangeSummariesMap(map: Map<String, Any?>?): TelemetryRangeSummaries? {
        if (map == null) return null
        val today = parseRangeSummaryMap(map.optMap("today"))
        val week = parseRangeSummaryMap(map.optMap("week"))
        val all = parseRangeSummaryMap(map.optMap("all"))
        if (today == null && week == null && all == null) return null
        return TelemetryRangeSummaries(
            today = today ?: TelemetryRangeSummary(0),
            week = week ?: TelemetryRangeSummary(0),
            all = all ?: TelemetryRangeSummary(0)
        )
    }

    fun parseSessionTelemetry(json: JSONObject): SessionTelemetrySnapshot =
        parseSessionTelemetryMap(WorkbenchModelParsers.jsonObjectToMap(json))

    @Suppress("UNCHECKED_CAST")
    fun parseSessionTelemetryMap(json: Map<String, Any?>): SessionTelemetrySnapshot {
        val overviewMap = json.optMap("overview")
        val overview = overviewMap?.let { WorkbenchModelParsers.parseSessionContextMap(it) }

        val bucketsMap = json.optMap("buckets")
        val buckets = bucketsMap?.let { bm ->
            val items = bm.optList("items").orEmpty().mapNotNull { entry ->
                val item = entry as? Map<String, Any?> ?: return@mapNotNull null
                val key = item.optStr("key") ?: return@mapNotNull null
                val tokens = item.optLong("tokens") ?: return@mapNotNull null
                val children = item.optList("children").orEmpty().mapNotNull { cEntry ->
                    val cm = cEntry as? Map<String, Any?> ?: return@mapNotNull null
                    val cid = cm.optStr("id") ?: return@mapNotNull null
                    val ctok = cm.optLong("tokens") ?: return@mapNotNull null
                    ContextBucketChild(cid, cm.optStr("label") ?: cid, ctok)
                }
                ContextBucketItem(
                    key = key,
                    label = item.optStr("label") ?: key,
                    tokens = tokens,
                    percent = item.optDouble("percent") ?: 0.0,
                    children = children
                )
            }
            ContextBucketsSection(
                status = ObservationStatus.parse(bm.optStr("status")),
                source = bm.optStr("source") ?: json.optStr("source") ?: "gateway",
                observedAt = bm.optStr("observedAt") ?: json.optStr("observedAt").orEmpty(),
                alignedToTokens = bm.optLong("alignedToTokens"),
                windowTokens = bm.optLong("windowTokens"),
                compactionLimitTokens = bm.optLong("compactionLimitTokens"),
                postCompactionInherited = bm.optBool("postCompactionInherited", false),
                items = items
            )
        }

        val stepsMap = json.optMap("stepsPage")
        val stepsPage = stepsMap?.let { sm ->
            val items = sm.optList("items").orEmpty().mapNotNull { entry ->
                val item = entry as? Map<String, Any?> ?: return@mapNotNull null
                val stepId = item.optStr("stepId") ?: return@mapNotNull null
                val anomalyMap = item.optMap("anomaly")
                val anomaly = anomalyMap?.let { am ->
                    val cnt = am.optInt("count") ?: 0
                    if (cnt > 0) {
                        TelemetryStepAnomaly(
                            count = cnt,
                            primaryKind = am.optStr("primaryKind") ?: "error",
                            severity = am.optStr("severity") ?: "warn",
                            totalDelaySec = am.optDouble("totalDelaySec"),
                            excerpt = am.optStr("excerpt")
                        )
                    } else null
                }
                val sourceText = item.roleText("source")
                val source = item.optMap("source") ?: sourceText?.takeIf { it.startsWith("{") }?.let {
                    runCatching { WorkbenchModelParsers.jsonObjectToMap(JSONObject(it)) }.getOrNull()
                }
                val child = item.optMap("subagent") ?: source?.optMap("subagent")
                val role = item.roleText("subagentRole") ?: child?.roleText("role")
                    ?: child?.optMap("thread_spawn")?.roleText("agent_role")
                    ?: item.optMap("subagentMeta")?.roleText("role")
                val actorRole = item.roleText("actorRole")
                val kind = item.optStr("agentKind")
                val legacyChild = isChildKind(kind) || isChildKind(sourceText) ||
                    isChildKind(actorRole) || item.optBool("subagent") ||
                    !child.isNullOrEmpty() || role != null
                val isSubagent = item.optBool("isSubagent", legacyChild)
                TelemetryStepItem(
                    stepId = stepId,
                    stepIndex = item.optInt("stepIndex") ?: 0,
                    turnIndex = item.optInt("turnIndex"),
                    turnPromptPreview = item.optStr("turnPromptPreview"),
                    createdAt = item.optStr("createdAt").orEmpty(),
                    agentId = item.optStr("agentId") ?: "main",
                    agentLabel = item.optStr("agentLabel") ?: if (isSubagent) {
                        if (shouldUseEnglishModelLabels()) "Subagent" else "子代理"
                    } else {
                        if (shouldUseEnglishModelLabels()) "Main" else "主代理"
                    },
                    agentKind = when {
                        !isSubagent && isChildKind(kind) -> "main"
                        kind != null -> kind
                        isSubagent -> "subagent"
                        else -> "main"
                    },
                    isSubagent = isSubagent,
                    subagentRole = if (isSubagent) role ?: actorRole?.takeUnless {
                        isChildKind(it) || it.lowercase(Locale.ROOT) in genericActorRoles
                    } else null,
                    purpose = item.optStr("purpose") ?: "chat",
                    modelId = item.optStr("modelId").orEmpty(),
                    modelLabel = item.optStr("modelLabel") ?: item.optStr("modelId").orEmpty(),
                    responseModel = item.optStr("responseModel"),
                    thinkingEffort = item.optStr("thinkingEffort"),
                    status = item.optStr("status") ?: "done",
                    promptTokens = item.optLong("promptTokens") ?: 0L,
                    freshInputTokens = item.optLong("freshInputTokens"),
                    cachedInputTokens = item.optLong("cachedInputTokens"),
                    outputTokens = item.optLong("outputTokens") ?: 0L,
                    thinkingTokens = item.optLong("thinkingTokens"),
                    cacheHitPct = item.optDouble("cacheHitPct"),
                    durationMs = item.milliseconds("durationMs"),
                    ttftMs = item.milliseconds("ttftMs"),
                    generationMs = item.milliseconds("generationMs"),
                    turnDurationMs = item.milliseconds("turnDurationMs"),
                    turnTtftMs = item.milliseconds("turnTtftMs"),
                    totalTokPerSec = item.rate("totalTokPerSec"),
                    tokPerSec = item.rate("tokPerSec"),
                    speedBasis = item.optStr("speedBasis"),
                    speedEligible = item.optBool("speedEligible", false),
                    speedReason = item.optStr("speedReason"),
                    costUsd = item.optDouble("costUsd"),
                    costBasis = item.optStr("costBasis"),
                    hasToolCalls = item.optBool("hasToolCalls", false),
                    anomaly = anomaly
                )
            }
            TelemetryStepsPage(
                status = ObservationStatus.parse(sm.optStr("status")),
                totalCount = sm.optInt("totalCount") ?: items.size,
                returnedCount = sm.optInt("returnedCount") ?: items.size,
                hasMore = sm.optBool("hasMore", false),
                nextBeforeStep = sm.optStr("nextBeforeStep"),
                items = items
            )
        }

        val agents = json.optList("agents").orEmpty().mapNotNull { entry ->
            val am = entry as? Map<String, Any?> ?: return@mapNotNull null
            val aid = am.optStr("agentId") ?: return@mapNotNull null
            TelemetryAgentSummary(
                agentId = aid,
                agentKind = am.optStr("agentKind") ?: "main",
                shortLabel = am.optStr("shortLabel") ?: aid,
                role = am.optStr("role"),
                status = am.optStr("status") ?: "idle",
                callCount = am.optInt("callCount") ?: 0,
                promptTokens = am.optLong("promptTokens") ?: 0L,
                outputTokens = am.optLong("outputTokens") ?: 0L,
                avgTokPerSec = am.optDouble("avgTokPerSec"),
                costUsd = am.optDouble("costUsd"),
                lastActiveAt = am.optStr("lastActiveAt")
            )
        }

        val models = json.optList("models").orEmpty().mapNotNull { entry ->
            val mm = entry as? Map<String, Any?> ?: return@mapNotNull null
            val mid = mm.optStr("modelId") ?: return@mapNotNull null
            TelemetryModelSummary(
                modelId = mid,
                modelLabel = mm.optStr("modelLabel") ?: mid,
                responseModel = mm.optStr("responseModel"),
                callCount = mm.optInt("callCount") ?: 0,
                promptTokens = mm.optLong("promptTokens") ?: 0L,
                cachedInputTokens = mm.optLong("cachedInputTokens"),
                outputTokens = mm.optLong("outputTokens") ?: 0L,
                avgTokPerSec = mm.optDouble("avgTokPerSec"),
                costUsd = mm.optDouble("costUsd")
            )
        }

        val rangeSummaries = parseRangeSummariesMap(json.optMap("rangeSummaries"))
        val topEnvironment = parseEnvironmentMap(json.optMap("environment")) ?: overview?.environment
        val topAlerts = parseAlertsList(json.optList("alerts")).ifEmpty { overview?.alerts.orEmpty() }

        return SessionTelemetrySnapshot(
            schemaVersion = json.optInt("schemaVersion") ?: 2,
            sessionId = json.optStr("sessionId").orEmpty(),
            platform = json.optStr("platform").orEmpty(),
            status = ObservationStatus.parse(json.optStr("status") ?: "unavailable"),
            source = json.optStr("source") ?: "gateway",
            observedAt = json.optStr("observedAt").orEmpty(),
            telemetryRevision = json.optStr("telemetryRevision").orEmpty(),
            agentScope = json.optStr("agentScope") ?: "all",
            inputBasis = json.optStr("inputBasis") ?: "unknown",
            indexing = json.optBool("indexing", false),
            overview = overview,
            buckets = buckets,
            stepsPage = stepsPage,
            rangeSummaries = rangeSummaries,
            agents = agents,
            models = models,
            environment = topEnvironment,
            alerts = topAlerts,
            isFixture = false
        )
    }

    fun mergeNewerTelemetryHead(
        existing: SessionTelemetrySnapshot?,
        incoming: SessionTelemetrySnapshot
    ): SessionTelemetrySnapshot {
        val matching = existing?.takeIf { it.sessionId == incoming.sessionId && it.agentScope == incoming.agentScope }
        val old = matching?.stepsPage
        val summaries = incoming.rangeSummaries ?: matching?.rangeSummaries
        val head = incoming.stepsPage ?: return incoming.copy(stepsPage = old, rangeSummaries = summaries)
        return incoming.copy(stepsPage = stitchPage(emptyList(), head, old), rangeSummaries = summaries)
    }

    /** Prefix is already contiguous. Insert one network page before the cached suffix. */
    private fun stitchPage(
        prefix: List<TelemetryStepItem>,
        fresh: TelemetryStepsPage,
        suffix: TelemetryStepsPage?
    ): TelemetryStepsPage {
        val old = suffix?.items.orEmpty()
        val rows = (prefix + fresh.items + old).distinctBy { it.stepId }
        if (old.isEmpty() || suffix == null) {
            return fresh.copy(items = rows, returnedCount = rows.size)
        }
        val fetched = fresh.items.mapTo(hashSetOf()) { it.stepId }
        val last = fresh.items.lastOrNull()?.stepId
        val deepestMatch = old.indexOfLast { it.stepId in fetched }
        val endsInCache = last != null && old.any { it.stepId == last }
        val crossedBoundary = deepestMatch >= 0 && old[deepestMatch].stepId in suffix.gaps
        val endsInHole = deepestMatch < 0 || (!endsInCache && crossedBoundary)
        val gaps = buildMap {
            if (endsInHole && last != null && fresh.hasMore && fresh.nextBeforeStep != null) {
                put(last, fresh.nextBeforeStep)
            }
            // A page ending on a cached boundary still needs that boundary's cursor.
            suffix.gaps.filterKeys { it !in fetched || it == last }.forEach { (id, cursor) -> put(id, cursor) }
        }
        val extendedTail = prefix.isNotEmpty() && old.last().stepId in fetched && !endsInCache
        val tail = if (extendedTail) fresh else suffix
        return fresh.copy(items = rows, returnedCount = rows.size, gaps = gaps,
            hasMore = tail.hasMore, nextBeforeStep = tail.nextBeforeStep)
    }

    fun mergeOlderSteps(
        existing: SessionTelemetrySnapshot?,
        incomingPage: TelemetryStepsPage
    ): SessionTelemetrySnapshot? {
        if (existing == null) return null
        val old = existing.stepsPage ?: return existing.copy(stepsPage = incomingPage)
        val gap = old.gaps.entries.firstOrNull()
        val end = if (gap == null) old.items.size else old.items.indexOfFirst { it.stepId == gap.key } + 1
        val suffix = gap?.let { old.copy(items = old.items.drop(end), gaps = old.gaps - it.key) }
        val merged = stitchPage(old.items.take(end), incomingPage, suffix)
        require(merged.loadCursor == null || merged.loadCursor != old.loadCursor) { "Gateway returned duplicate pagination cursor" }
        return existing.copy(stepsPage = merged)
    }

    fun fixtureTelemetry(
        scenario: WorkbenchModels.FixtureScenario,
        sessionId: String,
        platform: String,
        currentModelId: String? = null
    ): SessionTelemetrySnapshot {
        val obs = PocketModels.nowIsoUtc()
        val overview = WorkbenchFixtures.fixtureContextSnapshot(scenario, currentModelId)
        val isAntigravity = platform.equals("antigravity", ignoreCase = true)
        val buckets = if (platform.equals("codex", ignoreCase = true)) {
            ContextBucketsSection(
                status = ObservationStatus.UNSUPPORTED,
                source = "fixture:codex.rollout",
                observedAt = obs,
                items = emptyList()
            )
        } else {
            ContextBucketsSection(
                status = ObservationStatus.AVAILABLE,
                source = if (isAntigravity) "fixture:antigravity.usage_monitor" else "fixture:agent.telemetry",
                observedAt = obs,
                alignedToTokens = 48_640L,
                windowTokens = 128_000L,
                compactionLimitTokens = 128_000L,
                items = listOf(
                    ContextBucketItem("tool_results", "工具结果", 22_400L, 46.1),
                    ContextBucketItem("assistant_messages", "助手历史", 12_100L, 24.9),
                    ContextBucketItem("tools_schema", "工具定义", 6_240L, 12.8),
                    ContextBucketItem("system_prompt", "系统提示词", 4_100L, 8.4),
                    ContextBucketItem("user_messages", "用户输入", 3_800L, 7.8)
                )
            )
        }
        val steps = TelemetryStepsPage(
            status = ObservationStatus.AVAILABLE,
            totalCount = 2,
            returnedCount = 2,
            hasMore = false,
            items = listOf(
                TelemetryStepItem(
                    stepId = "fix-step-2",
                    stepIndex = 12,
                    turnIndex = 4,
                    createdAt = obs,
                    agentId = "main",
                    agentLabel = "主代理",
                    agentKind = "main",
                    purpose = "chat",
                    modelId = currentModelId ?: "gemini-4-neon",
                    modelLabel = "Gemini 4 Neon (High)",
                    responseModel = "gemini-4-neon",
                    thinkingEffort = "high",
                    status = "done",
                    promptTokens = 48_640L,
                    freshInputTokens = 17_440L,
                    cachedInputTokens = 31_200L,
                    outputTokens = 640L,
                    thinkingTokens = 180L,
                    cacheHitPct = 64.1,
                    durationMs = 9_850L,
                    ttftMs = 4_210L,
                    tokPerSec = 65.0,
                    speedBasis = "request_total",
                    speedEligible = true,
                    costUsd = 0.048,
                    costBasis = "catalog_estimate"
                )
            )
        )
        return SessionTelemetrySnapshot(
            sessionId = sessionId,
            platform = platform,
            status = overview.status,
            source = overview.source,
            observedAt = obs,
            telemetryRevision = "fixture-${scenario.key}",
            agentScope = "all",
            inputBasis = if (isAntigravity) "excludes_cache_read" else "includes_cache_read",
            overview = overview,
            buckets = buckets,
            stepsPage = steps,
            rangeSummaries = TelemetryRangeSummaries(
                today = TelemetryRangeSummary(
                    callCount = 1,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                ),
                week = TelemetryRangeSummary(
                    callCount = 1,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                ),
                all = TelemetryRangeSummary(
                    callCount = 2,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                )
            ),
            isFixture = true
        )
    }
}
