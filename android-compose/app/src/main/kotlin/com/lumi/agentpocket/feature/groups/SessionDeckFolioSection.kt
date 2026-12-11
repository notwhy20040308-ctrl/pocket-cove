package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun FolioSection(
    group: SessionGroup,
    rows: List<SessionProjection>,
    deck: DeckActions,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    dividerThickness: Dp,
    dividerColor: Color,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val haptics = LocalHapticFeedback.current
    var expanded by rememberSaveable(group.id) { mutableStateOf(false) }
    var showAllMembers by rememberSaveable(group.id) { mutableStateOf(false) }
    var hideStandby by rememberSaveable(group.id) { mutableStateOf(false) }
    val rail = groupColorAccent(group.colorToken, group.id, !floatingChrome, night)
    val metric = stringResource(R.string.deck_count, group.runningCount, group.totalCount)
    val members = deck.directory.members
    val sorted = remember(rows, group.leadId, members) {
        rows.sortedWith(
            compareByDescending<SessionProjection> { it.id == group.leadId }
                .thenByDescending { members[it.id]?.pending == true }
                .thenByDescending { members[it.id]?.active == true }
                .thenByDescending { it.timestampMs }
        )
    }
    val activeOrPriorityCount = remember(sorted, group.leadId, members) {
        sorted.count { it.id == group.leadId || members[it.id]?.let { m -> m.active || m.pending } == true }
    }
    val hasFoldableStandby = activeOrPriorityCount > 0 && activeOrPriorityCount < sorted.size
    val warnCol = skinTokens.colors.warn
    val liveInk = if (floatingChrome) colors.liveCountInk else skinTokens.colors.live
    val countLabel = stringResource(R.string.groups_sessions_count, group.totalCount)
    val focus = group.focusPreview.ifBlank {
        if (group.pendingCount > 0) stringResource(R.string.deck_pending) else countLabel
    }
    val focusColor = when {
        group.pendingCount > 0 -> warnCol
        group.runningCount > 0 -> liveInk
        else -> tokens.colors.inkSecondary
    }
    val pillShape = skinTokens.shapes.chip
    val idlePillBg = if (floatingChrome) tokens.colors.pillIdleBg else tokens.colors.insetBg

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { expanded = !expanded },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        deck.editGroup(group)
                    }
                )
                .padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                Modifier
                    .size(width = 3.5.dp, height = 30.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(rail)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = group.name,
                        modifier = Modifier.weight(1f, fill = false),
                        color = tokens.colors.inkPrimary,
                        fontSize = 14.sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (group.pinned) {
                        SessionPinIcon(tokens.colors.inkSecondary.copy(alpha = 0.65f), description = null, size = 11.dp)
                    }
                }
                Text(
                    text = rememberPreviewMarkdown(focus, night, focusColor),
                    color = focusColor,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (group.runningCount > 0) {
                SubagentRatioText(
                    counts = SubagentCounts(group.runningCount, group.totalCount),
                    night = night,
                    ink = tokens.colors.inkPrimary,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = metric },
                    paper = !floatingChrome,
                    fontFamily = FontFamily.Monospace
                )
            } else if (group.pendingCount > 0) {
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(warnCol.copy(alpha = if (night) 0.22f else 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(warnCol))
                    Text(
                        text = "${group.totalCount}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = warnCol,
                        style = TabularNumStyle
                    )
                }
            } else {
                Text(
                    text = group.totalCount.toString(),
                    color = tokens.colors.inkSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    style = TabularNumStyle
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }

        if (expanded) {
            val filtered = remember(sorted, hideStandby, hasFoldableStandby, group.leadId, members) {
                if (!hideStandby || !hasFoldableStandby) sorted
                else sorted.filter {
                    it.id == group.leadId || members[it.id]?.let { m -> m.active || m.pending } == true
                }
            }
            if (filtered.isEmpty()) {
                HorizontalDivider(
                    thickness = dividerThickness,
                    color = dividerColor,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
                Text(
                    text = stringResource(R.string.groups_empty_hint),
                    fontSize = 11.5.sp,
                    color = tokens.colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            } else {
                val visibleMembers = if (showAllMembers) filtered else filtered.take(4)
                visibleMembers.forEach { row ->
                    HorizontalDivider(
                        thickness = dividerThickness,
                        color = dividerColor,
                        modifier = Modifier.padding(start = if (floatingChrome) 50.dp else 20.dp, end = 14.dp)
                    )
                    DeckSessionRow(
                        row = row,
                        facts = members[row.id],
                        tagBadge = null,
                        indent = row.id != group.leadId && (row.id in group.workerIds || row.isSecondarySession()),
                        lead = row.id == group.leadId,
                        night = night,
                        palette = palette,
                        tokens = tokens,
                        colors = colors,
                        open = open,
                        archiveSession = archiveSession
                    )
                }
            }
            // Clean inline footer actions inside expanded folio (Show more + Fold standby + Edit group)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (filtered.size > 4) {
                    Text(
                        text = stringResource(if (showAllMembers) R.string.deck_fold else R.string.deck_more_remaining, filtered.size - 4),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        modifier = Modifier
                            .clip(pillShape)
                            .clickable { showAllMembers = !showAllMembers }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                if (hasFoldableStandby) {
                    Text(
                        text = stringResource(if (hideStandby) R.string.deck_show_standby else R.string.deck_fold_standby),
                        fontSize = 11.sp,
                        color = tokens.colors.inkSecondary,
                        modifier = Modifier
                            .clip(pillShape)
                            .background(idlePillBg)
                            .clickable { hideStandby = !hideStandby }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(idlePillBg)
                        .clickable { deck.editGroup(group) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = tokens.colors.inkSecondary, modifier = Modifier.size(12.dp))
                    Text(text = stringResource(R.string.groups_edit), fontSize = 11.sp, color = tokens.colors.inkSecondary)
                }
            }
        }
    }
}
