package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.host.LocalUiTopStatusInsetConsumed
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AdaptiveWorkbenchShell(
    state: AgentPocketUiState,
    continuity: ChatContinuity,
    hostOverlayOpen: Boolean,
    onSelectSession: (String) -> Unit,
    onLeaveChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onCreateSession: () -> Unit,
    onArchiveSession: (String) -> Unit,
    onLoadMoreSessions: () -> Unit,
    centerContent: @Composable (ShellCenter) -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = classifyWindowWidth(maxWidth.value)
        val sessionId = state.activeSession?.id
        val hasSession = state.activeSession != null
        val compact = layout == WindowLayoutClass.Compact
        val medium = layout == WindowLayoutClass.Medium
        val expanded = layout == WindowLayoutClass.Expanded
        val dock = remember { WorkbenchAuxiliaryDock() }
        var dockOwner by remember { mutableStateOf(continuity) }
        val switchingSession = dockOwner !== continuity
        var drawerOpen by rememberSaveable { mutableStateOf(false) }
        var homeRequested by rememberSaveable { mutableStateOf(true) }
        val listState = rememberLazyListState()
        val plan = workbenchPanes(layout, hasSession, drawerOpen, !switchingSession && dock.hasPanel)
        val center = if (plan.center == ShellCenter.Empty && homeRequested) ShellCenter.Home else plan.center
        val showPinnedDirectory = plan.directory == ShellDirectory.Pinned && center != ShellCenter.Home
        val directoryWidth = (maxWidth * 0.27f).coerceIn(300.dp, 320.dp)
        val auxiliaryWidth = (maxWidth * 0.33f).coerceIn(360.dp, 400.dp)
        val reduceMotion = LocalReduceMotion.current
        val night = state.nightMode
        val tokens = rememberUiSkinTokens(night, state.themePalette)
        val paneDividerColor = shellPaneDividerColor(tokens, night)
        val closeDrawer = { drawerOpen = false }
        val openHome = {
            closeDrawer()
            homeRequested = true
            if (hasSession) onLeaveChat()
        }
        val directory: @Composable (Boolean) -> Unit = { isDrawer ->
            ShellSessionDirectory(
                state = state,
                tokens = tokens,
                night = night,
                isDrawer = isDrawer,
                listState = listState,
                close = if (isDrawer) closeDrawer else null,
                onSelectSession = { id ->
                    closeDrawer()
                    homeRequested = false
                    onSelectSession(id)
                },
                onOpenHome = openHome,
                onOpenSettings = {
                    closeDrawer()
                    onOpenSettings()
                },
                onCreateSession = {
                    closeDrawer()
                    onCreateSession()
                },
                onArchiveSession = onArchiveSession,
                onLoadMoreSessions = onLoadMoreSessions,
            )
        }

        LaunchedEffect(medium) {
            if (!medium) closeDrawer()
        }
        LaunchedEffect(sessionId) {
            if (sessionId != null) homeRequested = false
        }
        if (switchingSession) {
            SideEffect {
                dock.dismissAll()
                closeDrawer()
                dockOwner = continuity
            }
        }

        val skinTokens = LocalUiSkinTokens.current
        val surfaceProvider = LocalUiSurfaceProvider.current

        CompositionLocalProvider(
            LocalWindowLayoutClass provides layout,
            LocalShellAuxiliaryDock provides dock.takeIf { expanded },
        ) {
            val shellBody: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize()) {
                    BackHandler(enabled = !compact && center == ShellCenter.Home && !hostOverlayOpen) {
                        homeRequested = false
                    }
                    Box(
                        Modifier.fillMaxSize().then(
                            if (compact) Modifier
                            else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        )
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            if (showPinnedDirectory) {
                                Box(Modifier.width(directoryWidth).fillMaxHeight()) { directory(false) }
                                VerticalDivider(
                                    modifier = Modifier.fillMaxHeight(),
                                    thickness = 0.5.dp,
                                    color = paneDividerColor,
                                )
                            }

                            // The center stays at this call site while the side panes are inserted or removed.
                            Column(
                                Modifier.weight(1f).fillMaxHeight()
                                    .then(if (medium && center != ShellCenter.Home) Modifier.statusBarsPadding() else Modifier)
                            ) {
                                if (medium && center != ShellCenter.Home) {
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .background(shellPaneColor(tokens, night, elevated = false))
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ShellRailIconPill(
                                            icon = Icons.Rounded.Menu,
                                            contentDescription = stringResource(R.string.workbench_shell_open_directory),
                                            tokens = tokens,
                                            night = night,
                                            onClick = { drawerOpen = !drawerOpen },
                                        )
                                        Text(
                                            stringResource(R.string.workbench_shell_sessions),
                                            color = skinTokens.colors.inkPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = skinTokens.typography.titleFont,
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                    }
                                    HorizontalDivider(thickness = 0.5.dp, color = paneDividerColor)
                                }
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    if (center == ShellCenter.Empty) {
                                        ShellEmptyChat(
                                            tokens = tokens,
                                            onBrowse = if (expanded) null else { { drawerOpen = true } },
                                        )
                                    } else {
                                        CompositionLocalProvider(
                                            LocalUiTopStatusInsetConsumed provides (medium && center != ShellCenter.Home)
                                        ) {
                                            centerContent(center)
                                        }
                                    }
                                }
                            }

                            if (expanded && !switchingSession) {
                                AnimatedVisibility(
                                    visible = plan.showAuxiliary,
                                    enter = if (reduceMotion) EnterTransition.None else
                                        slideInHorizontally(tween(220)) { it },
                                    exit = if (reduceMotion) ExitTransition.None else
                                        slideOutHorizontally(tween(180)) { it },
                                    modifier = Modifier.clipToBounds(),
                                ) {
                                    WorkbenchAuxiliaryPane(dock, tokens, night, Modifier.width(auxiliaryWidth))
                                }
                            }
                        }

                        if (plan.directory == ShellDirectory.Drawer) {
                            Box(
                                Modifier.matchParentSize()
                                    .background(skinTokens.colors.scrimColor.copy(alpha = if (night) 0.44f else 0.24f))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClickLabel = stringResource(R.string.workbench_shell_close_directory),
                                        onClick = closeDrawer,
                                    ),
                            )
                            val drawerSurface = with(surfaceProvider) {
                                Modifier.sheetBackdropSurface(
                                    tokens = skinTokens,
                                    shape = RectangleShape,
                                    hasWindowBlur = false,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(directoryWidth)
                                    .fillMaxHeight()
                                    .then(drawerSurface),
                            ) {
                                directory(true)
                            }
                        }

                        val back = plan.back()
                        BackHandler(enabled = !hostOverlayOpen && back != ShellBack.Delegate) {
                            when (back) {
                                ShellBack.DismissAuxiliary -> dock.dismiss()
                                ShellBack.CloseDirectory -> closeDrawer()
                                ShellBack.Delegate -> Unit
                            }
                        }
                    }
                    // Host dialogs and overlays are composed after the shell's BackHandler.
                    overlayContent()
                }
            }
            if (compact) {
                shellBody()
            } else {
                surfaceProvider.ScreenBackdrop(
                    tokens = skinTokens,
                    captureContent = false,
                    content = shellBody,
                )
            }
        }
    }
}

@Composable
private fun ShellEmptyChat(tokens: UiSkinTokens, onBrowse: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.workbench_shell_choose_session),
                color = tokens.colors.inkSecondary,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (onBrowse != null) {
                TextButton(onClick = onBrowse, colors = ButtonDefaults.textButtonColors(contentColor = tokens.colors.accent)) {
                    Text(stringResource(R.string.workbench_shell_open_directory))
                }
            }
        }
    }
}

@Composable
private fun ShellSessionDirectory(
    state: AgentPocketUiState,
    tokens: UiSkinTokens,
    night: Boolean,
    isDrawer: Boolean,
    listState: LazyListState,
    close: (() -> Unit)?,
    onSelectSession: (String) -> Unit,
    onOpenHome: () -> Unit,
    onOpenSettings: () -> Unit,
    onCreateSession: () -> Unit,
    onArchiveSession: (String) -> Unit,
    onLoadMoreSessions: () -> Unit,
) {
    val groups = remember(state.sessions, state.pendingPins) {
        val sessions = state.directoryProjection().sessions
        mapOf("" to sessions.sortedWith(sessionDirectoryOrder))
    }
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val dividerColor = shellPaneDividerColor(tokens, night)
    val buttonColors = ButtonDefaults.textButtonColors(contentColor = skinTokens.colors.accent)
    val footerSurface = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = skinTokens.shapes.chip,
            active = false,
            tint = skinTokens.colors.accent,
        )
    }
    val paneSurface = if (isDrawer) {
        with(surfaceProvider) {
            Modifier.sheetBackdropSurface(
                tokens = skinTokens,
                shape = RectangleShape,
                hasWindowBlur = false,
            )
        }
    } else {
        Modifier.background(shellPaneColor(tokens, night, elevated = false))
    }

    Column(
        Modifier
            .fillMaxSize()
            .then(paneSurface)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.workbench_shell_sessions),
                modifier = Modifier.weight(1f),
                color = skinTokens.colors.inkPrimary,
                fontWeight = FontWeight.SemiBold,
                fontFamily = skinTokens.typography.titleFont,
                style = MaterialTheme.typography.titleMedium,
            )
            ShellRailIconPill(
                icon = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.home_cd_new_session),
                tokens = tokens,
                night = night,
                onClick = onCreateSession,
            )
            ShellRailIconPill(
                icon = Icons.Rounded.Settings,
                contentDescription = stringResource(R.string.workbench_shell_settings),
                tokens = tokens,
                night = night,
                onClick = onOpenSettings,
            )
            if (close != null) {
                ShellRailIconPill(
                    icon = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.workbench_shell_close_directory),
                    tokens = tokens,
                    night = night,
                    onClick = close,
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
        Box(Modifier.weight(1f)) {
            SessionDirectory(
                listState = listState,
                groups = groups,
                night = night,
                palette = state.themePalette,
                onOpenSession = { onSelectSession(it.id) },
                autoGroupAndFoldSubagents = true,
                archivingIds = state.archivingSessionIds,
                onArchiveSession = { onArchiveSession(it.id) },
                footer = if (state.hasMoreSessions) {
                    {
                        TextButton(onClick = onLoadMoreSessions, enabled = !state.loadingMoreSessions, colors = buttonColors) {
                            Text(stringResource(
                                if (state.loadingMoreSessions) R.string.home_syncing_sessions else R.string.home_load_more_sessions
                            ))
                        }
                    }
                } else null,
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .then(footerSurface)
                    .clickable(role = Role.Button, onClick = onOpenHome)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Home,
                    contentDescription = null,
                    tint = skinTokens.colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.workbench_shell_home),
                    color = skinTokens.colors.inkPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun ShellRailIconPill(
    icon: ImageVector,
    contentDescription: String,
    tokens: UiSkinTokens,
    night: Boolean,
    onClick: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val pillSurface = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = skinTokens.shapes.control,
            active = false,
            tint = skinTokens.colors.accent,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .then(pillSurface)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = skinTokens.colors.inkPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

internal fun shellPaneColor(
    tokens: UiSkinTokens,
    night: Boolean = false,
    elevated: Boolean = false,
): Color = if (elevated) tokens.colors.cardBg else tokens.colors.insetBg

internal fun shellPaneDividerColor(
    tokens: UiSkinTokens,
    night: Boolean = false,
): Color = tokens.colors.divider
