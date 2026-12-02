package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.port.HomeDirectoryDerivation

@Composable
internal fun WorkbenchSubrouteContent(
    route: String,
    listState: LazyListState,
    state: DirectoryProjection,
    derived: HomeDirectoryDerivation,
    grouping: RecentGrouping,
    projectActions: ProjectActions?,
    headerPadTopDp: Dp,
    night: Boolean,
    palette: String,
    reduceMotion: Boolean,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onLoadMoreSessions: () -> Unit = {}
) {
    val searching = state.sessionSearchQuery.isNotBlank()
    val sessions = if (searching) {
        HomeSessionSearchEngine.filterAndMerge(
            loaded = derived.sortedSessions,
            remote = state.sessionSearchRemoteResults,
            rawQuery = state.sessionSearchQuery
        )
    } else {
        derived.sortedSessions
    }
    val running = if (searching) {
        sessions.filter { it.status.trim().lowercase() in activeStates }
    } else {
        derived.runningSessions
    }
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val loadMoreFooter: (@Composable () -> Unit)? = if (!searching && state.hasMoreSessions) {
        {
            GlassLoadMoreSessionsFooter(
                loadedCount = derived.sortedSessions.size,
                totalCount = state.totalSessionCount,
                loading = state.loadingMoreSessions,
                night = night,
                palette = palette,
                tokens = tokens,
                onLoadMore = onLoadMoreSessions
            )
        }
    } else null
    when (route) {
        "recent" -> {
            val recentPhase = resolveHomeSessionsSurfacePhase(
                sessionCount = sessions.size,
                loading = derived.loading
            )
            AnimatedContent(
                targetState = recentPhase,
                transitionSpec = {
                    brandStarburstSurfaceTransition(paper = false, reduceMotion = reduceMotion)
                },
                label = "glass_recent_phase"
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_syncing_sessions),
                            night = night,
                            palette = palette,
                            paper = false,
                            reduceMotion = reduceMotion
                        )
                    }
                    HomeSessionsSurfacePhase.EMPTY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                    ) {
                        BrandStarburstEmptyState(
                            title = stringResource(R.string.home_empty_no_sessions_title),
                            subtitle = stringResource(R.string.home_empty_recent_subtitle),
                            night = night,
                            palette = palette,
                            paper = false,
                            reduceMotion = reduceMotion
                        )
                    }
                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState,
                        localizedRecentGroups(sessions, grouping, state.projectNames),
                        night,
                        palette,
                        onOpenSession,
                        showPlatform = grouping != RecentGrouping.PLATFORM,
                        topPadding = headerPadTopDp + 4.dp,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                        footer = loadMoreFooter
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
                    brandStarburstSurfaceTransition(paper = false, reduceMotion = reduceMotion)
                },
                label = "glass_unassigned_phase"
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_loading_sessions),
                            night = night,
                            palette = palette,
                            paper = false,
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
                            subtitle = stringResource(R.string.home_empty_unassigned_subtitle),
                            night = night,
                            palette = palette,
                            paper = false,
                            reduceMotion = reduceMotion
                        )
                    }
                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState,
                        mapOf("" to unassignedSessions),
                        night,
                        palette,
                        onOpenSession,
                        emptyLabel = stringResource(R.string.home_empty_unassigned_title),
                        topPadding = headerPadTopDp + 8.dp,
                        archivingIds = state.archivingSessionIds,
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
                    brandStarburstSurfaceTransition(paper = false, reduceMotion = reduceMotion)
                },
                label = "glass_running_phase"
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_checking_running),
                            night = night,
                            palette = palette,
                            paper = false,
                            reduceMotion = reduceMotion
                        )
                    }
                    HomeSessionsSurfacePhase.EMPTY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp)
                    ) {
                        BrandStarburstEmptyState(
                            title = stringResource(R.string.home_empty_running_title),
                            subtitle = stringResource(R.string.home_empty_running_subtitle),
                            night = night,
                            palette = palette,
                            paper = false,
                            reduceMotion = reduceMotion
                        )
                    }
                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState,
                        mapOf("" to running),
                        night,
                        palette,
                        onOpenSession,
                        emptyLabel = stringResource(R.string.home_empty_running_title),
                        topPadding = headerPadTopDp + 4.dp,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession
                    )
                }
            }
        }
        else -> {
            val platform = route.removePrefix("platform:")
            val platformLabel = localizedPlatformName(platform)
            val platformSessions = if (searching) {
                sessions.filter { it.agent.equals(platform, ignoreCase = true) }
            } else {
                derived.sessionsForPlatform(platform)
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
                    brandStarburstSurfaceTransition(paper = false, reduceMotion = reduceMotion)
                },
                label = "glass_platform_phase"
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING,
                    HomeSessionsSurfacePhase.EMPTY -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = headerPadTopDp + 4.dp,
                            bottom = 104.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item(key = "account") {
                            AccountPanel(accounts, night, palette)
                        }
                        item(key = "platform_state") {
                            if (phase == HomeSessionsSurfacePhase.LOADING) {
                                BrandStarburstLoader(
                                    label = state.statusLine.takeIf { it.isNotBlank() } ?: stringResource(R.string.home_syncing_platform_sessions, platformLabel),
                                    night = night,
                                    palette = palette,
                                    paper = false,
                                    reduceMotion = reduceMotion
                                )
                            } else {
                                BrandStarburstEmptyState(
                                    title = stringResource(R.string.home_empty_platform_title, platformLabel),
                                    subtitle = stringResource(R.string.home_empty_recent_subtitle),
                                    night = night,
                                    palette = palette,
                                    paper = false,
                                    reduceMotion = reduceMotion
                                )
                            }
                        }
                    }
                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState,
                        mapOf("" to platformSessions),
                        night,
                        palette,
                        onOpenSession,
                        header = { AccountPanel(accounts, night, palette) },
                        showPlatform = false,
                        topPadding = headerPadTopDp + 4.dp,
                        autoGroupAndFoldSubagents = true,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                        footer = loadMoreFooter
                    )
                }
            }
        }
    }
}

@Composable
internal fun WorkbenchSubrouteHeader(
    route: String,
    sessionCount: Int,
    runningCount: Int,
    night: Boolean,
    palette: String = "mint",
    tokens: AdaptiveSheetTokens,
    onBack: () -> Unit,
    onOpenUsageHeatmap: (String) -> Unit,
    onOpenCreateSession: (String) -> Unit,
    onRefresh: () -> Unit,
    onToggleSearch: () -> Unit = {},
    searchActive: Boolean = false
) {
    val isPaper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val activePlatform = route.takeIf { it.startsWith("platform:") }?.removePrefix("platform:")
    val activeTint = activePlatform?.let { DreamColors.agentColor(it) } ?: accent
    var moreExpanded by remember(route) { mutableStateOf(false) }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                end = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                top = HomeHeaderMetrics.HEADER_TOP_PADDING_DP.dp,
                bottom = HomeHeaderMetrics.HEADER_BOTTOM_PADDING_DP.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        WorkbenchOrbButton(desc = stringResource(R.string.common_back), night = night, paper = isPaper, onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = inkMain, modifier = Modifier.size(17.dp))
        }
        // Floating iOS 26 Liquid Glass Title Capsule (compact spacing ensures full "Antigravity" title on 360dp phones)
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            val titlePlateMod = if (isPaper) {
                Modifier
                    .height(HomeHeaderMetrics.mastheadHeight)
                    .journalCard(night = night, cornerRadius = 7.dp, stackedShadow = false)
            } else {
                Modifier
                    .height(HomeHeaderMetrics.mastheadHeight)
                    .liquidGlass(
                        shape = ContinuousCapsule,
                        night = night,
                        tint = activeTint,
                        style = LiquidGlassStyle.DOCK,
                        elevation = 8.dp
                    )
            }
            Box(modifier = titlePlateMod, contentAlignment = Alignment.CenterStart) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 5.dp, end = 10.dp)
                ) {
                    if (activePlatform != null) {
                        PocketRoleTile(activePlatform, 24.dp, night)
                        Text(
                            text = localizedPlatformName(activePlatform),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                            color = inkMain,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (route == "recent") {
                        // ISS-193 (P-1F3): Replace redundant "最近" label with a refractive glass emblem + compact counts
                        GlassPrismEmblem(
                            tint = activeTint,
                            night = night,
                            paper = isPaper
                        )
                        Text(
                            text = "$sessionCount",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (runningCount > 0) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(12.dp)
                                    .background(inkSub.copy(alpha = 0.28f))
                            )
                            Box(
                                modifier = Modifier
                                    .size(6.5.dp)
                                    .clip(CircleShape)
                                    .background(DreamColors.Live)
                            )
                            Text(
                                text = "$runningCount",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DreamColors.Live,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = when (route) {
                                "unassigned" -> stringResource(R.string.home_unassigned_name)
                                "running" -> stringResource(R.string.status_running)
                                else -> localizedPlatformName(route.removePrefix("platform:"))
                            },
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                            color = inkMain,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        if (activePlatform == "codex" || activePlatform == "antigravity" || route == "recent") {
            WorkbenchOrbButton(
                desc = stringResource(R.string.home_cd_new_session),
                night = night,
                paper = isPaper,
                onClick = { onOpenCreateSession(activePlatform ?: "codex") }
            ) {
                Icon(Icons.Rounded.Add, null, tint = accent, modifier = Modifier.size(17.dp))
            }
        }
        WorkbenchOrbButton(desc = stringResource(R.string.home_cd_search_sessions), night = night, paper = isPaper, onClick = onToggleSearch) {
            Icon(Icons.Rounded.Search, null, tint = if (searchActive) accent else inkMain, modifier = Modifier.size(16.dp))
        }
        if (activePlatform != null) {
            // Consolidate Usage Heatmap & Refresh into one More orb so long titles ("Antigravity") never truncate under large system fonts.
            Box {
                WorkbenchOrbButton(
                    desc = stringResource(R.string.common_more),
                    night = night,
                    paper = isPaper,
                    onClick = { moreExpanded = true }
                ) {
                    Canvas(Modifier.size(14.5.dp)) {
                        val r = 1.55.dp.toPx()
                        val cy = size.height * 0.5f
                        drawCircle(inkMain, r, Offset(size.width * 0.20f, cy))
                        drawCircle(inkMain, r, Offset(size.width * 0.50f, cy))
                        drawCircle(inkMain, r, Offset(size.width * 0.80f, cy))
                    }
                }
                AdaptiveDropdownMenu(
                    expanded = moreExpanded,
                    onDismissRequest = { moreExpanded = false },
                    night = night,
                    palette = palette,
                    paper = isPaper
                ) {
                    AdaptiveDropdownMenuItem(
                        label = stringResource(R.string.home_cd_usage_heatmap),
                        leadingIcon = { tint -> UsageHeatmapGridIcon(activeTint, 16.dp) },
                        onClick = {
                            moreExpanded = false
                            onOpenUsageHeatmap(activePlatform)
                        }
                    )
                    AdaptiveDropdownMenuItem(
                        label = stringResource(R.string.common_refresh),
                        leadingIcon = { tint -> Icon(Icons.Rounded.Refresh, null, tint = tint, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            moreExpanded = false
                            onRefresh()
                        }
                    )
                }
            }
        } else {
            WorkbenchOrbButton(desc = stringResource(R.string.common_refresh), night = night, paper = isPaper, onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, null, tint = inkSub, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun BoxScope.WorkbenchQuickJumpOverlay(
    platform: String,
    latest: List<SessionProjection>,
    quickSelection: String?,
    quickBounds: MutableMap<String, Rect>,
    night: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens,
    onClose: () -> Unit,
    onOpenSession: (SessionProjection) -> Unit
) {
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val glassEdge = tokens.edge
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (night) 0.48f else 0.28f))
            .clickable(onClick = onClose)
    )
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 84.dp)
            .fillMaxWidth(),
        shape = ContinuousRoundedRectangle(26.dp),
        color = DreamColors.glassSheet(night, palette),
        border = BorderStroke(1.dp, glassEdge),
        shadowElevation = 6.dp
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PocketRoleTile(platform, 24.dp, night)
                Text(
                    localizedPlatformName(platform),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.common_close), tint = inkSub, modifier = Modifier.size(18.dp))
                }
            }
            latest.forEach { session ->
                DirectorySessionRow(
                    session = session,
                    night = night,
                    palette = palette,
                    showPlatform = false,
                    grouped = false,
                    modifier = Modifier.onGloballyPositioned { quickBounds[session.id] = it.boundsInRoot() },
                    selected = quickSelection == session.id,
                    onOpen = { onClose(); onOpenSession(session) }
                )
            }
        }
    }
}
