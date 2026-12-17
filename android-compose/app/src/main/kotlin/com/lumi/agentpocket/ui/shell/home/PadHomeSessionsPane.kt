package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Immutable
private data class PadHomeSessionsView(
    val sessions: List<SessionProjection>,
    val platformSessionsByAgent: Map<String, List<SessionProjection>>,
    val launchingBridgePlatforms: Set<String>,
    val sessionSearchRemoteResults: List<SessionProjection>,
    val archivingSessionIds: Set<String>,
    val hasMoreSessions: Boolean,
    val loadingMoreSessions: Boolean,
    val online: Boolean,
    val stale: Boolean,
)

internal fun filterPadHomeSessions(
    sortedSessions: List<SessionProjection>,
    remoteSearchResults: List<SessionProjection>,
    platformFilter: String?,
    searchQuery: String,
): List<SessionProjection> {
    val trimmed = searchQuery.trim()
    val base = if (trimmed.isNotEmpty()) {
        HomeSessionSearchEngine.filterAndMerge(
            loaded = sortedSessions,
            remote = remoteSearchResults,
            rawQuery = trimmed,
        )
    } else {
        sortedSessions
    }
    return if (platformFilter == null) {
        base
    } else {
        base.filter { it.agent.equals(platformFilter, ignoreCase = true) }
    }
}

@Composable
internal fun PadHomeSessionsColumn(
    directorySlice: StateFlow<DirectorySlice>,
    activeSessionId: String?,
    @Suppress("UNUSED_PARAMETER") selectedFilter: PadHomeSessionFilter,
    onSelectFilter: (PadHomeSessionFilter) -> Unit,
    platformFilter: String?,
    onClearPlatformFilter: () -> Unit,
    searchQuery: String,
    onSelectSession: (String) -> Unit,
    onOpenInSplit: ((String) -> Unit)?,
    onArchiveSession: (String) -> Unit,
    onLoadMoreSessions: () -> Unit,
    modifier: Modifier = Modifier,
    onLaunchPlatformBrowserBridge: (String) -> Unit = {},
    onSearchQueryChange: ((String) -> Unit)? = null,
    onDismissModal: (() -> Unit)? = null,
    externalRefreshNonce: Int = 0,
    onScrollInProgressChanged: ((Boolean) -> Unit)? = null,
    fastScrollerSide: FastScrollerSide = LocalFastScrollerSide.current,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    // Narrow selector: excludes rttMs and statusLine so heartbeat pings never recompose the session list.
    val viewFlow = remember(directorySlice) {
        directorySlice.map { slice ->
            PadHomeSessionsView(
                sessions = slice.sessions,
                platformSessionsByAgent = slice.platformSessionsByAgent,
                launchingBridgePlatforms = slice.launchingBridgePlatforms,
                sessionSearchRemoteResults = slice.sessionSearchRemoteResults,
                archivingSessionIds = slice.archivingSessionIds,
                hasMoreSessions = slice.hasMoreSessions,
                loadingMoreSessions = slice.loadingMoreSessions,
                online = slice.connMeta.online,
                stale = slice.connMeta.stale,
            )
        }.distinctUntilChanged()
    }
    val initialView = remember(directorySlice) {
        val slice = directorySlice.value
        PadHomeSessionsView(
            sessions = slice.sessions,
            platformSessionsByAgent = slice.platformSessionsByAgent,
            launchingBridgePlatforms = slice.launchingBridgePlatforms,
            sessionSearchRemoteResults = slice.sessionSearchRemoteResults,
            archivingSessionIds = slice.archivingSessionIds,
            hasMoreSessions = slice.hasMoreSessions,
            loadingMoreSessions = slice.loadingMoreSessions,
            online = slice.connMeta.online,
            stale = slice.connMeta.stale,
        )
    }
    val view by viewFlow.collectAsStateWithLifecycle(initialValue = initialView)
    val listState = rememberLazyListState()
    val hasScrollObserver = onScrollInProgressChanged != null
    val latestOnScrollChanged by rememberUpdatedState(onScrollInProgressChanged)
    LaunchedEffect(listState, hasScrollObserver) {
        if (!hasScrollObserver) return@LaunchedEffect
        try {
            snapshotFlow { listState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    latestOnScrollChanged?.invoke(scrolling)
                }
        } finally {
            latestOnScrollChanged?.invoke(false)
        }
    }
    val memory = LocalHomePositionMemory.current
    var selectedTabIndex by rememberSaveable {
        mutableIntStateOf(memory?.tab?.pageIndex ?: HomeSessionsTab.DEFAULT_INDEX)
    }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var archivedRefreshNonce by remember { mutableIntStateOf(0) }

    val sortedSessions = remember(view.sessions, view.platformSessionsByAgent, platformFilter) {
        val platformDedicated = platformFilter?.let { view.platformSessionsByAgent[it] }.orEmpty()
        if (platformDedicated.isEmpty()) {
            HomeHeadlessPresenter.sortSessions(view.sessions)
        } else {
            HomeHeadlessPresenter.sortSessions(view.sessions + platformDedicated)
        }
    }
    val offline = remember(view.online, view.stale) {
        HomeHeadlessPresenter.isOffline(view.stale, view.online)
    }
    val baseFilteredSessions = remember(
        sortedSessions,
        view.sessionSearchRemoteResults,
        platformFilter,
        searchQuery,
    ) {
        filterPadHomeSessions(
            sortedSessions = sortedSessions,
            remoteSearchResults = view.sessionSearchRemoteResults,
            platformFilter = platformFilter,
            searchQuery = searchQuery,
        )
    }
    val projection = remember(baseFilteredSessions, offline) {
        buildHomeSessionsTabsProjection(
            sessions = baseFilteredSessions,
            offline = offline,
            loading = false,
            pageLimit = Int.MAX_VALUE,
        )
    }
    val colors = remember(tokens.night, tokens.capabilities.floatingChrome, tokens.palette) {
        resolveHomeSessionsTabBarColors(
            night = tokens.night,
            paper = !tokens.capabilities.floatingChrome,
            palette = tokens.palette,
        )
    }
    val renderPolicy = LocalRenderPolicy.current
    val tickerIntervalMs = resolveHomeElapsedTickerIntervalMs(renderPolicy)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(projection.runningCount > 0, tickerIntervalMs) {
        if (projection.runningCount > 0) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(tickerIntervalMs)
            }
        }
    }
    val dividerColor = if (tokens.capabilities.showEditorialDoubleRules) {
        tokens.colors.divider
    } else {
        tokens.colors.divider.copy(alpha = if (tokens.night) 0.24f else 0.42f)
    }
    val dividerThickness = if (tokens.capabilities.showEditorialDoubleRules) 0.75.dp else 0.55.dp

    val cardMod = with(surfaceProvider) {
        Modifier.cardSurface(tokens = tokens)
    }

    // Unified with Phone Home: reuses CyclicSwipeTabs (置顶 / 最近 / 运行中) sliding bar + horizontal swipe
    // and clean hairline-divided UnifiedHomeSessionRow items instead of nested stacked boxes (ISS-354).
    Column(
        modifier = modifier
            .then(cardMod)
            .padding(top = 10.dp),
    ) {
        if (platformFilter != null && !showArchived) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val activeChipMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = true)
                }
                Row(
                    modifier = Modifier
                        .then(activeChipMod)
                        .clip(tokens.shapes.chip)
                        .clickable(role = Role.Button, onClick = onClearPlatformFilter)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PocketRoleTile(roleKey = platformFilter, size = 14.dp, nightMode = tokens.night)
                    Text(
                        text = localizedPlatformName(platformFilter),
                        color = tokens.colors.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = "${baseFilteredSessions.size}",
                    color = tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    style = TabularNumStyle,
                )
            }
            val filterDescriptor = LocalPlatformDescriptors.current[platformFilter]
            if (filterDescriptor?.browserBridgeSupported == true) {
                PlatformBrowserBridgeBanner(
                    platformLabel = localizedPlatformName(platformFilter),
                    descriptor = filterDescriptor,
                    launching = platformFilter in view.launchingBridgePlatforms,
                    offline = offline,
                    onLaunch = { onLaunchPlatformBrowserBridge(platformFilter) },
                    tokens = tokens,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }
        }

        if (showArchived) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val backLabel = stringResource(R.string.home_archived_back_all)
                val backChipMod = with(surfaceProvider) {
                    Modifier
                        .clip(tokens.shapes.chip)
                        .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                        .semantics { contentDescription = backLabel }
                        .clickable(role = Role.Button) { showArchived = false }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                }
                Row(
                    modifier = backChipMod,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = tokens.colors.inkPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = backLabel,
                        fontSize = 11.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                    )
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    ArchivedBoxGlyph(tint = tokens.colors.accent, size = 15.dp)
                    Text(
                        text = stringResource(R.string.home_archived_title),
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                    )
                }
                val refreshDesc = stringResource(R.string.common_refresh)
                val refreshChipMod = with(surfaceProvider) {
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                        .semantics { contentDescription = refreshDesc }
                        .clickable(role = Role.Button) { archivedRefreshNonce++ }
                }
                Box(
                    modifier = refreshChipMod,
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tokens.colors.inkSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
            Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                surfaceProvider.ChromeDivider(tokens = tokens)
            }
            ArchivedSessionsPane(
                embeddedInPad = true,
                topPadding = 4.dp,
                bottomPadding = 12.dp,
                externalQuery = searchQuery,
                onExternalQueryChange = onSearchQueryChange,
                refreshNonce = archivedRefreshNonce + externalRefreshNonce,
                onSessionOpened = { onDismissModal?.invoke() },
                tokens = tokens,
                provider = surfaceProvider,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            return@Column
        }

        val buttonColors = ButtonDefaults.textButtonColors(contentColor = tokens.colors.accent)
        CyclicSwipeTabs(
            tabCount = HomeSessionsTab.entries.size,
            initialTabIndex = selectedTabIndex,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            stateKey = memory,
            onTabSettled = { index ->
                selectedTabIndex = index
                memory?.tab = HomeSessionsTab.fromIndex(index)
                onSelectFilter(
                    when (HomeSessionsTab.fromIndex(index)) {
                        HomeSessionsTab.PINNED -> PadHomeSessionFilter.PINNED
                        HomeSessionsTab.RECENT -> PadHomeSessionFilter.RECENT
                        HomeSessionsTab.RUNNING -> PadHomeSessionFilter.RUNNING
                    }
                )
            },
            tabBar = { motion, selectTab ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UnifiedHomeSlidingTabBar(
                        motion = motion,
                        projection = projection,
                        colors = colors,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                        onSelectTab = selectTab,
                    )
                    val archivedLabel = stringResource(R.string.home_group_archived)
                    val archivedPillMod = with(surfaceProvider) {
                        Modifier
                            .clip(tokens.shapes.chip)
                            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                            .semantics {
                                contentDescription = archivedLabel
                                selected = false
                            }
                            .clickable(role = Role.Button) { showArchived = true }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    }
                    Row(
                        modifier = archivedPillMod,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ArchivedBoxGlyph(tint = tokens.colors.inkSecondary, size = 13.5.dp)
                        Text(
                            text = archivedLabel,
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                HorizontalDivider(
                    thickness = dividerThickness,
                    color = dividerColor,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            },
        ) { page ->
            val tab = HomeSessionsTab.fromIndex(page)
            val itemsForTab = projection.visibleFor(tab)
            if (itemsForTab.isEmpty()) {
                UnifiedHomeSessionsEmptyState(
                    tab = tab,
                    loading = false,
                    tokens = tokens,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val tabListState = if (page == selectedTabIndex) listState else rememberLazyListState()
                val showRail = rememberFastScrollOverflow(tabListState)
                val placement = resolveFastScrollerPlacement(fastScrollerSide)
                val railGutter = if (showRail) PixelFastScrollGutter else 0.dp
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = tabListState,
                        contentPadding = PaddingValues(
                            start = 4.dp + placement.startEdgePadding(railGutter),
                            end = 4.dp + placement.endEdgePadding(railGutter),
                            top = 4.dp,
                            bottom = 10.dp,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            items = itemsForTab,
                            key = { _, session -> "${tab.name}:${session.id}" },
                        ) { idx, session ->
                            val isActive = session.id == activeSessionId
                            if (idx > 0) {
                                HorizontalDivider(
                                    thickness = if (tokens.capabilities.showEditorialDoubleRules) {
                                        HomeSessionsFixedHeightSpec.PAPER_DIVIDER_THICKNESS_DP.dp
                                    } else {
                                        HomeSessionsFixedHeightSpec.GLASS_DIVIDER_THICKNESS_DP.dp
                                    },
                                    color = if (tokens.capabilities.showEditorialDoubleRules) {
                                        tokens.colors.divider
                                    } else {
                                        tokens.colors.divider.copy(alpha = if (tokens.night) 0.28f else 0.44f)
                                    },
                                    modifier = Modifier.padding(start = 50.dp, end = 14.dp),
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (isActive) {
                                            Modifier.background(
                                                tokens.colors.accent.copy(alpha = if (tokens.night) 0.12f else 0.08f)
                                            )
                                        } else {
                                            Modifier
                                        }
                                    ),
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    UnifiedHomeSessionRow(
                                        session = session,
                                        tab = tab,
                                        nowMs = nowMs,
                                        colors = colors,
                                        tokens = tokens,
                                        onOpen = { onSelectSession(session.id) },
                                        onArchive = { onArchiveSession(it.id) },
                                    )
                                }
                                if (onOpenInSplit != null) {
                                    val splitDesc = stringResource(R.string.pad_cmd_split)
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .padding(end = 10.dp)
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(tokens.colors.inkPrimary.copy(alpha = if (tokens.night) 0.08f else 0.05f))
                                            .semantics { contentDescription = splitDesc }
                                            .clickable(role = Role.Button) { onOpenInSplit(session.id) },
                                    ) {
                                        PadSplitPaneGlyph(
                                            tint = tokens.colors.inkSecondary,
                                            size = 14.dp,
                                            active = false,
                                        )
                                    }
                                }
                            }
                        }
                        if (view.hasMoreSessions && tab == HomeSessionsTab.RECENT) {
                            item(key = "pad_home_load_more") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TextButton(
                                        onClick = onLoadMoreSessions,
                                        enabled = !view.loadingMoreSessions,
                                        colors = buttonColors,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (view.loadingMoreSessions) {
                                                    R.string.pad_shell_sessions_loading
                                                } else {
                                                    R.string.pad_shell_sessions_load_more
                                                }
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    LazyPixelFastScroller(
                        listState = tabListState,
                        description = stringResource(R.string.common_fast_scroll),
                        tokens = tokens,
                        modifier = Modifier.matchParentSize(),
                        side = fastScrollerSide,
                    )
                }
            }
        }
    }
}
