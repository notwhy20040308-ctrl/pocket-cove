package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Interactive Activity Heatmap / 24h Rhythm card inside a unified four-state HubGroupCard:
 * - Week / Month periods render a Mon..Sun calendar heat matrix with tap-to-inspect date details.
 * - Day period renders an interactive 24-hour bar rhythm with tap-to-inspect hour slots.
 */
@Composable
internal fun UsageRecapHeatmapCard(
    period: String,
    hourly: List<Long>,
    dailySeries: List<RecapDailyPoint>,
    peakHour: Int?,
    peakHourRequests: Long,
    tint: Color,
    night: Boolean,
    theme: UiSkinTokens
) {
    val showDailyMatrix = period != "day" && dailySeries.size > 1
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = theme.typography.titleFont

    HubGroupCard(night = night, theme = theme) {
        if (showDailyMatrix) {
            RecapDailyHeatMatrixContent(
                dailySeries = dailySeries,
                peakHour = peakHour,
                peakHourRequests = peakHourRequests,
                tint = tint,
                night = night,
                theme = theme,
                headingFont = headingFont,
                tnum = tnum
            )
        } else {
            RecapHourlyRhythmContent(
                hourly = hourly,
                peakHour = peakHour,
                peakHourRequests = peakHourRequests,
                tint = tint,
                night = night,
                theme = theme,
                headingFont = headingFont,
                tnum = tnum
            )
        }
    }
}

@Composable
private fun RecapDailyHeatMatrixContent(
    dailySeries: List<RecapDailyPoint>,
    peakHour: Int?,
    peakHourRequests: Long,
    tint: Color,
    night: Boolean,
    theme: UiSkinTokens,
    headingFont: FontFamily,
    tnum: TextStyle
) {
    val cells = remember(dailySeries) { UsageRecapPresentation.buildDailyHeatCells(dailySeries) }
    val grid = remember(cells) { UsageRecapPresentation.buildCalendarAlignedGrid(cells) }
    val rows = remember(grid) { grid.chunked(7) }
    var selectedDate by remember(cells) { mutableStateOf(UsageRecapPresentation.defaultSelectedDate(cells)) }

    LaunchedEffect(cells) {
        if (cells.none { it.date == selectedDate }) {
            selectedDate = UsageRecapPresentation.defaultSelectedDate(cells)
        }
    }
    val selectedCell = cells.firstOrNull { it.date == selectedDate }
    val activeDays = remember(cells) { cells.count { it.requests > 0L } }
    val peakLabel = remember(peakHour, peakHourRequests) {
        UsageRecapPresentation.formatPeakHourLabel(peakHour, peakHourRequests)
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.recap_activity_heatmap),
                fontSize = 13.5.sp,
                fontFamily = headingFont,
                fontWeight = FontWeight.Bold,
                color = theme.colors.inkPrimary
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = peakLabel ?: stringResource(R.string.recap_active_days_ratio, activeDays, cells.size),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                style = tnum,
                maxLines = 1,
                softWrap = false
            )
        }

        // Weekday column headers (Mon..Sun)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            localizedWeekdayHeaders().forEach { day ->
                Text(
                    text = day,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = theme.colors.inkSecondary.copy(alpha = 0.78f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Calendar heat rows
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            rows.forEach { week ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    for (col in 0 until 7) {
                        val cell = week.getOrNull(col)
                        if (cell == null) {
                            Spacer(Modifier.weight(1f).height(30.dp))
                        } else {
                            RecapHeatDayTile(
                                cell = cell,
                                selected = cell.date == selectedDate,
                                tint = tint,
                                night = night,
                                theme = theme,
                                tnum = tnum,
                                modifier = Modifier.weight(1f),
                                onClick = { selectedDate = cell.date }
                            )
                        }
                    }
                }
            }
        }

        // Compact intensity legend
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "${cells.first().shortDate} ~ ${cells.last().shortDate}",
                fontSize = 10.sp,
                color = theme.colors.inkSecondary,
                style = tnum,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(stringResource(R.string.heatmap_legend_less), fontSize = 10.sp, color = theme.colors.inkSecondary)
            val swatchShape = RoundedCornerShape(if (theme.capabilities.floatingChrome) 3.dp else 2.5.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(
                    RecapHeatTier.ZERO,
                    RecapHeatTier.LOW,
                    RecapHeatTier.MEDIUM,
                    RecapHeatTier.HIGH,
                    RecapHeatTier.PEAK
                ).forEach { tier ->
                    Box(
                        Modifier
                            .size(9.5.dp)
                            .clip(swatchShape)
                            .background(heatTileFill(tier, tint, night, theme))
                    )
                }
            }
            Text(stringResource(R.string.heatmap_legend_more), fontSize = 10.sp, color = theme.colors.inkSecondary)
        }
    }

    if (selectedCell != null) {
        HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (selectedCell.requests > 0L) tint else theme.colors.inkSecondary.copy(alpha = 0.4f))
            )
            val parsedDow = remember(selectedCell.date) {
                runCatching { java.time.LocalDate.parse(selectedCell.date).dayOfWeek }.getOrNull()
            }
            val localizedDow = parsedDow?.let { localizedWeekdayLabel(it) } ?: selectedCell.weekdayLabel
            val dateTitle = if (localizedDow.isNotEmpty()) {
                "${selectedCell.date} · $localizedDow"
            } else {
                selectedCell.date
            }
            Text(
                text = dateTitle,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.inkPrimary,
                style = tnum,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.heatmap_cell_count, selectedCell.requests),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (selectedCell.requests > 0L) tint else theme.colors.inkSecondary,
                style = tnum,
                maxLines = 1,
                softWrap = false
            )
            if (selectedCell.requests > 0L) {
                Text(
                    text = selectedCell.sharePct,
                    fontSize = 11.sp,
                    color = theme.colors.inkSecondary,
                    style = tnum,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun RecapHeatDayTile(
    cell: RecapDailyHeatCell,
    selected: Boolean,
    tint: Color,
    night: Boolean,
    theme: UiSkinTokens,
    tnum: TextStyle,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(if (theme.capabilities.floatingChrome) 8.dp else 5.dp)
    val fill = heatTileFill(cell.tier, tint, night, theme)
    val textColor = when {
        cell.tier == RecapHeatTier.HIGH || cell.tier == RecapHeatTier.PEAK -> Color.White
        cell.tier == RecapHeatTier.ZERO -> theme.colors.inkSecondary.copy(alpha = 0.72f)
        else -> theme.colors.inkPrimary
    }
    val selectedBorder = if (theme.capabilities.floatingChrome && night) Color.White else theme.colors.inkPrimary

    val cellCd = stringResource(R.string.recap_cell_cd, cell.date, cell.requests)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(30.dp)
            .clip(shape)
            .background(fill)
            .then(
                if (selected) Modifier.border(1.4.dp, selectedBorder, shape)
                else if (!theme.capabilities.floatingChrome && cell.tier == RecapHeatTier.ZERO) Modifier.border(0.6.dp, theme.colors.divider, shape)
                else Modifier
            )
            .semantics { contentDescription = cellCd }
            .clickable(onClick = onClick)
    ) {
        Text(
            text = cell.dayOfMonth?.toString() ?: cell.shortDate.takeLast(2),
            fontSize = 11.sp,
            fontWeight = if (selected || cell.tier == RecapHeatTier.PEAK) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            style = tnum,
            maxLines = 1
        )
    }
}

@Composable
private fun RecapHourlyRhythmContent(
    hourly: List<Long>,
    peakHour: Int?,
    peakHourRequests: Long,
    tint: Color,
    night: Boolean,
    theme: UiSkinTokens,
    headingFont: FontFamily,
    tnum: TextStyle
) {
    val buckets = remember(hourly, peakHour) { UsageRecapPresentation.buildHourlyBuckets(hourly, peakHour) }
    val maxHour = remember(buckets) { buckets.maxOfOrNull { it.requests }?.coerceAtLeast(1L) ?: 1L }
    var inspectedHour by remember(buckets) { mutableStateOf<Int?>(null) }
    val activeBucket = inspectedHour?.let { buckets.getOrNull(it) }
    val mutedTrack = when {
        !theme.capabilities.floatingChrome -> theme.colors.insetBg
        night -> Color.White.copy(alpha = 0.11f)
        else -> Color.Black.copy(alpha = 0.07f)
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.recap_24h_rhythm),
                fontSize = 13.5.sp,
                fontFamily = headingFont,
                fontWeight = FontWeight.Bold,
                color = theme.colors.inkPrimary
            )
            Spacer(Modifier.weight(1f))
            val badgeText = if (activeBucket != null) {
                stringResource(R.string.recap_bucket_summary, activeBucket.rangeLabel, activeBucket.requests)
            } else {
                localizedRecapPeakHourLabel(peakHour, peakHourRequests)
            }
            if (!badgeText.isNullOrBlank()) {
                Text(
                    text = badgeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    style = tnum,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // Interactive 24-bar rhythm chart
        val barShape = if (theme.capabilities.floatingChrome) {
            RoundedCornerShape(3.dp)
        } else {
            RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp),
            horizontalArrangement = Arrangement.spacedBy(2.5.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            buckets.forEach { bucket ->
                val isSelected = inspectedHour == bucket.hour
                val frac = if (bucket.requests > 0L) {
                    (bucket.requests.toFloat() / maxHour.toFloat()).coerceIn(0.12f, 1f)
                } else {
                    0.06f
                }
                val barColor = when {
                    isSelected -> tint
                    bucket.requests <= 0L -> mutedTrack
                    bucket.isPeak -> tint
                    else -> tint.copy(alpha = if (inspectedHour != null) 0.34f else 0.56f)
                }
                val bucketCd = stringResource(R.string.recap_cell_cd, bucket.rangeLabel, bucket.requests)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics { contentDescription = bucketCd }
                        .clickable {
                            inspectedHour = if (inspectedHour == bucket.hour) null else bucket.hour
                        },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(frac)
                            .clip(barShape)
                            .background(barColor)
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00:00", "06:00", "12:00", "18:00", "23:00").forEach { tick ->
                Text(tick, fontSize = 10.sp, color = theme.colors.inkSecondary, style = tnum, maxLines = 1)
            }
        }
    }
}

private fun heatTileFill(tier: RecapHeatTier, tint: Color, night: Boolean, tokens: UiSkinTokens): Color = when (tier) {
    RecapHeatTier.ZERO -> when {
        !tokens.capabilities.floatingChrome -> tokens.colors.insetBg
        night -> Color.White.copy(alpha = 0.08f)
        else -> Color.Black.copy(alpha = 0.06f)
    }
    RecapHeatTier.LOW -> tint.copy(alpha = if (night) 0.28f else 0.22f)
    RecapHeatTier.MEDIUM -> tint.copy(alpha = if (night) 0.50f else 0.44f)
    RecapHeatTier.HIGH -> tint.copy(alpha = if (night) 0.74f else 0.68f)
    RecapHeatTier.PEAK -> tint.copy(alpha = if (night) 0.94f else 0.90f)
}
