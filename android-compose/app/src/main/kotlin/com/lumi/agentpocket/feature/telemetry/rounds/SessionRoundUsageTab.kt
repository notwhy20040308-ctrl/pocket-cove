package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val ROUND_2D_CONTEXT_BAR_KEY = "round-2d-context-bar"
private const val ARCHIVED_ROUNDS_TOGGLE_KEY = "archived-rounds-toggle"

internal fun buildRoundLazyColumnKeys(has2DBar: Boolean, entryKeys: List<String>): List<String> =
    if (has2DBar) buildList(entryKeys.size + 1) {
        add(ROUND_2D_CONTEXT_BAR_KEY)
        addAll(entryKeys)
    } else {
        entryKeys
    }

@Composable
internal fun SessionRoundUsageTab(
    reading: RoundUsageReading,
    controller: SessionRoundUsageQueries,
    theme: UiSkinTokens,
    night: Boolean,
    palette: String,
    modifier: Modifier = Modifier,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot? = null
) {
    var allAgents by rememberSaveable(reading.session) { mutableStateOf(false) }
    var subagentRailOpen by rememberSaveable(reading.session) {
        mutableStateOf(reading.agent.agentId != MAIN_ROUND_AGENT)
    }
    LaunchedEffect(reading.agent.agentId) {
        if (reading.agent.agentId != MAIN_ROUND_AGENT) {
            subagentRailOpen = true
        }
    }
    DialogBackPressInterceptor(enabled = allAgents) { allAgents = false }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (allAgents) {
            AllRoundAgents(
                reading = reading,
                controller = controller,
                theme = theme,
                night = night,
                palette = palette,
                onBack = { allAgents = false },
                onSelect = { agent ->
                    subagentRailOpen = agent.agentId != MAIN_ROUND_AGENT
                    controller.selectAgent(agent)
                    allAgents = false
                }
            )
        } else {
            RoundScopeAgentSelector(
                reading = reading,
                subagentRailOpen = subagentRailOpen,
                onSubagentRailOpenChange = { subagentRailOpen = it },
                onOpenAllAgents = { allAgents = true },
                controller = controller,
                theme = theme,
                night = night
            )
            RoundFeedNotice(reading.rounds, theme)
            val pageKey = RoundPageKey(reading.session, RoundUsagePart.Rounds, reading.agent.agentId)
            val isMainScope = reading.agent.agentId == MAIN_ROUND_AGENT
            key(pageKey) {
                RoundRows(
                    feed = reading.rounds,
                    pageKey = pageKey,
                    controller = controller,
                    theme = theme,
                    night = night,
                    palette = palette,
                    telemetry = telemetry,
                    isMainScope = isMainScope,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun RoundRows(
    feed: RoundUsageFeed,
    pageKey: RoundPageKey,
    controller: SessionRoundUsageQueries,
    theme: UiSkinTokens,
    night: Boolean,
    palette: String,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    isMainScope: Boolean,
    modifier: Modifier
) {
    val page = feed.content
    if (page == null || page.rounds.isEmpty() && page.epochs.isEmpty() && page.next == null) {
        if (feed.status == RoundPageStatus.Ready) RoundEmpty(R.string.chat_round_no_rounds, theme)
        return
    }
    val breakdown = remember(page, telemetry, isMainScope) {
        buildCurrentWindowRoundBreakdown(page = page, telemetry = telemetry, isMainScope = isMainScope)
    }
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (theme.night == night) {
        theme
    } else {
        remember(provider, night, theme.palette) {
            provider.resolveTokens(night = night, palette = theme.palette)
        }
    }
    val breakdownPalette = remember(skinTokens) {
        resolveCurrentWindowBreakdownPalette(tokens = skinTokens)
    }
    val archivedEntries = remember(breakdown.archivedRounds, breakdown.archivedEpochs) {
        if (breakdown.archivedRounds.isEmpty()) emptyList()
        else roundListEntries(
            RoundUsagePage(
                revision = page.revision,
                next = null,
                rounds = breakdown.archivedRounds,
                epochs = breakdown.archivedEpochs
            )
        )
    }
    val hasOverview = breakdown.activeTurns.isNotEmpty() || breakdown.currentOccupiedTokens > 0L
    if (!hasOverview && archivedEntries.isEmpty() && page.next == null) {
        if (feed.status == RoundPageStatus.Ready) RoundEmpty(R.string.chat_round_no_rounds, theme)
        return
    }

    var expandState by remember(pageKey) {
        mutableStateOf(RoundBreakdownExpandState(expandedKeys = controller.position(pageKey).expanded))
    }
    var archivedExpanded by rememberSaveable(pageKey.toString()) { mutableStateOf(false) }

    val rowKeys = remember(hasOverview, breakdown, archivedExpanded, archivedEntries) {
        buildList {
            if (hasOverview) add(ROUND_2D_CONTEXT_BAR_KEY)
            if (breakdown.baseTokens > 0L) add(CURRENT_WINDOW_BASE_KEY)
            breakdown.activeTurns.forEach { add(it.round.key) }
            if (breakdown.unattributedBufferTokens > 0L) add(CURRENT_WINDOW_BUFFER_KEY)
            if (breakdown.archivedRounds.isNotEmpty()) {
                add(ARCHIVED_ROUNDS_TOGGLE_KEY)
                if (archivedExpanded) {
                    archivedEntries.forEach { add("archived:${it.key}") }
                }
            }
        }
    }
    val fastScrollPreviews = rememberRoundFastScrollPreviews(
        hasOverview = hasOverview,
        breakdown = breakdown,
        archivedExpanded = archivedExpanded,
        archivedEntries = archivedEntries
    )

    val scroll = rememberRoundListState(pageKey, rowKeys, controller, expandState.expandedKeys)
    val showRail by remember(scroll, rowKeys.size) {
        derivedStateOf { scroll.showOverflowFastScroller(rowKeys.size, minItems = 3) }
    }
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReduceMotion.current

    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = scroll,
            modifier = Modifier.fillMaxSize().testTag("round-usage-list"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(end = if (showRail) 12.dp else 0.dp, bottom = 12.dp)
        ) {
            if (hasOverview) {
                item(key = ROUND_2D_CONTEXT_BAR_KEY) {
                    CurrentWindowOverviewCard(
                        breakdown = breakdown,
                        palette = breakdownPalette,
                        selectedKey = expandState.selectedSegmentKey,
                        onSelectSegment = { segKey ->
                            val (nextState, targetKey) = selectRoundBarSegmentState(expandState, segKey)
                            expandState = nextState
                            if (targetKey != null) {
                                val targetIndex = rowKeys.indexOf(targetKey)
                                if (targetIndex >= 0) {
                                    scope.launch {
                                        if (reduceMotion) scroll.scrollToItem(targetIndex)
                                        else scroll.animateScrollToItem(targetIndex)
                                    }
                                }
                            }
                        },
                        theme = theme,
                        night = night
                    )
                }
            }

            if (breakdown.baseTokens > 0L) {
                item(key = CURRENT_WINDOW_BASE_KEY) {
                    CurrentWindowBaseCard(
                        breakdown = breakdown,
                        baseColor = breakdownPalette.baseColor,
                        trackColor = breakdownPalette.trackBg,
                        expanded = CURRENT_WINDOW_BASE_KEY in expandState.expandedKeys,
                        highlighted = expandState.selectedSegmentKey == "base",
                        theme = theme,
                        night = night,
                        onToggle = {
                            expandState = toggleRoundExpandedState(
                                state = expandState,
                                itemKey = CURRENT_WINDOW_BASE_KEY,
                                segmentKey = "base"
                            )
                        }
                    )
                }
            }

            items(breakdown.activeTurns, key = { it.round.key }) { turn ->
                val opened = turn.round.key in expandState.expandedKeys
                val highlighted = expandState.selectedSegmentKey == turn.round.key
                RoundUsageCard(
                    round = turn.round,
                    expanded = opened,
                    highlighted = highlighted,
                    isOddTurn = isRoundOddTurn(turn.round.ordinal),
                    theme = theme,
                    night = night,
                    windowTurn = turn,
                    turnSwatchColor = breakdownPalette.turnColor(turn.colorIndex),
                    trackColor = breakdownPalette.trackBg
                ) {
                    expandState = toggleRoundExpandedState(
                        state = expandState,
                        itemKey = turn.round.key,
                        segmentKey = turn.round.key
                    )
                }
            }

            if (breakdown.unattributedBufferTokens > 0L) {
                item(key = CURRENT_WINDOW_BUFFER_KEY) {
                    CurrentWindowBufferCard(
                        tokens = breakdown.unattributedBufferTokens,
                        percent = breakdown.unattributedBufferPercentOfWindow,
                        bufferColor = breakdownPalette.bufferColor,
                        trackColor = breakdownPalette.trackBg,
                        expanded = CURRENT_WINDOW_BUFFER_KEY in expandState.expandedKeys,
                        highlighted = expandState.selectedSegmentKey == "buffer",
                        theme = theme,
                        night = night,
                        onToggle = {
                            expandState = toggleRoundExpandedState(
                                state = expandState,
                                itemKey = CURRENT_WINDOW_BUFFER_KEY,
                                segmentKey = "buffer"
                            )
                        }
                    )
                }
            }

            if (breakdown.archivedRounds.isNotEmpty()) {
                item(key = ARCHIVED_ROUNDS_TOGGLE_KEY) {
                    ArchivedRoundsToggleRow(
                        count = breakdown.archivedRounds.size,
                        expanded = archivedExpanded,
                        theme = theme,
                        night = night,
                        onToggle = { archivedExpanded = !archivedExpanded }
                    )
                }
                if (archivedExpanded) {
                    items(archivedEntries, key = { "archived:${it.key}" }) { row ->
                        val round = row.round
                        if (round != null) {
                            val opened = round.key in expandState.expandedKeys
                            RoundUsageCard(
                                round = round,
                                expanded = opened,
                                highlighted = false,
                                isOddTurn = isRoundOddTurn(round.ordinal),
                                theme = theme,
                                night = night,
                                archivedBadge = true
                            ) {
                                expandState = toggleRoundExpandedState(
                                    state = expandState,
                                    itemKey = round.key,
                                    segmentKey = null
                                )
                            }
                        } else {
                            row.epoch?.let { RoundEpochMark(it, theme, night) }
                        }
                    }
                }
            }

            if (page.next != null) item(key = "more-rounds") {
                RoundMoreButton(R.string.chat_round_more_rounds, feed.loading, theme) { controller.loadMore(RoundUsagePart.Rounds) }
            }
        }

        if (showRail && fastScrollPreviews.isNotEmpty()) {
            ListFastScroller(
                rowCount = fastScrollPreviews.size,
                description = stringResource(R.string.chat_round_scroll_rounds),
                previewAt = { index -> fastScrollPreviews.getOrNull(index) },
                listState = scroll,
                hasHeaderRow = false,
                paper = !skinTokens.capabilities.floatingChrome,
                night = night,
                palette = palette,
                ink = theme.colors.inkPrimary,
                secondary = theme.colors.inkSecondary,
                accent = theme.colors.accent,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
internal fun rememberRoundListState(
    key: RoundPageKey,
    rowKeys: List<String>,
    controller: SessionRoundUsageQueries,
    expanded: Set<String> = emptySet()
): LazyListState {
    val saved = remember(key) { controller.position(key) }
    val index = rowKeys.indexOf(saved.rowKey).takeIf { it >= 0 }
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = index ?: saved.index.coerceIn(0, rowKeys.lastIndex.coerceAtLeast(0)),
        initialFirstVisibleItemScrollOffset = if (index != null) saved.offset else 0
    )
    val currentKeys by rememberUpdatedState(rowKeys)
    val currentExpanded by rememberUpdatedState(expanded)
    fun position(): RoundReadingPosition? {
        val first = list.firstVisibleItemIndex
        val firstKey = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }?.key as? String
        return firstKey?.takeIf { it in currentKeys }?.let {
            RoundReadingPosition(it, first, list.firstVisibleItemScrollOffset, currentExpanded)
        }
    }
    LaunchedEffect(list, key) {
        snapshotFlow { if (list.isScrollInProgress) null else position() }.collect { value ->
            if (value != null) controller.savePosition(key, value)
        }
    }
    DisposableEffect(list, key) {
        onDispose { position()?.let { controller.savePosition(key, it) } }
    }
    return list
}
