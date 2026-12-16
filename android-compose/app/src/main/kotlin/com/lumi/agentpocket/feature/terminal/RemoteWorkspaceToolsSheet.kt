package com.lumi.agentpocket

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class WorkspaceToolsTab {
    AllowedDirectories,
    IndependentTerminal,
}

/**
 * Single-component dual-skin Remote Workspace Tools Sheet (ISS-410 B3).
 *
 * Uses exclusively [LocalUiSurfaceProvider] and [UiSkinTokens] with zero skin branching:
 * - Allowed Directories tab: paired-phone read-only file browser independent of delegation grants.
 * - Independent Terminal tab: multi-tab / tablet dual-pane terminal session workspace with
 *   T07 input isolation, non-replay disconnect handling, and managed task reconciliation.
 */
@Composable
internal fun RemoteWorkspaceToolsSheet(
    entry: HostEntry,
    maintenanceStatus: DeviceMaintenanceStatus,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val provider = LocalUiSurfaceProvider.current
    val appContext = LocalContext.current.applicationContext
    val isTabletWidth = LocalConfiguration.current.screenWidthDp >= 720

    var activeTab by remember(entry.hostId) { mutableStateOf(WorkspaceToolsTab.AllowedDirectories) }
    var rootsLoading by remember(entry.hostId) { mutableStateOf(true) }
    var rootsError by remember(entry.hostId) { mutableStateOf<String?>(null) }
    var rootsResponse by remember(entry.hostId) { mutableStateOf<RemoteFileRootsResponse?>(null) }
    var selectedRootId by remember(entry.hostId) { mutableStateOf("") }
    var currentRelPath by remember(entry.hostId) { mutableStateOf("") }
    var listingLoading by remember(entry.hostId) { mutableStateOf(false) }
    var listingError by remember(entry.hostId) { mutableStateOf<String?>(null) }
    var listing by remember(entry.hostId) { mutableStateOf<RemoteDirectoryListing?>(null) }
    var previewLoading by remember(entry.hostId) { mutableStateOf(false) }
    var previewError by remember(entry.hostId) { mutableStateOf<String?>(null) }
    var preview by remember(entry.hostId) { mutableStateOf<RemoteFilePreview?>(null) }
    var reloadNonce by remember(entry.hostId) { mutableIntStateOf(0) }

    var terminalState by remember(entry.hostId, maintenanceStatus) {
        mutableStateOf(
            TerminalTabSessionManager.createInitialWorkspace(
                host = entry,
                maintenance = maintenanceStatus,
                dualPane = isTabletWidth,
                nativeSshBound = false,
            ),
        )
    }

    val browserClient = remember(appContext, entry.hostId, entry.gatewayId) {
        RemoteDirectoryBrowserClient.forHost(appContext, entry)
    }

    LaunchedEffect(entry.hostId, reloadNonce) {
        rootsLoading = true
        rootsError = null
        preview = null
        previewError = null
        try {
            val loaded = withContext(Dispatchers.IO) { browserClient.fetchRoots() }
            rootsResponse = loaded
            val validSelection = loaded.roots.firstOrNull { it.id == selectedRootId }?.id
                ?: loaded.roots.firstOrNull()?.id.orEmpty()
            selectedRootId = validSelection
            if (validSelection.isEmpty()) {
                listing = null
                currentRelPath = ""
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rootsError = e.message?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.workspace_files_load_failed)
        } finally {
            rootsLoading = false
        }
    }

    LaunchedEffect(entry.hostId, selectedRootId, currentRelPath, reloadNonce) {
        if (selectedRootId.isBlank()) {
            listing = null
            listingLoading = false
            return@LaunchedEffect
        }
        listingLoading = true
        listingError = null
        try {
            listing = withContext(Dispatchers.IO) {
                browserClient.fetchListing(selectedRootId, currentRelPath)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listingError = e.message?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.workspace_files_load_failed)
        } finally {
            listingLoading = false
        }
    }

    var previewRequestPath by remember(entry.hostId) { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedRootId, previewRequestPath) {
        val targetPath = previewRequestPath ?: return@LaunchedEffect
        if (selectedRootId.isBlank()) return@LaunchedEffect
        previewLoading = true
        previewError = null
        try {
            preview = withContext(Dispatchers.IO) {
                browserClient.fetchPreview(selectedRootId, targetPath)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            preview = null
            previewError = e.message?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.workspace_files_preview_failed)
        } finally {
            previewLoading = false
        }
    }

    val interceptBack = activeTab == WorkspaceToolsTab.AllowedDirectories &&
        (preview != null || previewRequestPath != null || currentRelPath.isNotEmpty())

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        interceptBackPress = interceptBack,
        onBackPress = if (interceptBack) {
            {
                when {
                    preview != null || previewRequestPath != null -> {
                        preview = null
                        previewRequestPath = null
                        previewError = null
                    }
                    currentRelPath.isNotEmpty() -> {
                        currentRelPath = RemoteDirectoryPath.parentRelativePath(currentRelPath)
                    }
                }
            }
        } else {
            null
        },
        night = night,
        palette = palette,
        entranceTravel = ChatInspectorEntry.Goal.travel,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PocketSurface(
                    role = UiSurfaceRole.INSET,
                    shape = tokens.shapes.badge,
                    tint = tokens.colors.accent,
                    active = true,
                ) {
                    Text(
                        text = entry.displayShortBadge(),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.workspace_tools_title, entry.displayTitle()),
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "ID ${entry.displayUniqueId()}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.colors.inkSecondary,
                        maxLines = 1,
                    )
                }
                AdaptiveSheetCloseButton(
                    night = night,
                    inkMain = tokens.colors.inkPrimary,
                    onClick = onDismiss,
                )
            }

            // Segmented Tab Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WorkspaceTabPill(
                    label = stringResource(R.string.workspace_tools_tab_files),
                    selected = activeTab == WorkspaceToolsTab.AllowedDirectories,
                    tokens = tokens,
                    modifier = Modifier.weight(1f),
                    onClick = { activeTab = WorkspaceToolsTab.AllowedDirectories },
                )
                WorkspaceTabPill(
                    label = stringResource(R.string.workspace_tools_tab_terminal),
                    selected = activeTab == WorkspaceToolsTab.IndependentTerminal,
                    tokens = tokens,
                    modifier = Modifier.weight(1f),
                    onClick = { activeTab = WorkspaceToolsTab.IndependentTerminal },
                )
            }

            provider.ChromeDivider(tokens)

            when (activeTab) {
                WorkspaceToolsTab.AllowedDirectories -> {
                    AllowedDirectoriesPane(
                        tokens = tokens,
                        rootsLoading = rootsLoading,
                        rootsError = rootsError,
                        rootsResponse = rootsResponse,
                        selectedRootId = selectedRootId,
                        currentRelPath = currentRelPath,
                        listingLoading = listingLoading,
                        listingError = listingError,
                        listing = listing,
                        previewLoading = previewLoading,
                        previewError = previewError,
                        preview = preview,
                        onRefresh = { reloadNonce++ },
                        onSelectRoot = { id ->
                            selectedRootId = id
                            currentRelPath = ""
                            preview = null
                            previewRequestPath = null
                            previewError = null
                        },
                        onNavigatePath = { path ->
                            currentRelPath = path
                            preview = null
                            previewRequestPath = null
                            previewError = null
                        },
                        onSelectFile = { relPath ->
                            previewRequestPath = relPath
                        },
                        onClosePreview = {
                            preview = null
                            previewRequestPath = null
                            previewError = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                WorkspaceToolsTab.IndependentTerminal -> {
                    IndependentTerminalPane(
                        entry = entry,
                        maintenanceStatus = maintenanceStatus,
                        state = terminalState,
                        tokens = tokens,
                        isTabletWidth = isTabletWidth,
                        onStateChange = { terminalState = it },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTabPill(
    label: String,
    selected: Boolean,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    Box(
        modifier = with(provider) {
            modifier
                .surfaceRole(
                    role = UiSurfaceRole.INSET,
                    tokens = tokens,
                    shape = tokens.shapes.chip,
                    tint = if (selected) tokens.colors.accent else Color.Unspecified,
                    active = selected,
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) tokens.colors.accent else tokens.colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AllowedDirectoriesPane(
    tokens: UiSkinTokens,
    rootsLoading: Boolean,
    rootsError: String?,
    rootsResponse: RemoteFileRootsResponse?,
    selectedRootId: String,
    currentRelPath: String,
    listingLoading: Boolean,
    listingError: String?,
    listing: RemoteDirectoryListing?,
    previewLoading: Boolean,
    previewError: String?,
    preview: RemoteFilePreview?,
    onRefresh: () -> Unit,
    onSelectRoot: (String) -> Unit,
    onNavigatePath: (String) -> Unit,
    onSelectFile: (String) -> Unit,
    onClosePreview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val provider = LocalUiSurfaceProvider.current
    val refreshDesc = stringResource(R.string.workspace_files_refresh_cd)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Honest permission badge row (single tinted capsule budget)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PocketSurface(
                role = UiSurfaceRole.INSET,
                shape = tokens.shapes.badge,
                tint = tokens.colors.live,
                active = false,
            ) {
                Text(
                    text = stringResource(R.string.workspace_files_permission_badge),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Box(
                modifier = with(provider) {
                    Modifier
                        .size(32.dp)
                        .toolbarButtonSurface(tokens = tokens, active = false, danger = false)
                        .semantics { contentDescription = refreshDesc }
                        .clickable(onClick = onRefresh)
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = tokens.colors.inkPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        if (rootsLoading) {
            Text(
                text = stringResource(R.string.workspace_files_loading),
                fontSize = 13.sp,
                color = tokens.colors.inkSecondary,
            )
            return@Column
        }

        if (rootsError != null) {
            PocketSurface(
                role = UiSurfaceRole.INSET,
                shape = tokens.shapes.card,
                tint = tokens.colors.danger,
                active = false,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = rootsError,
                    fontSize = 12.5.sp,
                    color = tokens.colors.danger,
                    modifier = Modifier.padding(12.dp),
                )
            }
            return@Column
        }

        val roots = rootsResponse?.roots.orEmpty()
        if (roots.isEmpty()) {
            PocketSurface(
                role = UiSurfaceRole.CARD,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.workspace_files_no_roots_title),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.workspace_files_no_roots_desc),
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
            }
            return@Column
        }

        // Root Selector Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            roots.forEach { root ->
                val selected = root.id == selectedRootId
                Box(
                    modifier = with(provider) {
                        Modifier
                            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = selected)
                            .clickable { onSelectRoot(root.id) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Home,
                            contentDescription = null,
                            tint = if (selected) tokens.colors.accent else tokens.colors.inkSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = root.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) tokens.colors.accent else tokens.colors.inkPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Breadcrumbs
        val activeRoot = roots.firstOrNull { it.id == selectedRootId }
        val crumbs = remember(activeRoot?.label, currentRelPath) {
            RemoteDirectoryPath.breadcrumbs(activeRoot?.label.orEmpty(), currentRelPath)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            crumbs.forEachIndexed { idx, crumb ->
                val isLast = idx == crumbs.lastIndex && preview == null
                Text(
                    text = crumb.label,
                    fontSize = 12.sp,
                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isLast) tokens.colors.inkPrimary else tokens.colors.accent,
                    modifier = Modifier
                        .clip(tokens.shapes.chip)
                        .clickable { onNavigatePath(crumb.relativePath) }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
                if (idx < crumbs.lastIndex) {
                    Text(
                        text = "/",
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
            }
        }

        if (previewLoading) {
            Text(
                text = stringResource(R.string.workspace_files_preview_loading),
                fontSize = 13.sp,
                color = tokens.colors.inkSecondary,
            )
            return@Column
        }

        if (previewError != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = previewError,
                    fontSize = 12.5.sp,
                    color = tokens.colors.danger,
                    modifier = Modifier.weight(1f),
                )
                PocketButton(
                    text = stringResource(R.string.workspace_files_back_to_list),
                    onClick = onClosePreview,
                    tone = PocketButtonTone.GHOST,
                    compact = true,
                )
            }
        }

        if (preview != null) {
            FilePreviewPanel(
                preview = preview,
                tokens = tokens,
                onBack = onClosePreview,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        if (listingLoading) {
            Text(
                text = stringResource(R.string.workspace_files_loading),
                fontSize = 13.sp,
                color = tokens.colors.inkSecondary,
            )
            return@Column
        }

        if (listingError != null) {
            Text(
                text = listingError,
                fontSize = 12.5.sp,
                color = tokens.colors.danger,
            )
            return@Column
        }

        val entries = listing?.entries.orEmpty()
        if (entries.isEmpty()) {
            Text(
                text = stringResource(R.string.workspace_files_empty_dir),
                fontSize = 13.sp,
                color = tokens.colors.inkSecondary,
            )
            return@Column
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            entries.forEach { item ->
                PocketSurface(
                    role = UiSurfaceRole.CARD,
                    shape = tokens.shapes.input,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (item.isDir) onNavigatePath(item.relativePath)
                            else onSelectFile(item.relativePath)
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (item.isDir) Icons.Rounded.Menu else Icons.Rounded.Info,
                            contentDescription = null,
                            tint = if (item.isDir) tokens.colors.accent else tokens.colors.inkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = item.name,
                            fontSize = 13.sp,
                            fontWeight = if (item.isDir) FontWeight.SemiBold else FontWeight.Normal,
                            color = tokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.isDir) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = tokens.colors.inkSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Text(
                                text = RemoteDirectoryPath.formatBytes(item.size),
                                fontSize = 11.5.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                color = tokens.colors.inkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun FilePreviewPanel(
    preview: RemoteFilePreview,
    tokens: UiSkinTokens,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val provider = LocalUiSurfaceProvider.current
    val backDesc = stringResource(R.string.workspace_files_back_to_list)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = with(provider) {
                    Modifier
                        .size(30.dp)
                        .toolbarButtonSurface(tokens = tokens, active = false, danger = false)
                        .semantics { contentDescription = backDesc }
                        .clickable(onClick = onBack)
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = null,
                    tint = tokens.colors.inkPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preview.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sizeLabel = RemoteDirectoryPath.formatBytes(preview.byteLength)
                val shaShort = preview.sha256.take(16)
                val metaLine = if (preview.truncated) {
                    stringResource(R.string.workspace_files_preview_meta_truncated, sizeLabel, shaShort)
                } else {
                    stringResource(R.string.workspace_files_preview_meta, sizeLabel, shaShort)
                }
                Text(
                    text = metaLine,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = tokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        PocketSurface(
            role = UiSurfaceRole.INSET,
            shape = tokens.shapes.card,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = preview.content.ifEmpty { stringResource(R.string.workspace_files_empty_file) },
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.colors.inkPrimary,
                )
            }
        }
    }
}

@Composable
private fun IndependentTerminalPane(
    entry: HostEntry,
    maintenanceStatus: DeviceMaintenanceStatus,
    state: TerminalWorkspaceState,
    tokens: UiSkinTokens,
    isTabletWidth: Boolean,
    onStateChange: (TerminalWorkspaceState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val provider = LocalUiSurfaceProvider.current
    val capability = TerminalTabSessionManager.resolveTransportCapability(maintenanceStatus, nativeSshBound = false)
    val newTabDesc = stringResource(R.string.workspace_terminal_new_tab_cd)
    val closeTabDesc = stringResource(R.string.workspace_terminal_close_tab_cd)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Honest SSH Transport Capability Banner
        val statusText = when (capability) {
            TerminalTransportCapability.ReadyDirectSsh ->
                stringResource(R.string.workspace_terminal_cap_ready)
            TerminalTransportCapability.AwaitingMobileSshBinding ->
                stringResource(R.string.workspace_terminal_cap_awaiting_binding)
            TerminalTransportCapability.SshUnavailable ->
                stringResource(R.string.workspace_terminal_cap_ssh_unavailable)
            TerminalTransportCapability.NetworkOffline ->
                stringResource(R.string.workspace_terminal_cap_network_offline)
            TerminalTransportCapability.Unknown ->
                stringResource(R.string.workspace_terminal_cap_unknown)
        }
        val statusTint = when (capability) {
            TerminalTransportCapability.ReadyDirectSsh -> tokens.colors.live
            TerminalTransportCapability.AwaitingMobileSshBinding -> tokens.colors.warn
            TerminalTransportCapability.SshUnavailable,
            TerminalTransportCapability.NetworkOffline,
            -> tokens.colors.danger
            TerminalTransportCapability.Unknown -> Color.Unspecified
        }
        PocketSurface(
            role = UiSurfaceRole.INSET,
            shape = tokens.shapes.input,
            tint = statusTint,
            active = false,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = statusText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.inkPrimary,
                )
                Text(
                    text = stringResource(R.string.workspace_terminal_non_replay_rule),
                    fontSize = 11.sp,
                    color = tokens.colors.inkSecondary,
                )
            }
        }

        // Tab Bar + Add Tab (+ optional Dual-Pane toggle on wide screens)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.tabs.forEach { tab ->
                    val isSelected = state.activeTabByPane[tab.paneId] == tab.tabId &&
                        state.focusedPaneId == tab.paneId
                    Row(
                        modifier = with(provider) {
                            Modifier
                                .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = isSelected)
                                .clickable { onStateChange(TerminalTabSessionManager.selectTab(state, tab.tabId)) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = tab.title,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) tokens.colors.accent else tokens.colors.inkPrimary,
                            maxLines = 1,
                        )
                        if (state.tabs.size > 1) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = closeTabDesc,
                                tint = tokens.colors.inkSecondary,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable {
                                        onStateChange(TerminalTabSessionManager.closeTab(state, tab.tabId))
                                    },
                            )
                        }
                    }
                }
            }
            if (isTabletWidth) {
                PocketButton(
                    text = stringResource(
                        if (state.dualPaneEnabled) R.string.workspace_terminal_single_pane
                        else R.string.workspace_terminal_dual_pane,
                    ),
                    onClick = {
                        val nextDual = !state.dualPaneEnabled
                        var updated = TerminalTabSessionManager.setDualPane(state, nextDual)
                        if (nextDual && updated.tabsInPane(TerminalWorkspaceState.SECONDARY_PANE_ID).isEmpty()) {
                            updated = TerminalTabSessionManager.openTab(
                                state = updated,
                                gatewayId = entry.gatewayId.ifBlank { entry.hostId },
                                hostLabel = entry.displayTitle(),
                                paneId = TerminalWorkspaceState.SECONDARY_PANE_ID,
                                transportCapability = capability,
                            ).first
                        }
                        onStateChange(updated)
                    },
                    tone = PocketButtonTone.SECONDARY,
                    compact = true,
                )
            }
            Box(
                modifier = with(provider) {
                    Modifier
                        .size(30.dp)
                        .toolbarButtonSurface(tokens = tokens, active = false, danger = false)
                        .semantics { contentDescription = newTabDesc }
                        .clickable {
                            val targetPane = state.focusedPaneId
                            val (next, _) = TerminalTabSessionManager.openTab(
                                state = state,
                                gatewayId = entry.gatewayId.ifBlank { entry.hostId },
                                hostLabel = entry.displayTitle(),
                                paneId = targetPane,
                                transportCapability = capability,
                            )
                            onStateChange(next)
                        }
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = tokens.colors.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        val showDual = isTabletWidth && state.dualPaneEnabled
        if (showDual) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val primary = state.activeTabInPane(TerminalWorkspaceState.DEFAULT_PANE_ID)
                val secondary = state.activeTabInPane(TerminalWorkspaceState.SECONDARY_PANE_ID)
                if (primary != null) {
                    TerminalSessionSurface(
                        tab = primary,
                        focused = state.focusedPaneId == TerminalWorkspaceState.DEFAULT_PANE_ID,
                        tokens = tokens,
                        onFocus = { onStateChange(TerminalTabSessionManager.focusPane(state, primary.paneId)) },
                        onDraftChange = { onStateChange(TerminalTabSessionManager.updateDraftInput(state, primary.tabId, it)) },
                        onSubmit = {
                            onStateChange(TerminalTabSessionManager.submitInteractiveCommand(state, primary.tabId).state)
                        },
                        onAcknowledgePending = { executed ->
                            onStateChange(TerminalTabSessionManager.acknowledgePendingVerification(state, primary.tabId, executed))
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (secondary != null) {
                    TerminalSessionSurface(
                        tab = secondary,
                        focused = state.focusedPaneId == TerminalWorkspaceState.SECONDARY_PANE_ID,
                        tokens = tokens,
                        onFocus = { onStateChange(TerminalTabSessionManager.focusPane(state, secondary.paneId)) },
                        onDraftChange = { onStateChange(TerminalTabSessionManager.updateDraftInput(state, secondary.tabId, it)) },
                        onSubmit = {
                            onStateChange(TerminalTabSessionManager.submitInteractiveCommand(state, secondary.tabId).state)
                        },
                        onAcknowledgePending = { executed ->
                            onStateChange(TerminalTabSessionManager.acknowledgePendingVerification(state, secondary.tabId, executed))
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            val active = state.focusedTab()
            if (active != null) {
                TerminalSessionSurface(
                    tab = active,
                    focused = true,
                    tokens = tokens,
                    onFocus = {},
                    onDraftChange = { onStateChange(TerminalTabSessionManager.updateDraftInput(state, active.tabId, it)) },
                    onSubmit = {
                        onStateChange(TerminalTabSessionManager.submitInteractiveCommand(state, active.tabId).state)
                    },
                    onAcknowledgePending = { executed ->
                        onStateChange(TerminalTabSessionManager.acknowledgePendingVerification(state, active.tabId, executed))
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TerminalSessionSurface(
    tab: TerminalTabSession,
    focused: Boolean,
    tokens: UiSkinTokens,
    onFocus: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAcknowledgePending: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val connLabel = when (tab.connectionState) {
        TerminalConnectionState.Connected -> stringResource(R.string.workspace_terminal_conn_connected)
        TerminalConnectionState.Connecting -> stringResource(R.string.workspace_terminal_conn_connecting)
        TerminalConnectionState.Reconnecting -> stringResource(R.string.workspace_terminal_conn_reconnecting)
        TerminalConnectionState.AwaitingTransportBinding -> stringResource(R.string.workspace_terminal_conn_awaiting_binding)
        TerminalConnectionState.Disconnected -> stringResource(R.string.workspace_terminal_conn_disconnected)
    }
    val sendDesc = stringResource(R.string.workspace_terminal_send_cd)
    val frameMod = if (focused) {
        modifier.border(1.dp, tokens.colors.accent.copy(alpha = 0.6f), tokens.shapes.card)
    } else {
        modifier
    }

    PocketSurface(
        role = UiSurfaceRole.CARD,
        shape = tokens.shapes.card,
        modifier = frameMod
            .fillMaxWidth()
            .clickable(onClick = onFocus),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${tab.title} · ${tab.workingDir}",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = connLabel,
                    fontSize = 11.sp,
                    color = when (tab.connectionState) {
                        TerminalConnectionState.Connected -> tokens.colors.live
                        TerminalConnectionState.AwaitingTransportBinding -> tokens.colors.warn
                        else -> tokens.colors.inkSecondary
                    },
                    maxLines = 1,
                )
            }

            // T07 Unverified Interactive Command Notice (never auto-replayed!)
            val pending = tab.pendingCommand
            if (pending != null && pending.state == PendingCommandState.AwaitingVerification) {
                PocketSurface(
                    role = UiSurfaceRole.INSET,
                    shape = tokens.shapes.input,
                    tint = tokens.colors.warn,
                    active = false,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = tokens.colors.warn,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = stringResource(R.string.workspace_terminal_awaiting_verification, pending.command),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = tokens.colors.inkPrimary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PocketButton(
                                text = stringResource(R.string.workspace_terminal_mark_confirmed),
                                onClick = { onAcknowledgePending(true) },
                                tone = PocketButtonTone.SECONDARY,
                                compact = true,
                            )
                            PocketButton(
                                text = stringResource(R.string.workspace_terminal_mark_not_run),
                                onClick = { onAcknowledgePending(false) },
                                tone = PocketButtonTone.GHOST,
                                compact = true,
                            )
                        }
                    }
                }
            }

            // Scrollback buffer
            PocketSurface(
                role = UiSurfaceRole.INSET,
                shape = tokens.shapes.input,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (tab.bufferLines.isEmpty()) {
                        Text(
                            text = stringResource(R.string.workspace_terminal_empty_buffer, tab.hostLabel, tab.workingDir),
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = tokens.colors.inkSecondary,
                        )
                    } else {
                        tab.bufferLines.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                fontFamily = FontFamily.Monospace,
                                color = tokens.colors.inkPrimary,
                            )
                        }
                    }
                }
            }

            // Managed Tasks section (T07 verifiable output & exit code)
            if (tab.managedTasks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.workspace_terminal_managed_tasks_title, tab.managedTasks.size),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkSecondary,
                    )
                    tab.managedTasks.forEach { task ->
                        ManagedTaskRow(task = task, tokens = tokens)
                    }
                }
            }

            // Per-tab isolated input row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PocketTextField(
                    value = tab.draftInput,
                    onValueChange = onDraftChange,
                    placeholder = stringResource(R.string.workspace_terminal_input_placeholder),
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    modifier = Modifier.weight(1f),
                )
                val provider = LocalUiSurfaceProvider.current
                Box(
                    modifier = with(provider) {
                        Modifier
                            .size(40.dp)
                            .toolbarButtonSurface(tokens = tokens, active = tab.draftInput.isNotBlank(), danger = false)
                            .semantics { contentDescription = sendDesc }
                            .clickable(enabled = tab.draftInput.isNotBlank(), onClick = onSubmit)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = null,
                        tint = if (tab.draftInput.isNotBlank()) tokens.colors.accent else tokens.colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ManagedTaskRow(
    task: ManagedTaskRecord,
    tokens: UiSkinTokens,
) {
    val icon = when (task.state) {
        ManagedTaskState.Succeeded -> Icons.Rounded.CheckCircle
        ManagedTaskState.Failed -> Icons.Rounded.Warning
        else -> Icons.Rounded.PlayArrow
    }
    val iconTint = when (task.state) {
        ManagedTaskState.Succeeded -> tokens.colors.live
        ManagedTaskState.Failed -> tokens.colors.danger
        ManagedTaskState.Running -> tokens.colors.accent
        else -> tokens.colors.inkSecondary
    }
    val exitText = task.exitCode?.let { stringResource(R.string.workspace_terminal_exit_code, it) }
        ?: stringResource(R.string.workspace_terminal_task_running)

    PocketSurface(
        role = UiSurfaceRole.INSET,
        shape = tokens.shapes.input,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${task.taskId} · ${task.command}",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = exitText,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = iconTint,
                    maxLines = 1,
                )
            }
            if (task.outputTail.isNotBlank()) {
                Text(
                    text = task.outputTail,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
