package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * Period controls, platform filter strip, Hero KPI summary, and Token Composition cards
 * for the Usage Recap tab (four-state Liquid Glass & Paper Journal adaptive surfaces).
 */
@Composable
internal fun RecapPeriodControlCard(
    period: String,
    recap: UsageRecapSnapshot?,
    olderKey: String?,
    newerKey: String?,
    loading: Boolean,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    tnum: TextStyle,
    onSelectPeriod: (String, String?) -> Unit
) {
    val pillShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    HubGroupCard(night = night, theme = theme) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                "day" to stringResource(R.string.recap_period_day),
                "week" to stringResource(R.string.recap_period_week),
                "month" to stringResource(R.string.recap_period_month)
            ).forEach { (pKey, label) ->
                val active = period == pKey
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(pillShape)
                        .background(if (active) theme.accent.copy(alpha = if (night) 0.24f else 0.14f) else Color.Transparent)
                        .then(if (active) Modifier.border(0.75.dp, theme.accent.copy(alpha = if (night) 0.50f else 0.34f), pillShape) else Modifier)
                        .clickable { onSelectPeriod(pKey, null) }
                        .padding(vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) (if (theme.paper) theme.accent else theme.inkMain) else theme.inkSub
                    )
                }
            }
        }

        if (recap != null) {
            HubInsetDivider(night = night, theme = theme, startInset = 12.dp, endInset = 12.dp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(30.dp).clip(CircleShape).clickable(enabled = olderKey != null && !loading) { olderKey?.let { onSelectPeriod(period, it) } }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.recap_prev_period_cd),
                        tint = if (olderKey != null) theme.inkMain else theme.inkSub.copy(alpha = 0.28f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Row(
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = recap.label.ifBlank { recap.key },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.inkMain,
                        style = tnum,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val isArchived = recap.status == "archived"
                    HubStatusBadge(
                        label = stringResource(if (isArchived) R.string.recap_badge_archived else R.string.recap_badge_live),
                        color = if (isArchived) DreamColors.Live else theme.accent,
                        accented = true,
                        theme = theme,
                        night = night
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(30.dp).clip(CircleShape).clickable(enabled = newerKey != null && !loading) { newerKey?.let { onSelectPeriod(period, it) } }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.recap_next_period_cd),
                        tint = if (newerKey != null) theme.inkMain else theme.inkSub.copy(alpha = 0.28f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun RecapPlatformFilterRow(
    selectedAgent: String,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onSelectAgent: (String) -> Unit
) {
    val pillShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val idleBg = if (theme.paper) JournalPaper.card(night) else hubContainerFillColor(night, theme)
    val idleBorder = hubContainerBorderColor(night, theme)
    val platformFilters = listOf(
        "all" to stringResource(R.string.common_all),
        "codex" to "Codex",
        "antigravity" to "Antigravity"
    )

    LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items(platformFilters, key = { it.first }) { (key, label) ->
            val active = selectedAgent == key
            val tint = if (key == "all") theme.accent else RecapPalette.agentColor(key, theme.paper, night)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(pillShape)
                    .background(if (active) tint.copy(alpha = if (night) 0.22f else 0.13f) else idleBg)
                    .border(if (active) 0.9.dp else 0.75.dp, if (active) tint.copy(alpha = if (night) 0.56f else 0.42f) else idleBorder, pillShape)
                    .clickable { onSelectAgent(key) }
                    .padding(horizontal = 10.5.dp, vertical = 5.5.dp)
            ) {
                if (key != "all") Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
                Text(
                    text = label,
                    fontSize = 11.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) (if (theme.paper) tint else theme.inkMain) else theme.inkSub
                )
            }
        }
    }
}

@Composable
internal fun RecapHeroCard(
    summary: RecapSummary,
    tokenBreakdown: RecapTokenBreakdown,
    models: List<RecapModelItem>,
    period: String,
    tint: Color,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = if (theme.paper) FontFamily.Serif else FontFamily.Default
    val kpis = localizedRecapHeroKpis(summary, tokenBreakdown, period)
    val cleanedOneLiner = remember(summary.oneLiner, models) { UsageRecapPresentation.cleanOneLiner(summary.oneLiner, models) }

    HubGroupCard(night = night, theme = theme) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text(
                    text = summary.title,
                    fontSize = 17.5.sp,
                    lineHeight = 22.sp,
                    fontFamily = headingFont,
                    fontWeight = FontWeight.Bold,
                    color = theme.inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (summary.badge.isNotBlank()) HubStatusBadge(summary.badge, tint, true, theme, night)
                Spacer(Modifier.weight(1f))
                UsageRecapModels.formatDelta(summary.deltaRequestsPct)?.let { delta ->
                    val up = (summary.deltaRequestsPct ?: 0.0) >= 0.0
                    val deltaColor = if (up) DreamColors.Live else DreamColors.Warn
                    val pillShape = if (theme.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                    Box(Modifier.clip(pillShape).background(deltaColor.copy(alpha = if (night) 0.18f else 0.11f)).padding(horizontal = 7.dp, vertical = 2.dp)) {
                        Text(delta, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = deltaColor, style = tnum, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (cleanedOneLiner.isNotBlank()) {
                Text(cleanedOneLiner, fontSize = 12.sp, lineHeight = 17.5.sp, color = theme.inkSub)
            }
        }

        HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)

        val dividerColor = hubDividerColor(night, theme)
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 6.dp, vertical = 11.dp),
            verticalAlignment = Alignment.Top
        ) {
            kpis.forEachIndexed { index, kpi ->
                if (index > 0) Box(Modifier.padding(vertical = 3.dp).width(0.5.dp).fillMaxHeight().background(dividerColor))
                Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(kpi.label, fontSize = 10.5.sp, color = theme.inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = kpi.value,
                        fontSize = 17.sp,
                        lineHeight = 21.sp,
                        letterSpacing = (-0.3).sp,
                        fontWeight = FontWeight.Bold,
                        color = theme.inkMain,
                        style = tnum,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!kpi.subValue.isNullOrBlank()) {
                        Text(kpi.subValue, fontSize = 10.sp, color = theme.inkSub.copy(alpha = 0.86f), style = tnum, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun RecapTokenBreakdownCard(
    breakdown: RecapTokenBreakdown,
    tint: Color,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = if (theme.paper) FontFamily.Serif else FontFamily.Default
    val cells = localizedRecapTokenCells(breakdown)
    val barSegments = remember(cells, theme.paper, night) {
        cells.filter { it.barTokens > 0L }.map { RecapPalette.tokenColor(it.kind, theme.paper, night) to it.barTokens }
    }

    HubGroupCard(night = night, theme = theme) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(stringResource(R.string.recap_token_composition), fontSize = 13.5.sp, fontFamily = headingFont, fontWeight = FontWeight.Bold, color = theme.inkMain)
                Text(UsageRecapModels.formatCompact(breakdown.totalTokens), fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = tint, style = tnum, maxLines = 1)
                Spacer(Modifier.weight(1f))
                breakdown.cacheHitRate?.let { hit ->
                    val badgeColor = if (hit >= 0.65) DreamColors.Live else RecapPalette.tokenColor(RecapTokenSegmentKind.CACHED_INPUT, theme.paper, night)
                    HubStatusBadge(stringResource(R.string.recap_cache_badge, UsageRecapModels.formatPercent(hit)), badgeColor, true, theme, night)
                }
            }
            RecapStackedBar(segments = barSegments, heightDp = 8f)
        }

        HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)

        val dividerColor = hubDividerColor(night, theme)
        Column(modifier = Modifier.fillMaxWidth()) {
            cells.chunked(2).forEachIndexed { rowIdx, pair ->
                if (rowIdx > 0) HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    pair.forEachIndexed { colIdx, cell ->
                        if (colIdx > 0) Box(Modifier.padding(vertical = 2.dp).width(0.5.dp).fillMaxHeight().background(dividerColor))
                        val dotColor = RecapPalette.tokenColor(cell.kind, theme.paper, night)
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(6.5.dp).clip(CircleShape).background(dotColor))
                                Text(cell.label, fontSize = 10.5.sp, color = theme.inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(cell.valueText, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = theme.inkMain, style = tnum, maxLines = 1, softWrap = false)
                                Text(cell.shareText, fontSize = 10.sp, color = theme.inkSub, style = tnum, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 1.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
