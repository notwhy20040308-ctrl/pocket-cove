package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import androidx.compose.ui.unit.Dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private data class HubTileSpec(val title: String, val count: Int, val subLabel: String, val dotColor: Color, val highlight: Boolean, val tab: Int)

/** Symmetrical Home Bento Section for APM Project Hub: Issues, Ideas, and Swarm. */
@Composable
internal fun HomeProjectHubBentoCard(
    summary: BacklogModels.ProjectHubSummary,
    night: Boolean,
    palette: String,
    showArchitecturePill: Boolean = false,
    onOpenArchitecture: () -> Unit = {},
    onOpenTab: (Int) -> Unit
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val hubStamp = skinTokens.colors.accent

    val tiles = listOf(
        HubTileSpec(
            title = stringResource(R.string.hub_page_issues),
            count = summary.openIssues,
            subLabel = when {
                summary.p0Issues > 0 -> stringResource(R.string.hub_home_p0_count, summary.p0Issues)
                summary.activeBatches > 0 -> stringResource(R.string.hub_home_batches_active)
                else -> stringResource(R.string.hub_home_issues_sub)
            },
            dotColor = if (summary.p0Issues > 0) skinTokens.colors.danger else skinTokens.colors.warn,
            highlight = summary.p0Issues > 0,
            tab = 1
        ),
        HubTileSpec(
            title = stringResource(R.string.hub_page_ideas),
            count = summary.activeIdeas,
            subLabel = stringResource(if (summary.activeIdeas > 0) R.string.hub_home_ideas_pending else R.string.hub_home_ideas_sub),
            dotColor = accent,
            highlight = false,
            tab = 2
        ),
        when {
            summary.attentionMembers > 0 -> HubTileSpec(stringResource(R.string.hub_page_swarm), summary.attentionMembers, stringResource(R.string.hub_home_swarm_attention_fmt, summary.attentionMembers), skinTokens.colors.danger, true, 3)
            summary.workingMembers > 0 -> HubTileSpec(stringResource(R.string.hub_page_swarm), summary.workingMembers, stringResource(R.string.hub_home_swarm_working), skinTokens.colors.live, true, 3)
            summary.standbyMembers > 0 -> HubTileSpec(stringResource(R.string.hub_page_swarm), summary.standbyMembers, stringResource(R.string.hub_home_swarm_standby_fmt, summary.standbyMembers), skinTokens.colors.warn, true, 3)
            else -> HubTileSpec(stringResource(R.string.hub_page_swarm), 0, stringResource(R.string.hub_home_swarm_sub), inkSub, false, 3)
        }
    )

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.hub_title), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = inkSub, modifier = Modifier.weight(1f))
            if (showArchitecturePill) {
                HubHeaderPill(
                    label = stringResource(R.string.hub_home_arch),
                    contentDesc = stringResource(R.string.hub_home_cd_open_arch),
                    tokens = skinTokens,
                    accented = true,
                    tint = hubStamp,
                    textColor = hubStamp,
                    onClick = onOpenArchitecture
                )
                Spacer(Modifier.width(6.dp))
            }
            HubHeaderPill(
                label = if (summary.activeBatches > 0) stringResource(R.string.hub_home_batches_fmt, summary.activeBatches) else stringResource(R.string.hub_home_note_cta),
                contentDesc = stringResource(R.string.hub_home_cd_open_hub),
                tokens = skinTokens,
                accented = false,
                tint = accent,
                textColor = inkMain,
                onClick = { onOpenTab(0) }
            )
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            tiles.forEach { t ->
                ProjectHubTile(t, skinTokens, inkMain, inkSub, Modifier.weight(1f).fillMaxHeight()) { onOpenTab(t.tab) }
            }
        }
    }
}

@Composable
private fun HubHeaderPill(
    label: String,
    contentDesc: String,
    tokens: UiSkinTokens,
    accented: Boolean,
    tint: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val pillMod = with(surfaceProvider) {
        Modifier
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.chip,
                active = accented,
                tint = tint,
            )
            .clickable(onClick = onClick)
            .semantics { contentDescription = contentDesc }
            .padding(horizontal = 9.dp, vertical = 4.dp)
    }
    Box(pillMod) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = textColor)
    }
}

@Composable
private fun ProjectHubTile(
    spec: HubTileSpec,
    tokens: UiSkinTokens,
    inkMain: Color,
    inkSub: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val surfaceMod = with(surfaceProvider) {
        modifier.cardSurface(
            tokens = tokens,
            elevated = true,
            accentEdge = if (spec.highlight) spec.dotColor else null,
        )
    }
    val tileDesc = stringResource(R.string.hub_home_cd_tile, spec.title)
    Box(surfaceMod.semantics { contentDescription = tileDesc }.clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 11.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.5.dp).clip(CircleShape).background(spec.dotColor))
                Text(spec.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = inkSub, maxLines = 1)
            }
            Text(spec.count.toString(), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = inkMain)
            Text(
                text = spec.subLabel,
                fontSize = 10.5.sp,
                color = if (spec.highlight) spec.dotColor else inkSub,
                fontWeight = if (spec.highlight) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Compact domain drill-down entry card for Project Hub Overview root (Issues / Ideas / Swarm). */
@Composable
internal fun HubDomainEntryCard(
    title: String,
    count: Int,
    statusLabel: String,
    dotColor: Color,
    valueColor: Color,
    statusColor: Color,
    highlight: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    theme: UiSkinTokens,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val surfaceMod = with(surfaceProvider) {
        if (highlight) {
            modifier.cardSurface(
                tokens = skinTokens,
                elevated = false,
                accentEdge = dotColor,
            )
        } else {
            modifier.groupedContainerSurface(tokens = skinTokens, cornerDp = Dp.Unspecified)
        }
    }
    val domainDesc = stringResource(R.string.hub_cd_open_domain, title)
    Box(surfaceMod.semantics { contentDescription = domainDesc }.clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 10.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                Spacer(Modifier.width(5.dp))
                Text(title, fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = skinTokens.colors.inkSecondary, maxLines = 1, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = skinTokens.colors.inkSecondary.copy(alpha = 0.56f), modifier = Modifier.size(14.dp))
            }
            Text(count.toString(), fontSize = 21.sp, lineHeight = 25.sp, letterSpacing = (-0.4).sp, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1)
            Text(statusLabel, fontSize = 10.5.sp, lineHeight = 14.sp, fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun SectionSyncErrorBanner(
    selectedTab: Int,
    sectionErrors: Map<String, String>,
    loading: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    inkMain: Color,
    inkSub: Color,
    onRetry: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val warnColor = skinTokens.colors.warn
    val issuesLabel = stringResource(R.string.hub_page_issues)
    val ideasLabel = stringResource(R.string.hub_page_ideas)
    val batchesLabel = stringResource(R.string.hub_section_batches)
    val swarmLabel = stringResource(R.string.hub_page_swarm)
    val errors = remember(selectedTab, sectionErrors, issuesLabel, ideasLabel, batchesLabel, swarmLabel) {
        val keys = when (selectedTab) {
            0 -> listOf(BacklogModels.SECTION_ISSUES to issuesLabel, BacklogModels.SECTION_IDEAS to ideasLabel, BacklogModels.SECTION_BATCHES to batchesLabel, BacklogModels.SECTION_MISSIONS to swarmLabel)
            1 -> listOf(BacklogModels.SECTION_ISSUES to issuesLabel, BacklogModels.SECTION_BATCHES to batchesLabel)
            2 -> listOf(BacklogModels.SECTION_IDEAS to ideasLabel)
            else -> listOf(BacklogModels.SECTION_MISSIONS to swarmLabel)
        }
        keys.mapNotNull { (key, label) -> sectionErrors[key]?.takeIf { it.isNotBlank() }?.let { label to it } }
    }
    if (errors.isEmpty()) return
    val distinctReasons = errors.map { it.second }.distinct()
    val sep = stringResource(R.string.hub_sync_error_sep)
    val titleText = if (distinctReasons.size == 1) {
        stringResource(R.string.hub_sync_error_single_fmt, errors.joinToString(sep) { it.first })
    } else {
        stringResource(R.string.hub_sync_error_partial)
    }
    val detailText = if (distinctReasons.size == 1) {
        distinctReasons.first()
    } else {
        errors.map { stringResource(R.string.hub_sync_error_line_fmt, it.first, it.second) }.joinToString("\n")
    }
    val bannerMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = skinTokens,
                elevated = false,
                accentEdge = warnColor,
                shape = skinTokens.shapes.card,
                note = true,
            )
    }
    val retryMod = with(surfaceProvider) {
        Modifier
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = true,
                tint = warnColor,
            )
            .clickable(enabled = !loading, onClick = onRetry)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    }
    Box(modifier = bannerMod) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(titleText, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = warnColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detailText, fontSize = 11.sp, color = inkSub, lineHeight = 15.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = retryMod
            ) { Text(stringResource(if (loading) R.string.hub_syncing else R.string.common_retry), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (loading) inkMain.copy(alpha = 0.6f) else warnColor) }
        }
    }
}

internal data class PendingSettleRequest(val mission: BacklogModels.MissionItem, val memberIds: List<String>?)

@Composable
internal fun MissionSettleDialog(req: PendingSettleRequest, accent: Color, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    val skinTokens = LocalUiSkinTokens.current
    val targets = remember(req) {
        if (req.memberIds.isNullOrEmpty()) {
            req.mission.members.filter { it.state.equals("standby", ignoreCase = true) && it.hasAction("settle") }
                .ifEmpty { req.mission.members.filter { !it.state.equals("ended", ignoreCase = true) } }
        } else {
            val idSet = req.memberIds.toSet()
            req.mission.members.filter { it.memberId in idSet }
        }
    }
    val workerCount = targets.count { it.isCodeWorker() }
    val reviewCount = (targets.size - workerCount).coerceAtLeast(0)
    var archiveSession by remember(req) { mutableStateOf(false) }
    val summaryLine = if (reviewCount > 0) {
        stringResource(R.string.hub_settle_summary_with_review, workerCount, reviewCount)
    } else {
        stringResource(R.string.hub_settle_summary_code_only, workerCount)
    }
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        shape = skinTokens.shapes.dialog,
        title = { Text(stringResource(if (req.memberIds.isNullOrEmpty()) R.string.hub_settle_dialog_title_all else R.string.hub_settle_dialog_title_single), fontFamily = skinTokens.typography.titleFont) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.hub_settle_dialog_body, summaryLine), fontSize = 13.sp, lineHeight = 19.sp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(skinTokens.shapes.input).clickable { archiveSession = !archiveSession }.padding(vertical = 2.dp)
                ) {
                    Checkbox(checked = archiveSession, onCheckedChange = { archiveSession = it })
                    Text(stringResource(R.string.hub_settle_archive_sessions), fontSize = 13.sp, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(archiveSession) }) { Text(stringResource(R.string.hub_settle_confirm), color = accent, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}
