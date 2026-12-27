package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.block.host.V3DivBlockHost
import com.lumi.agentpocket.core.port.HomeEmptyStateMode
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.material.engine.LocalMaterialThemeV3
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnifiedHomeScreen(
    state: DirectoryProjection,
    onOpenSession: (SessionProjection) -> Unit,
    onRefresh: () -> Unit,
    onLoadMoreSessions: () -> Unit = {},
    onLoadPlatformSessions: (String, Boolean) -> Unit = { _, _ -> },
    onLaunchPlatformBrowserBridge: (String) -> Unit = {},
    onSearchSessions: (String) -> Unit = {},
    onToggleNight: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onCyclePalette: () -> Unit = {},
    onOpenTelemetry: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: (Long) -> Unit,
    onOpenCreateSession: (String) -> Unit = {},
    onRequestArchiveSession: (SessionProjection) -> Unit = {},
    onOpenUsageHeatmap: (String?) -> Unit = {},
    onOpenProjectHub: (Int) -> Unit = {},
    onOpenArchitecture: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") notificationsReady: Boolean = false,
    @Suppress("UNUSED_PARAMETER") onToggleNotifications: () -> Unit = {},
    onEnterOfflineDemo: () -> Unit = {},
    onExitOfflineDemo: () -> Unit = {},
    onResetOfflineDemo: () -> Unit = {},
    onOpenConnectionSettings: () -> Unit = {},
    onScanPairingQr: () -> Unit = {},
    onSubrouteChanged: (Boolean) -> Unit = {},
    bottomNav: @Composable (Modifier) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current

    var route by rememberSaveable { mutableStateOf("home") }
    val savedLists = rememberSaveableStateHolder()
    val search = rememberHomeDirectorySearch(state, savedLists, onSearchSessions)
    val navigationCovered = route != "home" || search.expanded
    LaunchedEffect(navigationCovered) { onSubrouteChanged(navigationCovered) }
    var homeSessionsTab by rememberSaveable { mutableIntStateOf(HomeSessionsTab.DEFAULT_INDEX) }
    var grouping by rememberSaveable { mutableStateOf(RecentGrouping.TIME) }
    var showArchivedInRecent by rememberSaveable { mutableStateOf(false) }
    var archivedRefreshNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(route) {
        if (route != "recent" && showArchivedInRecent) {
            showArchivedInRecent = false
        }
    }
    var quickPlatform by remember { mutableStateOf<String?>(null) }
    var quickSelection by remember { mutableStateOf<String?>(null) }
    var quickDragging by remember { mutableStateOf(false) }
    val quickBounds = remember { mutableMapOf<String, Rect>() }

    val engineeringHubEnabled = LocalEngineeringHubController.current.enabled
    val hostHub = LocalHostHubController.current
    val hasPairedHost = remember(state.hasPairedHost, hostHub.index) {
        state.hasPairedHost || resolveHasPairedHost(hostHub.index)
    }
    val activeHostLabel = remember(hostHub.index) {
        hostHub.index.activeEntry().alias.trim()
    }
    val derived = remember(
        state.sessions,
        state.connMeta,
        state.statusLine,
        state.directoryAccounts,
        state.platformDescriptors,
        state.platformCounts,
        state.platformSessionsByAgent,
        state.fixtureScenario,
        state.offlineDemoMode,
        engineeringHubEnabled,
        hasPairedHost,
    ) {
        HomeHeadlessPresenter.derive(
            state = state,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = engineeringHubEnabled,
            hasPairedHost = hasPairedHost,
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
    val emptyStateMode = derived.emptyStateMode
    val activePlatform = route.takeIf { it.startsWith("platform:") }?.removePrefix("platform:")

    val projectActions = LocalProjectActions.current
    val boardHost = LocalProjectBoardHost.current
    val boardState = boardHost?.controller?.uiState?.collectAsStateWithLifecycle()?.value
    val homeBoards = if (state.offlineDemoMode) emptyList() else boardState?.boards.orEmpty()
    var showBoardsSwitcher by remember { mutableStateOf(false) }
    val homeCoroutineScope = rememberCoroutineScope()
    LaunchedEffect(route) { projectActions?.select?.invoke(if (route == "unassigned") "" else null) }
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
        if (next != null && quickSelection != next) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        quickSelection = next
    }

    fun releaseQuick() {
        val target = byPlatform[quickPlatform].orEmpty().firstOrNull { it.id == quickSelection }
        if (quickDragging || target != null) closeQuick()
        target?.let(onOpenSession)
    }

    val onDirectoryBack = HomeDirectoryBackHandler(
        search = search,
        inSubroute = route != "home",
        quickOpen = quickPlatform != null,
        closeQuick = ::closeQuick,
        goHome = {
            if (route == "recent" && showArchivedInRecent) {
                showArchivedInRecent = false
            } else {
                route = "home"
            }
        },
    )

    val density = LocalDensity.current
    var headerHeightPx by rememberSaveable { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val fullscreenImmersive = LocalFullscreenModeController.current.enabled
    val applyStatusFadeMask = ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive,
    )
    val effectiveStatusTopDp = ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive,
    ).dp
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val headerPadTopDp = if (headerHeightPx > 0) {
        with(density) { headerHeightPx.toDp() }
    } else {
        effectiveStatusTopDp + if (route == "recent") 108.dp else if (tokens.capabilities.floatingChrome) {
            (
                HomeHeaderMetrics.HEADER_TOP_PADDING_DP +
                    HomeHeaderMetrics.MASTHEAD_HEIGHT_DP +
                    HomeHeaderMetrics.HEADER_BOTTOM_PADDING_DP
                ).dp
        } else {
            74.dp
        }
    }

    val navigationCoveredState = androidx.compose.runtime.rememberUpdatedState(navigationCovered)
    val fallbackHomeTopHeightPx = with(density) { headerPadTopDp.roundToPx() }
    val bottomDockHeightPx = with(density) { (navBottomDp + 64.dp).roundToPx() }
    val readHomeTopFadeHeightPx: () -> Int = remember(fallbackHomeTopHeightPx) {
        { headerHeightPx.takeIf { it > 0 } ?: fallbackHomeTopHeightPx }
    }
    val readHomeBottomFadeHeightPx: () -> Int = remember(bottomDockHeightPx) {
        { if (navigationCoveredState.value) 0 else bottomDockHeightPx }
    }

    provider.ViewportBackdropHost(
        tokens = tokens,
        captureContent = true,
        provideScreenBackdrop = true,
        content = { onScrollInProgress ->
            val packSurfaceMod = with(provider) {
                Modifier
                    .fillMaxSize()
                    .chromeContentFadeMask(
                        statusTopDp = if (applyStatusFadeMask) statusTopDp else 0.dp,
                        topEnabled = true,
                        navBottomDp = navBottomDp,
                        bottomEnabled = !navigationCovered,
                        topChromeHeightPx = readHomeTopFadeHeightPx,
                        bottomChromeHeightPx = readHomeBottomFadeHeightPx,
                    )
            }
            HomeDirectoryPackSurface(
                night = night,
                modifier = packSurfaceMod,
            ) { presentation ->
                        if (search.showingResults) {
                            HomeDirectoryResults(
                                state = state,
                                sessions = sessions,
                                savedLists = savedLists,
                                route = route,
                                paper = !tokens.capabilities.floatingChrome,
                                topPadding = headerPadTopDp + if (tokens.capabilities.floatingChrome) 4.dp else 8.dp,
                                onOpenSession = onOpenSession,
                                onRequestArchiveSession = onRequestArchiveSession,
                            )
                        } else {
                            val listKey = if (route == "recent") {
                                "$route-${if (showArchivedInRecent) "ARCHIVED" else grouping.name}"
                            } else {
                                route
                            }
                            savedLists.SaveableStateProvider(listKey) {
                                val listState = rememberLazyListState()
                                LaunchedEffect(listState, onScrollInProgress) {
                                    if (onScrollInProgress == null) return@LaunchedEffect
                                    snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                                        onScrollInProgress(scrolling)
                                    }
                                }
                                if (route == "home") {
                                    val pendingController = LocalPendingInteractionsController.current
                                    val pendingState = pendingController?.state?.collectAsState()?.value
                                    val hasPendingBanner = pendingState?.items()?.isNotEmpty() == true
                                    val hasUpdateBanner = state.appUpdate.hasUnreadUpdate || state.appUpdate.downloading
                                    val logicalSectionKeys = remember(
                                        homeSectionOrder,
                                        hasUpdateBanner,
                                        hasPendingBanner,
                                        state.offlineDemoMode,
                                        homeBoards.isNotEmpty(),
                                        state.hasMoreSessions,
                                        state.globalChanges,
                                    ) {
                                        buildHomeLogicalSectionKeys(
                                            homeSectionOrder = homeSectionOrder,
                                            hasUpdateBanner = hasUpdateBanner,
                                            globalChanges = state.globalChanges,
                                            hasPendingBanner = hasPendingBanner,
                                            hasOfflineDemoPill = state.offlineDemoMode,
                                            hasProjectBoards = homeBoards.isNotEmpty(),
                                            hasMoreSessions = state.hasMoreSessions,
                                        )
                                    }
                                    HomeUiLayoutViewportAnchor(
                                        listState = listState,
                                        homeSectionOrder = homeSectionOrder,
                                        hasUpdateBanner = hasUpdateBanner,
                                        hasPendingBanner = hasPendingBanner,
                                        hasOfflineDemoPill = state.offlineDemoMode,
                                        logicalSectionKeys = logicalSectionKeys,
                                        sectionKeyOf = { section ->
                                            when (section) {
                                                HomeLayoutSection.SESSIONS -> "home_sessions_tabs"
                                                HomeLayoutSection.PLATFORMS_QUOTA -> "platforms_grid"
                                                HomeLayoutSection.PROJECT_HUB -> "home_project_hub"
                                            }
                                        },
                                    )
                                    val pullState = rememberPullToRefreshState()
                                    PullToRefreshBox(
                                        isRefreshing = loading,
                                        onRefresh = {
                                            boardHost?.controller?.refreshBoards(force = true)
                                            onRefresh()
                                        },
                                        state = pullState,
                                        indicator = {
                                            PullToRefreshDefaults.Indicator(
                                                state = pullState,
                                                isRefreshing = loading,
                                                modifier = Modifier
                                                    .align(Alignment.TopCenter)
                                                    .padding(top = headerPadTopDp),
                                            )
                                        },
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        val homeDivBlock = LocalV3DynamicCatalog.current.blockForSlot("home")
                                        val activeV3Theme = LocalMaterialThemeV3.current
                                        LazyColumn(
                                            state = listState,
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = headerPadTopDp + if (tokens.capabilities.floatingChrome) 4.dp else 10.dp,
                                                bottom = navBottomDp + 104.dp,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(tokens.metrics.homeSectionSpacing),
                                        ) {
                                            if (state.offlineDemoMode) {
                                                item(key = "offline_demo_pill") {
                                                    UnifiedOfflineDemoActivePill(
                                                        onReset = onResetOfflineDemo,
                                                        onExit = onExitOfflineDemo,
                                                        tokens = tokens,
                                                        provider = provider,
                                                    )
                                                }
                                            }
                                            if (hasPendingBanner) {
                                                item(key = "pending_interactions_banner") {
                                                    PendingInteractionHomeBanner(
                                                        sessions = sessions,
                                                        night = night,
                                                        palette = palette,
                                                        paper = !tokens.capabilities.floatingChrome,
                                                        onOpenSession = onOpenSession,
                                                    )
                                                }
                                            }
                                            if (
                                                engineeringHubEnabled &&
                                                state.projectHub.collabAvailable &&
                                                (state.projectHub.collabConflicts > 0 || state.projectHub.collabWaitingDirector > 0)
                                            ) {
                                                item(key = "collab_home_conflict_banner") {
                                                    CollabHomeConflictBanner(
                                                        summary = state.projectHub,
                                                        onOpenCollab = { onOpenProjectHub(HubPage.Collab.tabIndex) },
                                                    )
                                                }
                                            }
                                            if (hasUpdateBanner) {
                                                item(key = "update") {
                                                    AppUpdateBanner(
                                                        update = state.appUpdate,
                                                        night = night,
                                                        palette = palette,
                                                        onOpenSheet = onOpenUpdate,
                                                        onDismiss = onDismissUpdate,
                                                    )
                                                }
                                            }
                                            if (homeDivBlock != null) {
                                                item(key = "v3_divkit_home_${homeDivBlock.id}_${homeDivBlock.version}") {
                                                    val divTokens = remember(tokens, activeV3Theme, night) {
                                                        if (V3CatalogRuntime.isV3SkinId(tokens.skinId)) {
                                                            activeV3Theme.tokensFor(night)
                                                        } else {
                                                            tokens.toDesignTokensV3()
                                                        }
                                                    }
                                                    V3DivBlockHost(
                                                        block = homeDivBlock,
                                                        tokens = divTokens,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                }
                                            }
                                            homeSectionOrder.forEach { section ->
                                                when (section) {
                                                    HomeLayoutSection.SESSIONS -> {
                                                        item(key = "home_sessions_tabs") {
                                                        val openArchivedFromHome: (() -> Unit)? =
                                                            if (!offline && !state.offlineDemoMode) {
                                                                {
                                                                    search.close()
                                                                    showArchivedInRecent = true
                                                                    route = "recent"
                                                                }
                                                            } else {
                                                                null
                                                            }
                                                        Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                                            HomeDirectorySessions(
                                                                presentation = presentation,
                                                                state = state,
                                                                sessions = sessions,
                                                                paper = !tokens.capabilities.floatingChrome,
                                                                offline = offline,
                                                                loading = loading,
                                                                selectedTabIndex = homeSessionsTab,
                                                                onSelectTab = { homeSessionsTab = it },
                                                                onOpenSession = onOpenSession,
                                                                onRequestArchiveSession = onRequestArchiveSession,
                                                                onShowMore = { route = "recent" },
                                                                onOpenArchived = openArchivedFromHome,
                                                            ) {
                                                                val sessionsPhase = resolveHomeSessionsSurfacePhase(
                                                                    sessionCount = sessions.size,
                                                                    loading = loading,
                                                                )
                                                                AnimatedContent(
                                                                    targetState = sessionsPhase,
                                                                    transitionSpec = {
                                                                        brandStarburstSurfaceTransition(
                                                                            paper = !tokens.capabilities.floatingChrome,
                                                                            reduceMotion = reduceMotion,
                                                                        )
                                                                    },
                                                                    label = "unified_home_sessions_phase",
                                                                ) { phase ->
                                                                    when (phase) {
                                                                        HomeSessionsSurfacePhase.LOADING -> BrandStarburstLoader(
                                                                            label = state.statusLine.takeIf { it.isNotBlank() }
                                                                                ?: stringResource(
                                                                                    if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_syncing_sessions
                                                                                    else R.string.home_syncing_sessions,
                                                                                ),
                                                                            night = night,
                                                                            palette = palette,
                                                                            paper = !tokens.capabilities.floatingChrome,
                                                                            reduceMotion = reduceMotion,
                                                                        )

                                                                        HomeSessionsSurfacePhase.EMPTY -> {
                                                                            val resolvedEmptyMode =
                                                                                if (emptyStateMode == HomeEmptyStateMode.ActiveSessions) {
                                                                                    HomeEmptyStateMode.ConnectedEmpty
                                                                                } else {
                                                                                    emptyStateMode
                                                                                }
                                                                            val firstReadyPlatform = HomeHeadlessPresenter.resolveFirstReadyPlatform(
                                                                                visiblePlatforms = visiblePlatforms,
                                                                                accountsByPlatform = accountsByPlatform,
                                                                            )
                                                                            UnifiedHomeEmptyStateCard(
                                                                                mode = resolvedEmptyMode,
                                                                                activeHostLabel = activeHostLabel,
                                                                                readyPlatforms = visiblePlatforms,
                                                                                firstReadyPlatform = firstReadyPlatform,
                                                                                onScanQr = onScanPairingQr,
                                                                                onTryDemo = if (state.offlineDemoMode) onResetOfflineDemo else onEnterOfflineDemo,
                                                                                onConnectPc = onOpenConnectionSettings,
                                                                                onRetryConnection = onRefresh,
                                                                                onStartFirstSession = onOpenCreateSession,
                                                                                onOpenArchived = {
                                                                                    search.close()
                                                                                    showArchivedInRecent = true
                                                                                    route = "recent"
                                                                                },
                                                                                tokens = tokens,
                                                                                provider = provider,
                                                                            )
                                                                        }

                                                                        HomeSessionsSurfacePhase.CONTENT -> UnifiedHomeSessionsSection(
                                                                            sessions = sessions,
                                                                            offline = offline,
                                                                            loading = loading,
                                                                            selectedTabIndex = homeSessionsTab,
                                                                            onSelectTab = { homeSessionsTab = it },
                                                                            onOpenSession = onOpenSession,
                                                                            onRequestArchiveSession = onRequestArchiveSession,
                                                                            onShowMore = { route = "recent" },
                                                                            onOpenArchived = openArchivedFromHome,
                                                                            tokens = tokens,
                                                                            provider = provider,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        }
                                                        if (homeBoards.isNotEmpty() && boardHost != null) {
                                                            item(key = "home_project_boards") {
                                                                HomeProjectBoardStrip(
                                                                    boards = homeBoards,
                                                                    hasUnread = { board -> boardState?.hasUnread(board) == true },
                                                                    richMediaClient = boardHost.richMediaClient,
                                                                    onOpenBoard = { board -> boardHost.onOpenBoard(board) },
                                                                    onOpenAllBoards = { showBoardsSwitcher = true },
                                                                    modifier = Modifier.testTag("home_section_project_boards"),
                                                                )
                                                            }
                                                        }
                                                    }

                                                    HomeLayoutSection.PLATFORMS_QUOTA -> item(key = "platforms_grid") {
                                                        UnifiedPlatformQuotaCard(
                                                            visiblePlatforms = visiblePlatforms,
                                                            sessionsByPlatform = byPlatform,
                                                            accountsByPlatform = accountsByPlatform,
                                                            onOpenPlatform = { route = "platform:$it" },
                                                            onOpenHeatmap = { onOpenUsageHeatmap(null) },
                                                            presentation = UnifiedQuotaCardPresentation.BENTO_UNFRAMED,
                                                            online = !offline,
                                                            loading = loading,
                                                            platformCounts = derived.platformCounts,
                                                            onQuickPlatform = { showQuick(it, false) },
                                                            onHoldPlatform = { showQuick(it, true) },
                                                            onMoveQuick = ::dragQuick,
                                                            onReleaseQuick = ::releaseQuick,
                                                            onCancelQuick = ::closeQuick,
                                                            modifier = Modifier.testTag(section.testTag),
                                                        )
                                                    }

                                                    HomeLayoutSection.PROJECT_HUB -> item(key = "home_project_hub") {
                                                        Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                                            when (tokens.capabilities.quotaLayout) {
                                                                QuotaLayoutMode.BENTO_RINGS -> HomeProjectHubBentoCard(
                                                                    summary = state.projectHub,
                                                                    night = night,
                                                                    palette = palette,
                                                                    showArchitecturePill = state.developerArchitecture,
                                                                    onOpenArchitecture = onOpenArchitecture,
                                                                    onOpenTab = onOpenProjectHub,
                                                                )

                                                                QuotaLayoutMode.EDITORIAL_LEDGER -> JournalProjectFolderSection(
                                                                    summary = state.projectHub,
                                                                    night = night,
                                                                    palette = palette,
                                                                    showArchitecture = state.developerArchitecture,
                                                                    onOpenArchitecture = onOpenArchitecture,
                                                                    onOpenTab = onOpenProjectHub,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            if (state.hasMoreSessions) {
                                                item(key = "home_load_more_sessions") {
                                                    UnifiedHomeLoadMoreFooter(
                                                        loadedCount = sessions.size,
                                                        totalCount = state.totalSessionCount,
                                                        loading = state.loadingMoreSessions,
                                                        onLoadMore = onLoadMoreSessions,
                                                        tokens = tokens,
                                                        provider = provider,
                                                    )
                                                }
                                            }
                                            globalChangeEntries(state)
                                        }
                                    }
                                } else {
                                    UnifiedHomeSubrouteContent(
                                        route = route,
                                        listState = listState,
                                        state = state,
                                        derived = derived,
                                        grouping = grouping,
                                        projectActions = projectActions,
                                        headerPadTopDp = headerPadTopDp,
                                        reduceMotion = reduceMotion,
                                        onOpenSession = onOpenSession,
                                        onRequestArchiveSession = onRequestArchiveSession,
                                        onLoadMoreSessions = onLoadMoreSessions,
                                        onLoadPlatformSessions = onLoadPlatformSessions,
                                        onLaunchPlatformBrowserBridge = onLaunchPlatformBrowserBridge,
                                        showArchivedInRecent = showArchivedInRecent,
                                        archivedRefreshNonce = archivedRefreshNonce,
                                        tokens = tokens,
                                        provider = provider,
                                    )
                                }
                            }
                }
            }
        },
        overlay = {
            provider.TopScrollEdge(
                tokens = tokens,
                statusTopDp = statusTopDp,
                compact = false,
                applyStatusFadeMask = applyStatusFadeMask,
            )

            UnifiedHomeTopChromeOverlay(
                route = route,
                state = state,
                offline = offline,
                sessionCount = sessions.size,
                runningCount = running.size,
                platformSessionCount = activePlatform?.let { derived.sessionCountForPlatform(it) } ?: sessions.size,
                grouping = grouping,
                archivedSelected = showArchivedInRecent,
                onHeaderHeightChanged = { headerHeightPx = it },
                onBackToHome = onDirectoryBack,
                onSelectGrouping = {
                    showArchivedInRecent = false
                    grouping = it
                },
                onSelectArchived = {
                    search.close()
                    showArchivedInRecent = true
                },
                onToggleArchived = {
                    if (showArchivedInRecent) {
                        showArchivedInRecent = false
                    } else {
                        search.close()
                        showArchivedInRecent = true
                    }
                },
                onOpenTelemetry = onOpenTelemetry,
                onOpenCreateSession = onOpenCreateSession,
                onToggleNight = onToggleNight,
                onOpenSettings = onOpenSettings,
                onOpenUsageHeatmap = onOpenUsageHeatmap,
                onRefresh = {
                    if (route == "recent" && showArchivedInRecent) {
                        archivedRefreshNonce++
                    } else {
                        boardHost?.controller?.refreshBoards(force = true)
                        onRefresh()
                        activePlatform?.let { onLoadPlatformSessions(it, true) }
                    }
                },
                search = search,
                tokens = tokens,
                provider = provider,
            )

            if (!navigationCovered) {
                if (!tokens.capabilities.floatingChrome) {
                    provider.BottomScrollEdge(
                        tokens = tokens,
                        baseHeightDp = navBottomDp + 64.dp,
                        compact = false,
                    )
                }
                bottomNav(Modifier.align(Alignment.BottomCenter))
            }

            quickPlatform?.let { platform ->
                UnifiedQuickJumpOverlay(
                    platform = platform,
                    latest = derived.quickJumpSessionsForPlatform(platform),
                    quickSelection = quickSelection,
                    quickBounds = quickBounds,
                    onClose = ::closeQuick,
                    onOpenSession = onOpenSession,
                    tokens = tokens,
                )
            }

            if (showBoardsSwitcher && boardHost != null && homeBoards.isNotEmpty()) {
                ProjectBoardsSwitcherSheet(
                    boards = homeBoards,
                    hasUnread = { board -> boardState?.hasUnread(board) == true },
                    richMediaClient = boardHost.richMediaClient,
                    onOpenBoard = { board ->
                        showBoardsSwitcher = false
                        boardHost.onOpenBoard(board)
                    },
                    onUnbindBoard = { board ->
                        homeCoroutineScope.launch {
                            boardHost.controller.unbindBoard(board.boardId)
                        }
                    },
                    onDismiss = { showBoardsSwitcher = false },
                )
            }
        },
    )
}
