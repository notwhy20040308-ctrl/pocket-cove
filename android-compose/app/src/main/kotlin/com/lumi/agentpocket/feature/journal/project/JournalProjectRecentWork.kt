package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun JournalProjectRecentWork(
    state: AgentPocketUiState,
    filteredSessions: List<PocketModels.SessionItem>,
    count: Int,
    onPlatformFilterChange: (String) -> Unit,
    onToggleList: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit
) {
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

    // Recent Work Section + Stamp Platform Filters
    val recentPeers = remember(filteredSessions) { filteredSessions.take(6) }

    val toggleViewDesc = stringResource(R.string.home_cd_toggle_view)
    val refreshLabel = stringResource(R.string.common_refresh)

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "RECENT WORK",
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                    color = inkMuted
                )
                Text(
                    text = stringResource(R.string.home_recent_work_title),
                    fontSize = 16.5.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
            }
            Box(
                modifier = Modifier
                    .semantics { contentDescription = toggleViewDesc }
                    .clip(RoundedCornerShape(4.dp))
                    .journalIconButton(night = night, cornerRadius = 4.dp)
                    .clickable(onClick = onToggleList)
                    .padding(horizontal = 9.dp, vertical = 4.5.dp)
            ) {
                Text(
                    text = stringResource(R.string.home_all_count, count),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(Modifier.width(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .journalIconButton(night = night, cornerRadius = 4.dp)
                    .clickable(onClick = onRefresh)
                    .padding(horizontal = 8.dp, vertical = 4.5.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = refreshLabel, tint = inkMuted, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text(refreshLabel, fontSize = 11.sp, color = inkMuted, maxLines = 1, softWrap = false)
            }
        }

        val platformChips = projectPlatformFilters(
            LocalPlatformDescriptors.current, state.sessions, stringResource(R.string.home_filter_all_platforms)
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            items(platformChips, key = { it.first }) { (key, lbl) ->
                val active = state.platformFilter == key
                val chipLabel = lbl
                Box(
                    modifier = with(provider) {
                        Modifier
                            .semantics { contentDescription = "filter_platform_$key" }
                            .paperStampAction(stamp) { onPlatformFilterChange(key) }
                            .clip(RoundedCornerShape(5.dp))
                            .chipSurfaceWithRadius(tokens = tokens, tint = stamp, selected = active, cornerRadius = 5.dp)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    }
                ) {
                    Text(
                        text = chipLabel,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) stamp else ink,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        if (recentPeers.isEmpty()) {
            Box(
                modifier = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                        .padding(16.dp)
                }
            ) {
                Text(stringResource(R.string.home_recent_work_empty), fontSize = 12.5.sp, color = inkMuted)
            }
        } else {
            Column(
                modifier = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .cardSurface(tokens = tokens, elevated = true, accentEdge = null, shape = RoundedCornerShape(5.dp))
                }
            ) {
                recentPeers.forEachIndexed { idx, s ->
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = 0.65.dp,
                            color = rule,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                    JournalProjectSessionRow(
                        session = s,
                        hasLocalDraft = s.id in state.draftSessionIds,
                        night = night,
                        onClick = { onOpenSession(s) }
                    )
                }
            }
        }

        if (state.platformSchedules.isNotEmpty()) {
            val scheduleSummary = ScheduleCountSummary.fromPlatformSchedules(state.platformSchedules)
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.home_schedules_title),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val badgeTint = if (scheduleSummary.hasActive) stamp else inkMuted
                Box(
                    modifier = with(provider) {
                        Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .chipSurfaceWithRadius(tokens = tokens, tint = badgeTint, selected = false, cornerRadius = 4.dp)
                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                    }
                ) {
                    Text(
                        text = scheduleSummary.localizedText(scheduleSummary.headerBadgeLabelRes()),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = badgeTint,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Column(
                modifier = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                }
            ) {
                state.platformSchedules.forEachIndexed { idx, sched ->
                    val isActive = ScheduleCountSummary.isActiveState(sched.status)
                    if (idx > 0) {
                        HorizontalDivider(thickness = 0.65.dp, color = rule, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        PocketRoleTile(roleKey = sched.platform, size = 24.dp, nightMode = night)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sched.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val nextStr = WorkbenchModels.formatUnixSecondsLocal(sched.nextRunAtSec)
                            Text(
                                text = if (nextStr.isNotEmpty()) {
                                    stringResource(R.string.home_schedule_next, sched.scheduleExpr, nextStr)
                                } else {
                                    sched.scheduleExpr
                                },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = inkMuted
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!isActive) {
                                Box(
                                    modifier = with(provider) {
                                        Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .chipSurfaceWithRadius(tokens = tokens, tint = inkMuted, selected = false, cornerRadius = 4.dp)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    }
                                ) {
                                    Text(
                                        text = stringResource(ScheduleCountSummary.stateLabelRes(sched.status)),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = inkMuted,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            val kindTint = if (isActive) stamp else inkMuted
                            Box(
                                modifier = with(provider) {
                                    Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .chipSurfaceWithRadius(tokens = tokens, tint = kindTint, selected = false, cornerRadius = 4.dp)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                }
                            ) {
                                Text(
                                    text = stringResource(
                                        when (sched.kind) {
                                            "wakeup" -> R.string.home_schedule_kind_wakeup
                                            "approval" -> R.string.home_schedule_kind_approval
                                            else -> R.string.home_schedule_kind_cron
                                        }
                                    ),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = kindTint,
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
}

@Composable
internal fun JournalProjectSessionRow(
    session: PocketModels.SessionItem,
    hasLocalDraft: Boolean,
    night: Boolean,
    onClick: () -> Unit
) {
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = remember(activeTokens, provider, night) {
        if (activeTokens.night == night) activeTokens
        else provider.resolveTokens(night = night, palette = activeTokens.palette)
    }
    val ink = tokens.colors.inkPrimary
    val inkMuted = tokens.colors.inkSecondary
    val seal = tokens.colors.sealAccent
    val warn = tokens.colors.warn
    val live = tokens.colors.live
    val isRunning = session.status in setOf("running", "streaming")
    val pInk = tokens.colors.platformAccent(session.agent)
    val ts = PocketModels.shortTime(session.updatedAt)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .drawBehind {
                drawRect(
                    color = if (isRunning) seal else pInk,
                    topLeft = Offset(0f, 9.dp.toPx()),
                    size = Size(3.dp.toPx(), (size.height - 18.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                )
            }
            .padding(start = 13.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PocketRoleTile(roleKey = session.agent, size = 25.dp, nightMode = night)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = session.displayTitle,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hasLocalDraft) {
                    Box(
                        modifier = with(provider) {
                            Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .chipSurfaceWithRadius(tokens = tokens, tint = warn, selected = true, cornerRadius = 3.dp)
                                .padding(horizontal = 4.5.dp, vertical = 1.dp)
                        }
                    ) {
                        Text(stringResource(R.string.home_badge_draft), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = warn, maxLines = 1, softWrap = false)
                    }
                } else if (isRunning) {
                    Box(
                        modifier = with(provider) {
                            Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .chipSurfaceWithRadius(tokens = tokens, tint = live, selected = true, cornerRadius = 3.dp)
                                .padding(horizontal = 4.5.dp, vertical = 1.dp)
                        }
                    ) {
                        Text(stringResource(R.string.status_running), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = live, maxLines = 1, softWrap = false)
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = rememberPreviewMarkdown(session.preview.ifBlank { localizedPlatformName(session.agent) }, night, ink),
                    fontSize = 11.5.sp,
                    color = inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (ts.isNotEmpty()) {
                    Text(
                        text = ts,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkMuted,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        ProjectOverflow(session, night, "")
    }
}
