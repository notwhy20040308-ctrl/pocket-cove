package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

@Composable
internal fun JournalProjectFolderSection(
    summary: BacklogModels.ProjectHubSummary,
    night: Boolean,
    palette: String,
    showArchitecture: Boolean,
    onOpenArchitecture: () -> Unit,
    onOpenTab: (Int) -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)
    val swarmCount = summary.attentionMembers + summary.workingMembers + summary.standbyMembers
    val archDesc = stringResource(R.string.home_cd_open_architecture)
    val hubDesc = stringResource(R.string.home_cd_open_project_hub)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PROJECT FOLIO",
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                    color = inkMuted
                )
                Text(
                    text = stringResource(R.string.home_project_hub_title),
                    fontSize = 17.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
            }
            if (showArchitecture) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .journalStamp(night = night, tint = stamp, selected = true, cornerRadius = 4.dp)
                        .semantics { contentDescription = archDesc }
                        .clickable(onClick = onOpenArchitecture)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_project_hub_arch),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = stamp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .journalStamp(night = night, tint = seal, selected = false, cornerRadius = 4.dp)
                    .semantics { contentDescription = hubDesc }
                    .clickable { onOpenTab(0) }
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (summary.activeBatches > 0) {
                        stringResource(R.string.home_project_hub_batches, summary.activeBatches)
                    } else {
                        stringResource(R.string.home_project_hub_quick_note)
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = seal,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            JournalFolderIndexCard(
                tabTag = "ISSUES",
                title = stringResource(R.string.home_project_hub_issues),
                count = summary.openIssues,
                sub = when {
                    summary.p0Issues > 0 -> stringResource(R.string.home_project_hub_p0_count, summary.p0Issues)
                    summary.activeBatches > 0 -> stringResource(R.string.home_project_hub_batches_active)
                    else -> stringResource(R.string.home_project_hub_issues_sub)
                },
                stripeColor = if (summary.p0Issues > 0) JournalPaper.margin(night) else seal,
                night = night,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onOpenTab(1) }
            )
            JournalFolderIndexCard(
                tabTag = "IDEAS",
                title = stringResource(R.string.home_project_hub_ideas),
                count = summary.activeIdeas,
                sub = stringResource(
                    if (summary.activeIdeas > 0) R.string.home_project_hub_ideas_pending
                    else R.string.home_project_hub_ideas_sub
                ),
                stripeColor = stamp,
                night = night,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onOpenTab(2) }
            )
            JournalFolderIndexCard(
                tabTag = "SWARM",
                title = stringResource(R.string.home_project_hub_swarm),
                count = swarmCount,
                sub = when {
                    summary.attentionMembers > 0 -> stringResource(R.string.home_project_hub_attention_count, summary.attentionMembers)
                    summary.workingMembers > 0 -> stringResource(R.string.home_project_hub_working_count, summary.workingMembers)
                    else -> stringResource(R.string.home_project_hub_swarm_sub)
                },
                stripeColor = if (summary.attentionMembers > 0) JournalPaper.warn(night) else JournalPaper.platformInk("antigravity", night),
                night = night,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onOpenTab(3) }
            )
        }
    }
}

@Composable
private fun JournalFolderIndexCard(
    tabTag: String,
    title: String,
    count: Int,
    sub: String,
    stripeColor: Color,
    night: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val cardDesc = stringResource(R.string.home_cd_project_hub_card, title)
    Column(
        modifier = modifier
            .journalCard(night = night, cornerRadius = 5.dp)
            .semantics { contentDescription = cardDesc }
            .clickable(onClick = onClick)
    ) {
        // Folder-tab colored binding edge along top
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(stripeColor)
        )
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = tabTag,
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                color = stripeColor
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = count.toString(),
                    fontSize = 21.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
                Text(
                    text = title,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
            Text(
                text = sub,
                fontSize = 10.sp,
                color = inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
