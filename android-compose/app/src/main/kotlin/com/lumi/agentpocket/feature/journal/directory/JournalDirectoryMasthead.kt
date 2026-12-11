package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun JournalEditorialMasthead(
    fixtureScenario: WorkbenchModels.FixtureScenario,
    offline: Boolean,
    rttMs: Long,
    hasAvailableUpdate: Boolean,
    night: Boolean,
    palette: String,
    notificationsReady: Boolean = false,
    onOpenTelemetry: () -> Unit,
    onOpenCreateSession: () -> Unit,
    onToggleNotifications: () -> Unit = {},
    onToggleNight: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleSearch: () -> Unit = {},
    searchActive: Boolean = false,
    offlineDemoMode: Boolean = false
) {
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = remember(activeTokens, provider, night, palette) {
        if (activeTokens.night == night && activeTokens.palette == palette) activeTokens
        else provider.resolveTokens(night = night, palette = palette)
    }
    val ink = tokens.colors.inkPrimary
    val inkMuted = tokens.colors.inkSecondary
    val stamp = tokens.colors.accent
    val seal = tokens.colors.sealAccent
    val locale = Locale.getDefault()
    val dateStamp = remember(locale) {
        SimpleDateFormat("MM·dd EEE", locale).format(Date()).uppercase(locale)
    }
    val dotCol = when {
        offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> stamp
        !offline -> tokens.colors.live
        else -> tokens.colors.warn
    }
    val statusWord = when {
        offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> stringResource(R.string.home_status_demo)
        offline -> stringResource(R.string.status_offline)
        rttMs > 0 -> "${rttMs}ms"
        else -> stringResource(R.string.status_online)
    }
    val linkStatusDesc = stringResource(R.string.home_cd_link_status)
    val hostHub = LocalHostHubController.current
    val haptic = LocalHapticFeedback.current
    val activeHost = hostHub.index.activeEntry()
    val showHostSlot = hostHub.wired && (hostHub.index.hosts.size > 1 || activeHost.shortLabel.isNotBlank())
    val slotBadgeText = activeHost.displayShortBadge()
    val otherAttention = if (hostHub.wired) hostHub.index.otherHostsAttentionCount() else 0
    val otherPending = if (hostHub.wired) hostHub.index.otherHostsPendingCount() else 0
    val onMastheadClick: () -> Unit = {
        if (hostHub.wired) hostHub.onOpenDeviceHub() else onOpenTelemetry()
    }
    val onMastheadLongClick: (() -> Unit)? = if (hostHub.wired && hostHub.index.hosts.size >= 2) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            hostHub.onQuickSwitchHost()
        }
    } else null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 14.dp, top = 10.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MastheadIdentityWithHost(night, palette, Modifier.weight(1f)) {
            @OptIn(ExperimentalFoundationApi::class)
            Column(
                modifier = Modifier
                    .semantics { contentDescription = linkStatusDesc }
                    .combinedClickable(onClick = onMastheadClick, onLongClick = onMastheadLongClick)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(dotCol))
                    Text(
                        text = "$dateStamp · $statusWord",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp,
                        color = if (offline) tokens.colors.warn else inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (showHostSlot) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(stamp.copy(alpha = if (night) 0.24f else 0.14f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = slotBadgeText,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = stamp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (otherAttention > 0) {
                        Box(
                            modifier = Modifier
                                .size(5.5.dp)
                                .clip(CircleShape)
                                .background(if (otherPending > 0) tokens.colors.warn else stamp)
                        )
                    }
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    fontSize = 21.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    color = ink,
                    maxLines = 1
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            JournalMastheadAction(desc = stringResource(R.string.home_cd_search_sessions), night = night, onClick = onToggleSearch) {
                Icon(Icons.Rounded.Search, null, tint = if (searchActive) stamp else ink, modifier = Modifier.size(16.dp))
            }
            JournalMastheadAction(desc = stringResource(R.string.home_cd_new_session), night = night, onClick = onOpenCreateSession) {
                Icon(Icons.Rounded.Add, null, tint = seal, modifier = Modifier.size(17.dp))
            }
            JournalMastheadAction(desc = stringResource(R.string.home_cd_toggle_theme), night = night, onClick = onToggleNight) {
                DayNightLineIcon(nightMode = night, tint = ink, size = 15.dp)
            }
            Box {
                JournalMastheadAction(desc = stringResource(R.string.common_settings), night = night, onClick = onOpenSettings) {
                    Icon(Icons.Rounded.Settings, null, tint = inkMuted, modifier = Modifier.size(15.5.dp))
                }
                if (hasAvailableUpdate) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-1).dp, y = 1.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(seal)
                            .border(1.dp, tokens.colors.canvasBg, CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalMastheadAction(
    desc: String,
    night: Boolean,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(5.dp))
            .journalIconButton(night = night, cornerRadius = 5.dp)
            .semantics { contentDescription = desc }
            .clickable(onClick = onClick),
        content = content
    )
}
