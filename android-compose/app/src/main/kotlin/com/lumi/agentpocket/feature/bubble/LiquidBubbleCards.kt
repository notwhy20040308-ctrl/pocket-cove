package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HeroCrystalCard(
    orb: BubbleOrbItem,
    nightMode: Boolean,
    palette: String,
    onOpen: () -> Unit,
    onOpenMilestones: () -> Unit,
    onLongPress: () -> Unit
) {
    val skinTokens = rememberUiSkinTokens(nightMode, palette)
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val dividerColor = skinTokens.colors.divider
    val statusTone = if (orb.activeCount > 0) skinTokens.colors.live else accent

    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = skinTokens,
                    elevated = true,
                    accentEdge = orb.color,
                )
        }
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = with(surfaceProvider) {
                        Modifier.tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = statusTone,
                            selected = false,
                            shape = skinTokens.shapes.badge,
                        )
                    }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(statusTone)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (orb.activeCount > 0) stringResource(R.string.bubble_hero_active_count, orb.activeCount)
                            else stringResource(R.string.bubble_hero_quiet_now),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusTone
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (orb.latestTime.isNotEmpty()) {
                    Text(orb.latestTime, fontSize = 11.5.sp, color = inkSub)
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                PocketRoleTile(roleKey = orb.roleKey, size = 46.dp, nightMode = nightMode)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = orb.title,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (orb.subtitle.isNotBlank() && orb.subtitle != orb.title) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = orb.subtitle,
                            fontSize = 12.sp,
                            color = inkSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(13.dp))

            Surface(
                shape = skinTokens.shapes.input,
                color = skinTokens.colors.insetBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, dividerColor, skinTokens.shapes.input)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Text(stringResource(R.string.bubble_hero_latest_activity), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = rememberPreviewMarkdown(orb.latestSummary.ifBlank { stringResource(R.string.bubble_hero_no_recent_activity) }, nightMode, inkMain),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = inkMain.copy(alpha = 0.90f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (orb.topMilestoneTitle.isNotBlank() && orb.topMilestoneStatus != null) {
                Spacer(Modifier.height(9.dp))
                val st = orb.topMilestoneStatus
                val stCol = if (st.tone == SessionCapabilities.ApmTone.ACTIVE) {
                    skinTokens.colors.live
                } else {
                    skinTokens.colors.platformAccent("apm")
                }
                Box(
                    modifier = with(surfaceProvider) {
                        Modifier
                            .fillMaxWidth()
                            .tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = stCol,
                                selected = false,
                                shape = skinTokens.shapes.input,
                            )
                    }
                        .clickable(onClick = onOpenMilestones)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Text("◆", fontSize = 11.sp, color = stCol)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = orb.topMilestoneTitle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = stCol,
                                    selected = true,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                        ) {
                            Text(
                                text = st.label,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = stCol,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                val milestoneCount = orb.projectGroup?.milestoneCount ?: 0
                val visiblePrefix = if (orb.projectGroup?.partial == true) stringResource(R.string.bubble_hero_visible_prefix) else ""
                val sessionsPart = stringResource(R.string.bubble_hero_session_count, orb.count)
                val milestonesPart = if (milestoneCount > 0) stringResource(R.string.bubble_hero_milestone_suffix, milestoneCount) else ""
                Text(
                    text = visiblePrefix + sessionsPart + milestonesPart,
                    fontSize = 12.sp,
                    color = inkSub,
                    modifier = Modifier.weight(1f)
                )
                Surface(color = accent, shape = skinTokens.shapes.chip) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = stringResource(
                                if (orb.count == 1 && milestoneCount == 0) R.string.bubble_hero_enter_chat
                                else R.string.bubble_hero_view_project
                            ),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = skinTokens.colors.onAccent
                        )
                        Spacer(Modifier.width(3.dp))
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = skinTokens.colors.onAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CrystalSessionMiniRow(
    s: PocketModels.SessionItem,
    hasLocalDraft: Boolean = false,
    nightMode: Boolean,
    palette: String,
    onClick: () -> Unit
) {
    val skinTokens = rememberUiSkinTokens(nightMode, palette)
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary

    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = skinTokens,
                    elevated = false,
                    accentEdge = skinTokens.colors.platformAccent(s.agent),
                )
        }
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)
        ) {
            Box {
                PocketRoleTile(roleKey = s.agent, size = 34.dp, nightMode = nightMode)
                if (s.status == "running" || s.status == "waiting") {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(8.5.dp)
                            .clip(CircleShape)
                            .background(skinTokens.colors.live)
                            .border(1.3.dp, skinTokens.colors.cardBg, CircleShape)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val ts = PocketModels.shortTime(s.updatedAt)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = s.displayTitle,
                        fontSize = 14.sp,
                        lineHeight = 18.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (hasLocalDraft) {
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = skinTokens.colors.warn,
                                    selected = false,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(stringResource(R.string.bubble_badge_draft), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = skinTokens.colors.warn)
                        }
                    }
                    if (!s.writable) {
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = inkSub,
                                    selected = false,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(stringResource(R.string.bubble_badge_readonly), fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = inkSub)
                        }
                    }
                }
                val previewText = if (s.preview.isNotBlank() && s.preview != s.displayTitle) {
                    s.preview
                } else {
                    localizedPlatformName(s.agent)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = rememberPreviewMarkdown(previewText, nightMode, inkMain),
                        fontSize = 12.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (ts.isNotEmpty()) {
                        Text(
                            text = ts,
                            fontSize = 10.5.sp,
                            color = inkSub.copy(alpha = 0.80f),
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            ProjectOverflow(s, nightMode, palette)
        }
    }
}

@Composable
internal fun SessionFrostedRowCard(s: PocketModels.SessionItem, nightMode: Boolean, palette: String, onClick: () -> Unit) {
    val skinTokens = rememberUiSkinTokens(nightMode, palette)
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val displayStatus = SessionDisplayStatusResolver.resolve(status = s.status)
    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PocketRoleTile(roleKey = s.agent, size = 34.dp, nightMode = nightMode)
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = localizedPlatformName(s.agent),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = displayStatus.localizedDirectoryLabel(),
                        fontSize = 11.sp,
                        color = if (s.status == "running") skinTokens.colors.live else inkSub,
                        modifier = Modifier.weight(1f)
                    )
                    Text(PocketModels.shortTime(s.updatedAt), fontSize = 11.sp, color = inkSub)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = s.displayTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (s.preview.isNotBlank() && s.preview != s.displayTitle) {
                    Spacer(Modifier.height(2.dp))
                    Text(rememberPreviewMarkdown(s.preview, nightMode, inkMain), fontSize = 12.sp, color = inkSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            ProjectOverflow(s, nightMode, palette)
        }
    }
}

@Composable
internal fun ProjectFrostedRowCard(g: TimelineModel.ProjectGroup, nightMode: Boolean, palette: String, onClick: () -> Unit) {
    val skinTokens = rememberUiSkinTokens(nightMode, palette)
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PocketRoleTile(roleKey = inferProjectRoleKey(g), size = 34.dp, nightMode = nightMode)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(g.name, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = inkMain)
                Text(
                    text = stringResource(R.string.bubble_hero_session_count, g.sessionCount) +
                        if (g.milestoneCount > 0) stringResource(R.string.bubble_hero_milestone_suffix, g.milestoneCount) else "",
                    fontSize = 12.sp,
                    color = inkSub
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = accent)
        }
    }
}
