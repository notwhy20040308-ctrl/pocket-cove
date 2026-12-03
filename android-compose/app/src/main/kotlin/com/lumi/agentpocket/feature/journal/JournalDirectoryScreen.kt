package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController

/**
 * Independent Editorial-Stationery Directory Screen for Paper Journal (Hybrid B+A):
 * - Broadsheet editorial masthead with double ink rule & date stamp
 * - Sticky-note urgent banner for running tasks
 * - Editorial index table for recent sessions (zero Liquid Glass calls)
 * - Print-ruled platform quota ledger + folder-tab Project Hub strip
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalDirectoryScreen(
    state: DirectoryProjection,
    onOpenSession: (SessionProjection) -> Unit,
    onRefresh: () -> Unit,
    onLoadMoreSessions: () -> Unit = {},
    onSearchSessions: (String) -> Unit = {},
    onToggleNight: () -> Unit = {},
    onOpenTelemetry: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: (Long) -> Unit,
    onOpenCreateSession: (String) -> Unit = {},
    onRequestArchiveSession: (SessionProjection) -> Unit = {},
    onOpenUsageHeatmap: (String?) -> Unit = {},
    onOpenProjectHub: (Int) -> Unit = {},
    onOpenArchitecture: () -> Unit = {},
    notificationsReady: Boolean = false,
    onToggleNotifications: () -> Unit = {},
    onEnterOfflineDemo: () -> Unit = {},
    onExitOfflineDemo: () -> Unit = {},
    onResetOfflineDemo: () -> Unit = {},
    onOpenConnectionSettings: () -> Unit = {},
    onScanPairingQr: () -> Unit = {},
    onSubrouteChanged: (Boolean) -> Unit = {},
    bottomNav: @Composable (Modifier) -> Unit
) {
    var route by rememberSaveable { mutableStateOf("home") }
    LaunchedEffect(route) { onSubrouteChanged(route != "home") }
    val persistedTabController = LocalHomeSessionsTabController.current
    var homeSessionsTab by rememberSaveable { mutableIntStateOf(persistedTabController.selectedTabIndex) }
    LaunchedEffect(persistedTabController.selectedTabIndex) {
        homeSessionsTab = persistedTabController.selectedTabIndex
    }
    var grouping by rememberSaveable { mutableStateOf(RecentGrouping.TIME) }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.sessionSearchQuery) {
        if (state.sessionSearchQuery.isNotEmpty() && !searchExpanded) {
            searchExpanded = true
        }
    }
    var quickPlatform by remember { mutableStateOf<String?>(null) }
    var quickSelection by remember { mutableStateOf<String?>(null) }
    var quickDragging by remember { mutableStateOf(false) }
    val quickBounds = remember { mutableMapOf<String, Rect>() }
    val savedLists = rememberSaveableStateHolder()

    val uiConfig = LocalUiConfig.current
    val engineeringHubEnabled = LocalEngineeringHubController.current.enabled
    val derived = remember(
        state.sessions,
        state.connMeta,
        state.statusLine,
        state.directoryAccounts,
        state.fixtureScenario,
        state.offlineDemoMode,
        uiConfig.homeSectionOrder,
        engineeringHubEnabled
    ) {
        HomeHeadlessPresenter.derive(
            state = state,
            configuredSectionOrder = uiConfig.homeSectionOrder,
            engineeringHubEnabled = engineeringHubEnabled
        )
    }
    val sessions = derived.sortedSessions
    val byPlatform = derived.sessionsByPlatform
    val visiblePlatforms = derived.visiblePlatforms
    val offline = derived.offline
    val loading = derived.loading
    val running = derived.runningSessions
    val accountsByPlatform = derived.accountsByPlatform
    val homeSectionOrder = derived.effectiveSectionOrder
    val projectActions = LocalProjectActions.current
    LaunchedEffect(route) { projectActions?.select?.invoke(if (route == "unassigned") "" else null) }
    val projectNames = state.projectNames
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberSystemReduceMotion()
    val night = state.nightMode
    val palette = state.themePalette

    fun closeQuick() {
        quickPlatform = null
        quickSelection = null
        quickDragging = false
        quickBounds.clear()
    }

    fun showQuick(platform: String, byHold: Boolean) {
        if (byPlatform[platform].isNullOrEmpty()) return
        closeQuick()
        quickPlatform = platform
        if (byHold) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun dragQuick(point: Offset) {
        quickDragging = true
        val next = quickBounds.entries.firstOrNull { point in it.value }?.key
        if (next != null && quickSelection != next) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        quickSelection = next
    }

    fun releaseQuick() {
        val target = byPlatform[quickPlatform].orEmpty().firstOrNull { it.id == quickSelection }
        if (quickDragging || target != null) closeQuick()
        target?.let(onOpenSession)
    }

    BackHandler(enabled = quickPlatform != null || searchExpanded || route != "home") {
        when {
            quickPlatform != null -> closeQuick()
            searchExpanded -> {
                searchExpanded = false
                if (state.sessionSearchQuery.isNotEmpty()) onSearchSessions("")
            }
            else -> route = "home"
        }
    }

    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val headerPadTopDp = if (headerHeightPx > 0) {
        with(density) { headerHeightPx.toDp() }
    } else {
        statusTopDp + if (route == "recent") 108.dp else 74.dp
    }

    Box(modifier = Modifier.fillMaxSize()) {
        JournalBackdrop(night)

        savedLists.SaveableStateProvider(if (route == "recent") "$route-${grouping.name}" else route) {
            val listState = rememberLazyListState()
            when (route) {
                "home" -> {
                    val pendingController = LocalPendingInteractionsController.current
                    val pendingState = pendingController?.state?.collectAsState()?.value
                    val hasPendingBanner = pendingState?.items()?.isNotEmpty() == true
                    val hasUpdateBanner = state.appUpdate.hasUnreadUpdate || state.appUpdate.downloading
                    val logicalSectionKeys = remember(homeSectionOrder, hasUpdateBanner, hasPendingBanner, state.globalChanges) {
                        buildHomeLogicalSectionKeys(
                            homeSectionOrder = homeSectionOrder,
                            hasUpdateBanner = hasUpdateBanner,
                            globalChanges = state.globalChanges,
                            hasPendingBanner = hasPendingBanner
                        )
                    }
                    var homeLaidOut by remember(uiConfig.revision, uiConfig.contentSha256) { mutableStateOf(false) }
                    HomeUiLayoutViewportAnchor(
                        listState = listState,
                        homeSectionOrder = homeSectionOrder,
                        hasUpdateBanner = hasUpdateBanner,
                        hasPendingBanner = hasPendingBanner,
                        logicalSectionKeys = logicalSectionKeys,
                        sectionKeyOf = { section ->
                            when (section) {
                                HomeLayoutSection.SESSIONS -> "journal_home_sessions"
                                HomeLayoutSection.PLATFORMS_QUOTA -> "journal_platform_ledger"
                                HomeLayoutSection.PROJECT_HUB -> "journal_project_folio"
                            }
                        }
                    )
                    HomeUiLayoutMountProof(
                        uiConfig = uiConfig,
                        targetPage = "platform_home_paper",
                        homeLaidOut = homeLaidOut
                    )
                    val pullState = rememberPullToRefreshState()
                    PullToRefreshBox(
                        isRefreshing = loading,
                        onRefresh = onRefresh,
                        state = pullState,
                        indicator = {
                            PullToRefreshDefaults.Indicator(
                                state = pullState,
                                isRefreshing = loading,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = headerPadTopDp)
                            )
                        },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { coords ->
                                    if (!homeLaidOut && coords.size.width > 0 && coords.size.height > 0) {
                                        homeLaidOut = true
                                    }
                                },
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = headerPadTopDp + 10.dp,
                                bottom = navBottomDp + 96.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            if (state.offlineDemoMode) {
                                item(key = "journal_offline_demo_pill") {
                                    PaperOfflineDemoActivePill(
                                        night = night,
                                        palette = palette,
                                        onReset = onResetOfflineDemo,
                                        onExit = onExitOfflineDemo
                                    )
                                }
                            }
                            if (hasPendingBanner) {
                                item(key = "journal_pending_banner") {
                                    PendingInteractionHomeBanner(
                                        sessions = sessions,
                                        night = night,
                                        palette = palette,
                                        paper = true,
                                        onOpenSession = onOpenSession
                                    )
                                }
                            }
                            if (state.appUpdate.hasUnreadUpdate || state.appUpdate.downloading) {
                                item(key = "journal_update") {
                                    JournalUpdateNotice(state.appUpdate, night, palette, onOpenUpdate, onDismissUpdate)
                                }
                            }
                            if (state.sessionSearchQuery.isNotBlank()) {
                                item(key = "journal_home_search_results") {
                                    val searchMatches = remember(
                                        sessions,
                                        state.sessionSearchRemoteResults,
                                        state.sessionSearchQuery
                                    ) {
                                        HomeSessionSearchEngine.filterAndMerge(
                                            loaded = sessions,
                                            remote = state.sessionSearchRemoteResults,
                                            rawQuery = state.sessionSearchQuery
                                        )
                                    }
                                    JournalHomeSearchResultsCard(
                                        matches = searchMatches,
                                        loading = state.sessionSearchLoading,
                                        night = night,
                                        palette = palette,
                                        archivingIds = state.archivingSessionIds,
                                        onOpenSession = onOpenSession,
                                        onRequestArchiveSession = onRequestArchiveSession
                                    )
                                }
                            } else {
                            homeSectionOrder.forEach { section ->
                                when (section) {
                                    HomeLayoutSection.SESSIONS -> item(key = "journal_home_sessions") {
                                        Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                            val sessionsPhase = resolveHomeSessionsSurfacePhase(
                                                sessionCount = sessions.size,
                                                loading = loading
                                            )
                                            AnimatedContent(
                                                targetState = sessionsPhase,
                                                transitionSpec = {
                                                    brandStarburstSurfaceTransition(
                                                        paper = true,
                                                        reduceMotion = reduceMotion
                                                    )
                                                },
                                                label = "paper_home_sessions_phase"
                                            ) { phase ->
                                                when (phase) {
                                                    HomeSessionsSurfacePhase.LOADING -> BrandStarburstLoader(
                                                        label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_paper_syncing_sessions),
                                                        night = night,
                                                        palette = palette,
                                                        paper = true,
                                                        reduceMotion = reduceMotion
                                                    )
                                                    HomeSessionsSurfacePhase.EMPTY -> Column(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                                        horizontalAlignment = Alignment.CenterHorizontally
                                                    ) {
                                                        BrandStarburstEmptyState(
                                                            title = stringResource(if (offline) R.string.home_empty_offline_title else R.string.home_paper_empty_title),
                                                            subtitle = stringResource(
                                                                if (offline) R.string.home_paper_empty_offline_subtitle
                                                                else R.string.home_paper_empty_subtitle
                                                            ),
                                                            night = night,
                                                            palette = palette,
                                                            paper = true,
                                                            reduceMotion = reduceMotion
                                                        )
                                                        PaperOfflineDemoEmptyActions(
                                                            night = night,
                                                            palette = palette,
                                                            onScanQr = onScanPairingQr,
                                                            onTryDemo = onEnterOfflineDemo,
                                                            onConnectPc = onOpenConnectionSettings
                                                        )
                                                    }
                                                    HomeSessionsSurfacePhase.CONTENT -> JournalHomeSessionsCard(
                                                        sessions = sessions,
                                                        offline = offline,
                                                        loading = loading,
                                                        selectedTabIndex = homeSessionsTab,
                                                        onSelectTab = {
                                                            homeSessionsTab = it
                                                            persistedTabController.onSelectTab(it)
                                                        },
                                                        night = night,
                                                        palette = palette,
                                                        onOpenSession = onOpenSession,
                                                        onRequestArchiveSession = onRequestArchiveSession,
                                                        onShowMore = { route = "recent" }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    HomeLayoutSection.PLATFORMS_QUOTA -> item(key = "journal_platform_ledger") {
                                        Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                            JournalPlatformLedgerSection(
                                                platforms = visiblePlatforms,
                                                byPlatform = byPlatform,
                                                accountsByPlatform = accountsByPlatform,
                                                night = night,
                                                palette = palette,
                                                onOpenPlatform = { route = "platform:$it" },
                                                onQuick = { showQuick(it, false) },
                                                onHold = { showQuick(it, true) },
                                                onMove = ::dragQuick,
                                                onRelease = ::releaseQuick,
                                                onCancel = ::closeQuick,
                                                onOpenHeatmap = { onOpenUsageHeatmap(null) }
                                            )
                                        }
                                    }
                                    HomeLayoutSection.PROJECT_HUB -> item(key = "journal_project_folio") {
                                        Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                            JournalProjectFolderSection(
                                                summary = state.projectHub,
                                                night = night,
                                                palette = palette,
                                                showArchitecture = state.developerArchitecture,
                                                onOpenArchitecture = onOpenArchitecture,
                                                onOpenTab = onOpenProjectHub
                                            )
                                        }
                                    }
                                }
                            }
                            if (state.hasMoreSessions) {
                                item(key = "journal_home_load_more_sessions") {
                                    JournalLoadMoreSessionsFooter(
                                        loadedCount = sessions.size,
                                        totalCount = state.totalSessionCount,
                                        loading = state.loadingMoreSessions,
                                        night = night,
                                        palette = palette,
                                        onLoadMore = onLoadMoreSessions
                                    )
                                }
                            }
                            globalChangeEntries(state)
                            }
                        }
                    }
                }
                "recent" -> {
                    val searching = state.sessionSearchQuery.isNotBlank()
                    val filteredRecent = remember(sessions, state.sessionSearchRemoteResults, state.sessionSearchQuery) {
                        if (searching) {
                            HomeSessionSearchEngine.filterAndMerge(sessions, state.sessionSearchRemoteResults, state.sessionSearchQuery)
                        } else sessions
                    }
                    val recentPhase = resolveHomeSessionsSurfacePhase(
                        sessionCount = filteredRecent.size,
                        loading = loading && !searching
                    )
                    AnimatedContent(
                        targetState = recentPhase,
                        transitionSpec = {
                            brandStarburstSurfaceTransition(paper = true, reduceMotion = reduceMotion)
                        },
                        label = "paper_recent_phase"
                    ) { phase ->
                        when (phase) {
                            HomeSessionsSurfacePhase.LOADING -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstLoader(
                                    label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_paper_syncing_sessions),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.EMPTY -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstEmptyState(
                                    title = stringResource(R.string.home_paper_empty_recent_title),
                                    subtitle = stringResource(R.string.home_paper_empty_recent_subtitle),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                                listState, localizedRecentGroups(filteredRecent, grouping, projectNames), night, palette, onOpenSession,
                                showPlatform = grouping != RecentGrouping.PLATFORM,
                                topPadding = headerPadTopDp + 8.dp,
                                archivingIds = state.archivingSessionIds,
                                onArchiveSession = onRequestArchiveSession,
                                footer = if (!searching && state.hasMoreSessions) {
                                    {
                                        JournalLoadMoreSessionsFooter(
                                            loadedCount = sessions.size,
                                            totalCount = state.totalSessionCount,
                                            loading = state.loadingMoreSessions,
                                            night = night,
                                            palette = palette,
                                            onLoadMore = onLoadMoreSessions
                                        )
                                    }
                                } else null
                            )
                        }
                    }
                }
                "unassigned" -> {
                    val unassignedSessions = projectActions?.unassigned?.invoke()?.map { it.forTheme() }
                        ?: derived.unassignedSessions
                    val unassignedPhase = resolveHomeSessionsSurfacePhase(
                        sessionCount = unassignedSessions.size,
                        loading = derived.initialLoading
                    )
                    AnimatedContent(
                        targetState = unassignedPhase,
                        transitionSpec = {
                            brandStarburstSurfaceTransition(paper = true, reduceMotion = reduceMotion)
                        },
                        label = "paper_unassigned_phase"
                    ) { phase ->
                        when (phase) {
                            HomeSessionsSurfacePhase.LOADING -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstLoader(
                                    label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_paper_loading_unassigned),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.EMPTY -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstEmptyState(
                                    title = stringResource(R.string.home_empty_unassigned_title),
                                    subtitle = stringResource(R.string.home_paper_empty_unassigned_subtitle),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                                listState, mapOf("" to unassignedSessions),
                                night, palette, onOpenSession, emptyLabel = stringResource(R.string.home_empty_unassigned_title),
                                topPadding = headerPadTopDp + 8.dp, archivingIds = state.archivingSessionIds,
                                onArchiveSession = onRequestArchiveSession
                            )
                        }
                    }
                }
                "running" -> {
                    val runningPhase = resolveHomeSessionsSurfacePhase(
                        sessionCount = running.size,
                        loading = derived.initialLoading
                    )
                    AnimatedContent(
                        targetState = runningPhase,
                        transitionSpec = {
                            brandStarburstSurfaceTransition(paper = true, reduceMotion = reduceMotion)
                        },
                        label = "paper_running_phase"
                    ) { phase ->
                        when (phase) {
                            HomeSessionsSurfacePhase.LOADING -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstLoader(
                                    label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_paper_checking_running),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.EMPTY -> Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                            ) {
                                BrandStarburstEmptyState(
                                    title = stringResource(R.string.home_paper_empty_running_title),
                                    subtitle = stringResource(R.string.home_paper_empty_running_subtitle),
                                    night = night,
                                    palette = palette,
                                    paper = true,
                                    reduceMotion = reduceMotion
                                )
                            }
                            HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                                listState, mapOf("" to running), night, palette, onOpenSession, emptyLabel = stringResource(R.string.home_paper_empty_running_title),
                                topPadding = headerPadTopDp + 8.dp,
                                archivingIds = state.archivingSessionIds,
                                onArchiveSession = onRequestArchiveSession
                            )
                        }
                    }
                }
                else -> {
                    val platform = route.removePrefix("platform:")
                    val platformLabel = localizedPlatformName(platform)
                    val searching = state.sessionSearchQuery.isNotBlank()
                    val platformSessions = remember(
                        derived,
                        platform,
                        sessions,
                        state.sessionSearchRemoteResults,
                        state.sessionSearchQuery
                    ) {
                        if (searching) {
                            HomeSessionSearchEngine.filterAndMerge(
                                loaded = sessions,
                                remote = state.sessionSearchRemoteResults,
                                rawQuery = state.sessionSearchQuery
                            ).filter { it.agent.equals(platform, ignoreCase = true) }
                        } else {
                            derived.sessionsForPlatform(platform)
                        }
                    }
                    val accounts = derived.accountsByPlatform[platform]
                        ?: directoryAccounts(state, platform, platformSessions)
                    val platformPhase = resolveHomeSessionsSurfacePhase(
                        sessionCount = platformSessions.size,
                        loading = derived.initialLoading
                    )
                    AnimatedContent(
                        targetState = platformPhase,
                        transitionSpec = {
                            brandStarburstSurfaceTransition(paper = true, reduceMotion = reduceMotion)
                        },
                        label = "paper_platform_phase"
                    ) { phase ->
                        when (phase) {
                            HomeSessionsSurfacePhase.LOADING,
                            HomeSessionsSurfacePhase.EMPTY -> LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = headerPadTopDp + 8.dp,
                                    bottom = 104.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                item(key = "account") {
                                    AccountPanel(accounts, night, palette)
                                }
                                item(key = "journal_platform_state") {
                                    if (phase == HomeSessionsSurfacePhase.LOADING) {
                                        BrandStarburstLoader(
                                            label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_paper_syncing_platform, platformLabel),
                                            night = night,
                                            palette = palette,
                                            paper = true,
                                            reduceMotion = reduceMotion
                                        )
                                    } else {
                                        BrandStarburstEmptyState(
                                            title = stringResource(R.string.home_paper_empty_platform_title, platformLabel),
                                            subtitle = stringResource(R.string.home_empty_recent_subtitle),
                                            night = night,
                                            palette = palette,
                                            paper = true,
                                            reduceMotion = reduceMotion
                                        )
                                    }
                                }
                            }
                            HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                                listState, mapOf("" to platformSessions), night, palette, onOpenSession,
                                header = { AccountPanel(accounts, night, palette) },
                                showPlatform = false,
                                topPadding = headerPadTopDp + 8.dp,
                                autoGroupAndFoldSubagents = true,
                                archivingIds = state.archivingSessionIds,
                                onArchiveSession = onRequestArchiveSession,
                                footer = if (!searching && state.hasMoreSessions) {
                                    {
                                        JournalLoadMoreSessionsFooter(
                                            loadedCount = sessions.size,
                                            totalCount = state.totalSessionCount,
                                            loading = state.loadingMoreSessions,
                                            night = night,
                                            palette = palette,
                                            onLoadMore = onLoadMoreSessions
                                        )
                                    }
                                } else null
                            )
                        }
                    }
                }
            }
        }

        // Pure-Paper top status-bar fade mask so scrolled text never collides with status icons
        val paperTopFade = JournalPaper.page(night)
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(statusTopDp + 28.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to paperTopFade,
                        0.65f to paperTopFade,
                        0.85f to paperTopFade.copy(alpha = 0.45f),
                        1.00f to Color.Transparent
                    )
                )
        )

        // Top Editorial Masthead (pinned cotton paper surface + double ink rule)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .background(JournalPaper.folio(night))
                .statusBarsPadding()
        ) {
            val toggleSearch: () -> Unit = {
                if (searchExpanded) {
                    searchExpanded = false
                    if (state.sessionSearchQuery.isNotEmpty()) onSearchSessions("")
                } else {
                    searchExpanded = true
                }
            }
            if (route == "home") {
                JournalEditorialMasthead(
                    fixtureScenario = state.fixtureScenario,
                    offlineDemoMode = state.offlineDemoMode,
                    offline = offline,
                    rttMs = state.rttMs,
                    hasAvailableUpdate = state.appUpdate.availableRelease != null,
                    night = night,
                    palette = palette,
                    notificationsReady = notificationsReady,
                    onOpenTelemetry = onOpenTelemetry,
                    onOpenCreateSession = { onOpenCreateSession("codex") },
                    onToggleNotifications = onToggleNotifications,
                    onToggleNight = onToggleNight,
                    onOpenSettings = onOpenSettings,
                    onToggleSearch = toggleSearch,
                    searchActive = searchExpanded
                )
            } else {
                val activePlatform = route.takeIf { it.startsWith("platform:") }?.removePrefix("platform:")
                JournalSubrouteHeader(
                    title = when (route) {
                        "recent" -> stringResource(R.string.home_paper_subroute_recent_title)
                        "unassigned" -> stringResource(R.string.home_unassigned_name)
                        "running" -> stringResource(R.string.home_paper_subroute_running_title)
                        else -> localizedPlatformName(route.removePrefix("platform:"))
                    },
                    subtitle = when (route) {
                        "recent" -> stringResource(R.string.home_paper_subroute_recent_sub, sessions.size)
                        "unassigned" -> stringResource(R.string.home_paper_subroute_unassigned_sub)
                        "running" -> stringResource(R.string.home_paper_subroute_running_sub, running.size)
                        else -> stringResource(R.string.home_paper_subroute_platform_sub, byPlatform[activePlatform].orEmpty().size)
                    },
                    platform = activePlatform,
                    night = night,
                    palette = palette,
                    onBack = { route = "home" },
                    onHeatmap = activePlatform?.let { p -> { onOpenUsageHeatmap(p) } },
                    onCreate = if (activePlatform == "codex" || activePlatform == "antigravity" || route == "recent") {
                        { onOpenCreateSession(activePlatform ?: "codex") }
                    } else null,
                    onRefresh = onRefresh,
                    onToggleSearch = toggleSearch,
                    searchActive = searchExpanded
                )
                if (route == "recent") {
                    JournalGroupingUnderlineTabs(
                        grouping = grouping,
                        night = night,
                        palette = palette,
                        onSelect = { grouping = it }
                    )
                }
            }
            if (searchExpanded) {
                JournalHomeSearchBar(
                    query = state.sessionSearchQuery,
                    loading = state.sessionSearchLoading,
                    night = night,
                    palette = palette,
                    onQueryChange = onSearchSessions,
                    onClose = {
                        searchExpanded = false
                        if (state.sessionSearchQuery.isNotEmpty()) onSearchSessions("")
                    }
                )
            }
            JournalEditorialRule(night = night, modifier = Modifier.padding(horizontal = 16.dp))
        }

        if (route == "home") bottomNav(Modifier.align(Alignment.BottomCenter))

        // Quick-Jump Stationery Popup for Platform Long-Press
        quickPlatform?.let { platform ->
            JournalDirectoryQuickJump(
                platform = platform,
                latest = derived.quickJumpSessionsForPlatform(platform),
                quickSelection = quickSelection,
                quickBounds = quickBounds,
                night = night,
                palette = palette,
                closeQuick = ::closeQuick,
                onOpenSession = onOpenSession
            )
        }
    }
}

@Composable
private fun PaperOfflineDemoActivePill(
    night: Boolean,
    palette: String,
    onReset: () -> Unit,
    onExit: () -> Unit
) {
    val stamp = JournalPaper.stamp(palette, night)
    val ink = JournalPaper.ink(night)
    val noteBg = JournalPaper.note(night)
    val cardBg = JournalPaper.card(night)
    val rule = JournalPaper.rule(night)
    val shape = RoundedCornerShape(6.dp)
    val pillDesc = stringResource(R.string.demo_active_pill_desc)
    val resetDesc = stringResource(R.string.demo_reset_pill_desc)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .clip(shape)
                .background(noteBg)
                .border(0.9.dp, stamp.copy(alpha = if (night) 0.52f else 0.42f), shape)
                .semantics { contentDescription = pillDesc }
                .clickable(role = Role.Button, onClick = onExit)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(stamp)
            )
            Text(
                text = stringResource(R.string.demo_active_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = if (night) ink else stamp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(shape)
                .background(cardBg)
                .border(0.9.dp, rule, shape)
                .semantics { contentDescription = resetDesc }
                .clickable(role = Role.Button, onClick = onReset)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = stringResource(R.string.demo_reset_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PaperOfflineDemoEmptyActions(
    night: Boolean,
    palette: String,
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    onConnectPc: () -> Unit
) {
    val stamp = JournalPaper.stamp(palette, night)
    val ink = JournalPaper.ink(night)
    val cardBg = JournalPaper.card(night)
    val rule = JournalPaper.rule(night)
    val paperInk = JournalPaper.onSeal(night)
    val shape = RoundedCornerShape(6.dp)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(shape)
                .background(stamp)
                .clickable(role = Role.Button, onClick = onScanQr)
                .padding(horizontal = 16.dp, vertical = 11.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QrScanIcon(tint = paperInk, size = 16.dp)
                Text(
                    text = stringResource(R.string.qr_scanner_cta_scan),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = paperInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(shape)
                    .background(cardBg)
                    .border(0.9.dp, stamp.copy(alpha = 0.55f), shape)
                    .clickable(role = Role.Button, onClick = onTryDemo)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.demo_cta_try_offline),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = stamp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(shape)
                    .background(cardBg)
                    .border(0.9.dp, rule, shape)
                    .clickable(role = Role.Button, onClick = onConnectPc)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.demo_cta_connect_pc),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
