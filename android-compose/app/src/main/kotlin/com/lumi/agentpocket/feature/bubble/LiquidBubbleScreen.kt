package com.lumi.agentpocket

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens


data class BubbleSatItem(
    val key: String,
    val label: String,
    val color: Color,
    val count: Int
)

data class BubbleOrbItem(
    val id: String,
    val roleKey: String,
    val title: String,
    val subtitle: String,
    val latestSummary: String,
    val latestTime: String,
    val topMilestoneTitle: String,
    val topMilestoneStatus: SessionCapabilities.ApmStatusMeta?,
    val color: Color,
    val count: Int,
    val activeCount: Int,
    val satellites: List<BubbleSatItem>,
    val projectGroup: TimelineModel.ProjectGroup? = null,
    val platformKey: String? = null
)

/**
 * AgentPocket Modern Razor-Thin Apple Crystal Glass Project Home Screen:
 * - Unified WorkbenchHomeHeader (status pill + Create / Notifications / Day-Night / Settings orbs)
 * - Crisp official Antigravity + Codex + Lumi minimalist sitting cat vector tiles
 * - Clean category glass pills + Hero spotlight glass card + recent conversations
 * - Zero redundant top/bottom tab bars (bottom iOS 26 floating dock owns Project <-> Platform + Fridge orb)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LiquidBubbleDiscoveryScreen(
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
    bottomNav: (@Composable (Modifier) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val night = state.nightMode
    val palette = state.themePalette
    val skinTokens = rememberUiSkinTokens(night, palette)
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent

    val orbs = remember(state.projects, state.sessions, state.perspective, ctx, skinTokens, state.platformDescriptors) {
        if (state.perspective == "project") {
            buildProjectOrbs(state.projects.filter { it.id.isNotEmpty() }, state.sessions, skinTokens)
        } else {
            buildPlatformOrbs(state.sessions, state.projects, ctx, skinTokens, state.platformDescriptors)
        }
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
                matched.isEmpty() -> onToast(ctx.getString(R.string.bubble_platform_no_active_sessions, orb.title))
                else -> platformPicker = ctx.getString(R.string.bubble_platform_sessions_title, orb.title) to matched
            }
        }
    }

    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val headerPadTopDp = if (headerHeightPx > 0) with(density) { headerHeightPx.toDp() } else statusTopDp + 64.dp
    val offline = !state.connMeta.online || state.connMeta.stale

    surfaceProvider.ViewportBackdropHost(
        tokens = skinTokens,
        captureContent = true,
        provideScreenBackdrop = true,
        content = { _ ->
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
                        .padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Spacer(Modifier.height(2.dp))

                    AppUpdateBanner(
                        update = state.appUpdate,
                        night = night,
                        palette = palette,
                        onOpenSheet = onOpenUpdateSheet,
                        onDismiss = onDismissUpdateBanner
                    )

                    // Category Crystal Glass Pills with Crisp Brand Vector Icons
                    state.projects.firstOrNull { it.id.isEmpty() }?.let { unassigned ->
                        UnassignedEntry(night) { starBandGroup = unassigned to null }
                    }
                    if (orbs.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            contentPadding = PaddingValues(vertical = 2.dp)
                        ) {
                            items(orbs, key = { it.id }) { orb ->
                                val selected = orb.id == heroOrb?.id
                                val scale by animateFloatAsState(
                                    targetValue = if (selected) 1.02f else 0.99f,
                                    animationSpec = spring(dampingRatio = 0.70f, stiffness = 340f),
                                    label = "pillScale_${orb.id}"
                                )
                                Box(
                                    modifier = Modifier
                                        .graphicsLayer {
                                            scaleX = scale
                                            scaleY = scale
                                        }
                                        .let { mod ->
                                            with(surfaceProvider) {
                                                mod.controlPillSurface(
                                                    tokens = skinTokens,
                                                    shape = skinTokens.shapes.chip,
                                                    active = selected,
                                                    tint = accent,
                                                )
                                            }
                                        }
                                        .semantics { contentDescription = (if (selected) "hero_" else "orb_") + orb.id }
                                        .combinedClickable(
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                if (selected) {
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
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 7.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
                                    ) {
                                        PocketRoleTile(roleKey = orb.roleKey, size = 24.dp, nightMode = night)
                                        Spacer(Modifier.width(7.dp))
                                        Text(
                                            text = PocketModels.truncate(orb.title, 11),
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = inkMain,
                                            maxLines = 1
                                        )
                                        if (orb.projectGroup != null || orb.count > 0) {
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = "${orb.count}",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (selected) accent else inkSub
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Centerpiece: Modern Razor-Thin Apple Crystal Glass Hero Card
                    if (heroOrb != null) {
                        AnimatedContent(
                            targetState = heroOrb,
                            contentKey = { it.id },
                            transitionSpec = {
                                (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 16 }) togetherWith
                                    (fadeOut(tween(160)) + slideOutHorizontally(tween(180)) { -it / 18 })
                            },
                            label = "heroCrystalSwap"
                        ) { orb ->
                            HeroCrystalCard(
                                orb = orb,
                                nightMode = night,
                                palette = palette,
                                onOpen = { openOrbAction(orb) },
                                onOpenMilestones = {
                                    orb.projectGroup?.let { starBandGroup = it to null }
                                },
                                onLongPress = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (orb.satellites.isNotEmpty()) quickSatSheet = orb
                                }
                            )
                        }
                    } else {
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier
                                    .fillMaxWidth()
                                    .cardSurface(tokens = skinTokens)
                            }
                        ) {
                            Text(
                                text = stringResource(R.string.bubble_syncing_hub_sessions),
                                color = inkSub,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    }

                    // Resumable Sessions Section (Project Progress first -> Platform filter chips -> Resumable sessions)
                    val recentPeers = remember(filteredSessions) { filteredSessions.take(6) }
                    val toggleViewCd = stringResource(R.string.bubble_toggle_view_cd)
                    val refreshLabel = stringResource(R.string.bubble_refresh)
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.bubble_continue_recent_work),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = inkSub,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .semantics { contentDescription = toggleViewCd }
                                    .let { mod ->
                                        with(surfaceProvider) {
                                            mod.controlPillSurface(
                                                tokens = skinTokens,
                                                shape = skinTokens.shapes.chip,
                                                active = false,
                                                tint = accent,
                                            )
                                        }
                                    }
                                    .clickable(onClick = onToggleList)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(stringResource(R.string.bubble_all_count, count), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = inkMain)
                            }
                            Spacer(Modifier.width(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = with(surfaceProvider) {
                                    Modifier.controlPillSurface(
                                        tokens = skinTokens,
                                        shape = skinTokens.shapes.chip,
                                        active = false,
                                        tint = accent,
                                    )
                                }
                                    .clickable(onClick = onRefresh)
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = refreshLabel, tint = inkSub, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(refreshLabel, fontSize = 11.5.sp, color = inkSub)
                            }
                        }

                        // Platform Filter Chips (shown cleanly after project progress)
                        val platformChips = projectPlatformFilters(
                            state.platformDescriptors, state.sessions, stringResource(R.string.home_filter_all_platforms)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            items(platformChips, key = { it.first }) { (key, lbl) ->
                                val selected = state.platformFilter == key
                                Box(
                                    modifier = Modifier
                                        .semantics { contentDescription = "filter_platform_$key" }
                                        .let { mod ->
                                            with(surfaceProvider) {
                                                if (selected) {
                                                    mod.tintedBadgeSurface(
                                                        tokens = skinTokens,
                                                        tone = accent,
                                                        selected = true,
                                                        shape = skinTokens.shapes.chip,
                                                    )
                                                } else {
                                                    mod.controlPillSurface(
                                                        tokens = skinTokens,
                                                        shape = skinTokens.shapes.chip,
                                                        active = false,
                                                        tint = accent,
                                                    )
                                                }
                                            }
                                        }
                                        .clickable { onPlatformFilterChange(key) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = if (key == "all") stringResource(R.string.common_all) else lbl,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) accent else inkMain
                                    )
                                }
                            }
                        }

                        if (recentPeers.isEmpty()) {
                            Box(
                                modifier = with(surfaceProvider) {
                                    Modifier
                                        .fillMaxWidth()
                                        .cardSurface(tokens = skinTokens)
                                }
                            ) {
                                Text(stringResource(R.string.bubble_empty_filtered_sessions), fontSize = 12.5.sp, color = inkSub, modifier = Modifier.padding(16.dp))
                            }
                        } else {
                            recentPeers.forEach { s ->
                                CrystalSessionMiniRow(
                                    s = s,
                                    hasLocalDraft = s.id in state.draftSessionIds,
                                    nightMode = night,
                                    palette = palette
                                ) { onOpenSession(s) }
                            }
                        }

                        // Separate Platform Schedules section when present (distinct from APM project tasks!)
                        if (state.platformSchedules.isNotEmpty()) {
                            val scheduleSummary = ScheduleCountSummary.fromPlatformSchedules(state.platformSchedules)
                            Spacer(Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.bubble_platform_schedules_title),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(skinTokens.shapes.badge)
                                        .background(
                                            if (scheduleSummary.hasActive) {
                                                accent.copy(alpha = if (night) 0.18f else 0.12f)
                                            } else {
                                                inkSub.copy(alpha = if (night) 0.16f else 0.10f)
                                            }
                                        )
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    Text(
                                        text = scheduleSummary.localizedText(scheduleSummary.headerBadgeLabelRes()),
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (scheduleSummary.hasActive) accent else inkSub,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            state.platformSchedules.forEach { sched ->
                                val isActive = ScheduleCountSummary.isActiveState(sched.status)
                                Box(
                                    modifier = with(surfaceProvider) {
                                        Modifier
                                            .fillMaxWidth()
                                            .cardSurface(tokens = skinTokens)
                                    }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                    ) {
                                        PocketRoleTile(roleKey = sched.platform, size = 26.dp, nightMode = night)
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(sched.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            val nextStr = WorkbenchModels.formatUnixSecondsLocal(sched.nextRunAtSec)
                                            val nextSuffix = if (nextStr.isNotEmpty()) stringResource(R.string.bubble_schedule_next_run, nextStr) else ""
                                            Text(
                                                text = sched.scheduleExpr + nextSuffix,
                                                fontSize = 11.sp,
                                                color = inkSub
                                            )
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (!isActive) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(skinTokens.shapes.badge)
                                                        .background(inkSub.copy(alpha = if (night) 0.14f else 0.08f))
                                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                                ) {
                                                    Text(
                                                        text = stringResource(ScheduleCountSummary.stateLabelRes(sched.status)),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = inkSub,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                            Text(
                                                text = stringResource(
                                                    when (sched.kind) {
                                                        "wakeup" -> R.string.bubble_schedule_kind_wakeup
                                                        "approval" -> R.string.bubble_schedule_kind_approval
                                                        else -> R.string.bubble_schedule_kind_cron
                                                    }
                                                ),
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isActive) accent else inkSub
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(108.dp))
                }
            } else {
                // Full List View Mode (toggled via "All N" micro-pill)
                val toggleViewCd = stringResource(R.string.bubble_toggle_view_cd)
                Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${group?.name ?: stringResource(R.string.bubble_all_sessions)} ($count)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .semantics { contentDescription = toggleViewCd }
                                .let { mod ->
                                    with(surfaceProvider) {
                                        mod.controlPillSurface(
                                            tokens = skinTokens,
                                            shape = skinTokens.shapes.chip,
                                            active = true,
                                            tint = accent,
                                        )
                                    }
                                }
                                .clickable(onClick = onToggleList)
                                .padding(horizontal = 11.dp, vertical = 5.dp)
                        ) {
                            Text(stringResource(R.string.bubble_back_to_focus_cards), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = inkMain)
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 108.dp)
                    ) {
                        items(filteredSessions, key = { it.id }) { s ->
                            SessionFrostedRowCard(s, night, palette) { onOpenSession(s) }
                        }
                    }
                }
            }
            }
        },
        overlay = {
            surfaceProvider.TopScrollEdge(
                tokens = skinTokens,
                statusTopDp = statusTopDp,
                compact = true,
                applyStatusFadeMask = true,
            )
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { headerHeightPx = it.height }
                    .statusBarsPadding()
            ) {
                WorkbenchHomeHeader(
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
            }
            bottomNav?.invoke(Modifier.align(Alignment.BottomCenter))
        },
    )

    // Project Sheet (with v0.7.7 scannable + tap-to-expand APM milestone cards!)
    starBandGroup?.let { (opened, focusAgent) ->
        val group = state.projects.firstOrNull { it.id == opened.id } ?: opened
        PocketBottomSheetHost(
            onDismiss = { starBandGroup = null },
            spec = UiBottomSheetSpec(
                cornerRadius = skinTokens.shapes.sheetTopCorner,
                contentColor = skinTokens.colors.inkPrimary,
                animateEntrance = !LocalReduceMotion.current,
                windowBlur = surfaceProvider.supportsLiveBackdrop,
            ),
            tokens = skinTokens,
            provider = surfaceProvider,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 26.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    PocketRoleTile(roleKey = inferProjectRoleKey(group), size = 34.dp, nightMode = night)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        modifier = Modifier.weight(1f)
                    )
                    PocketSheetCloseButton(
                        onClick = { starBandGroup = null },
                        contentDescription = stringResource(R.string.common_close_panel),
                        tokens = skinTokens,
                        provider = surfaceProvider,
                    )
                }
                if (!group.subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(group.subtitle, style = MaterialTheme.typography.bodySmall, color = inkSub)
                }
                Spacer(Modifier.height(14.dp))

                val milestones = group.entries.filter { it.optString("kind") == "apm_milestone" || it.optString("agent") == "apm" }
                var expandedMilestoneId by remember(group.id) { mutableStateOf<String?>(null) }
                if (milestones.isNotEmpty()) {
                    val apmFallback = stringResource(R.string.bubble_apm_node_fallback)
                    val noSummaryLabel = stringResource(R.string.bubble_no_extra_summary)
                    val apmAccent = skinTokens.colors.platformAccent("apm")
                    Text(stringResource(R.string.bubble_apm_milestones), style = MaterialTheme.typography.labelLarge, color = apmAccent)
                    Spacer(Modifier.height(6.dp))
                    milestones.forEachIndexed { idx, m ->
                        val mId = PocketStore.fact(m, "id").ifBlank { "apm-$idx" }
                        val title = PocketModels.cleanSnippet(PocketStore.fact(m, "title").ifBlank { apmFallback }, 46)
                        val summary = PocketModels.cleanMessageText(PocketStore.fact(m, "summary"))
                        val timeStr = PocketModels.shortTime(PocketStore.fact(m, "time"))
                        val stMeta = SessionCapabilities.resolveApmStatus(
                            PocketStore.fact(m, "status"),
                            PocketStore.fact(m, "apmStage")
                        )
                        val accentColor = when (stMeta.tone) {
                            SessionCapabilities.ApmTone.ACTIVE -> skinTokens.colors.live
                            SessionCapabilities.ApmTone.DELIVERED -> apmAccent
                            SessionCapabilities.ApmTone.WAITING -> skinTokens.colors.warn
                            SessionCapabilities.ApmTone.BLOCKED -> skinTokens.colors.danger
                            SessionCapabilities.ApmTone.NEUTRAL -> inkSub
                        }
                        val isExpanded = expandedMilestoneId == mId
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .let { mod ->
                                    with(surfaceProvider) {
                                        mod.tintedBadgeSurface(
                                            tokens = skinTokens,
                                            tone = accentColor,
                                            selected = stMeta.tone == SessionCapabilities.ApmTone.ACTIVE,
                                            shape = skinTokens.shapes.input,
                                        )
                                    }
                                }
                                .semantics { contentDescription = "apm_card:${stMeta.label}:$title" }
                                .clickable { expandedMilestoneId = if (isExpanded) null else mId }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = inkMain,
                                        fontWeight = if (stMeta.tone == SessionCapabilities.ApmTone.ACTIVE) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = if (isExpanded) 3 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        modifier = with(surfaceProvider) {
                                            Modifier.tintedBadgeSurface(
                                                tokens = skinTokens,
                                                tone = accentColor,
                                                selected = true,
                                                shape = skinTokens.shapes.badge,
                                            )
                                        }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        ) {
                                            if (stMeta.tone == SessionCapabilities.ApmTone.ACTIVE) {
                                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(accentColor))
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Text(stMeta.label, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = accentColor)
                                        }
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isExpanded) "▴" else "▾", fontSize = 11.sp, color = inkSub)
                                }
                                if (isExpanded) {
                                    Spacer(Modifier.height(7.dp))
                                    HorizontalDivider(color = accentColor.copy(alpha = 0.22f))
                                    Spacer(Modifier.height(7.dp))
                                    Text(
                                        text = summary.ifBlank { noSummaryLabel },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = inkSub,
                                        lineHeight = 18.sp
                                    )
                                    if (timeStr.isNotEmpty()) {
                                        Spacer(Modifier.height(5.dp))
                                        Text(stringResource(R.string.bubble_updated_at, timeStr), fontSize = 11.sp, color = inkSub.copy(alpha = 0.85f))
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                val projChanges = state.sharedChanges.filter { it.projectId.isNotBlank() && it.projectId == group.id }
                if (projChanges.isNotEmpty()) {
                    Text(stringResource(R.string.bubble_shared_changes), style = MaterialTheme.typography.labelLarge, color = accent)
                    Spacer(Modifier.height(6.dp))
                    projChanges.forEach { ch ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .let { mod ->
                                    with(surfaceProvider) {
                                        mod.tintedBadgeSurface(
                                            tokens = skinTokens,
                                            tone = accent,
                                            selected = false,
                                            shape = skinTokens.shapes.input,
                                        )
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(ch.resourceKey, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = inkMain, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("r${ch.revision} · ${ch.state}", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = accent)
                                }
                                if (ch.facts.isNotBlank()) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(ch.facts, fontSize = 11.5.sp, color = inkSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                if (focusAgent != "apm") {
                    val list = sessionsForProject(group, focusAgent)
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.heightIn(max = 360.dp)
                    ) {
                        items(list, key = { it.id }) { s ->
                            SessionFrostedRowCard(s, night, palette) {
                                starBandGroup = null
                                onOpenSession(s)
                            }
                        }
                    }
                }
            }
        }
    }

    // Long-press quick satellite picker sheet
    quickSatSheet?.let { orb ->
        PocketBottomSheetHost(
            onDismiss = { quickSatSheet = null },
            spec = UiBottomSheetSpec(
                cornerRadius = skinTokens.shapes.sheetTopCorner,
                contentColor = skinTokens.colors.inkPrimary,
                animateEntrance = !LocalReduceMotion.current,
                windowBlur = surfaceProvider.supportsLiveBackdrop,
            ),
            tokens = skinTokens,
            provider = surfaceProvider,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 26.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.bubble_quick_jump_title, orb.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = inkMain, modifier = Modifier.weight(1f))
                    PocketSheetCloseButton(
                        onClick = { quickSatSheet = null },
                        contentDescription = stringResource(R.string.common_close_panel),
                        tokens = skinTokens,
                        provider = surfaceProvider,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    orb.satellites.forEach { sat ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .let { mod ->
                                    with(surfaceProvider) {
                                        mod.cardSurface(tokens = skinTokens)
                                    }
                                }
                                .clickable {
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
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp)
                            ) {
                                PocketRoleTile(roleKey = sat.key, size = 30.dp, nightMode = night)
                                Spacer(Modifier.height(6.dp))
                                Text(sat.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = inkMain)
                                Text(stringResource(R.string.bubble_item_count, sat.count), fontSize = 11.sp, color = inkSub)
                            }
                        }
                    }
                }
            }
        }
    }

    platformPicker?.let { (title, list) ->
        PocketBottomSheetHost(
            onDismiss = { platformPicker = null },
            spec = UiBottomSheetSpec(
                cornerRadius = skinTokens.shapes.sheetTopCorner,
                contentColor = skinTokens.colors.inkPrimary,
                animateEntrance = !LocalReduceMotion.current,
                windowBlur = surfaceProvider.supportsLiveBackdrop,
            ),
            tokens = skinTokens,
            provider = surfaceProvider,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 26.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = inkMain, modifier = Modifier.weight(1f))
                    PocketSheetCloseButton(
                        onClick = { platformPicker = null },
                        contentDescription = stringResource(R.string.common_close_panel),
                        tokens = skinTokens,
                        provider = surfaceProvider,
                    )
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 360.dp)
                ) {
                    items(list, key = { it.id }) { s ->
                        SessionFrostedRowCard(s, night, palette) {
                            platformPicker = null
                            onOpenSession(s)
                        }
                    }
                }
            }
        }
    }
}


internal fun inferProjectRoleKey(g: TimelineModel.ProjectGroup): String {
    val hay = "${g.id} ${g.name}".lowercase()
    return when {
        "cyber" in hay || "lumi" in hay || "露米" in hay -> "lumi"
        "fridge" in hay || "冰箱" in hay -> "fridge"
        "agent-pocket" in hay -> "antigravity"
        else -> {
            val firstAgent = g.entries.firstOrNull { it.optString("kind") != "apm_milestone" }?.optString("agent", "") ?: ""
            firstAgent.ifBlank { "project" }
        }
    }
}

private val DefaultBubbleSkinTokens: UiSkinTokens by lazy {
    BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = false, palette = "mint")
}

private fun bubbleAgentLabel(agent: String): String = when (agent.trim().lowercase()) {
    "antigravity" -> "Antigravity"
    "aistudio" -> "AI Studio"
    "lumi" -> "露米"
    "apm" -> "APM"
    "codex" -> "Codex"
    else -> agent.trim().ifEmpty { "Agent" }
}

private fun bubbleProjectAccent(key: String, tokens: UiSkinTokens): Color {
    val k = key.lowercase()
    val cycle = listOf(
        tokens.colors.live,
        tokens.colors.platformAccent("antigravity"),
        tokens.colors.platformAccent("lumi"),
        tokens.colors.platformAccent("aistudio"),
        tokens.colors.platformAccent("apm"),
        tokens.colors.accent,
    )
    return when {
        "agent-pocket" in k -> tokens.colors.platformAccent("antigravity")
        "cyberlife" in k || "lumi" in k -> tokens.colors.platformAccent("lumi")
        "fridge" in k -> tokens.colors.live
        "agy" in k || "antigravity" in k -> tokens.colors.platformAccent("antigravity")
        "codex" in k -> tokens.colors.platformAccent("codex")
        else -> cycle[kotlin.math.abs(k.hashCode()) % cycle.size]
    }
}

internal fun buildProjectOrbs(
    groups: List<TimelineModel.ProjectGroup>,
    sessions: List<PocketModels.SessionItem>,
    tokens: UiSkinTokens = DefaultBubbleSkinTokens,
): List<BubbleOrbItem> =
    groups.map { g ->
        val platCounts = LinkedHashMap<String, Int>()
        var apmCount = 0
        var topMilestoneTitle = ""
        var topMilestoneStatus: SessionCapabilities.ApmStatusMeta? = null
        var bestSessionSummary = ""
        var bestTime = g.updatedAt ?: ""

        for (entry in g.entries) {
            val ag = entry.optString("agent", "codex")
            if (entry.optString("kind") == "apm_milestone" || ag == "apm") {
                apmCount++
                val st = SessionCapabilities.resolveApmStatus(
                    PocketStore.fact(entry, "status"),
                    PocketStore.fact(entry, "apmStage")
                )
                val title = PocketModels.cleanSnippet(PocketStore.fact(entry, "title"), 38)
                if (topMilestoneTitle.isEmpty() || st.tone == SessionCapabilities.ApmTone.ACTIVE) {
                    topMilestoneTitle = title
                    topMilestoneStatus = st
                }
                if (bestSessionSummary.isEmpty()) {
                    bestSessionSummary = PocketModels.cleanPreviewSnippet(PocketStore.fact(entry, "summary"), 110)
                }
            } else {
                platCounts[ag] = (platCounts[ag] ?: 0) + 1
                val s = PocketModels.cleanPreviewSnippet(PocketStore.fact(entry, "summary"), 110)
                if (bestSessionSummary.isEmpty() && s.isNotEmpty()) bestSessionSummary = s
                val t = PocketStore.fact(entry, "time")
                if (bestTime.isEmpty() && t.isNotEmpty()) bestTime = t
            }
        }
        if (bestSessionSummary.isEmpty()) {
            val matched = sessions.firstOrNull { it.projectId == g.id }
            bestSessionSummary = matched?.preview?.ifBlank { matched.displayTitle } ?: g.subtitle.orEmpty()
            if (bestTime.isEmpty()) bestTime = matched?.updatedAt.orEmpty()
        }
        g.byPlatform?.let { counts ->
            platCounts.clear()
            for (key in counts.keys()) {
                val count = counts.optJSONObject(key)?.optInt("sessionCount") ?: 0
                if (count > 0) platCounts[key] = count
            }
            apmCount = g.milestoneCount
        }
        val sats = mutableListOf<BubbleSatItem>()
        platCounts.forEach { (k, cnt) ->
            sats.add(BubbleSatItem(k, bubbleAgentLabel(k), tokens.colors.platformAccent(k), cnt))
        }
        if (apmCount > 0) sats.add(BubbleSatItem("apm", "APM", tokens.colors.platformAccent("apm"), apmCount))
        BubbleOrbItem(
            id = "proj:${g.id}",
            roleKey = inferProjectRoleKey(g),
            title = g.name,
            subtitle = g.subtitle ?: "",
            latestSummary = bestSessionSummary,
            latestTime = PocketModels.shortTime(bestTime),
            topMilestoneTitle = topMilestoneTitle,
            topMilestoneStatus = topMilestoneStatus,
            color = bubbleProjectAccent(g.id, tokens),
            count = g.sessionCount,
            activeCount = g.activeCount,
            satellites = sats,
            projectGroup = g
        )
    }

internal fun buildPlatformOrbs(
    sessions: List<PocketModels.SessionItem>,
    groups: List<TimelineModel.ProjectGroup>,
    context: Context? = null,
    tokens: UiSkinTokens = DefaultBubbleSkinTokens,
    descriptors: Map<String, PlatformDescriptor> = emptyMap(),
): List<BubbleOrbItem> {
    val agents = (descriptors.keys + sessions.map { it.agent }).filter(String::isNotBlank).distinct()
    return agents.map { ag ->
        val matching = sessions.filter { it.agent == ag }
        val active = matching.count { it.status == "running" || it.status == "waiting" }
        val newest = matching.firstOrNull()
        val projCounts = matching.groupingBy { it.projectId }.eachCount()
        val sats = groups.mapNotNull { g ->
            val cnt = projCounts[g.id] ?: 0
            if (cnt > 0) BubbleSatItem(g.id, PocketModels.truncate(g.name, 6), bubbleProjectAccent(g.id, tokens), cnt) else null
        }
        val agentTitle = descriptors[ag]?.label ?: bubbleAgentLabel(ag)
        val tapToChat = context?.getString(R.string.bubble_platform_tap_to_chat, agentTitle)
            ?: "Tap to open a chat with $agentTitle."
        val quietGreeting = context?.getString(R.string.bubble_platform_quiet_greeting)
            ?: "All quiet right now — say hi anytime."
        BubbleOrbItem(
            id = "plat:$ag",
            roleKey = ag,
            title = agentTitle,
            subtitle = newest?.displayTitle.orEmpty(),
            latestSummary = newest?.preview?.ifBlank { tapToChat } ?: quietGreeting,
            latestTime = PocketModels.shortTime(newest?.updatedAt ?: ""),
            topMilestoneTitle = "",
            topMilestoneStatus = null,
            color = tokens.colors.platformAccent(ag),
            count = matching.size,
            activeCount = active,
            satellites = sats,
            platformKey = ag
        )
    }
}
