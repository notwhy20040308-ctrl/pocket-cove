package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Top-level assembly entry for the Usage Recap tab inside UsageHeatmapSheet.
 * Preserves the exact public composable signature while delegating modular cards to `feature/workbench/recap/`.
 */
@Composable
internal fun UsageRecapContent(
    recap: UsageRecapSnapshot?,
    period: String,
    loading: Boolean,
    error: String?,
    unsupportedOnGateway: Boolean,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    glassEdge: Color,
    onSelectPeriod: (String, String?) -> Unit,
    onOpenSession: (String) -> Unit
) {
    val baseTheme = rememberUiSkinTokens(night = night, palette = "mint")
    val theme = remember(baseTheme, accent, inkMain, inkSub, glassEdge) {
        baseTheme.copy(
            colors = baseTheme.colors.copy(
                inkPrimary = inkMain,
                inkSecondary = inkSub,
                accent = accent,
                divider = glassEdge,
            ),
        )
    }
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    var selectedAgent by remember { mutableStateOf("all") }

    val keysForPeriod = recap?.availableKeys?.keysFor(period).orEmpty()
    val currentKey = recap?.takeIf { it.period == period }?.key.orEmpty()
    val keyIdx = keysForPeriod.indexOf(currentKey)
    val olderKey = if (keyIdx in 0 until keysForPeriod.lastIndex) keysForPeriod[keyIdx + 1] else null
    val newerKey = if (keyIdx > 0) keysForPeriod[keyIdx - 1] else null

    RecapPeriodControlCard(
        period = period,
        recap = recap?.takeIf { it.period == period },
        olderKey = olderKey,
        newerKey = newerKey,
        loading = loading,
        night = night,
        theme = theme,
        tnum = tnum,
        onSelectPeriod = onSelectPeriod
    )

    RecapPlatformFilterRow(
        selectedAgent = selectedAgent,
        night = night,
        theme = theme,
        onSelectAgent = { selectedAgent = it }
    )

    if (unsupportedOnGateway && recap == null) {
        HubGroupCard(night = night, theme = theme) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.recap_not_enabled_title),
                    fontSize = 13.5.sp,
                    fontFamily = theme.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = theme.colors.inkPrimary
                )
                Text(stringResource(R.string.recap_not_enabled_desc), fontSize = 12.sp, color = theme.colors.inkSecondary, lineHeight = 17.sp)
            }
        }
        return
    }

    if (error != null && recap == null) {
        HubGroupCard(night = night, theme = theme) {
            Text(
                text = stringResource(R.string.recap_load_failed, error),
                fontSize = 12.sp,
                color = theme.colors.warn,
                lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp)
            )
        }
        return
    }

    if (recap == null) {
        HubGroupCard(night = night, theme = theme) {
            Box(Modifier.fillMaxWidth().padding(vertical = 26.dp), contentAlignment = Alignment.Center) {
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 1.8.dp, color = theme.colors.accent)
                        Text(stringResource(R.string.recap_loading), fontSize = 12.5.sp, color = theme.colors.inkSecondary)
                    }
                } else {
                    Text(stringResource(R.string.recap_empty), fontSize = 12.5.sp, color = theme.colors.inkSecondary)
                }
            }
        }
        return
    }

    val slice = remember(recap, selectedAgent) { recap.sliceFor(selectedAgent) }
    val activeTint = if (selectedAgent == "all") theme.colors.accent else RecapPalette.agentColor(selectedAgent, theme)
    val breakdownPlatforms = remember(recap, slice, selectedAgent) {
        when {
            slice.platforms.isNotEmpty() -> slice.platforms
            selectedAgent != "all" -> recap.overall.platforms.filter { it.agent.equals(selectedAgent, ignoreCase = true) }
            else -> emptyList()
        }
    }
    val tokenBreakdown = remember(breakdownPlatforms) { UsageRecapModels.aggregateTokenBreakdown(breakdownPlatforms) }

    RecapHeroCard(slice.summary, tokenBreakdown, slice.topModels, recap.period, activeTint, night, theme)
    slice.summary.apiEstimate?.let { ApiEstimateBlock(it, theme.colors.inkPrimary, theme.colors.inkSecondary) }

    if (tokenBreakdown.totalTokens > 0L) {
        RecapTokenBreakdownCard(tokenBreakdown, activeTint, night, theme)
    }

    if (selectedAgent == "all" && slice.platforms.isNotEmpty()) {
        RecapPlatformsCard(slice.platforms, activeTint, night, theme)
    }

    if (slice.topModels.isNotEmpty() || slice.thinkingEfforts.isNotEmpty()) {
        RecapModelsAndThinkingCard(slice.topModels, slice.thinkingEfforts, slice.thinkingCoverage, activeTint, night, theme)
    }

    UsageRecapHeatmapCard(
        period = recap.period,
        hourly = slice.hourly,
        dailySeries = slice.dailySeries,
        peakHour = slice.summary.peakHour,
        peakHourRequests = slice.summary.peakHourRequests,
        tint = activeTint,
        night = night,
        theme = theme
    )

    if (slice.topSessions.isNotEmpty()) {
        RecapSessionsCard(slice.topSessions.take(5), night, theme, onOpenSession)
    }

    Text(
        text = localizedRecapFooterCaption(recap.generatedAt),
        fontSize = 10.5.sp,
        color = theme.colors.inkSecondary.copy(alpha = 0.72f),
        style = tnum,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
internal fun localizedRecapFooterCaption(generatedAt: String): String {
    val genLabel = generatedAt.trim().takeIf { it.isNotEmpty() }?.let { PocketModels.shortTime(it) }.orEmpty()
    return if (genLabel.isNotEmpty()) {
        stringResource(R.string.recap_footer_updated, genLabel)
    } else {
        stringResource(R.string.recap_footer_archived)
    }
}

@Composable
internal fun localizedRecapPeakHourLabel(peakHour: Int?, peakHourRequests: Long): String? {
    if (peakHour == null || peakHour !in 0..23 || peakHourRequests <= 0L) return null
    val hourStr = String.format(java.util.Locale.US, "%02d:00", peakHour)
    return stringResource(R.string.recap_peak_hour, hourStr, peakHourRequests)
}

@Composable
internal fun localizedRecapHeroKpis(
    summary: RecapSummary,
    tokenBreakdown: RecapTokenBreakdown,
    period: String
): List<RecapKpiItem> {
    val hasTokens = tokenBreakdown.totalTokens > 0L
    val effectiveHitRate = tokenBreakdown.cacheHitRate ?: summary.cacheHitRate
    return listOf(
        RecapKpiItem(
            label = stringResource(if (hasTokens) R.string.recap_metric_total_tokens else R.string.recap_kpi_metered_requests),
            value = if (hasTokens) UsageRecapModels.formatCompact(tokenBreakdown.totalTokens)
            else UsageRecapModels.formatCompact(summary.totalRequests),
            subValue = if (hasTokens) stringResource(R.string.recap_kpi_requests_sub, UsageRecapModels.formatCompact(summary.totalRequests)) else null
        ),
        RecapKpiItem(
            label = stringResource(if (period == "day") R.string.recap_active_sessions else R.string.recap_kpi_active_days),
            value = if (period == "day") "${summary.activeSessions}" else "${summary.activeDays}/${summary.totalDays}",
            subValue = when {
                period == "day" -> stringResource(R.string.recap_kpi_active_sessions_unit)
                summary.activeSessions > 0 -> stringResource(R.string.recap_kpi_sessions_count, summary.activeSessions)
                else -> stringResource(R.string.recap_kpi_calendar_days)
            }
        ),
        RecapKpiItem(
            label = stringResource(R.string.recap_kpi_cache_hit),
            value = UsageRecapModels.formatPercent(effectiveHitRate),
            subValue = if (tokenBreakdown.cachedInputTokens > 0L) {
                stringResource(R.string.recap_kpi_reused, UsageRecapModels.formatCompact(tokenBreakdown.cachedInputTokens))
            } else null
        )
    )
}

@Composable
internal fun localizedRecapTokenCells(breakdown: RecapTokenBreakdown): List<RecapTokenCellSpec> {
    val outputBar = if (breakdown.thinkingTokens > 0L && breakdown.outputTokens >= breakdown.thinkingTokens) {
        breakdown.outputTokens - breakdown.thinkingTokens
    } else {
        breakdown.outputTokens
    }
    val thinkingShare = when {
        breakdown.thinkingTokens <= 0L -> stringResource(R.string.recap_cell_none)
        breakdown.outputTokens > 0L -> stringResource(
            R.string.recap_cell_share_of_output,
            UsageRecapPresentation.formatSharePct(breakdown.thinkingTokens, breakdown.outputTokens)
        )
        else -> UsageRecapPresentation.formatSharePct(breakdown.thinkingTokens, breakdown.totalTokens)
    }
    return listOf(
        RecapTokenCellSpec(
            kind = RecapTokenSegmentKind.FRESH_INPUT,
            label = stringResource(R.string.recap_cell_fresh_input),
            barTokens = breakdown.freshInputTokens,
            displayTokens = breakdown.freshInputTokens,
            valueText = UsageRecapModels.formatCompact(breakdown.freshInputTokens),
            shareText = UsageRecapPresentation.formatSharePct(breakdown.freshInputTokens, breakdown.totalTokens)
        ),
        RecapTokenCellSpec(
            kind = RecapTokenSegmentKind.CACHED_INPUT,
            label = stringResource(R.string.recap_kpi_cache_hit),
            barTokens = breakdown.cachedInputTokens,
            displayTokens = breakdown.cachedInputTokens,
            valueText = UsageRecapModels.formatCompact(breakdown.cachedInputTokens),
            shareText = UsageRecapPresentation.formatSharePct(breakdown.cachedInputTokens, breakdown.totalTokens)
        ),
        RecapTokenCellSpec(
            kind = RecapTokenSegmentKind.OUTPUT,
            label = stringResource(R.string.recap_cell_model_output),
            barTokens = outputBar,
            displayTokens = breakdown.outputTokens,
            valueText = UsageRecapModels.formatCompact(breakdown.outputTokens),
            shareText = UsageRecapPresentation.formatSharePct(breakdown.outputTokens, breakdown.totalTokens)
        ),
        RecapTokenCellSpec(
            kind = RecapTokenSegmentKind.THINKING,
            label = stringResource(R.string.recap_cell_thinking),
            barTokens = breakdown.thinkingTokens,
            displayTokens = breakdown.thinkingTokens,
            valueText = UsageRecapModels.formatCompact(breakdown.thinkingTokens),
            shareText = thinkingShare
        )
    )
}

@Composable
internal fun localizedRecapSessionMeta(session: RecapSessionItem): String {
    val agentLabel = localizedPlatformName(session.agent)
    val reqsLabel = stringResource(R.string.heatmap_cell_count, session.requests)
    val outLabel = if (session.outputTokens > 0L) {
        stringResource(R.string.recap_out_val, UsageRecapModels.formatCompact(session.outputTokens))
    } else null
    val cleanModel = UsageRecapPresentation.cleanModelLabel(session.topModel).takeIf { it.isNotBlank() }
    val effLabel = session.topEffort?.let { eff ->
        localizedThinkingEffortLabel(eff).takeIf { it.isNotBlank() }
    }
    return listOfNotNull(agentLabel, reqsLabel, outLabel, cleanModel, effLabel).joinToString(" · ")
}
