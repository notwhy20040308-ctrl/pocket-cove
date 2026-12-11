package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.time.Duration
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun TelemetryStepsTabContent(
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    selectedAgentScope: String,
    loading: Boolean,
    loadingMore: Boolean,
    error: String?,
    night: Boolean,
    palette: String,
    onLoadMoreSteps: () -> Unit
) {
    val theme = rememberUiSkinTokens(night, palette)
    val inkSub = theme.colors.inkSecondary
    val page = telemetry?.stepsPage

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        when {
            loading && page == null -> {
                HubGroupCard(night = night, theme = theme) {
                    Text(stringResource(R.string.telemetry_calls_loading), fontSize = 12.sp, color = inkSub, modifier = Modifier.padding(14.dp))
                }
            }
            page == null -> {
                HubGroupCard(night = night, theme = theme) {
                    Text(
                        text = error ?: stringResource(R.string.telemetry_calls_empty_gateway),
                        fontSize = 12.sp,
                        color = if (error != null) theme.colors.warn else inkSub,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
            page.status == WorkbenchModels.ObservationStatus.UNSUPPORTED -> {
                HubGroupCard(night = night, theme = theme) {
                    Text(stringResource(R.string.telemetry_calls_unsupported), fontSize = 12.sp, color = inkSub, modifier = Modifier.padding(14.dp))
                }
            }
            else -> key(telemetry.sessionId, selectedAgentScope) {
                CallRangeList(
                    page = page,
                    rangeSummaries = telemetry.rangeSummaries,
                    overview = telemetry.overview,
                    night = night,
                    palette = palette,
                    theme = theme,
                    loading = loading,
                    loadingMore = loadingMore,
                    onLoadMore = onLoadMoreSteps
                )
            }
        }
    }
}

@Composable
private fun CallRangeList(
    page: SessionTelemetryModels.TelemetryStepsPage,
    rangeSummaries: SessionTelemetryModels.TelemetryRangeSummaries?,
    overview: WorkbenchModels.SessionContextSnapshot?,
    night: Boolean,
    palette: String,
    theme: UiSkinTokens,
    loading: Boolean,
    loadingMore: Boolean,
    onLoadMore: () -> Unit
) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val clock by produceState(ZonedDateTime.now(), visible) {
        while (visible) {
            val now = ZonedDateTime.now()
            value = now
            val tomorrow = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            delay(Duration.between(now, tomorrow).toMillis().coerceAtLeast(1))
        }
    }
    val today = clock.toLocalDate()
    val days = remember(page.items, clock.zone) { groupCallDays(page.items, clock.zone) }
    var picked by rememberSaveable { mutableStateOf<TelemetryCallRange?>(null) }
    val range = picked ?: defaultCallRange(days, today, rangeSummaries)
    val inRange = remember(days, range, today) { days.inRange(range, today) }
    val choices = remember(inRange) { callSourceChoices(inRange) }
    var origin by rememberSaveable(range) { mutableStateOf(CallOrigin.ALL) }
    var childId by rememberSaveable(range) { mutableStateOf<String?>(null) }
    val selected = choices.find { it.origin == origin && it.agentId == childId } ?: choices.firstOrNull()
    val sourceFilterActive = selected != null && selected.origin != CallOrigin.ALL
    val groups = remember(inRange, selected) { inRange.fromSource(selected) }
    val partial = remember(page, days, range, today) { page.isPartialRange(days, range, today) }
    val resolvedSummary = remember(range, rangeSummaries, overview, page, groups, sourceFilterActive, partial) {
        resolveRangeSummary(
            range = range,
            serverSummaries = rangeSummaries,
            overview = overview,
            page = page,
            loadedGroups = groups,
            sourceFilterActive = sourceFilterActive,
            partialLoaded = partial
        )
    }
    val loadedInRangeCount = remember(groups) { groups.sumOf { it.steps.size } }
    val cursor = page.loadCursor

    val rangeOptions = TelemetryCallRange.entries.map { option ->
        TelemetrySegmentOption(key = option.name, label = option.localizedLabel())
    }
    val shape = theme.shapes.chip
    val summaryShape = RoundedCornerShape(if (theme.capabilities.floatingChrome) 11.dp else 6.dp)

    val hasMoreDetails = partial && !cursor.isNullOrBlank()
    var hideToday by rememberSaveable(today.toEpochDay()) { mutableStateOf(false) }
    var expandedDates by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val listState = key(range, selected?.origin, selected?.agentId) { rememberLazyListState() }
    var query by rememberSaveable(range, selected?.origin, selected?.agentId) { mutableStateOf("") }
    val visibleGroups = remember(groups, query) { groups.filterTelemetryCalls(query) }
    val matchedCount = remember(visibleGroups) { visibleGroups.sumOf { it.steps.size } }
    val showJump by remember(listState) { derivedStateOf { shouldShowCallStatisticsJump(listState.firstVisibleItemIndex) } }
    val defaultCallTitle = stringResource(R.string.telemetry_calls_default_title)
    val fastScrollRows = buildList {
        visibleGroups.forEach { group ->
            val dayKey = group.date?.toString() ?: "unknown"
            val isToday = group.date == today
            val expanded = query.isNotBlank() || if (isToday) !hideToday else dayKey in expandedDates
            add(FastScrollPreview(group.localizedLabel(today), stringResource(R.string.telemetry_calls_fastscroll_count, group.steps.size), ""))
            if (expanded) {
                group.steps.forEach { step ->
                    val timeText = step.createdAt.take(16).replace('T', ' ').takeLast(11)
                    val title = step.modelLabel.ifBlank { step.modelId }.ifBlank { defaultCallTitle }
                    add(FastScrollPreview("#${step.stepIndex}", title, timeText))
                }
            }
        }
    }
    val scrollScope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = if (visibleGroups.isEmpty()) 14.dp else 54.dp)
        ) {
            item(key = "range-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetrySlidingSegmentedControl(
                            options = rangeOptions,
                            selectedIndex = TelemetryCallRange.entries.indexOf(range),
                            onSelect = { idx -> picked = TelemetryCallRange.entries[idx] },
                            night = night,
                            theme = theme,
                            fillMaxWidth = false,
                            horizontalPadding = 12.dp,
                            verticalPadding = 5.5.dp
                        )
                        if (selected != null) {
                            var showSources by remember { mutableStateOf(false) }
                            val selectedSourceText = if (selected.origin == CallOrigin.ALL) {
                                stringResource(R.string.telemetry_calls_all_sources)
                            } else {
                                selected.localizedLabel()
                            }
                            Box {
                                Text(
                                    text = "$selectedSourceText ▾",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(shape)
                                        .background(theme.colors.inkPrimary.copy(alpha = if (night) 0.08f else 0.06f))
                                        .border(0.75.dp, hubContainerBorderColor(night, theme), shape)
                                        .clickable(role = Role.Button) { showSources = true }
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                )
                                AdaptiveDropdownMenu(
                                    expanded = showSources,
                                    onDismissRequest = { showSources = false },
                                    night = night,
                                    palette = palette
                                ) {
                                    choices.forEach { choice ->
                                        AdaptiveDropdownMenuItem(
                                            label = choice.localizedLabel(),
                                            tint = theme.colors.inkPrimary,
                                            trailing = if (choice == selected) ({ Text("✓", color = theme.colors.inkPrimary) }) else null,
                                            onClick = {
                                                origin = choice.origin
                                                childId = choice.agentId
                                                showSources = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    CallRangeSummaryCard(
                        summary = resolvedSummary,
                        sourceFilterActive = sourceFilterActive,
                        night = night,
                        theme = theme
                    )

                    TelemetryCallsSearch(query, { query = it }, night, theme)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.telemetry_calls_section_title),
                            color = theme.colors.inkSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val detailCaption = when {
                            query.isNotBlank() -> stringResource(R.string.telemetry_calls_matched, matchedCount, loadedInRangeCount)
                            loadedInRangeCount == 0 && hasMoreDetails -> stringResource(R.string.telemetry_calls_unloaded_more)
                            hasMoreDetails -> stringResource(R.string.telemetry_calls_loaded_more, loadedInRangeCount)
                            else -> stringResource(R.string.telemetry_calls_loaded_all, loadedInRangeCount)
                        }
                        Text(
                            text = detailCaption,
                            color = theme.colors.inkSecondary.copy(alpha = 0.86f),
                            fontSize = 10.5.sp,
                            style = TabularNumStyle
                        )
                    }
                }
            }
            if (visibleGroups.isEmpty()) item {
                Text(
                    text = if (query.isNotBlank()) {
                        stringResource(R.string.telemetry_calls_no_match)
                    } else if (resolvedSummary.count > 0 && hasMoreDetails) {
                        stringResource(R.string.telemetry_calls_summary_unloaded, resolvedSummary.count)
                    } else {
                        stringResource(R.string.telemetry_calls_none_in_range)
                    },
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = theme.colors.inkSecondary,
                    fontSize = 12.sp
                )
            }
            visibleGroups.forEach { group ->
                val dayKey = group.date?.toString() ?: "unknown"
                val isToday = group.date == today
                val expanded = query.isNotBlank() || if (isToday) !hideToday else dayKey in expandedDates
                item(key = "day:$dayKey") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, enabled = query.isBlank()) {
                                if (isToday) hideToday = !hideToday
                                else expandedDates = ArrayList(if (expanded) expandedDates - dayKey else expandedDates + dayKey)
                            }
                            .padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(group.localizedLabel(today), color = theme.colors.inkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        val arrow = if (query.isNotBlank()) "" else if (expanded) "  ▴" else "  ▾"
                        Text(stringResource(R.string.telemetry_count_times, group.steps.size) + arrow, color = theme.colors.inkSecondary, fontSize = 12.sp, style = TabularNumStyle)
                    }
                }
                if (expanded) items(group.steps, key = { "step:${it.stepId}" }) { step ->
                    Column(Modifier.fillMaxWidth().background(theme.colors.cardBg.copy(alpha = 1f))) {
                        key(range, selected?.origin, selected?.agentId) {
                            CompactExpandableStepRow(step, night, theme)
                        }
                        HubInsetDivider(night = night, theme = theme, startInset = 14.dp, endInset = 14.dp)
                    }
                }
            }
            if (hasMoreDetails) item {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(summaryShape)
                        .background(theme.colors.insetBg)
                        .border(0.7.dp, hubContainerBorderColor(night, theme), summaryShape)
                        .clickable(role = Role.Button, enabled = !loading && !loadingMore, onClick = onLoadMore)
                        .padding(vertical = 10.dp, horizontal = 14.dp)
                ) {
                    Text(
                        text = stringResource(if (loadingMore) R.string.telemetry_calls_loading_older else R.string.telemetry_calls_load_older),
                        color = theme.colors.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        val showCallsRail by remember(listState, fastScrollRows.size) {
            derivedStateOf { listState.showOverflowFastScroller(fastScrollRows.size, minItems = 3) }
        }
        if (showCallsRail) {
            ListFastScroller(
                rowCount = fastScrollRows.size,
                description = stringResource(R.string.telemetry_calls_fastscroll_cd),
                previewAt = { position -> fastScrollRows.getOrNull(position) },
                listState = listState,
                hasHeaderRow = true,
                paper = !theme.capabilities.floatingChrome,
                night = night,
                palette = palette,
                ink = theme.colors.inkPrimary,
                secondary = theme.colors.inkSecondary,
                accent = theme.colors.accent,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 6.dp, bottom = 52.dp)
            )
        }
        ScrollJumpToTopCapsule(
            visible = showJump,
            night = night,
            theme = theme,
            onClick = { scrollScope.launch { listState.animateScrollToItem(0) } },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 8.dp)
        )
    }
}

@Composable
private fun CallRangeSummaryCard(
    summary: ResolvedRangeSummary,
    sourceFilterActive: Boolean,
    night: Boolean,
    theme: UiSkinTokens
) {
    val dividerCol = hubDividerColor(night, theme)
    val cardSurface = theme.colors.cardBg.copy(alpha = 1f)
    HubGroupCard(night = night, theme = theme) {
        AnimatedContent(
            targetState = summary,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
            label = "range_summary_card"
        ) { current ->
            val countFormatted = String.format(Locale.US, "%,d", current.count)
            val cacheTier = SessionTelemetryModels.classifyCacheTier(current.averageHitPct)
            val hitText = current.averageHitPct?.let { "${it.roundToInt()}%" } ?: "—"
            val hitColor = if (current.averageHitPct != null) {
                telemetryMetricInk(
                    tierColor(cacheTier, theme.colors.accent, theme.colors.inkPrimary, theme.colors.inkSecondary, live = theme.colors.live, warn = theme.colors.warn, danger = theme.colors.danger),
                    cardSurface,
                    theme.colors.inkPrimary
                )
            } else {
                theme.colors.inkSecondary
            }
            val durationText = SessionTelemetryModels.formatSummaryDuration(current.durationMs).ifBlank { "—" }
            val statusCaption = when {
                sourceFilterActive && current.isPartial -> stringResource(R.string.telemetry_calls_filtered_partial)
                current.source == SummaryAuthoritativeSource.OVERVIEW_FALLBACK -> stringResource(R.string.telemetry_calls_overview_fallback)
                else -> ""
            }
            val summaryCd = localizedRangeSummaryLine(current)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = summaryCd }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                // Layer 1: Top Primary KPI Strip (Call Count | Cache Hit % | Cumulative Duration)
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.weight(1.08f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(if (current.isPartial) R.string.telemetry_calls_loaded_label else R.string.telemetry_calls_count_label),
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = theme.colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = countFormatted,
                                fontSize = 17.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.colors.inkPrimary,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.alignByBaseline()
                            )
                            Text(
                                text = stringResource(R.string.telemetry_calls_count_unit),
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = theme.colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.alignByBaseline()
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(0.96f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.telemetry_calls_cache_hit_label),
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = theme.colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = hitText,
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = hitColor,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.weight(0.96f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.telemetry_calls_total_duration_label),
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = theme.colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = durationText,
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (current.durationMs != null) theme.colors.inkPrimary else theme.colors.inkSecondary,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Layer 2: Unified 4-Token Breakdown Grid (命中缓存 → 未命中缓存 → 输入总量 → 输出)
                if (current.tokens.hasAnyTokens) {
                    HorizontalDivider(color = dividerCol, thickness = 0.55.dp)
                    TelemetryTokenBreakdownGrid(
                        tokens = current.tokens,
                        night = night,
                        theme = theme,
                        compact = true,
                        showProportionBar = true
                    )
                }

                if (statusCaption.isNotEmpty()) {
                    Text(
                        text = statusCaption,
                        color = theme.colors.inkSecondary,
                        fontSize = 10.sp,
                        lineHeight = 13.sp
                    )
                }
            }
        }
    }
}

internal fun telemetryOnSelectedInk(night: Boolean): Color = if (night) Color(0xFFF4F8FF) else Color(0xFF0A1F1A)
