package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule

/**
 * Platform share distribution, Top Models (with sanitized display labels), Thinking Effort
 * distribution, and shared multi-segment stacked bar for Usage Recap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecapPlatformsCard(
    platforms: List<RecapPlatformItem>,
    accent: Color,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = if (theme.paper) FontFamily.Serif else FontFamily.Default
    val anyTotalTokens = remember(platforms) { platforms.any { it.tokenBreakdown().totalTokens > 0L } }
    var selectedMetric by remember(anyTotalTokens) {
        mutableStateOf(if (anyTotalTokens) RecapPlatformMetric.TOTAL_TOKENS else RecapPlatformMetric.REQUESTS)
    }
    val rows = remember(platforms, selectedMetric) {
        UsageRecapModels.computePlatformShares(platforms, selectedMetric)
    }
    val pillShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val barSegments = remember(rows, theme.paper, night) {
        rows.filter { it.share > 0.005 }.map {
            RecapPalette.agentColor(it.item.agent, theme.paper, night) to it.value.coerceAtLeast(1L)
        }
    }

    HubGroupCard(night = night, theme = theme) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.recap_platform_share),
                    fontSize = 13.5.sp,
                    fontFamily = headingFont,
                    fontWeight = FontWeight.Bold,
                    color = theme.inkMain,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(if (theme.paper) JournalPaper.inset(night) else theme.insetBg)
                        .border(0.65.dp, hubContainerBorderColor(night, theme), pillShape)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    RecapPlatformMetric.entries.forEach { metric ->
                        val active = selectedMetric == metric
                        val metricLabel = stringResource(
                            when (metric) {
                                RecapPlatformMetric.TOTAL_TOKENS -> R.string.recap_metric_total_tokens
                                RecapPlatformMetric.OUTPUT_TOKENS -> R.string.recap_metric_output
                                RecapPlatformMetric.REQUESTS -> R.string.recap_metric_requests
                            }
                        )
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(if (active) accent.copy(alpha = if (night) 0.24f else 0.14f) else Color.Transparent)
                                .clickable { selectedMetric = metric }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = metricLabel,
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) (if (theme.paper) accent else theme.inkMain) else theme.inkSub,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            RecapStackedBar(segments = barSegments, heightDp = 8f)
        }

        rows.forEachIndexed { idx, row ->
            HubInsetDivider(night = night, theme = theme, startInset = if (idx == 0) 14.dp else 28.dp, endInset = 14.dp)
            val p = row.item
            val b = row.breakdown
            val color = RecapPalette.agentColor(p.agent, theme.paper, night)
            val primaryMetricText = when (selectedMetric) {
                RecapPlatformMetric.TOTAL_TOKENS -> UsageRecapModels.formatCompact(b.totalTokens)
                RecapPlatformMetric.OUTPUT_TOKENS -> UsageRecapModels.formatCompact(b.outputTokens)
                RecapPlatformMetric.REQUESTS -> stringResource(R.string.recap_compact_count, UsageRecapModels.formatCompact(p.requests))
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                    Text(localizedPlatformName(p.agent), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = theme.inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(UsageRecapPresentation.formatShareWholePct(row.share), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = color, style = tnum, maxLines = 1, softWrap = false)
                    b.cacheHitRate?.let { hit ->
                        val hitColor = if (hit >= 0.65) DreamColors.Live else RecapPalette.tokenColor(RecapTokenSegmentKind.CACHED_INPUT, theme.paper, night)
                        Text(stringResource(R.string.recap_hit_dot, UsageRecapModels.formatPercent(hit)), fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = hitColor, style = tnum, maxLines = 1, softWrap = false)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(primaryMetricText, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = theme.inkMain, style = tnum, maxLines = 1, softWrap = false)
                }
                if (b.totalTokens > 0L) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(start = 13.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(stringResource(R.string.recap_fresh_in, UsageRecapModels.formatCompact(b.freshInputTokens)), fontSize = 10.5.sp, color = theme.inkSub, style = tnum, maxLines = 1, softWrap = false)
                        Text(stringResource(R.string.recap_cached_in, UsageRecapModels.formatCompact(b.cachedInputTokens)), fontSize = 10.5.sp, color = theme.inkSub, style = tnum, maxLines = 1, softWrap = false)
                        Text(stringResource(R.string.recap_out_val, UsageRecapModels.formatCompact(b.outputTokens)), fontSize = 10.5.sp, color = theme.inkSub, style = tnum, maxLines = 1, softWrap = false)
                    }
                } else {
                    Text(stringResource(R.string.recap_metered_reqs, p.requests), fontSize = 10.5.sp, color = theme.inkSub, style = tnum, modifier = Modifier.padding(start = 13.dp))
                }
            }
        }
    }
}

@Composable
internal fun RecapModelsAndThinkingCard(
    models: List<RecapModelItem>,
    efforts: List<RecapEffortItem>,
    coverage: RecapThinkingCoverage,
    tint: Color,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = if (theme.paper) FontFamily.Serif else FontFamily.Default
    val trackBg = when {
        theme.paper -> JournalPaper.inset(night)
        night -> Color.White.copy(alpha = 0.08f)
        else -> Color.Black.copy(alpha = 0.055f)
    }

    HubGroupCard(night = night, theme = theme) {
        if (models.isNotEmpty()) {
            val topModels = remember(models) { models.take(4) }
            val maxReqs = topModels.maxOfOrNull { it.requests }?.coerceAtLeast(1L) ?: 1L
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.recap_top_models), fontSize = 13.5.sp, fontFamily = headingFont, fontWeight = FontWeight.Bold, color = theme.inkMain)
                    Spacer(Modifier.weight(1f))
                    Text("Top ${topModels.size}", fontSize = 10.5.sp, color = theme.inkSub, style = tnum)
                }
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    topModels.forEachIndexed { idx, m ->
                        val frac = (m.requests.toFloat() / maxReqs.toFloat()).coerceIn(0.06f, 1f)
                        val barColor = if (idx == 0) tint else tint.copy(alpha = (0.72f - idx * 0.14f).coerceAtLeast(0.32f))
                        val cleanName = remember(m.displayName, m.model) { UsageRecapPresentation.cleanModelLabel(m.displayName, m.model) }
                        val reqText = stringResource(R.string.heatmap_cell_count, m.requests)
                        val metric = if (m.outputTokens > 0L) {
                            reqText + stringResource(R.string.recap_model_out_dot, UsageRecapModels.formatCompact(m.outputTokens))
                        } else {
                            "$reqText · ${UsageRecapPresentation.formatShareWholePct(m.share)}"
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(cleanName, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = theme.inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(metric, fontSize = 11.sp, color = theme.inkSub, style = tnum, maxLines = 1, softWrap = false)
                            }
                            Box(modifier = Modifier.fillMaxWidth().height(5.dp).clip(ContinuousCapsule).background(trackBg)) {
                                Box(modifier = Modifier.fillMaxWidth(frac).fillMaxHeight().clip(ContinuousCapsule).background(barColor))
                            }
                        }
                    }
                }
            }
        }

        if (models.isNotEmpty() && efforts.isNotEmpty()) {
            HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)
        }

        if (efforts.isNotEmpty()) {
            val effortSegments = remember(efforts, tint, theme.paper, night) {
                efforts.filter { it.share > 0.005 }.map { RecapPalette.effortColor(it.effort, tint, theme.paper, night) to it.requests.coerceAtLeast(1L) }
            }
            val chipShape = if (theme.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.recap_thinking_effort), fontSize = 13.5.sp, fontFamily = headingFont, fontWeight = FontWeight.Bold, color = theme.inkMain)
                    Spacer(Modifier.weight(1f))
                    if (coverage.totalRequests > 0) {
                        Text("${coverage.reportedRequests}/${coverage.totalRequests}", fontSize = 11.sp, color = theme.inkSub, style = tnum)
                    }
                }
                RecapStackedBar(segments = effortSegments, heightDp = 7.5f)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(efforts, key = { it.effort }) { e ->
                        val c = RecapPalette.effortColor(e.effort, tint, theme.paper, night)
                        val effortCn = localizedThinkingEffortLabel(e.effort).ifBlank { localizedThinkingEffortLabel(e.label) }.ifBlank { e.label.ifBlank { e.effort } }
                        Row(
                            modifier = Modifier.clip(chipShape).background(c.copy(alpha = if (night) 0.16f else 0.10f)).padding(horizontal = 7.5.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(c))
                            Text("$effortCn ${UsageRecapPresentation.formatShareWholePct(e.share)}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = theme.inkMain, style = tnum, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RecapStackedBar(segments: List<Pair<Color, Long>>, heightDp: Float) {
    val total = remember(segments) { segments.sumOf { it.second }.coerceAtLeast(1L) }
    Canvas(modifier = Modifier.fillMaxWidth().height(heightDp.dp).clip(ContinuousCapsule)) {
        val totalW = size.width
        val gap = 2.dp.toPx()
        val totalGap = if (segments.size > 1) gap * (segments.size - 1) else 0f
        val availW = (totalW - totalGap).coerceAtLeast(1f)
        var x = 0f
        segments.forEachIndexed { idx, (color, count) ->
            val ratio = count.toFloat() / total.toFloat()
            val segW = if (idx == segments.lastIndex) (totalW - x).coerceAtLeast(0f)
            else (availW * ratio).coerceAtLeast(4.dp.toPx()).coerceAtMost((totalW - x).coerceAtLeast(0f))
            if (segW > 0f) {
                drawRoundRect(color = color, topLeft = Offset(x, 0f), size = Size(segW, size.height), cornerRadius = CornerRadius(4.dp.toPx()))
            }
            x += segW + gap
        }
    }
}
