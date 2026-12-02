package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.sqrt

@Composable
fun UsageHeatmapGridIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val gap = this.size.width * 0.14f
        val cell = (this.size.width - gap * 3f) / 2f
        val r = CornerRadius(cell * 0.28f)
        val alphas = listOf(0.32f, 0.72f, 0.96f, 0.54f)
        var k = 0
        for (row in 0..1) {
            for (col in 0..1) {
                drawRoundRect(
                    color = tint.copy(alpha = alphas[k++]),
                    topLeft = Offset(gap + col * (cell + gap), gap + row * (cell + gap)),
                    size = Size(cell, cell),
                    cornerRadius = r
                )
            }
        }
    }
}

/**
 * Interactive 28-Day Usage Heatmap Bottom Sheet.
 * - Visibility-gated `retryAfterMs` polling: fetches on open and re-polls ONLY while this sheet is visible.
 * - Never cross-sums incompatible providers; each platform is inspected with its own coverage & input basis.
 * - Distinguishes missing dates (hollow dashed outline) from explicit 0 (solid muted tile) and 4 heat tiers.
 */
@Composable
fun UsageHeatmapSheet(
    snapshot: UsageHeatmapSnapshot?,
    loading: Boolean,
    error: String?,
    recap: UsageRecapSnapshot? = null,
    recapPeriod: String = "day",
    recapLoading: Boolean = false,
    recapError: String? = null,
    recapUnsupported: Boolean = false,
    initialAgent: String?,
    night: Boolean,
    palette: String,
    onRefresh: () -> Unit,
    onFetchRecap: (period: String, key: String?, refresh: Boolean) -> Unit = { _, _, _ -> },
    onOpenSession: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = theme.edge
    val pillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val iconBtnShape = if (paper) RoundedCornerShape(6.dp) else CircleShape
    val cardShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(22.dp)
    val subCardShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(18.dp)
    val warnInk = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val liveInk = if (paper) JournalPaper.pine(night) else DreamColors.Live
    var activeTab by remember { mutableStateOf("heatmap") } // "heatmap" | "recap"

    LaunchedEffect(activeTab) {
        if (activeTab == "recap") {
            onFetchRecap(recapPeriod, null, false)
        }
    }

    // Visibility-gated initial load + progressive retry loop (never stalls when retryAfterMs stays identical!)
    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestLoading by rememberUpdatedState(loading)
    LaunchedEffect(Unit) {
        onRefresh()
        // Wait briefly for initial request to settle, then poll progressively if gateway is still collecting
        var attempt = 0
        while (attempt < 10) {
            // Wait for any in-flight request to finish first
            var spin = 0
            while (latestLoading && spin < 40) {
                delay(150L)
                spin++
            }
            val cur = latestSnapshot
            val needsRetry = cur != null && (cur.hasCollecting || (cur.retryAfterMs ?: 0L) > 0L)
            if (!needsRetry) break
            val waitMs = when (attempt) {
                0 -> 1_200L // Gateway typically completes cold reads in 0.2s~1.0s
                1 -> 2_500L
                else -> (cur.retryAfterMs ?: 5_000L).coerceIn(3_000L, 12_000L)
            }
            delay(waitMs)
            attempt++
            onRefresh()
        }
    }

    val seriesList = snapshot?.series.orEmpty()
    var selectedAgent by remember(initialAgent) {
        mutableStateOf(initialAgent?.takeIf { it.isNotBlank() } ?: "codex")
    }
    LaunchedEffect(seriesList, initialAgent) {
        if (seriesList.isNotEmpty() && seriesList.none { it.agent == selectedAgent }) {
            val preferred = initialAgent?.takeIf { a -> seriesList.any { it.agent == a } }
                ?: seriesList.firstOrNull { it.points.isNotEmpty() }?.agent
                ?: seriesList.first().agent
            selectedAgent = preferred
        }
    }
    val activeSeries = seriesList.firstOrNull { it.agent == selectedAgent } ?: seriesList.firstOrNull()
    val agentColor = activeSeries?.let {
        if (paper) JournalPaper.platformInk(it.agent, night) else DreamColors.agentColor(it.agent)
    } ?: accent
    val cells = remember(snapshot, activeSeries) {
        if (snapshot != null && activeSeries != null) UsageHeatmapModels.buildCalendarGrid(snapshot, activeSeries)
        else emptyList()
    }
    var selectedDate by remember(selectedAgent, snapshot?.to) {
        mutableStateOf(
            activeSeries?.points?.lastOrNull { (it.primaryCount() ?: 0L) > 0L }?.date
                ?: snapshot?.to.orEmpty()
        )
    }
    LaunchedEffect(activeSeries) {
        val curValid = cells.any { it?.date == selectedDate }
        if (!curValid) {
            selectedDate = activeSeries?.points?.lastOrNull { (it.primaryCount() ?: 0L) > 0L }?.date
                ?: activeSeries?.points?.lastOrNull()?.date
                ?: snapshot?.to.orEmpty()
        }
    }
    val selectedCell = cells.firstOrNull { it?.date == selectedDate }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
                .padding(horizontal = 18.dp)
        ) {
            // Sticky Header + Top Segmented Switcher (stays pinned while content scrolls cleanly below)
            val isRecapTab = activeTab == "recap"
            val activeLoading = if (isRecapTab) recapLoading else loading
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(if (isRecapTab) R.string.heatmap_title_recap else R.string.heatmap_title_28d),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain
                        )
                        val rangeText = if (isRecapTab) {
                            recap?.let { localizedRecapRangeLabel(it.from, it.to, it.timeZone) }
                                ?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.heatmap_recap_default_sub)
                        } else if (snapshot != null && snapshot.from.isNotBlank() && snapshot.to.isNotBlank()) {
                            localizedRecapRangeLabel(snapshot.from, snapshot.to, snapshot.timeZone)
                        } else {
                            stringResource(R.string.heatmap_28d_default_sub)
                        }
                        Text(rangeText, fontSize = 11.5.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val refreshCd = stringResource(if (isRecapTab) R.string.heatmap_refresh_recap_cd else R.string.heatmap_refresh_28d_cd)
                    Box(
                        modifier = Modifier
                            .size(if (paper) 30.dp else 32.dp)
                            .clip(iconBtnShape)
                            .background(theme.pillIdleBg)
                            .border(0.85.dp, glassEdge, iconBtnShape)
                            .semantics { contentDescription = refreshCd }
                            .clickable(enabled = !activeLoading) {
                                if (isRecapTab) {
                                    onFetchRecap(recapPeriod, recap?.takeIf { it.period == recapPeriod }?.key, true)
                                } else {
                                    onRefresh()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (activeLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = inkMain, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
                }

                // Top Segmented Switcher
                val tabInnerShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(pillShape)
                        .background(if (paper) theme.insetBg else theme.pillIdleBg)
                        .border(0.8.dp, glassEdge, pillShape)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        "heatmap" to stringResource(R.string.heatmap_tab_heatmap),
                        "recap" to stringResource(R.string.heatmap_tab_recap)
                    ).forEach { (tabKey, tabLabel) ->
                        val selected = activeTab == tabKey
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(tabInnerShape)
                                .background(
                                    when {
                                        selected && paper -> theme.cardBg
                                        selected -> accent.copy(alpha = if (night) 0.30f else 0.18f)
                                        else -> Color.Transparent
                                    }
                                )
                                .then(
                                    if (selected && paper) Modifier.border(0.8.dp, accent.copy(alpha = 0.55f), tabInnerShape)
                                    else Modifier
                                )
                                .clickable { activeTab = tabKey }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabLabel,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) (if (paper) accent else inkMain) else inkSub,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            val scrollState = rememberScrollState()
            val showRail by remember(scrollState) {
                derivedStateOf { ScrollStateFastScrollMath.shouldShow(scrollState.maxValue) }
            }
            val heatmapTitle = stringResource(if (isRecapTab) R.string.heatmap_title_recap else R.string.heatmap_title_28d)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(end = if (showRail) 12.dp else 0.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            if (isRecapTab) {
                UsageRecapContent(
                    recap = recap,
                    period = recapPeriod,
                    loading = recapLoading,
                    error = recapError,
                    unsupportedOnGateway = recapUnsupported,
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    glassEdge = glassEdge,
                    onSelectPeriod = { nextPeriod, nextKey -> onFetchRecap(nextPeriod, nextKey, false) },
                    onOpenSession = onOpenSession
                )
            } else {

            // Platform Segmented Switcher (strictly separated per provider)
            if (seriesList.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(seriesList, key = { it.agent }) { s ->
                        val active = s.agent == activeSeries?.agent
                        val tint = if (paper) JournalPaper.platformInk(s.agent, night) else DreamColors.agentColor(s.agent)
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(
                                    if (active) tint.copy(alpha = if (night) 0.24f else 0.14f)
                                    else theme.pillIdleBg
                                )
                                .border(
                                    width = if (active) 1.dp else 0.8.dp,
                                    color = if (active) tint.copy(alpha = 0.65f) else glassEdge,
                                    shape = pillShape
                                )
                                .clickable { selectedAgent = s.agent }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (s.status == "unsupported") inkSub.copy(alpha = 0.45f) else tint)
                                )
                                Text(
                                    text = localizedPlatformName(s.agent),
                                    fontSize = 12.5.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) inkMain else inkSub
                                )
                                if (s.status == "collecting") {
                                    Text(
                                        text = stringResource(if (s.points.isNotEmpty()) R.string.heatmap_status_updating else R.string.heatmap_status_collecting),
                                        fontSize = 10.sp,
                                        color = warnInk,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (error != null && snapshot == null) {
                Surface(
                    shape = subCardShape,
                    color = if (paper) JournalPaper.note(night) else warnInk.copy(alpha = if (night) 0.16f else 0.10f),
                    border = BorderStroke(0.85.dp, warnInk.copy(alpha = 0.34f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.heatmap_error_prefix, error),
                        fontSize = 12.5.sp,
                        color = warnInk,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else if (activeSeries == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (loading) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                            Text(stringResource(R.string.heatmap_loading), fontSize = 13.sp, color = inkSub)
                        }
                    } else {
                        Text(stringResource(R.string.heatmap_empty), fontSize = 13.sp, color = inkSub)
                    }
                }
            } else {
                // Active Platform Heatmap Card
                Surface(
                    shape = cardShape,
                    color = theme.cardBg,
                    border = BorderStroke(0.9.dp, glassEdge),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Platform Status + Coverage + Summary
                        val totalMeasured = activeSeries.points.mapNotNull { it.primaryCount() }.sum()
                        val activeDays = activeSeries.points.count { (it.primaryCount() ?: 0L) > 0L }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = if (activeSeries.status == "unsupported") {
                                        stringResource(R.string.heatmap_unsupported_title, localizedPlatformName(activeSeries.agent))
                                    } else {
                                        stringResource(R.string.heatmap_summary_line, totalMeasured, activeDays)
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = inkMain
                                )
                                Text(
                                    text = "${localizedHeatmapCoverageLabel(activeSeries.coverage)} · ${localizedHeatmapInputBasisLabel(activeSeries.inputBasis)}",
                                    fontSize = 11.sp,
                                    color = inkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val statusColor = when (activeSeries.status) {
                                "available" -> liveInk
                                "collecting", "stale" -> warnInk
                                else -> inkSub
                            }
                            Surface(
                                shape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule,
                                color = statusColor.copy(alpha = if (night) 0.20f else 0.12f)
                            ) {
                                Text(
                                    text = if (activeSeries.status == "collecting" && activeSeries.points.isNotEmpty()) {
                                        stringResource(R.string.heatmap_status_bg_updating)
                                    } else {
                                        localizedHeatmapStatusLabel(activeSeries.status)
                                    },
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = statusColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        if (activeSeries.status == "unsupported") {
                            Text(
                                text = stringResource(R.string.heatmap_unsupported_desc),
                                fontSize = 12.sp,
                                color = inkSub,
                                lineHeight = 18.sp
                            )
                        } else {
                            // Weekday header row (Mon..Sun)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                localizedWeekdayHeaders().forEach { w ->
                                    Text(
                                        text = w,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = inkSub.copy(alpha = 0.78f),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            // Natural-day calendar rows (7 columns per row)
                            val rows = cells.chunked(7)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                rows.forEach { week ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        for (col in 0 until 7) {
                                            val cell = week.getOrNull(col)
                                            if (cell == null) {
                                                Spacer(Modifier.weight(1f).height(34.dp))
                                            } else {
                                                HeatmapDayTile(
                                                    cell = cell,
                                                    selected = cell.date == selectedDate,
                                                    agentColor = agentColor,
                                                    night = night,
                                                    paper = paper,
                                                    inkMain = inkMain,
                                                    inkSub = inkSub,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { selectedDate = cell.date }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Legend clearly separating Missing vs Explicit 0 vs Intensity tiers
                            val swatchShape = if (paper) RoundedCornerShape(2.dp) else ContinuousRoundedRectangle(3.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LegendSwatch(
                                    label = stringResource(R.string.heatmap_legend_missing),
                                    fill = Color.Transparent,
                                    border = inkSub.copy(alpha = if (night) 0.28f else 0.34f),
                                    dashed = true,
                                    paper = paper,
                                    inkSub = inkSub
                                )
                                LegendSwatch(
                                    label = stringResource(R.string.heatmap_legend_zero),
                                    fill = if (paper) JournalPaper.inset(night) else if (night) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.08f),
                                    border = Color.Transparent,
                                    dashed = false,
                                    paper = paper,
                                    inkSub = inkSub
                                )
                                Spacer(Modifier.weight(1f))
                                Text(stringResource(R.string.heatmap_legend_less), fontSize = 10.sp, color = inkSub)
                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    listOf(0.24f, 0.48f, 0.74f, 0.96f).forEach { a ->
                                        Box(
                                            Modifier
                                                .size(10.dp)
                                                .clip(swatchShape)
                                                .background(agentColor.copy(alpha = a))
                                        )
                                    }
                                }
                                Text(stringResource(R.string.heatmap_legend_more), fontSize = 10.sp, color = inkSub)
                            }
                        }
                    }
                }

                // Selected Day Detail Card (renders strictly the fields actually present on that point)
                AnimatedVisibility(visible = selectedCell != null && activeSeries.status != "unsupported") {
                    selectedCell?.let { cell ->
                        DayDetailCard(
                            cell = cell,
                            series = activeSeries,
                            agentColor = agentColor,
                            night = night,
                            theme = theme,
                            inkMain = inkMain,
                            inkSub = inkSub,
                            glassEdge = glassEdge
                        )
                    }
                }

                // Subtle provenance & separation reminder
                val obsLabel = activeSeries.observedAt?.let { PocketModels.shortTime(it) }.orEmpty()
                val footnotePrefix = stringResource(R.string.heatmap_footnote_prefix)
                val footnoteObserved = if (obsLabel.isNotEmpty()) stringResource(R.string.heatmap_footnote_observed, obsLabel) else ""
                val footnoteSuffix = stringResource(R.string.heatmap_footnote_suffix)
                Text(
                    text = "$footnotePrefix$footnoteObserved$footnoteSuffix",
                    fontSize = 10.5.sp,
                    color = inkSub.copy(alpha = 0.78f),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            }
            }
            if (showRail) {
                ScrollStateFastScroller(
                    scrollState = scrollState,
                    description = stringResource(R.string.common_fast_scroll_named, heatmapTitle),
                    paper = paper,
                    night = night,
                    secondary = inkSub,
                    accent = accent,
                    modifier = Modifier.matchParentSize()
                )
            }
            }
        }
    }
}

@Composable
private fun HeatmapDayTile(
    cell: HeatmapDayCell,
    selected: Boolean,
    agentColor: Color,
    night: Boolean,
    paper: Boolean,
    inkMain: Color,
    inkSub: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(10.dp)
    val fill = when (cell.state) {
        HeatmapCellState.MISSING -> Color.Transparent
        HeatmapCellState.ZERO -> if (paper) JournalPaper.inset(night) else if (night) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.08f)
        HeatmapCellState.LEVEL_1 -> agentColor.copy(alpha = if (night) 0.28f else 0.22f)
        HeatmapCellState.LEVEL_2 -> agentColor.copy(alpha = if (night) 0.50f else 0.44f)
        HeatmapCellState.LEVEL_3 -> agentColor.copy(alpha = if (night) 0.74f else 0.68f)
        HeatmapCellState.LEVEL_4 -> agentColor.copy(alpha = if (night) 0.94f else 0.90f)
    }
    val textCol = when {
        cell.state == HeatmapCellState.LEVEL_4 || cell.state == HeatmapCellState.LEVEL_3 ->
            if (paper) JournalPaper.onSeal(night) else Color.White
        cell.state == HeatmapCellState.MISSING -> inkSub.copy(alpha = 0.50f)
        else -> inkMain.copy(alpha = 0.88f)
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(fill)
            .then(
                if (selected) Modifier.border(1.5.dp, if (paper) inkMain else if (night) Color.White else inkMain, shape)
                else Modifier
            )
            .semantics { contentDescription = "${cell.date} ${cell.state.name}" }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (cell.state == HeatmapCellState.MISSING && !selected) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = Stroke(
                    width = 0.9.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                )
                drawRoundRect(
                    color = inkSub.copy(alpha = if (night) 0.24f else 0.28f),
                    topLeft = Offset(1.dp.toPx(), 1.dp.toPx()),
                    size = Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()),
                    cornerRadius = CornerRadius((if (paper) 5.dp else 9.dp).toPx()),
                    style = stroke
                )
            }
        }
        Text(
            text = "${cell.dayOfMonth}",
            fontSize = 11.5.sp,
            fontWeight = if (selected || cell.state == HeatmapCellState.LEVEL_4) FontWeight.Bold else FontWeight.Medium,
            color = textCol
        )
    }
}

@Composable
private fun LegendSwatch(
    label: String,
    fill: Color,
    border: Color,
    dashed: Boolean,
    paper: Boolean,
    inkSub: Color
) {
    val swatchShape = if (paper) RoundedCornerShape(2.dp) else ContinuousRoundedRectangle(3.dp)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .size(11.dp)
                .clip(swatchShape)
                .background(fill)
        ) {
            if (dashed) {
                Canvas(Modifier.fillMaxSize()) {
                    drawRoundRect(
                        color = border,
                        cornerRadius = CornerRadius((if (paper) 2.dp else 3.dp).toPx()),
                        style = Stroke(
                            width = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.5f, 2.5f), 0f)
                        )
                    )
                }
            }
        }
        Text(label, fontSize = 10.sp, color = inkSub)
    }
}

@Composable
private fun DayDetailCard(
    cell: HeatmapDayCell,
    series: UsageHeatmapSeries,
    agentColor: Color,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    inkMain: Color,
    inkSub: Color,
    glassEdge: Color
) {
    val pt = cell.point
    val detailShape = if (theme.paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(18.dp)
    Surface(
        shape = detailShape,
        color = theme.insetBg,
        border = BorderStroke(0.85.dp, glassEdge),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "${cell.date} · ${localizedWeekdayLabel(cell.dayOfWeek)}",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    modifier = Modifier.weight(1f)
                )
                val badge = when (cell.state) {
                    HeatmapCellState.MISSING -> stringResource(R.string.heatmap_cell_missing)
                    HeatmapCellState.ZERO -> stringResource(R.string.heatmap_cell_zero)
                    else -> stringResource(R.string.heatmap_cell_count, pt?.primaryCount() ?: 0L)
                }
                Text(
                    text = badge,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (cell.state == HeatmapCellState.MISSING || cell.state == HeatmapCellState.ZERO) inkSub else agentColor
                )
            }

            if (pt == null) {
                Text(
                    text = stringResource(R.string.heatmap_cell_missing_desc, localizedPlatformName(series.agent)),
                    fontSize = 12.sp,
                    color = inkSub
                )
            } else {
                val measuredRow = pt.measuredRequests?.let {
                    stringResource(R.string.heatmap_row_measured) to stringResource(R.string.heatmap_cell_count, it)
                }
                val totalRow = pt.requests?.let {
                    stringResource(R.string.heatmap_row_total_req) to stringResource(R.string.heatmap_cell_count, it)
                }
                val inputRow = pt.inputTokens?.let {
                    val suffix = if (series.inputBasis == "includes_cache_read") stringResource(R.string.heatmap_row_incl_cache_suffix) else ""
                    stringResource(R.string.heatmap_row_input_tokens, suffix) to WorkbenchModels.formatTokensCompact(it)
                }
                val cachedRow = pt.cachedInputTokens?.let {
                    stringResource(R.string.heatmap_row_cached_tokens) to WorkbenchModels.formatTokensCompact(it)
                }
                val outputRow = pt.outputTokens?.let {
                    stringResource(R.string.heatmap_row_output_tokens) to WorkbenchModels.formatTokensCompact(it)
                }
                val rows = listOfNotNull(measuredRow, totalRow, inputRow, cachedRow, outputRow)
                if (rows.isEmpty()) {
                    Text(stringResource(R.string.heatmap_cell_empty_date), fontSize = 12.sp, color = inkSub)
                } else {
                    rows.forEach { (k, v) ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(k, fontSize = 12.sp, color = inkSub, modifier = Modifier.weight(1f))
                            Text(v, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = inkMain)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun localizedWeekdayHeaders(): List<String> = listOf(
    stringResource(R.string.weekday_short_mon),
    stringResource(R.string.weekday_short_tue),
    stringResource(R.string.weekday_short_wed),
    stringResource(R.string.weekday_short_thu),
    stringResource(R.string.weekday_short_fri),
    stringResource(R.string.weekday_short_sat),
    stringResource(R.string.weekday_short_sun)
)

@Composable
internal fun localizedWeekdayLabel(dayOfWeek: java.time.DayOfWeek): String = when (dayOfWeek) {
    java.time.DayOfWeek.MONDAY -> stringResource(R.string.weekday_mon)
    java.time.DayOfWeek.TUESDAY -> stringResource(R.string.weekday_tue)
    java.time.DayOfWeek.WEDNESDAY -> stringResource(R.string.weekday_wed)
    java.time.DayOfWeek.THURSDAY -> stringResource(R.string.weekday_thu)
    java.time.DayOfWeek.FRIDAY -> stringResource(R.string.weekday_fri)
    java.time.DayOfWeek.SATURDAY -> stringResource(R.string.weekday_sat)
    java.time.DayOfWeek.SUNDAY -> stringResource(R.string.weekday_sun)
}

@Composable
internal fun localizedHeatmapStatusLabel(status: String): String = when (status) {
    "available" -> stringResource(R.string.heatmap_status_ready)
    "collecting" -> stringResource(R.string.heatmap_status_collecting_dots)
    "stale" -> stringResource(R.string.heatmap_status_stale)
    "unsupported" -> stringResource(R.string.heatmap_status_unsupported)
    else -> stringResource(R.string.heatmap_status_unavailable)
}

@Composable
internal fun localizedHeatmapCoverageLabel(coverage: String): String = when (coverage) {
    "local_measurements" -> stringResource(R.string.heatmap_cov_local)
    "source_days" -> stringResource(R.string.heatmap_cov_source_days)
    else -> stringResource(R.string.heatmap_cov_none)
}

@Composable
internal fun localizedHeatmapInputBasisLabel(basis: String): String = when (basis) {
    "includes_cache_read" -> stringResource(R.string.heatmap_basis_incl_cache)
    "as_reported" -> stringResource(R.string.heatmap_basis_as_reported)
    else -> stringResource(R.string.heatmap_basis_unspecified)
}

@Composable
internal fun localizedRecapRangeLabel(from: String, to: String, timeZone: String): String {
    val cleanFrom = from.trim()
    val cleanTo = to.trim()
    val tz = when (timeZone.trim()) {
        "", "Asia/Shanghai", "Asia/Chongqing", "PRC" -> stringResource(R.string.recap_tz_beijing)
        else -> timeZone.trim()
    }
    return when {
        cleanFrom.isEmpty() && cleanTo.isEmpty() -> ""
        cleanFrom == cleanTo || cleanTo.isEmpty() -> "$cleanFrom · $tz"
        else -> "$cleanFrom ~ $cleanTo · $tz"
    }
}
