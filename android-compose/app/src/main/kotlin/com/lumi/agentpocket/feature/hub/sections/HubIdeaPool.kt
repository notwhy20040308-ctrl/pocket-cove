package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val BacklogModels.IdeaItem.hubKey: String get() = "idea:${project.length}:$project:$id"

@Composable
internal fun IdeasPoolTab(
    ideas: List<BacklogModels.IdeaItem>,
    filter: String,
    onFilterChange: (String) -> Unit,
    night: Boolean,
    theme: UiSkinTokens,
    palette: String,
    ideaCard: @Composable (BacklogModels.IdeaItem, HubGroupPosition) -> Unit
) {
    val visible = remember(ideas, filter) { BacklogModels.hubIdeas(ideas, filter) }
    val parked = remember(ideas) { BacklogModels.filterIdeas(ideas, "parked") }
    var showParked by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val filters = listOf(
        "active" to stringResource(R.string.hub_ideas_filter_active),
        "shipped" to stringResource(R.string.hub_ideas_filter_shipped),
        "all" to stringResource(R.string.common_all)
    )
    val counts = remember(ideas) {
        mapOf(
            "active" to ideas.count { it.isActiveIdea() },
            "shipped" to ideas.count { BacklogModels.ideaSimpleStage(it) == BacklogModels.IdeaStage.Delivered },
            "all" to ideas.size
        )
    }
    val emptyLabel = stringResource(R.string.hub_ideas_empty)
    val parkedHeading = stringResource(R.string.hub_status_shelved)
    val ideasHeaderLabel = stringResource(R.string.hub_ideas_filter_active)
    val fastScrollPreviews = remember(visible, parked, showParked, filter, emptyLabel, parkedHeading, ideasHeaderLabel) {
        buildList<FastScrollPreview> {
            add(FastScrollPreview("1", ideasHeaderLabel))
            if (visible.isEmpty()) {
                add(FastScrollPreview("0", emptyLabel))
            } else {
                visible.forEachIndexed { idx, item ->
                    add(FastScrollPreview("${idx + 1} / ${visible.size}", item.title))
                }
            }
            if (parked.isNotEmpty() && filter != "shipped") {
                add(FastScrollPreview("${parked.size}", parkedHeading))
                if (showParked) {
                    parked.forEachIndexed { idx, item ->
                        add(FastScrollPreview("${idx + 1}", item.title))
                    }
                }
            }
        }
    }
    val showRail by remember(listState, fastScrollPreviews.size) {
        derivedStateOf { listState.showOverflowFastScroller(fastScrollPreviews.size, minItems = 3) }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 2.dp, end = if (showRail) 12.dp else 0.dp, bottom = 28.dp)
        ) {
            item("filters") {
                HubFilterRow(filters, filter, onFilterChange, night, theme.colors.inkPrimary, theme.colors.accent, theme.colors.divider, counts)
                Spacer(Modifier.height(10.dp))
            }
            if (visible.isEmpty()) {
                item("empty") {
                    HubGroupCard(night = night, theme = theme) {
                        OverviewEmptyRow(emptyLabel, theme)
                    }
                }
            } else {
                itemsIndexed(visible, key = { _, it -> it.hubKey }) { index, item ->
                    ideaCard(item, hubPositionFor(index, visible.size))
                }
            }
            if (parked.isNotEmpty() && filter != "shipped") {
                item("parked") {
                    Spacer(Modifier.height(14.dp))
                    HubGroupHeading(parkedHeading, parked.size, showParked, theme) { showParked = !showParked }
                    if (showParked) Spacer(Modifier.height(6.dp))
                }
                if (showParked) {
                    itemsIndexed(parked, key = { _, it -> it.hubKey }) { index, item ->
                        ideaCard(item, hubPositionFor(index, parked.size))
                    }
                }
            }
        }
        if (showRail && fastScrollPreviews.isNotEmpty()) {
            ListFastScroller(
                rowCount = fastScrollPreviews.size,
                description = stringResource(
                    R.string.common_fast_scroll_named,
                    stringResource(R.string.hub_page_ideas)
                ),
                previewAt = { idx -> fastScrollPreviews.getOrNull(idx) },
                listState = listState,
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
}
