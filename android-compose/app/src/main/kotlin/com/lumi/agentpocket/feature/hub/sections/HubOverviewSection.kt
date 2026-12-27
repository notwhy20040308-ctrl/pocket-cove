package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun HubOverviewSection(
    overview: BacklogModels.HubOverview,
    summary: BacklogModels.ProjectHubSummary,
    night: Boolean,
    theme: UiSkinTokens,
    coordinatorStrip: (@Composable () -> Unit)? = null,
    boardStrip: (@Composable () -> Unit)? = null,
    issueCard: @Composable (BacklogModels.IssueItem, Boolean, HubGroupPosition) -> Unit,
    ideaCard: @Composable (BacklogModels.IdeaItem, HubGroupPosition) -> Unit,
    openIssues: (String) -> Unit,
    openIdeas: (String) -> Unit,
    openSwarm: () -> Unit,
    openCollab: (() -> Unit)? = null,
) {
    var workingOpen by rememberSaveable { mutableStateOf(true) }
    var waitingOpen by rememberSaveable { mutableStateOf(true) }
    var releasesOpen by rememberSaveable { mutableStateOf(true) }
    var showAllReleases by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val (workingIdeas, waitingIdeas) = remember(overview.activeIdeas) {
        overview.activeIdeas.partition { BacklogModels.ideaSimpleStage(it) == BacklogModels.IdeaStage.Advancing }
    }
    val skinTokens = theme
    val deliveredColor = if (skinTokens.capabilities.floatingChrome) {
        skinTokens.colors.live.copy(alpha = if (night) 0.90f else 0.84f)
    } else {
        skinTokens.colors.live
    }
    val mutedCountColor = theme.colors.inkSecondary.copy(alpha = 0.52f)
    val acceptanceInk = hubAcceptanceInk(night)
    val acceptingIssues = overview.acceptanceIssues.size
    val acceptingIdeas = overview.acceptanceIdeas.size
    val palette = LocalThemePalette.current
    val overviewTitle = stringResource(R.string.hub_page_overview)
    val showRail by remember(list) {
        derivedStateOf { list.showOverflowFastScroller(minItems = 3) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 2.dp, end = if (showRail) 12.dp else 0.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // L1.5: Ultra-restrained single-line coordinator strip (Overview root ONLY)
        if (coordinatorStrip != null) {
            item("coordinator_strip") {
                coordinatorStrip()
            }
        }

        if (boardStrip != null) {
            item("project_board_strip") {
                boardStrip()
            }
        }

        // L2: Compact 3-column domain drill-down cards (Issues / Ideas / Swarm)
        item("domain_entries") {
            val issueHighlight = acceptingIssues > 0 || summary.p0Issues > 0
            val issueDotColor = when {
                acceptingIssues > 0 -> acceptanceInk
                summary.p0Issues > 0 -> skinTokens.colors.danger
                overview.workingIssues.isNotEmpty() -> skinTokens.colors.live
                summary.openIssues > 0 -> skinTokens.colors.warn
                else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
            }
            val issueStatus = when {
                acceptingIssues > 0 -> stringResource(R.string.hub_overview_review_fmt, acceptingIssues)
                summary.p0Issues > 0 -> stringResource(R.string.hub_home_p0_count, summary.p0Issues)
                overview.workingIssues.isNotEmpty() -> stringResource(R.string.hub_overview_active_fmt, overview.workingIssues.size)
                summary.activeBatches > 0 -> stringResource(R.string.hub_overview_batches_fmt, summary.activeBatches)
                summary.openIssues > 0 -> stringResource(R.string.hub_overview_open_fmt, summary.openIssues)
                else -> stringResource(R.string.hub_overview_all_clear)
            }
            val issueValueColor = when {
                summary.p0Issues > 0 -> skinTokens.colors.danger
                summary.openIssues > 0 -> theme.colors.inkPrimary
                else -> mutedCountColor
            }
            val issueStatusColor = when {
                acceptingIssues > 0 -> acceptanceInk
                summary.p0Issues > 0 -> skinTokens.colors.danger
                overview.workingIssues.isNotEmpty() -> deliveredColor
                else -> theme.colors.inkSecondary
            }

            val ideaDotColor = when {
                acceptingIdeas > 0 -> acceptanceInk
                summary.activeIdeas > 0 -> theme.colors.accent
                else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
            }
            val ideaStatus = when {
                acceptingIdeas > 0 -> stringResource(R.string.hub_overview_review_fmt, acceptingIdeas)
                workingIdeas.isNotEmpty() -> stringResource(R.string.hub_overview_advancing_fmt, workingIdeas.size)
                summary.activeIdeas > 0 -> stringResource(R.string.hub_overview_active_fmt, summary.activeIdeas)
                else -> stringResource(R.string.hub_overview_jot_idea)
            }
            val ideaValueColor = if (summary.activeIdeas > 0) theme.colors.inkPrimary else mutedCountColor
            val ideaStatusColor = when {
                acceptingIdeas > 0 -> acceptanceInk
                workingIdeas.isNotEmpty() -> theme.colors.accent
                else -> theme.colors.inkSecondary
            }

            val activeSwarmCount = summary.attentionMembers + summary.workingMembers + summary.standbyMembers
            val swarmHighlight = summary.attentionMembers > 0 || summary.workingMembers > 0
            val swarmDotColor = when {
                summary.attentionMembers > 0 -> skinTokens.colors.danger
                summary.workingMembers > 0 -> skinTokens.colors.live
                summary.standbyMembers > 0 -> skinTokens.colors.warn
                else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
            }
            val swarmStatus = when {
                summary.attentionMembers > 0 -> stringResource(R.string.hub_overview_attention_fmt, summary.attentionMembers)
                summary.workingMembers > 0 -> stringResource(R.string.hub_overview_working_fmt, summary.workingMembers)
                summary.standbyMembers > 0 -> stringResource(R.string.hub_overview_settle_fmt, summary.standbyMembers)
                else -> stringResource(R.string.status_idle)
            }
            val swarmValueColor = when {
                summary.attentionMembers > 0 -> skinTokens.colors.danger
                activeSwarmCount > 0 -> theme.colors.inkPrimary
                else -> mutedCountColor
            }
            val swarmStatusColor = when {
                summary.attentionMembers > 0 -> skinTokens.colors.danger
                summary.workingMembers > 0 -> deliveredColor
                summary.standbyMembers > 0 -> skinTokens.colors.warn
                else -> theme.colors.inkSecondary
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HubDomainEntryCard(
                    title = stringResource(R.string.hub_page_issues),
                    count = summary.openIssues,
                    statusLabel = issueStatus,
                    dotColor = issueDotColor,
                    valueColor = issueValueColor,
                    statusColor = issueStatusColor,
                    highlight = issueHighlight,
                    night = night,
                    theme = theme,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { openIssues(if (acceptingIssues > 0) BacklogModels.PENDING_ACCEPTANCE else "active") }
                )
                HubDomainEntryCard(
                    title = stringResource(R.string.hub_page_ideas),
                    count = summary.activeIdeas,
                    statusLabel = ideaStatus,
                    dotColor = ideaDotColor,
                    valueColor = ideaValueColor,
                    statusColor = ideaStatusColor,
                    highlight = false,
                    night = night,
                    theme = theme,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { openIdeas(if (acceptingIdeas > 0) BacklogModels.PENDING_ACCEPTANCE else "active") }
                )
                HubDomainEntryCard(
                    title = stringResource(R.string.hub_page_swarm),
                    count = activeSwarmCount,
                    statusLabel = swarmStatus,
                    dotColor = swarmDotColor,
                    valueColor = swarmValueColor,
                    statusColor = swarmStatusColor,
                    highlight = swarmHighlight,
                    night = night,
                    theme = theme,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = openSwarm
                )
            }
            if (openCollab != null && (summary.collabAvailable || summary.collabActiveTopics > 0)) {
                Spacer(Modifier.height(8.dp))
                val collabHighlight = summary.collabConflicts > 0 || summary.collabWaitingDirector > 0
                val collabDotColor = when {
                    summary.collabConflicts > 0 -> skinTokens.colors.danger
                    summary.collabWaitingDirector > 0 -> skinTokens.colors.warn
                    summary.collabWaitingHandoff > 0 -> skinTokens.colors.accent
                    else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
                }
                val collabStatus = when {
                    summary.collabConflicts > 0 -> stringResource(R.string.hub_collab_overview_conflict_fmt, summary.collabConflicts)
                    summary.collabWaitingDirector > 0 -> stringResource(R.string.hub_collab_overview_director_fmt, summary.collabWaitingDirector)
                    summary.collabWaitingHandoff > 0 -> stringResource(R.string.hub_collab_overview_waiting_fmt, summary.collabWaitingHandoff)
                    else -> stringResource(R.string.hub_collab_overview_clear)
                }
                val collabValueColor = when {
                    summary.collabConflicts > 0 -> skinTokens.colors.danger
                    summary.collabActiveTopics > 0 -> theme.colors.inkPrimary
                    else -> mutedCountColor
                }
                val collabStatusColor = when {
                    summary.collabConflicts > 0 -> skinTokens.colors.danger
                    summary.collabWaitingDirector > 0 -> skinTokens.colors.warn
                    summary.collabWaitingHandoff > 0 -> theme.colors.accent
                    else -> theme.colors.inkSecondary
                }
                HubDomainEntryCard(
                    title = stringResource(R.string.hub_page_collab),
                    count = summary.collabActiveTopics,
                    statusLabel = collabStatus,
                    dotColor = collabDotColor,
                    valueColor = collabValueColor,
                    statusColor = collabStatusColor,
                    highlight = collabHighlight,
                    night = night,
                    theme = theme,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = openCollab,
                )
            }
        }

        // L3 + L4: In Progress
        item("working") {
            val shownWorkingIssues = overview.workingIssues.take(2)
            val shownWorkingIdeas = workingIdeas.take(2)
            val workingOverflowIssues = overview.workingIssues.size > 2
            val workingOverflowIdeas = workingIdeas.size > 2
            val headerActionLabel = when {
                workingOverflowIssues -> stringResource(R.string.hub_overview_all_count_cta, overview.workingIssues.size)
                workingOverflowIdeas -> stringResource(R.string.hub_overview_all_count_cta, workingIdeas.size)
                else -> null
            }
            val headerAction: (() -> Unit)? = when {
                workingOverflowIssues -> { { openIssues("active") } }
                workingOverflowIdeas -> { { openIdeas("active") } }
                else -> null
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HubGroupHeading(
                    title = stringResource(R.string.hub_overview_section_working),
                    count = overview.advancing + overview.activeBatches.size,
                    expanded = workingOpen,
                    theme = theme,
                    actionLabel = headerActionLabel,
                    onAction = headerAction
                ) { workingOpen = !workingOpen }
                AnimatedVisibility(
                    visible = workingOpen,
                    enter = fadeIn(tween(150)) + expandVertically(tween(190)),
                    exit = fadeOut(tween(110)) + shrinkVertically(tween(160))
                ) {
                    HubGroupCard(night = night, theme = theme) {
                        var rowCount = 0
                        overview.activeBatches.forEach { batch ->
                            if (rowCount > 0) HubInsetDivider(night, theme, startInset = 14.dp)
                            key("batch:${batch.id}") { BatchProgressRow(batch, theme, night) }
                            rowCount++
                        }
                        shownWorkingIssues.forEach { issue ->
                            if (rowCount > 0) HubInsetDivider(night, theme)
                            key("issue:${issue.id}") { issueCard(issue, true, HubGroupPosition.IN_CONTAINER) }
                            rowCount++
                        }
                        shownWorkingIdeas.forEach { idea ->
                            if (rowCount > 0) HubInsetDivider(night, theme)
                            key("idea:${idea.id}") { ideaCard(idea, HubGroupPosition.IN_CONTAINER) }
                            rowCount++
                        }
                        if (rowCount == 0) {
                            OverviewEmptyRow(stringResource(R.string.hub_overview_empty_working), theme)
                        } else if (workingOverflowIssues && workingOverflowIdeas) {
                            HubInsetDivider(night, theme, startInset = 14.dp)
                            OverviewCardFooterBar(
                                leftLabel = stringResource(R.string.hub_overview_all_working_ideas, workingIdeas.size),
                                leftColor = theme.colors.accent,
                                onLeftClick = { openIdeas("active") }
                            )
                        }
                    }
                }
            }
        }

        // L3 + L4: Backlog & Ideas
        item("waiting") {
            val shownWaitingIssues = overview.waitingIssues.take(2)
            val shownWaitingIdeas = waitingIdeas.take(2)
            val waitingOverflowIssues = overview.waitingIssues.size > 2
            val waitingOverflowIdeas = waitingIdeas.size > 2
            val headerActionLabel = when {
                waitingOverflowIssues && !waitingOverflowIdeas -> stringResource(R.string.hub_overview_all_count_cta, overview.waitingIssues.size)
                waitingOverflowIdeas && !waitingOverflowIssues -> stringResource(R.string.hub_overview_all_count_cta, waitingIdeas.size)
                waitingOverflowIssues && waitingOverflowIdeas -> stringResource(R.string.hub_overview_all_issues_cta)
                else -> null
            }
            val headerAction: (() -> Unit)? = when {
                waitingOverflowIssues -> { { openIssues("active") } }
                waitingOverflowIdeas -> { { openIdeas("active") } }
                else -> null
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HubGroupHeading(
                    title = stringResource(R.string.hub_overview_section_waiting),
                    count = overview.waiting,
                    expanded = waitingOpen,
                    theme = theme,
                    actionLabel = headerActionLabel,
                    onAction = headerAction
                ) { waitingOpen = !waitingOpen }
                AnimatedVisibility(
                    visible = waitingOpen,
                    enter = fadeIn(tween(150)) + expandVertically(tween(190)),
                    exit = fadeOut(tween(110)) + shrinkVertically(tween(160))
                ) {
                    HubGroupCard(night = night, theme = theme) {
                        var rowCount = 0
                        shownWaitingIssues.forEach { issue ->
                            if (rowCount > 0) HubInsetDivider(night, theme)
                            key("wait_issue:${issue.id}") { issueCard(issue, false, HubGroupPosition.IN_CONTAINER) }
                            rowCount++
                        }
                        shownWaitingIdeas.forEach { idea ->
                            if (rowCount > 0) HubInsetDivider(night, theme)
                            key("wait_idea:${idea.id}") { ideaCard(idea, HubGroupPosition.IN_CONTAINER) }
                            rowCount++
                        }
                        if (rowCount == 0) {
                            OverviewEmptyRow(stringResource(R.string.hub_overview_empty_waiting), theme)
                        } else if (waitingOverflowIssues && waitingOverflowIdeas) {
                            HubInsetDivider(night, theme, startInset = 14.dp)
                            OverviewCardFooterBar(
                                leftLabel = stringResource(R.string.hub_overview_all_waiting_ideas, waitingIdeas.size),
                                leftColor = theme.colors.accent,
                                onLeftClick = { openIdeas("active") }
                            )
                        }
                    }
                }
            }
        }

        // L3 + L4: Recent Releases
        item("delivered") {
            val visibleReleases = if (showAllReleases) overview.releases else overview.releases.take(3)
            val hiddenCount = (overview.releases.size - visibleReleases.size).coerceAtLeast(0)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HubGroupHeading(
                    title = stringResource(R.string.hub_overview_section_delivered),
                    count = overview.delivered,
                    expanded = releasesOpen,
                    theme = theme,
                    actionLabel = if (overview.delivered > 0) stringResource(R.string.hub_overview_completed_cta) else null,
                    onAction = if (overview.delivered > 0) { { openIssues("closed") } } else null
                ) { releasesOpen = !releasesOpen }
                AnimatedVisibility(
                    visible = releasesOpen,
                    enter = fadeIn(tween(150)) + expandVertically(tween(190)),
                    exit = fadeOut(tween(110)) + shrinkVertically(tween(160))
                ) {
                    HubGroupCard(night = night, theme = theme) {
                        if (visibleReleases.isEmpty()) {
                            OverviewEmptyRow(stringResource(R.string.hub_overview_empty_releases), theme)
                        } else {
                            visibleReleases.forEachIndexed { idx, release ->
                                if (idx > 0) HubInsetDivider(night, theme, startInset = 14.dp)
                                key(release.batch.id) {
                                    ReleaseRow(
                                        release = release,
                                        night = night,
                                        theme = theme,
                                        deliveredColor = deliveredColor
                                    )
                                }
                            }
                        }
                        if (hiddenCount > 0 || (showAllReleases && overview.releases.size > 3)) {
                            HubInsetDivider(night, theme, startInset = 14.dp)
                            OverviewCardFooterBar(
                                leftLabel = if (hiddenCount > 0) {
                                    stringResource(R.string.hub_overview_expand_releases, hiddenCount)
                                } else {
                                    stringResource(R.string.hub_overview_collapse_releases)
                                },
                                leftColor = theme.colors.inkSecondary,
                                onLeftClick = { showAllReleases = hiddenCount > 0 }
                            )
                        }
                    }
                }
            }
        }
    }
    if (showRail) {
        val totalItems = list.layoutInfo.totalItemsCount.coerceAtLeast(1)
        ListFastScroller(
            rowCount = totalItems,
            description = stringResource(R.string.common_fast_scroll_named, overviewTitle),
            previewAt = { idx ->
                FastScrollPreview("${idx + 1} / $totalItems", overviewTitle)
            },
            listState = list,
            hasHeaderRow = false,
            paper = !skinTokens.capabilities.floatingChrome,
            night = night,
            palette = palette,
            ink = theme.colors.inkPrimary,
            secondary = theme.colors.inkSecondary,
            accent = theme.colors.accent,
            modifier = Modifier.fillMaxSize()
        )
    }
    }
}

@Composable
private fun ReleaseRow(
    release: BacklogModels.ReleasedBatch,
    night: Boolean,
    theme: UiSkinTokens,
    deliveredColor: Color
) {
    val skinTokens = theme
    var expanded by rememberSaveable(release.batch.id) { mutableStateOf(false) }
    val version = release.batch.l3ReleaseVersion?.trim().orEmpty()
    val batchTitle = release.batch.title.trim()
    val hasDistinctVersion = version.isNotEmpty() && !batchTitle.equals(version, ignoreCase = true)
    val badgeShape = skinTokens.shapes.badge
    val expandedBg by animateColorAsState(
        targetValue = if (expanded) {
            if (skinTokens.capabilities.floatingChrome) {
                deliveredColor.copy(alpha = if (night) 0.10f else 0.06f)
            } else {
                skinTokens.colors.insetBg.copy(alpha = if (night) 0.50f else 0.65f)
            }
        } else {
            Color.Transparent
        },
        animationSpec = tween(180),
        label = "hub_release_expand_bg"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(expandedBg)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 10.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (hasDistinctVersion) {
                Box(
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(deliveredColor.copy(alpha = if (night) 0.18f else 0.11f))
                        .padding(horizontal = 6.5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = version,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = deliveredColor,
                        maxLines = 1
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(deliveredColor)
                )
            }
            Text(
                text = if (hasDistinctVersion) batchTitle else version.ifBlank { batchTitle.ifBlank { release.batch.id } },
                modifier = Modifier.weight(1f),
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.hub_overview_release_items_fmt, release.issueTitles.size),
                fontSize = 11.sp,
                color = theme.colors.inkSecondary,
                maxLines = 1
            )
            HubDisclosureArrow(expanded, theme.colors.inkSecondary.copy(alpha = 0.65f), size = 14.dp)
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)) + expandVertically(tween(200), expandFrom = Alignment.Top),
            exit = fadeOut(tween(110)) + shrinkVertically(tween(170), shrinkTowards = Alignment.Top)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (release.issueTitles.isEmpty()) {
                    Text(stringResource(R.string.hub_overview_release_empty), color = theme.colors.inkSecondary, fontSize = 11.5.sp)
                } else {
                    release.issueTitles.forEach { itemTitle ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.5.dp)
                                    .size(4.5.dp)
                                    .clip(CircleShape)
                                    .background(deliveredColor.copy(alpha = 0.72f))
                            )
                            Text(
                                text = itemTitle,
                                color = theme.colors.inkPrimary.copy(alpha = 0.86f),
                                fontSize = 12.sp,
                                lineHeight = 17.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewCardFooterBar(
    leftLabel: String,
    leftColor: Color,
    onLeftClick: () -> Unit,
    rightLabel: String? = null,
    rightColor: Color = leftColor,
    onRightClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = leftLabel,
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = leftColor,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onLeftClick)
                .padding(vertical = 2.dp, horizontal = 2.dp)
        )
        Spacer(Modifier.weight(1f))
        if (!rightLabel.isNullOrBlank() && onRightClick != null) {
            Text(
                text = rightLabel,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                color = rightColor,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onRightClick)
                    .padding(vertical = 2.dp, horizontal = 2.dp)
            )
        }
    }
}
