package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.components.controls.PocketSwitch
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider

/**
 * Dual-skin Mobile-as-Hub Device Switcher & Management Sheet.
 * Supports 3-layer device identity:
 * - Short slot badge (#1 / custom <=6-char tag shown in top-left capsule)
 * - Human-friendly alias (shown on cards & notifications)
 * - Programmatic unique IDs (hostId + gatewayId)
 */
@Composable
internal fun DeviceHubSheet(
    night: Boolean,
    palette: String,
    activeOnline: Boolean,
    activeRttMs: Long,
    activeRunningCount: Int,
    activePendingCount: Int,
    hostHub: HostHubController,
    onDismiss: () -> Unit,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val provider = LocalUiSurfaceProvider.current
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val cardBg = tokens.colors.cardBg
    val edge = tokens.colors.divider
    val dangerColor = skinTokens.colors.danger
    val liveColor = skinTokens.colors.live
    val warnColor = skinTokens.colors.warn
    val opaqueDialogBg = skinTokens.colors.modalBg.copy(
        alpha = skinTokens.colors.modalBg.alpha.coerceAtLeast(0.96f),
    )

    var editingHost by remember { mutableStateOf<HostEntry?>(null) }
    var deletingHost by remember { mutableStateOf<HostEntry?>(null) }
    val index = hostHub.index

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        entranceTravel = ChatInspectorEntry.Goal.travel
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.device_hub_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain
                    )
                    Text(
                        text = stringResource(R.string.device_hub_subtitle, index.hosts.size),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                }
                val addShape = skinTokens.shapes.chip
                Row(
                    modifier = with(provider) {
                        Modifier
                            .surfaceRole(
                                role = UiSurfaceRole.INSET,
                                tokens = skinTokens,
                                shape = addShape,
                                tint = accent,
                                active = true,
                            )
                            .clickable {
                                onDismiss()
                                hostHub.onOpenScanPair()
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.device_hub_scan_add), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
                }
            }

            index.hosts.forEach { entry ->
                val isActive = entry.hostId == index.active
                val online = if (isActive) activeOnline else entry.online
                val rtt = if (isActive) activeRttMs else entry.lastRttMs
                val runningCount = if (isActive) activeRunningCount else entry.runningCount
                val pendingCount = if (isActive) activePendingCount else entry.pendingCount
                val cardShape = skinTokens.shapes.card
                val borderCol = if (isActive) accent.copy(alpha = 0.72f) else edge

                val onlineLabel = stringResource(if (online) R.string.device_hub_online else R.string.device_hub_offline)
                val runningPart = if (runningCount > 0) stringResource(R.string.device_hub_running_count, runningCount) else ""
                val pendingPart = if (pendingCount > 0) stringResource(R.string.device_hub_pending_count, pendingCount) else ""
                val windowPart = stringResource(R.string.device_hub_window_summary, entry.hotWindowDays, entry.warmWindowDays)
                val statusText = buildString {
                    append(onlineLabel)
                    if (online && rtt > 0L) append(" · ${rtt}ms")
                    append(runningPart)
                    append(pendingPart)
                    append(windowPart)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(if (isActive) accent.copy(alpha = if (night) 0.12f else 0.08f) else cardBg)
                        .border(if (isActive) 1.2.dp else 0.8.dp, borderCol, cardShape)
                        .clickable {
                            if (!isActive) {
                                onDismiss()
                                hostHub.onSelectHost(entry.hostId)
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val badgeShape = skinTokens.shapes.badge
                        Box(
                            modifier = Modifier
                                .clip(badgeShape)
                                .background(
                                    if (isActive) accent else inkSub.copy(alpha = if (night) 0.22f else 0.14f)
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = entry.displayShortBadge(),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isActive) skinTokens.colors.onAccent else inkMain,
                                maxLines = 1
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (online) liveColor else warnColor)
                                )
                                Text(
                                    text = entry.displayTitle(),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isActive) {
                                    Text(
                                        text = stringResource(R.string.groups_current),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent
                                    )
                                }
                            }
                            Text(
                                text = statusText,
                                fontSize = 11.5.sp,
                                color = if (pendingCount > 0) warnColor else inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "ID ${entry.displayUniqueId()}",
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = inkSub.copy(alpha = 0.85f)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(stringResource(R.string.device_hub_live_watch), fontSize = 11.5.sp, color = inkSub)
                            PocketSwitch(
                                checked = entry.liveWatch || isActive,
                                enabled = !isActive,
                                onCheckedChange = { enabled -> hostHub.onToggleLiveWatch(entry.hostId, enabled) },
                                accentColor = accent,
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DeviceHubActionChip(
                            label = stringResource(R.string.device_hub_action_identity),
                            icon = Icons.Rounded.Edit,
                            tint = inkMain,
                            shape = skinTokens.shapes.chip,
                            edge = edge,
                            onClick = { editingHost = entry }
                        )
                        if (isActive) {
                            DeviceHubActionChip(
                                label = stringResource(R.string.device_hub_action_diag),
                                icon = Icons.Rounded.Info,
                                tint = accent,
                                shape = skinTokens.shapes.chip,
                                edge = edge,
                                onClick = {
                                    onDismiss()
                                    hostHub.onOpenDiagnostics()
                                }
                            )
                            DeviceHubActionChip(
                                label = stringResource(R.string.device_hub_action_route),
                                icon = Icons.Rounded.Settings,
                                tint = inkMain,
                                shape = skinTokens.shapes.chip,
                                edge = edge,
                                onClick = {
                                    onDismiss()
                                    hostHub.onOpenConnectionSettings()
                                }
                            )
                        }
                        if (index.hosts.size > 1 && entry.hostId != HostIndex.DEFAULT) {
                            Spacer(Modifier.weight(1f))
                            DeviceHubActionChip(
                                label = stringResource(R.string.device_hub_action_unbind),
                                icon = Icons.Rounded.Delete,
                                tint = dangerColor,
                                shape = skinTokens.shapes.chip,
                                edge = dangerColor.copy(alpha = 0.35f),
                                onClick = { deletingHost = entry }
                            )
                        }
                    }
                }
            }

            if (index.hosts.size >= 2) {
                Text(
                    text = stringResource(R.string.device_hub_long_press_hint),
                    fontSize = 11.5.sp,
                    color = inkSub,
                    modifier = Modifier.padding(top = 2.dp)
                )
            } else {
                Row(
                    modifier = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .surfaceRole(
                                role = UiSurfaceRole.CARD,
                                tokens = skinTokens,
                                shape = null,
                                tint = Color.Unspecified,
                                active = false,
                            )
                            .clickable {
                                onDismiss()
                                hostHub.onOpenScanPair()
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.device_hub_add_second_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain
                        )
                        Text(
                            text = stringResource(R.string.device_hub_add_second_desc),
                            fontSize = 11.5.sp,
                            color = inkSub
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }

    editingHost?.let { target ->
        var shortInput by remember(target.hostId) { mutableStateOf(target.shortLabel) }
        var aliasInput by remember(target.hostId) { mutableStateOf(target.alias) }
        var warmDays by remember(target.hostId) { mutableIntStateOf(target.warmWindowDays) }
        val hotDays = target.hotWindowDays.coerceAtMost(warmDays)
        val gwLabel = target.gatewayId.ifBlank { stringResource(R.string.device_hub_gw_pending) }.take(12)
        LocalizedAlertDialog(
            onDismissRequest = { editingHost = null },
            shape = skinTokens.shapes.dialog,
            containerColor = opaqueDialogBg,
            titleContentColor = inkMain,
            textContentColor = inkMain,
            title = { Text(stringResource(R.string.device_hub_edit_title), fontWeight = FontWeight.Bold, color = inkMain) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = shortInput,
                        onValueChange = { shortInput = HostEntry.sanitizeShortLabel(it) },
                        label = { Text(stringResource(R.string.device_hub_short_label, target.slotNumber)) },
                        placeholder = { Text(stringResource(R.string.device_hub_short_placeholder, target.slotNumber)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = aliasInput,
                        onValueChange = { aliasInput = HostEntry.sanitizeAlias(it) },
                        label = { Text(stringResource(R.string.device_hub_alias_label)) },
                        placeholder = { Text(stringResource(R.string.device_hub_alias_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.device_hub_window_label), fontSize = 12.sp, color = inkSub)
                        listOf(7, 21, 60).forEach { days ->
                            val selected = warmDays == days
                            val chipShape = skinTokens.shapes.chip
                            Box(
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(if (selected) accent else cardBg)
                                    .border(0.8.dp, if (selected) accent else edge, chipShape)
                                    .clickable { warmDays = days }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.device_hub_window_days, days),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) skinTokens.colors.onAccent else inkMain
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.device_hub_unique_id, target.hostId.take(12), gwLabel),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { editingHost = null }) {
                    Text(stringResource(R.string.groups_cancel), color = inkSub)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    hostHub.onUpdateIdentity(target.hostId, shortInput, aliasInput)
                    hostHub.onUpdateSyncWindows(target.hostId, hotDays, warmDays)
                    editingHost = null
                }) {
                    Text(stringResource(R.string.groups_rename), color = accent, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    deletingHost?.let { target ->
        LocalizedAlertDialog(
            onDismissRequest = { deletingHost = null },
            shape = skinTokens.shapes.dialog,
            containerColor = opaqueDialogBg,
            titleContentColor = inkMain,
            textContentColor = inkMain,
            title = { Text(stringResource(R.string.device_hub_unbind_title), fontWeight = FontWeight.Bold, color = inkMain) },
            text = {
                Text(
                    text = stringResource(R.string.device_hub_unbind_body, target.displayShortBadge(), target.displayTitle()),
                    fontSize = 13.sp,
                    color = inkSub
                )
            },
            dismissButton = {
                TextButton(onClick = { deletingHost = null }) {
                    Text(stringResource(R.string.groups_cancel), color = inkSub)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val removeId = target.hostId
                    deletingHost = null
                    onDismiss()
                    hostHub.onRemoveHost(removeId)
                }) {
                    Text(stringResource(R.string.device_hub_unbind_confirm), color = dangerColor, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun DeviceHubActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    shape: Shape,
    edge: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(shape)
            .border(0.75.dp, edge, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.5.dp))
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
    }
}
