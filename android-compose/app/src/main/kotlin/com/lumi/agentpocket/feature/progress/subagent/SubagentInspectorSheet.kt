package com.lumi.agentpocket

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure data models & cleaning facade for the Subagent Execution Inspector (ISS-012).
 * Backing regex, formatting, LRU cache, and bottom-bar spec live in [SubagentInspectorModels.kt].
 */
internal object SubagentInspectorModels {
    data class ProcessStep(
        val id: String,
        val role: String,
        val text: String,
        val createdAt: String
    )

    data class SubagentDetailView(
        val taskBrief: String,
        val finalConclusion: String,
        val finalConclusionTime: String,
        val processSteps: List<ProcessStep>,
        val totalMessages: Int
    )

    const val BRIEF_EXPANDED_MAX_HEIGHT_DP = 260

    fun stripSystemInjection(raw: String?): String = subagentStripSystemInjection(raw)
    fun extractDetailView(messages: List<JSONObject>): SubagentDetailView = subagentExtractDetailView(messages)
    fun formatCompactCharCount(text: String): String = subagentFormatCompactCharCount(text)

    @Composable
    fun formatCompactCharCountLocalized(text: String): String = subagentFormatCompactCharCountLocalized(text)

    fun cleanBriefSummary(raw: String?): String = subagentCleanBriefSummary(raw)
    fun isRunningStatus(status: String): Boolean = subagentIsRunningStatus(status)
    fun formatHeaderSubtitle(activeCount: Int, totalCount: Int): String = subagentFormatHeaderSubtitle(activeCount, totalCount)

    @Composable
    fun formatHeaderSubtitleLocalized(activeCount: Int, totalCount: Int): String =
        subagentFormatHeaderSubtitleLocalized(activeCount, totalCount)

    fun prepareListPreview(raw: String?, maxChars: Int = 180): String = subagentPrepareListPreview(raw, maxChars)
    fun formatRoleBadge(sub: PocketModels.SessionItem, fallbackName: String = "Subagent"): String =
        subagentFormatRoleBadge(sub, fallbackName)
}

@Stable
internal class SubagentInspectorState(
    initialItems: List<PocketModels.SessionItem>,
    initialHydrated: Boolean,
    initialObservedCounts: Pair<Int, Int>?,
) {
    var refreshNonce by mutableIntStateOf(0)
    var lastObservedCounts by mutableStateOf(initialObservedCounts)
    var items by mutableStateOf(initialItems)
    var hasHydrated by mutableStateOf(initialHydrated)
    var readyToPresent by mutableStateOf(initialHydrated)
    var loading by mutableStateOf(!initialHydrated)
    var refreshing by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var filterMode by mutableStateOf("all") // all | running
    var selectedSub by mutableStateOf<PocketModels.SessionItem?>(null)

    fun handleBackPress(): Boolean {
        if (selectedSub != null) {
            selectedSub = null
            return true
        }
        return false
    }
}

@Composable
internal fun rememberSubagentInspectorState(
    parentSessionId: String,
    resources: ChatResources,
    parentActiveSubagentCount: Int? = null,
    parentSubagentCount: Int? = null
): SubagentInspectorState {
    val ctx = LocalContext.current
    val parentSignal = LocalParentSubagentSignal.current
    val observedParentCounts: Pair<Int, Int>? = when {
        parentActiveSubagentCount != null || parentSubagentCount != null ->
            (parentActiveSubagentCount ?: 0) to (parentSubagentCount ?: 0)
        parentSignal.sessionId == parentSessionId ->
            parentSignal.activeSubagentCount to parentSignal.subagentCount
        else -> null
    }
    val state = remember(parentSessionId) {
        val cachedEntry = SubagentInspectorCache.get(parentSessionId)
        SubagentInspectorState(
            initialItems = cachedEntry?.items.orEmpty(),
            initialHydrated = cachedEntry != null,
            initialObservedCounts = observedParentCounts
        )
    }

    LaunchedEffect(parentSessionId, observedParentCounts) {
        val prev = state.lastObservedCounts
        if (prev == null && observedParentCounts != null) {
            state.lastObservedCounts = observedParentCounts
            return@LaunchedEffect
        }
        if (shouldRefreshSubagentListOnParentCountChange(prev, observedParentCounts)) {
            delay(SUBAGENT_COUNT_SYNC_COALESCE_MS)
            state.lastObservedCounts = observedParentCounts
            state.refreshNonce++
        }
    }

    LaunchedEffect(parentSessionId) {
        if (!state.readyToPresent) {
            delay(SubagentInspectorCache.PRELOAD_GATE_TIMEOUT_MS)
            state.readyToPresent = true
        }
    }

    LaunchedEffect(parentSessionId, state.refreshNonce) {
        state.refreshing = true
        if (!state.hasHydrated) state.loading = true
        state.error = null
        val res = withContext(Dispatchers.IO) { runCatching { resources.children() } }
        res.onSuccess { fetched ->
            SubagentInspectorCache.put(parentSessionId, fetched)
            state.items = fetched
            state.hasHydrated = true
            state.readyToPresent = true
        }.onFailure { err ->
            if (!state.hasHydrated) state.error = err.message ?: ctx.getString(R.string.dialog_subagent_load_list_failed)
            state.readyToPresent = true
        }
        state.loading = false
        state.refreshing = false
    }

    return state
}

/**
 * Dedicated mobile Execution Inspector Sheet for internal subagents (ISS-012 / ISS-217).
 * View 1: Subagent Task Cards with cache-first hydration, 120ms preload gate, running/all filter,
 *         single-line header subtitle, and 50+ card smooth LazyColumn rendering.
 * View 2: Read-only Conclusion-First Inspector with matching stable height and cached instant open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubagentInspectorSheet(
    parentSessionId: String,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    onOpenAsChat: (PocketModels.SessionItem) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    parentActiveSubagentCount: Int? = null,
    parentSubagentCount: Int? = null
) {
    val state = rememberSubagentInspectorState(
        parentSessionId = parentSessionId,
        resources = resources,
        parentActiveSubagentCount = parentActiveSubagentCount,
        parentSubagentCount = parentSubagentCount
    )
    if (!state.readyToPresent) return

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp,
        interceptBackPress = state.selectedSub != null,
        onBackPress = { state.handleBackPress() },
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        SubagentInspectorContent(
            parentSessionId = parentSessionId,
            resources = resources,
            night = night,
            palette = palette,
            onOpenAsChat = onOpenAsChat,
            onToast = onToast,
            onDismiss = onDismiss,
            parentActiveSubagentCount = parentActiveSubagentCount,
            parentSubagentCount = parentSubagentCount,
            embeddedInDock = false,
            state = state
        )
    }
}

@Composable
internal fun SubagentInspectorContent(
    parentSessionId: String,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    onOpenAsChat: (PocketModels.SessionItem) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit = {},
    parentActiveSubagentCount: Int? = null,
    parentSubagentCount: Int? = null,
    embeddedInDock: Boolean = false,
    modifier: Modifier = Modifier,
    state: SubagentInspectorState = rememberSubagentInspectorState(
        parentSessionId = parentSessionId,
        resources = resources,
        parentActiveSubagentCount = parentActiveSubagentCount,
        parentSubagentCount = parentSubagentCount
    )
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val inspecting = state.selectedSub
    if (embeddedInDock) {
        androidx.activity.compose.BackHandler(enabled = inspecting != null) {
            state.handleBackPress()
        }
    }
    if (inspecting == null) {
        SubagentListPanel(
            items = state.items,
            loading = state.loading,
            refreshing = state.refreshing,
            hasHydrated = state.hasHydrated,
            error = state.error,
            filterMode = state.filterMode,
            onFilterChange = { state.filterMode = it },
            onRefresh = { state.refreshNonce++ },
            onInspect = { state.selectedSub = it },
            onDismiss = onDismiss,
            night = night,
            palette = palette,
            tokens = tokens,
            embeddedInDock = embeddedInDock,
            modifier = modifier
        )
    } else {
        SubagentReadOnlyDetailPanel(
            sub = inspecting,
            resources = resources,
            night = night,
            palette = palette,
            tokens = tokens,
            onBack = { state.handleBackPress() },
            onOpenAsChat = { onOpenAsChat(inspecting) },
            onToast = onToast,
            onDismiss = onDismiss,
            embeddedInDock = embeddedInDock,
            modifier = modifier
        )
    }
}

@Composable
private fun SubagentListPanel(
    items: List<PocketModels.SessionItem>,
    loading: Boolean,
    refreshing: Boolean,
    hasHydrated: Boolean,
    error: String?,
    filterMode: String,
    onFilterChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onInspect: (PocketModels.SessionItem) -> Unit,
    onDismiss: () -> Unit,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    embeddedInDock: Boolean,
    modifier: Modifier = Modifier
) {
    val fallbackSubagentName = stringResource(R.string.dialog_subagent_fallback_name)
    val runningCount = remember(items) { items.count { SubagentInspectorModels.isRunningStatus(it.status) } }
    var searchQuery by remember { mutableStateOf("") }
    val denseMode = items.size > 12
    val filtered = remember(items, filterMode, searchQuery, fallbackSubagentName) {
        filterSubagentInspectorItems(items, filterMode, searchQuery, fallbackSubagentName)
    }
    val subtitleText = if (loading && !hasHydrated) {
        stringResource(R.string.dialog_subagent_syncing)
    } else {
        SubagentInspectorModels.formatHeaderSubtitleLocalized(activeCount = runningCount, totalCount = items.size)
    }
    val listPhase = when {
        loading && !hasHydrated -> SubagentListPhase.SKELETON
        error != null && items.isEmpty() -> SubagentListPhase.ERROR
        filtered.isEmpty() -> SubagentListPhase.EMPTY
        else -> SubagentListPhase.CONTENT
    }

    Column(
        modifier = modifier
            .then(
                if (embeddedInDock) {
                    Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)
                } else {
                    Modifier.fillMaxWidth().fillMaxHeight(0.84f).padding(horizontal = 16.dp).padding(bottom = 22.dp)
                }
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (embeddedInDock) {
            DockedSubagentListHeader(subtitleText, runningCount, refreshing, onRefresh, tokens)
        } else {
            SubagentListHeader(subtitleText, runningCount, refreshing, onRefresh, onDismiss, night, tokens)
        }
        SubagentFilterAndSearchBar(items.size, runningCount, filterMode, onFilterChange, searchQuery, { searchQuery = it }, tokens)
        Crossfade(
            targetState = listPhase,
            animationSpec = tween(durationMillis = 180),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "subagentListPhase"
        ) { phase ->
            when (phase) {
                SubagentListPhase.SKELETON -> SubagentListSkeleton(night = night, tokens = tokens)
                SubagentListPhase.ERROR -> Box(Modifier.fillMaxSize().padding(vertical = 12.dp), Alignment.TopStart) {
                    Text(error.orEmpty(), fontSize = 12.5.sp, color = tokens.colors.danger)
                }
                SubagentListPhase.EMPTY -> SubagentListEmptyCard(filterMode = filterMode, night = night, tokens = tokens)
                SubagentListPhase.CONTENT -> {
                    val listState = rememberLazyListState()
                    val showRail by remember(listState, filtered.size) {
                        derivedStateOf { listState.showOverflowFastScroller(filtered.size, minItems = 3) }
                    }
                    val runningLabel = stringResource(R.string.status_running)
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                            contentPadding = PaddingValues(end = if (showRail) 12.dp else 0.dp, bottom = 12.dp)
                        ) {
                            items(
                                items = filtered,
                                key = { it.id },
                                contentType = { if (SubagentInspectorModels.isRunningStatus(it.status)) "subagent_running" else "subagent_idle" }
                            ) { sub ->
                                SubagentTaskCard(sub, denseMode, fallbackSubagentName, night, tokens, onInspect)
                            }
                        }
                        if (showRail && filtered.isNotEmpty()) {
                            ListFastScroller(
                                rowCount = filtered.size,
                                description = stringResource(
                                    R.string.common_fast_scroll_named,
                                    stringResource(R.string.dialog_subagent_board_title)
                                ),
                                previewAt = { idx ->
                                    filtered.getOrNull(idx)?.let { sub ->
                                        val isRun = SubagentInspectorModels.isRunningStatus(sub.status)
                                        FastScrollPreview(
                                            position = "${idx + 1} / ${filtered.size}",
                                            title = SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName),
                                            detail = if (isRun) runningLabel else ""
                                        )
                                    }
                                },
                                listState = listState,
                                hasHeaderRow = false,
                                paper = !tokens.capabilities.floatingChrome,
                                night = night,
                                palette = palette,
                                ink = tokens.colors.inkPrimary,
                                secondary = tokens.colors.inkSecondary,
                                accent = tokens.colors.accent,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentReadOnlyDetailPanel(
    sub: PocketModels.SessionItem,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    onBack: () -> Unit,
    onOpenAsChat: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    embeddedInDock: Boolean,
    modifier: Modifier = Modifier
) {
    val editorialSurface = !tokens.capabilities.floatingChrome
    val loadState = rememberSubagentDetailLoadState(sub.id, resources)
    var briefExpanded by remember(sub.id) { mutableStateOf(false) }
    var stepsExpanded by remember(sub.id) { mutableStateOf(false) }
    val isRunning = SubagentInspectorModels.isRunningStatus(sub.status)
    val fallbackSubagentName = stringResource(R.string.dialog_subagent_fallback_name)
    val roleBadge = remember(sub.id, sub.subagentNickname, sub.subagentRole, sub.displayTitle, fallbackSubagentName) {
        SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName)
    }

    Column(
        modifier = modifier
            .then(
                if (embeddedInDock) {
                    Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)
                } else {
                    Modifier.fillMaxWidth().fillMaxHeight(0.84f).padding(horizontal = 16.dp).padding(bottom = 18.dp)
                }
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (embeddedInDock) {
            DockedSubagentDetailHeader(sub, roleBadge, isRunning, loadState.refreshing, onBack, loadState.onRefresh, tokens)
        } else {
            SubagentDetailHeader(sub, roleBadge, isRunning, loadState.refreshing, onBack, loadState.onRefresh, onDismiss, night, tokens)
        }
        val detailPhase = when {
            loadState.loading && loadState.detail == null -> 0
            loadState.error != null && loadState.detail == null -> 1
            else -> 2
        }
        Crossfade(
            targetState = detailPhase,
            animationSpec = tween(durationMillis = 160),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "subagentDetailPhase"
        ) { phase ->
            when (phase) {
                0 -> SubagentListSkeleton(night = night, tokens = tokens)
                1 -> Box(Modifier.fillMaxSize()) {
                    Text(loadState.error.orEmpty(), fontSize = 12.5.sp, color = tokens.colors.danger)
                }
                else -> {
                    val view = loadState.detail
                    val detailScroll = rememberScrollState()
                    val showDetailRail by remember(detailScroll) {
                        derivedStateOf { ScrollStateFastScrollMath.shouldShow(detailScroll.maxValue) }
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(detailScroll)
                                .padding(end = if (showDetailRail) 12.dp else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SubagentConclusionCard(sub.id, view?.finalConclusion, isRunning, night, tokens, onToast)
                            val brief = view?.taskBrief.orEmpty()
                            if (brief.isNotBlank()) {
                                SubagentTaskBriefCard(
                                    brief = brief,
                                    briefExpanded = briefExpanded,
                                    onToggleExpanded = { briefExpanded = !briefExpanded },
                                    onExpand = { briefExpanded = true },
                                    paper = editorialSurface,
                                    night = night,
                                    tokens = tokens,
                                    onToast = onToast,
                                    expandedContent = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = SubagentInspectorModels.BRIEF_EXPANDED_MAX_HEIGHT_DP.dp)
                                                .verticalScroll(rememberScrollState())
                                        ) {
                                            CompositionLocalProvider(LocalContentColor provides tokens.colors.inkPrimary) {
                                                ChatMarkdown(
                                                    content = brief,
                                                    nightMode = night,
                                                    accent = tokens.colors.accent,
                                                    onAccentSurface = false,
                                                    stableKey = "sub-brief-${sub.id}",
                                                    isStreaming = false
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                            val steps = view?.processSteps.orEmpty()
                            if (steps.isNotEmpty()) {
                                SubagentProcessStepsCard(steps, stepsExpanded, { stepsExpanded = !stepsExpanded }, editorialSurface, tokens)
                            }
                        }
                        ScrollStateFastScroller(
                            scrollState = detailScroll,
                            description = stringResource(R.string.common_fast_scroll_named, roleBadge),
                            paper = editorialSurface,
                            night = night,
                            secondary = tokens.colors.inkSecondary,
                            accent = tokens.colors.accent,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
        SubagentDetailBottomBar(editorialSurface, night, palette, tokens.colors.inkSecondary, onOpenAsChat)
    }
}

@Composable
private fun DockedSubagentRefreshButton(
    refreshing: Boolean,
    contentDesc: String,
    tokens: UiSkinTokens,
    onRefresh: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(tokens.colors.pillIdleBg)
            .border(0.8.dp, tokens.colors.divider, CircleShape)
            .clickable(enabled = !refreshing, onClick = onRefresh)
    ) {
        if (refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = tokens.colors.accent)
        } else {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = contentDesc,
                tint = tokens.colors.inkPrimary,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun DockedSubagentListHeader(
    subtitleText: String,
    runningCount: Int,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    tokens: UiSkinTokens,
) {
    val skinTokens = LocalUiSkinTokens.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = stringResource(R.string.dialog_subagent_board_title),
                fontSize = 18.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitleText,
                fontSize = 11.sp,
                color = if (runningCount > 0) skinTokens.colors.live else tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        DockedSubagentRefreshButton(
            refreshing = refreshing,
            contentDesc = stringResource(R.string.dialog_subagent_refresh_desc),
            tokens = tokens,
            onRefresh = onRefresh
        )
    }
}

@Composable
private fun DockedSubagentDetailHeader(
    sub: PocketModels.SessionItem,
    roleBadge: String,
    isRunning: Boolean,
    refreshing: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    tokens: UiSkinTokens,
) {
    val skinTokens = LocalUiSkinTokens.current
    val backToListDesc = stringResource(R.string.dialog_subagent_back_desc)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(tokens.colors.pillIdleBg)
                .border(0.8.dp, tokens.colors.divider, CircleShape)
                .semantics { contentDescription = backToListDesc }
                .clickable(onClick = onBack)
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = tokens.colors.inkPrimary, modifier = Modifier.size(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = roleBadge,
                fontSize = 16.5.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOfNotNull(
                    if (isRunning) stringResource(R.string.status_running) else stringResource(subagentStatusLabelRes(sub.status)),
                    sub.modelId.takeIf { it.isNotBlank() },
                    stringResource(R.string.dialog_subagent_readonly_view)
                ).joinToString(" · "),
                fontSize = 11.sp,
                color = if (isRunning) skinTokens.colors.live else tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        DockedSubagentRefreshButton(
            refreshing = refreshing,
            contentDesc = stringResource(R.string.dialog_subagent_refresh_detail_desc),
            tokens = tokens,
            onRefresh = onRefresh
        )
    }
}
