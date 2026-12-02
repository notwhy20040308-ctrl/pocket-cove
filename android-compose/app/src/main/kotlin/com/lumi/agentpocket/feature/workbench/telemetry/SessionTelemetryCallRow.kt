package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompactExpandableStepRow(
    step: SessionTelemetryModels.TelemetryStepItem,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    var expanded by rememberSaveable(step.stepId) { mutableStateOf(false) }
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val dividerCol = hubDividerColor(night, theme)
    fun metricInk(tint: Color) = telemetryMetricInk(tint, theme.cardBg.copy(alpha = 1f), inkMain)
    val fallbackTotalTps = step.totalTokPerSec ?: step.durationMs?.takeIf { it >= 500L && step.outputTokens >= 50L }?.let { ms ->
        (step.outputTokens * 1000.0) / ms.toDouble()
    }
    val speed = SessionTelemetryModels.displayRate(step.tokPerSec, fallbackTotalTps, step.speedBasis)
    val speedTier = SessionTelemetryModels.classifySpeedTier(speed?.value)
    val durationDisplay = resolveCallRowDurationDisplay(step.durationMs, step.turnDurationMs)
    val cacheTier = SessionTelemetryModels.classifyCacheTier(step.cacheHitPct)
    val isCompaction = step.purpose == "compaction"
    val indexTint = metricInk(if (isCompaction) DreamColors.Warn else accent)
    val purposeTag = localizedStepPurposeBadgeLabel(step.purpose)
    val statusTag = localizedStepStatusBadgeLabel(step.status)
    val badgeShape = if (theme.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    val detailShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val expandedTint = if (expanded) accent.copy(alpha = if (night) 0.055f else 0.032f) else Color.Transparent

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(expandedTint)
            .clickable { expanded = !expanded }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // ── Row 1: Identity & light status badges (left) + Single-line tabular timestamp & chevron (right)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(indexTint.copy(alpha = if (night) 0.18f else 0.11f))
                        .padding(horizontal = 6.5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "#${step.stepIndex}",
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = indexTint,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                localizedSubagentStepBadge(step)?.let { label ->
                    StepMicroTag(label, metricInk(accent), night, badgeShape)
                }
                if (purposeTag.isNotEmpty()) {
                    val pTint = if (isCompaction) DreamColors.Warn else inkSub
                    StepMicroTag(label = purposeTag, tint = metricInk(pTint), night = night, shape = badgeShape)
                }
                if (statusTag.isNotEmpty()) {
                    val sTint = when (step.status.lowercase(Locale.ROOT)) {
                        "error" -> DreamColors.Danger
                        "running" -> accent
                        else -> DreamColors.Warn
                    }
                    StepMicroTag(label = statusTag, tint = metricInk(sTint), night = night, shape = badgeShape)
                }
                step.anomaly?.let { an ->
                    val aTint = if (an.severity == "danger") DreamColors.Danger else DreamColors.Warn
                    val aText = if (an.count > 1) {
                        stringResource(R.string.telemetry_step_anomaly_count, an.count)
                    } else {
                        stringResource(R.string.telemetry_step_anomaly)
                    }
                    StepMicroTag(label = aText, tint = metricInk(aTint), night = night, shape = badgeShape, showDot = true)
                }
                if (!step.isSubagent && step.agentKind != "main" && step.agentLabel.isNotBlank()) {
                    Text(
                        text = step.agentLabel.trim(),
                        fontSize = 10.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val ts = PocketModels.shortTime(step.createdAt)
                if (ts.isNotEmpty()) {
                    Text(
                        text = ts,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = inkSub,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                HubDisclosureArrow(
                    expanded = expanded,
                    color = inkSub,
                    size = 14.dp
                )
            }
        }

        // ── Row 2: Clean 3-column metrics grid (weak label + strong tabular value for crisp vertical scanning)
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            // Col 1: Speed (tok/s) or fallback Output tokens
            Column(
                modifier = Modifier.weight(1.22f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (speed != null) {
                        localizedDisplayRateLabel(speed, step.speedBasis, fallbackTotalTps != null)
                    } else {
                        stringResource(R.string.telemetry_tok_output)
                    },
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = inkSub,
                    maxLines = 1,
                    softWrap = false
                )
                if (speed != null) {
                    val sCol = metricInk(tierColor(speedTier, accent, inkMain, inkSub))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = String.format(Locale.US, "%.1f", speed.value),
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = sCol,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline()
                        )
                        Text(
                            text = " tok/s",
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = sCol,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline()
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = WorkbenchModels.formatTokensCompact(step.outputTokens),
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline()
                        )
                        Text(
                            text = " tok",
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline()
                        )
                    }
                }
            }

            // Col 2: Cache Hit %
            Column(
                modifier = Modifier.weight(0.95f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.telemetry_calls_cache_hit_label),
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = inkSub,
                    maxLines = 1,
                    softWrap = false
                )
                val hitText = step.cacheHitPct?.let { "${it.roundToInt()}%" } ?: "—"
                val hitColor = if (step.cacheHitPct != null) {
                    metricInk(tierColor(cacheTier, accent, inkMain, inkSub))
                } else {
                    inkSub
                }
                Text(
                    text = hitText,
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = hitColor,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
            }

            // Col 3: Duration (right-aligned for clean trailing edge)
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier.weight(0.83f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.telemetry_step_duration),
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = inkSub,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = durationDisplay.collapsedValue,
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (durationDisplay.hasCollapsedDuration) inkMain else inkSub,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // ── Expanded structured details drawer (smooth animation, airy inset padding, zero raw slugs)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(120))
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .clip(detailShape)
                    .background(theme.insetBg)
                    .border(0.6.dp, dividerCol, detailShape)
                    .padding(horizontal = 11.dp, vertical = 9.dp)
            ) {
                val modelMeta = localizedStepModelMeta(step)
                if (modelMeta.isNotBlank()) {
                    Text(
                        text = modelMeta,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                step.subagentRole?.takeIf { step.isSubagent }?.let { role ->
                    Text(stringResource(R.string.telemetry_step_subagent_role, role), fontSize = 11.sp, lineHeight = 15.sp, color = inkMain)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val stepUncached = step.freshInputTokens
                        ?: step.cachedInputTokens?.let { (step.promptTokens - it).coerceAtLeast(0L) }
                    step.cachedInputTokens?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_tok_cached), WorkbenchModels.formatTokensCompact(it), inkSub, metricInk(DreamColors.Live))
                    }
                    stepUncached?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_tok_uncached), WorkbenchModels.formatTokensCompact(it), inkSub, metricInk(DreamColors.Warn))
                    }
                    StepDetailDatum(stringResource(R.string.telemetry_tok_total_input), WorkbenchModels.formatTokensCompact(step.promptTokens), inkSub, inkMain)
                    StepDetailDatum(stringResource(R.string.telemetry_tok_output), WorkbenchModels.formatTokensCompact(step.outputTokens), inkSub, inkMain)
                    step.thinkingTokens?.takeIf { it > 0L }?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_step_thinking), WorkbenchModels.formatTokensCompact(it), inkSub, inkMain)
                    }
                    step.ttftMs?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_perf_ttft), SessionTelemetryModels.formatDurationMs(it), inkSub, inkMain)
                    }
                    step.generationMs?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_step_gen_duration), SessionTelemetryModels.formatDurationMs(it), inkSub, inkMain)
                    }
                    step.turnTtftMs?.takeIf { it != step.ttftMs }?.let {
                        StepDetailDatum(stringResource(R.string.telemetry_step_turn_ttft), SessionTelemetryModels.formatDurationMs(it), inkSub, inkMain)
                    }
                    val turnDurationValue = durationDisplay.expandedTurnDurationValue
                    if (durationDisplay.expandedTurnDurationLabel != null && turnDurationValue != null) {
                        StepDetailDatum(stringResource(R.string.telemetry_step_turn_duration), turnDurationValue, inkSub, inkMain)
                    }
                    step.costUsd?.let {
                        val costStr = SessionTelemetryModels.formatCostUsd(it)
                        if (costStr.isNotEmpty()) {
                            StepDetailDatum(stringResource(R.string.telemetry_step_est_cost), costStr, inkSub, inkMain)
                        }
                    }
                }

                if (speed == null) {
                    val reason = localizedSpeedReasonLabel(step.speedReason)
                    if (reason.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.telemetry_step_no_speed_reason, reason),
                            fontSize = 10.5.sp,
                            color = inkSub
                        )
                    }
                }

                step.anomaly?.let { an ->
                    val col = if (an.severity == "danger") DreamColors.Danger else DreamColors.Warn
                    Text(
                        text = stringResource(
                            R.string.telemetry_step_anomaly_detail,
                            an.count,
                            an.primaryKind,
                            an.excerpt?.let { ": $it" }.orEmpty()
                        ),
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = metricInk(col)
                    )
                }
            }
        }
    }
}

@Composable
private fun StepMicroTag(
    label: String,
    tint: Color,
    night: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    showDot: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(shape)
            .background(tint.copy(alpha = if (night) 0.16f else 0.10f))
            .padding(horizontal = 5.5.dp, vertical = 2.dp)
    ) {
        if (showDot) {
            Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(tint))
        }
        Text(
            text = label,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun StepDetailDatum(
    label: String,
    value: String,
    inkSub: Color,
    valueColor: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            color = inkSub,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = value,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            style = TabularNumStyle,
            maxLines = 1,
            softWrap = false
        )
    }
}

internal data class CallRowDurationDisplay(
    val collapsedLabel: String,
    val collapsedValue: String,
    val hasCollapsedDuration: Boolean,
    val expandedTurnDurationLabel: String? = null,
    val expandedTurnDurationValue: String? = null
)

/**
 * Resolves single-call vs whole-turn duration labels for [CompactExpandableStepRow].
 * The collapsed row strictly reflects per-call [durationMs] and never falls back to [turnDurationMs];
 * [turnDurationMs] is surfaced in the expanded drawer as "整轮耗时" unless equal to [durationMs].
 */
internal fun resolveCallRowDurationDisplay(
    durationMs: Long?,
    turnDurationMs: Long?
): CallRowDurationDisplay {
    val validStepMs = durationMs?.takeIf { it >= 0L }
    val stepFormatted = SessionTelemetryModels.formatDurationMs(validStepMs)
    val hasStepDuration = stepFormatted.isNotEmpty()
    val validTurnMs = turnDurationMs?.takeIf { it >= 0L }
    val shouldShowExpandedTurn = validTurnMs != null && (validStepMs == null || validTurnMs != validStepMs)
    val turnFormatted = if (shouldShowExpandedTurn) {
        if (validTurnMs >= 60_000L) {
            SessionTelemetryModels.formatSummaryDuration(validTurnMs)
        } else {
            SessionTelemetryModels.formatDurationMs(validTurnMs)
        }
    } else {
        ""
    }
    return CallRowDurationDisplay(
        collapsedLabel = "耗时",
        collapsedValue = if (hasStepDuration) stepFormatted else "—",
        hasCollapsedDuration = hasStepDuration,
        expandedTurnDurationLabel = if (turnFormatted.isNotEmpty()) "整轮耗时" else null,
        expandedTurnDurationValue = turnFormatted.ifEmpty { null }
    )
}

/** Keep the tier hue when it is legible on both the card and its tinted badge. */
internal fun telemetryMetricInk(tint: Color, card: Color, ink: Color): Color {
    for (i in 0..10) {
        val candidate = lerp(tint.copy(alpha = 1f), ink, i / 10f)
        val foreground = candidate.luminance()
        val background = candidate.copy(alpha = 0.18f).compositeOver(card).luminance()
        if ((maxOf(foreground, background) + 0.05f) / (minOf(foreground, background) + 0.05f) >= 7f) {
            return candidate
        }
    }
    return ink
}
