package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.port.HomePresentation
import kotlinx.coroutines.delay

private const val SEARCH_RESULTS_STATE_KEY = "search-results"

@Composable
internal fun HomeDirectoryPackSurface(
    night: Boolean,
    modifier: Modifier = Modifier.fillMaxSize(),
    content: @Composable (HomePresentation) -> Unit
) {
    val presentation = HomePresentation.fromPreset(
        LocalPocketPack.current?.layout(PocketSlot.Home)?.optString("presentation")
    )
    Box(modifier) {
        PocketPackSurface(
            projection = PackSlotProjection(PocketSlot.Home, contentId = "directory"),
            dark = night,
            modifier = Modifier.fillMaxSize()
        ) {
            content(pocketPresentation(HomePresentation.entries, presentation))
        }
    }
}

internal class HomeDirectorySearch(
    val expanded: Boolean,
    val query: String,
    val loading: Boolean,
    val focusOnOpen: Boolean,
    val onFocusRequested: () -> Unit,
    val toggle: () -> Unit,
    val close: () -> Unit,
    val changeQuery: (String) -> Unit
) {
    val showingResults: Boolean get() = expanded && query.isNotBlank()
}

@Composable
internal fun rememberHomeDirectorySearch(
    state: DirectoryProjection,
    savedLists: SaveableStateHolder,
    onSearch: (String) -> Unit
): HomeDirectorySearch {
    var expanded by rememberSaveable { mutableStateOf(state.sessionSearchQuery.isNotBlank()) }
    var focusOnOpen by remember { mutableStateOf(false) }
    val showingResults = expanded && state.sessionSearchQuery.isNotBlank()
    LaunchedEffect(showingResults) {
        if (!showingResults) savedLists.removeState(SEARCH_RESULTS_STATE_KEY)
    }
    val focus = LocalFocusManager.current
    val close: () -> Unit = {
        if (expanded) {
            expanded = false
            focusOnOpen = false
            focus.clearFocus()
            if (state.sessionSearchQuery.isNotEmpty()) onSearch("")
        }
    }
    return HomeDirectorySearch(
        expanded = expanded,
        query = state.sessionSearchQuery,
        loading = state.sessionSearchLoading,
        focusOnOpen = focusOnOpen,
        onFocusRequested = { focusOnOpen = false },
        toggle = {
            if (expanded) close()
            else {
                expanded = true
                focusOnOpen = true
            }
        },
        close = close,
        changeQuery = { query ->
            if (expanded && query != state.sessionSearchQuery) onSearch(query)
        }
    )
}

@Composable
internal fun HomeDirectoryBackHandler(
    search: HomeDirectorySearch,
    inSubroute: Boolean,
    quickOpen: Boolean,
    closeQuick: () -> Unit,
    goHome: () -> Unit
): () -> Unit {
    val back: () -> Unit = {
        when {
            quickOpen -> closeQuick()
            search.expanded -> search.close()
            inSubroute -> goHome()
            else -> Unit
        }
    }
    BackHandler(enabled = quickOpen || search.expanded || inSubroute, onBack = back)
    return back
}

@Composable
internal fun HomeDirectorySearchField(
    search: HomeDirectorySearch,
    night: Boolean,
    palette: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    tokens: AdaptiveSheetTokens = rememberAdaptiveSheetTokens(night, palette)
) {
    if (!search.expanded) return
    val floatingChrome = LocalPocketSkinTokens.current.floatingChrome
    PocketPackSurface(
        projection = PackSlotProjection(PocketSlot.Search, contentId = "directory-search"),
        dark = night,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (floatingChrome) {
            GlassHomeSearchBar(
                query = search.query,
                loading = search.loading,
                night = night,
                tokens = tokens,
                onQueryChange = search.changeQuery,
                onClose = search.close,
                focusOnOpen = search.focusOnOpen,
                onFocusRequested = search.onFocusRequested
            )
        } else {
            JournalHomeSearchBar(
                query = search.query,
                loading = search.loading,
                night = night,
                palette = palette,
                onQueryChange = search.changeQuery,
                onClose = search.close,
                focusOnOpen = search.focusOnOpen,
                onFocusRequested = search.onFocusRequested
            )
        }
    }
}

@Composable
internal fun HomeDirectoryResults(
    state: DirectoryProjection,
    sessions: List<SessionProjection>,
    savedLists: SaveableStateHolder,
    route: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    topPadding: Dp,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit
) {
    val query = state.sessionSearchQuery
    val loading = state.sessionSearchLoading
    val platform = route.substringAfter("platform:", "").ifBlank { null }
    val matches = remember(sessions, state.sessionSearchRemoteResults, query, loading, platform) {
        HomeSessionSearchEngine.currentResults(sessions, state.sessionSearchRemoteResults, query, loading, platform)
    }
    val groups = remember(matches) { mapOf("" to matches) }
    val focus = LocalFocusManager.current
    val tokens = rememberAdaptiveSheetTokens(state.nightMode, state.themePalette)
    savedLists.SaveableStateProvider(SEARCH_RESULTS_STATE_KEY) {
        PocketPackSurface(
            projection = PackSlotProjection(PocketSlot.Results, contentId = "directory-search"),
            dark = state.nightMode,
            modifier = Modifier.fillMaxSize()
        ) {
            key(route, query.trim()) {
                SessionDirectory(
                    listState = rememberLazyListState(),
                    groups = groups,
                    night = state.nightMode,
                    palette = state.themePalette,
                    onOpenSession = { session ->
                        // Keep the query and list position for the host's return from chat.
                        focus.clearFocus()
                        onOpenSession(session)
                    },
                    emptyLabel = stringResource(
                        if (loading) R.string.home_search_searching_remote else R.string.home_search_empty_title
                    ),
                    header = if (matches.isNotEmpty()) {
                        {
                            Text(
                                text = stringResource(R.string.home_search_results_count, matches.size),
                                color = tokens.inkSub,
                                fontFamily = tokens.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                style = TabularNumStyle,
                                modifier = Modifier.padding(horizontal = 5.dp)
                            )
                        }
                    } else null,
                    topPadding = topPadding,
                    archivingIds = state.archivingSessionIds,
                    onArchiveSession = onRequestArchiveSession
                )
            }
        }
    }
}

@Composable
internal fun HomeDirectorySessions(
    presentation: HomePresentation,
    state: DirectoryProjection,
    sessions: List<SessionProjection>,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    offline: Boolean,
    loading: Boolean,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onShowMore: () -> Unit,
    fallback: @Composable () -> Unit
) {
    val deck = LocalSessionDeck.current
    val hasGroups = deck?.directory?.groups?.isNotEmpty() == true
    val showGroups = hasGroups && deck.showGroupsMode
    val useIndex = presentation == HomePresentation.INDEX && sessions.isNotEmpty()
    val useDeck = deck != null && (sessions.isNotEmpty() || hasGroups || deck.directory.members.isNotEmpty())

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (useIndex) {
            HomeSessionIndex(
                state = state,
                sessions = sessions,
                onOpenSession = onOpenSession,
                onRequestArchiveSession = onRequestArchiveSession,
                onShowMore = onShowMore,
                groupsLabel = if (hasGroups) R.string.deck_groups else R.string.groups_smart,
                onGroups = when {
                    deck == null || showGroups -> null
                    hasGroups -> { { deck.selectGroupsMode(true) } }
                    else -> deck.organize
                }
            )
        }
        // Keep native group management reachable independently of the theme package.
        if (deck != null && useDeck && (!useIndex || showGroups)) {
            SessionDeck(
                deck = deck,
                sessions = sessions,
                offline = offline,
                loading = loading,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = onSelectTab,
                night = state.nightMode,
                palette = state.themePalette,
                open = onOpenSession,
                archiveSession = onRequestArchiveSession,
                more = onShowMore
            )
        } else if (!useIndex) {
            fallback()
        }
    }
}

@Composable
private fun HomeSessionIndex(
    state: DirectoryProjection,
    sessions: List<SessionProjection>,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onShowMore: () -> Unit,
    groupsLabel: Int,
    onGroups: (() -> Unit)?
) {
    val night = state.nightMode
    val palette = state.themePalette
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val visible = remember(sessions) { sessions.take(HOME_SESSIONS_PAGE_LIMIT) }
    val hasRunningRows = remember(visible) {
        HomeHeadlessPresenter.filterRunningSessions(visible).isNotEmpty()
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasRunningRows) {
        if (hasRunningRows) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val material = with(surfaceProvider) {
        Modifier.cardSurface(tokens = skinTokens)
    }
    Column(Modifier.fillMaxWidth().then(material).testTag("home_session_index")) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                if (onGroups != null) {
                    TextButton(onClick = onGroups) {
                        Text(stringResource(groupsLabel), color = tokens.accent)
                    }
                } else {
                    Text(
                        text = stringResource(R.string.home_paper_subroute_recent_title),
                        color = tokens.inkSub,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            TextButton(onClick = onShowMore) {
                Text(stringResource(R.string.home_sessions_all_count, sessions.size), color = tokens.accent)
            }
        }
        visible.forEach { session ->
            key(session.id) {
                HorizontalDivider(
                    color = tokens.edge,
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                DirectorySessionRow(
                    session = session,
                    night = night,
                    palette = palette,
                    showPlatform = true,
                    grouped = true,
                    nowMs = nowMs,
                    archiving = session.id in state.archivingSessionIds,
                    onArchive = if (session.canArchive) { { onRequestArchiveSession(session) } } else null,
                    tokens = tokens,
                    onOpen = { onOpenSession(session) }
                )
            }
        }
    }
}
