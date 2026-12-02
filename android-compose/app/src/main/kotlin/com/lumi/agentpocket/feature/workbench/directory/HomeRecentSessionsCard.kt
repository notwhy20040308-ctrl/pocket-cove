package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Compact body height resolver for Home Sessions Card (P1-6):
 * Prevents an oversized 5-row empty glass box when the active tab is empty or holds only 1–2 items,
 * scaling cleanly to item count while still delegating exact per-row metrics to [resolveHomeSessionsFixedBodyHeightDp].
 */
internal fun resolveHomeSessionsCompactBodyHeightDp(
    fontScale: Float,
    paper: Boolean,
    itemCount: Int,
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT
): Float {
    val maxRows = visibleRowLimit.coerceAtLeast(1)
    val effectiveRows = if (itemCount <= 0) {
        2.coerceAtMost(maxRows)
    } else {
        itemCount.coerceIn(1, maxRows)
    }
    return resolveHomeSessionsFixedBodyHeightDp(
        fontScale = fontScale,
        paper = paper,
        rowCount = effectiveRows
    )
}

/**
 * Unified Home Sessions Card (ISS-157):
 * Merges Pinned | Recent | Running into a single `CONTENT_CARD` surface with a continuous
 * finger-tracking spring tab slider on top, compact `All (N) ›` action on the right,
 * and a bidirectional `HorizontalPager` body reusing `ISS-156` pin/archive interactions.
 */
@Composable
internal fun HomeRecentSessionsCard(
    sessions: List<SessionProjection>,
    night: Boolean,
    palette: String,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onShowMore: () -> Unit,
    offline: Boolean = false,
    loading: Boolean = false,
    selectedTabIndex: Int = HomeSessionsTab.DEFAULT_INDEX,
    onSelectTab: (Int) -> Unit = {},
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    if (tokens.paper) {
        JournalHomeSessionsCard(
            sessions = sessions,
            offline = offline,
            loading = loading,
            selectedTabIndex = selectedTabIndex,
            onSelectTab = onSelectTab,
            night = night,
            palette = palette,
            onOpenSession = onOpenSession,
            onRequestArchiveSession = onRequestArchiveSession,
            onShowMore = onShowMore,
            visibleRowLimit = visibleRowLimit
        )
        return
    }

    val projection = remember(sessions, offline, loading, visibleRowLimit) {
        buildHomeSessionsTabsProjection(
            sessions = sessions,
            offline = offline,
            loading = loading,
            pageLimit = visibleRowLimit
        )
    }
    val colors = remember(night, palette) {
        resolveHomeSessionsTabBarColors(night = night, paper = false, palette = palette)
    }
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val glassEdge = tokens.edge
    val cardShape = ContinuousRoundedRectangle(22.dp)
    val memory = LocalHomePositionMemory.current

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(projection.runningCount > 0) {
        if (projection.runningCount > 0) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassTier(
                tier = GlassMaterialTier.CONTENT_CARD,
                shape = cardShape,
                night = night,
                palette = palette
            )
            .glassTouchLumen(
                shape = cardShape,
                night = night,
                accent = tokens.accent
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 5.dp)
        ) {
            val fontScale = LocalDensity.current.fontScale
            val reduceMotion = LocalReduceMotion.current
            var activeTab by remember(memory) {
                mutableStateOf(memory?.tab ?: HomeSessionsTab.fromIndex(selectedTabIndex))
            }
            LaunchedEffect(selectedTabIndex, memory) {
                if (memory == null) {
                    activeTab = HomeSessionsTab.fromIndex(selectedTabIndex)
                }
            }
            val activeItemCount = projection.countFor(activeTab)
            val targetBodyHeight = remember(fontScale, visibleRowLimit, activeItemCount) {
                resolveHomeSessionsCompactBodyHeightDp(
                    fontScale = fontScale,
                    paper = false,
                    itemCount = activeItemCount,
                    visibleRowLimit = visibleRowLimit
                ).dp
            }
            val bodyHeight by animateDpAsState(
                targetValue = targetBodyHeight,
                animationSpec = if (reduceMotion) {
                    tween(durationMillis = 80, easing = FastOutSlowInEasing)
                } else {
                    spring(dampingRatio = 0.88f, stiffness = 420f)
                },
                label = "home_sessions_compact_body_height"
            )
            val isolateActiveTabScroll = shouldIsolateHomeSessionsVerticalScroll(
                itemCount = activeItemCount,
                visibleRowLimit = visibleRowLimit
            )
            val bodyNestedScroll = rememberHomeSessionTabsNestedScrollConnection(enabled = isolateActiveTabScroll)

            CyclicSwipeTabs(
                tabCount = HomeSessionsTab.entries.size,
                initialTabIndex = memory?.tab?.pageIndex ?: HomeSessionsTab.fromIndex(selectedTabIndex).pageIndex,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bodyHeight)
                    .nestedScroll(bodyNestedScroll),
                stateKey = memory,
                onTabSettled = { index ->
                    val settled = HomeSessionsTab.fromIndex(index)
                    activeTab = settled
                    memory?.tab = settled
                    if (selectedTabIndex != index) onSelectTab(index)
                },
                tabBar = { motion, selectTab ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HomeGlassSlidingTabBar(
                            motion = motion,
                            projection = projection,
                            colors = colors,
                            modifier = Modifier.weight(1f),
                            onSelectTab = selectTab
                        )
                        val viewAllDesc = stringResource(R.string.home_cd_view_all_sessions)
                        val allBtnLabel = if (projection.totalCount > 0) {
                            stringResource(R.string.home_sessions_all_count, projection.totalCount)
                        } else {
                            stringResource(R.string.home_sessions_all)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(31.dp)
                                .clip(ContinuousCapsule)
                                .background(colors.allButtonBg)
                                .clickable(onClick = onShowMore)
                                .semantics { contentDescription = viewAllDesc }
                                .padding(horizontal = 9.dp)
                        ) {
                            Text(
                                text = allBtnLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.allButtonInk,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    HorizontalDivider(
                        thickness = 0.55.dp,
                        color = glassEdge.copy(alpha = if (night) 0.24f else 0.42f),
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            ) { page ->
                val tab = HomeSessionsTab.fromIndex(page)
                val items = projection.visibleFor(tab)
                if (items.isEmpty()) {
                    HomeGlassSessionsEmptyState(
                        tab = tab,
                        loading = loading,
                        night = night,
                        inkSub = inkSub,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    HomeSessionList(
                        sessions = items,
                        tab = tab,
                        dataReady = !loading,
                        night = night,
                        palette = palette,
                        paper = false,
                        ink = inkMain,
                        secondary = inkSub,
                        accent = tokens.accent,
                        visibleRowLimit = visibleRowLimit
                    ) { idx, s ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = HomeSessionsFixedHeightSpec.GLASS_DIVIDER_THICKNESS_DP.dp,
                                color = glassEdge.copy(alpha = if (night) 0.34f else 0.50f),
                                modifier = Modifier.padding(start = 50.dp, end = 14.dp)
                            )
                        }
                        HomeGlassSessionRow(
                            session = s,
                            tab = tab,
                            nowMs = nowMs,
                            night = night,
                            palette = palette,
                            colors = colors,
                            inkMain = inkMain,
                            inkSub = inkSub,
                            onOpen = { onOpenSession(s) },
                            onArchive = onRequestArchiveSession
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeGlassSlidingTabBar(
    motion: CyclicTabsMotion,
    projection: HomeSessionsTabsProjection,
    colors: HomeSessionsTabBarColors,
    modifier: Modifier = Modifier,
    onSelectTab: (Int) -> Unit
) {
    val tabs = HomeSessionsTab.entries
    val boundsMap = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }
    val pillBorderBrush = remember(colors.pillHighlightTop, colors.pillHighlightBottom) {
        Brush.verticalGradient(listOf(colors.pillHighlightTop, colors.pillHighlightBottom))
    }

    Box(
        modifier = modifier
            .height(31.dp)
            .clip(ContinuousCapsule)
            .background(colors.trackBg)
            .border(0.75.dp, colors.trackBorder, ContinuousCapsule)
            .padding(2.5.dp)
    ) {
        if (boundsMap.isNotEmpty() && rowHeightPx > 0f) {
            CyclicTabIndicator(
                motion = motion,
                bounds = boundsMap,
                height = rowHeightPx,
                modifier = Modifier
                    .clip(ContinuousCapsule)
                    .background(colors.pillBg)
                    .border(0.75.dp, pillBorderBrush, ContinuousCapsule)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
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
                    animationSpec = tween(160),
                    label = "home_tab_text_${tab.name}"
                )
                val preMeasureBg = if (boundsMap.isEmpty() && active) {
                    Modifier
                        .background(colors.pillBg)
                        .border(0.75.dp, pillBorderBrush, ContinuousCapsule)
                } else {
                    Modifier
                }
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
                        .clip(ContinuousCapsule)
                        .then(preMeasureBg)
                        .selectable(
                            selected = active,
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab
                        ) { onSelectTab(tab.pageIndex) }
                        .padding(horizontal = 4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp)
                    ) {
                        Text(
                            text = stringResource(
                                when (tab) {
                                    HomeSessionsTab.PINNED -> R.string.home_tab_pinned
                                    HomeSessionsTab.RECENT -> R.string.home_tab_recent
                                    HomeSessionsTab.RUNNING -> R.string.status_running
                                }
                            ),
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (tab == HomeSessionsTab.RUNNING && badge.isNotEmpty()) {
                            Box(
                                Modifier
                                    .size(5.5.dp)
                                    .clip(CircleShape)
                                    .background(colors.liveDot)
                            )
                            Text(
                                text = badge,
                                fontSize = 10.5.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.liveCountInk,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false
                            )
                        } else if (tab == HomeSessionsTab.PINNED && badge.isNotEmpty()) {
                            Text(
                                text = badge,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) colors.selectedCountInk else colors.unselectedCountInk,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeGlassSessionsEmptyState(
    tab: HomeSessionsTab,
    loading: Boolean,
    night: Boolean,
    inkSub: Color,
    modifier: Modifier = Modifier
) {
    val reduceMotion = LocalReduceMotion.current
    if (loading) {
        val shimmerAlpha = if (reduceMotion) {
            if (night) 0.14f else 0.10f
        } else {
            val transition = rememberInfiniteTransition(label = "home_sessions_shimmer")
            transition.animateFloat(
                initialValue = if (night) 0.08f else 0.06f,
                targetValue = if (night) 0.20f else 0.14f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "home_sessions_shimmer_alpha"
            ).value
        }
        val barColor = inkSub.copy(alpha = shimmerAlpha)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            repeat(2) { idx ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(barColor))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(if (idx == 0) 0.56f else 0.44f)
                                .height(10.dp)
                                .clip(ContinuousCapsule)
                                .background(barColor)
                        )
                        Box(
                            Modifier
                                .fillMaxWidth(if (idx == 0) 0.78f else 0.62f)
                                .height(8.dp)
                                .clip(ContinuousCapsule)
                                .background(barColor.copy(alpha = shimmerAlpha * 0.75f))
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.home_sessions_refreshing_hint),
                fontSize = 11.sp,
                color = inkSub.copy(alpha = 0.85f),
                maxLines = 1
            )
        }
        return
    }
    val message = stringResource(
        when (tab) {
            HomeSessionsTab.PINNED -> R.string.home_sessions_empty_pinned
            HomeSessionsTab.RECENT -> R.string.home_sessions_empty_recent
            HomeSessionsTab.RUNNING -> R.string.home_sessions_empty_running
        }
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (tab == HomeSessionsTab.PINNED) {
                SessionPinIcon(inkSub.copy(alpha = 0.72f), description = null)
            } else if (tab == HomeSessionsTab.RUNNING) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(inkSub.copy(alpha = 0.42f))
                )
            }
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = inkSub,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun HomeGlassSessionRow(
    session: SessionProjection,
    tab: HomeSessionsTab,
    nowMs: Long,
    night: Boolean,
    palette: String,
    colors: HomeSessionsTabBarColors,
    inkMain: Color,
    inkSub: Color,
    onOpen: () -> Unit,
    onArchive: (SessionProjection) -> Unit
) {
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = session.status,
        activeSubagentCount = session.activeSubagentCount,
        backgroundActive = session.backgroundActive
    )
    val displayStatusLabel = displayStatus.localizedDirectoryLabel()
    val runningLabel = stringResource(R.string.status_running)
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, night, inkSub)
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

    SessionPinRow(
        session = session,
        night = night,
        palette = palette,
        onOpen = onOpen,
        onArchive = onArchive,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box {
            PocketRoleTile(session.agent, 26.dp, night)
            if (displayStatus.hasActiveIndicator) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusAccent)
                        .border(1.2.dp, if (night) Color(0xFF141822) else Color.White, CircleShape)
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = session.displayTitle,
                    fontSize = 13.5.sp,
                    lineHeight = HomeSessionsFixedHeightSpec.GLASS_TITLE_LINE_HEIGHT_SP.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (displayStatus.isBackgroundDerived || displayStatus.kind == SessionDisplayKind.WAITING) {
                    Box(
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(statusAccent.copy(alpha = if (night) 0.20f else 0.12f))
                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = displayStatusLabel,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusAccent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (session.pinned) {
                    SessionPinIcon(inkSub.copy(alpha = 0.78f), size = 12.dp)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = rememberPreviewMarkdown(sub, night, inkMain),
                    fontSize = 11.sp,
                    lineHeight = HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP.sp,
                    color = if (isRunning) colors.liveCountInk else inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (rightTimeText.isNotEmpty()) {
                    Text(
                        text = rightTimeText,
                        fontSize = if (isRunning && elapsed.isNotEmpty()) 10.5.sp else 10.sp,
                        lineHeight = HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP.sp,
                        fontWeight = if (isRunning) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isRunning) colors.liveCountInk else inkSub.copy(alpha = 0.76f),
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
