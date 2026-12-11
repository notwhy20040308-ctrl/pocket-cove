package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val TabularNumStyle = TextStyle(fontFeatureSettings = "tnum")

internal fun tierColor(
    tier: SessionTelemetryModels.MetricTier,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    live: Color = Color(0xFF1E9B72),
    warn: Color = Color(0xFFD9822B),
    danger: Color = Color(0xFFD94A54),
    monochrome: Boolean = true,
): Color = if (monochrome) {
    when (tier) {
        SessionTelemetryModels.MetricTier.MUTED -> inkMain.copy(alpha = 0.88f).takeIf { it != Color.Transparent } ?: inkSub
        else -> inkMain
    }
} else {
    when (tier) {
        SessionTelemetryModels.MetricTier.GOOD -> live
        SessionTelemetryModels.MetricTier.INFO -> accent
        SessionTelemetryModels.MetricTier.WARN -> warn
        SessionTelemetryModels.MetricTier.DANGER -> danger
        SessionTelemetryModels.MetricTier.MUTED -> inkMain.copy(alpha = 0.88f).takeIf { it != Color.Transparent } ?: inkSub
    }
}

internal fun bucketColor(key: String, accent: Color): Color = when (key) {
    "tool_results", "codex_tool" -> Color(0xFF4F8FF7)
    "assistant_messages", "codex_assistant" -> Color(0xFF34B38A)
    "user_messages", "codex_user" -> Color(0xFF9B6EF3)
    "tools_schema", "codex_schema" -> Color(0xFFE69F38)
    "system_prompt", "codex_base" -> Color(0xFF56B6C2)
    "rules", "codex_project" -> Color(0xFFE06C75)
    "skills", "codex_skills" -> Color(0xFF7EC699)
    "subagent", "codex_subagent" -> Color(0xFFDF73B8)
    "memory_summary", "codex_summary" -> Color(0xFFB58900)
    "shared_overhead", "codex_unknown" -> Color(0xFF7B8794)
    "codex_developer" -> Color(0xFF3B82C4)
    "codex_environment" -> Color(0xFFD9826C)
    else -> accent
}

internal fun fullBucketLabel(key: String, fallback: String): String {
    val cleanedFallback = fallback
        .trim()
        .removeSuffix("（推算）")
        .removeSuffix("(推算)")
        .trim()
    return when (key) {
        "system_prompt" -> "系统提示词"
        "rules" -> "运行规则"
        "skills" -> "技能说明"
        "tools_schema" -> "工具定义"
        "user_messages" -> "用户消息"
        "assistant_messages" -> "模型回复"
        "tool_results" -> "工具返回结果"
        "subagent" -> "子代理上下文"
        "memory_summary" -> "压缩摘要"
        "shared_overhead" -> "协议与共享开销"
        "codex_tool" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "工具返回"
        "codex_assistant" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "模型回复与工具调用"
        "codex_user" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "用户输入"
        "codex_schema" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "工具定义与入口"
        "codex_base" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "基础指令"
        "codex_developer" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "开发者指令"
        "codex_project" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "项目规则（AGENTS.md）"
        "codex_skills" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "技能目录与说明"
        "codex_environment" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "运行环境与权限"
        "codex_subagent" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "代理协作"
        "codex_summary" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "压缩摘要"
        "codex_unknown" -> cleanedFallback.takeIf { it.isNotBlank() && it != key } ?: "未归因上下文"
        else -> cleanedFallback.ifBlank { fallback }
    }
}

@Composable
internal fun localizedBucketLabel(key: String, fallback: String): String {
    val cleanedFallback = fallback
        .trim()
        .removeSuffix("（推算）")
        .removeSuffix("(推算)")
        .trim()
    val resId = when (key) {
        "system_prompt" -> R.string.chat_ctx_bucket_system_prompt
        "rules" -> R.string.chat_ctx_bucket_rules
        "skills" -> R.string.chat_ctx_bucket_skills
        "tools_schema" -> R.string.chat_ctx_bucket_tools_schema
        "user_messages" -> R.string.chat_ctx_bucket_user_messages
        "assistant_messages" -> R.string.chat_ctx_bucket_assistant_messages
        "tool_results" -> R.string.chat_ctx_bucket_tool_results
        "subagent" -> R.string.chat_ctx_bucket_subagent
        "memory_summary" -> R.string.chat_ctx_bucket_memory_summary
        "shared_overhead" -> R.string.chat_ctx_bucket_shared_overhead
        "codex_tool" -> R.string.chat_ctx_bucket_codex_tool
        "codex_assistant" -> R.string.chat_ctx_bucket_codex_assistant
        "codex_user" -> R.string.chat_ctx_bucket_codex_user
        "codex_schema" -> R.string.chat_ctx_bucket_codex_schema
        "codex_base" -> R.string.chat_ctx_bucket_codex_base
        "codex_developer" -> R.string.chat_ctx_bucket_codex_developer
        "codex_project" -> R.string.chat_ctx_bucket_codex_project
        "codex_skills" -> R.string.chat_ctx_bucket_codex_skills
        "codex_environment" -> R.string.chat_ctx_bucket_codex_environment
        "codex_subagent" -> R.string.chat_ctx_bucket_codex_subagent
        "codex_summary" -> R.string.chat_ctx_bucket_codex_summary
        "codex_unknown" -> R.string.chat_ctx_bucket_codex_unknown
        else -> null
    }
    return if (resId != null) stringResource(resId) else cleanedFallback.ifBlank { fallback }
}

@Composable
internal fun localizedDisplayRateLabel(rate: SessionTelemetryModels.DisplayRate, basis: String?, hasTotal: Boolean): String = when {
    hasTotal || basis == "request_total" -> stringResource(R.string.telemetry_rate_total)
    basis == "generation" -> stringResource(R.string.telemetry_rate_gen)
    else -> stringResource(R.string.telemetry_rate_generic)
}

@Composable
internal fun localizedSpeedBasisLabel(basis: String?): String = when (basis?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "generation" -> stringResource(R.string.telemetry_basis_generation)
    "request_total" -> stringResource(R.string.telemetry_basis_request_total)
    "turn_single_call" -> stringResource(R.string.telemetry_basis_turn_single)
    else -> ""
}

@Composable
internal fun localizedCostBasisLabel(basis: String?): String = when (basis?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "provider" -> stringResource(R.string.telemetry_cost_provider)
    "catalog_estimate" -> stringResource(R.string.telemetry_cost_catalog)
    else -> ""
}

@Composable
internal fun localizedSpeedReasonLabel(reason: String?): String = when (reason?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "short_timing" -> stringResource(R.string.telemetry_reason_short_timing)
    "short_sample" -> stringResource(R.string.telemetry_reason_short_sample)
    "compaction" -> stringResource(R.string.telemetry_reason_compaction)
    "canceled" -> stringResource(R.string.telemetry_reason_canceled)
    "error" -> stringResource(R.string.telemetry_reason_error)
    "interrupted" -> stringResource(R.string.telemetry_reason_interrupted)
    "multi_call_or_tool_turn" -> stringResource(R.string.telemetry_reason_multi_call)
    "inconsistent_timing" -> stringResource(R.string.telemetry_reason_inconsistent)
    "missing_ttft" -> stringResource(R.string.telemetry_reason_missing_ttft)
    "incomplete_or_invalid_timing" -> stringResource(R.string.telemetry_reason_invalid_timing)
    "invalid_output_tokens" -> stringResource(R.string.telemetry_reason_invalid_output)
    else -> ""
}

@Composable
internal fun localizedThinkingEffortLabel(effort: String?): String = when (SessionTelemetryModels.canonicalThinkingEffort(effort)) {
    "off" -> stringResource(R.string.telemetry_effort_off)
    "minimal" -> stringResource(R.string.telemetry_effort_minimal)
    "low" -> stringResource(R.string.telemetry_effort_low)
    "medium" -> stringResource(R.string.telemetry_effort_medium)
    "high" -> stringResource(R.string.telemetry_effort_high)
    "xhigh" -> stringResource(R.string.telemetry_effort_xhigh)
    "max" -> stringResource(R.string.telemetry_effort_max)
    "ultra" -> stringResource(R.string.telemetry_effort_ultra)
    "auto" -> stringResource(R.string.telemetry_effort_auto)
    else -> effort?.trim().orEmpty()
}

@Composable
internal fun localizedModelBadgeText(rawBadge: String): String {
    val clean = rawBadge.trim()
    val sepIdx = clean.lastIndexOf(" · ")
    if (sepIdx <= 0) return clean
    val head = clean.substring(0, sepIdx)
    val tail = clean.substring(sepIdx + 3).trim()
    val localizedTail = localizedThinkingEffortLabel(tail)
    return if (localizedTail.isNotBlank() && localizedTail != tail) "$head · $localizedTail" else clean
}

@Composable
internal fun localizedContextReroutedBadge(ctx: WorkbenchModels.SessionContextSnapshot?): String {
    if (ctx == null || !ctx.isModelRerouted()) return ""
    val displayModel = SessionTelemetryModels.formatModelDisplayName(ctx.modelLabel, ctx.requestedModelId)
    val rerouted = SessionTelemetryModels.resolveReroutedResponseLabel(
        displayName = displayModel,
        modelId = ctx.requestedModelId,
        responseModel = ctx.actualModelId
    ) ?: return ""
    return stringResource(R.string.telemetry_rerouted_dot, rerouted)
}

@Composable
internal fun localizedStepModelMeta(step: SessionTelemetryModels.TelemetryStepItem): String {
    val cleanModel = SessionTelemetryModels.formatModelDisplayName(step.modelLabel, step.modelId)
    val rerouted = SessionTelemetryModels.resolveReroutedResponseLabel(cleanModel, step.modelId, step.responseModel)
    val effort = localizedThinkingEffortLabel(step.thinkingEffort)
    val modelAlreadyHasEffort = effort.isNotEmpty() && cleanModel.endsWith("· $effort")
    val primary = buildString {
        if (cleanModel.isNotBlank()) {
            append(cleanModel)
            if (effort.isNotBlank() && !modelAlreadyHasEffort) {
                append(" · ").append(effort)
            }
        } else if (effort.isNotBlank()) {
            append(stringResource(R.string.telemetry_thinking_prefix, effort))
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

@Composable
internal fun localizedStepPurposeBadgeLabel(purpose: String?): String = when (purpose?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "compaction" -> stringResource(R.string.telemetry_purpose_compaction)
    "background" -> stringResource(R.string.telemetry_purpose_background)
    else -> ""
}

@Composable
internal fun localizedStepStatusBadgeLabel(status: String?): String = when (status?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "error" -> stringResource(R.string.telemetry_status_error)
    "canceled" -> stringResource(R.string.telemetry_status_canceled)
    "interrupted" -> stringResource(R.string.telemetry_status_interrupted)
    "running" -> stringResource(R.string.telemetry_status_running)
    else -> ""
}

@Composable
internal fun localizedTelemetryAlertLabel(alert: SessionTelemetryModels.TelemetryAlert): String = when (alert.code) {
    "cache_drop" -> stringResource(R.string.telemetry_alert_cache_drop)
    "near_compaction" -> stringResource(R.string.telemetry_alert_near_compaction)
    "model_rerouted" -> stringResource(R.string.telemetry_alert_model_rerouted)
    "turn_aborted" -> stringResource(R.string.telemetry_alert_turn_aborted)
    else -> alert.label
}

@Composable
internal fun localizedSubagentStepBadge(step: SessionTelemetryModels.TelemetryStepItem): String? {
    if (!step.isSubagent) return null
    val role = step.subagentRole?.takeIf { it.isNotBlank() }
    return if (role != null) {
        stringResource(R.string.telemetry_step_subagent_role, role)
    } else {
        stringResource(R.string.telemetry_origin_subagent)
    }
}

@Composable
internal fun TelemetryCallRange.localizedLabel(): String = when (this) {
    TelemetryCallRange.TODAY -> stringResource(R.string.telemetry_range_today)
    TelemetryCallRange.WEEK -> stringResource(R.string.telemetry_range_week)
    TelemetryCallRange.ALL -> stringResource(R.string.telemetry_range_all)
}

@Composable
internal fun CallDay.localizedLabel(today: java.time.LocalDate): String = when (date) {
    null -> stringResource(R.string.telemetry_day_unknown)
    today -> stringResource(R.string.telemetry_range_today)
    today.minusDays(1) -> stringResource(R.string.telemetry_day_yesterday)
    else -> label(today)
}

@Composable
internal fun TelemetryTokenKind.localizedLabel(): String = when (this) {
    TelemetryTokenKind.CACHED_INPUT -> stringResource(R.string.telemetry_tok_cached)
    TelemetryTokenKind.UNCACHED_INPUT -> stringResource(R.string.telemetry_tok_uncached)
    TelemetryTokenKind.TOTAL_INPUT -> stringResource(R.string.telemetry_tok_total_input)
    TelemetryTokenKind.OUTPUT -> stringResource(R.string.telemetry_tok_output)
}

@Composable
internal fun CallOrigin.localizedLabel(): String = when (this) {
    CallOrigin.ALL -> stringResource(R.string.telemetry_range_all)
    CallOrigin.MAIN -> stringResource(R.string.telemetry_origin_main)
    CallOrigin.SUBAGENT -> stringResource(R.string.telemetry_origin_subagent)
}

@Composable
internal fun CallSourceChoice.localizedLabel(): String =
    if (agentId == null) origin.localizedLabel() else label

@Composable
internal fun localizedRangeSummaryLine(summary: ResolvedRangeSummary): String {
    val countFormatted = String.format(java.util.Locale.US, "%,d", summary.count)
    val prefix = stringResource(if (summary.isPartial) R.string.telemetry_range_prefix_loaded else R.string.telemetry_range_prefix_total)
    val hit = summary.averageHitPct?.let { "${kotlin.math.round(it).toInt()}%" } ?: "—"
    val duration = SessionTelemetryModels.formatSummaryDuration(summary.durationMs).ifBlank { "—" }
    return stringResource(R.string.telemetry_range_summary_cd, prefix, countFormatted, hit, duration)
}

@Composable
internal fun TelemetryDetailTile(
    title: String,
    value: String,
    subtitle: String,
    dotColor: Color?,
    valueColor: Color,
    night: Boolean,
    theme: UiSkinTokens,
    modifier: Modifier = Modifier
) {
    val tileShape = theme.shapes.input
    Surface(
        shape = tileShape,
        color = theme.colors.insetBg,
        modifier = modifier.border(0.7.dp, hubContainerBorderColor(night, theme), tileShape)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (dotColor != null) {
                    Box(modifier = Modifier.size(6.5.dp).clip(CircleShape).background(dotColor))
                }
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = theme.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = value,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 10.sp,
                    color = theme.colors.inkSecondary.copy(alpha = 0.86f),
                    style = TabularNumStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun TelemetryObservationBadge(
    status: WorkbenchModels.ObservationStatus,
    observedAt: String,
    night: Boolean,
    theme: UiSkinTokens = rememberUiSkinTokens(night, LocalThemePalette.current)
) {
    val textCol = when (status) {
        WorkbenchModels.ObservationStatus.UNAVAILABLE -> theme.colors.inkPrimary
        else -> theme.colors.inkSecondary
    }
    val label = when (status) {
        WorkbenchModels.ObservationStatus.AVAILABLE -> stringResource(R.string.telemetry_obs_live)
        WorkbenchModels.ObservationStatus.STALE -> {
            val t = PocketModels.shortTime(observedAt)
            if (t.isNotEmpty()) stringResource(R.string.telemetry_obs_stale_at, t)
            else stringResource(R.string.telemetry_obs_stale)
        }
        WorkbenchModels.ObservationStatus.UNAVAILABLE -> stringResource(R.string.telemetry_obs_unavailable)
        WorkbenchModels.ObservationStatus.UNSUPPORTED -> stringResource(R.string.telemetry_obs_unsupported)
    }
    val badgeShape = theme.shapes.badge
    Box(
        modifier = Modifier
            .clip(badgeShape)
            .background(theme.colors.insetBg)
            .border(0.7.dp, hubContainerBorderColor(night, theme), badgeShape)
            .padding(horizontal = 7.5.dp, vertical = 2.5.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = textCol,
            style = TabularNumStyle,
            maxLines = 1,
            softWrap = false
        )
    }
}

internal data class TelemetrySegmentColors(
    val trackBg: Color,
    val trackBorder: Color,
    val pillBg: Color,
    val pillHighlightTop: Color,
    val pillHighlightBottom: Color,
    val selectedInk: Color,
    val unselectedInk: Color,
    val selectedBadgeBg: Color,
    val selectedBadgeInk: Color,
    val unselectedBadgeBg: Color,
    val unselectedBadgeInk: Color
)

/**
 * Resolves optical segmented-tab colors for Liquid Glass and Paper Journal across day & night:
 * - Dark Liquid Glass uses a luminous obsidian-tinted frosted indicator (zero harsh solid white blocks)
 *   with a delicate top-light rim and AAA-contrast frost-white active text.
 * - Day Liquid Glass uses a clean elevated crystal pill with soft theme breath.
 * - Paper Journal uses pure flat stationery stocks with zero GlassProbe hits.
 */
internal fun resolveTelemetrySegmentColors(
    tokens: UiSkinTokens,
    accent: Color = tokens.colors.accent,
    inkMain: Color = tokens.colors.inkPrimary,
    inkSub: Color = tokens.colors.inkSecondary
): TelemetrySegmentColors {
    val night = tokens.night
    val floating = tokens.capabilities.floatingChrome
    return when {
        !floating && night -> TelemetrySegmentColors(
            trackBg = tokens.colors.insetBg,
            trackBorder = tokens.colors.divider,
            pillBg = accent.copy(alpha = 0.18f).compositeOver(tokens.colors.badgeBacking),
            pillHighlightTop = accent.copy(alpha = 0.48f),
            pillHighlightBottom = accent.copy(alpha = 0.26f),
            selectedInk = inkMain,
            unselectedInk = inkSub,
            selectedBadgeBg = accent.copy(alpha = 0.22f),
            selectedBadgeInk = inkMain,
            unselectedBadgeBg = tokens.colors.divider,
            unselectedBadgeInk = inkSub
        )
        !floating -> TelemetrySegmentColors(
            trackBg = tokens.colors.insetBg,
            trackBorder = tokens.colors.divider,
            pillBg = accent.copy(alpha = 0.06f).compositeOver(tokens.colors.cardBg),
            pillHighlightTop = accent.copy(alpha = 0.36f),
            pillHighlightBottom = accent.copy(alpha = 0.22f),
            selectedInk = inkMain,
            unselectedInk = inkSub,
            selectedBadgeBg = accent.copy(alpha = 0.14f),
            selectedBadgeInk = inkMain,
            unselectedBadgeBg = tokens.colors.divider.copy(alpha = 0.65f),
            unselectedBadgeInk = inkSub
        )
        night -> TelemetrySegmentColors(
            trackBg = tokens.colors.insetBg.copy(alpha = 0.78f),
            trackBorder = tokens.colors.divider,
            pillBg = accent.copy(alpha = 0.24f).compositeOver(tokens.colors.cardBg).copy(alpha = 0.94f),
            pillHighlightTop = accent.copy(alpha = 0.46f),
            pillHighlightBottom = accent.copy(alpha = 0.18f),
            selectedInk = inkMain,
            unselectedInk = inkMain.copy(alpha = 0.68f),
            selectedBadgeBg = accent.copy(alpha = 0.20f),
            selectedBadgeInk = inkMain,
            unselectedBadgeBg = accent.copy(alpha = 0.14f),
            unselectedBadgeInk = inkSub
        )
        else -> TelemetrySegmentColors(
            trackBg = inkMain.copy(alpha = 0.055f),
            trackBorder = inkMain.copy(alpha = 0.11f),
            pillBg = accent.copy(alpha = 0.09f).compositeOver(
                androidx.compose.ui.graphics.lerp(tokens.colors.cardBg, Color.White, 0.55f)
            ).copy(alpha = 0.96f),
            pillHighlightTop = Color.White.copy(alpha = 0.92f),
            pillHighlightBottom = accent.copy(alpha = 0.26f),
            selectedInk = inkMain,
            unselectedInk = inkSub,
            selectedBadgeBg = accent.copy(alpha = 0.14f),
            selectedBadgeInk = inkMain,
            unselectedBadgeBg = accent.copy(alpha = 0.10f),
            unselectedBadgeInk = inkSub
        )
    }
}

internal fun resolveTelemetrySegmentColors(
    night: Boolean,
    paper: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color
): TelemetrySegmentColors = resolveTelemetrySegmentColors(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night),
    accent = accent,
    inkMain = inkMain,
    inkSub = inkSub
)

internal data class TelemetrySegmentOption(
    val key: String,
    val label: String,
    val badge: String = "",
    val weight: Float? = null
)

private data class SegmentBounds(
    val left: Float,
    val width: Float,
    val height: Float
)

/**
 * Reusable physics-spring sliding segmented control shared by the primary telemetry tabs
 * (`概览 / 上下文 / 调用明细`) and range tabs (`今日 / 本周 / 全部`).
 * - Measures real child offsets & widths and drives a zero-recomposition sliding indicator with
 *   `spring(dampingRatio = 0.86f, stiffness = 560f)`, supporting rapid mid-flight redirection.
 * - Uses flat stationery shapes & fills in Paper Journal mode (0 GlassProbe hits).
 */
@Composable
internal fun TelemetrySlidingSegmentedControl(
    options: List<TelemetrySegmentOption>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    night: Boolean,
    theme: UiSkinTokens,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = false,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 6.dp,
    cyclicMotion: CyclicTabsMotion? = null
) {
    if (options.isEmpty()) return
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val skinTokens = theme
    val trackShape = skinTokens.shapes.chip
    val pillShape = skinTokens.shapes.chip
    val badgeShape = skinTokens.shapes.badge
    val colors = remember(skinTokens, theme.colors.accent, theme.colors.inkPrimary, theme.colors.inkSecondary) {
        resolveTelemetrySegmentColors(
            tokens = skinTokens,
            accent = theme.colors.accent,
            inkMain = theme.colors.inkPrimary,
            inkSub = theme.colors.inkSecondary
        )
    }

    val structureKey = remember(options) { options.map { it.key } }
    val boundsMap = remember(structureKey) { mutableStateMapOf<Int, SegmentBounds>() }
    val offsetAnim = remember(structureKey) { Animatable(0f) }
    val widthAnim = remember(structureKey) { Animatable(0f) }
    var heightPx by remember(structureKey) { mutableFloatStateOf(0f) }
    var initialized by remember(structureKey) { mutableStateOf(false) }
    var lastIndex by remember(structureKey) { mutableIntStateOf(safeIndex) }

    val reduceMotion = LocalReduceMotion.current
    val targetBounds = boundsMap[safeIndex]
    LaunchedEffect(safeIndex, targetBounds, reduceMotion) {
        if (cyclicMotion != null) return@LaunchedEffect
        val target = targetBounds ?: return@LaunchedEffect
        heightPx = target.height
        if (!initialized || reduceMotion) {
            offsetAnim.snapTo(target.left)
            widthAnim.snapTo(target.width)
            initialized = true
            lastIndex = safeIndex
        } else if (safeIndex != lastIndex || offsetAnim.isRunning || widthAnim.isRunning) {
            lastIndex = safeIndex
            val spec = spring<Float>(dampingRatio = 0.86f, stiffness = 560f)
            coroutineScope {
                launch { offsetAnim.animateTo(target.left, spec) }
                launch { widthAnim.animateTo(target.width, spec) }
            }
        } else {
            offsetAnim.snapTo(target.left)
            widthAnim.snapTo(target.width)
        }
    }

    val pillBorderBrush = remember(colors.pillHighlightTop, colors.pillHighlightBottom) {
        Brush.verticalGradient(listOf(colors.pillHighlightTop, colors.pillHighlightBottom))
    }

    val cyclicBounds = if (cyclicMotion != null) boundsMap.mapValues { (_, bounds) ->
        bounds.left to bounds.width
    } else emptyMap()
    Box(
        modifier = modifier
            .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(trackShape)
            .background(colors.trackBg)
            .border(0.75.dp, colors.trackBorder, trackShape)
            .padding(3.dp)
    ) {
        if (cyclicMotion != null) {
            CyclicTabIndicator(
                motion = cyclicMotion,
                bounds = cyclicBounds,
                height = targetBounds?.height ?: 0f,
                modifier = Modifier.clip(pillShape)
                    .background(colors.pillBg)
                    .border(0.75.dp, pillBorderBrush, pillShape)
            )
        } else if (initialized && heightPx > 0f) {
            Box(
                modifier = Modifier
                    .layout { measurable, _ ->
                        val w = widthAnim.value.roundToInt().coerceAtLeast(0)
                        val h = heightPx.roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(w, h) {
                            placeable.placeRelative(offsetAnim.value.roundToInt(), 0)
                        }
                    }
                    .clip(pillShape)
                    .background(colors.pillBg)
                    .border(0.75.dp, pillBorderBrush, pillShape)
            )
        }

        Row(
            modifier = Modifier
                .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(if (fillMaxWidth) 3.dp else 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEachIndexed { idx, option ->
                val active = idx == safeIndex
                val colorDuration = if (reduceMotion) 0 else 180
                val textColor by animateColorAsState(
                    targetValue = if (active) colors.selectedInk else colors.unselectedInk,
                    animationSpec = tween(colorDuration),
                    label = "telemetry_seg_text_${option.key}"
                )
                val badgeBg by animateColorAsState(
                    targetValue = if (active) colors.selectedBadgeBg else colors.unselectedBadgeBg,
                    animationSpec = tween(colorDuration),
                    label = "telemetry_seg_badge_bg_${option.key}"
                )
                val badgeInk by animateColorAsState(
                    targetValue = if (active) colors.selectedBadgeInk else colors.unselectedBadgeInk,
                    animationSpec = tween(colorDuration),
                    label = "telemetry_seg_badge_ink_${option.key}"
                )
                val interactionSource = remember(option.key) { MutableInteractionSource() }
                val weightModifier = when {
                    fillMaxWidth && option.weight != null -> Modifier.weight(option.weight)
                    fillMaxWidth -> Modifier.weight(1f)
                    else -> Modifier
                }
                val ready = if (cyclicMotion == null) initialized else targetBounds != null
                val preMeasureBg = if (!ready && active) {
                    Modifier
                        .background(colors.pillBg)
                        .border(0.75.dp, pillBorderBrush, pillShape)
                } else {
                    Modifier
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = weightModifier
                        .onPlaced { coords ->
                            val next = SegmentBounds(
                                left = coords.positionInParent().x,
                                width = coords.size.width.toFloat(),
                                height = coords.size.height.toFloat()
                            )
                            if (boundsMap[idx] != next) {
                                boundsMap[idx] = next
                            }
                        }
                        .clip(pillShape)
                        .then(preMeasureBg)
                        .selectable(
                            selected = active,
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab
                        ) { onSelect(idx) }
                        .padding(horizontal = horizontalPadding, vertical = verticalPadding)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = option.label,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (option.badge.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .background(badgeBg)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = option.badge,
                                    fontSize = 9.5.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeInk,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
