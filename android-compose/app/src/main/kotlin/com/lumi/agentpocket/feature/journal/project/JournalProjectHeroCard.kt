package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun JournalProjectHeroCard(
    orb: BubbleOrbItem,
    night: Boolean,
    palette: String,
    onOpen: () -> Unit,
    onOpenMilestones: () -> Unit,
    onLongPress: () -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)
    val isLive = orb.activeCount > 0
    val stripeColor = if (isLive) JournalPaper.pine(night) else stamp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 6.dp, accentEdge = if (isLive) JournalPaper.pine(night) else null)
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
    ) {
        // Folio top binding stripe
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(stripeColor)
        )
        Column(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .paperStateInk(orb.id, isLive, stripeColor)
                        .clip(RoundedCornerShape(4.dp))
                        .journalStamp(night = night, tint = if (isLive) JournalPaper.pine(night) else inkMuted, selected = isLive, cornerRadius = 4.dp)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(5.5.dp).clip(CircleShape).background(if (isLive) JournalPaper.pine(night) else inkMuted))
                        Text(
                            text = if (isLive) {
                                stringResource(R.string.home_hero_live_badge, orb.activeCount)
                            } else {
                                stringResource(R.string.home_hero_archive_badge)
                            },
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isLive) JournalPaper.pine(night) else inkMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (orb.latestTime.isNotEmpty()) {
                    Text(
                        text = orb.latestTime,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkMuted
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PocketRoleTile(roleKey = orb.roleKey, size = 34.dp, nightMode = night)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = orb.title,
                        fontSize = 20.sp,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (orb.subtitle.isNotBlank() && orb.subtitle != orb.title) {
                        Text(
                            text = orb.subtitle,
                            fontSize = 11.5.sp,
                            color = inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Kraft sticky-note latest update quote block
            if (orb.latestSummary.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(JournalPaper.note(night).copy(alpha = if (night) 0.72f else 0.65f))
                        .drawBehind {
                            drawRect(color = seal, size = Size(3.dp.toPx(), size.height))
                        }
                        .border(0.75.dp, JournalPaper.noteEdge(night).copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                        .padding(start = 12.dp, end = 11.dp, top = 9.dp, bottom = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_hero_latest_note),
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = seal
                    )
                    Text(
                        text = rememberPreviewMarkdown(orb.latestSummary, night, ink),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Optional APM Milestone index strip
            if (orb.topMilestoneTitle.isNotBlank()) {
                val stMeta = orb.topMilestoneStatus
                val msColor = when (stMeta?.tone) {
                    SessionCapabilities.ApmTone.ACTIVE -> JournalPaper.pine(night)
                    SessionCapabilities.ApmTone.DELIVERED -> JournalPaper.platformInk("apm", night)
                    SessionCapabilities.ApmTone.WAITING -> JournalPaper.warn(night)
                    SessionCapabilities.ApmTone.BLOCKED -> JournalPaper.margin(night)
                    else -> stamp
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(JournalPaper.inset(night).copy(alpha = 0.65f))
                        .border(0.75.dp, rule, RoundedCornerShape(4.dp))
                        .clickable(onClick = onOpenMilestones)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text("◆", fontSize = 10.sp, color = msColor)
                    Text(
                        text = orb.topMilestoneTitle,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (stMeta != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .journalStamp(night = night, tint = msColor, selected = true, cornerRadius = 3.dp)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(stMeta.label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = msColor)
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.65.dp, color = rule)

            // Bottom footer: count ledger + vermilion seal action button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                val milestoneCount = orb.projectGroup?.milestoneCount ?: 0
                val sessionsLabel = if (orb.projectGroup?.partial == true) {
                    stringResource(R.string.home_hero_visible_sessions_count, orb.count)
                } else {
                    stringResource(R.string.home_hero_sessions_count, orb.count)
                }
                val milestonesSuffix = if (milestoneCount > 0) {
                    stringResource(R.string.home_hero_milestones_suffix, milestoneCount)
                } else ""
                Text(
                    text = sessionsLabel + milestonesSuffix,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(seal)
                        .clickable(onClick = onOpen)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (orb.count == 1 && milestoneCount == 0) R.string.home_hero_open_chat
                            else R.string.home_hero_view_project
                        ),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = JournalPaper.onSeal(night),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
