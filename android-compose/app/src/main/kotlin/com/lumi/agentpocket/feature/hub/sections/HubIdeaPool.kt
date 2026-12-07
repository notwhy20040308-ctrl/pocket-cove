package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlinx.coroutines.delay

internal val BacklogModels.IdeaItem.hubKey: String get() = "idea:${project.length}:$project:$id"

// The hub also has notes and attachments for ideas without a separate original text.
internal fun BacklogModels.IdeaItem.hubRowProjection(): BacklogModels.IdeaItem {
    if (!originalText.isNullOrBlank() && originalText.trim() != title.trim()) return this
    val preview = BacklogModels.cleanIdeaPreviewSummary(cleanNotes(), attachmentRefs().size)
    return if (preview.isBlank()) this else copy(originalText = preview)
}

internal data class HubIdeaDetailSpec(
    val page: IdeaPage,
    val style: IdeaThemeStyle,
    val onCopy: (() -> Unit)?,
    val copied: Boolean
)

// The hub owns the sheet material and ink. The document orders its content inside that sheet.
internal fun IdeaThemeStyle.inHub(theme: AdaptiveSheetTokens) = copy(
    ink = theme.inkMain, muted = theme.inkSub, accent = theme.accent, divider = theme.edge,
    titleSize = titleSize.value.coerceIn(16f, 19f).sp, bodySize = bodySize.value.coerceIn(14f, 16f).sp
)

internal fun IdeaThemeStyle.forHubRow() = copy(
    titleSize = bodySize, bodySize = (bodySize.value - 2f).sp
)

@Composable
internal fun IdeasPoolTab(
    ideas: List<BacklogModels.IdeaItem>,
    filter: String,
    onFilterChange: (String) -> Unit,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    palette: String,
    page: IdeaPage?,
    container: IdeaContainer?,
    selectedKey: String?,
    onSelect: (String) -> Unit,
    ideaCard: @Composable (BacklogModels.IdeaItem, HubGroupPosition, HubIdeaDetailSpec?) -> Unit
) {
    val visible = remember(ideas, filter) { BacklogModels.hubIdeas(ideas, filter) }
    val activeThemeDoc = LocalThemeDocument.current
    val onThemeDisplayed = LocalThemeDisplayed.current
    LaunchedEffect(activeThemeDoc, page) {
        if (activeThemeDoc != null && page != null) {
            withFrameNanos { }
            onThemeDisplayed(activeThemeDoc)
        }
    }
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
    @Composable
    fun IdeaList(tokens: AdaptiveSheetTokens, row: @Composable (BacklogModels.IdeaItem, HubGroupPosition) -> Unit) {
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
                    HubFilterRow(filters, filter, onFilterChange, night, tokens.inkMain, tokens.accent, tokens.edge, counts)
                    Spacer(Modifier.height(10.dp))
                }
                if (visible.isEmpty()) {
                    item("empty") {
                        HubGroupCard(night = night, theme = tokens) {
                            OverviewEmptyRow(emptyLabel, tokens)
                        }
                    }
                } else {
                    itemsIndexed(visible, key = { _, it -> it.hubKey }) { index, item ->
                        row(item, hubPositionFor(index, visible.size))
                    }
                }
                if (parked.isNotEmpty() && filter != "shipped") {
                    item("parked") {
                        Spacer(Modifier.height(14.dp))
                        HubGroupHeading(parkedHeading, parked.size, showParked, tokens) { showParked = !showParked }
                        if (showParked) Spacer(Modifier.height(6.dp))
                    }
                    if (showParked) {
                        itemsIndexed(parked, key = { _, it -> it.hubKey }) { index, item ->
                            row(item, hubPositionFor(index, parked.size))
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
                    paper = !tokens.skinTokens.floatingChrome,
                    night = night,
                    palette = palette,
                    ink = tokens.inkMain,
                    secondary = tokens.inkSub,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
    if (page == null || container == null) {
        IdeaList(theme) { idea, pos -> ideaCard(idea, pos, null) }
        return
    }

    val style = rememberIdeaThemeStyle(night, palette).inHub(theme)
    val rowStyle = style.forHubRow()
    val canCopy = LocalProjectIdeas.current != null
    val clipboard = LocalClipboardManager.current
    var copiedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedKey) {
        if (copiedKey != null) {
            delay(1000)
            copiedKey = null
        }
    }
    fun copyAction(idea: BacklogModels.IdeaItem): (() -> Unit)? {
        if (!canCopy) return null
        return {
            clipboard.setText(AnnotatedString(ideaTakeText(idea)))
            copiedKey = idea.hubKey
        }
    }

    val selected = ideas.firstOrNull { it.hubKey == selectedKey }
    val detailScroll = key(selectedKey) { rememberScrollState() }
    ThemeIdeaPanes(
        container = container, hasSelection = selected != null,
        modifier = Modifier.fillMaxSize(),
        list = {
            IdeaList(theme) { idea, _ ->
                val row = remember(idea) { idea.hubRowProjection() }
                val highlight = container == IdeaContainer.Split && idea.hubKey == selectedKey
                val modifier = if (highlight) Modifier.background(style.accent.copy(alpha = 0.10f))
                    .semantics { this.selected = true } else Modifier
                ThemeIdeaRow(page, rowStyle, row, { onSelect(idea.hubKey) }, copyAction(idea), copiedKey == idea.hubKey, modifier)
            }
        },
        detail = {
            if (selected == null) {
                Text(stringResource(R.string.hub_ideas_select_detail), color = style.muted, fontSize = style.bodySize)
            } else {
                val showDetailRail by remember(detailScroll) {
                    derivedStateOf { ScrollStateFastScrollMath.shouldShow(detailScroll.maxValue) }
                }
                Box(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(detailScroll)
                            .padding(end = if (showDetailRail) 12.dp else 0.dp)
                    ) {
                        ideaCard(selected, HubGroupPosition.IN_CONTAINER,
                            HubIdeaDetailSpec(page, style, copyAction(selected), copiedKey == selectedKey))
                    }
                    ScrollStateFastScroller(
                        scrollState = detailScroll,
                        description = stringResource(R.string.common_fast_scroll_named, selected.title),
                        paper = !theme.skinTokens.floatingChrome,
                        night = night,
                        secondary = theme.inkSub,
                        accent = theme.accent,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    )
}
