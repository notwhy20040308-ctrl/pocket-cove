package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun resolveHomeElapsedTickerIntervalMs(policy: PocketRenderPolicy): Long = when {
    policy.tier == RenderPerformanceTier.BATTERY_SAVER || !policy.allowDecorativeAnimations -> 15_000L
    else -> 1_000L
}

@Composable
internal fun UnifiedHomeSessionsSection(
    sessions: List<SessionProjection>,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onShowMore: () -> Unit,
    offline: Boolean = false,
    loading: Boolean = false,
    selectedTabIndex: Int = HomeSessionsTab.DEFAULT_INDEX,
    onSelectTab: (Int) -> Unit = {},
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT,
    onOrganizeGroups: (() -> Unit)? = null,
    groupsCount: Int = 0,
    onSwitchToGroups: (() -> Unit)? = null,
    onOpenArchived: (() -> Unit)? = null,
    starredDocsCount: Int = 0,
    onOpenStarredDocs: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val isFloatingChrome = tokens.capabilities.floatingChrome
    val starredHost = LocalStarredDocumentHost.current
    val effectiveStarredCount = if (starredDocsCount > 0) {
        starredDocsCount
    } else {
        starredHost?.store?.records?.value?.size ?: 0
    }
    val openStarredAction: (() -> Unit)? = onOpenStarredDocs ?: starredHost?.let { host ->
        { host.onOpenStarredSheet() }
    }
    val projection = remember(sessions, offline, loading, visibleRowLimit) {
        buildHomeSessionsTabsProjection(
            sessions = sessions,
            offline = offline,
            loading = loading,
            pageLimit = visibleRowLimit,
        )
    }
    val colors = remember(tokens.night, isFloatingChrome, tokens.palette) {
        resolveHomeSessionsTabBarColors(
            night = tokens.night,
            paper = !isFloatingChrome,
            palette = tokens.palette,
        )
    }
    val memory = LocalHomePositionMemory.current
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

    val cardMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
            .let { mod ->
                if (isFloatingChrome) {
                    mod.glassTouchLumen(
                        shape = tokens.shapes.card,
                        night = tokens.night,
                        accent = tokens.colors.accent,
                    )
                } else {
                    mod
                }
            }
    }

    Column(
        modifier = cardMod.padding(
            top = if (tokens.capabilities.showEditorialDoubleRules) 8.dp else 10.dp,
            bottom = 5.dp,
        ),
    ) {
        val fontScale = LocalDensity.current.fontScale
        var activeTab by remember(memory) {
            mutableStateOf(memory?.tab ?: HomeSessionsTab.fromIndex(selectedTabIndex))
        }
        LaunchedEffect(selectedTabIndex, memory) {
            if (memory == null) {
                activeTab = HomeSessionsTab.fromIndex(selectedTabIndex)
            }
        }
        val activeItemCount = projection.countFor(activeTab)
        val fixedBodyHeight = remember(fontScale, visibleRowLimit, isFloatingChrome) {
            resolveHomeSessionsFixedBodyHeightDp(
                fontScale = fontScale,
                paper = !isFloatingChrome,
                rowCount = visibleRowLimit,
            ).dp
        }
        val isolateActiveTabScroll = shouldIsolateHomeSessionsVerticalScroll(
            itemCount = activeItemCount,
            visibleRowLimit = visibleRowLimit,
        )
        val bodyNestedScroll = rememberHomeSessionTabsNestedScrollConnection(enabled = isolateActiveTabScroll)
        val dividerColor = if (tokens.capabilities.showEditorialDoubleRules) {
            tokens.colors.divider
        } else {
            tokens.colors.divider.copy(alpha = if (tokens.night) 0.24f else 0.42f)
        }
        val dividerThickness = if (tokens.capabilities.showEditorialDoubleRules) 0.75.dp else 0.55.dp

        CyclicSwipeTabs(
            tabCount = HomeSessionsTab.entries.size,
            initialTabIndex = memory?.tab?.pageIndex ?: HomeSessionsTab.fromIndex(selectedTabIndex).pageIndex,
            modifier = Modifier
                .fillMaxWidth()
                .height(fixedBodyHeight)
                .nestedScroll(bodyNestedScroll),
            stateKey = memory,
            onTabSettled = { index ->
                val settled = HomeSessionsTab.fromIndex(index)
                activeTab = settled
                memory?.tab = settled
                if (selectedTabIndex != index) onSelectTab(index)
            },
            tabBar = { motion, selectTab ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (tokens.capabilities.showEditorialDoubleRules) 10.dp else 12.dp,
                            end = if (tokens.capabilities.showEditorialDoubleRules) 10.dp else 12.dp,
                            bottom = if (tokens.capabilities.showEditorialDoubleRules) 0.dp else 8.dp,
                        ),
                ) {
                    UnifiedHomeSlidingTabBar(
                        motion = motion,
                        projection = projection,
                        colors = colors,
                        tokens = tokens,
                        modifier = Modifier.fillMaxWidth(),
                        onSelectTab = selectTab,
                    )
                }
                HorizontalDivider(
                    thickness = dividerThickness,
                    color = dividerColor,
                    modifier = if (tokens.capabilities.showEditorialDoubleRules) Modifier else Modifier.padding(horizontal = 12.dp),
                )
            },
        ) { page ->
            val tab = HomeSessionsTab.fromIndex(page)
            val items = projection.visibleFor(tab)
            if (items.isEmpty()) {
                UnifiedHomeSessionsEmptyState(
                    tab = tab,
                    loading = loading,
                    tokens = tokens,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                HomeSessionList(
                    sessions = items,
                    tab = tab,
                    dataReady = !loading,
                    night = tokens.night,
                    palette = tokens.palette,
                    paper = !isFloatingChrome,
                    ink = tokens.colors.inkPrimary,
                    secondary = tokens.colors.inkSecondary,
                    accent = tokens.colors.accent,
                    visibleRowLimit = visibleRowLimit,
                ) { idx, session ->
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
                                tokens.colors.divider.copy(alpha = if (tokens.night) 0.34f else 0.50f)
                            },
                            modifier = if (tokens.capabilities.showEditorialDoubleRules) {
                                Modifier.padding(horizontal = 12.dp)
                            } else {
                                Modifier.padding(start = 50.dp, end = 14.dp)
                            },
                        )
                    }
                    UnifiedHomeSessionRow(
                        session = session,
                        tab = tab,
                        nowMs = nowMs,
                        colors = colors,
                        tokens = tokens,
                        onOpen = { onOpenSession(session) },
                        onArchive = onRequestArchiveSession,
                        showPinIndicator = tab != HomeSessionsTab.PINNED,
                    )
                }
            }
        }

        HorizontalDivider(
            thickness = dividerThickness,
            color = dividerColor,
            modifier = if (tokens.capabilities.showEditorialDoubleRules) Modifier else Modifier.padding(horizontal = 12.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (tokens.capabilities.showEditorialDoubleRules) 10.dp else 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val hasLeftGroupChip = (onSwitchToGroups != null && groupsCount > 0) || onOrganizeGroups != null
            if (hasLeftGroupChip || openStarredAction != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (onSwitchToGroups != null && groupsCount > 0) {
                        val switchDesc = stringResource(R.string.deck_groups)
                        val groupBtnMod = with(provider) {
                            Modifier
                                .height(28.dp)
                                .clip(tokens.shapes.chip)
                                .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                                .clickable(role = Role.Button, onClick = onSwitchToGroups)
                                .semantics { contentDescription = switchDesc }
                                .padding(horizontal = 10.dp)
                        }
                        Box(contentAlignment = Alignment.Center, modifier = groupBtnMod) {
                            Text(
                                text = "${stringResource(R.string.deck_groups)} $groupsCount",
                                fontSize = 11.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.accent,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else if (onOrganizeGroups != null) {
                        val organizeDesc = stringResource(R.string.groups_smart)
                        val organizeMod = with(provider) {
                            Modifier
                                .height(28.dp)
                                .clip(tokens.shapes.chip)
                                .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                                .clickable(role = Role.Button, onClick = onOrganizeGroups)
                                .semantics { contentDescription = organizeDesc }
                                .padding(horizontal = 10.dp)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = organizeMod,
                        ) {
                            DeckSparkleIcon(tint = tokens.colors.accent, modifier = Modifier.size(13.dp))
                            Text(
                                text = organizeDesc,
                                fontSize = 11.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.accent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    if (openStarredAction != null) {
                        val hasStarred = effectiveStarredCount > 0
                        val starredLabel = if (hasStarred) {
                            stringResource(R.string.home_footer_starred_docs_count, effectiveStarredCount)
                        } else {
                            stringResource(R.string.home_footer_starred_docs)
                        }
                        val starredDesc = stringResource(R.string.home_footer_starred_docs_cd)
                        val starredMod = with(provider) {
                            Modifier
                                .height(28.dp)
                                .clip(tokens.shapes.chip)
                                .let { mod ->
                                    if (hasStarred) {
                                        mod.tintedBadgeSurface(
                                            tokens = tokens,
                                            tone = tokens.colors.warn,
                                            selected = false,
                                            shape = tokens.shapes.chip,
                                        )
                                    } else {
                                        mod.chipSurface(
                                            tokens = tokens,
                                            tint = tokens.colors.warn,
                                            selected = false,
                                        )
                                    }
                                }
                                .clickable(role = Role.Button, onClick = openStarredAction)
                                .semantics { contentDescription = starredDesc }
                                .padding(horizontal = 9.dp)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = starredMod,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = if (hasStarred) {
                                    tokens.colors.warn
                                } else {
                                    tokens.colors.warn.copy(alpha = 0.72f)
                                },
                                modifier = Modifier.size(12.5.dp),
                            )
                            Text(
                                text = starredLabel,
                                fontSize = 11.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasStarred) tokens.colors.warn else tokens.colors.inkSecondary,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (onOpenArchived != null) {
                    val archivedDesc = stringResource(R.string.home_footer_archived_cd)
                    val archivedMod = with(provider) {
                        Modifier
                            .size(28.dp)
                            .clip(tokens.shapes.chip)
                            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                            .clickable(role = Role.Button, onClick = onOpenArchived)
                            .semantics { contentDescription = archivedDesc }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = archivedMod,
                    ) {
                        ArchivedBoxGlyph(tint = tokens.colors.inkSecondary, size = 13.5.dp)
                    }
                }
                val viewAllDesc = stringResource(R.string.home_cd_view_all_sessions)
                val allBtnLabel = if (projection.totalCount > 0) {
                    "${projection.totalCount} ›"
                } else {
                    stringResource(R.string.home_sessions_all)
                }
                val viewAllMod = with(provider) {
                    Modifier
                        .height(28.dp)
                        .clip(tokens.shapes.chip)
                        .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                        .clickable(role = Role.Button, onClick = onShowMore)
                        .semantics { contentDescription = viewAllDesc }
                        .padding(horizontal = 10.dp)
                }
                Box(contentAlignment = Alignment.Center, modifier = viewAllMod) {
                    Text(
                        text = allBtnLabel,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.allButtonInk,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun UnifiedHomeSlidingTabBar(
    motion: CyclicTabsMotion,
    projection: HomeSessionsTabsProjection,
    colors: HomeSessionsTabBarColors,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier,
    onSelectTab: (Int) -> Unit,
) {
    val tabs = HomeSessionsTab.entries
    val boundsMap = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }
    val editorial = tokens.capabilities.showEditorialDoubleRules
    val pillBorderBrush = remember(colors.pillHighlightTop, colors.pillHighlightBottom) {
        Brush.verticalGradient(listOf(colors.pillHighlightTop, colors.pillHighlightBottom))
    }

    val containerMod = if (editorial) {
        modifier.height(34.dp).clipToBounds()
    } else {
        modifier
            .height(31.dp)
            .clip(tokens.shapes.chip)
            .background(colors.trackBg)
            .border(0.75.dp, colors.trackBorder, tokens.shapes.chip)
            .padding(2.5.dp)
    }

    val indicatorMod = if (editorial) {
        Modifier
            .clip(tokens.shapes.chip)
            .background(colors.pillBg)
            .drawBehind {
                val barH = 2.2.dp.toPx()
                drawRect(
                    color = colors.underlineColor,
                    topLeft = Offset(0f, size.height - barH),
                    size = Size(size.width, barH),
                )
            }
    } else {
        Modifier
            .clip(tokens.shapes.chip)
            .background(colors.pillBg)
            .border(0.75.dp, pillBorderBrush, tokens.shapes.chip)
    }

    Box(modifier = containerMod) {
        if (boundsMap.isNotEmpty() && rowHeightPx > 0f) {
            CyclicTabIndicator(
                motion = motion,
                bounds = boundsMap,
                height = rowHeightPx,
                modifier = indicatorMod,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val active = motion.selectedIndex == tab.pageIndex
                val badge = projection.compactTabBadge(tab)
                val tabWeight = when (tab) {
                    HomeSessionsTab.PINNED -> if (badge.isNotEmpty()) 0.96f else 0.86f
                    HomeSessionsTab.RECENT -> 0.82f
                    HomeSessionsTab.RUNNING -> if (badge.isNotEmpty()) 1.24f else 1.04f
                }
                val textColor by animateColorAsState(
                    targetValue = if (active) colors.selectedInk else colors.unselectedInk,
                    animationSpec = tween(if (editorial) 140 else 160),
                    label = "unified_home_tab_text_${tab.name}",
                )
                val preMeasureMod = if (boundsMap.isEmpty() && active) indicatorMod else Modifier
                val interactionSource = remember(tab) { MutableInteractionSource() }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(tabWeight)
                        .fillMaxHeight()
                        .onPlaced { coords ->
                            val next = coords.positionInParent().x to coords.size.width.toFloat()
                            if (boundsMap[tab.pageIndex] != next) {
                                boundsMap[tab.pageIndex] = next
                            }
                            if (coords.size.height > 0) {
                                rowHeightPx = coords.size.height.toFloat()
                            }
                        }
                        .clip(tokens.shapes.chip)
                        .then(preMeasureMod)
                        .selectable(
                            selected = active,
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                        ) { onSelectTab(tab.pageIndex) }
                        .padding(horizontal = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                    ) {
                        Text(
                            text = stringResource(
                                when (tab) {
                                    HomeSessionsTab.PINNED -> R.string.home_tab_pinned
                                    HomeSessionsTab.RECENT -> R.string.home_tab_recent
                                    HomeSessionsTab.RUNNING -> R.string.status_running
                                },
                            ),
                            fontSize = if (editorial) 12.sp else 11.5.sp,
                            lineHeight = if (editorial) 15.sp else 14.sp,
                            fontFamily = if (active) tokens.typography.titleFont else tokens.typography.bodyFont,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (tab == HomeSessionsTab.RUNNING && badge.isNotEmpty()) {
                            Box(
                                Modifier
                                    .size(5.5.dp)
                                    .clip(CircleShape)
                                    .background(colors.liveDot),
                            )
                            Text(
                                text = badge,
                                fontSize = 10.5.sp,
                                lineHeight = 13.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.Bold,
                                color = colors.liveCountInk,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        } else if (tab == HomeSessionsTab.PINNED && badge.isNotEmpty()) {
                            Text(
                                text = badge,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) colors.selectedCountInk else colors.unselectedCountInk,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnifiedHomeSessionsEmptyState(
    tab: HomeSessionsTab,
    loading: Boolean,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier,
) {
    if (loading && !tokens.capabilities.showEditorialDoubleRules) {
        val motion = rememberVisibleDecorativeMotion(active = true)
        val staticAlpha = if (tokens.night) 0.14f else 0.10f
        val shimmer = rememberDecorativePhase(
            enabled = motion.enabled,
            durationMillis = 850,
            initialValue = if (tokens.night) 0.08f else 0.06f,
            targetValue = if (tokens.night) 0.20f else 0.14f,
        )
        val barBaseColor = tokens.colors.inkSecondary.copy(alpha = 1f)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(motion.modifier)
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = shimmer?.value ?: staticAlpha
                    },
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(2) { idx ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(24.dp).clip(CircleShape).background(barBaseColor))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(if (idx == 0) 0.56f else 0.44f)
                                    .height(10.dp)
                                    .clip(tokens.shapes.chip)
                                    .background(barBaseColor),
                            )
                            Box(
                                Modifier
                                    .fillMaxWidth(if (idx == 0) 0.78f else 0.62f)
                                    .height(8.dp)
                                    .clip(tokens.shapes.chip)
                                    .background(barBaseColor.copy(alpha = 0.75f)),
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.home_sessions_refreshing_hint),
                fontSize = 11.sp,
                color = tokens.colors.inkSecondary.copy(alpha = 0.85f),
                maxLines = 1,
            )
        }
        return
    }

    val message = stringResource(
        when (tab) {
            HomeSessionsTab.PINNED -> R.string.home_sessions_empty_pinned
            HomeSessionsTab.RECENT -> R.string.home_sessions_empty_recent
            HomeSessionsTab.RUNNING -> R.string.home_sessions_empty_running
        },
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (tab == HomeSessionsTab.PINNED) {
                SessionPinIcon(tokens.colors.inkSecondary.copy(alpha = 0.76f), description = null)
            } else if (tab == HomeSessionsTab.RUNNING) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(tokens.colors.inkSecondary.copy(alpha = 0.44f)),
                )
            }
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = tokens.colors.inkSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun UnifiedHomeSessionRow(
    session: SessionProjection,
    tab: HomeSessionsTab,
    nowMs: Long,
    colors: HomeSessionsTabBarColors,
    tokens: UiSkinTokens,
    onOpen: () -> Unit,
    onArchive: (SessionProjection) -> Unit,
    showPinIndicator: Boolean = tab != HomeSessionsTab.PINNED,
) {
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = session.status,
        activeSubagentCount = session.activeSubagentCount,
        backgroundActive = session.backgroundActive,
        backgroundTaskCount = session.backgroundTaskCount,
    )
    val displayStatusLabel = displayStatus.localizedDirectoryLabel()
    val runningLabel = stringResource(R.string.status_running)
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, tokens.night, tokens.colors.inkSecondary, tokens.colors.runningAccent)
    val elapsed = remember(session.turnStartedAt, nowMs, isRunning) {
        if (isRunning) RunProgressModels.formatElapsedCompact(session.turnStartedAt, nowMs) else ""
    }
    val sub = HomeSessionSearchEngine.resolveRowPreview(
        session = session,
        isRunning = isRunning,
        runningFallback = runningLabel,
        defaultFallback = if (displayStatus.isBackgroundDerived) displayStatusLabel else localizedPlatformName(session.agent),
    )
    val rightTimeText = when {
        isRunning && elapsed.isNotEmpty() -> elapsed
        tab == HomeSessionsTab.RUNNING -> runningLabel
        else -> PocketModels.shortTime(session.updatedAt)
    }

    val titleLineHeight = if (tokens.capabilities.showEditorialDoubleRules) {
        HomeSessionsFixedHeightSpec.PAPER_TITLE_LINE_HEIGHT_SP.sp
    } else {
        HomeSessionsFixedHeightSpec.GLASS_TITLE_LINE_HEIGHT_SP.sp
    }
    val previewLineHeight = if (tokens.capabilities.showEditorialDoubleRules) {
        HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP.sp
    } else {
        HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP.sp
    }
    val rowMod = if (tokens.capabilities.showEditorialDoubleRules) {
        val edgeColor = when (displayStatus.kind) {
            SessionDisplayKind.RUNNING -> colors.liveCountInk
            SessionDisplayKind.WAITING -> tokens.colors.warn
            SessionDisplayKind.SUBAGENT_ACTIVE,
            SessionDisplayKind.BACKGROUND_ACTIVE -> statusAccent
            SessionDisplayKind.IDLE -> RecapPalette.agentColor(
                agent = session.agent,
                paper = !tokens.capabilities.floatingChrome,
                night = tokens.night,
            ).copy(alpha = 0.72f)
        }
        Modifier
            .drawBehind {
                drawRect(
                    color = edgeColor,
                    topLeft = Offset(0f, 9.dp.toPx()),
                    size = Size(3.dp.toPx(), (size.height - 18.dp.toPx()).coerceAtLeast(8.dp.toPx())),
                )
            }
            .padding(start = 13.dp, end = 12.dp, top = 9.5.dp, bottom = 9.5.dp)
    } else {
        Modifier.padding(horizontal = 14.dp, vertical = 7.5.dp)
    }

    SessionPinRow(
        session = session,
        night = tokens.night,
        palette = tokens.palette,
        onOpen = onOpen,
        onArchive = onArchive,
        modifier = rowMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box {
            PocketRoleTile(session.agent, if (tokens.capabilities.showEditorialDoubleRules) 24.dp else 26.dp, tokens.night)
            if (displayStatus.hasActiveIndicator) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isRunning) colors.liveCountInk else statusAccent)
                        .border(1.1.dp, tokens.colors.cardBg, CircleShape),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = session.displayTitle,
                    fontSize = 13.5.sp,
                    lineHeight = titleLineHeight,
                    fontFamily = tokens.typography.bodyFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isRunning && rightTimeText.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(colors.liveCountInk),
                        )
                        Text(
                            text = rightTimeText,
                            fontSize = 10.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.liveCountInk,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else if (displayStatus.isBackgroundDerived || displayStatus.kind == SessionDisplayKind.WAITING) {
                    val compactBadgeText = when (displayStatus.kind) {
                        SessionDisplayKind.BACKGROUND_ACTIVE -> {
                            val count = displayStatus.backgroundTaskCount
                            if (count > 0) "✦ $count" else "✦"
                        }
                        SessionDisplayKind.SUBAGENT_ACTIVE -> {
                            val count = displayStatus.activeSubagentCount
                            if (count > 0) "✦ $count" else "✦"
                        }
                        else -> displayStatusLabel
                    }
                    Box(
                        modifier = Modifier
                            .clip(tokens.shapes.badge)
                            .background(statusAccent.copy(alpha = if (tokens.night) 0.22f else 0.13f))
                            .border(0.6.dp, statusAccent.copy(alpha = 0.28f), tokens.shapes.badge)
                            .semantics(mergeDescendants = true) { contentDescription = displayStatusLabel }
                            .padding(horizontal = 6.dp, vertical = 1.5.dp),
                    ) {
                        Text(
                            text = compactBadgeText,
                            fontSize = 10.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = statusAccent,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (showPinIndicator && session.pinned) {
                    SessionPinIcon(tokens.colors.inkSecondary.copy(alpha = 0.80f), size = 12.dp)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = session.searchExcerpt?.highlighted(tokens.colors.inkPrimary)
                        ?: rememberPreviewMarkdown(sub, tokens.night, tokens.colors.inkPrimary),
                    fontSize = if (tokens.capabilities.showEditorialDoubleRules) 11.5.sp else 11.sp,
                    lineHeight = previewLineHeight,
                    color = if (isRunning) colors.liveCountInk else tokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!isRunning && rightTimeText.isNotEmpty()) {
                    Text(
                        text = rightTimeText,
                        fontSize = 10.sp,
                        lineHeight = previewLineHeight,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Normal,
                        color = tokens.colors.inkSecondary.copy(alpha = 0.78f),
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
