package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun JournalProjectArchiveSheet(
    group: TimelineModel.ProjectGroup,
    focusAgent: String?,
    state: AgentPocketUiState,
    sessionsForProject: (TimelineModel.ProjectGroup, String?) -> List<PocketModels.SessionItem>,
    onOpenSession: (PocketModels.SessionItem) -> Unit,
    onDismiss: () -> Unit
) {
    val night = state.nightMode
    val palette = state.themePalette
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = night, palette = palette)
    val ink = tokens.colors.inkPrimary
    val inkMuted = tokens.colors.inkSecondary
    val rule = tokens.colors.divider
    val stamp = tokens.colors.accent
    val seal = tokens.colors.sealAccent
    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                PocketRoleTile(roleKey = inferProjectRoleKey(group), size = 30.dp, nightMode = night)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("PROJECT ARCHIVE", fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = seal)
                    Text(group.name, fontSize = 18.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                JournalCloseButton(night = night, onClick = onDismiss)
            }
            if (!group.subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(group.subtitle, fontSize = 12.sp, color = inkMuted)
            }
            Spacer(Modifier.height(10.dp))
            JournalEditorialRule(night = night)
            Spacer(Modifier.height(12.dp))

            val milestones = group.entries.filter { it.optString("kind") == "apm_milestone" || it.optString("agent") == "apm" }
            var expandedMilestoneId by remember(group.id) { mutableStateOf<String?>(null) }
            if (milestones.isNotEmpty()) {
                val apmNodeFallback = stringResource(R.string.home_sheet_apm_node_fallback)
                val noSummaryLabel = stringResource(R.string.home_sheet_no_summary)
                Text(stringResource(R.string.home_sheet_apm_milestones), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = tokens.colors.platformAccent("apm"))
                Spacer(Modifier.height(6.dp))
                milestones.forEachIndexed { idx, m ->
                    val mId = PocketStore.fact(m, "id").ifBlank { "apm-$idx" }
                    val title = PocketModels.cleanSnippet(PocketStore.fact(m, "title").ifBlank { apmNodeFallback }, 46)
                    val summary = PocketModels.cleanMessageText(PocketStore.fact(m, "summary"))
                    val timeStr = PocketModels.shortTime(PocketStore.fact(m, "time"))
                    val stMeta = SessionCapabilities.resolveApmStatus(PocketStore.fact(m, "status"), PocketStore.fact(m, "apmStage"))
                    val accentColor = when (stMeta.tone) {
                        SessionCapabilities.ApmTone.ACTIVE -> tokens.colors.live
                        SessionCapabilities.ApmTone.DELIVERED -> tokens.colors.platformAccent("apm")
                        SessionCapabilities.ApmTone.WAITING -> tokens.colors.warn
                        SessionCapabilities.ApmTone.BLOCKED -> seal
                        SessionCapabilities.ApmTone.NEUTRAL -> inkMuted
                    }
                    val isExpanded = expandedMilestoneId == mId
                    Column(
                        modifier = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .cardSurfaceWithNote(
                                    tokens = tokens,
                                    elevated = false,
                                    accentEdge = accentColor,
                                    shape = RoundedCornerShape(5.dp),
                                    note = stMeta.tone == SessionCapabilities.ApmTone.ACTIVE,
                                )
                                .semantics { contentDescription = "apm_card:${stMeta.label}:$title" }
                                .clickable { expandedMilestoneId = if (isExpanded) null else mId }
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = title,
                                fontSize = 13.sp,
                                color = ink,
                                fontWeight = if (stMeta.tone == SessionCapabilities.ApmTone.ACTIVE) FontWeight.Bold else FontWeight.Medium,
                                maxLines = if (isExpanded) 3 else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = with(provider) {
                                    Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .chipSurfaceWithRadius(tokens = tokens, tint = accentColor, selected = true, cornerRadius = 4.dp)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                }
                            ) {
                                Text(stMeta.label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accentColor)
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(if (isExpanded) "▴" else "▾", fontSize = 11.sp, color = inkMuted)
                        }
                        if (isExpanded) {
                            Spacer(Modifier.height(7.dp))
                            HorizontalDivider(color = rule, thickness = 0.7.dp)
                            Spacer(Modifier.height(7.dp))
                            Text(summary.ifBlank { noSummaryLabel }, fontSize = 12.sp, color = inkMuted, lineHeight = 18.sp)
                            if (timeStr.isNotEmpty()) {
                                Spacer(Modifier.height(5.dp))
                                Text(stringResource(R.string.home_sheet_updated_at, timeStr), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = inkMuted)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            val projChanges = state.sharedChanges.filter { it.projectId.isNotBlank() && it.projectId == group.id }
            if (projChanges.isNotEmpty()) {
                Text(stringResource(R.string.home_sheet_shared_changes), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = stamp)
                Spacer(Modifier.height(6.dp))
                projChanges.forEach { ch ->
                    Column(
                        modifier = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ch.resourceKey, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("r${ch.revision} · ${ch.state}", fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = stamp)
                        }
                        if (ch.facts.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(ch.facts, fontSize = 11.5.sp, color = inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (focusAgent != "apm") {
                val list = sessionsForProject(group, focusAgent)
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 360.dp)
                ) {
                    items(list, key = { it.id }) { s ->
                        Box(
                            modifier = with(provider) {
                                Modifier
                                    .fillMaxWidth()
                                    .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                            }
                        ) {
                            JournalProjectSessionRow(s, s.id in state.draftSessionIds, night) {
                                onDismiss()
                                onOpenSession(s)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun JournalProjectQuickSheet(
    orb: BubbleOrbItem,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit,
    onSelect: (BubbleSatItem) -> Unit
) {
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = night, palette = palette)
    val ink = tokens.colors.inkPrimary
    val inkMuted = tokens.colors.inkSecondary
    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.home_sheet_quick_jump, orb.title), fontSize = 16.5.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.weight(1f))
                JournalCloseButton(night = night, onClick = onDismiss)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                orb.satellites.forEach { sat ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = with(provider) {
                            Modifier
                                .weight(1f)
                                .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                                .clickable { onSelect(sat) }
                                .padding(vertical = 13.dp, horizontal = 8.dp)
                        }
                    ) {
                        PocketRoleTile(roleKey = sat.key, size = 28.dp, nightMode = night)
                        Spacer(Modifier.height(6.dp))
                        Text(sat.label, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = ink)
                        Text(stringResource(R.string.home_sheet_items_count, sat.count), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = inkMuted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun JournalProjectPlatformSheet(
    title: String,
    list: List<PocketModels.SessionItem>,
    state: AgentPocketUiState,
    onDismiss: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit
) {
    val night = state.nightMode
    val palette = state.themePalette
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = night, palette = palette)
    val ink = tokens.colors.inkPrimary
    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(title, fontSize = 16.5.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.weight(1f))
                JournalCloseButton(night = night, onClick = onDismiss)
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.heightIn(max = 360.dp)
            ) {
                items(list, key = { it.id }) { s ->
                    Box(
                        modifier = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                        }
                    ) {
                        JournalProjectSessionRow(s, s.id in state.draftSessionIds, night) {
                            onDismiss()
                            onOpenSession(s)
                        }
                    }
                }
            }
        }
    }
}
