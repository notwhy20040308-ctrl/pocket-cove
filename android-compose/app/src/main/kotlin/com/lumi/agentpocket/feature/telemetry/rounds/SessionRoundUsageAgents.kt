package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun RoundScopeAgentSelector(
    reading: RoundUsageReading,
    subagentRailOpen: Boolean,
    onSubagentRailOpenChange: (Boolean) -> Unit,
    onOpenAllAgents: () -> Unit,
    controller: SessionRoundUsageQueries,
    theme: UiSkinTokens,
    night: Boolean
) {
    val agents = reading.agents.content?.agents.orEmpty()
    val subagents = remember(agents) { agents.filter { it.kind == "subagent" } }
    val hasMoreAgents = reading.agents.content?.next != null
    val hasSubagents = subagents.isNotEmpty() || hasMoreAgents || reading.agent.agentId != MAIN_ROUND_AGENT
    if (!hasSubagents) return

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
                onSubagentRailOpenChange(false)
                if (reading.agent.agentId != MAIN_ROUND_AGENT) {
                    controller.selectAgent(mainRoundAgent)
                }
            } else {
                onSubagentRailOpenChange(true)
                if (reading.agent.agentId == MAIN_ROUND_AGENT) {
                    val preferred = recent.firstOrNull() ?: subagents.firstOrNull()
                    if (preferred != null) {
                        controller.selectAgent(preferred)
                    } else {
                        onOpenAllAgents()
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
        val fadeBg = theme.colors.canvasBg.takeIf { it.alpha > 0f } ?: theme.colors.cardBg.copy(alpha = 1f)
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
                val pillShape = theme.shapes.chip
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clickable(role = Role.Button, onClick = onOpenAllAgents)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(pillShape)
                            .background(theme.colors.accent.copy(alpha = if (night) 0.16f else 0.10f))
                            .border(0.75.dp, theme.colors.accent.copy(alpha = 0.35f), pillShape)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_round_all_agents),
                            color = theme.colors.accent,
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

@Composable
private fun RoundAgentChip(
    agent: RoundAgent,
    selected: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    onClick: () -> Unit
) {
    val shape = theme.shapes.chip
    val bg = if (selected) theme.colors.insetBg else theme.colors.pillIdleBg
    val borderCol = if (selected) theme.colors.accent.copy(alpha = if (night) 0.52f else 0.44f) else hubContainerBorderColor(night, theme)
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
                color = if (selected) theme.colors.inkPrimary else theme.colors.inkSecondary,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

@Composable
internal fun AllRoundAgents(
    reading: RoundUsageReading,
    controller: SessionRoundUsageQueries,
    theme: UiSkinTokens,
    night: Boolean,
    palette: String,
    onBack: () -> Unit,
    onSelect: (RoundAgent) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(44.dp).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                stringResource(R.string.chat_round_agents_back),
                Modifier.size(19.dp),
                tint = theme.colors.inkPrimary
            )
        }
        Text(
            stringResource(R.string.chat_round_all_agents),
            color = theme.colors.inkPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp
        )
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
                    text = roundAgentLabel(agent),
                    color = if (selected) theme.colors.inkPrimary else theme.colors.inkSecondary,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
            previewAt = { index ->
                agents.getOrNull(index)?.let {
                    FastScrollPreview("${index + 1}", if (it.kind == "main") mainLabel else it.label.ifBlank { it.agentId })
                }
            },
            listState = scroll,
            hasHeaderRow = false,
            paper = !theme.capabilities.floatingChrome,
            night = night,
            palette = palette,
            ink = theme.colors.inkPrimary,
            secondary = theme.colors.inkSecondary,
            accent = theme.colors.accent,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun roundAgentLabel(agent: RoundAgent) =
    if (agent.kind == "main") stringResource(R.string.chat_round_main) else agent.label.ifBlank { agent.agentId }

@Composable
internal fun RoundFeedNotice(feed: RoundUsageFeed, theme: UiSkinTokens) {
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
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = theme.colors.inkSecondary,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
internal fun RoundMoreButton(label: Int, loading: Boolean, theme: UiSkinTokens, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (loading) R.string.chat_round_loading else label), color = theme.colors.inkPrimary, fontSize = 12.sp)
    }
}

@Composable
internal fun RoundEmpty(label: Int, theme: UiSkinTokens) {
    Text(stringResource(label), color = theme.colors.inkSecondary, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
}
