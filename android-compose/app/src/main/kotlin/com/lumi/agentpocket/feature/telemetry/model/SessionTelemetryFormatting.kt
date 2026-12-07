package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionTelemetryModels.DisplayRate
import com.lumi.agentpocket.SessionTelemetryModels.MetricTier
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryEnvironment
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepItem
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import java.util.Locale

internal object SessionTelemetryFormatting {

    fun environmentCompactChips(env: TelemetryEnvironment, english: Boolean): List<String> = buildList {
        env.workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (!env.branch.isNullOrBlank()) {
            add(if (env.worktree) "worktree · ${env.branch}" else env.branch)
        } else if (env.worktree) {
            add("worktree")
        }
        when (env.mode?.lowercase(Locale.ROOT)) {
            "plan" -> add(if (english) "Plan Mode" else "规划模式")
            "default" -> add(if (english) "Default Mode" else "默认模式")
            else -> env.mode?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        when (env.permission?.lowercase(Locale.ROOT)) {
            "readonly" -> add(if (english) "Read-only" else "只读")
            "workspace" -> add(if (english) "Workspace Write" else "工作区写入")
            "approval" -> add(if (english) "Approval Required" else "需确认")
            "full" -> add(if (english) "Full Access" else "完全权限")
            else -> env.permission?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        if (env.personaRevision != null) {
            add(if (english) "Persona v${env.personaRevision}" else "人格 v${env.personaRevision}")
        }
    }

    fun environmentCompactChips(env: TelemetryEnvironment, context: Context): List<String> = buildList {
        env.workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (!env.branch.isNullOrBlank()) {
            add(if (env.worktree) "worktree · ${env.branch}" else env.branch)
        } else if (env.worktree) {
            add("worktree")
        }
        when (env.mode?.lowercase(Locale.ROOT)) {
            "plan" -> add(context.getString(R.string.chat_telemetry_mode_plan))
            "default" -> add(context.getString(R.string.chat_telemetry_mode_default))
            else -> env.mode?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        when (env.permission?.lowercase(Locale.ROOT)) {
            "readonly" -> add(context.getString(R.string.chat_telemetry_perm_readonly))
            "workspace" -> add(context.getString(R.string.chat_telemetry_perm_workspace))
            "approval" -> add(context.getString(R.string.chat_telemetry_perm_approval))
            "full" -> add(context.getString(R.string.chat_telemetry_perm_full))
            else -> env.permission?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        if (env.personaRevision != null) {
            add(context.getString(R.string.chat_telemetry_persona_rev, env.personaRevision))
        }
    }

    fun stepSubagentBadge(step: TelemetryStepItem, english: Boolean): String? = if (step.isSubagent) {
        step.subagentRole?.let { if (english) "Subagent · $it" else "子代理 · $it" }
            ?: if (english) "Subagent" else "子代理"
    } else {
        null
    }

    fun stepSubagentBadge(step: TelemetryStepItem, context: Context): String? = if (step.isSubagent) {
        step.subagentRole?.let { context.getString(R.string.telemetry_step_subagent_role, it) }
            ?: context.getString(R.string.telemetry_origin_subagent)
    } else {
        null
    }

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

    fun displayRate(
        tokPerSec: Double?,
        totalTokPerSec: Double?,
        basis: String?,
        english: Boolean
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

    fun speedBasisLabel(basis: String?, english: Boolean): String =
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

    fun costBasisLabel(basis: String?, english: Boolean): String =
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

    fun speedReasonLabel(reason: String?, english: Boolean): String =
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

    fun canonicalThinkingEffort(effort: String?): String = when (effort?.trim()?.lowercase(Locale.ROOT)) {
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

    fun thinkingEffortLabel(effort: String?, english: Boolean): String =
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

    fun formatTabCountBadge(count: Int?): String = when {
        count == null || count <= 0 -> ""
        count > 999 -> "999+"
        else -> count.toString()
    }

    fun formatReroutedModelBadge(actualModelId: String?, english: Boolean): String {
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

    fun resolveContextReroutedBadge(ctx: SessionContextSnapshot?, english: Boolean): String {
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

    fun formatStepModelMeta(step: TelemetryStepItem, english: Boolean): String {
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

    fun stepPurposeBadgeLabel(purpose: String?, english: Boolean): String =
        when (purpose?.trim()?.lowercase(Locale.ROOT)) {
            "compaction" -> if (english) "Compact" else "压缩"
            "background" -> if (english) "Background" else "后台"
            else -> ""
        }

    fun stepPurposeBadgeLabel(context: Context, purpose: String?): String =
        when (purpose?.trim()?.lowercase(Locale.ROOT)) {
            "compaction" -> context.getString(R.string.telemetry_purpose_compaction)
            "background" -> context.getString(R.string.telemetry_purpose_background)
            else -> ""
        }

    fun stepStatusBadgeLabel(status: String?, english: Boolean): String =
        when (status?.trim()?.lowercase(Locale.ROOT)) {
            "error" -> if (english) "Failed" else "失败"
            "canceled" -> if (english) "Canceled" else "已取消"
            "interrupted" -> if (english) "Interrupted" else "已中断"
            "running" -> if (english) "Running" else "进行中"
            else -> ""
        }

    fun stepStatusBadgeLabel(context: Context, status: String?): String =
        when (status?.trim()?.lowercase(Locale.ROOT)) {
            "error" -> context.getString(R.string.telemetry_status_error)
            "canceled" -> context.getString(R.string.telemetry_status_canceled)
            "interrupted" -> context.getString(R.string.telemetry_status_interrupted)
            "running" -> context.getString(R.string.telemetry_status_running)
            else -> ""
        }
}
