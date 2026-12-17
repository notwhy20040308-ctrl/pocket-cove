package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.port.HomeDirectoryDerivation
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun UnifiedHomeSubrouteContent(
    route: String,
    listState: LazyListState,
    state: DirectoryProjection,
    derived: HomeDirectoryDerivation,
    grouping: RecentGrouping,
    projectActions: ProjectActions?,
    headerPadTopDp: Dp,
    reduceMotion: Boolean,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onLoadMoreSessions: () -> Unit,
    onLoadPlatformSessions: (String, Boolean) -> Unit = { _, _ -> },
    onLaunchPlatformBrowserBridge: (String) -> Unit = {},
    showArchivedInRecent: Boolean = false,
    archivedRefreshNonce: Int = 0,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val sessions = derived.sortedSessions
    val running = derived.runningSessions
    val topListPad = headerPadTopDp + if (tokens.capabilities.floatingChrome) 4.dp else 8.dp
    val loadMoreFooter: (@Composable () -> Unit)? = if (state.hasMoreSessions) {
        {
            UnifiedHomeLoadMoreFooter(
                loadedCount = sessions.size,
                totalCount = state.totalSessionCount,
                loading = state.loadingMoreSessions,
                onLoadMore = onLoadMoreSessions,
                tokens = tokens,
                provider = provider,
            )
        }
    } else {
        null
    }

    when (route) {
        "recent" -> {
            if (showArchivedInRecent) {
                ArchivedSessionsPane(
                    topPadding = topListPad,
                    bottomPadding = 104.dp,
                    refreshNonce = archivedRefreshNonce,
                    tokens = tokens,
                    provider = provider,
                )
                return
            }
            val recentPhase = resolveHomeSessionsSurfacePhase(
                sessionCount = sessions.size,
                loading = derived.loading,
            )
            AnimatedContent(
                targetState = recentPhase,
                transitionSpec = {
                    brandStarburstSurfaceTransition(paper = !tokens.capabilities.floatingChrome, reduceMotion = reduceMotion)
                },
                label = "unified_recent_phase",
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() }
                                ?: stringResource(
                                    if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_syncing_sessions
                                    else R.string.home_syncing_sessions,
                                ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.EMPTY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstEmptyState(
                            title = stringResource(
                                if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_recent_title
                                else R.string.home_empty_no_sessions_title,
                            ),
                            subtitle = stringResource(
                                if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_recent_subtitle
                                else R.string.home_empty_recent_subtitle,
                            ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState = listState,
                        groups = localizedRecentGroups(sessions, grouping, state.projectNames),
                        night = tokens.night,
                        palette = tokens.palette,
                        onOpenSession = onOpenSession,
                        showPlatform = grouping != RecentGrouping.PLATFORM,
                        topPadding = topListPad,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                        footer = loadMoreFooter,
                    )
                }
            }
        }

        "unassigned" -> {
            val unassignedSessions = projectActions?.unassigned?.invoke()?.map { it.forTheme() }
                ?: derived.unassignedSessions
            val unassignedPhase = resolveHomeSessionsSurfacePhase(
                sessionCount = unassignedSessions.size,
                loading = derived.initialLoading,
            )
            AnimatedContent(
                targetState = unassignedPhase,
                transitionSpec = {
                    brandStarburstSurfaceTransition(paper = !tokens.capabilities.floatingChrome, reduceMotion = reduceMotion)
                },
                label = "unified_unassigned_phase",
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() }
                                ?: stringResource(
                                    if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_loading_unassigned
                                    else R.string.home_loading_sessions,
                                ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.EMPTY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstEmptyState(
                            title = stringResource(R.string.home_empty_unassigned_title),
                            subtitle = stringResource(
                                if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_unassigned_subtitle
                                else R.string.home_empty_unassigned_subtitle,
                            ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState = listState,
                        groups = mapOf("" to unassignedSessions),
                        night = tokens.night,
                        palette = tokens.palette,
                        onOpenSession = onOpenSession,
                        emptyLabel = stringResource(R.string.home_empty_unassigned_title),
                        topPadding = headerPadTopDp + 8.dp,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                    )
                }
            }
        }

        "running" -> {
            val runningPhase = resolveHomeSessionsSurfacePhase(
                sessionCount = running.size,
                loading = derived.initialLoading,
            )
            AnimatedContent(
                targetState = runningPhase,
                transitionSpec = {
                    brandStarburstSurfaceTransition(paper = !tokens.capabilities.floatingChrome, reduceMotion = reduceMotion)
                },
                label = "unified_running_phase",
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstLoader(
                            label = state.statusLine.takeIf { it.isNotBlank() }
                                ?: stringResource(
                                    if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_checking_running
                                    else R.string.home_checking_running,
                                ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.EMPTY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 16.dp, top = headerPadTopDp + 12.dp, bottom = 104.dp),
                    ) {
                        BrandStarburstEmptyState(
                            title = stringResource(
                                if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_running_title
                                else R.string.home_empty_running_title,
                            ),
                            subtitle = stringResource(
                                if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_running_subtitle
                                else R.string.home_empty_running_subtitle,
                            ),
                            night = tokens.night,
                            palette = tokens.palette,
                            paper = !tokens.capabilities.floatingChrome,
                            reduceMotion = reduceMotion,
                        )
                    }

                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState = listState,
                        groups = mapOf("" to running),
                        night = tokens.night,
                        palette = tokens.palette,
                        onOpenSession = onOpenSession,
                        emptyLabel = stringResource(
                            if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_running_title
                            else R.string.home_empty_running_title,
                        ),
                        topPadding = topListPad,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                    )
                }
            }
        }

        else -> {
            val platform = route.removePrefix("platform:")
            val platformLabel = localizedPlatformName(platform)
            val platformSessions = derived.sessionsForPlatform(platform)
            val descriptor = state.platformDescriptors[platform]
            val showBrowserBridge = !state.offlineDemoMode && descriptor?.browserBridgeSupported == true
            val isLaunchingBridge = platform in state.launchingBridgePlatforms
            val isPlatformLoading = derived.initialLoading ||
                (platform in state.loadingPlatformAgents && platformSessions.isEmpty())
            val accounts = derived.accountsByPlatform[platform]
                ?: directoryAccounts(state, platform, platformSessions)
            LaunchedEffect(platform, state.connMeta.online, state.connMeta.stale, state.offlineDemoMode) {
                if (!state.offlineDemoMode && state.connMeta.online && !state.connMeta.stale) {
                    onLoadPlatformSessions(platform, false)
                }
            }
            val platformPhase = resolveHomeSessionsSurfacePhase(
                sessionCount = platformSessions.size,
                loading = isPlatformLoading,
            )
            val platformFooter = loadMoreFooter.takeUnless {
                platform in state.platformSessionsByAgent &&
                    platformSessions.size >= derived.sessionCountForPlatform(platform)
            }
            AnimatedContent(
                targetState = platformPhase,
                transitionSpec = {
                    brandStarburstSurfaceTransition(paper = !tokens.capabilities.floatingChrome, reduceMotion = reduceMotion)
                },
                label = "unified_platform_phase",
            ) { phase ->
                when (phase) {
                    HomeSessionsSurfacePhase.LOADING,
                    HomeSessionsSurfacePhase.EMPTY -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = topListPad,
                            bottom = 104.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(tokens.metrics.homeSectionSpacing),
                    ) {
                        item(key = "account") {
                            AccountPanel(accounts, tokens.night, tokens.palette)
                        }
                        if (showBrowserBridge) {
                            item(key = "browser_bridge") {
                                PlatformBrowserBridgeBanner(
                                    platformLabel = platformLabel,
                                    descriptor = descriptor,
                                    launching = isLaunchingBridge,
                                    offline = derived.offline,
                                    onLaunch = { onLaunchPlatformBrowserBridge(platform) },
                                    tokens = tokens,
                                )
                            }
                        }
                        item(key = "platform_state") {
                            if (phase == HomeSessionsSurfacePhase.LOADING) {
                                BrandStarburstLoader(
                                    label = state.statusLine.takeIf { it.isNotBlank() }
                                        ?: stringResource(
                                            if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_syncing_platform
                                            else R.string.home_syncing_platform_sessions,
                                            platformLabel,
                                        ),
                                    night = tokens.night,
                                    palette = tokens.palette,
                                    paper = !tokens.capabilities.floatingChrome,
                                    reduceMotion = reduceMotion,
                                )
                            } else {
                                BrandStarburstEmptyState(
                                    title = stringResource(
                                        if (tokens.capabilities.showEditorialDoubleRules) R.string.home_paper_empty_platform_title
                                        else R.string.home_empty_platform_title,
                                        platformLabel,
                                    ),
                                    subtitle = stringResource(R.string.home_empty_recent_subtitle),
                                    night = tokens.night,
                                    palette = tokens.palette,
                                    paper = !tokens.capabilities.floatingChrome,
                                    reduceMotion = reduceMotion,
                                )
                            }
                        }
                    }

                    HomeSessionsSurfacePhase.CONTENT -> SessionDirectory(
                        listState = listState,
                        groups = mapOf("" to platformSessions),
                        night = tokens.night,
                        palette = tokens.palette,
                        onOpenSession = onOpenSession,
                        header = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                AccountPanel(accounts, tokens.night, tokens.palette)
                                if (showBrowserBridge) {
                                    PlatformBrowserBridgeBanner(
                                        platformLabel = platformLabel,
                                        descriptor = descriptor,
                                        launching = isLaunchingBridge,
                                        offline = derived.offline,
                                        onLaunch = { onLaunchPlatformBrowserBridge(platform) },
                                        tokens = tokens,
                                    )
                                }
                            }
                        },
                        showPlatform = false,
                        topPadding = topListPad,
                        autoGroupAndFoldSubagents = true,
                        archivingIds = state.archivingSessionIds,
                        onArchiveSession = onRequestArchiveSession,
                        footer = platformFooter,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlatformBrowserBridgeBanner(
    platformLabel: String,
    descriptor: PlatformDescriptor,
    launching: Boolean,
    offline: Boolean,
    onLaunch: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
) {
    val connected = descriptor.browserBridgeConnected
    val configured = descriptor.browserBridgeConfigured
    val statusColor = if (connected) tokens.colors.connectedAccent else tokens.colors.warn
    val statusTitle = stringResource(
        when {
            connected -> R.string.home_browser_bridge_connected
            configured -> R.string.home_browser_bridge_disconnected
            else -> R.string.home_browser_bridge_not_configured
        }
    )
    val statusHint = stringResource(
        when {
            connected -> R.string.home_browser_bridge_connected_hint
            configured -> R.string.home_browser_bridge_disconnected_hint
            else -> R.string.home_browser_bridge_not_configured_hint
        }
    )
    val actionLabel = when {
        launching -> stringResource(R.string.home_browser_bridge_launching)
        connected -> stringResource(R.string.home_browser_bridge_wake_action)
        else -> stringResource(R.string.home_browser_bridge_launch_action, platformLabel)
    }

    PocketSurface(
        role = UiSurfaceRole.CARD,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.titleFont,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = statusHint,
                    fontSize = 11.5.sp,
                    fontFamily = tokens.typography.bodyFont,
                    color = tokens.colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (descriptor.browserBridgeLaunchable) {
                PocketButton(
                    text = actionLabel,
                    onClick = onLaunch,
                    tone = if (connected) PocketButtonTone.SECONDARY else PocketButtonTone.PRIMARY,
                    enabled = !launching && !offline,
                    compact = true,
                )
            }
        }
    }
}
