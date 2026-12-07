package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import java.util.Locale
import kotlinx.coroutines.delay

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
    modifier: Modifier = Modifier,
    tokens: PocketSkinTokens = LocalPocketSkinTokens.current,
    provider: PocketSurfaceProvider = LocalPocketSurfaceProvider.current,
) {
    val projection = remember(sessions, offline, loading, visibleRowLimit) {
        buildHomeSessionsTabsProjection(
            sessions = sessions,
            offline = offline,
            loading = loading,
            pageLimit = visibleRowLimit,
        )
    }
    val colors = remember(tokens.night, tokens.floatingChrome, tokens.palette) {
        resolveHomeSessionsTabBarColors(
            night = tokens.night,
            paper = !tokens.floatingChrome,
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
    }

    Column(
        modifier = cardMod.padding(
            top = if (tokens.showEditorialDoubleRules) 8.dp else 10.dp,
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
        val fixedBodyHeight = remember(fontScale, visibleRowLimit, tokens.floatingChrome) {
            resolveHomeSessionsFixedBodyHeightDp(
                fontScale = fontScale,
                paper = !tokens.floatingChrome,
                rowCount = visibleRowLimit,
            ).dp
        }
        val isolateActiveTabScroll = shouldIsolateHomeSessionsVerticalScroll(
            itemCount = activeItemCount,
            visibleRowLimit = visibleRowLimit,
        )
        val bodyNestedScroll = rememberHomeSessionTabsNestedScrollConnection(enabled = isolateActiveTabScroll)
        val dividerColor = if (tokens.showEditorialDoubleRules) {
            tokens.divider
        } else {
            tokens.divider.copy(alpha = if (tokens.night) 0.24f else 0.42f)
        }
        val dividerThickness = if (tokens.showEditorialDoubleRules) 0.75.dp else 0.55.dp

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
                            start = if (tokens.showEditorialDoubleRules) 10.dp else 12.dp,
                            end = if (tokens.showEditorialDoubleRules) 10.dp else 12.dp,
                            bottom = if (tokens.showEditorialDoubleRules) 0.dp else 8.dp,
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
                    modifier = if (tokens.showEditorialDoubleRules) Modifier else Modifier.padding(horizontal = 12.dp),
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
                    paper = !tokens.floatingChrome,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    visibleRowLimit = visibleRowLimit,
                ) { idx, session ->
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = if (tokens.showEditorialDoubleRules) {
                                HomeSessionsFixedHeightSpec.PAPER_DIVIDER_THICKNESS_DP.dp
                            } else {
                                HomeSessionsFixedHeightSpec.GLASS_DIVIDER_THICKNESS_DP.dp
                            },
                            color = if (tokens.showEditorialDoubleRules) {
                                tokens.divider
                            } else {
                                tokens.divider.copy(alpha = if (tokens.night) 0.34f else 0.50f)
                            },
                            modifier = if (tokens.showEditorialDoubleRules) {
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
                    )
                }
            }
        }

        HorizontalDivider(
            thickness = dividerThickness,
            color = dividerColor,
            modifier = if (tokens.showEditorialDoubleRules) Modifier else Modifier.padding(horizontal = 12.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (tokens.showEditorialDoubleRules) 10.dp else 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (onSwitchToGroups != null && groupsCount > 0) {
                val switchDesc = stringResource(R.string.deck_groups)
                val groupBtnMod = with(provider) {
                    Modifier
                        .height(28.dp)
                        .clip(tokens.chipShape)
                        .chipSurface(tokens = tokens, tint = tokens.accent, selected = false)
                        .clickable(onClick = onSwitchToGroups)
                        .semantics { contentDescription = switchDesc }
                        .padding(horizontal = 10.dp)
                }
                Box(contentAlignment = Alignment.Center, modifier = groupBtnMod) {
                    Text(
                        text = "${stringResource(R.string.deck_groups)} $groupsCount",
                        fontSize = 11.sp,
                        fontFamily = tokens.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.accent,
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
                        .clip(tokens.chipShape)
                        .chipSurface(tokens = tokens, tint = tokens.accent, selected = false)
                        .clickable(onClick = onOrganizeGroups)
                        .semantics { contentDescription = organizeDesc }
                        .padding(horizontal = 10.dp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = organizeMod,
                ) {
                    DeckSparkleIcon(tint = tokens.accent, modifier = Modifier.size(13.dp))
                    Text(
                        text = organizeDesc,
                        fontSize = 11.sp,
                        fontFamily = tokens.bodyFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }

            val viewAllDesc = stringResource(R.string.home_cd_view_all_sessions)
            val allBtnLabel = if (projection.totalCount > 0) {
                stringResource(R.string.home_sessions_all_count, projection.totalCount)
            } else {
                stringResource(R.string.home_sessions_all)
            }
            val viewAllMod = with(provider) {
                Modifier
                    .height(28.dp)
                    .clip(tokens.chipShape)
                    .chipSurface(tokens = tokens, tint = tokens.accent, selected = false)
                    .clickable(onClick = onShowMore)
                    .semantics { contentDescription = viewAllDesc }
                    .padding(horizontal = 10.dp)
            }
            Box(contentAlignment = Alignment.Center, modifier = viewAllMod) {
                Text(
                    text = allBtnLabel,
                    fontSize = 11.sp,
                    fontFamily = tokens.metaFont,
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

@Composable
internal fun UnifiedHomeSlidingTabBar(
    motion: CyclicTabsMotion,
    projection: HomeSessionsTabsProjection,
    colors: HomeSessionsTabBarColors,
    tokens: PocketSkinTokens,
    modifier: Modifier = Modifier,
    onSelectTab: (Int) -> Unit,
) {
    val tabs = HomeSessionsTab.entries
    val boundsMap = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }
    val editorial = tokens.showEditorialDoubleRules
    val pillBorderBrush = remember(colors.pillHighlightTop, colors.pillHighlightBottom) {
        Brush.verticalGradient(listOf(colors.pillHighlightTop, colors.pillHighlightBottom))
    }

    val containerMod = if (editorial) {
        modifier.height(34.dp).clipToBounds()
    } else {
        modifier
            .height(31.dp)
            .clip(tokens.chipShape)
            .background(colors.trackBg)
            .border(0.75.dp, colors.trackBorder, tokens.chipShape)
            .padding(2.5.dp)
    }

    val indicatorMod = if (editorial) {
        Modifier
            .clip(tokens.chipShape)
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
            .clip(tokens.chipShape)
            .background(colors.pillBg)
            .border(0.75.dp, pillBorderBrush, tokens.chipShape)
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
                        .clip(tokens.chipShape)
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
                            fontFamily = if (active) tokens.titleFont else tokens.bodyFont,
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
                                fontFamily = tokens.metaFont,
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
                                fontFamily = tokens.metaFont,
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
    tokens: PocketSkinTokens,
    modifier: Modifier = Modifier,
) {
    if (loading && !tokens.showEditorialDoubleRules) {
        val motion = rememberVisibleDecorativeMotion(active = true)
        val staticAlpha = if (tokens.night) 0.14f else 0.10f
        val shimmer = rememberDecorativePhase(
            enabled = motion.enabled,
            durationMillis = 850,
            initialValue = if (tokens.night) 0.08f else 0.06f,
            targetValue = if (tokens.night) 0.20f else 0.14f,
        )
        val barBaseColor = tokens.inkSecondary.copy(alpha = 1f)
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
                                    .clip(tokens.chipShape)
                                    .background(barBaseColor),
                            )
                            Box(
                                Modifier
                                    .fillMaxWidth(if (idx == 0) 0.78f else 0.62f)
                                    .height(8.dp)
                                    .clip(tokens.chipShape)
                                    .background(barBaseColor.copy(alpha = 0.75f)),
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.home_sessions_refreshing_hint),
                fontSize = 11.sp,
                color = tokens.inkSecondary.copy(alpha = 0.85f),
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
                SessionPinIcon(tokens.inkSecondary.copy(alpha = 0.76f), description = null)
            } else if (tab == HomeSessionsTab.RUNNING) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(tokens.inkSecondary.copy(alpha = 0.44f)),
                )
            }
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = tokens.inkSecondary,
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
    tokens: PocketSkinTokens,
    onOpen: () -> Unit,
    onArchive: (SessionProjection) -> Unit,
) {
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = session.status,
        activeSubagentCount = session.activeSubagentCount,
        backgroundActive = session.backgroundActive,
    )
    val displayStatusLabel = displayStatus.localizedDirectoryLabel()
    val runningLabel = stringResource(R.string.status_running)
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, tokens.night, tokens.inkSecondary, tokens.runningAccent)
    val elapsed = remember(session.turnStartedAt, nowMs, isRunning) {
        if (isRunning) RunProgressModels.formatElapsedCompact(session.turnStartedAt, nowMs) else ""
    }
    val sub = when {
        isRunning && session.runHeadline.isNotBlank() -> session.runHeadline
        !session.preview.isNullOrBlank() -> session.preview.trim()
        isRunning -> runningLabel
        displayStatus.isBackgroundDerived -> displayStatusLabel
        else -> localizedPlatformName(session.agent)
    }
    val rightTimeText = when {
        isRunning && elapsed.isNotEmpty() -> elapsed
        tab == HomeSessionsTab.RUNNING -> runningLabel
        else -> PocketModels.shortTime(session.updatedAt)
    }

    val titleLineHeight = if (tokens.showEditorialDoubleRules) {
        HomeSessionsFixedHeightSpec.PAPER_TITLE_LINE_HEIGHT_SP.sp
    } else {
        HomeSessionsFixedHeightSpec.GLASS_TITLE_LINE_HEIGHT_SP.sp
    }
    val previewLineHeight = if (tokens.showEditorialDoubleRules) {
        HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP.sp
    } else {
        HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP.sp
    }
    val rowMod = if (tokens.showEditorialDoubleRules) {
        val edgeColor = when (displayStatus.kind) {
            SessionDisplayKind.RUNNING -> colors.liveCountInk
            SessionDisplayKind.WAITING -> tokens.warn
            SessionDisplayKind.SUBAGENT_ACTIVE,
            SessionDisplayKind.BACKGROUND_ACTIVE -> statusAccent
            SessionDisplayKind.IDLE -> RecapPalette.agentColor(
                agent = session.agent,
                paper = !tokens.floatingChrome,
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
            PocketRoleTile(session.agent, if (tokens.showEditorialDoubleRules) 24.dp else 26.dp, tokens.night)
            if (displayStatus.hasActiveIndicator) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isRunning) colors.liveCountInk else statusAccent)
                        .border(1.1.dp, tokens.cardBg, CircleShape),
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
                    fontFamily = tokens.bodyFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (displayStatus.isBackgroundDerived || displayStatus.kind == SessionDisplayKind.WAITING) {
                    Box(
                        modifier = Modifier
                            .clip(tokens.badgeShape)
                            .background(statusAccent.copy(alpha = if (tokens.night) 0.21f else 0.12f))
                            .padding(horizontal = 6.dp, vertical = 1.5.dp),
                    ) {
                        Text(
                            text = displayStatusLabel,
                            fontSize = 9.5.sp,
                            fontFamily = tokens.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = statusAccent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (session.pinned) {
                    SessionPinIcon(tokens.inkSecondary.copy(alpha = 0.80f), size = 12.dp)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = rememberPreviewMarkdown(sub, tokens.night, tokens.inkPrimary),
                    fontSize = if (tokens.showEditorialDoubleRules) 11.5.sp else 11.sp,
                    lineHeight = previewLineHeight,
                    color = if (isRunning) colors.liveCountInk else tokens.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (rightTimeText.isNotEmpty()) {
                    Text(
                        text = rightTimeText,
                        fontSize = if (isRunning && elapsed.isNotEmpty()) 10.5.sp else 10.sp,
                        lineHeight = previewLineHeight,
                        fontFamily = tokens.metaFont,
                        fontWeight = if (isRunning) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isRunning) colors.liveCountInk else tokens.inkSecondary.copy(alpha = 0.78f),
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun UnifiedRunningSpotlightSection(
    running: List<SessionProjection>,
    stale: Boolean,
    onOpen: (SessionProjection) -> Unit,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: PocketSkinTokens = LocalPocketSkinTokens.current,
    provider: PocketSurfaceProvider = LocalPocketSurfaceProvider.current,
) {
    if (running.isEmpty()) {
        val idleMod = with(provider) {
            modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = tokens,
                    note = tokens.showEditorialDoubleRules,
                    accentEdge = if (stale) tokens.warn else null,
                    stackedShadow = true,
                )
        }
        Box(modifier = idleMod) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (stale) tokens.warn else tokens.inkSecondary.copy(alpha = 0.42f)),
                )
                Text(
                    text = stringResource(R.string.home_card_running_zero),
                    fontSize = 12.5.sp,
                    fontFamily = tokens.bodyFont,
                    fontWeight = FontWeight.Medium,
                    color = tokens.inkSecondary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (stale) {
                    Text(
                        text = stringResource(R.string.home_card_offline_cache),
                        fontSize = 11.sp,
                        fontFamily = tokens.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.warn,
                        maxLines = 1,
                    )
                }
            }
        }
        return
    }

    val renderPolicy = LocalRenderPolicy.current
    val tickerIntervalMs = resolveHomeElapsedTickerIntervalMs(renderPolicy)
    var expanded by rememberSaveable { mutableStateOf(true) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running.size, tickerIntervalMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(tickerIntervalMs)
        }
    }

    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "unifiedPulseChevronRot",
    )

    val lumiLabel = stringResource(R.string.home_platform_lumi)
    val runningHeader = if (running.size == 1) {
        stringResource(R.string.home_card_running_count_one)
    } else {
        stringResource(R.string.home_card_running_count, running.size)
    }
    val toggleRunningDesc = stringResource(R.string.home_card_cd_toggle_running_tasks)

    fun shortAgentTag(agent: String): String = when (agent.lowercase(Locale.ROOT)) {
        "antigravity" -> "AGY"
        "codex" -> "Codex"
        "lumi" -> lumiLabel
        else -> platformName(agent)
    }

    val summaryLine = remember(running, nowMs, runningHeader, lumiLabel) {
        val items = running.take(3).map { s ->
            val tag = shortAgentTag(s.agent)
            val elapsed = RunProgressModels.formatElapsedCompact(s.turnStartedAt, nowMs)
            if (elapsed.isNotEmpty()) "$tag $elapsed" else tag
        }
        if (items.isNotEmpty()) "$runningHeader · ${items.joinToString(" · ")}" else runningHeader
    }

    val runningMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = tokens,
                note = tokens.showEditorialDoubleRules,
                accentEdge = tokens.runningAccent,
                stackedShadow = true,
            )
    }

    Box(modifier = runningMod) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = toggleRunningDesc }
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(7.5.dp)
                        .clip(CircleShape)
                        .background(tokens.runningAccent),
                )
                Text(
                    text = summaryLine,
                    fontSize = 12.5.sp,
                    fontFamily = tokens.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                    tint = tokens.inkSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRot },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    HorizontalDivider(
                        thickness = 0.65.dp,
                        color = tokens.divider.copy(alpha = if (tokens.night) 0.24f else 0.55f),
                    )
                    running.take(6).forEach { session ->
                        val elapsed = RunProgressModels.formatElapsedCompact(session.turnStartedAt, nowMs)
                        val subtitle = session.runHeadline.takeIf { it.isNotBlank() }
                            ?: session.preview.orEmpty().ifBlank { localizedPlatformName(session.agent) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(tokens.inputShape)
                                .background(tokens.insetBg)
                                .clickable { onOpen(session) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            PocketRoleTile(session.agent, 28.dp, tokens.night)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.5.dp),
                            ) {
                                Text(
                                    text = session.displayTitle,
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = rememberPreviewMarkdown(subtitle, tokens.night, tokens.inkPrimary),
                                    fontSize = 11.sp,
                                    color = tokens.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (elapsed.isNotEmpty()) {
                                Text(
                                    text = elapsed,
                                    fontSize = 11.sp,
                                    fontFamily = tokens.metaFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.runningAccent,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                )
                            }
                            Chevron(tokens.inkSecondary)
                        }
                    }
                    if (running.size > 6) {
                        val allMod = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .clip(tokens.chipShape)
                                .chipSurface(tokens = tokens, tint = tokens.runningAccent, selected = false)
                                .clickable(onClick = onShowAll)
                                .padding(vertical = 5.dp)
                        }
                        Row(
                            modifier = allMod,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.home_card_view_all_running, running.size),
                                fontSize = 11.sp,
                                fontFamily = tokens.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.runningAccent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnifiedUpdateStrip(
    update: AppUpdater.AppUpdateUiState,
    onOpen: () -> Unit,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
    tokens: PocketSkinTokens = LocalPocketSkinTokens.current,
    provider: PocketSurfaceProvider = LocalPocketSurfaceProvider.current,
) {
    val rel = update.availableRelease ?: return
    if (!update.hasUnreadUpdate && !update.downloading) return
    val bannerCd = stringResource(R.string.app_update_banner_cd)
    val stripMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = tokens,
                note = true,
                accentEdge = tokens.sealAccent,
                stackedShadow = false,
            )
            .semantics { contentDescription = bannerCd }
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }

    Row(
        modifier = stripMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(tokens.badgeShape)
                .background(tokens.sealAccent)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = stringResource(R.string.home_update_badge_new),
                fontSize = 10.sp,
                fontFamily = tokens.metaFont,
                fontWeight = FontWeight.Bold,
                color = tokens.onAccent,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(
                    if (update.downloading) R.string.home_update_downloading else R.string.home_update_available,
                    rel.versionName,
                ),
                fontSize = 13.sp,
                fontFamily = tokens.titleFont,
                fontWeight = FontWeight.Bold,
                color = tokens.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (rel.notes.isNotBlank()) {
                Text(
                    text = rel.notes,
                    fontSize = 11.sp,
                    color = tokens.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = { onDismiss(rel.versionCode) },
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.home_cd_dismiss_update),
                tint = tokens.inkSecondary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
