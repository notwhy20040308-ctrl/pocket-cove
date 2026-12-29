package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun HubTopBar(
    host: HubHostSession,
    hub: BacklogModels.ProjectHubState,
    summary: BacklogModels.ProjectHubSummary,
    activeMissionMembers: Int,
    night: Boolean,
    palette: String,
    theme: UiSkinTokens,
    actions: HubSheetActions,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val currentPage = host.currentPage
    val headerControlHeight = if (skinTokens.capabilities.floatingChrome) 32.dp else 30.dp
    val navEasing = FastOutSlowInEasing

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        AnimatedContent(
            targetState = currentPage,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                val goingForward = host.navStack.lastDirection == HubNavDirection.Forward ||
                    (initialState == HubPage.Overview && targetState != HubPage.Overview)
                val goingBack = host.navStack.lastDirection == HubNavDirection.Backward ||
                    (initialState != HubPage.Overview && targetState == HubPage.Overview)
                when {
                    goingForward -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { -it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    goingBack -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { -it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    else -> fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                }.using(SizeTransform(clip = false))
            },
            label = "hub_top_bar_transition"
        ) { page ->
            if (page == HubPage.Overview) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    if (skinTokens.capabilities.showEditorialDoubleRules) {
                        Text(
                            text = "PROJECT FOLIO",
                            fontSize = 9.5.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                            color = skinTokens.colors.sealAccent
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(
                            text = stringResource(R.string.hub_title),
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.2).sp,
                            fontFamily = skinTokens.typography.titleFont,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            maxLines = 1
                        )
                        if (hub.loading) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.6.dp, color = accent)
                        }
                    }
                    Text(
                        text = hub.statusHint.ifBlank { stringResource(R.string.hub_status_overview_fallback) },
                        lineHeight = 14.sp,
                        fontSize = 11.sp,
                        color = if (hub.remoteAvailable && !hub.hasAnySectionError()) {
                            inkSub.copy(alpha = 0.85f)
                        } else {
                            skinTokens.colors.warn
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                val pageLabel = stringResource(page.labelRes)
                val subCount = when (page) {
                    HubPage.Issues -> summary.openIssues
                    HubPage.Ideas -> summary.activeIdeas
                    HubPage.Swarm -> activeMissionMembers
                    HubPage.Collab -> summary.collabActiveTopics
                    HubPage.Overview -> 0
                }
                val subTitle = when {
                    subCount <= 0 -> pageLabel
                    subCount > 99 -> "$pageLabel · 99+"
                    else -> "$pageLabel · $subCount"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    HubBackButton(
                        label = stringResource(R.string.hub_page_overview),
                        height = headerControlHeight, night = night, theme = theme, onClick = host.onHeaderBackClick
                    )
                    Text(
                        text = subTitle, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.Bold, color = inkMain, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                    )
                    if (hub.loading) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.6.dp, color = accent)
                    }
                }
            }
        }

        // Right-side primary capture CTA + Close (decluttered: no permanent refresh circle button)
        val ctaColor = skinTokens.colors.sealAccent
        val ctaShape = skinTokens.shapes.chip
        val isEditorialSurface = !skinTokens.capabilities.floatingChrome
        when (currentPage) {
            HubPage.Overview -> {
                val hasIssueDraft = hub.issueDraft.hasContent()
                val hasIdeaDraft = hub.ideaDraft.hasContent()
                val hasAnyDraft = hasIssueDraft || hasIdeaDraft
                val draftLabel = stringResource(R.string.hub_cta_draft)
                Box {
                    HubHeaderCtaPill(
                        label = if (hasAnyDraft) draftLabel else stringResource(R.string.hub_cta_record),
                        hasDraft = hasAnyDraft, height = headerControlHeight, paper = isEditorialSurface, night = night,
                        ctaColor = ctaColor, ctaShape = ctaShape, onClick = { host.modals.showCreateMenu = true }
                    )
                    AdaptiveDropdownMenu(
                        expanded = host.modals.showCreateMenu,
                        onDismissRequest = { host.modals.showCreateMenu = false },
                        night = night, palette = palette, minWidth = 172.dp, maxWidth = 224.dp
                    ) {
                        AdaptiveDropdownMenuItem(
                            label = stringResource(R.string.hub_menu_new_issue),
                            leadingIcon = { AdaptiveMenuIcons.IssueFlag(it) },
                            trailing = if (hasIssueDraft) {
                                { HubTagPill(draftLabel, skinTokens.colors.warn, night, tokens = theme) }
                            } else null,
                            onClick = { host.modals.showCreateMenu = false; host.modals.showCreateIssue = true }
                        )
                        AdaptiveDropdownMenuItem(
                            label = stringResource(R.string.hub_menu_new_idea),
                            leadingIcon = { AdaptiveMenuIcons.IdeaSpark(it) },
                            trailing = if (hasIdeaDraft) {
                                { HubTagPill(draftLabel, skinTokens.colors.warn, night, tokens = theme) }
                            } else null,
                            onClick = { host.modals.showCreateMenu = false; host.modals.showCreateIdea = true }
                        )
                    }
                }
                Spacer(Modifier.width(7.dp))
            }
            HubPage.Issues -> {
                val hasDraft = hub.issueDraft.hasContent()
                HubHeaderCtaPill(
                    label = stringResource(if (hasDraft) R.string.hub_cta_draft else R.string.hub_cta_new),
                    hasDraft = hasDraft, height = headerControlHeight, paper = isEditorialSurface, night = night,
                    ctaColor = ctaColor, ctaShape = ctaShape, onClick = { host.modals.showCreateIssue = true }
                )
                Spacer(Modifier.width(7.dp))
            }
            HubPage.Ideas -> {
                ProjectIdeaHubMenu(host.overviewProjectId, night, palette)
                val hasDraft = hub.ideaDraft.hasContent()
                HubHeaderCtaPill(
                    label = stringResource(if (hasDraft) R.string.hub_cta_draft else R.string.hub_cta_new),
                    hasDraft = hasDraft, height = headerControlHeight, paper = isEditorialSurface, night = night,
                    ctaColor = ctaColor, ctaShape = ctaShape, onClick = { host.modals.showCreateIdea = true }
                )
                Spacer(Modifier.width(7.dp))
            }
            HubPage.Swarm, HubPage.Collab -> Unit
        }

        PocketSheetCloseButton(
            onClick = actions.onDismiss,
            contentDescription = stringResource(R.string.common_close_panel),
            tokens = skinTokens,
            provider = surfaceProvider,
        )
        }

        HubProjectScopeBar(
            host = host,
            summary = summary,
            night = night,
            palette = palette,
            theme = skinTokens,
        )
    }

    if (skinTokens.capabilities.showEditorialDoubleRules) surfaceProvider.ChromeDivider(skinTokens)

    SectionSyncErrorBanner(
        selectedTab = currentPage.tabIndex, sectionErrors = hub.sectionErrors, loading = hub.loading,
        night = night, inkMain = inkMain, inkSub = inkSub, onRetry = actions.onRefresh
    )
}

@Composable
internal fun ColumnScope.HubPageContent(
    host: HubHostSession,
    pages: SaveableStateHolder,
    state: HubSheetState,
    effectiveMissions: List<BacklogModels.MissionItem>,
    summary: BacklogModels.ProjectHubSummary,
    store: PocketStore,
    theme: UiSkinTokens,
    actions: HubSheetActions,
    resolveOverview: @Composable () -> BacklogModels.HubOverview,
) {
    val hub = state.projectHub
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val glassEdge = theme.colors.divider
    val currentPage = host.currentPage
    val navEasing = FastOutSlowInEasing

    val showProjectBadge = host.selectedProject == null
    val issueCard: @Composable (BacklogModels.IssueItem, Boolean, HubGroupPosition) -> Unit = { issue, working, pos ->
        IssueCard(
            issue = issue,
            sessions = state.sessions,
            store = store,
            night = night,
            theme = theme,
            onPreview = { host.modals.previewAttachment = it },
            onJump = host.jumpToSession,
            onUpdateStatus = actions.onUpdateIssueStatus,
            onEdit = { host.modals.editingIssue = it },
            onDiscuss = host.requestIssueHandoff,
            workingRow = working,
            position = pos,
            showProjectBadge = showProjectBadge
        )
    }
    val ideaCard: @Composable (BacklogModels.IdeaItem, HubGroupPosition) -> Unit = { idea, pos ->
        IdeaCard(
            idea, store, idea.id in hub.pendingIdeaStatusUpdates, night, theme,
            { host.modals.previewAttachment = it }, actions.onUpdateIdeaStatus, { host.modals.editingIdea = it },
            host.requestIdeaHandoff, actions.onPromoteIdeaToIssue,
            promotedKey = hub.issues.firstOrNull { it.id == idea.promotedTo }?.displayKey() ?: idea.promotedTo,
            position = pos,
            expanded = (idea.hubKey in host.openedIdeas).takeIf { currentPage == HubPage.Ideas },
            onExpandedChange = { open ->
                if (currentPage == HubPage.Ideas) {
                    host.onOpenedIdeasChange(if (open) host.openedIdeas + idea.hubKey else host.openedIdeas - idea.hubKey)
                }
            }
        )
    }

    val pageDurationMs = 220
    AnimatedContent(
        targetState = currentPage,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        transitionSpec = {
            val isForward = host.navStack.lastDirection == HubNavDirection.Forward ||
                (initialState == HubPage.Overview && targetState != HubPage.Overview)
            val isBackward = host.navStack.lastDirection == HubNavDirection.Backward ||
                (initialState != HubPage.Overview && targetState == HubPage.Overview)
            when {
                isForward -> (
                    slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                        fadeIn(tween(pageDurationMs, easing = navEasing))
                    ).togetherWith(
                    slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                        fadeOut(tween(160, easing = navEasing))
                )
                isBackward -> (
                    slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                        fadeIn(tween(pageDurationMs, easing = navEasing))
                    ).togetherWith(
                    slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                        fadeOut(tween(160, easing = navEasing))
                )
                else -> fadeIn(tween(170, easing = navEasing)).togetherWith(fadeOut(tween(140, easing = navEasing)))
            }.using(SizeTransform(clip = true))
        },
        label = "hub_page_transition"
    ) { page ->
        pages.SaveableStateProvider(page.tabIndex) {
            when (page) {
                HubPage.Overview -> {
                    val boardHost = LocalProjectBoardHost.current
                    val boardState = boardHost?.controller?.uiState?.collectAsState()?.value
                    val projectBoards = remember(boardState?.boards, host.selectedProject, hub.coordinators) {
                        boardState?.boardsForProject(host.selectedProject, hub.coordinators).orEmpty()
                    }
                    var showHubBoardsSheet by remember { mutableStateOf(false) }
                    val hubBoardScope = rememberCoroutineScope()
                    HubOverviewSection(
                    overview = resolveOverview(),
                    summary = summary,
                    night = night,
                    theme = theme,
                    coordinatorStrip = {
                        HubCoordinatorStrip(
                            resolved = host.overviewCoordinator,
                            registry = hub.coordinators,
                            manageRoles = hub.coordinators.directoryFor(host.overviewProjectId) != null,
                            isCoordinatorRunning = host.overviewCoordinatorRunning,
                            night = night,
                            theme = theme,
                            onClick = {
                                val lead = host.overviewCoordinator
                                val directory = hub.coordinators.directoryFor(host.overviewProjectId)
                                if (directory != null) {
                                    host.modals.pendingHandoff = null
                                    host.modals.apmRoleDirectory = host.overviewProjectId to directory
                                } else if (hub.coordinators is ProjectCoordinators.Registered && lead != null) {
                                    host.jumpToSession(lead.sessionId)
                                } else {
                                    host.modals.pendingHandoff = null
                                    if (manageLocalRoles(hub.coordinators, pending = false)) {
                                        host.modals.localRoleProject = host.overviewProjectId
                                    } else {
                                        host.modals.coordinatorPickerProject = host.overviewProjectId
                                    }
                                }
                            }
                        )
                    },
                    boardStrip = if (projectBoards.isNotEmpty() && boardHost != null) {
                        {
                            HubProjectBoardStrip(
                                boards = projectBoards,
                                hasUnread = { b -> boardState?.hasUnread(b) == true },
                                richMediaClient = boardHost.richMediaClient,
                                onOpenBoard = { b -> boardHost.onOpenBoard(b) },
                                onOpenAllBoards = { showHubBoardsSheet = true },
                            )
                        }
                    } else {
                        null
                    },
                    issueCard = issueCard,
                    ideaCard = ideaCard,
                    openIssues = { filter ->
                        host.onIssueFilterChange(filter)
                        host.onPushPage(HubPage.Issues)
                    },
                    openIdeas = { filter ->
                        host.onIdeaFilterChange(filter)
                        host.onPushPage(HubPage.Ideas)
                    },
                    openSwarm = { host.onPushPage(HubPage.Swarm) },
                    openCollab = if (hub.collabAvailable || hub.collabTopics.isNotEmpty()) {
                        { host.onPushPage(HubPage.Collab) }
                    } else {
                        null
                    },
                    )
                    if (showHubBoardsSheet && boardHost != null && projectBoards.isNotEmpty()) {
                        ProjectBoardsSwitcherSheet(
                            boards = projectBoards,
                            hasUnread = { b -> boardState?.hasUnread(b) == true },
                            richMediaClient = boardHost.richMediaClient,
                            onOpenBoard = { b ->
                                showHubBoardsSheet = false
                                boardHost.onOpenBoard(b)
                            },
                            onUnbindBoard = { b ->
                                hubBoardScope.launch {
                                    boardHost.controller.unbindBoard(b.boardId)
                                }
                            },
                            onDismiss = { showHubBoardsSheet = false },
                        )
                    }
                }
                HubPage.Issues -> IssuesAndBatchesTab(
                    issues = hub.issues,
                    batches = hub.batches,
                    filter = host.issueFilter,
                    onFilterChange = host.onIssueFilterChange,
                    night = night,
                    theme = theme
                ) { issue, pos ->
                    issueCard(issue, false, pos)
                }
                HubPage.Ideas -> IdeasPoolTab(
                    ideas = hub.ideas,
                    filter = host.ideaFilter,
                    onFilterChange = host.onIdeaFilterChange,
                    night = night,
                    theme = theme,
                    palette = palette,
                    ideaCard = ideaCard
                )
                HubPage.Swarm -> SwarmMonitorTab(
                    allMissions = effectiveMissions,
                    missionSummary = remember(hub.missions, hub.missionSummary) { hub.effectiveMissionSummary() },
                    swarmAlerts = hub.swarmAlerts,
                    lastMissionReceipts = hub.lastMissionReceipts,
                    night = night,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    accent = accent,
                    glassEdge = glassEdge,
                    onJumpToSession = host.jumpToSession,
                    onRequestSettle = host.requestSettle,
                    onRequestHalt = host.requestHalt,
                    onInspectAllMembers = { host.modals.inspectingMissionId = it.missionId }
                )
                HubPage.Collab -> CollabTab(
                    topics = hub.collabTopics,
                    collabOffline = hub.collabOffline,
                    loading = hub.loading,
                    filter = host.collabFilter,
                    onFilterChange = host.onCollabFilterChange,
                    showProjectBadge = showProjectBadge,
                    night = night,
                    theme = theme,
                    onRefresh = actions.onRefresh,
                    onInspectTopic = { host.modals.inspectingCollabTopicId = it.id },
                    onJumpToAnchor = host.jumpToAnchor,
                )
            }
        }
    }
}

@Composable
private fun HubProjectScopeBar(
    host: HubHostSession,
    summary: BacklogModels.ProjectHubSummary,
    night: Boolean,
    palette: String,
    theme: UiSkinTokens,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    var expanded by remember { mutableStateOf(false) }
    val allLabel = stringResource(R.string.hub_project_all)
    val currentLabel = host.selectedProjectLabel ?: allLabel
    val isScoped = host.selectedProject != null
    val switchDesc = stringResource(R.string.hub_project_switch_cd, currentLabel)
    val accent = theme.colors.accent
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val pillHeight = 28.dp
    val pillMod = with(surfaceProvider) {
        Modifier
            .height(pillHeight)
            .controlPillSurface(
                tokens = theme,
                shape = theme.shapes.chip,
                active = isScoped,
                tint = accent,
            )
            .semantics { contentDescription = switchDesc }
            .clickable(role = Role.Button) { expanded = true }
            .padding(start = 9.dp, end = 6.dp)
    }
    val metaText = if (isScoped) {
        if (summary.openIssues > 0) stringResource(R.string.hub_project_active_count_fmt, summary.openIssues)
        else stringResource(R.string.hub_project_clear_count)
    } else {
        stringResource(R.string.hub_project_scope_count_fmt, host.projectOptions.size)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = pillMod,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isScoped) accent else inkSub.copy(alpha = 0.45f))
                )
                Text(
                    text = currentLabel,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontFamily = theme.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isScoped) accent else inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (isScoped) accent else inkSub,
                    modifier = Modifier.size(15.dp),
                )
            }

            AdaptiveDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                night = night,
                palette = palette,
                minWidth = 224.dp,
                maxWidth = 286.dp,
            ) {
                AdaptiveDropdownMenuItem(
                    label = allLabel,
                    emphasized = !isScoped,
                    leadingIcon = { tint ->
                        if (!isScoped) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                        } else {
                            Box(Modifier.size(16.dp))
                        }
                    },
                    trailing = {
                        HubProjectCountBadge(
                            count = host.totalOpenIssues,
                            highlighted = false,
                            theme = theme,
                        )
                    },
                    onClick = {
                        expanded = false
                        host.onSelectProject(null)
                    },
                )
                if (host.projectOptions.isNotEmpty()) {
                    AdaptiveDropdownMenuDivider()
                    host.projectOptions.forEach { option ->
                        val selected = host.selectedProject == option.key
                        AdaptiveDropdownMenuItem(
                            label = option.label,
                            emphasized = selected,
                            leadingIcon = { tint ->
                                if (selected) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                                } else {
                                    Box(Modifier.size(16.dp))
                                }
                            },
                            trailing = {
                                HubProjectCountBadge(
                                    count = option.activeIssues,
                                    highlighted = option.hasPendingAcceptance,
                                    theme = theme,
                                )
                            },
                            onClick = {
                                expanded = false
                                host.onSelectProject(option.key)
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(10.dp))
        Text(
            text = metaText,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontFamily = theme.typography.metaFont,
            fontWeight = FontWeight.Medium,
            color = if (isScoped && summary.openIssues > 0) accent.copy(alpha = 0.90f) else inkSub.copy(alpha = 0.78f),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun HubProjectCountBadge(
    count: Int,
    highlighted: Boolean,
    theme: UiSkinTokens,
) {
    val color = when {
        highlighted -> theme.colors.warn
        count > 0 -> theme.colors.accent
        else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
    }
    Text(
        text = if (count > 99) "99+" else count.toString(),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (count > 0) FontWeight.SemiBold else FontWeight.Normal,
        color = color,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
internal fun HubBackButton(
    label: String,
    height: Dp,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    theme: UiSkinTokens,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val backDesc = stringResource(R.string.hub_cd_back_to, label)
    val buttonMod = with(surfaceProvider) {
        Modifier
            .height(height)
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = false,
                tint = skinTokens.colors.accent,
            )
            .semantics { contentDescription = backDesc }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 10.dp)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = buttonMod
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint = theme.colors.inkPrimary,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = theme.colors.inkPrimary,
            maxLines = 1
        )
    }
}
