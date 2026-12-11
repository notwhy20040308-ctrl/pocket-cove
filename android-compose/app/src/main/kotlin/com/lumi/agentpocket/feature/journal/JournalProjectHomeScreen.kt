package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Independent Editorial-Stationery Project Home Screen for Paper Journal (Hybrid B+A):
 * - Matches JournalDirectoryScreen & JournalChatScreen with procedural cotton/charcoal paper texture
 * - Broadsheet double-rule masthead + square ink-framed tools
 * - Horizontal folder-index project tabs + tactile folio hero card with kraft sticky-note highlight
 * - Stamp-chip platform filters & book-index recent sessions list
 * - Zero Liquid Glass / GlassProbe calls across main view and all 3 secondary sheets
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun JournalProjectHomeScreen(
    state: AgentPocketUiState,
    onToggleNight: () -> Unit,
    onCyclePalette: () -> Unit,
    onQuickLumi: () -> Unit,
    onToggleList: () -> Unit,
    onPerspectiveChange: (String) -> Unit,
    onPlatformFilterChange: (String) -> Unit,
    onOpenFixtureSheet: () -> Unit,
    onOpenUpdateSheet: () -> Unit,
    onDismissUpdateBanner: (Long) -> Unit,
    onRefresh: () -> Unit,
    onOpenTelemetry: () -> Unit,
    onOpenConnection: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit,
    onOpenFridge: () -> Unit = {},
    onSaveHeroId: (String) -> Unit,
    onToast: (String) -> Unit,
    sessionsForProject: (TimelineModel.ProjectGroup, String?) -> List<PocketModels.SessionItem>,
    notificationsReady: Boolean = false,
    onOpenCreateSession: (String) -> Unit = {},
    onToggleNotifications: () -> Unit = {},
    bottomNav: (@Composable (Modifier) -> Unit)? = null
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val orbs = remember(state.projects, state.sessions, state.perspective, ctx) {
        if (state.perspective == "project") buildProjectOrbs(state.projects.filter { it.id.isNotEmpty() }, state.sessions)
        else buildPlatformOrbs(state.sessions, state.projects, ctx)
    }

    var heroId by remember { mutableStateOf<String?>(state.savedHeroId.ifEmpty { null }) }
    var starBandGroup by remember { mutableStateOf<Pair<TimelineModel.ProjectGroup, String?>?>(null) }
    var platformPicker by remember { mutableStateOf<Pair<String, List<PocketModels.SessionItem>>?>(null) }
    var quickSatSheet by remember { mutableStateOf<BubbleOrbItem?>(null) }

    LaunchedEffect(orbs) {
        if (heroId == null || orbs.none { it.id == heroId }) {
            val preferred = if (state.savedHeroId.isNotEmpty() && orbs.any { it.id == state.savedHeroId }) {
                state.savedHeroId
            } else {
                orbs.firstOrNull { it.activeCount > 0 }?.id
                    ?: orbs.firstOrNull { it.count > 0 }?.id
                    ?: orbs.firstOrNull()?.id
            }
            heroId = preferred
        }
    }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val night = state.nightMode
    val palette = state.themePalette
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = remember(activeTokens, provider, night, palette) {
        if (activeTokens.night == night && activeTokens.palette == palette) activeTokens
        else provider.resolveTokens(night = night, palette = palette)
    }
    val ink = tokens.colors.inkPrimary
    val inkMuted = tokens.colors.inkSecondary
    val rule = tokens.colors.divider
    val stamp = tokens.colors.accent
    val seal = tokens.colors.sealAccent
    val heroOrb = orbs.firstOrNull { it.id == heroId } ?: orbs.firstOrNull()

    val group = heroOrb?.projectGroup
    val (filteredSessions, count) = selectedProjectWork(state, group, starBandGroup?.first, sessionsForProject)
    androidx.activity.compose.BackHandler(enabled = !state.useBubbleCanvas && starBandGroup == null, onBack = onToggleList)

    fun openOrbAction(orb: BubbleOrbItem) {
        if (orb.projectGroup != null) {
            val list = sessionsForProject(orb.projectGroup, null)
            val hasMilestones = orb.projectGroup.milestoneCount > 0
            when {
                list.size == 1 && !hasMilestones -> onOpenSession(list[0])
                else -> starBandGroup = orb.projectGroup to null
            }
        } else if (orb.platformKey != null) {
            val matched = state.sessions.filter { it.agent == orb.platformKey }
            when {
                matched.size == 1 -> onOpenSession(matched[0])
                matched.isEmpty() -> onToast(context.getString(R.string.home_project_no_active_toast, orb.title))
                else -> platformPicker = context.getString(R.string.home_project_sessions_sheet_title, orb.title) to matched
            }
        }
    }

    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val headerPadTopDp = if (headerHeightPx > 0) with(density) { headerHeightPx.toDp() } else statusTopDp + 74.dp

    Box(modifier = Modifier.fillMaxSize()) {
        JournalBackdrop(night)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = headerPadTopDp)
        ) {
            if (state.useBubbleCanvas) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Spacer(Modifier.height(6.dp))

                    if (state.appUpdate.hasUnreadUpdate || state.appUpdate.downloading) {
                        JournalProjectUpdateStrip(
                            update = state.appUpdate,
                            night = night,
                            onOpen = onOpenUpdateSheet,
                            onDismiss = onDismissUpdateBanner
                        )
                    }

                    // Horizontal Folder-Index Project Tabs
                    state.projects.firstOrNull { it.id.isEmpty() }?.let { unassigned ->
                        UnassignedEntry(night) { starBandGroup = unassigned to null }
                    }
                    if (orbs.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 2.dp)
                        ) {
                            items(orbs, key = { it.id }) { orb ->
                                val isSelected = orb.id == heroOrb?.id
                                val tabShape = RoundedCornerShape(5.dp)
                                Column(
                                    modifier = Modifier
                                        .clip(tabShape)
                                        .paperFolderTabBackground(night = night, selected = isSelected)
                                        .border(
                                            if (isSelected) 1.2.dp else 0.85.dp,
                                            if (isSelected) stamp else rule,
                                            tabShape
                                        )
                                        .semantics {
                                            contentDescription = (if (isSelected) "hero_" else "orb_") + orb.id
                                            this.selected = isSelected
                                        }
                                        .combinedClickable(
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                if (isSelected) {
                                                    openOrbAction(orb)
                                                } else {
                                                    heroId = orb.id
                                                    onSaveHeroId(orb.id)
                                                }
                                            },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                heroId = orb.id
                                                onSaveHeroId(orb.id)
                                                if (orb.satellites.isNotEmpty()) quickSatSheet = orb
                                            }
                                        )
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(if (isSelected) 2.5.dp else 0.dp)
                                            .background(stamp)
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 8.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)
                                    ) {
                                        PocketRoleTile(roleKey = orb.roleKey, size = 21.dp, nightMode = night)
                                        Spacer(Modifier.width(7.dp))
                                        Text(
                                            text = PocketModels.truncate(orb.title, 12),
                                            fontSize = 12.5.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) ink else inkMuted,
                                            maxLines = 1
                                        )
                                        if (orb.projectGroup != null || orb.count > 0) {
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = "${orb.count}",
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isSelected) seal else inkMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Centerpiece: Editorial Project Folio Hero Card
                    if (heroOrb != null) {
                        AnimatedContent(
                            targetState = heroOrb,
                            contentKey = { it.id },
                            transitionSpec = {
                                (fadeIn(tween(200)) + slideInHorizontally(tween(220)) { it / 16 }) togetherWith
                                    (fadeOut(tween(150)) + slideOutHorizontally(tween(170)) { -it / 18 })
                            },
                            label = "journalHeroSwap"
                        ) { orb ->
                            JournalProjectHeroCard(
                                orb = orb,
                                night = night,
                                palette = palette,
                                onOpen = { openOrbAction(orb) },
                                onOpenMilestones = { orb.projectGroup?.let { starBandGroup = it to null } },
                                onLongPress = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (orb.satellites.isNotEmpty()) quickSatSheet = orb
                                }
                            )
                        }
                    } else {
                        Box(
                            modifier = with(provider) {
                                Modifier
                                    .fillMaxWidth()
                                    .cardSurface(tokens = tokens, elevated = true, accentEdge = null, shape = RoundedCornerShape(6.dp))
                                    .padding(20.dp)
                            }
                        ) {
                            Text(stringResource(R.string.home_project_syncing_folio), color = inkMuted, fontSize = 13.5.sp)
                        }
                    }

                    JournalProjectRecentWork(
                        state, filteredSessions, count, onPlatformFilterChange, onToggleList, onRefresh, onOpenSession
                    )

                    Spacer(Modifier.height(104.dp))
                }
            } else {
                JournalProjectList(
                    state,
                    group?.name ?: stringResource(R.string.home_project_all_sessions_title),
                    count,
                    filteredSessions,
                    onToggleList,
                    onOpenSession
                )
            }
        }

        // Top Editorial Masthead (pinned flat cotton paper + double ink rule — unified with JournalDirectoryScreen)
        val offline = !state.connMeta.online || state.connMeta.stale
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .background(tokens.colors.badgeBacking)
                .statusBarsPadding()
        ) {
            JournalEditorialMasthead(
                fixtureScenario = state.fixtureScenario,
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
                onOpenSettings = onOpenConnection
            )
            JournalEditorialRule(night = night, modifier = Modifier.padding(horizontal = 16.dp))
        }

        bottomNav?.invoke(Modifier.align(Alignment.BottomCenter))
    }

    // ---- Secondary Sheets (100% pure JournalBottomSheet, zero Liquid Glass / GlassProbe) ----
    starBandGroup?.let { (opened, focusAgent) ->
        val group = state.projects.firstOrNull { it.id == opened.id } ?: opened
        JournalProjectArchiveSheet(group, focusAgent, state, sessionsForProject, onOpenSession) {
            starBandGroup = null
        }
    }

    quickSatSheet?.let { orb ->
        JournalProjectQuickSheet(orb, night, palette, onDismiss = { quickSatSheet = null }) { sat ->
            quickSatSheet = null
            if (orb.projectGroup != null) {
                if (sat.key == "apm") {
                    starBandGroup = orb.projectGroup to "apm"
                } else {
                    val matched = sessionsForProject(orb.projectGroup, sat.key)
                    if (matched.size == 1) onOpenSession(matched[0])
                    else starBandGroup = orb.projectGroup to sat.key
                }
            } else if (orb.platformKey != null) {
                val matched = state.sessions.filter { it.agent == orb.platformKey && it.projectId == sat.key }
                if (matched.size == 1) onOpenSession(matched[0])
                else platformPicker = "${orb.title} · ${sat.label}" to matched
            }
        }
    }

    platformPicker?.let { (title, list) ->
        JournalProjectPlatformSheet(title, list, state, onDismiss = { platformPicker = null }, onOpenSession = onOpenSession)
    }
}
