package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlinx.coroutines.delay

@Composable
internal fun JournalUpdateNotice(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onOpen: () -> Unit,
    onDismiss: (Long) -> Unit
) {
    val rel = update.availableRelease ?: return
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val seal = JournalPaper.margin(night)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 5.dp, note = true, accentEdge = seal)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(seal)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(stringResource(R.string.home_update_badge_new), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = JournalPaper.onSeal(night))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(
                    if (update.downloading) R.string.home_update_downloading else R.string.home_update_available,
                    rel.versionName
                ),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = ink
            )
            if (rel.notes.isNotBlank()) {
                Text(rel.notes, fontSize = 11.sp, color = inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = { onDismiss(rel.versionCode) }, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.home_cd_dismiss_update), tint = inkMuted, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
internal fun JournalSectionHeader(
    eyebrow: String,
    title: String,
    night: Boolean,
    palette: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val stamp = JournalPaper.stamp(palette, night)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = eyebrow,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
                color = inkMuted
            )
            Text(
                text = title,
                fontSize = 17.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                color = ink
            )
        }
        if (actionLabel != null && onAction != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 4.dp)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = stamp
                )
            }
        }
    }
}

/**
 * Paper Journal Unified 3-Tab Swipeable Home Sessions Ledger (ISS-157):
 * Pure cotton-paper card with ink-underline / stamp-wash sliding tabs (`置顶 | 最近 | 运行中`),
 * compact right-aligned `全部 (N) ›` stamp, and `HorizontalPager` body. Strictly 0 `GlassProbe` hits.
 */
@Composable
internal fun JournalHomeSessionsCard(
    sessions: List<SessionProjection>,
    offline: Boolean,
    loading: Boolean,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    night: Boolean,
    palette: String,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit,
    onShowMore: () -> Unit,
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT,
    onOrganizeGroups: (() -> Unit)? = null,
    groupsCount: Int = 0,
    onSwitchToGroups: (() -> Unit)? = null
) {
    val projection = remember(sessions, offline, loading, visibleRowLimit) {
        buildHomeSessionsTabsProjection(
            sessions = sessions,
            offline = offline,
            loading = loading,
            pageLimit = visibleRowLimit
        )
    }
    val colors = remember(night, palette) {
        resolveHomeSessionsTabBarColors(night = night, paper = true, palette = palette)
    }
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 5.dp)
    ) {
        val fontScale = LocalDensity.current.fontScale
        val fixedBodyHeight = remember(fontScale, visibleRowLimit) {
            resolveHomeSessionsFixedBodyHeightDp(
                fontScale = fontScale,
                paper = true,
                rowCount = visibleRowLimit
            ).dp
        }
        var activeTab by remember(memory) {
            mutableStateOf(memory?.tab ?: HomeSessionsTab.fromIndex(selectedTabIndex))
        }
        LaunchedEffect(selectedTabIndex, memory) {
            if (memory == null) {
                activeTab = HomeSessionsTab.fromIndex(selectedTabIndex)
            }
        }
        val isolateActiveTabScroll = shouldIsolateHomeSessionsVerticalScroll(
            itemCount = projection.countFor(activeTab),
            visibleRowLimit = visibleRowLimit
        )
        val bodyNestedScroll = rememberHomeSessionTabsNestedScrollConnection(enabled = isolateActiveTabScroll)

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
                        .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 0.dp)
                ) {
                    JournalHomeSlidingTabBar(
                        motion = motion,
                        projection = projection,
                        colors = colors,
                        modifier = Modifier.fillMaxWidth(),
                        onSelectTab = selectTab
                    )
                }

                HorizontalDivider(thickness = 0.75.dp, color = rule)
            }
        ) { page ->
            val tab = HomeSessionsTab.fromIndex(page)
            val items = projection.visibleFor(tab)
            if (items.isEmpty()) {
                JournalHomeSessionsEmptyState(
                    tab = tab,
                    inkMuted = inkMuted,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                HomeSessionList(
                    sessions = items,
                    tab = tab,
                    dataReady = !loading,
                    night = night,
                    palette = palette,
                    paper = true,
                    ink = ink,
                    secondary = inkMuted,
                    accent = stamp,
                    visibleRowLimit = visibleRowLimit
                ) { idx, s ->
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = HomeSessionsFixedHeightSpec.PAPER_DIVIDER_THICKNESS_DP.dp,
                            color = rule,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                    JournalHomeSessionRow(
                        session = s,
                        tab = tab,
                        nowMs = nowMs,
                        night = night,
                        palette = palette,
                        ink = ink,
                        inkMuted = inkMuted,
                        liveInk = colors.liveCountInk,
                        onOpen = { onOpenSession(s) },
                        onArchive = onRequestArchiveSession
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.75.dp, color = rule)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (onSwitchToGroups != null && groupsCount > 0) {
                val switchDesc = stringResource(R.string.deck_groups)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 4.dp)
                        .paperStampAction(stamp, onSwitchToGroups)
                        .semantics { contentDescription = switchDesc }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${stringResource(R.string.deck_groups)} $groupsCount",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = stamp,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else if (onOrganizeGroups != null) {
                val organizeDesc = stringResource(R.string.groups_smart)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 4.dp)
                        .paperStampAction(stamp, onOrganizeGroups)
                        .semantics { contentDescription = organizeDesc }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    DeckSparkleIcon(
                        tint = stamp,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = organizeDesc,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = stamp,
                        maxLines = 1,
                        softWrap = false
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
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 4.dp)
                    .paperStampAction(stamp, onShowMore)
                    .semantics { contentDescription = viewAllDesc }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = allBtnLabel,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.allButtonInk,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun JournalHomeSlidingTabBar(
    motion: CyclicTabsMotion,
    projection: HomeSessionsTabsProjection,
    colors: HomeSessionsTabBarColors,
    modifier: Modifier = Modifier,
    onSelectTab: (Int) -> Unit
) {
    val tabs = HomeSessionsTab.entries
    val boundsMap = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }
    val stampShape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 2.dp, bottomEnd = 2.dp)

    Box(modifier = modifier.height(34.dp).clipToBounds()) {
        CyclicTabIndicator(
            motion = motion,
            bounds = boundsMap,
            height = rowHeightPx,
            modifier = Modifier
                .clip(stampShape)
                .background(colors.pillBg)
                .drawBehind {
                    val barH = 2.2.dp.toPx()
                    drawRect(
                        color = colors.underlineColor,
                        topLeft = Offset(0f, size.height - barH),
                        size = Size(size.width, barH)
                    )
                }
        )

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
                    animationSpec = tween(140),
                    label = "journal_home_tab_text_${tab.name}"
                )
                val preMeasureMod = if (boundsMap.isEmpty() && active) {
                    Modifier
                        .clip(stampShape)
                        .background(colors.pillBg)
                        .drawBehind {
                            val barH = 2.2.dp.toPx()
                            drawRect(
                                color = colors.underlineColor,
                                topLeft = Offset(0f, size.height - barH),
                                size = Size(size.width, barH)
                            )
                        }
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
                        .then(preMeasureMod)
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
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontFamily = if (active) FontFamily.Serif else FontFamily.Default,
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
                                fontFamily = FontFamily.Monospace,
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
                                fontFamily = FontFamily.Monospace,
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
private fun JournalHomeSessionsEmptyState(
    tab: HomeSessionsTab,
    inkMuted: Color,
    modifier: Modifier = Modifier
) {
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
                SessionPinIcon(inkMuted.copy(alpha = 0.78f), description = null)
            } else if (tab == HomeSessionsTab.RUNNING) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(inkMuted.copy(alpha = 0.45f))
                )
            }
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = inkMuted,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun JournalHomeSessionRow(
    session: SessionProjection,
    tab: HomeSessionsTab,
    nowMs: Long,
    night: Boolean,
    palette: String,
    ink: Color,
    inkMuted: Color,
    liveInk: Color,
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
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, night, inkMuted)
    val pInk = JournalPaper.platformInk(session.agent, night)
    val edgeColor = when (displayStatus.kind) {
        SessionDisplayKind.RUNNING -> liveInk
        SessionDisplayKind.WAITING -> JournalPaper.warn(night)
        SessionDisplayKind.SUBAGENT_ACTIVE,
        SessionDisplayKind.BACKGROUND_ACTIVE -> statusAccent
        SessionDisplayKind.IDLE -> pInk.copy(alpha = 0.72f)
    }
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
        modifier = Modifier
            .drawBehind {
                drawRect(
                    color = edgeColor,
                    topLeft = Offset(0f, 9.dp.toPx()),
                    size = Size(3.dp.toPx(), (size.height - 18.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                )
            }
            .padding(start = 13.dp, end = 12.dp, top = 9.5.dp, bottom = 9.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box {
            PocketRoleTile(session.agent, 24.dp, night)
            if (isRunning) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(6.5.dp)
                        .clip(CircleShape)
                        .background(liveInk)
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
                    lineHeight = HomeSessionsFixedHeightSpec.PAPER_TITLE_LINE_HEIGHT_SP.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (displayStatus.isBackgroundDerived || displayStatus.kind == SessionDisplayKind.WAITING) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(statusAccent.copy(alpha = if (night) 0.22f else 0.12f))
                            .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = displayStatusLabel,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = statusAccent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (session.pinned) {
                    SessionPinIcon(inkMuted.copy(alpha = 0.82f), size = 12.dp)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = rememberPreviewMarkdown(sub, night, ink),
                    fontSize = 11.5.sp,
                    lineHeight = HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP.sp,
                    color = if (isRunning) liveInk else inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (rightTimeText.isNotEmpty()) {
                    Text(
                        text = rightTimeText,
                        fontSize = 10.5.sp,
                        lineHeight = HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (isRunning) FontWeight.Bold else FontWeight.Normal,
                        color = if (isRunning) liveInk else inkMuted,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
