package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.data.PocketNeutralProgressBar
import java.util.Locale
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Redesigned Session Overview tab:
 * - Self-explanatory Chinese labels & clear statistical dimensions (never cryptic 1-2 char codes)
 * - 4 cohesive, symmetrical cards:
 *   1. Context Window (single-line occupancy + remaining capacity + latest-turn breakdown)
 *   2. Token Consumption & Cache Efficiency (net fresh input vs cache reuse vs output vs thinking)
 *   3. Response Performance (session average vs latest turn side-by-side)
 *   4. Call & Model Distribution (human-readable main / compaction / subagent / retry + per-model stats)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionTelemetryKpiCard(
    ctx: WorkbenchModels.SessionContextSnapshot?,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    loading: Boolean,
    night: Boolean,
    palette: String
) {
    val visualPolicy = UiVisualPolicy.DEFAULT
    val theme = rememberUiSkinTokens(night, palette)
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val dividerCol = hubDividerColor(night, theme)
    val pillShape = theme.shapes.chip
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)

    if (activeCtx == null || activeCtx.status == WorkbenchModels.ObservationStatus.UNSUPPORTED) {
        HubGroupCard(night = night, theme = theme) {
            Text(
                text = when {
                    activeCtx == null && loading -> stringResource(R.string.telemetry_overview_loading)
                    activeCtx == null -> stringResource(R.string.telemetry_overview_empty)
                    else -> stringResource(R.string.telemetry_overview_unsupported)
                },
                fontSize = 12.5.sp,
                color = inkSub,
                modifier = Modifier.padding(16.dp)
            )
        }
        return
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        // ── Card 1: 上下文窗口占用与本轮构成 ──────────────────────────────────────────
        val occ = activeCtx.occupancyPercent()
        if (occ != null) {
            val occCol = if (visualPolicy.contextNeutralOnly) {
                inkMain
            } else {
                when {
                    occ >= CONTEXT_DANGER_THRESHOLD_PCT -> theme.colors.danger
                    occ >= CONTEXT_WARN_THRESHOLD_PCT -> theme.colors.warn
                    else -> accent
                }
            }
            val occNum = activeCtx.occupiedTokens ?: activeCtx.inputTokens
            val winNum = activeCtx.contextWindowTokens
            val remainNum = if (occNum != null && winNum != null && winNum >= occNum) winNum - occNum else null

            HubGroupCard(night = night, theme = theme) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Header row: clear label + remaining capacity on left, crisp % on right (never wraps!)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.telemetry_ctx_window_title),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain
                                )
                                if (activeCtx.indexing || telemetry?.indexing == true) {
                                    Box(
                                        modifier = Modifier
                                            .clip(pillShape)
                                            .background(accent.copy(alpha = 0.14f))
                                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.telemetry_ctx_indexing),
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                            if (occNum != null && winNum != null) {
                                val usedStr = WorkbenchModels.formatTokensCompact(occNum)
                                val winStr = WorkbenchModels.formatTokensCompact(winNum)
                                val remainPart = remainNum?.let {
                                    stringResource(R.string.telemetry_ctx_remaining_suffix, WorkbenchModels.formatTokensCompact(it))
                                }.orEmpty()
                                Text(
                                    text = "$usedStr / $winStr$remainPart",
                                    fontSize = 11.5.sp,
                                    color = inkSub,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "${occ.roundToInt()}%",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = occCol,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    // Visual progress bar via unified `:core:ui-components` PocketNeutralProgressBar
                    val fillRatio = (occ / 100.0).toFloat().coerceIn(0f, 1f)
                    val compactTick = if (winNum != null && winNum > 0L && activeCtx.compactionLimitTokens != null && activeCtx.compactionLimitTokens < winNum) {
                        (activeCtx.compactionLimitTokens.toFloat() / winNum.toFloat()).coerceIn(0.05f, 0.98f)
                    } else null
                    val ctxProgressCd = stringResource(R.string.telemetry_ctx_progress_cd)
                    PocketNeutralProgressBar(
                        fraction = fillRatio,
                        thresholdFraction = compactTick,
                        height = 8.5.dp,
                        description = ctxProgressCd,
                    )

                    // Latest-turn breakdown strip in canonical 4-token order
                    val inputLatest = activeCtx.inputTokens
                    val cachedLatest = activeCtx.cachedInputTokens
                    val freshLatest = activeCtx.freshInputTokens
                        ?: if (inputLatest != null && cachedLatest != null) (inputLatest - cachedLatest).coerceAtLeast(0L) else null
                    val outLatest = activeCtx.outputTokens
                    val compactLimit = activeCtx.compactionLimitTokens
                    val hasBreakdown = cachedLatest != null || freshLatest != null || inputLatest != null || outLatest != null || compactLimit != null
                    if (hasBreakdown) {
                        val cachedText = cachedLatest?.let { stringResource(R.string.telemetry_tok_cached_val, WorkbenchModels.formatTokensCompact(it)) }
                        val freshText = freshLatest?.let { stringResource(R.string.telemetry_tok_uncached_val, WorkbenchModels.formatTokensCompact(it)) }
                        val inputText = inputLatest?.let { stringResource(R.string.telemetry_tok_total_input_val, WorkbenchModels.formatTokensCompact(it)) }
                        val outText = outLatest?.let { stringResource(R.string.telemetry_output_val, WorkbenchModels.formatTokensCompact(it)) }
                        val parts = listOfNotNull(cachedText, freshText, inputText, outText)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (parts.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.telemetry_latest_turn_prefix, parts.joinToString(" · ")),
                                    fontSize = 11.sp,
                                    color = inkSub,
                                    style = TabularNumStyle,
                                    lineHeight = 15.sp
                                )
                            }
                            if (compactLimit != null && winNum != null && compactLimit < winNum) {
                                Text(
                                    text = stringResource(R.string.telemetry_compaction_threshold, WorkbenchModels.formatTokensCompact(compactLimit)),
                                    fontSize = 10.5.sp,
                                    color = inkSub,
                                    style = TabularNumStyle
                                )
                            }
                        }
                    }
                }
            }
        }

        SessionTelemetryTokenUsageCard(activeCtx, night, theme, pillShape, dividerCol)
        // A newer lightweight context update can omit the full overview's prices.
        (telemetry?.overview?.cost?.apiEstimate ?: activeCtx.cost?.apiEstimate)?.let { estimate ->
            HubGroupCard(night = night, theme = theme) {
                ApiEstimateBlock(estimate, theme.colors.inkPrimary, theme.colors.inkSecondary, session = true)
            }
        }

        // ── Card 3: 响应性能（会话均值 vs 最近一轮，双维度一眼对比） ──────────────────
        val perf = activeCtx.performance
        val latestSpeed = SessionTelemetryModels.displayRate(perf?.tokPerSec, perf?.totalTokPerSec, perf?.speedBasis)
        val avgSpeed = perf?.avgTokPerSec?.takeIf { perf.speedBasis != "generation" || latestSpeed == null }
        val mainSpeed = avgSpeed ?: latestSpeed?.value
        val avgTtft = perf?.avgTtftMs
        val latestTtft = perf?.ttfbMs ?: activeCtx.ttfbMs
        val mainTtft = avgTtft ?: latestTtft
        val latestTurnDurText = perf?.turnDurationMs?.let {
            stringResource(R.string.telemetry_perf_duration_val, SessionTelemetryModels.formatDurationMs(it))
        }
        val latestGenDurText = perf?.generationMs?.let {
            stringResource(R.string.telemetry_perf_gen_val, SessionTelemetryModels.formatDurationMs(it))
        }
        val latestTiming = listOfNotNull(latestTurnDurText, latestGenDurText)
        val hasPerfCard = mainSpeed != null || activeCtx.charsPerSec != null || mainTtft != null ||
            perf?.acceptLatencyMs != null || latestTiming.isNotEmpty()

        if (hasPerfCard) {
            HubGroupCard(night = night, theme = theme) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.telemetry_perf_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        val sampleHint = perf?.speedSamples?.takeIf { it > 0 }?.let {
                            stringResource(R.string.telemetry_perf_samples, it)
                        } ?: localizedSpeedBasisLabel(perf?.speedBasis)
                        if (sampleHint.isNotEmpty()) {
                            Text(
                                text = sampleHint,
                                fontSize = 10.5.sp,
                                color = inkSub,
                                style = TabularNumStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        // Left: Output Speed
                        if (mainSpeed != null) {
                            val sTier = SessionTelemetryModels.classifySpeedTier(mainSpeed)
                            val title = when {
                                avgSpeed == null && latestSpeed != null -> localizedDisplayRateLabel(
                                    latestSpeed,
                                    perf?.speedBasis,
                                    perf?.totalTokPerSec != null
                                )
                                avgSpeed == null -> ""
                                perf.speedBasis == "generation" -> stringResource(R.string.telemetry_perf_avg_gen_speed)
                                perf.speedBasis == "request_total" -> stringResource(R.string.telemetry_perf_avg_total_speed)
                                else -> stringResource(R.string.telemetry_perf_avg_speed)
                            }
                            val sub = when {
                                avgSpeed != null && latestSpeed != null -> {
                                    val speedFmt = SessionTelemetryModels.formatSpeedTps(latestSpeed.value)
                                    if (perf?.totalTokPerSec != null || perf?.speedBasis == "request_total") {
                                        stringResource(R.string.telemetry_perf_latest_total_speed, speedFmt)
                                    } else {
                                        stringResource(R.string.telemetry_perf_latest_speed, speedFmt)
                                    }
                                }
                                perf?.speedSamples != null && perf.speedSamples > 0 ->
                                    stringResource(R.string.telemetry_perf_sample_count, perf.speedSamples)
                                else -> stringResource(R.string.telemetry_perf_tps_hint)
                            }
                            TelemetryDetailTile(
                                title = title,
                                value = SessionTelemetryModels.formatSpeedTps(mainSpeed),
                                subtitle = sub,
                                dotColor = null,
                                valueColor = if (visualPolicy.monochromeTelemetryMetrics) inkMain else telemetryMetricInk(tierColor(sTier, accent, inkMain, inkSub, live = theme.colors.live, warn = theme.colors.warn, danger = theme.colors.danger, monochrome = false), theme.colors.cardBg.copy(alpha = 1f), inkMain),
                                night = night,
                                theme = theme,
                                modifier = Modifier.weight(1f)
                            )
                        } else if (activeCtx.charsPerSec != null) {
                            TelemetryDetailTile(
                                title = stringResource(R.string.telemetry_perf_stream_rate),
                                value = stringResource(R.string.telemetry_perf_chars_per_sec, String.format(Locale.US, "%.0f", activeCtx.charsPerSec)),
                                subtitle = stringResource(R.string.telemetry_perf_client_measured),
                                dotColor = null,
                                valueColor = if (visualPolicy.monochromeTelemetryMetrics) inkMain else accent,
                                night = night,
                                theme = theme,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Right: First-Token Latency (TTFT)
                        if (mainTtft != null) {
                            val tTier = SessionTelemetryModels.classifyTtftTier(mainTtft)
                            val title = stringResource(if (avgTtft != null) R.string.telemetry_perf_avg_ttft else R.string.telemetry_perf_ttft)
                            val sub = when {
                                avgTtft != null && latestTtft != null ->
                                    stringResource(R.string.telemetry_perf_latest_turn_val, SessionTelemetryModels.formatDurationMs(latestTtft))
                                perf?.acceptLatencyMs != null ->
                                    stringResource(R.string.telemetry_perf_server_accept, SessionTelemetryModels.formatDurationMs(perf.acceptLatencyMs))
                                else -> stringResource(R.string.telemetry_perf_ttft_hint)
                            }
                            TelemetryDetailTile(
                                title = title,
                                value = SessionTelemetryModels.formatDurationMs(mainTtft),
                                subtitle = sub,
                                dotColor = null,
                                valueColor = if (visualPolicy.monochromeTelemetryMetrics) inkMain else telemetryMetricInk(tierColor(tTier, accent, inkMain, inkSub, live = theme.colors.live, warn = theme.colors.warn, danger = theme.colors.danger, monochrome = false), theme.colors.cardBg.copy(alpha = 1f), inkMain),
                                night = night,
                                theme = theme,
                                modifier = Modifier.weight(1f)
                            )
                        } else if (perf?.acceptLatencyMs != null) {
                            TelemetryDetailTile(
                                title = stringResource(R.string.telemetry_perf_accept_title),
                                value = SessionTelemetryModels.formatDurationMs(perf.acceptLatencyMs),
                                subtitle = stringResource(R.string.telemetry_perf_accept_hint),
                                dotColor = null,
                                valueColor = inkMain,
                                night = night,
                                theme = theme,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (latestTiming.isNotEmpty()) {
                        Text(
                            stringResource(R.string.telemetry_latest_turn_dot, latestTiming.joinToString(" · ")),
                            fontSize = 11.sp,
                            color = inkSub,
                            style = TabularNumStyle
                        )
                    }
                }
            }
        }

        // ── Card 4: 模型调用与会话结构分布 ──────────────
        val calls = activeCtx.calls
        val models = telemetry?.models.orEmpty()
        val compactions = activeCtx.compactionCount
        val hasCallsCard = calls != null || (compactions != null && compactions > 0) || models.isNotEmpty()
        if (hasCallsCard) {
            HubGroupCard(night = night, theme = theme) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.telemetry_calls_dist_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        if (calls != null) {
                            Text(
                                text = stringResource(R.string.telemetry_calls_total_badge, calls.total),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = inkSub,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (calls != null) {
                            CallBreakdownChip(
                                label = stringResource(R.string.telemetry_calls_main),
                                value = stringResource(R.string.telemetry_count_times, calls.main),
                                tint = accent,
                                night = night,
                                theme = theme
                            )
                        }
                        if (compactions != null) {
                            val lastComp = activeCtx.lastCompactedAt?.takeIf { it.isNotBlank() }?.let { PocketModels.shortTime(it) }.orEmpty()
                            val valText = if (compactions > 0 && lastComp.isNotEmpty()) {
                                stringResource(R.string.telemetry_count_times_at, compactions, lastComp)
                            } else {
                                stringResource(R.string.telemetry_count_times, compactions)
                            }
                            CallBreakdownChip(
                                label = stringResource(R.string.telemetry_calls_compaction),
                                value = valText,
                                tint = if (compactions > 0) theme.colors.warn else inkSub,
                                night = night,
                                theme = theme
                            )
                        }
                        val subCount = calls?.subagent
                        if (subCount != null && subCount > 0) {
                            CallBreakdownChip(
                                label = stringResource(R.string.telemetry_calls_subagent),
                                value = stringResource(R.string.telemetry_count_times, subCount),
                                tint = Color(0xFFDF73B8),
                                night = night,
                                theme = theme
                            )
                        }
                        val failCount = calls?.failedOrRetried
                        if (failCount != null && failCount > 0) {
                            CallBreakdownChip(
                                label = stringResource(R.string.telemetry_calls_failed),
                                value = stringResource(R.string.telemetry_count_times, failCount),
                                tint = theme.colors.danger,
                                night = night,
                                theme = theme
                            )
                        }
                    }

                    // Per-model breakdown when telemetry provides model distribution
                    if (models.isNotEmpty()) {
                        HorizontalDivider(color = dividerCol, thickness = 0.6.dp)
                        val totalModelCalls = models.sumOf { it.callCount }.coerceAtLeast(1)
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            models.sortedByDescending { it.callCount }.take(4).forEach { m ->
                                val pct = ((m.callCount.toDouble() / totalModelCalls.toDouble()) * 100.0).roundToInt()
                                val cleanTitle = SessionTelemetryModels.formatModelDisplayName(m.modelLabel, m.modelId)
                                val reroutedResp = SessionTelemetryModels.resolveReroutedResponseLabel(
                                    displayName = cleanTitle,
                                    modelId = m.modelId,
                                    responseModel = m.responseModel
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                                        Text(
                                            text = cleanTitle.ifBlank { m.modelId },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = inkMain,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!reroutedResp.isNullOrBlank()) {
                                            Text(
                                                text = stringResource(R.string.telemetry_rerouted_space, reroutedResp),
                                                fontSize = 10.5.sp,
                                                color = inkSub,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val avgSpeedText = m.avgTokPerSec?.let {
                                            stringResource(R.string.telemetry_avg_speed_val, SessionTelemetryModels.formatSpeedTps(it))
                                        }
                                        val outTokText = if (m.outputTokens > 0L) {
                                            stringResource(R.string.telemetry_output_val, WorkbenchModels.formatTokensCompact(m.outputTokens))
                                        } else null
                                        val statsDetail = listOfNotNull(avgSpeedText, outTokText).joinToString(" · ")
                                        if (statsDetail.isNotEmpty()) {
                                            Text(
                                                text = statsDetail,
                                                fontSize = 10.5.sp,
                                                color = inkSub,
                                                style = TabularNumStyle,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.telemetry_count_times_pct, m.callCount, pct),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkMain,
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
}

@Composable
private fun CallBreakdownChip(
    label: String,
    value: String,
    @Suppress("UNUSED_PARAMETER") tint: Color,
    night: Boolean,
    theme: UiSkinTokens
) {
    val chipShape = theme.shapes.chip
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(chipShape)
            .background(theme.colors.insetBg)
            .border(0.7.dp, hubContainerBorderColor(night, theme), chipShape)
            .padding(horizontal = 9.5.dp, vertical = 5.dp)
    ) {
        Text(text = label, fontSize = 11.sp, color = theme.colors.inkSecondary, maxLines = 1, softWrap = false)
        Text(
            text = value,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = theme.colors.inkPrimary,
            style = TabularNumStyle,
            maxLines = 1,
            softWrap = false
        )
    }
}
