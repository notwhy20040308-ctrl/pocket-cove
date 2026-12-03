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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlatformWorkbenchScreen(
    state: DirectoryProjection,
    onOpenSession: (SessionProjection) -> Unit,
    onRefresh: () -> Unit,
    onLoadMoreSessions: () -> Unit = {},
    onSearchSessions: (String) -> Unit = {},
    onToggleNight: () -> Unit = {},
    onCyclePalette: () -> Unit = {},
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
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberSystemReduceMotion()
    val night = state.nightMode
    val palette = state.themePalette
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge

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

    val contentBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val fullscreenImmersive = LocalFullscreenModeController.current.enabled
    val applyStatusFadeMask = ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive
    )
    val effectiveStatusTopDp = ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive
    ).dp
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val headerPadTopDp = if (headerHeightPx > 0) {
        with(density) { headerHeightPx.toDp() }
    } else {
        effectiveStatusTopDp + if (route == "recent") 108.dp else 64.dp
    }

    Box(Modifier.fillMaxSize()) {
        // Layer A + B: Atmospheric Aurora Backdrop + Full-Bleed Scrolling Lists (captured into contentBackdrop)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(contentBackdrop)
        ) {
            if (tokens.paper) JournalBackdrop(night) else DreamyStaticBackdrop(
                nightMode = night,
                palette = palette,
                modifier = Modifier.fillMaxSize()
            )
            // Scrolling CARD surfaces use 120Hz cached liquidGlassCardLite; no nested backdrop sampling needed
            CompositionLocalProvider(
                LocalBgBackdrop provides null,
                LocalContentBackdrop provides null
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (tokens.paper || !applyStatusFadeMask) Modifier else Modifier.statusBarContentFadeMask(statusTopDp))
                ) {
                    savedLists.SaveableStateProvider(if (route == "recent") "$route-${grouping.name}" else route) {
                    val listState = rememberLazyListState()
                    if (route == "home") {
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
                                    HomeLayoutSection.SESSIONS -> "home_sessions_tabs"
                                    HomeLayoutSection.PLATFORMS_QUOTA -> "platforms_grid"
                                    HomeLayoutSection.PROJECT_HUB -> "home_project_hub"
                                }
                            }
                        )
                        HomeUiLayoutMountProof(
                            uiConfig = uiConfig,
                            targetPage = "platform_home_glass",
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
                                    top = headerPadTopDp + 4.dp,
                                    bottom = navBottomDp + 104.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (state.offlineDemoMode) {
                                    item(key = "offline_demo_pill") {
                                        GlassOfflineDemoActivePill(
                                            night = night,
                                            accent = accent,
                                            inkMain = inkMain,
                                            onReset = onResetOfflineDemo,
                                            onExit = onExitOfflineDemo
                                        )
                                    }
                                }
                                if (hasPendingBanner) {
                                    item(key = "pending_interactions_banner") {
                                        PendingInteractionHomeBanner(
                                            sessions = sessions,
                                            night = night,
                                            palette = palette,
                                            paper = false,
                                            onOpenSession = onOpenSession
                                        )
                                    }
                                }
                                if (hasUpdateBanner) {
                                    item(key = "update") {
                                        AppUpdateBanner(state.appUpdate, night, palette, onOpenUpdate, onDismissUpdate)
                                    }
                                }
                                if (state.sessionSearchQuery.isNotBlank()) {
                                    item(key = "home_search_results") {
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
                                        GlassHomeSearchResultsCard(
                                            matches = searchMatches,
                                            loading = state.sessionSearchLoading,
                                            night = night,
                                            palette = palette,
                                            tokens = tokens,
                                            archivingIds = state.archivingSessionIds,
                                            onOpenSession = onOpenSession,
                                            onRequestArchiveSession = onRequestArchiveSession
                                        )
                                    }
                                } else {
                                homeSectionOrder.forEach { section ->
                                    when (section) {
                                        HomeLayoutSection.SESSIONS -> item(key = "home_sessions_tabs") {
                                            Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                                val sessionsPhase = resolveHomeSessionsSurfacePhase(
                                                    sessionCount = sessions.size,
                                                    loading = loading
                                                )
                                                AnimatedContent(
                                                    targetState = sessionsPhase,
                                                    transitionSpec = {
                                                        brandStarburstSurfaceTransition(
                                                            paper = false,
                                                            reduceMotion = reduceMotion
                                                        )
                                                    },
                                                    label = "glass_home_sessions_phase"
                                                ) { phase ->
                                                    when (phase) {
                                                        HomeSessionsSurfacePhase.LOADING -> BrandStarburstLoader(
                                                            label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_syncing_sessions),
                                                            night = night,
                                                            palette = palette,
                                                            paper = false,
                                                            reduceMotion = reduceMotion
                                                        )
                                                        HomeSessionsSurfacePhase.EMPTY -> Column(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                                            horizontalAlignment = Alignment.CenterHorizontally
                                                        ) {
                                                            BrandStarburstEmptyState(
                                                                title = stringResource(if (offline) R.string.home_empty_offline_title else R.string.home_empty_no_sessions_title),
                                                                subtitle = stringResource(
                                                                    if (offline) R.string.home_empty_offline_subtitle
                                                                    else R.string.home_empty_no_sessions_subtitle
                                                                ),
                                                                night = night,
                                                                palette = palette,
                                                                paper = false,
                                                                reduceMotion = reduceMotion
                                                            )
                                                            GlassOfflineDemoEmptyActions(
                                                                accent = accent,
                                                                inkMain = inkMain,
                                                                pillIdleBg = tokens.pillIdleBg,
                                                                glassEdge = glassEdge,
                                                                onScanQr = onScanPairingQr,
                                                                onTryDemo = onEnterOfflineDemo,
                                                                onConnectPc = onOpenConnectionSettings
                                                            )
                                                        }
                                                        HomeSessionsSurfacePhase.CONTENT -> HomeRecentSessionsCard(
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
                                        HomeLayoutSection.PLATFORMS_QUOTA -> item(key = "platforms_grid") {
                                            Column(
                                                modifier = Modifier.fillMaxWidth().testTag(section.testTag),
                                                verticalArrangement = Arrangement.spacedBy(9.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.home_section_platforms_quota),
                                                        fontSize = 12.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = inkSub,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    val heatmapFullDesc = stringResource(R.string.home_cd_usage_heatmap_full)
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(ContinuousCapsule)
                                                            .background(tokens.pillIdleBg)
                                                            .border(0.75.dp, glassEdge, ContinuousCapsule)
                                                            .semantics { contentDescription = heatmapFullDesc }
                                                            .clickable { onOpenUsageHeatmap(null) }
                                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                        ) {
                                                            UsageHeatmapGridIcon(accent, 12.5.dp)
                                                            Text(
                                                                text = stringResource(R.string.home_heatmap_recap),
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = inkMain,
                                                                maxLines = 1,
                                                                softWrap = false,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                                val bentoRows = remember(visiblePlatforms, accountsByPlatform) {
                                                    buildPlatformBentoRows(visiblePlatforms) { p ->
                                                        val accounts = accountsByPlatform[p].orEmpty()
                                                        extractPlatformPoolGauges(accounts.firstOrNull()).size >= 2
                                                    }
                                                }
                                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    bentoRows.forEach { row ->
                                                        when (row) {
                                                            is PlatformBentoRow.Wide -> {
                                                                val p = row.platform
                                                                PlatformQuotaGridTile(
                                                                    platform = p,
                                                                    sessions = derived.sessionsForPlatform(p),
                                                                    accounts = derived.accountsForPlatform(p),
                                                                    night = night,
                                                                    palette = palette,
                                                                    wideMode = true,
                                                                    onOpen = { route = "platform:$p" },
                                                                    onQuick = { showQuick(p, false) },
                                                                    onHold = { showQuick(p, true) },
                                                                    onMove = ::dragQuick,
                                                                    onRelease = ::releaseQuick,
                                                                    onCancel = ::closeQuick,
                                                                    modifier = Modifier.fillMaxWidth()
                                                                )
                                                            }
                                                            is PlatformBentoRow.PairRow -> {
                                                                Row(
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .height(IntrinsicSize.Max),
                                                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                                ) {
                                                                    listOfNotNull(row.left, row.right).forEach { p ->
                                                                        PlatformQuotaGridTile(
                                                                            platform = p,
                                                                            sessions = derived.sessionsForPlatform(p),
                                                                            accounts = derived.accountsForPlatform(p),
                                                                            night = night,
                                                                            palette = palette,
                                                                            wideMode = false,
                                                                            onOpen = { route = "platform:$p" },
                                                                            onQuick = { showQuick(p, false) },
                                                                            onHold = { showQuick(p, true) },
                                                                            onMove = ::dragQuick,
                                                                            onRelease = ::releaseQuick,
                                                                            onCancel = ::closeQuick,
                                                                            modifier = Modifier
                                                                                .weight(1f)
                                                                                .fillMaxHeight()
                                                                        )
                                                                    }
                                                                    if (row.right == null) {
                                                                        Spacer(Modifier.weight(1f))
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        HomeLayoutSection.PROJECT_HUB -> item(key = "home_project_hub") {
                                            Box(modifier = Modifier.fillMaxWidth().testTag(section.testTag)) {
                                                HomeProjectHubBentoCard(
                                                    summary = state.projectHub,
                                                    night = night,
                                                    palette = palette,
                                                    showArchitecturePill = state.developerArchitecture,
                                                    onOpenArchitecture = onOpenArchitecture,
                                                    onOpenTab = onOpenProjectHub
                                                )
                                            }
                                        }
                                    }
                                }
                                if (state.hasMoreSessions) {
                                    item(key = "home_load_more_sessions") {
                                        GlassLoadMoreSessionsFooter(
                                            loadedCount = sessions.size,
                                            totalCount = state.totalSessionCount,
                                            loading = state.loadingMoreSessions,
                                            night = night,
                                            palette = palette,
                                            tokens = tokens,
                                            onLoadMore = onLoadMoreSessions
                                        )
                                    }
                                }
                                globalChangeEntries(state, tokens)
                                }
                            }
                        }
                    } else {
                        WorkbenchSubrouteContent(
                            route = route,
                            listState = listState,
                            state = state,
                            derived = derived,
                            grouping = grouping,
                            projectActions = projectActions,
                            headerPadTopDp = headerPadTopDp,
                            night = night,
                            palette = palette,
                            reduceMotion = reduceMotion,
                            onOpenSession = onOpenSession,
                            onRequestArchiveSession = onRequestArchiveSession,
                            onLoadMoreSessions = onLoadMoreSessions
                        )
                    }
                }
                }
            }
        }

        // Layer C: Floating Real-Time Liquid Glass Chrome (refracts & bends scrolling items underneath!)
        CompositionLocalProvider(
            LocalBgBackdrop provides null,
            LocalContentBackdrop provides contentBackdrop
        ) {
            if (!tokens.paper && applyStatusFadeMask) {
                ProgressiveScrollEdgeTop(
                    statusTopDp = statusTopDp,
                    compact = false,
                    night = night,
                    palette = palette
                )
            }

            WorkbenchTopChromeOverlay(
                route = route,
                state = state,
                offline = offline,
                sessionCount = sessions.size,
                runningCount = running.size,
                grouping = grouping,
                statusTopDp = effectiveStatusTopDp,
                night = night,
                palette = palette,
                notificationsReady = notificationsReady,
                tokens = tokens,
                onHeaderHeightChanged = { headerHeightPx = it },
                onBackToHome = { route = "home" },
                onSelectGrouping = { grouping = it },
                onOpenTelemetry = onOpenTelemetry,
                onOpenCreateSession = onOpenCreateSession,
                onToggleNotifications = onToggleNotifications,
                onToggleNight = onToggleNight,
                onOpenSettings = onOpenSettings,
                onOpenUsageHeatmap = onOpenUsageHeatmap,
                onRefresh = onRefresh,
                searchExpanded = searchExpanded,
                searchQuery = state.sessionSearchQuery,
                searchLoading = state.sessionSearchLoading,
                onToggleSearch = {
                    if (searchExpanded) {
                        searchExpanded = false
                        if (state.sessionSearchQuery.isNotEmpty()) onSearchSessions("")
                    } else {
                        searchExpanded = true
                    }
                },
                onSearchQueryChange = onSearchSessions,
                onCloseSearch = {
                    searchExpanded = false
                    if (state.sessionSearchQuery.isNotEmpty()) onSearchSessions("")
                }
            )

            if (route == "home") {
                if (!tokens.paper) {
                    ProgressiveScrollEdgeBottom(
                        baseHeightDp = navBottomDp + 64.dp,
                        compact = false,
                        night = night,
                        palette = palette
                    )
                }
                bottomNav(Modifier.align(Alignment.BottomCenter))
            }
        }

        quickPlatform?.let { platform ->
            WorkbenchQuickJumpOverlay(
                platform = platform,
                latest = derived.quickJumpSessionsForPlatform(platform),
                quickSelection = quickSelection,
                quickBounds = quickBounds,
                night = night,
                palette = palette,
                tokens = tokens,
                onClose = ::closeQuick,
                onOpenSession = onOpenSession
            )
        }
    }
}

@Composable
private fun GlassOfflineDemoActivePill(
    night: Boolean,
    accent: Color,
    inkMain: Color,
    onReset: () -> Unit,
    onExit: () -> Unit
) {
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
                .clip(ContinuousCapsule)
                .background(accent.copy(alpha = if (night) 0.18f else 0.11f))
                .border(0.85.dp, accent.copy(alpha = if (night) 0.44f else 0.34f), ContinuousCapsule)
                .semantics { contentDescription = pillDesc }
                .clickable(role = Role.Button, onClick = onExit)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.5.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Text(
                text = stringResource(R.string.demo_active_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (night) inkMain else accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(ContinuousCapsule)
                .background(if (night) Color.White.copy(alpha = 0.08f) else inkMain.copy(alpha = 0.055f))
                .border(0.85.dp, if (night) Color.White.copy(alpha = 0.16f) else inkMain.copy(alpha = 0.14f), ContinuousCapsule)
                .semantics { contentDescription = resetDesc }
                .clickable(role = Role.Button, onClick = onReset)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) {
            Text(
                text = stringResource(R.string.demo_reset_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GlassOfflineDemoEmptyActions(
    accent: Color,
    inkMain: Color,
    pillIdleBg: Color,
    glassEdge: Color,
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    onConnectPc: () -> Unit
) {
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
                .clip(ContinuousCapsule)
                .background(accent)
                .clickable(role = Role.Button, onClick = onScanQr)
                .padding(horizontal = 16.dp, vertical = 11.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QrScanIcon(tint = Color.White, size = 16.dp)
                Text(
                    text = stringResource(R.string.qr_scanner_cta_scan),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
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
                    .clip(ContinuousCapsule)
                    .background(pillIdleBg)
                    .border(0.85.dp, accent.copy(alpha = 0.42f), ContinuousCapsule)
                    .clickable(role = Role.Button, onClick = onTryDemo)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.demo_cta_try_offline),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(ContinuousCapsule)
                    .background(pillIdleBg)
                    .border(0.85.dp, glassEdge, ContinuousCapsule)
                    .clickable(role = Role.Button, onClick = onConnectPc)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.demo_cta_connect_pc),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
