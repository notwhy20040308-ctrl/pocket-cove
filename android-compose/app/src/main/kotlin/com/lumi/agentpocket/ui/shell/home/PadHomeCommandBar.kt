package com.lumi.agentpocket

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lumi.agentpocket.ui.contract.extension.ExtensionHomeEntry
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun PadHomeCommandBar(
    directorySlice: StateFlow<DirectorySlice>,
    modalsHubSlice: StateFlow<ModalsHubSlice>,
    effectiveHubEnabled: Boolean,
    searchQuery: String,
    searchFocusRequester: FocusRequester,
    embeddedInModal: Boolean,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onCreateSession: () -> Unit,
    onOpenTopology: (() -> Unit)?,
    onOpenProjectHub: () -> Unit,
    onToggleNightMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissModal: (() -> Unit)?,
    onOpenArchitecture: () -> Unit = {},
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val hostHub = LocalHostHubController.current
    val extensionHost = LocalPocketExtensionHost.current
    val extensionCommandEntries = remember(extensionHost) {
        extensionHost?.homeEntries.orEmpty().filter { it.showInPadCommandBar }
    }
    val activeHost = hostHub.index.activeEntry()
    val hostDesc = stringResource(R.string.pad_shell_home_switch_host)
    val refreshDesc = stringResource(R.string.pad_shell_home_refresh)
    val clearDesc = stringResource(R.string.pad_shell_nav_clear_search)
    val newDesc = stringResource(R.string.pad_shell_nav_new_session)
    val hubDesc = stringResource(R.string.pad_shell_nav_hub)
    val archLabel = stringResource(R.string.hub_home_arch)
    val archDesc = stringResource(R.string.hub_home_cd_open_arch)
    val themeDesc = stringResource(R.string.pad_shell_nav_theme_toggle)
    val settingsDesc = stringResource(R.string.pad_shell_nav_settings)
    val closeDesc = stringResource(R.string.pad_cmd_close_modal)
    val archEnabledFlow = remember(modalsHubSlice) {
        modalsHubSlice.map { it.architecture.developerEnabled }.distinctUntilChanged()
    }
    val showArchitecture by archEnabledFlow.collectAsStateWithLifecycle(
        initialValue = modalsHubSlice.value.architecture.developerEnabled
    )

    val islandHeight = 42.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = if (embeddedInModal) 16.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Host selector floating CHROME glass island (real 16dp curved-bezel SDF lens + Fresnel rim)
        val hostIslandMod = with(surfaceProvider) {
            Modifier.floatingOverlaySurface(
                tokens = tokens,
                tint = Color.Unspecified,
                shape = tokens.shapes.island,
            )
        }
        Row(
            modifier = Modifier
                .height(islandHeight)
                .then(hostIslandMod)
                .semantics { contentDescription = hostDesc }
                .clickable(role = Role.Button) { hostHub.onOpenDeviceHub() }
                .padding(start = 8.dp, end = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val context = LocalContext.current
            val appIconBitmap = remember(context) {
                ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                    ?.toBitmap(width = 96, height = 96)
                    ?.asImageBitmap()
            }
            if (appIconBitmap != null) {
                Image(
                    bitmap = appIconBitmap,
                    contentDescription = stringResource(R.string.app_name),
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(7.dp)),
                )
            }
            Box(
                modifier = Modifier
                    .clip(tokens.shapes.badge)
                    .background(tokens.colors.softTint(tokens.colors.accent))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                Text(
                    text = activeHost.displayShortBadge(),
                    color = tokens.colors.accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = tokens.typography.metaFont,
                    maxLines = 1,
                )
            }
            Text(
                text = activeHost.displayTitle(),
                color = tokens.colors.inkPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = tokens.typography.titleFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Search floating CHROME glass island
        val searchIslandMod = with(surfaceProvider) {
            Modifier.floatingOverlaySurface(
                tokens = tokens,
                tint = if (searchQuery.isNotEmpty()) tokens.colors.accent else Color.Unspecified,
                shape = tokens.shapes.island,
            )
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 460.dp)
                .height(islandHeight)
                .then(searchIslandMod)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pad_shell_home_search_hint),
                        color = tokens.colors.inkSecondary.copy(alpha = 0.78f),
                        fontSize = 12.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = tokens.colors.inkPrimary,
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.bodyFont,
                    ),
                    cursorBrush = SolidColor(tokens.colors.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocusRequester),
                )
            }
            if (searchQuery.isNotEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = clearDesc }
                        .clickable(role = Role.Button) { onSearchChange("") },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = tokens.colors.inkSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        PadHomeConnectionBadge(directorySlice = directorySlice)

        // New Session pill
        Row(
            modifier = Modifier
                .height(islandHeight)
                .clip(tokens.shapes.island)
                .background(tokens.colors.accent)
                .semantics { contentDescription = newDesc }
                .clickable(role = Role.Button, onClick = onCreateSession)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = tokens.colors.onAccent,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = stringResource(R.string.pad_home_new_session),
                color = tokens.colors.onAccent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = tokens.typography.metaFont,
                maxLines = 1,
            )
        }

        // Grouped Workspace Tools floating CHROME liquid-glass island (matches Chat screen's floating islands)
        val hasWorkspaceTools = onOpenTopology != null || effectiveHubEnabled || showArchitecture
        if (hasWorkspaceTools || extensionCommandEntries.isNotEmpty()) {
            val toolsIslandMod = with(surfaceProvider) {
                Modifier.floatingOverlaySurface(
                    tokens = tokens,
                    tint = Color.Unspecified,
                    shape = tokens.shapes.island,
                )
            }
            Row(
                modifier = Modifier
                    .height(islandHeight)
                    .then(toolsIslandMod)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (onOpenTopology != null) {
                    val topoLabel = stringResource(R.string.pad_cmd_topology)
                    PadHomeIslandIconAction(
                        inkColor = tokens.colors.inkPrimary,
                        contentDesc = topoLabel,
                        onClick = onOpenTopology,
                    ) { tint ->
                        PadTopologyGraphGlyph(tint = tint, size = 18.dp)
                    }
                }

                if (effectiveHubEnabled) {
                    PadHomeIslandIconAction(
                        inkColor = tokens.colors.inkPrimary,
                        contentDesc = hubDesc,
                        onClick = onOpenProjectHub,
                    ) { tint ->
                        ProjectPerspectiveIcon(tint = tint, size = 18.dp)
                    }
                }

                if (showArchitecture) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(30.dp)
                            .clip(tokens.shapes.chip)
                            .background(tokens.colors.softTint(tokens.colors.accent))
                            .semantics { contentDescription = archDesc }
                            .clickable(role = Role.Button, onClick = onOpenArchitecture)
                            .padding(horizontal = 10.dp),
                    ) {
                        Text(
                            text = archLabel,
                            color = tokens.colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = tokens.typography.metaFont,
                            maxLines = 1,
                        )
                    }
                }

                if (hasWorkspaceTools && extensionCommandEntries.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .size(width = 1.dp, height = 16.dp)
                            .background(tokens.colors.divider.copy(alpha = 0.55f)),
                    )
                }

                extensionCommandEntries.forEach { entry ->
                    PadHomeExtensionActionButton(
                        entry = entry,
                        tokens = tokens,
                        onBeforeOpen = if (embeddedInModal) onDismissModal else null,
                    )
                }
            }
        }

        // Grouped System Controls floating CHROME liquid-glass island
        val systemIslandMod = with(surfaceProvider) {
            Modifier.floatingOverlaySurface(
                tokens = tokens,
                tint = Color.Unspecified,
                shape = tokens.shapes.island,
            )
        }
        Row(
            modifier = Modifier
                .height(islandHeight)
                .then(systemIslandMod)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            PadHomeIslandIconAction(
                inkColor = tokens.colors.inkPrimary,
                contentDesc = refreshDesc,
                onClick = onRefresh,
            ) { tint ->
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (!embeddedInModal) {
                PadHomeIslandIconAction(
                    inkColor = tokens.colors.inkPrimary,
                    contentDesc = themeDesc,
                    onClick = onToggleNightMode,
                ) { tint ->
                    DayNightLineIcon(nightMode = tokens.night, tint = tint, size = 18.dp)
                }
                PadHomeIslandIconAction(
                    inkColor = tokens.colors.inkPrimary,
                    contentDesc = settingsDesc,
                    onClick = onOpenSettings,
                ) { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else if (onDismissModal != null) {
                PadHomeIslandIconAction(
                    inkColor = tokens.colors.inkPrimary,
                    contentDesc = closeDesc,
                    onClick = onDismissModal,
                ) { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PadHomeExtensionActionButton(
    entry: ExtensionHomeEntry,
    tokens: UiSkinTokens,
    onBeforeOpen: (() -> Unit)?,
) {
    val badgeCount by entry.badgeCount.collectAsStateWithLifecycle()
    val contentDesc = stringResource(entry.labelRes)
    Box(contentAlignment = Alignment.Center) {
        PadHomeIslandIconAction(
            inkColor = tokens.colors.inkPrimary,
            contentDesc = contentDesc,
            onClick = {
                onBeforeOpen?.invoke()
                entry.open()
            },
        ) { tint ->
            entry.Icon(tint = tint, size = 18.dp)
        }
        if (badgeCount > 0) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 1.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.accent)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text(
                    text = badgeCount.coerceAtMost(99).toString(),
                    color = tokens.colors.onAccent,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    style = TabularNumStyle,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PadHomeIslandIconAction(
    inkColor: Color,
    contentDesc: String,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .semantics { contentDescription = contentDesc }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        icon(inkColor)
    }
}

@Composable
private fun PadHomeConnectionBadge(directorySlice: StateFlow<DirectorySlice>) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val connFlow = remember(directorySlice) {
        directorySlice.map { it.connMeta to it.rttMs }.distinctUntilChanged()
    }
    val (connMeta, rttMs) = connFlow.collectAsStateWithLifecycle(
        initialValue = directorySlice.value.connMeta to directorySlice.value.rttMs
    ).value

    val statusColor = when {
        !connMeta.online -> tokens.colors.inkSecondary
        connMeta.stale -> tokens.colors.warn
        else -> tokens.colors.connectedAccent
    }
    val statusText = when {
        !connMeta.online -> stringResource(R.string.pad_shell_home_offline)
        connMeta.stale -> stringResource(R.string.pad_shell_home_stale)
        else -> stringResource(R.string.pad_shell_home_online)
    }
    val islandMod = with(surfaceProvider) {
        Modifier.floatingOverlaySurface(
            tokens = tokens,
            tint = Color.Unspecified,
            shape = tokens.shapes.island,
        )
    }

    Row(
        modifier = Modifier
            .height(42.dp)
            .then(islandMod)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(statusColor),
        )
        Text(
            text = statusText,
            color = tokens.colors.inkPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = tokens.typography.metaFont,
            maxLines = 1,
        )
        if (connMeta.online && rttMs > 0L) {
            Text(
                text = stringResource(R.string.pad_shell_home_rtt, rttMs),
                color = tokens.colors.inkSecondary,
                fontSize = 11.sp,
                fontFamily = tokens.typography.metaFont,
                style = TabularNumStyle,
                maxLines = 1,
            )
        }
    }
}
