package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun CollabTab(
    topics: List<CollabTopicSummary>,
    collabOffline: Boolean,
    loading: Boolean,
    filter: String,
    onFilterChange: (String) -> Unit,
    showProjectBadge: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onRefresh: () -> Unit,
    onInspectTopic: (CollabTopicSummary) -> Unit,
    onJumpToAnchor: (CollabJumpTarget) -> Unit,
) {
    val visible = remember(topics, filter) {
        CollabParser.filterAndSortTopics(topics, filter)
    }
    val counts = remember(topics) {
        mapOf(
            "waiting" to topics.count { !it.isSettled && (it.needsAttention || it.hasWaitingHandoff) },
            "conflicts" to topics.count { !it.isSettled && it.effectiveHasConflict },
            "all" to topics.count { !it.isSettled },
            "settled" to topics.count { it.isSettled },
        )
    }
    val filters = listOf(
        "waiting" to stringResource(R.string.hub_collab_filter_waiting),
        "conflicts" to stringResource(R.string.hub_collab_filter_conflicts),
        "all" to stringResource(R.string.hub_collab_filter_all),
        "settled" to stringResource(R.string.hub_collab_filter_settled),
    )
    val listState = rememberLazyListState()

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (collabOffline) {
            item("collab_offline_banner") {
                CollabOfflineBanner(
                    loading = loading,
                    theme = theme,
                    onRetry = onRefresh,
                )
            }
        }
        item("collab_filters") {
            HubFilterRow(
                filters = filters,
                filter = filter,
                onFilterChange = onFilterChange,
                night = night,
                inkMain = theme.colors.inkPrimary,
                accent = theme.colors.accent,
                glassEdge = theme.colors.divider,
                counts = counts,
            )
        }
        if (visible.isEmpty()) {
            item("collab_empty") {
                HubEmptyCard(
                    title = stringResource(
                        when (filter) {
                            "conflicts" -> R.string.hub_collab_empty_conflicts_title
                            "waiting" -> R.string.hub_collab_empty_waiting_title
                            else -> R.string.hub_collab_empty_title
                        }
                    ),
                    subtitle = stringResource(R.string.hub_collab_empty_subtitle),
                    actionLabel = if (filter != "all" && topics.any { !it.isSettled }) {
                        stringResource(R.string.hub_collab_view_all_cta)
                    } else {
                        null
                    },
                    night = night,
                    inkMain = theme.colors.inkPrimary,
                    inkSub = theme.colors.inkSecondary,
                    accent = theme.colors.accent,
                    onAction = { onFilterChange("all") },
                )
            }
        } else {
            items(visible, key = { it.hubKey }) { topic ->
                CollabTopicCard(
                    topic = topic,
                    showProjectBadge = showProjectBadge,
                    night = night,
                    theme = theme,
                    onOpenDetail = { onInspectTopic(topic) },
                    onJumpToAnchor = onJumpToAnchor,
                )
            }
        }
    }
}

@Composable
internal fun CollabOfflineBanner(
    loading: Boolean,
    theme: UiSkinTokens,
    onRetry: () -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val warnColor = theme.colors.warn
    val bannerMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = theme,
                elevated = false,
                accentEdge = warnColor,
                shape = theme.shapes.card,
                note = true,
            )
    }
    val retryMod = with(surfaceProvider) {
        Modifier
            .controlPillSurface(
                tokens = theme,
                shape = theme.shapes.chip,
                active = true,
                tint = warnColor,
            )
            .clickable(enabled = !loading, onClick = onRetry)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    }
    Box(modifier = bannerMod) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.hub_collab_offline_title),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = warnColor,
                    maxLines = 1,
                )
                Text(
                    text = stringResource(R.string.hub_collab_offline_subtitle),
                    fontSize = 11.sp,
                    color = theme.colors.inkSecondary,
                    lineHeight = 15.sp,
                )
            }
            Box(modifier = retryMod, contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(if (loading) R.string.hub_syncing else R.string.common_retry),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = warnColor,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollabTopicCard(
    topic: CollabTopicSummary,
    showProjectBadge: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onOpenDetail: () -> Unit,
    onJumpToAnchor: (CollabJumpTarget) -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accentEdge = when {
        topic.effectiveHasConflict -> theme.colors.danger
        topic.waitingDirector -> theme.colors.warn
        else -> null
    }
    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = theme,
                elevated = topic.effectiveHasConflict || topic.waitingDirector,
                accentEdge = accentEdge,
            )
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 13.dp, vertical = 11.dp)
    }

    Box(modifier = cardMod) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = topic.title,
                    fontSize = 14.5.sp,
                    lineHeight = 19.sp,
                    fontFamily = theme.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = theme.colors.inkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                topic.linkedBadge()?.let { badge ->
                    HubTagPill(badge, theme.colors.accent, night, monospace = true, tokens = theme)
                }
                if (showProjectBadge && topic.project.isNotBlank()) {
                    HubTagPill(
                        label = ProjectCoordinatorStore.projectDisplayName(topic.project),
                        color = theme.colors.inkSecondary,
                        night = night,
                        tokens = theme,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (topic.effectiveHasConflict) {
                    HubTagPill(
                        label = stringResource(R.string.hub_collab_badge_conflict_fmt, topic.conflictScopes.size.coerceAtLeast(1)),
                        color = theme.colors.danger,
                        night = night,
                        tokens = theme,
                    )
                }
                if (topic.waitingDirector) {
                    HubTagPill(
                        label = stringResource(R.string.hub_collab_badge_waiting_director),
                        color = theme.colors.warn,
                        night = night,
                        tokens = theme,
                    )
                }
                if (topic.openHandoffCount > 0) {
                    HubTagPill(
                        label = stringResource(R.string.hub_collab_badge_handoffs_fmt, topic.openHandoffCount),
                        color = theme.colors.accent,
                        night = night,
                        tokens = theme,
                    )
                }
                if (topic.isSettled) {
                    HubTagPill(
                        label = stringResource(R.string.hub_collab_badge_settled),
                        color = theme.colors.live,
                        night = night,
                        tokens = theme,
                    )
                }
            }

            if (topic.conflictScopes.isNotEmpty()) {
                val firstConflict = topic.conflictScopes.first()
                val conflictBoxMod = with(surfaceProvider) {
                    Modifier
                        .fillMaxWidth()
                        .cardSurfaceWithNote(
                            tokens = theme,
                            elevated = false,
                            accentEdge = theme.colors.danger,
                            shape = theme.shapes.input,
                            note = true,
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                }
                Box(modifier = conflictBoxMod) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.hub_collab_conflict_preview_fmt,
                                    firstConflict.scopeKey,
                                    firstConflict.candidates.size + 1,
                                ),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.colors.danger,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = firstConflict.headSummary,
                                fontSize = 11.5.sp,
                                color = theme.colors.inkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HubActionChip(
                            label = stringResource(R.string.hub_collab_action_resolve),
                            color = theme.colors.danger,
                            night = night,
                            primary = true,
                            onColor = theme.colors.onAccent,
                            tokens = theme,
                            onClick = onOpenDetail,
                        )
                    }
                }
            }

            if (topic.activeDecisions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = stringResource(R.string.hub_collab_section_confirmed_fmt, topic.activeDecisions.size),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.inkSecondary,
                    )
                    topic.activeDecisions.take(3).forEach { decision ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(theme.colors.live)
                            )
                            Text(
                                text = decision.summary,
                                fontSize = 12.sp,
                                lineHeight = 16.5.sp,
                                color = theme.colors.inkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            val anchorTarget = decision.sourceAnchor?.toJumpTarget()
                            if (anchorTarget != null) {
                                Text(
                                    text = stringResource(
                                        R.string.hub_collab_anchor_link_fmt,
                                        decision.sourceAnchor.displayLabel(),
                                    ),
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.colors.accent,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(theme.shapes.badge)
                                        .clickable { onJumpToAnchor(anchorTarget) }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (topic.activeDecisions.size > 3) {
                        Text(
                            text = stringResource(R.string.hub_collab_more_decisions_fmt, topic.activeDecisions.size - 3),
                            fontSize = 11.sp,
                            color = theme.colors.accent,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            if (topic.handoffs.isNotEmpty()) {
                HubInsetDivider(night = night, theme = theme, startInset = 0.dp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    topic.handoffs.take(3).forEach { handoff ->
                        CollabHandoffCompactRow(
                            handoff = handoff,
                            night = night,
                            theme = theme,
                            onJumpToAnchor = onJumpToAnchor,
                            onOpenDetail = onOpenDetail,
                        )
                    }
                    if (topic.handoffs.size > 3) {
                        Text(
                            text = stringResource(R.string.hub_collab_more_handoffs_fmt, topic.handoffs.size - 3),
                            fontSize = 11.sp,
                            color = theme.colors.accent,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.hub_collab_meta_members_fmt,
                        topic.members.size,
                        topic.latestSeq,
                    ),
                    fontSize = 10.5.sp,
                    fontFamily = theme.typography.metaFont,
                    color = theme.colors.inkSecondary,
                )
                Text(
                    text = stringResource(R.string.hub_collab_open_detail_cta),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.colors.accent,
                )
            }
        }
    }
}

@Composable
private fun CollabHandoffCompactRow(
    handoff: CollabHandoff,
    night: Boolean,
    theme: UiSkinTokens,
    onJumpToAnchor: (CollabJumpTarget) -> Unit,
    onOpenDetail: () -> Unit,
) {
    val (stateLabel, stateColor) = resolveHandoffStateVisual(handoff, theme)
    val live = handoff.liveAssignee
    val dotColor = when {
        live?.isRunning() == true -> theme.colors.live
        live?.isIdle() == true -> theme.colors.accent
        else -> theme.colors.inkSecondary.copy(alpha = 0.45f)
    }
    val assigneeText = handoff.assigneeRole.ifBlank {
        live?.title?.ifBlank { live.platform }.orEmpty()
    }.ifBlank {
        handoff.assigneeSessionId?.let { BacklogModels.shortSessionTag(it) }
            ?: stringResource(R.string.hub_collab_unassigned)
    }
    val changedArtifacts = handoff.artifacts.count { it.isChangedOnDisk() }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = handoff.title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                HubTagPill(stateLabel, stateColor, night, tokens = theme)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = assigneeText,
                    fontSize = 10.5.sp,
                    color = theme.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (handoff.hasStaleInputs()) {
                    Text(
                        text = stringResource(R.string.hub_collab_handoff_stale_short),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.warn,
                        maxLines = 1,
                    )
                } else if (changedArtifacts > 0) {
                    Text(
                        text = stringResource(R.string.hub_collab_artifact_changed_short),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.warn,
                        maxLines = 1,
                    )
                }
            }
        }
        val jumpTarget = handoff.assigneeJumpTarget()
        if (handoff.isDelivered() && !handoff.hasStaleInputs()) {
            HubActionChip(
                label = stringResource(R.string.hub_collab_review_delivery_cta),
                color = theme.colors.warn,
                night = night,
                tokens = theme,
                onClick = onOpenDetail,
            )
        } else if (jumpTarget != null) {
            HubActionChip(
                label = stringResource(R.string.hub_swarm_action_view_session),
                color = theme.colors.accent,
                night = night,
                tokens = theme,
                onClick = { onJumpToAnchor(jumpTarget) },
            )
        }
    }
}

@Composable
internal fun resolveHandoffStateVisual(
    handoff: CollabHandoff,
    theme: UiSkinTokens,
): Pair<String, Color> = when {
    handoff.hasStaleInputs() -> stringResource(R.string.hub_collab_state_paused) to theme.colors.warn
    handoff.isDelivered() -> stringResource(R.string.hub_collab_state_delivered) to theme.colors.warn
    handoff.isRejected() -> stringResource(R.string.hub_collab_state_rejected) to theme.colors.danger
    handoff.isAccepted() -> stringResource(R.string.hub_collab_state_accepted) to theme.colors.live
    handoff.isClaimed() -> stringResource(R.string.hub_collab_state_claimed) to theme.colors.accent
    else -> stringResource(R.string.hub_collab_state_waiting) to theme.colors.inkSecondary
}
