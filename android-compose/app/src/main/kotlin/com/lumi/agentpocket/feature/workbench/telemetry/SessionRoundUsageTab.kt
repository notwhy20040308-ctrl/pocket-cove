package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun SessionRoundUsageTab(
    reading: RoundUsageReading,
    controller: SessionRoundUsageQueries,
    theme: AdaptiveSheetTokens,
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
            AllRoundAgents(reading, controller, theme, night, palette, onBack = { allAgents = false },
                onSelect = { agent ->
                    subagentRailOpen = agent.agentId != MAIN_ROUND_AGENT
                    controller.selectAgent(agent)
                    allAgents = false
                })
        } else {
            val agents = reading.agents.content?.agents.orEmpty()
            val subagents = remember(agents) { agents.filter { it.kind == "subagent" } }
            val hasMoreAgents = reading.agents.content?.next != null
            val hasSubagents = subagents.isNotEmpty() || hasMoreAgents || reading.agent.agentId != MAIN_ROUND_AGENT

            if (hasSubagents) {
                val recent = remember(agents) { recentRoundAgents(agents) }
                val railSubagents = remember(recent, subagents, reading.agent) {
                    buildList {
                        if (reading.agent.agentId != MAIN_ROUND_AGENT) add(reading.agent)
                        addAll(recent)
                        addAll(subagents)
                    }.distinctBy { it.agentId }
                }
                val mainLabel = stringResource(R.string.chat_round_main)
                val subLabel = stringResource(R.string.chat_round_scope_subagents)
                val subBadge = when {
                    subagents.isNotEmpty() && hasMoreAgents -> "${subagents.size}+"
                    subagents.isNotEmpty() -> "${subagents.size}"
                    else -> ""
                }
                val scopeOptions = remember(mainLabel, subLabel, subBadge) {
                    listOf(
                        TelemetrySegmentOption("scope_main", mainLabel),
                        TelemetrySegmentOption("scope_subagents", subLabel, badge = subBadge)
                    )
                }
                val isSubagentScope = subagentRailOpen || reading.agent.agentId != MAIN_ROUND_AGENT
                TelemetrySlidingSegmentedControl(
                    options = scopeOptions,
                    selectedIndex = if (isSubagentScope) 1 else 0,
                    onSelect = { idx ->
                        if (idx == 0) {
                            subagentRailOpen = false
                            if (reading.agent.agentId != MAIN_ROUND_AGENT) {
                                controller.selectAgent(mainRoundAgent)
                            }
                        } else {
                            subagentRailOpen = true
                            if (reading.agent.agentId == MAIN_ROUND_AGENT) {
                                val preferred = recent.firstOrNull() ?: subagents.firstOrNull()
                                if (preferred != null) {
                                    controller.selectAgent(preferred)
                                } else {
                                    allAgents = true
                                }
                            }
                        }
                    },
                    night = night,
                    theme = theme,
                    fillMaxWidth = true,
                    horizontalPadding = 8.dp,
                    verticalPadding = 7.dp
                )

                // Zero-overlap horizontal scrollable subagent pill rail with trailing fade edge
                if (isSubagentScope) {
                    val railState = rememberLazyListState()
                    val showEndFade by remember { derivedStateOf { railState.canScrollForward } }
                    val fadeBg = if (theme.paper) JournalPaper.page(night) else theme.cardBg.copy(alpha = 1f)
                    LazyRow(
                        state = railState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clipToBounds()
                            .drawWithContent {
                                drawContent()
                                if (showEndFade) {
                                    val fadeW = 24.dp.toPx()
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(Color.Transparent, fadeBg),
                                            startX = (size.width - fadeW).coerceAtLeast(0f),
                                            endX = size.width
                                        )
                                    )
                                }
                            },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item(key = "all-subagents-btn") {
                            val pillShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .clickable(role = Role.Button) { allAgents = true }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .heightIn(min = 32.dp)
                                        .clip(pillShape)
                                        .background(theme.accent.copy(alpha = if (night) 0.16f else 0.10f))
                                        .border(0.75.dp, theme.accent.copy(alpha = 0.35f), pillShape)
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.chat_round_all_agents),
                                        color = theme.accent,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        items(railSubagents, key = { it.agentId }) { agent ->
                            RoundAgentChip(
                                agent = agent,
                                selected = agent.agentId == reading.agent.agentId,
                                theme = theme,
                                night = night
                            ) { controller.selectAgent(agent) }
                        }
                    }
                }
            }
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
private fun RoundAgentChip(
    agent: RoundAgent,
    selected: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    onClick: () -> Unit
) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val bg = if (selected) theme.insetBg else theme.pillIdleBg
    val borderCol = if (selected) theme.accent.copy(alpha = if (night) 0.52f else 0.44f) else hubContainerBorderColor(night, theme)
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 156.dp)
                .heightIn(min = 32.dp)
                .clip(shape)
                .background(bg)
                .border(if (selected) 1.dp else 0.6.dp, borderCol, shape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = roundAgentLabel(agent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (selected) theme.inkMain else theme.inkSub,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

@Composable
private fun AllRoundAgents(
    reading: RoundUsageReading,
    controller: SessionRoundUsageQueries,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    palette: String,
    onBack: () -> Unit,
    onSelect: (RoundAgent) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(44.dp).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_round_agents_back),
                Modifier.size(19.dp), tint = theme.inkMain)
        }
        Text(stringResource(R.string.chat_round_all_agents), color = theme.inkMain,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
    val feed = reading.agents
    RoundFeedNotice(feed, theme)
    val agents = feed.content?.agents.orEmpty().filter { it.kind == "subagent" }
    if (agents.isEmpty() && feed.content?.next == null) {
        if (feed.status == RoundPageStatus.Ready) RoundEmpty(R.string.chat_round_no_agents, theme)
        return
    }
    val pageKey = RoundPageKey(reading.session, RoundUsagePart.Agents, MAIN_ROUND_AGENT)
    val agentKeys = remember(agents) { agents.map { it.agentId } }
    val scroll = rememberRoundListState(pageKey, agentKeys, controller)
    val hasRail by remember(scroll, agents.size) { derivedStateOf { scroll.showOverflowFastScroller(agents.size, minItems = 2) } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = scroll,
            modifier = Modifier.fillMaxSize().testTag("round-agents-list"),
            contentPadding = PaddingValues(start = 2.dp, end = 38.dp, bottom = 12.dp)
        ) {
            items(agents, key = { it.agentId }) { agent ->
                val selected = agent.agentId == reading.agent.agentId
                Text(
                    text = roundAgentLabel(agent), color = if (selected) theme.inkMain else theme.inkSub,
                    fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.fillMaxWidth()
                        .selectable(selected, role = Role.RadioButton) { onSelect(agent) }
                        .padding(vertical = 13.dp, horizontal = 10.dp)
                )
                HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.5.dp)
            }
            if (feed.content?.next != null) item(key = "more-agents") {
                RoundMoreButton(R.string.chat_round_more_agents, feed.loading, theme) { controller.loadMore(RoundUsagePart.Agents) }
            }
        }
        val mainLabel = stringResource(R.string.chat_round_main)
        if (hasRail && agents.isNotEmpty()) ListFastScroller(
            rowCount = agents.size,
            description = stringResource(R.string.chat_round_scroll_agents),
            previewAt = { index -> agents.getOrNull(index)?.let {
                FastScrollPreview("${index + 1}", if (it.kind == "main") mainLabel else it.label.ifBlank { it.agentId })
            } },
            listState = scroll,
            hasHeaderRow = false,
            paper = theme.paper,
            night = night,
            palette = palette,
            ink = theme.inkMain,
            secondary = theme.inkSub,
            accent = theme.accent,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun roundAgentLabel(agent: RoundAgent) =
    if (agent.kind == "main") stringResource(R.string.chat_round_main) else agent.label.ifBlank { agent.agentId }

private data class RoundListEntry(val key: String, val round: UsageRound? = null, val epoch: RoundEpoch? = null)

private fun roundListEntries(page: RoundUsagePage): List<RoundListEntry> {
    val epochs = page.epochs.associateBy { it.epochId }
    val boundaries = mutableSetOf<String>()
    val withRows = page.rounds.mapTo(mutableSetOf()) { it.epochId }
    fun RoundEpoch.isCompaction() = startedAt != null || inheritedTokens != null
    fun time(value: String?) = value?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val newestRound = page.rounds.firstOrNull()?.let { time(it.lastActiveAt) }
    return buildList {
        page.epochs.filter { epoch ->
            val startedAt = time(epoch.startedAt)
            epoch.epochId !in withRows && epoch.isCompaction() &&
                (page.rounds.isEmpty() || (newestRound != null && startedAt != null && startedAt > newestRound))
        }.sortedByDescending { time(it.startedAt) }.forEach { epoch ->
            add(RoundListEntry("epoch:${epoch.epochId}", epoch = epoch))
        }
        var previousEpoch: String? = null
        for (round in page.rounds) {
            if (previousEpoch != null && previousEpoch != round.epochId && boundaries.add(previousEpoch)) {
                val epoch = epochs[previousEpoch] ?: RoundEpoch(previousEpoch)
                add(RoundListEntry("epoch:${epoch.epochId}", epoch = epoch))
            }
            add(RoundListEntry(round.key, round = round))
            previousEpoch = round.epochId
        }
        val oldestVisible = previousEpoch?.let(epochs::get)
        if (oldestVisible != null && oldestVisible.isCompaction() && (page.next == null || page.rounds.last().ordinal == 1)) {
            add(RoundListEntry("epoch:${oldestVisible.epochId}", epoch = oldestVisible))
        }
    }
}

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
private fun RoundRows(
    feed: RoundUsageFeed,
    pageKey: RoundPageKey,
    controller: SessionRoundUsageQueries,
    theme: AdaptiveSheetTokens,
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
    val breakdownPalette = remember(theme.paper, night) {
        resolveCurrentWindowBreakdownPalette(paper = theme.paper, night = night)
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
    val context = LocalContext.current
    val overviewTitle = stringResource(
        if (breakdown.isMainScope) R.string.chat_round_current_window_title
        else R.string.chat_round_subagent_usage_title
    )
    val baseShort = stringResource(R.string.chat_round_base_short)
    val baseTitle = stringResource(R.string.chat_round_base_title)
    val bufferShort = stringResource(R.string.chat_round_buffer_short)
    val bufferTitle = stringResource(R.string.chat_round_buffer_title)
    val noTitleText = stringResource(R.string.chat_round_no_title)
    val pendingShort = stringResource(R.string.chat_round_pending_short)
    val archivedBadgeText = stringResource(R.string.chat_round_archived_badge)
    val compactionLabel = stringResource(R.string.chat_round_compaction)
    val fastScrollPreviews = remember(
        hasOverview, breakdown, archivedExpanded, archivedEntries,
        overviewTitle, baseShort, baseTitle, bufferShort, bufferTitle,
        noTitleText, pendingShort, archivedBadgeText, compactionLabel, context
    ) {
        buildList<FastScrollPreview> {
            if (hasOverview) {
                add(
                    FastScrollPreview(
                        position = "100%",
                        title = overviewTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.currentOccupiedTokens)
                    )
                )
            }
            if (breakdown.baseTokens > 0L) {
                add(
                    FastScrollPreview(
                        position = baseShort,
                        title = baseTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.baseTokens)
                    )
                )
            }
            breakdown.activeTurns.forEach { turn ->
                val totalDetail = if (turn.pendingDispatch) {
                    pendingShort
                } else {
                    val compact = WorkbenchModels.formatTokensCompact(turn.windowTokens)
                    if (turn.basis == RoundCategoryBasis.ESTIMATED) "≈$compact" else compact
                }
                add(
                    FastScrollPreview(
                        position = "#${context.getString(R.string.chat_round_round_number, turn.round.ordinal)}",
                        title = turn.round.title.ifBlank { noTitleText },
                        detail = totalDetail
                    )
                )
            }
            if (breakdown.unattributedBufferTokens > 0L) {
                add(
                    FastScrollPreview(
                        position = bufferShort,
                        title = bufferTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.unattributedBufferTokens)
                    )
                )
            }
            if (breakdown.archivedRounds.isNotEmpty()) {
                add(
                    FastScrollPreview(
                        position = archivedBadgeText,
                        title = context.getString(R.string.chat_round_archived_header, breakdown.archivedRounds.size)
                    )
                )
                if (archivedExpanded) {
                    archivedEntries.forEach { entry ->
                        val round = entry.round
                        if (round != null) {
                            val shares = extractRoundCategoryShares(round)
                            val partialFmt: (String) -> String = { v -> context.getString(R.string.chat_round_partial_value, v) }
                            add(
                                FastScrollPreview(
                                    position = "#${context.getString(R.string.chat_round_round_number, round.ordinal)}",
                                    title = round.title.ifBlank { noTitleText },
                                    detail = formatRoundCategoryMetric(shares.totalTokens, shares.combinedBasis, partialFmt)
                                )
                            )
                        } else {
                            add(FastScrollPreview(position = archivedBadgeText, title = compactionLabel))
                        }
                    }
                }
            }
        }
    }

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
                paper = theme.paper,
                night = night,
                palette = palette,
                ink = theme.inkMain,
                secondary = theme.inkSub,
                accent = theme.accent,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentWindowOverviewCard(
    breakdown: CurrentWindowRoundBreakdown,
    palette: CurrentWindowBreakdownPalette,
    selectedKey: String?,
    onSelectSegment: (String) -> Unit,
    theme: AdaptiveSheetTokens,
    night: Boolean
) {
    val barShape = if (theme.paper) RoundedCornerShape(5.dp) else ContinuousRoundedRectangle(7.dp)
    val totalStr = WorkbenchModels.formatTokensCompact(breakdown.currentOccupiedTokens)
    val headlineStr = when {
        breakdown.contextWindowTokens != null && breakdown.windowUsedPercent != null -> stringResource(
            R.string.chat_round_window_total_of_limit,
            totalStr,
            WorkbenchModels.formatTokensCompact(breakdown.contextWindowTokens),
            String.format(Locale.US, "%.1f%%", breakdown.windowUsedPercent)
        )
        else -> stringResource(R.string.chat_round_window_total_only, totalStr)
    }

    val barMetrics = computeWindowOccupancyBarMetrics(
        usedTokens = breakdown.currentOccupiedTokens,
        windowTokens = breakdown.contextWindowTokens
    )
    val usedRatio = barMetrics?.usedRatio ?: 1f
    val trackBorder = if (theme.paper) JournalPaper.rule(night) else theme.inkSub.copy(alpha = if (night) 0.24f else 0.18f)
    val hatchColor = if (theme.paper) JournalPaper.rule(night).copy(alpha = 0.45f) else theme.inkSub.copy(alpha = if (night) 0.12f else 0.09f)

    HubGroupCard(night = night, theme = theme) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(
                            if (breakdown.isMainScope) R.string.chat_round_current_window_title
                            else R.string.chat_round_subagent_usage_title
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = headlineStr,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = theme.inkMain,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = stringResource(
                        if (breakdown.isMainScope) R.string.chat_round_dispatch_receipt_note
                        else R.string.chat_round_subagent_scope_note
                    ),
                    fontSize = 10.5.sp,
                    color = theme.inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // True-to-window-limit stacked bar wrapped in a generous 44dp touch target (colored occupied on left, unused headroom on right)
            if (breakdown.barSegments.isNotEmpty()) {
                val barDesc = stringResource(R.string.chat_round_stacked_bar_desc)
                val barGapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
                val minHairlinePx = with(androidx.compose.ui.platform.LocalDensity.current) { 1.5.dp.toPx() }
                val hatchStepPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
                val hatchStrokePx = with(androidx.compose.ui.platform.LocalDensity.current) { 0.85.dp.toPx() }
                var barWidthPx by remember { mutableFloatStateOf(0f) }
                val latestSegments by rememberUpdatedState(breakdown.barSegments)
                val latestUsedRatio by rememberUpdatedState(usedRatio)
                val latestSelectedKey by rememberUpdatedState(selectedKey)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .semantics { contentDescription = barDesc }
                        .onSizeChanged { barWidthPx = it.width.toFloat() }
                        .pointerInput(Unit) {
                            detectTapGestures { tapOffset ->
                                val segs = latestSegments
                                val w = barWidthPx
                                if (segs.isEmpty() || w <= 0f) return@detectTapGestures
                                val occupiedW = (w * latestUsedRatio).coerceIn(minHairlinePx, w)
                                val x = tapOffset.x.coerceIn(0f, w)
                                if (x > occupiedW) {
                                    // Tapping unused headroom clears active segment highlight
                                    latestSelectedKey?.let { onSelectSegment(it) }
                                    return@detectTapGestures
                                }
                                var cursor = 0f
                                var hitKey = segs.last().key
                                for (idx in segs.indices) {
                                    val segW = (segs[idx].shareFraction * occupiedW).coerceAtLeast(minHairlinePx)
                                    val end = if (idx == segs.lastIndex) occupiedW else (cursor + segW)
                                    if (x <= end) {
                                        hitKey = segs[idx].key
                                        break
                                    }
                                    cursor = end
                                }
                                onSelectSegment(hitKey)
                            }
                        }
                ) {
                    androidx.compose.foundation.Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(barShape)
                            .background(palette.trackBg)
                            .border(0.75.dp, trackBorder, barShape)
                    ) {
                        val occupiedW = (size.width * usedRatio).coerceIn(
                            if (usedRatio > 0f) minHairlinePx else 0f,
                            size.width
                        )
                        // Subtle diagonal micro-hatch over unused headroom
                        if (occupiedW < size.width - 2f) {
                            var hx = occupiedW - size.height
                            while (hx < size.width + size.height) {
                                val x1 = hx.coerceAtLeast(occupiedW)
                                val y1 = if (hx < occupiedW) (occupiedW - hx) else 0f
                                val x2 = (hx + size.height).coerceAtMost(size.width)
                                val y2 = size.height - ((hx + size.height - x2).coerceAtLeast(0f))
                                if (x2 > x1) {
                                    drawLine(
                                        color = hatchColor,
                                        start = androidx.compose.ui.geometry.Offset(x1, y1),
                                        end = androidx.compose.ui.geometry.Offset(x2, y2),
                                        strokeWidth = hatchStrokePx
                                    )
                                }
                                hx += hatchStepPx
                            }
                        }
                        val segs = breakdown.barSegments
                        val effectiveGap = if (occupiedW > segs.size * (minHairlinePx + barGapPx)) barGapPx else 0f
                        val totalGap = effectiveGap * (segs.size - 1).coerceAtLeast(0)
                        val availW = (occupiedW - totalGap).coerceAtLeast(1f)
                        var cursor = 0f
                        segs.forEachIndexed { idx, seg ->
                            val segColor = when (seg.kind) {
                                CurrentWindowSegmentKind.BASE -> palette.baseColor
                                CurrentWindowSegmentKind.TURN -> palette.turnColor(seg.colorIndex)
                                CurrentWindowSegmentKind.BUFFER -> palette.bufferColor
                            }
                            val isSelected = selectedKey == seg.key
                            val dimmed = selectedKey != null && !isSelected
                            val rawW = if (idx == segs.lastIndex) {
                                (occupiedW - cursor).coerceAtLeast(0f)
                            } else {
                                (seg.shareFraction * availW).coerceAtLeast(minHairlinePx).coerceAtMost((occupiedW - cursor).coerceAtLeast(0f))
                            }
                            if (rawW > 0f) {
                                drawRect(
                                    color = segColor.copy(alpha = if (dimmed) 0.42f else 0.96f),
                                    topLeft = androidx.compose.ui.geometry.Offset(cursor, 0f),
                                    size = androidx.compose.ui.geometry.Size(rawW, size.height)
                                )
                                cursor += rawW + effectiveGap
                            }
                        }
                    }
                }
            }

            // Compact summary legend
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (breakdown.baseTokens > 0L) {
                    LegendDotChip(
                        color = palette.baseColor,
                        text = "${stringResource(R.string.chat_round_base_short)} ${String.format(Locale.US, "%.0f%%", breakdown.basePercentOfWindow)}",
                        inkColor = theme.inkSub
                    )
                }
                if (breakdown.activeTurns.isNotEmpty()) {
                    LegendDotChip(
                        color = palette.turnColor(0),
                        text = stringResource(R.string.chat_round_turns_legend, breakdown.activeTurns.size),
                        inkColor = theme.inkSub
                    )
                }
                if (breakdown.unattributedBufferTokens > 0L) {
                    LegendDotChip(
                        color = palette.bufferColor,
                        text = "${stringResource(R.string.chat_round_buffer_short)} ${String.format(Locale.US, "%.0f%%", breakdown.unattributedBufferPercentOfWindow)}",
                        inkColor = theme.inkSub
                    )
                }
                if (barMetrics != null && barMetrics.remainingTokens > 0L) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(palette.trackBg)
                                .border(1.dp, trackBorder, CircleShape)
                        )
                        Text(
                            text = stringResource(
                                R.string.chat_ctx_free_legend,
                                WorkbenchModels.formatTokensCompact(barMetrics.remainingTokens),
                                String.format(Locale.US, "%.0f%%", barMetrics.remainingPercent)
                            ),
                            fontSize = 10.5.sp,
                            color = theme.inkSub,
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

@Composable
private fun LegendDotChip(color: Color, text: String, inkColor: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.size(6.5.dp).clip(CircleShape).background(color))
        Text(
            text = text,
            fontSize = 10.5.sp,
            color = inkColor,
            style = TabularNumStyle,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CurrentWindowBaseCard(
    breakdown: CurrentWindowRoundBreakdown,
    baseColor: Color,
    trackColor: Color,
    expanded: Boolean,
    highlighted: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val barShape = if (theme.paper) RoundedCornerShape(2.dp) else ContinuousCapsule
    val highlightMod = if (highlighted) {
        val cardShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
        Modifier.border(1.2.dp, theme.accent.copy(alpha = if (night) 0.65f else 0.55f), cardShape)
    } else Modifier
    val pctStr = String.format(Locale.US, "%.1f%%", breakdown.basePercentOfWindow)
    val tokensStr = WorkbenchModels.formatTokensCompact(breakdown.baseTokens)
    val fill = (breakdown.basePercentOfWindow / 100.0).toFloat().coerceIn(0.02f, 1f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_base_collapse else R.string.chat_round_base_expand),
                    role = Role.Button,
                    onClick = onToggle
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(baseColor))
                Text(
                    text = stringResource(R.string.chat_round_base_title),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.chat_round_turn_share_fmt, tokensStr, pctStr),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = theme.inkMain,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.inkSub,
                    modifier = Modifier.size(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(3.dp)
                    .clip(barShape)
                    .background(trackColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fill)
                        .fillMaxHeight()
                        .clip(barShape)
                        .background(baseColor.copy(alpha = 0.88f))
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    if (breakdown.baseComponents.isNotEmpty()) {
                        breakdown.baseComponents.forEach { comp ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = localizedBucketLabel(comp.key, comp.label),
                                    fontSize = 12.sp,
                                    color = theme.inkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = WorkbenchModels.formatTokensCompact(comp.tokens),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.inkMain,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.chat_round_base_inherited_only),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = theme.inkSub
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentWindowBufferCard(
    tokens: Long,
    percent: Double,
    bufferColor: Color,
    trackColor: Color,
    expanded: Boolean,
    highlighted: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val barShape = if (theme.paper) RoundedCornerShape(2.dp) else ContinuousCapsule
    val highlightMod = if (highlighted) {
        val cardShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
        Modifier.border(1.2.dp, theme.accent.copy(alpha = if (night) 0.65f else 0.55f), cardShape)
    } else Modifier
    val tokensStr = WorkbenchModels.formatTokensCompact(tokens)
    val pctStr = String.format(Locale.US, "%.1f%%", percent)
    val fill = (percent / 100.0).toFloat().coerceIn(0.02f, 1f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_buffer_collapse else R.string.chat_round_buffer_expand),
                    role = Role.Button,
                    onClick = onToggle
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(bufferColor))
                Text(
                    text = stringResource(R.string.chat_round_buffer_title),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = theme.inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.chat_round_turn_share_fmt, tokensStr, pctStr),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = theme.inkSub,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.inkSub,
                    modifier = Modifier.size(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(3.dp)
                    .clip(barShape)
                    .background(trackColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fill)
                        .fillMaxHeight()
                        .clip(barShape)
                        .background(bufferColor.copy(alpha = 0.85f))
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    Text(
                        text = stringResource(R.string.chat_round_buffer_caption),
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                        color = theme.inkSub
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchivedRoundsToggleRow(
    count: Int,
    expanded: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val desc = stringResource(
        if (expanded) R.string.chat_round_archived_collapse_desc else R.string.chat_round_archived_expand_desc
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(theme.insetBg)
            .border(0.6.dp, hubDividerColor(night, theme), shape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = stringResource(R.string.chat_round_archived_header, count),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = theme.inkSub,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = theme.inkSub,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun rememberRoundListState(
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

@Composable
private fun RoundFeedNotice(feed: RoundUsageFeed, theme: AdaptiveSheetTokens) {
    val label = when (feed.status) {
        RoundPageStatus.Building -> R.string.chat_round_building
        RoundPageStatus.Partial -> R.string.chat_round_partial
        RoundPageStatus.Unsupported -> R.string.chat_round_unsupported
        RoundPageStatus.Unavailable -> R.string.chat_round_unavailable
        null -> if (feed.loading) R.string.chat_round_loading else null
        RoundPageStatus.Ready -> null
    }
    if (label == null) return
    val context = LocalContext.current
    val saved = feed.updatedAt?.let { timestamp ->
        remember(timestamp, context) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestamp)) }
    }
    Text(
        text = listOfNotNull(stringResource(label), saved?.let { stringResource(R.string.chat_round_saved, it) })
            .joinToString(" · "),
        fontSize = 12.sp, lineHeight = 17.sp, color = theme.inkSub,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
private fun RoundMoreButton(label: Int, loading: Boolean, theme: AdaptiveSheetTokens, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (loading) R.string.chat_round_loading else label), color = theme.inkMain, fontSize = 12.sp)
    }
}

@Composable
private fun RoundEmpty(label: Int, theme: AdaptiveSheetTokens) {
    Text(stringResource(label), color = theme.inkSub, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoundUsageCard(
    round: UsageRound,
    expanded: Boolean,
    highlighted: Boolean,
    isOddTurn: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    windowTurn: CurrentWindowTurnItem? = null,
    turnSwatchColor: Color? = null,
    trackColor: Color? = null,
    archivedBadge: Boolean = false,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val barPalette = remember(theme.paper, night, theme.accent) {
        resolveRoundContextBarPalette(paper = theme.paper, night = night, accent = theme.accent)
    }
    val shares = remember(round) { extractRoundCategoryShares(round) }
    val partialFmt: (String) -> String = { v -> context.getString(R.string.chat_round_partial_value, v) }
    fun metric(name: String) = round.metrics[name]?.display(partialFmt) ?: "—"
    val highlightMod = if (highlighted) {
        val cardShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
        Modifier.border(1.2.dp, theme.accent.copy(alpha = if (night) 0.65f else 0.55f), cardShape)
    } else Modifier
    val pillShape = if (theme.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    val barShape = if (theme.paper) RoundedCornerShape(2.dp) else ContinuousCapsule
    val resolvedTitle = round.title.ifBlank { stringResource(R.string.chat_round_no_title) }
    val dotColor = turnSwatchColor ?: theme.inkSub.copy(alpha = 0.55f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_collapse else R.string.chat_round_expand),
                    role = Role.Button,
                    onClick = onClick
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            // Compact single-line ledger row (~50-54dp total card height when collapsed)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = stringResource(R.string.chat_round_round_number, round.ordinal),
                    color = if (highlighted) theme.accent else theme.inkSub,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = resolvedTitle,
                    color = theme.inkMain,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Visual focal point: bold total + window share (or concise Pending chip)
                if (windowTurn != null) {
                    if (windowTurn.pendingDispatch) {
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.insetBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.chat_round_pending_short),
                                color = theme.inkSub,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        val compactTokens = WorkbenchModels.formatTokensCompact(windowTurn.windowTokens)
                        val displayTokens = if (windowTurn.basis == RoundCategoryBasis.ESTIMATED) "≈$compactTokens" else compactTokens
                        val shareLabel = windowTurn.percentOfWindow?.let { pct ->
                            stringResource(
                                R.string.chat_round_turn_share_fmt,
                                displayTokens,
                                String.format(Locale.US, "%.1f%%", pct)
                            )
                        } ?: displayTokens
                        Text(
                            text = shareLabel,
                            color = theme.inkMain,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    val archivedTotal = formatRoundCategoryMetric(
                        tokens = shares.totalTokens,
                        basis = shares.combinedBasis,
                        partialFormatter = partialFmt
                    )
                    Text(
                        text = archivedTotal,
                        color = theme.inkSub,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.inkSub,
                    modifier = Modifier.size(16.dp)
                )
            }

            // Bottom edge 3dp micro proportion bar for instant visual weight scan
            if (windowTurn != null && turnSwatchColor != null && trackColor != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(3.dp)
                        .clip(barShape)
                        .background(trackColor)
                ) {
                    if (!windowTurn.pendingDispatch && windowTurn.shareOfWindow > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(windowTurn.shareOfWindow.coerceIn(0.02f, 1f))
                                .fillMaxHeight()
                                .clip(barShape)
                                .background(turnSwatchColor.copy(alpha = 0.90f))
                        )
                    }
                }
            } else {
                RoundTurnMiniStackedBar(
                    round = round,
                    isOddTurn = isOddTurn,
                    theme = theme,
                    night = night,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            // Smooth expandable detail drawer: full title + basis/status/time chips + 3-col split + sub-metrics
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    Text(
                        text = resolvedTitle,
                        color = theme.inkMain,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )

                    val basisChipText = when {
                        windowTurn?.pendingDispatch == true -> stringResource(R.string.chat_round_pending_dispatch)
                        windowTurn != null -> when (windowTurn.basis) {
                            RoundCategoryBasis.MEASURED -> stringResource(R.string.chat_round_basis_measured)
                            RoundCategoryBasis.ESTIMATED -> stringResource(R.string.chat_round_basis_estimated)
                            RoundCategoryBasis.PARTIAL -> stringResource(R.string.chat_round_basis_partial)
                            RoundCategoryBasis.UNKNOWN -> null
                        }
                        else -> when (shares.combinedBasis) {
                            RoundCategoryBasis.MEASURED -> stringResource(R.string.chat_round_basis_measured)
                            RoundCategoryBasis.ESTIMATED -> stringResource(R.string.chat_round_basis_estimated)
                            RoundCategoryBasis.PARTIAL -> stringResource(R.string.chat_round_basis_partial)
                            RoundCategoryBasis.UNKNOWN -> null
                        }
                    }
                    val timeChipText = round.lastActiveAt?.takeIf { it.isNotBlank() }?.let { PocketModels.shortTime(it) }?.takeIf { it.isNotBlank() }
                    val detailChips = listOfNotNull(
                        basisChipText,
                        stringResource(R.string.chat_round_continued).takeIf { round.continuation },
                        when (round.status) {
                            "interrupted" -> stringResource(R.string.chat_round_interrupted)
                            "running" -> stringResource(R.string.chat_round_running)
                            else -> null
                        },
                        stringResource(R.string.chat_round_archived_badge).takeIf { archivedBadge },
                        timeChipText
                    )
                    if (detailChips.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            detailChips.forEach { chip ->
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(theme.insetBg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = chip,
                                        color = theme.inkSub,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        style = TabularNumStyle,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        for ((label, metricKey, catDot) in listOf(
                            Triple(R.string.chat_round_user, "userTokens", barPalette.userColor(isOddTurn)),
                            Triple(R.string.chat_round_intermediate, "intermediateTokens", barPalette.writeColor(isOddTurn)),
                            Triple(R.string.chat_round_output, "outputTokens", barPalette.outputColor(isOddTurn))
                        )) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(catDot))
                                    Text(
                                        text = stringResource(label),
                                        color = theme.inkSub,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = metric(metricKey),
                                    color = theme.inkMain,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.5.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for ((label, metricKey) in listOf(
                            R.string.chat_round_tool to "toolTokens",
                            R.string.chat_round_reports to "agentReportTokens",
                            R.string.chat_round_other to "otherInputTokens",
                            R.string.chat_round_final to "finalTokens",
                            R.string.chat_round_process to "processTokens",
                            R.string.chat_round_chars to "finalChars"
                        )) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(label), color = theme.inkSub, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                                Text(metric(metricKey), color = theme.inkMain, fontSize = 11.5.sp, style = TabularNumStyle)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundEpochMark(epoch: RoundEpoch, theme: AdaptiveSheetTokens, night: Boolean) {
    val context = LocalContext.current
    val inherited = epoch.inheritedTokens?.takeIf { it.value != null && it.basis != "unknown" }
        ?.display { context.getString(R.string.chat_round_partial_value, it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
        Text(stringResource(R.string.chat_round_compaction), color = theme.inkSub, fontSize = 12.sp)
        if (inherited != null) Text(stringResource(R.string.chat_round_inherited, inherited), color = theme.inkSub,
            fontSize = 11.sp, style = TabularNumStyle)
    }
}
