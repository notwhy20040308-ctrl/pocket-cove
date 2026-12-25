package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun BoxScope.UnifiedHomeTopChromeOverlay(
    route: String,
    state: DirectoryProjection,
    offline: Boolean,
    sessionCount: Int,
    runningCount: Int,
    platformSessionCount: Int,
    grouping: RecentGrouping,
    archivedSelected: Boolean = false,
    onHeaderHeightChanged: (Int) -> Unit,
    onBackToHome: () -> Unit,
    onSelectGrouping: (RecentGrouping) -> Unit,
    onSelectArchived: (() -> Unit)? = null,
    onToggleArchived: (() -> Unit)? = null,
    onOpenTelemetry: () -> Unit,
    onOpenCreateSession: (String) -> Unit,
    onToggleNight: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUsageHeatmap: (String) -> Unit,
    onRefresh: () -> Unit,
    search: HomeDirectorySearch,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val containerSurface = if (tokens.capabilities.floatingChrome) {
        Modifier
    } else {
        with(provider) {
            Modifier.chromeBarSurface(tokens = tokens, topBar = true, focused = false, edgeLevel = { 0 })
        }
    }
    Column(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .onSizeChanged { onHeaderHeightChanged(it.height) }
            .then(containerSurface)
            .statusBarsPadding(),
    ) {
        if (route == "home") {
            UnifiedHomeHeader(
                fixtureScenario = state.fixtureScenario,
                offline = offline,
                rttMs = state.rttMs,
                hasAvailableUpdate = state.appUpdate.availableRelease != null,
                onOpenTelemetry = onOpenTelemetry,
                onOpenCreateSession = { onOpenCreateSession("codex") },
                onToggleNight = onToggleNight,
                onOpenSettings = onOpenSettings,
                onToggleSearch = search.toggle,
                searchActive = search.expanded,
                offlineDemoMode = state.offlineDemoMode,
                tokens = tokens,
                provider = provider,
            )
        } else {
            UnifiedSubrouteHeader(
                route = route,
                sessionCount = sessionCount,
                runningCount = runningCount,
                platformSessionCount = platformSessionCount,
                archivedSelected = archivedSelected,
                onBack = onBackToHome,
                onOpenUsageHeatmap = onOpenUsageHeatmap,
                onOpenCreateSession = onOpenCreateSession,
                onRefresh = onRefresh,
                onToggleSearch = search.toggle,
                searchActive = search.expanded,
                onToggleArchived = onToggleArchived,
                tokens = tokens,
                provider = provider,
            )
        }

        if (search.expanded) {
            Box(modifier = Modifier.fillMaxWidth()) {
                UnifiedHomeSearchBar(
                    query = search.query,
                    loading = search.loading,
                    onQueryChange = search.changeQuery,
                    onClose = search.close,
                    focusOnOpen = search.focusOnOpen,
                    onFocusRequested = search.onFocusRequested,
                    tokens = tokens,
                    provider = provider,
                )
            }
        }

        if (route == "recent" && !search.showingResults) {
            UnifiedRecentGroupingBar(
                grouping = grouping,
                archivedSelected = archivedSelected,
                onSelect = onSelectGrouping,
                onSelectArchived = onSelectArchived,
                tokens = tokens,
                provider = provider,
            )
        }

        if (tokens.capabilities.showEditorialDoubleRules) {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                provider.ChromeDivider(tokens = tokens)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UnifiedHomeHeader(
    fixtureScenario: WorkbenchModels.FixtureScenario,
    offline: Boolean,
    rttMs: Long,
    hasAvailableUpdate: Boolean,
    onOpenTelemetry: () -> Unit,
    onOpenCreateSession: () -> Unit,
    onToggleNight: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleSearch: () -> Unit = {},
    searchActive: Boolean = false,
    offlineDemoMode: Boolean = false,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val isFloating = tokens.capabilities.floatingChrome
    val isDemo = offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE
    val isDegraded = offline || rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS
    val dotCol = when {
        isDemo -> tokens.colors.accent
        offline -> tokens.colors.danger
        rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS -> tokens.colors.warn
        else -> tokens.colors.live
    }
    val tinyStatus = HomeHeaderMetrics.localizedTinyStatus(
        fixtureScenario = fixtureScenario,
        offline = offline,
        rttMs = rttMs,
        offlineDemoMode = offlineDemoMode,
    )
    val linkStatusDesc = stringResource(R.string.home_cd_link_status)
    val hostHub = LocalHostHubController.current
    val haptic = LocalHapticFeedback.current
    val activeHost = hostHub.index.activeEntry()
    val showHostSlot = hostHub.wired && hostHub.index.hosts.size > 1
    val slotBadgeText = activeHost.displayShortBadge()
    val otherAttention = if (hostHub.wired) hostHub.index.otherHostsAttentionCount() else 0
    val otherPending = if (hostHub.wired) hostHub.index.otherHostsPendingCount() else 0
    val onMastheadClick: () -> Unit = {
        if (hostHub.wired) hostHub.onOpenDeviceHub() else onOpenTelemetry()
    }
    val onMastheadLongClick: (() -> Unit)? = if (hostHub.wired && hostHub.index.hosts.size >= 2) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            hostHub.onQuickSwitchHost()
        }
    } else {
        null
    }

    val startPad = 16.dp
    val endPad = 14.dp
    val topPad = if (isFloating) HomeHeaderMetrics.HEADER_TOP_PADDING_DP.dp else 10.dp
    val bottomPad = if (isFloating) HomeHeaderMetrics.HEADER_BOTTOM_PADDING_DP.dp else 9.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad, end = endPad, top = topPad, bottom = bottomPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MastheadIdentityWithHost(tokens.night, tokens.palette, Modifier.weight(1f)) {
            if (isFloating) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(HomeHeaderMetrics.mastheadHeight)
                        .clip(tokens.shapes.chip)
                        .semantics { contentDescription = linkStatusDesc }
                        .combinedClickable(onClick = onMastheadClick, onLongClick = onMastheadLongClick)
                        .padding(horizontal = 4.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(14.dp)) {
                        Box(
                            Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(dotCol.copy(alpha = if (tokens.night) 0.24f else 0.16f)),
                        )
                        Box(
                            Modifier
                                .size(7.5.dp)
                                .clip(CircleShape)
                                .background(dotCol),
                        )
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        fontSize = 17.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (showHostSlot) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .background(tokens.colors.accent.copy(alpha = if (tokens.night) 0.24f else 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = slotBadgeText,
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum",
                                    color = tokens.colors.accent,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    if (otherAttention > 0) {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (otherPending > 0) tokens.colors.warn else tokens.colors.accent),
                        )
                    }
                    if (tinyStatus.isNotEmpty() && (isDegraded || isDemo)) {
                        val statusInk = when {
                            offline -> tokens.colors.danger
                            isDegraded -> tokens.colors.warn
                            else -> tokens.colors.accent
                        }
                        Spacer(Modifier.width(5.dp))
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .background(statusInk.copy(alpha = if (tokens.night) 0.20f else 0.12f))
                                .padding(horizontal = 5.5.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tinyStatus,
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                    color = statusInk,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            } else {
                val locale = Locale.getDefault()
                val dateStamp = remember(locale) {
                    SimpleDateFormat("MM·dd EEE", locale).format(Date()).uppercase(locale)
                }
                val statusWord = tinyStatus.ifEmpty { stringResource(R.string.status_online) }
                Column(
                    modifier = Modifier
                        .semantics { contentDescription = linkStatusDesc }
                        .combinedClickable(onClick = onMastheadClick, onLongClick = onMastheadLongClick),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(dotCol))
                        Text(
                            text = "$dateStamp · $statusWord",
                            fontSize = 10.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                            color = if (offline) tokens.colors.danger else tokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (showHostSlot) {
                            Box(
                                modifier = Modifier
                                    .clip(tokens.shapes.badge)
                                    .background(tokens.colors.accent.copy(alpha = if (tokens.night) 0.24f else 0.14f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = slotBadgeText,
                                    fontSize = 9.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.colors.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        if (otherAttention > 0) {
                            Box(
                                modifier = Modifier
                                    .size(5.5.dp)
                                    .clip(CircleShape)
                                    .background(if (otherPending > 0) tokens.colors.warn else tokens.colors.accent),
                            )
                        }
                    }
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        fontSize = 21.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.width(8.dp))
        val capsuleSurfaceMod = with(provider) {
            if (isFloating) {
                Modifier.floatingOverlaySurface(
                    tokens = tokens,
                    tint = Color.Unspecified,
                    shape = tokens.shapes.chip,
                )
            } else {
                Modifier.controlPillSurface(
                    tokens = tokens,
                    shape = tokens.shapes.chip,
                    active = false,
                    tint = Color.Unspecified,
                )
            }
        }
        Row(
            modifier = capsuleSurfaceMod
                .height(38.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UnifiedHeaderCapsuleIconButton(
                desc = stringResource(R.string.home_cd_search_sessions),
                active = searchActive,
                onClick = onToggleSearch,
                tokens = tokens,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = if (searchActive) tokens.colors.accent else tokens.colors.inkPrimary,
                    modifier = Modifier.size(16.5.dp),
                )
            }
            UnifiedHeaderCapsuleIconButton(
                desc = stringResource(R.string.home_cd_new_session),
                onClick = onOpenCreateSession,
                tokens = tokens,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = if (isFloating) tokens.colors.inkPrimary else tokens.colors.sealAccent,
                    modifier = Modifier.size(18.dp),
                )
            }
            UnifiedHeaderCapsuleIconButton(
                desc = stringResource(R.string.home_cd_toggle_theme),
                onClick = onToggleNight,
                tokens = tokens,
            ) {
                DayNightLineIcon(nightMode = tokens.night, tint = tokens.colors.inkPrimary, size = 16.dp)
            }
            Box {
                UnifiedHeaderCapsuleIconButton(
                    desc = stringResource(R.string.common_settings),
                    onClick = onOpenSettings,
                    tokens = tokens,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = tokens.colors.inkPrimary.copy(alpha = 0.86f),
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (hasAvailableUpdate) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-4).dp, y = 4.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isFloating) tokens.colors.live else tokens.colors.sealAccent)
                            .border(1.1.dp, tokens.colors.cardBg, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
internal fun UnifiedSubrouteHeader(
    route: String,
    sessionCount: Int,
    runningCount: Int,
    platformSessionCount: Int = sessionCount,
    archivedSelected: Boolean = false,
    onBack: () -> Unit,
    onOpenUsageHeatmap: (String) -> Unit,
    onOpenCreateSession: (String) -> Unit,
    onRefresh: () -> Unit,
    onToggleSearch: () -> Unit = {},
    searchActive: Boolean = false,
    onToggleArchived: (() -> Unit)? = null,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val activePlatform = route.takeIf { it.startsWith("platform:") }?.removePrefix("platform:")
    val activeTint = activePlatform?.let {
        RecapPalette.agentColor(it, tokens)
    } ?: tokens.colors.accent
    var moreExpanded by remember(route) { mutableStateOf(false) }

    val title = when {
        route == "recent" && archivedSelected -> stringResource(R.string.home_archived_title)
        route == "recent" -> stringResource(R.string.home_unified_subroute_recent_title)
        route == "unassigned" -> stringResource(R.string.home_unassigned_name)
        route == "running" -> stringResource(R.string.home_unified_subroute_running_title)
        else -> localizedPlatformName(activePlatform.orEmpty())
    }
    val subtitle = when {
        route == "recent" && archivedSelected -> stringResource(R.string.home_archived_subtitle)
        route == "recent" -> stringResource(R.string.home_unified_subroute_recent_sub, sessionCount)
        route == "unassigned" -> stringResource(R.string.home_unified_subroute_unassigned_sub)
        route == "running" -> stringResource(R.string.home_unified_subroute_running_sub, runningCount)
        else -> stringResource(R.string.home_unified_subroute_platform_sub, platformSessionCount)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                end = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                top = HomeHeaderMetrics.HEADER_TOP_PADDING_DP.dp,
                bottom = HomeHeaderMetrics.HEADER_BOTTOM_PADDING_DP.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        UnifiedHeaderActionButton(
            desc = stringResource(R.string.common_back),
            onClick = onBack,
            tokens = tokens,
            provider = provider,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = null,
                tint = tokens.colors.inkPrimary,
                modifier = Modifier.size(17.dp),
            )
        }

        if (tokens.capabilities.floatingChrome) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                val titlePlateMod = with(provider) {
                    Modifier
                        .height(HomeHeaderMetrics.mastheadHeight)
                        .chromeBarSurface(tokens = tokens, topBar = true, focused = false, edgeLevel = { 0 })
                }
                Box(modifier = titlePlateMod, contentAlignment = Alignment.CenterStart) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 6.dp, end = 10.dp),
                    ) {
                        if (activePlatform != null) {
                            PocketRoleTile(activePlatform, 24.dp, tokens.night)
                            Text(
                                text = title,
                                fontSize = 14.5.sp,
                                fontFamily = tokens.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else if (route == "recent" && archivedSelected) {
                            Spacer(Modifier.width(2.dp))
                            ArchivedBoxGlyph(tint = activeTint, size = 16.dp)
                            Text(
                                text = title,
                                fontSize = 14.5.sp,
                                fontFamily = tokens.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else if (route == "recent") {
                            GlassPrismEmblem(
                                tint = activeTint,
                                night = tokens.night,
                                paper = !tokens.capabilities.floatingChrome,
                            )
                            Text(
                                text = "$sessionCount",
                                fontSize = 14.5.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.inkPrimary,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (runningCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(12.dp)
                                        .background(tokens.colors.inkSecondary.copy(alpha = 0.28f)),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(6.5.dp)
                                        .clip(CircleShape)
                                        .background(tokens.colors.runningAccent),
                                )
                                Text(
                                    text = "$runningCount",
                                    fontSize = 13.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.colors.runningAccent,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        } else {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = title,
                                fontSize = 14.5.sp,
                                fontFamily = tokens.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else {
            if (activePlatform != null) {
                PocketRoleTile(activePlatform, 24.dp, tokens.night)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.5.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontSize = 10.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = tokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if ((activePlatform == "codex" || activePlatform == "antigravity" || route == "recent") &&
            !(route == "recent" && archivedSelected)
        ) {
            UnifiedHeaderActionButton(
                desc = stringResource(R.string.home_cd_new_session),
                onClick = { onOpenCreateSession(activePlatform ?: "codex") },
                tokens = tokens,
                provider = provider,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = tokens.colors.sealAccent,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        if (route == "recent" && onToggleArchived != null) {
            UnifiedHeaderActionButton(
                desc = stringResource(R.string.home_group_archived),
                active = archivedSelected,
                onClick = onToggleArchived,
                tokens = tokens,
                provider = provider,
            ) {
                ArchivedBoxGlyph(
                    tint = if (archivedSelected) tokens.colors.accent else tokens.colors.inkPrimary,
                    size = 16.dp,
                )
            }
        }

        if (!(route == "recent" && archivedSelected)) {
            UnifiedHeaderActionButton(
                desc = stringResource(R.string.home_cd_search_sessions),
                active = searchActive,
                onClick = onToggleSearch,
                tokens = tokens,
                provider = provider,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = if (searchActive) tokens.colors.accent else tokens.colors.inkPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        if (activePlatform != null) {
            Box {
                UnifiedHeaderActionButton(
                    desc = stringResource(R.string.common_more),
                    onClick = { moreExpanded = true },
                    tokens = tokens,
                    provider = provider,
                ) {
                    Canvas(Modifier.size(14.5.dp)) {
                        val r = 1.55.dp.toPx()
                        val cy = size.height * 0.5f
                        drawCircle(tokens.colors.inkPrimary, r, Offset(size.width * 0.20f, cy))
                        drawCircle(tokens.colors.inkPrimary, r, Offset(size.width * 0.50f, cy))
                        drawCircle(tokens.colors.inkPrimary, r, Offset(size.width * 0.80f, cy))
                    }
                }
                AdaptiveDropdownMenu(
                    expanded = moreExpanded,
                    onDismissRequest = { moreExpanded = false },
                    night = tokens.night,
                    palette = tokens.palette,
                    paper = !tokens.capabilities.floatingChrome,
                ) {
                    AdaptiveDropdownMenuItem(
                        label = stringResource(R.string.home_cd_usage_heatmap),
                        leadingIcon = { UsageHeatmapGridIcon(activeTint, 15.dp) },
                        onClick = {
                            moreExpanded = false
                            onOpenUsageHeatmap(activePlatform)
                        },
                    )
                    AdaptiveDropdownMenuItem(
                        label = stringResource(R.string.common_refresh),
                        leadingIcon = { tint ->
                            Icon(Icons.Rounded.Refresh, null, tint = tint, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            moreExpanded = false
                            onRefresh()
                        },
                    )
                }
            }
        } else {
            UnifiedHeaderActionButton(
                desc = stringResource(R.string.common_refresh),
                onClick = onRefresh,
                tokens = tokens,
                provider = provider,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun UnifiedRecentGroupingBar(
    grouping: RecentGrouping,
    onSelect: (RecentGrouping) -> Unit,
    modifier: Modifier = Modifier,
    archivedSelected: Boolean = false,
    onSelectArchived: (() -> Unit)? = null,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecentGrouping.entries.forEach { mode ->
            val active = !archivedSelected && grouping == mode
            val tint = if (active) tokens.colors.accent else tokens.colors.inkSecondary
            val label = stringResource(mode.labelRes)
            val chipMod = with(provider) {
                Modifier
                    .clip(tokens.shapes.chip)
                    .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = active)
                    .semantics {
                        contentDescription = label
                        selected = active
                    }
                    .clickable { onSelect(mode) }
            }
            Box(modifier = chipMod) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.5.dp),
                ) {
                    WorkbenchViewIcon(mode, tint, 14.5.dp)
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontFamily = if (active) tokens.typography.titleFont else tokens.typography.bodyFont,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = tint,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (onSelectArchived != null) {
            val tint = if (archivedSelected) tokens.colors.accent else tokens.colors.inkSecondary
            val label = stringResource(R.string.home_group_archived)
            val archivedChipMod = with(provider) {
                Modifier
                    .clip(tokens.shapes.chip)
                    .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = archivedSelected)
                    .semantics {
                        contentDescription = label
                        selected = archivedSelected
                    }
                    .clickable(onClick = onSelectArchived)
            }
            Box(modifier = archivedChipMod) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.5.dp),
                ) {
                    ArchivedBoxGlyph(tint = tint, size = 14.5.dp)
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontFamily = if (archivedSelected) tokens.typography.titleFont else tokens.typography.bodyFont,
                        fontWeight = if (archivedSelected) FontWeight.Bold else FontWeight.Medium,
                        color = tint,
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
private fun UnifiedHeaderCapsuleIconButton(
    desc: String,
    onClick: () -> Unit,
    active: Boolean = false,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    content: @Composable BoxScope.() -> Unit,
) {
    val activeBgMod = if (active) {
        Modifier.background(
            tokens.colors.accent.copy(alpha = if (tokens.night) 0.24f else 0.14f),
            CircleShape,
        )
    } else {
        Modifier
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .then(activeBgMod)
            .semantics {
                contentDescription = desc
                role = Role.Button
            }
            .clickable(onClick = onClick),
        content = content,
    )
}

@Composable
internal fun UnifiedHeaderActionButton(
    desc: String,
    onClick: () -> Unit,
    active: Boolean = false,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
    content: @Composable BoxScope.() -> Unit,
) {
    val btnMod = with(provider) {
        if (tokens.capabilities.floatingChrome) {
            Modifier
                .size(HomeHeaderMetrics.orbButtonSize)
                .floatingOverlaySurface(
                    tokens = tokens,
                    tint = tokens.colors.accent,
                    shape = tokens.shapes.control,
                )
                .then(
                    if (active) {
                        Modifier.background(
                            tokens.colors.accent.copy(alpha = if (tokens.night) 0.24f else 0.14f),
                            tokens.shapes.control,
                        )
                    } else {
                        Modifier
                    },
                )
                .semantics { contentDescription = desc }
                .clickable(onClick = onClick)
        } else {
            Modifier
                .size(HomeHeaderMetrics.orbButtonSize)
                .clip(tokens.shapes.control)
                .toolbarButtonSurface(tokens = tokens, active = active)
                .semantics { contentDescription = desc }
                .clickable(onClick = onClick)
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = btnMod,
        content = content,
    )
}
