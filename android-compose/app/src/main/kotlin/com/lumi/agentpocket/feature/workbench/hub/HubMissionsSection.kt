package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R

@Composable
internal fun SwarmMonitorTab(
    allMissions: List<BacklogModels.MissionItem>,
    missionSummary: BacklogModels.MissionSummary,
    swarmAlerts: List<BacklogModels.SwarmAlertItem>,
    lastMissionReceipts: Map<String, List<BacklogModels.MissionActionItemResult>>,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit,
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    onInspectAllMembers: (BacklogModels.MissionItem) -> Unit
) {
    val activeMissions = remember(allMissions) { allMissions.filter { !it.isEnded } }
    val endedMissions = remember(allMissions) { allMissions.filter { it.isEnded } }

    var missionFilter by remember { mutableStateOf("active") } // "active" | "all" | "working" | "standby" | "attention" | "ended"
    val expandedMissions = remember { mutableStateMapOf<String, Boolean>() }
    var endedSectionExpanded by remember { mutableStateOf(false) }
    val dismissedAlertIds = remember { mutableStateMapOf<String, Boolean>() }
    val dismissedReceiptSignatures = remember { mutableStateMapOf<String, String>() }

    val workingMissions = remember(allMissions) { BacklogModels.filterMissions(allMissions, "working") }
    val standbyMissions = remember(allMissions) { BacklogModels.filterMissions(allMissions, "standby") }
    val attentionMissions = remember(allMissions) { BacklogModels.filterMissions(allMissions, "attention") }

    fun toggleKpiFilter(target: String) {
        missionFilter = if (missionFilter == target) "active" else target
    }

    fun visibleReceiptItems(missionId: String): List<BacklogModels.MissionActionItemResult> {
        val raw = lastMissionReceipts[missionId].orEmpty()
        if (raw.isEmpty()) return emptyList()
        val sig = raw.joinToString("|") { "${it.memberId}:${it.code}:${it.message}" }
        return if (dismissedReceiptSignatures[missionId] == sig) emptyList() else raw
    }

    fun dismissReceipt(missionId: String) {
        val raw = lastMissionReceipts[missionId].orEmpty()
        if (raw.isNotEmpty()) {
            dismissedReceiptSignatures[missionId] = raw.joinToString("|") { "${it.memberId}:${it.code}:${it.message}" }
        }
    }

    val handleRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit = { mission, memberIds ->
        dismissedReceiptSignatures.remove(mission.missionId)
        onRequestSettle(mission, memberIds)
    }

    val attentionEntries = remember(activeMissions) {
        activeMissions.flatMap { mission ->
            mission.members
                .filter { it.state.equals("attention", ignoreCase = true) }
                .map { mission to it }
        }
    }
    val relevantAlerts = remember(swarmAlerts, activeMissions, attentionEntries, dismissedAlertIds.size) {
        val activeMemberIds = activeMissions.flatMap { m ->
            m.members.flatMap { listOf(it.memberId, it.changeId) }
        }.filter { it.isNotBlank() }.toSet()
        val activeSessions = activeMissions.flatMap { m ->
            m.members.map { it.sessionKey }
        }.filter { it.isNotBlank() }.toSet()
        val coveredByAttention = attentionEntries.flatMap { (_, m) ->
            listOf(m.memberId, m.changeId, m.sessionKey)
        }.filter { it.isNotBlank() }.toSet()

        swarmAlerts.filter { alert ->
            !alert.acked &&
                dismissedAlertIds[alert.alertId] != true &&
                (alert.changeId in activeMemberIds || alert.sessionKey in activeSessions) &&
                alert.changeId !in coveredByAttention &&
                alert.sessionKey !in coveredByAttention
        }
    }

    fun LazyListScope.activeMissionItems(missions: List<BacklogModels.MissionItem>, keyPrefix: String) {
        items(missions, key = { "$keyPrefix:${it.missionId}" }, contentType = { "mission" }) { mission ->
            val expanded = expandedMissions[mission.missionId] ?: true
            MissionCard(
                mission = mission,
                expanded = expanded,
                onToggle = { expandedMissions[mission.missionId] = !expanded },
                receiptItems = visibleReceiptItems(mission.missionId),
                onDismissReceipt = { dismissReceipt(mission.missionId) },
                night = night,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                glassEdge = glassEdge,
                onJumpToSession = onJumpToSession,
                onRequestSettle = handleRequestSettle,
                onRequestHalt = onRequestHalt,
                onInspectAllMembers = onInspectAllMembers
            )
        }
    }

    fun LazyListScope.endedMissionItems() {
        items(endedMissions, key = { "mission_ended:${it.missionId}" }, contentType = { "mission_ended" }) { mission ->
            val expanded = expandedMissions[mission.missionId] ?: false
            EndedMissionCard(
                mission = mission,
                expanded = expanded,
                onToggle = { expandedMissions[mission.missionId] = !expanded },
                night = night,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                glassEdge = glassEdge,
                onJumpToSession = onJumpToSession,
                onRequestSettle = onRequestSettle,
                onRequestHalt = onRequestHalt,
                onInspectAllMembers = onInspectAllMembers
            )
        }
    }

    val listState = rememberLazyListState()
    val palette = LocalThemePalette.current
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val swarmTitle = stringResource(R.string.hub_page_swarm)
    val showRail by remember(listState) {
        derivedStateOf { listState.showOverflowFastScroller(minItems = 3) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(end = if (showRail) 12.dp else 0.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Top 4-Cell Interactive KPI Summary Bar (clickable 4-state filter toggles)
        item(key = "swarm_overview_4cell", contentType = "overview") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ContinuousRoundedRectangle(16.dp))
                    .background(DreamColors.glassInset(night))
                    .border(0.75.dp, glassEdge, ContinuousRoundedRectangle(16.dp))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SwarmKpiFilterCell(
                    label = stringResource(R.string.hub_swarm_kpi_working),
                    value = missionSummary.workingMembers.toString(),
                    color = DreamColors.Live,
                    inkSub = inkSub,
                    selected = missionFilter == "working",
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleKpiFilter("working") }
                )
                SwarmKpiFilterCell(
                    label = stringResource(R.string.hub_swarm_kpi_standby),
                    value = missionSummary.standbyMembers.toString(),
                    color = DreamColors.Warn,
                    inkSub = inkSub,
                    selected = missionFilter == "standby",
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleKpiFilter("standby") }
                )
                SwarmKpiFilterCell(
                    label = stringResource(R.string.hub_swarm_kpi_attention),
                    value = missionSummary.attentionMembers.toString(),
                    color = DreamColors.Danger,
                    inkSub = inkSub,
                    selected = missionFilter == "attention",
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleKpiFilter("attention") }
                )
                SwarmKpiFilterCell(
                    label = stringResource(R.string.hub_swarm_kpi_ended),
                    value = missionSummary.endedMissions.toString(),
                    color = if (missionFilter == "ended") accent else inkSub,
                    inkSub = inkSub,
                    selected = missionFilter == "ended",
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleKpiFilter("ended") }
                )
            }
        }

        // 2. Auto-Collapsing Attention Banner (M-10 §5.1 #3: disappears automatically when 0)
        if (attentionEntries.isNotEmpty() || relevantAlerts.isNotEmpty()) {
            item(key = "swarm_attention_banner", contentType = "attention_banner") {
                val totalCount = attentionEntries.size + relevantAlerts.size
                Surface(
                    shape = ContinuousRoundedRectangle(16.dp),
                    color = DreamColors.Danger.copy(alpha = if (night) 0.16f else 0.09f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.85.dp, DreamColors.Danger.copy(alpha = 0.36f), ContinuousRoundedRectangle(16.dp))
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(DreamColors.Danger))
                            Text(
                                text = stringResource(R.string.hub_swarm_attention_header, totalCount),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DreamColors.Danger,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        attentionEntries.forEachIndexed { idx, (mission, member) ->
                            if (idx > 0) {
                                HorizontalDivider(thickness = 0.6.dp, color = DreamColors.Danger.copy(alpha = 0.22f))
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = member.title,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkMain,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val reasonLabel = localizedMemberStateReason(member.stateReason)
                                    if (reasonLabel.isNotBlank()) {
                                        HubTagPill(reasonLabel, DreamColors.Danger, night)
                                    }
                                }
                                if (!member.headline.isNullOrBlank()) {
                                    Text(
                                        text = member.headline,
                                        fontSize = 11.5.sp,
                                        color = inkSub,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = 16.sp
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Spacer(Modifier.weight(1f))
                                    if (member.sessionKey.isNotBlank()) {
                                        MissionActionButton(
                                            label = stringResource(if (member.hasAction("retry_halt")) R.string.hub_swarm_action_view_session else R.string.hub_swarm_action_handle),
                                            color = DreamColors.Danger,
                                            filled = !member.hasAction("retry_halt"),
                                            night = night,
                                            onClick = { onJumpToSession(member.sessionKey) }
                                        )
                                    }
                                    if (member.hasAction("retry_halt")) {
                                        MissionActionButton(
                                            label = stringResource(R.string.hub_swarm_action_retry_halt),
                                            color = DreamColors.Danger,
                                            filled = false,
                                            night = night,
                                            onClick = { onRequestHalt(mission, member) }
                                        )
                                    }
                                }
                            }
                        }
                        relevantAlerts.forEach { alert ->
                            HorizontalDivider(thickness = 0.6.dp, color = DreamColors.Danger.copy(alpha = 0.22f))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    HubTagPill(localizedSwarmAlertKind(alert.kind), DreamColors.Warn, night)
                                    Text(
                                        text = alert.title,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkMain,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (alert.detail.isNotBlank()) {
                                    Text(alert.detail, fontSize = 11.5.sp, color = inkSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Spacer(Modifier.weight(1f))
                                    if (alert.sessionKey.isNotBlank()) {
                                        MissionActionButton(
                                            label = stringResource(R.string.hub_swarm_action_handle),
                                            color = DreamColors.Warn,
                                            filled = false,
                                            night = night,
                                            onClick = { onJumpToSession(alert.sessionKey) }
                                        )
                                    }
                                    MissionActionButton(
                                        label = stringResource(R.string.hub_swarm_action_ack),
                                        color = inkSub,
                                        filled = false,
                                        night = night,
                                        onClick = { dismissedAlertIds[alert.alertId] = true }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Active / All / 4-State Filter Pills
        item(key = "swarm_filter_pills", contentType = "filters") {
            val filters = listOf(
                "active" to swarmFilterLabel(R.string.hub_swarm_filter_active, activeMissions.size),
                "all" to swarmFilterLabel(R.string.hub_swarm_filter_all, allMissions.size),
                "working" to swarmFilterLabel(R.string.hub_swarm_filter_working, workingMissions.size),
                "standby" to swarmFilterLabel(R.string.hub_swarm_filter_standby, standbyMissions.size),
                "attention" to swarmFilterLabel(R.string.hub_swarm_filter_attention, attentionMissions.size),
                "ended" to swarmFilterLabel(R.string.hub_swarm_filter_ended, endedMissions.size)
            )
            val tokens = rememberAdaptiveSheetTokens(night, LocalThemePalette.current)
            val paper = tokens.paper
            val chipShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filters, key = { it.first }) { (key, label) ->
                    val selected = missionFilter == key
                    val activePillColor = when (key) {
                        "working" -> if (paper) JournalPaper.pine(night) else DreamColors.Live
                        "standby" -> if (paper) JournalPaper.warn(night) else DreamColors.Warn
                        "attention" -> if (paper) JournalPaper.margin(night) else DreamColors.Danger
                        else -> accent
                    }
                    Box(
                        modifier = if (paper) {
                            Modifier
                                .paperStampAction(activePillColor) {
                                    missionFilter = key
                                    if (key == "all") endedSectionExpanded = true
                                }
                                .clip(chipShape)
                                .journalStamp(night = night, tint = activePillColor, selected = selected, cornerRadius = 5.dp)
                                .padding(horizontal = 10.dp, vertical = 5.5.dp)
                        } else {
                            Modifier
                                .clip(chipShape)
                                .background(if (selected) activePillColor else tokens.insetBg)
                                .border(0.75.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                .clickable {
                                    missionFilter = key
                                    if (key == "all") endedSectionExpanded = true
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        }
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = when {
                                paper && selected -> activePillColor
                                paper -> inkMain
                                selected -> Color.White
                                else -> inkMain
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 4. Missions List (Strictly governed by missionFilter; ended section only shown under "all" or "ended")
        if (allMissions.isEmpty()) {
            item(key = "swarm_empty", contentType = "empty") {
                HubEmptyCard(
                    title = stringResource(R.string.hub_swarm_empty_title),
                    subtitle = stringResource(R.string.hub_swarm_empty_subtitle),
                    actionLabel = null,
                    night = night,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    accent = accent,
                    onAction = {}
                )
            }
        } else {
            when (missionFilter) {
                "active" -> {
                    if (activeMissions.isEmpty()) {
                        item(key = "swarm_active_empty", contentType = "empty") {
                            HubEmptyCard(
                                title = stringResource(R.string.hub_swarm_active_empty_title),
                                subtitle = if (endedMissions.isNotEmpty()) {
                                    stringResource(R.string.hub_swarm_active_empty_with_ended, endedMissions.size)
                                } else {
                                    stringResource(R.string.hub_swarm_active_empty_waiting)
                                },
                                actionLabel = if (endedMissions.isNotEmpty()) {
                                    stringResource(R.string.hub_swarm_view_ended_cta, endedMissions.size)
                                } else {
                                    null
                                },
                                night = night,
                                inkMain = inkMain,
                                inkSub = inkSub,
                                accent = accent,
                                onAction = { missionFilter = "ended" }
                            )
                        }
                    } else {
                        activeMissionItems(activeMissions, "mission_active")
                    }
                }
                "all" -> {
                    if (activeMissions.isNotEmpty()) {
                        activeMissionItems(activeMissions, "mission_active")
                    }
                    if (endedMissions.isNotEmpty()) {
                        item(key = "swarm_sec_ended", contentType = "section") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ContinuousRoundedRectangle(10.dp))
                                    .clickable { endedSectionExpanded = !endedSectionExpanded }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (endedSectionExpanded) "▾" else "▸",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = inkSub
                                )
                                Text(
                                    text = stringResource(R.string.hub_swarm_ended_section_fmt, endedMissions.size),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkSub
                                )
                            }
                        }
                        if (endedSectionExpanded) {
                            endedMissionItems()
                        }
                    }
                }
                "ended" -> {
                    if (endedMissions.isEmpty()) {
                        item(key = "swarm_ended_empty", contentType = "empty") {
                            HubEmptyCard(
                                title = stringResource(R.string.hub_swarm_ended_empty_title),
                                subtitle = stringResource(R.string.hub_swarm_ended_empty_subtitle),
                                actionLabel = stringResource(R.string.hub_swarm_back_to_active),
                                night = night,
                                inkMain = inkMain,
                                inkSub = inkSub,
                                accent = accent,
                                onAction = { missionFilter = "active" }
                            )
                        }
                    } else {
                        endedMissionItems()
                    }
                }
                else -> {
                    val filteredMissions = when (missionFilter) {
                        "working" -> workingMissions
                        "standby" -> standbyMissions
                        "attention" -> attentionMissions
                        else -> activeMissions
                    }
                    if (filteredMissions.isEmpty()) {
                        item(key = "swarm_state_empty_$missionFilter", contentType = "empty") {
                            val emptyTitle = when (missionFilter) {
                                "working" -> stringResource(R.string.hub_swarm_empty_working)
                                "standby" -> stringResource(R.string.hub_swarm_empty_standby)
                                "attention" -> stringResource(R.string.hub_swarm_empty_attention)
                                else -> stringResource(R.string.hub_swarm_empty_filtered)
                            }
                            HubEmptyCard(
                                title = emptyTitle,
                                subtitle = stringResource(R.string.hub_swarm_filtered_empty_subtitle),
                                actionLabel = stringResource(R.string.hub_swarm_back_to_active),
                                night = night,
                                inkMain = inkMain,
                                inkSub = inkSub,
                                accent = accent,
                                onAction = { missionFilter = "active" }
                            )
                        }
                    } else {
                        activeMissionItems(filteredMissions, "mission_filtered_$missionFilter")
                    }
                }
            }
        }
    }
    if (showRail) {
        val totalItems = listState.layoutInfo.totalItemsCount.coerceAtLeast(1)
        ListFastScroller(
            rowCount = totalItems,
            description = stringResource(R.string.common_fast_scroll_named, swarmTitle),
            previewAt = { idx ->
                FastScrollPreview("${idx + 1} / $totalItems", swarmTitle)
            },
            listState = listState,
            hasHeaderRow = false,
            paper = tokens.paper,
            night = night,
            palette = palette,
            ink = inkMain,
            secondary = inkSub,
            accent = accent,
            modifier = Modifier.fillMaxSize()
        )
    }
    }
}

@Composable
private fun swarmFilterLabel(@StringRes baseRes: Int, count: Int): String {
    val base = stringResource(baseRes)
    return if (count > 0) stringResource(R.string.hub_swarm_filter_count_fmt, base, count) else base
}

@Composable
private fun SwarmKpiFilterCell(
    label: String,
    value: String,
    color: Color,
    inkSub: Color,
    selected: Boolean,
    night: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(ContinuousRoundedRectangle(12.dp))
            .background(if (selected) color.copy(alpha = if (night) 0.20f else 0.12f) else Color.Transparent)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) color.copy(alpha = if (night) 0.58f else 0.45f) else Color.Transparent,
                shape = ContinuousRoundedRectangle(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 5.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = color)
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) color else inkSub,
            maxLines = 1
        )
    }
}

@Composable
private fun MissionCard(
    mission: BacklogModels.MissionItem,
    expanded: Boolean,
    onToggle: () -> Unit,
    receiptItems: List<BacklogModels.MissionActionItemResult> = emptyList(),
    onDismissReceipt: () -> Unit = {},
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit,
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    onInspectAllMembers: (BacklogModels.MissionItem) -> Unit
) {
    val stateNorm = mission.state.trim().lowercase(java.util.Locale.ROOT)
    val statusColor = when (stateNorm) {
        "attention" -> DreamColors.Danger
        "working" -> DreamColors.Live
        "standby" -> DreamColors.Warn
        else -> inkSub
    }
    val statusTag = when (stateNorm) {
        "attention" -> stringResource(R.string.hub_swarm_status_attention_fmt, mission.counts.attention.coerceAtLeast(1))
        "working" -> stringResource(R.string.hub_swarm_status_working_fmt, mission.counts.working, mission.counts.total)
        "standby" -> stringResource(R.string.hub_swarm_status_standby_fmt, mission.counts.standby, mission.counts.total)
        else -> stringResource(R.string.hub_swarm_status_ended_fmt, mission.counts.total)
    }
    val showSettleAll = mission.canSettleAll && mission.eligibleSettleCount >= 2
    val compactTok = BacklogModels.formatCompactTokens(mission.totalTokens)
    val hasCoord = !mission.coordinatorSessionKey.isNullOrBlank()
    val showHeaderLine2 = hasCoord || compactTok.isNotEmpty() || showSettleAll

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .adaptiveThemeCard(night = night, glassShape = ContinuousRoundedRectangle(18.dp), paperCorner = 6.dp)
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Header Line 1: clickable ONLY for expand/collapse (ZERO raw missionId on main surface!)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(vertical = 2.dp)
            ) {
                Text(
                    text = if (expanded) "▾" else "▸",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkSub
                )
                Text(
                    text = mission.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                HubTagPill(statusTag, statusColor, night)
            }

            // Header Line 2: SEPARATE Row — NEVER propagates click to collapse (M-10 §5.3 #2)
            if (showHeaderLine2) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        val coordKey = mission.coordinatorSessionKey
                        if (!coordKey.isNullOrBlank()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 28.dp)
                                    .clip(ContinuousCapsule)
                                    .background(accent.copy(alpha = if (night) 0.16f else 0.10f))
                                    .border(0.7.dp, accent.copy(alpha = 0.32f), ContinuousCapsule)
                                    .clickable { onJumpToSession(coordKey) }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(stringResource(R.string.hub_swarm_coord_btn), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
                            }
                        }
                        if (compactTok.isNotEmpty()) {
                            Text(
                                text = if (hasCoord) "· $compactTok tok" else "$compactTok tok",
                                fontSize = 11.sp,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (showSettleAll) {
                        MissionActionButton(
                            label = stringResource(R.string.hub_swarm_settle_all),
                            color = accent,
                            filled = true,
                            night = night,
                            onClick = { onRequestSettle(mission, null) }
                        )
                    }
                }
            }

            // Inline dismissible per-member settle failure receipt breakdown (P1-06)
            if (receiptItems.isNotEmpty()) {
                val settleFailedFallback = stringResource(R.string.hub_swarm_settle_failed)
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedRectangle(12.dp))
                        .background(DreamColors.Danger.copy(alpha = if (night) 0.16f else 0.09f))
                        .border(0.75.dp, DreamColors.Danger.copy(alpha = 0.36f), ContinuousRoundedRectangle(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.hub_swarm_receipt_title, receiptItems.size),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = DreamColors.Danger,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.common_collapse),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                            modifier = Modifier
                                .clip(ContinuousCapsule)
                                .clickable(onClick = onDismissReceipt)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    receiptItems.forEach { item ->
                        val who = if (item.title.isNotBlank() && item.memberId.isNotBlank() && item.title != item.memberId) {
                            "${item.title} (${item.memberId})"
                        } else {
                            item.displayLabel()
                        }
                        val reason = item.message.ifBlank { item.code }.ifBlank { settleFailedFallback }
                        Text(
                            text = "• $who: $reason",
                            fontSize = 11.sp,
                            color = inkMain,
                            lineHeight = 15.5.sp
                        )
                    }
                }
            }

            // Members List: windowed & compact-aware for 48+ subagent swarms
            AnimatedVisibility(visible = expanded) {
                MissionMembersPreviewList(
                    mission = mission,
                    night = night,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    accent = accent,
                    glassEdge = glassEdge,
                    onJumpToSession = onJumpToSession,
                    onRequestSettle = onRequestSettle,
                    onRequestHalt = onRequestHalt,
                    onInspectAllMembers = { onInspectAllMembers(mission) }
                )
            }
        }
    }
}

@Composable
private fun EndedMissionCard(
    mission: BacklogModels.MissionItem,
    expanded: Boolean,
    onToggle: () -> Unit,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onJumpToSession: (String) -> Unit,
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    onInspectAllMembers: (BacklogModels.MissionItem) -> Unit
) {
    val compactTok = BacklogModels.formatCompactTokens(mission.totalTokens)
    val endedCountSuffix = stringResource(R.string.hub_swarm_ended_count_fmt, mission.counts.total)
    val metaSuffix = buildString {
        append(endedCountSuffix)
        if (compactTok.isNotEmpty()) append(" · $compactTok tok")
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .adaptiveThemeCard(night = night, glassShape = ContinuousRoundedRectangle(16.dp), paperCorner = 6.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(vertical = 2.dp)
            ) {
                Text("✓", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = inkSub)
                Text(
                    text = mission.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain.copy(alpha = 0.88f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = metaSuffix,
                    fontSize = 11.sp,
                    color = inkSub,
                    maxLines = 1
                )
                Text(
                    text = if (expanded) "▾" else "▸",
                    fontSize = 12.sp,
                    color = inkSub
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val coordKey = mission.coordinatorSessionKey
                    if (!coordKey.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 2.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 28.dp)
                                    .clip(ContinuousCapsule)
                                    .background(accent.copy(alpha = if (night) 0.16f else 0.10f))
                                    .border(0.7.dp, accent.copy(alpha = 0.32f), ContinuousCapsule)
                                    .clickable { onJumpToSession(coordKey) }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(stringResource(R.string.hub_swarm_coord_btn), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
                            }
                        }
                    }
                    MissionMembersPreviewList(
                        mission = mission,
                        night = night,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        glassEdge = glassEdge,
                        onJumpToSession = onJumpToSession,
                        onRequestSettle = onRequestSettle,
                        onRequestHalt = onRequestHalt,
                        onInspectAllMembers = { onInspectAllMembers(mission) }
                    )
                }
            }
        }
    }
}
