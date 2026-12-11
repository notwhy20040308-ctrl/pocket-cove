package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun localizedMemberState(state: String): String = when (state.trim().lowercase(Locale.ROOT)) {
    "working" -> stringResource(R.string.hub_member_state_working)
    "standby" -> stringResource(R.string.hub_member_state_standby)
    "attention" -> stringResource(R.string.hub_member_state_attention)
    "ended" -> stringResource(R.string.hub_member_state_ended)
    else -> state
}

@Composable
internal fun localizedMemberStateReason(stateReason: String): String = when (stateReason.trim().lowercase(Locale.ROOT)) {
    "pending_approval" -> stringResource(R.string.hub_reason_pending_approval)
    "stop_pending" -> stringResource(R.string.hub_reason_stop_pending)
    "spawn_uncertain", "uncertain" -> stringResource(R.string.hub_reason_spawn_uncertain)
    "merge_conflict" -> stringResource(R.string.hub_reason_merge_conflict)
    "budget_exceeded" -> stringResource(R.string.hub_reason_budget_exceeded)
    "session_lost" -> stringResource(R.string.hub_reason_session_lost)
    "stalled" -> stringResource(R.string.hub_reason_stalled)
    "delivery_uncertain" -> stringResource(R.string.hub_reason_delivery_uncertain)
    "task_blocked" -> stringResource(R.string.hub_reason_task_blocked)
    "paused" -> stringResource(R.string.hub_reason_paused)
    "execution_error" -> stringResource(R.string.hub_reason_execution_error)
    "background_waiting" -> stringResource(R.string.hub_reason_background_waiting)
    "queued_input" -> stringResource(R.string.hub_reason_queued_input)
    "starting_unobserved" -> stringResource(R.string.hub_reason_starting)
    "provisioning" -> stringResource(R.string.hub_reason_provisioning)
    "landing" -> stringResource(R.string.hub_reason_landing)
    "running" -> stringResource(R.string.hub_reason_running)
    "awaiting_settle", "awaiting_review" -> stringResource(R.string.hub_reason_awaiting_settle)
    "awaiting_acceptance" -> stringResource(R.string.hub_reason_awaiting_acceptance)
    "idle_ready" -> stringResource(R.string.hub_reason_idle_ready)
    "landed" -> stringResource(R.string.hub_reason_landed)
    "completed" -> stringResource(R.string.hub_reason_completed)
    "aborted" -> stringResource(R.string.hub_reason_aborted)
    "archived" -> stringResource(R.string.hub_reason_archived)
    else -> stateReason
}

@Composable
internal fun localizedMemberRole(role: String): String = when (role.trim().lowercase(Locale.ROOT)) {
    "worker" -> stringResource(R.string.hub_role_worker)
    "reviewer" -> stringResource(R.string.hub_role_reviewer)
    "subagent" -> stringResource(R.string.hub_role_subagent)
    else -> role.ifBlank { stringResource(R.string.hub_role_member) }
}

@Composable
internal fun localizedMemberOrigin(origin: String): String = when (origin.trim().lowercase(Locale.ROOT)) {
    "native_subagent" -> stringResource(R.string.hub_origin_native_subagent)
    "agentbus" -> stringResource(R.string.hub_origin_agentbus)
    "manual" -> stringResource(R.string.hub_origin_manual)
    else -> origin.ifBlank { stringResource(R.string.hub_origin_unknown) }
}

@Composable
internal fun localizedSwarmAlertKind(kind: String): String = when (kind.trim().lowercase(Locale.ROOT)) {
    "pending_approval" -> stringResource(R.string.hub_alert_pending_approval)
    "stalled" -> stringResource(R.string.hub_alert_stalled)
    "budget_warning" -> stringResource(R.string.hub_alert_budget_warning)
    "budget_exceeded" -> stringResource(R.string.hub_alert_budget_exceeded)
    "session_lost" -> stringResource(R.string.hub_alert_session_lost)
    else -> kind.ifBlank { stringResource(R.string.hub_alert_default) }
}

@Composable
internal fun MissionMembersPreviewList(
    mission: BacklogModels.MissionItem,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit,
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    onInspectAllMembers: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val pillShape = skinTokens.shapes.chip
    val prioritized = remember(mission.members) { BacklogModels.prioritizeMissionMembers(mission.members) }
    val isLarge = prioritized.size > BacklogModels.MISSION_LARGE_MEMBER_THRESHOLD
    var inlineLimit by remember(mission.missionId) {
        mutableIntStateOf(BacklogModels.MISSION_INLINE_PREVIEW_LIMIT)
    }
    val shown = remember(prioritized, isLarge, inlineLimit) {
        if (isLarge) prioritized.take(inlineLimit) else prioritized
    }
    val remaining = (prioritized.size - shown.size).coerceAtLeast(0)

    Column(modifier = Modifier.fillMaxWidth()) {
        if (isLarge) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.hub_members_preview_header, prioritized.size, shown.size),
                    fontSize = 11.sp,
                    color = inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(pillShape)
                        .background(accent.copy(alpha = if (night) 0.22f else 0.12f))
                        .border(0.75.dp, accent.copy(alpha = 0.42f), pillShape)
                        .clickable(onClick = onInspectAllMembers)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.hub_members_all_btn, prioritized.size),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        maxLines = 1
                    )
                }
            }
        }

        shown.forEach { member ->
            key(member.memberId) {
                val compactEnded = isLarge && member.state.equals("ended", ignoreCase = true)
                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = glassEdge.copy(alpha = 0.55f),
                    modifier = Modifier.padding(vertical = if (compactEnded) 5.dp else 8.dp)
                )
                if (compactEnded) {
                    CompactEndedMemberRow(
                        member = member,
                        night = night,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        glassEdge = glassEdge,
                        onJumpToSession = onJumpToSession
                    )
                } else {
                    MissionMemberRow(
                        member = member,
                        night = night,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        glassEdge = glassEdge,
                        onJumpToSession = onJumpToSession,
                        onSettle = { onRequestSettle(mission, listOf(member.memberId)) },
                        onHalt = { onRequestHalt(mission, member) }
                    )
                }
            }
        }

        if (isLarge) {
            HorizontalDivider(
                thickness = 0.6.dp,
                color = glassEdge.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 6.dp, bottom = 8.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (remaining > 0) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 34.dp)
                            .clip(pillShape)
                            .background(skinTokens.colors.insetBg)
                            .border(0.75.dp, glassEdge, pillShape)
                            .clickable { inlineLimit += BacklogModels.MISSION_INLINE_PAGE_STEP }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.hub_members_show_more, minOf(BacklogModels.MISSION_INLINE_PAGE_STEP, remaining), remaining),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                            maxLines = 1
                        )
                    }
                } else if (inlineLimit > BacklogModels.MISSION_INLINE_PREVIEW_LIMIT) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 34.dp)
                            .clip(pillShape)
                            .background(skinTokens.colors.insetBg)
                            .border(0.75.dp, glassEdge, pillShape)
                            .clickable { inlineLimit = BacklogModels.MISSION_INLINE_PREVIEW_LIMIT }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.hub_members_collapse_top, BacklogModels.MISSION_INLINE_PREVIEW_LIMIT),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                            maxLines = 1
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp)
                        .clip(pillShape)
                        .background(accent.copy(alpha = if (night) 0.22f else 0.12f))
                        .border(0.8.dp, accent.copy(alpha = 0.42f), pillShape)
                        .clickable(onClick = onInspectAllMembers)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.hub_members_search_all, prioritized.size),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactEndedMemberRow(
    member: BacklogModels.MissionMemberItem,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val pillShape = skinTokens.shapes.chip
    var expanded by remember(member.memberId) { mutableStateOf(false) }
    val compactTok = BacklogModels.formatCompactTokens(member.tokensUsed)
    val hasSession = member.sessionKey.isNotBlank()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .clickable { expanded = !expanded }
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(inkSub.copy(alpha = 0.65f)))
            if (member.platform.isNotBlank()) {
                PocketRoleTile(member.platform, 14.dp, night)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = member.title,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!member.headline.isNullOrBlank()) {
                    Text(
                        text = member.headline,
                        fontSize = 10.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (compactTok.isNotEmpty()) {
                Text(
                    text = compactTok,
                    fontSize = 10.sp,
                    color = inkSub,
                    maxLines = 1
                )
            }
            if (hasSession) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(pillShape)
                        .background(inkSub.copy(alpha = if (night) 0.16f else 0.08f))
                        .border(0.7.dp, glassEdge, pillShape)
                        .clickable { onJumpToSession(member.sessionKey) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(stringResource(R.string.hub_member_archive_btn), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = inkSub, maxLines = 1)
                }
            }
        }
        AnimatedVisibility(visible = expanded) {
            val detailShape = RoundedCornerShape(10.dp)
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, bottom = 2.dp)
                    .clip(detailShape)
                    .background(skinTokens.colors.insetBg)
                    .border(0.6.dp, glassEdge.copy(alpha = 0.6f), detailShape)
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                val roleLabel = localizedMemberRole(member.role)
                val callsLabel = if (member.callsTotal > 0) stringResource(R.string.hub_member_calls_fmt, member.callsTotal) else null
                val meta = listOfNotNull(
                    roleLabel.takeIf { it.isNotBlank() },
                    member.model.takeIf { it.isNotBlank() },
                    callsLabel,
                    if (member.tokensUsed > 0L) "Token ${member.tokensUsed}" else null
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, fontSize = 10.5.sp, color = inkSub)
                }
                val idLine = member.changeId.ifBlank { member.memberId }
                if (idLine.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.hub_member_id_fmt, idLine),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!member.artifactRef.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.hub_member_artifact_fmt, member.artifactRef),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MissionMembersSheet(
    mission: BacklogModels.MissionItem,
    night: Boolean,
    palette: String,
    onJumpToSession: (String) -> Unit,
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val glassEdge = skinTokens.colors.divider
    val chipShape = skinTokens.shapes.chip

    var stateFilter by remember(mission.missionId) { mutableStateOf("all") }
    var query by remember(mission.missionId) { mutableStateOf("") }

    val filtered = remember(mission.members, stateFilter, query) {
        BacklogModels.filterMissionMembers(mission.members, stateFilter, query)
    }

    val allChipLabel = stringResource(R.string.hub_swarm_filter_count_fmt, stringResource(R.string.common_all), mission.members.size)
    val attentionChipLabel = stringResource(R.string.hub_swarm_filter_count_fmt, stringResource(R.string.hub_member_state_attention), mission.counts.attention)
    val workingChipLabel = stringResource(R.string.hub_swarm_filter_count_fmt, stringResource(R.string.hub_member_state_working), mission.counts.working)
    val standbyChipLabel = stringResource(R.string.hub_swarm_filter_count_fmt, stringResource(R.string.hub_member_state_standby), mission.counts.standby)
    val endedChipLabel = stringResource(R.string.hub_swarm_filter_count_fmt, stringResource(R.string.hub_status_completed), mission.counts.ended)
    val filterChips = remember(mission.counts, mission.members.size, allChipLabel, attentionChipLabel, workingChipLabel, standbyChipLabel, endedChipLabel) {
        buildList {
            add("all" to allChipLabel)
            if (mission.counts.attention > 0) add("attention" to attentionChipLabel)
            if (mission.counts.working > 0) add("working" to workingChipLabel)
            if (mission.counts.standby > 0) add("standby" to standbyChipLabel)
            if (mission.counts.ended > 0) add("ended" to endedChipLabel)
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mission.title,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val tok = BacklogModels.formatCompactTokens(mission.totalTokens)
                    val countLine = stringResource(R.string.hub_members_sheet_count, mission.members.size)
                    Text(
                        text = buildString {
                            append(countLine)
                            if (tok.isNotEmpty()) append(" · $tok tok")
                        },
                        fontSize = 11.sp,
                        color = inkSub
                    )
                }
                val coordKey = mission.coordinatorSessionKey
                if (!coordKey.isNullOrBlank()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .heightIn(min = 28.dp)
                            .clip(chipShape)
                            .background(accent.copy(alpha = if (night) 0.16f else 0.10f))
                            .border(0.7.dp, accent.copy(alpha = 0.32f), chipShape)
                            .clickable { onJumpToSession(coordKey) }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(stringResource(R.string.hub_swarm_coord_btn), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
                    }
                }
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.hub_members_search_placeholder), fontSize = 12.sp) },
                singleLine = true,
                shape = skinTokens.shapes.input,
                modifier = Modifier.fillMaxWidth()
            )

            if (filterChips.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filterChips, key = { it.first }) { (key, label) ->
                        val active = stateFilter == key
                        Box(
                            modifier = Modifier
                                .clip(chipShape)
                                .background(if (active) accent else skinTokens.colors.insetBg)
                                .border(0.75.dp, if (active) Color.Transparent else glassEdge, chipShape)
                                .clickable { stateFilter = key }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) skinTokens.colors.onAccent else inkMain
                            )
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(R.string.hub_members_empty), fontSize = 12.5.sp, color = inkSub)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(filtered, key = { it.memberId }, contentType = { if (it.state.equals("ended", ignoreCase = true)) "compact_ended" else "active_member" }) { member ->
                        val isEnded = member.state.equals("ended", ignoreCase = true)
                        val surfaceProvider = LocalUiSurfaceProvider.current
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier
                                    .fillMaxWidth()
                                    .cardSurface(tokens = skinTokens)
                            }
                                .padding(horizontal = 11.dp, vertical = if (isEnded) 7.dp else 10.dp)
                        ) {
                            if (isEnded) {
                                CompactEndedMemberRow(
                                    member = member,
                                    night = night,
                                    inkMain = inkMain,
                                    inkSub = inkSub,
                                    accent = accent,
                                    glassEdge = glassEdge,
                                    onJumpToSession = onJumpToSession
                                )
                            } else {
                                MissionMemberRow(
                                    member = member,
                                    night = night,
                                    inkMain = inkMain,
                                    inkSub = inkSub,
                                    accent = accent,
                                    glassEdge = glassEdge,
                                    onJumpToSession = onJumpToSession,
                                    onSettle = { onRequestSettle(mission, listOf(member.memberId)) },
                                    onHalt = { onRequestHalt(mission, member) }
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
private fun MissionMemberRow(
    member: BacklogModels.MissionMemberItem,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit,
    onSettle: () -> Unit,
    onHalt: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val liveColor = skinTokens.colors.live
    val warnColor = skinTokens.colors.warn
    val dangerColor = skinTokens.colors.danger
    var detailExpanded by remember(member.memberId) { mutableStateOf(false) }
    val stateNorm = member.state.trim().lowercase(java.util.Locale.ROOT)
    val isAttention = stateNorm == "attention"
    val dotColor = when (stateNorm) {
        "working" -> liveColor
        "standby" -> warnColor
        "attention" -> dangerColor
        else -> inkSub
    }
    val compactTok = BacklogModels.formatCompactTokens(member.tokensUsed)
    val stateDisplay = localizedMemberState(member.state)
    val rightLabel = buildString {
        append(stateDisplay)
        if (compactTok.isNotEmpty()) append(" · $compactTok")
    }
    val hasSession = member.sessionKey.isNotBlank()
    val canHalt = member.hasAction("halt")
    val canSettle = member.hasAction("settle")
    val canRetryHalt = member.hasAction("retry_halt")
    val reasonLabel = localizedMemberStateReason(member.stateReason)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Line 1 (304.dp): 7dp dot + 15dp platform tile + title (13sp SemiBold) + plain right text (11sp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            if (member.platform.isNotBlank()) {
                PocketRoleTile(member.platform, 15.dp, night)
            }
            Text(
                text = member.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = rightLabel,
                fontSize = 11.sp,
                fontWeight = if (isAttention) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isAttention) dangerColor else inkSub,
                maxLines = 1
            )
        }

        // Line 2 (290.dp full width, indented 14dp): ONLY render when !member.headline.isNullOrBlank()
        if (!member.headline.isNullOrBlank()) {
            Text(
                text = member.headline,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = if (isAttention) dangerColor else inkSub,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp)
            )
        }

        // Optional slim 3dp budget bar ONLY if maxTokens > 0 && ratio >= 0.5f
        val budgetRatio = member.budgetRatio()
        if (member.maxTokens > 0L && budgetRatio != null && budgetRatio >= 0.5f) {
            val barColor = if (budgetRatio >= 0.85f) dangerColor else warnColor
            LinearProgressIndicator(
                progress = { budgetRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp)
                    .height(3.dp)
                    .clip(CircleShape),
                color = barColor,
                trackColor = glassEdge.copy(alpha = 0.42f)
            )
        }

        // Line 3 (290.dp indented 14dp): Left "详情 ▾" / "收起 ▴" + Right AT MOST 2 buttons (>= 36dp touch height)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clickable { detailExpanded = !detailExpanded }
            ) {
                if (isAttention && reasonLabel.isNotBlank()) {
                    Text(
                        text = reasonLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = dangerColor,
                        maxLines = 1
                    )
                    Text("·", fontSize = 11.sp, color = inkSub.copy(alpha = 0.7f))
                }
                Text(
                    text = stringResource(if (detailExpanded) R.string.hub_member_collapse else R.string.hub_member_details),
                    fontSize = 11.sp,
                    color = inkSub.copy(alpha = 0.85f),
                    maxLines = 1
                )
            }

            // Strictly gated by member.actions per M-10 §5.2 table (AT MOST 2 buttons)
            when (stateNorm) {
                "working" -> {
                    if (hasSession) {
                        MissionActionButton(
                            label = stringResource(R.string.hub_member_action_progress),
                            color = accent,
                            filled = false,
                            night = night,
                            onClick = { onJumpToSession(member.sessionKey) }
                        )
                    }
                    if (canHalt) {
                        MissionActionButton(
                            label = stringResource(R.string.hub_member_action_halt),
                            color = dangerColor,
                            filled = false,
                            night = night,
                            onClick = onHalt
                        )
                    }
                }
                "standby" -> {
                    if (canSettle) {
                        if (hasSession) {
                            MissionActionButton(
                                label = stringResource(R.string.hub_member_action_result),
                                color = accent,
                                filled = false,
                                night = night,
                                onClick = { onJumpToSession(member.sessionKey) }
                            )
                        }
                        MissionActionButton(
                            label = stringResource(R.string.hub_member_action_settle),
                            color = accent,
                            filled = true,
                            night = night,
                            onClick = onSettle
                        )
                    } else if (hasSession) {
                        MissionActionButton(
                            label = stringResource(R.string.hub_member_action_enter_chat),
                            color = accent,
                            filled = false,
                            night = night,
                            onClick = { onJumpToSession(member.sessionKey) }
                        )
                    }
                }
                "attention" -> {
                    if (canRetryHalt) {
                        if (hasSession) {
                            MissionActionButton(
                                label = stringResource(R.string.hub_swarm_action_view_session),
                                color = warnColor,
                                filled = false,
                                night = night,
                                onClick = { onJumpToSession(member.sessionKey) }
                            )
                        }
                        MissionActionButton(
                            label = stringResource(R.string.hub_swarm_action_retry_halt),
                            color = dangerColor,
                            filled = false,
                            night = night,
                            onClick = onHalt
                        )
                    } else {
                        if (hasSession) {
                            MissionActionButton(
                                label = stringResource(R.string.hub_swarm_action_handle),
                                color = dangerColor,
                                filled = true,
                                night = night,
                                onClick = { onJumpToSession(member.sessionKey) }
                            )
                        }
                        if (canHalt) {
                            MissionActionButton(
                                label = stringResource(R.string.hub_member_action_halt),
                                color = dangerColor,
                                filled = false,
                                night = night,
                                onClick = onHalt
                            )
                        }
                    }
                }
                else -> {
                    if (hasSession) {
                        MissionActionButton(
                            label = stringResource(R.string.hub_member_action_view_archive),
                            color = inkSub,
                            filled = false,
                            night = night,
                            onClick = { onJumpToSession(member.sessionKey) }
                        )
                    }
                }
            }
        }

        // Expandable technical details drawer (hidden by default to keep main surface clean)
        AnimatedVisibility(visible = detailExpanded) {
            val drawerShape = RoundedCornerShape(12.dp)
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, top = 2.dp)
                    .clip(drawerShape)
                    .background(skinTokens.colors.insetBg)
                    .border(0.6.dp, glassEdge.copy(alpha = 0.65f), drawerShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                val roleLabel = localizedMemberRole(member.role)
                val originLabel = localizedMemberOrigin(member.origin)
                val roleOriginLine = listOfNotNull(
                    roleLabel.takeIf { it.isNotBlank() },
                    originLabel.takeIf { it.isNotBlank() },
                    reasonLabel.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (roleOriginLine.isNotBlank()) {
                    Text(roleOriginLine, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = inkMain)
                }

                val callsLabel = if (member.callsTotal > 0) stringResource(R.string.hub_member_calls_fmt, member.callsTotal) else null
                val modelCallsLine = listOfNotNull(
                    member.model.takeIf { it.isNotBlank() },
                    member.thinking.takeIf { it.isNotBlank() }?.let { "thinking:$it" },
                    callsLabel,
                    if (member.tokensUsed > 0L) {
                        if (member.maxTokens > 0L) "Token ${member.tokensUsed} / ${member.maxTokens}"
                        else "Token ${member.tokensUsed}"
                    } else null
                ).joinToString(" · ")
                if (modelCallsLine.isNotBlank()) {
                    Text(modelCallsLine, fontSize = 10.5.sp, color = inkSub, lineHeight = 15.sp)
                }

                val idLine = member.changeId.ifBlank { member.memberId }
                if (idLine.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.hub_member_id_fmt, idLine),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (member.branch.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.hub_member_branch_fmt, member.branch),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (member.writeScope.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.hub_member_scope_fmt, member.writeScope.joinToString(", ")),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub.copy(alpha = 0.85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!member.artifactRef.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.hub_member_artifact_fmt, member.artifactRef),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun MissionActionButton(
    label: String,
    color: Color,
    filled: Boolean,
    night: Boolean,
    onClick: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val buttonShape = skinTokens.shapes.chip
    val bg = when {
        filled -> color.copy(alpha = if (night) 0.28f else 0.16f)
        else -> color.copy(alpha = if (night) 0.14f else 0.08f)
    }
    val borderColor = when {
        filled -> color.copy(alpha = if (night) 0.56f else 0.45f)
        else -> color.copy(alpha = if (night) 0.36f else 0.28f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(buttonShape)
            .background(bg)
            .border(0.8.dp, borderColor, buttonShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1
        )
    }
}

@Composable
internal fun MissionHaltDialog(
    member: BacklogModels.MissionMemberItem,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val isRetry = member.hasAction("retry_halt")
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        shape = skinTokens.shapes.dialog,
        title = { Text(stringResource(if (isRetry) R.string.hub_halt_dialog_title_retry else R.string.hub_halt_dialog_title), fontFamily = skinTokens.typography.titleFont) },
        text = {
            Text(
                text = stringResource(R.string.hub_halt_dialog_body, member.title),
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(if (isRetry) R.string.hub_halt_confirm_retry else R.string.hub_halt_confirm),
                    color = skinTokens.colors.danger,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}
