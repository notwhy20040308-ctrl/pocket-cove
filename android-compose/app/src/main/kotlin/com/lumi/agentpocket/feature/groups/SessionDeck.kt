package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val HOME_DECK_GROUPS_MODE_KEY = "home_session_deck_groups_mode"
internal const val HOME_DECK_TAB_INDEX_KEY = "home_session_deck_tab_index"

internal fun parseStoredGroupsMode(raw: String): Boolean = raw.trim() != "0"

internal fun parseStoredSessionsTabIndex(raw: String): Int {
    val parsed = raw.trim().toIntOrNull() ?: HomeSessionsTab.DEFAULT_INDEX
    return HomeSessionsTab.fromIndex(parsed).pageIndex
}

@Stable
internal class DeckActions(
    initialDirectory: GroupDirectory,
    initialHost: String,
    initialHostCount: Int = 1,
    initialOnline: Boolean,
    initialShowGroupsMode: Boolean = true,
    private val onShowGroupsModeChange: (Boolean) -> Unit = {},
    initialSessionsTabIndex: Int = HomeSessionsTab.DEFAULT_INDEX,
    private val onSessionsTabIndexChange: (Int) -> Unit = {},
    val hosts: () -> Unit,
    val organize: () -> Unit,
    val archive: (SessionGroup) -> Unit,
    val openMember: (DeckMember) -> Unit,
    val createGroup: () -> Unit = {},
    val editGroup: (SessionGroup) -> Unit = {},
) {
    var directory by mutableStateOf(initialDirectory)
    var host by mutableStateOf(initialHost)
    var hostCount by mutableIntStateOf(initialHostCount)
    var online by mutableStateOf(initialOnline)
    var showGroupsMode by mutableStateOf(initialShowGroupsMode)
        private set
    var sessionsTabIndex by mutableIntStateOf(HomeSessionsTab.fromIndex(initialSessionsTabIndex).pageIndex)
        private set

    fun selectGroupsMode(groupsMode: Boolean) {
        if (showGroupsMode != groupsMode) showGroupsMode = groupsMode
        onShowGroupsModeChange(groupsMode)
    }

    fun selectSessionsTab(index: Int) {
        val clamped = HomeSessionsTab.fromIndex(index).pageIndex
        if (sessionsTabIndex != clamped) sessionsTabIndex = clamped
        onSessionsTabIndexChange(clamped)
    }
}

internal val LocalSessionDeck = compositionLocalOf<DeckActions?> { null }

@Composable
internal fun SessionDeck(
    deck: DeckActions,
    sessions: List<SessionProjection>,
    offline: Boolean,
    loading: Boolean,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    night: Boolean,
    palette: String,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
    more: () -> Unit,
    openArchived: (() -> Unit)? = null,
) {
    val directory = deck.directory
    val tokens = rememberUiSkinTokens(night, palette)

    val activeTabIndex = deck.sessionsTabIndex
    val selectTab: (Int) -> Unit = remember(deck, onSelectTab) {
        { idx ->
            deck.selectSessionsTab(idx)
            onSelectTab(idx)
        }
    }

    // When no groups are configured, render the unified 3-tab Home card directly
    // with a compact one-tap Smart Organize icon in its header — zero extra glass layers or layout bloat.
    val surfaceProvider = LocalUiSurfaceProvider.current
    if (directory.groups.isEmpty()) {
        UnifiedHomeSessionsSection(
            sessions = sessions,
            onOpenSession = open,
            onRequestArchiveSession = archiveSession,
            onShowMore = more,
            offline = offline,
            loading = loading,
            selectedTabIndex = activeTabIndex,
            onSelectTab = selectTab,
            onOrganizeGroups = deck.organize,
            onOpenArchived = openArchived,
            tokens = tokens,
            provider = surfaceProvider,
        )
        return
    }

    val showGroupsMode = deck.showGroupsMode
    val observed = remember(directory.members, sessions) {
        if (directory.members.isEmpty()) {
            sessions
        } else {
            val nativeIds = HashSet<String>(sessions.size * 2)
            sessions.forEach { nativeIds.add(it.id) }
            val extra = directory.members.values.mapNotNull { member ->
                if (member.id in nativeIds) null else member.projection
            }
            if (extra.isEmpty()) sessions else (sessions + extra).sortedByDescending { it.timestampMs }
        }
    }

    val openRow: (SessionProjection) -> Unit = remember(directory.members, sessions, deck, open) {
        val nativeIds = HashSet<String>(sessions.size * 2)
        sessions.forEach { nativeIds.add(it.id) }
        val handler: (SessionProjection) -> Unit = { row ->
            val fallback = directory.members[row.id]
            if (fallback != null && row.id !in nativeIds) deck.openMember(fallback) else open(row)
        }
        handler
    }

    val floatingChrome = tokens.capabilities.floatingChrome
    val colors = remember(night, palette, floatingChrome) {
        resolveHomeSessionsTabBarColors(night = night, paper = !floatingChrome, palette = palette)
    }

    // Zero double tab bars: in Sessions mode, UnifiedHomeSessionsSection renders a compact Groups pill right inside its own footer.
    if (!showGroupsMode) {
        UnifiedHomeSessionsSection(
            sessions = observed,
            onOpenSession = openRow,
            onRequestArchiveSession = archiveSession,
            onShowMore = more,
            offline = offline,
            loading = loading,
            selectedTabIndex = activeTabIndex,
            onSelectTab = selectTab,
            groupsCount = directory.groups.size,
            onSwitchToGroups = { deck.selectGroupsMode(true) },
            onOpenArchived = openArchived,
            tokens = tokens,
            provider = surfaceProvider,
        )
    } else {
        SingleCardGroupsDeck(
            deck = deck,
            directory = directory,
            observed = observed,
            night = night,
            palette = palette,
            tokens = tokens,
            colors = colors,
            onSwitchToSessions = { deck.selectGroupsMode(false) },
            open = openRow,
            archiveSession = archiveSession,
            more = more,
        )
    }
}

private data class DeckProjection(
    val pins: List<SessionProjection>,
    val byGroup: Map<String?, List<SessionProjection>>,
    val inbox: List<SessionProjection>,
    val groupNames: Map<String, String>,
)

internal data class DeckSnapshot(
    val pins: List<SessionProjection>,
    val byGroup: Map<String?, List<SessionProjection>>,
    val inbox: List<SessionProjection>,
    val groupNames: Map<String, String>,
    val inboxRunningCount: Int,
    val humanGroups: List<SessionGroup>,
    val aiGroups: List<SessionGroup>,
    val aiTotalSessions: Int,
    val aiRunningCount: Int,
    val runningSessions: List<SessionProjection>,
    val totalRunningCount: Int,
)

@Composable
private fun rememberDeckSnapshot(
    observed: List<SessionProjection>,
    directory: GroupDirectory,
): DeckSnapshot {
    val derived = remember(observed, directory.members, directory.assignments, directory.groups) {
        val pins = observed.filter { (directory.members[it.id]?.pinned ?: it.pinned) }
            .sortedWith(sessionDirectoryOrder)
        val pinIds = pins.mapTo(HashSet(pins.size * 2)) { it.id }
        // Keep every assigned member inside its group so expanded rows match group.totalCount;
        // exclude pinned sessions only from the unassigned inbox to avoid duplicating them right below the pinned strip.
        val allGrouped = observed.groupBy { directory.assignments[it.id] }
        val inboxList = allGrouped[null].orEmpty().filterNot { it.id in pinIds }
        val groupNames = directory.groups.associate { it.id to it.name }
        DeckProjection(pins, allGrouped, inboxList, groupNames)
    }
    val inboxRunningCount = remember(derived.inbox, directory.members) {
        derived.inbox.count { row ->
            directory.members[row.id]?.active == true ||
                SessionDisplayStatusResolver.resolve(row.status, row.activeSubagentCount, row.backgroundActive).kind == SessionDisplayKind.RUNNING
        }
    }
    val humanGroups = remember(directory.groups) { directory.groups.filter { it.audience != "ai" } }
    val aiGroups = remember(directory.groups) { directory.groups.filter { it.audience == "ai" } }
    val aiTotalSessions = remember(aiGroups) { aiGroups.sumOf { it.totalCount } }
    val aiRunningCount = remember(aiGroups) { aiGroups.sumOf { it.runningCount } }
    val runningSessions = remember(observed, directory.members) {
        observed.filter { row ->
            directory.members[row.id]?.active == true ||
                SessionDisplayStatusResolver.resolve(row.status, row.activeSubagentCount, row.backgroundActive).kind == SessionDisplayKind.RUNNING
        }.sortedWith(sessionDirectoryOrder)
    }
    val totalRunningCount = remember(directory.groups, inboxRunningCount, runningSessions.size) {
        maxOf(directory.groups.sumOf { it.runningCount } + inboxRunningCount, runningSessions.size)
    }
    return remember(
        derived,
        inboxRunningCount,
        humanGroups,
        aiGroups,
        aiTotalSessions,
        aiRunningCount,
        runningSessions,
        totalRunningCount,
    ) {
        DeckSnapshot(
            pins = derived.pins,
            byGroup = derived.byGroup,
            inbox = derived.inbox,
            groupNames = derived.groupNames,
            inboxRunningCount = inboxRunningCount,
            humanGroups = humanGroups,
            aiGroups = aiGroups,
            aiTotalSessions = aiTotalSessions,
            aiRunningCount = aiRunningCount,
            runningSessions = runningSessions,
            totalRunningCount = totalRunningCount,
        )
    }
}

@Composable
private fun SingleCardGroupsDeck(
    deck: DeckActions,
    directory: GroupDirectory,
    observed: List<SessionProjection>,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    onSwitchToSessions: () -> Unit,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
    more: () -> Unit,
    openArchived: (() -> Unit)? = null,
) {
    val snapshot = rememberDeckSnapshot(observed = observed, directory = directory)

    var inboxOpen by rememberSaveable { mutableStateOf(false) }
    var showAllInbox by rememberSaveable { mutableStateOf(false) }
    var aiDrawerOpen by rememberSaveable { mutableStateOf(false) }
    var fullscreenOpen by rememberSaveable { mutableStateOf(false) }
    val deckScrollState = rememberScrollState()
    val fastScrollDesc = stringResource(R.string.groups_fast_scroll)
    val fontScale = LocalDensity.current.fontScale
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val fixedBodyHeight = remember(fontScale, floatingChrome) {
        resolveHomeSessionsFixedBodyHeightDp(
            fontScale = fontScale,
            paper = !floatingChrome,
            rowCount = HOME_SESSIONS_PAGE_LIMIT
        ).dp
    }

    val surfaceProvider = LocalUiSurfaceProvider.current
    val cardShape = skinTokens.shapes.card
    val surfaceModifier = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = skinTokens)
            .let { mod ->
                if (floatingChrome) {
                    mod.glassTouchLumen(shape = cardShape, night = night, accent = tokens.colors.accent)
                } else mod
            }
    }
    val chrome = DeckChromeTokens(
        trackShape = skinTokens.shapes.chip,
        stamp = skinTokens.colors.accent,
        liveDotColor = if (floatingChrome) colors.liveDot else skinTokens.colors.live,
        liveInkColor = if (floatingChrome) colors.liveCountInk else skinTokens.colors.live,
        dividerThickness = if (floatingChrome) 0.55.dp else 0.75.dp,
        dividerColor = if (floatingChrome) tokens.colors.divider.copy(alpha = if (night) 0.24f else 0.42f) else skinTokens.colors.divider,
    )

    Column(modifier = surfaceModifier.padding(top = if (floatingChrome) 10.dp else 8.dp, bottom = 5.dp)) {
        // 1. Unified Card Header — matches UnifiedHomeSessionsSection's 31dp rhythm, clean title + compact inlay tools
        SessionDeckCardHeader(
            groupCount = directory.groups.size,
            totalRunningCount = snapshot.totalRunningCount,
            partial = directory.partial,
            night = night,
            tokens = tokens,
            colors = colors,
            chrome = chrome,
            onExpandFullscreen = { fullscreenOpen = true },
            onCreateGroup = deck.createGroup,
            onOrganize = deck.organize,
        )

        HorizontalDivider(
            thickness = chrome.dividerThickness,
            color = chrome.dividerColor,
            modifier = Modifier.padding(horizontal = if (floatingChrome) 12.dp else 0.dp)
        )

        // 2. Fixed 5-row height scrollable body — zero height jump when toggling Sessions <-> Groups
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(fixedBodyHeight)
        ) {
            val deckCanScroll by remember(deckScrollState) { derivedStateOf { deckScrollState.maxValue > 0 } }
            val fastScrollerSide = LocalFastScrollerSide.current
            val placement = resolveFastScrollerPlacement(fastScrollerSide)
            val railGutter = if (deckCanScroll) 14.dp else 0.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(deckScrollState)
                    .padding(
                        start = placement.startEdgePadding(railGutter),
                        end = placement.endEdgePadding(railGutter),
                    )
            ) {
                GroupsDeckBodyItems(
                    snapshot = snapshot,
                    directory = directory,
                    deck = deck,
                    night = night,
                    palette = palette,
                    tokens = tokens,
                    colors = colors,
                    chrome = chrome,
                    aiDrawerOpen = aiDrawerOpen,
                    onToggleAiDrawer = { aiDrawerOpen = !aiDrawerOpen },
                    inboxOpen = inboxOpen,
                    onToggleInbox = { inboxOpen = !inboxOpen },
                    showAllInbox = showAllInbox,
                    onToggleShowAllInbox = { showAllInbox = !showAllInbox },
                    defaultExpandRunning = false,
                    open = open,
                    archiveSession = archiveSession
                )
            }
            ScrollStateFastScroller(
                scrollState = deckScrollState,
                description = fastScrollDesc,
                paper = !floatingChrome,
                night = night,
                secondary = tokens.colors.inkSecondary,
                accent = tokens.colors.accent,
                side = fastScrollerSide,
                modifier = Modifier.matchParentSize()
            )
        }

        // 3. Matching Card Footer — exact same bottom-left / bottom-right muscle-memory anchors as Sessions mode!
        HorizontalDivider(
            thickness = chrome.dividerThickness,
            color = chrome.dividerColor,
            modifier = Modifier.padding(horizontal = if (floatingChrome) 12.dp else 0.dp)
        )
        SessionDeckCardFooter(
            observedCount = observed.size,
            night = night,
            tokens = tokens,
            colors = colors,
            chrome = chrome,
            onSwitchToSessions = onSwitchToSessions,
            onShowMore = more,
        )
    }

    if (fullscreenOpen) {
        SessionDeckFullscreenSheet(
            snapshot = snapshot,
            directory = directory,
            deck = deck,
            night = night,
            palette = palette,
            tokens = tokens,
            colors = colors,
            chrome = chrome,
            fastScrollDesc = fastScrollDesc,
            aiDrawerOpen = aiDrawerOpen,
            onToggleAiDrawer = { aiDrawerOpen = !aiDrawerOpen },
            inboxOpen = inboxOpen,
            onToggleInbox = { inboxOpen = !inboxOpen },
            showAllInbox = showAllInbox,
            onToggleShowAllInbox = { showAllInbox = !showAllInbox },
            onDismiss = { fullscreenOpen = false },
            open = open,
            archiveSession = archiveSession,
        )
    }
}
