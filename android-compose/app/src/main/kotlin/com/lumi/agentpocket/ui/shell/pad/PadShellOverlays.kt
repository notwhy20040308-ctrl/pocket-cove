package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal val Transition<Boolean>.hasVisibleContent: Boolean
    get() = currentState || targetState || isRunning

@Composable
internal fun PadOverlayScrim(
    visible: Boolean,
    night: Boolean,
    reduceMotion: Boolean,
    dismissDesc: String,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(150)),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(120)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (night) 0.50f else 0.24f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = dismissDesc,
                    onClick = onDismiss,
                ),
        )
    }
}

@Composable
internal fun BoxScope.PadShellOverlays(
    shellCtx: WorkbenchShellContext,
    widthDp: Float,
    heightDp: Float,
    activeSessionId: String?,
    secondarySessionId: String?,
    directorySessions: List<SessionProjection>,
    activeModal: PadOverlayModalKind,
    switcherTargetPane: PadPaneSlot,
    topologyFocusSessionId: String?,
    selectedDockTab: PadInspectorTab,
    selectedCustomTabId: String?,
    inspectorFullExpanded: Boolean,
    auxiliaryDock: WorkbenchAuxiliaryDock,
    homeSearchFocusRequester: FocusRequester,
    switcherSearchFocusRequester: FocusRequester,
    homeHubVisibility: Transition<Boolean>,
    switcherVisibility: Transition<Boolean>,
    inspectorVisibility: Transition<Boolean>,
    showHomeHubModal: Boolean,
    showSwitcherModal: Boolean,
    showInspectorOverlay: Boolean,
    reduceMotion: Boolean,
    topologyHost: PadTopologyHostBridge?,
    onDismissModal: () -> Unit,
    onDismissInspector: () -> Unit,
    onSelectPrimarySession: (String) -> Unit,
    onSelectSecondarySession: (String) -> Unit,
    onOpenTopologyFor: (String?) -> Unit,
    onSelectDockTab: (PadInspectorTab) -> Unit,
    onSelectCustomTab: (String) -> Unit,
    onInspectorFullExpandedChange: (Boolean) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current

    // 1. Centered Floating Home Hub Modal (~74% width, ~84% height)
    PadOverlayScrim(
        visible = showHomeHubModal,
        night = tokens.night,
        reduceMotion = reduceMotion,
        dismissDesc = stringResource(R.string.pad_cmd_close_modal),
        onDismiss = onDismissModal,
    )
    homeHubVisibility.AnimatedVisibility(
        visible = { it },
        enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(150)) + scaleIn(tween(170), initialScale = 0.96f),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(120)) + scaleOut(tween(130), targetScale = 0.97f),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val modalWidth = (widthDp * 0.74f).coerceIn(660f, 1080f).dp
        val modalHeight = (heightDp * 0.84f).coerceIn(440f, 760f).dp
        val modalShape = tokens.shapes.dialog
        Box(
            modifier = Modifier
                .size(width = modalWidth, height = modalHeight)
                .padFloatingGlassIsland(tokens = tokens, shape = modalShape),
        ) {
            PadHomeDashboard(
                directorySlice = shellCtx.slices.directorySlice,
                modalsHubSlice = shellCtx.slices.modalsHubSlice,
                activeSessionId = activeSessionId,
                searchFocusRequester = homeSearchFocusRequester,
                onSelectSession = onSelectPrimarySession,
                onCreateSession = { platform ->
                    onDismissModal()
                    shellCtx.callbacks.onCreateSession(platform)
                },
                onArchiveSession = shellCtx.callbacks.onArchiveSession,
                onLoadMoreSessions = shellCtx.callbacks.onLoadMoreSessions,
                onLoadPlatformSessions = shellCtx.callbacks.onLoadPlatformSessions,
                onLaunchPlatformBrowserBridge = shellCtx.callbacks.onLaunchPlatformBrowserBridge,
                onRefreshDirectory = shellCtx.callbacks.onRefreshDirectory,
                onOpenSettings = {
                    onDismissModal()
                    shellCtx.callbacks.onOpenSettings()
                },
                onToggleNightMode = shellCtx.callbacks.onToggleNightMode,
                onOpenProjectHub = { tab ->
                    onDismissModal()
                    shellCtx.callbacks.onOpenProjectHub(tab)
                },
                onOpenArchitecture = {
                    onDismissModal()
                    shellCtx.callbacks.onOpenArchitecture()
                },
                onOpenHeatmap = { agent ->
                    onDismissModal()
                    shellCtx.callbacks.onOpenHeatmap(agent)
                },
                onSearchQueryChange = shellCtx.callbacks.onSearchQueryChange,
                embeddedInModal = true,
                onDismissModal = onDismissModal,
                onOpenInSplit = onSelectSecondarySession,
                onOpenTopology = { onOpenTopologyFor(activeSessionId) },
            )
        }
    }

    // 2. Floating Session Switcher Popover
    PadOverlayScrim(
        visible = showSwitcherModal,
        night = tokens.night,
        reduceMotion = reduceMotion,
        dismissDesc = stringResource(R.string.pad_cmd_close_modal),
        onDismiss = onDismissModal,
    )
    switcherVisibility.AnimatedVisibility(
        visible = { it },
        enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(140)) + scaleIn(tween(160), initialScale = 0.96f),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(110)) + scaleOut(tween(120), targetScale = 0.97f),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 60.dp),
    ) {
        val switcher: @Composable () -> Unit = {
            PadSessionSwitcherPopover(
                targetSlot = switcherTargetPane,
                sessions = directorySessions,
                currentSessionId = if (switcherTargetPane == PadPaneSlot.PRIMARY) activeSessionId else secondarySessionId,
                otherPaneSessionId = if (switcherTargetPane == PadPaneSlot.PRIMARY) secondarySessionId else activeSessionId,
                searchFocusRequester = switcherSearchFocusRequester,
                maxHeight = (heightDp * 0.72f).coerceIn(360f, 580f).dp,
                onSelectSession = { id ->
                    if (switcherTargetPane == PadPaneSlot.PRIMARY) {
                        onSelectPrimarySession(id)
                    } else {
                        onSelectSecondarySession(id)
                    }
                },
                onDismiss = onDismissModal,
            )
        }
        val picker = LocalDeskPicker.current
        if (switcherTargetPane == PadPaneSlot.SECONDARY && picker != null &&
            LocalHostHubController.current.index.hosts.size > 1
        ) {
            Box(
                Modifier.size((widthDp * 0.6f).coerceIn(440f, 720f).dp, (heightDp * 0.72f).dp)
                    .padFloatingGlassIsland(tokens = tokens, shape = tokens.shapes.dialog),
            ) {
                DeviceDeskPicker(onChoose = picker) { switcher() }
            }
        } else {
            switcher()
        }
    }

    // 3. On-Demand Floating Right-Side Inspector / Diff Drawer (zero rail when closed!)
    PadOverlayScrim(
        visible = showInspectorOverlay,
        night = tokens.night,
        reduceMotion = reduceMotion,
        dismissDesc = stringResource(R.string.pad_shell_dock_close_overlay),
        onDismiss = onDismissInspector,
    )
    inspectorVisibility.AnimatedVisibility(
        visible = { it },
        enter = if (reduceMotion) EnterTransition.None else slideInHorizontally(tween(190)) { it },
        exit = if (reduceMotion) ExitTransition.None else slideOutHorizontally(tween(150)) { it },
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
        val drawerWidthDp = if (inspectorFullExpanded) {
            (widthDp * 0.86f).toInt().coerceIn(560, 1120)
        } else {
            (widthDp * 0.44f).toInt().coerceIn(480, 540)
        }
        PadInspectorDock(
            runProgressSlice = shellCtx.slices.runProgressSlice,
            expanded = true,
            widthDp = drawerWidthDp,
            selectedTab = selectedDockTab,
            selectedCustomTabId = selectedCustomTabId,
            isOverlay = true,
            auxiliaryDock = auxiliaryDock,
            fullExpanded = inspectorFullExpanded,
            onFullExpandedChange = onInspectorFullExpandedChange,
            onExpandedChange = { open ->
                if (!open) onDismissInspector()
            },
            onSelectTab = onSelectDockTab,
            onSelectCustomTab = onSelectCustomTab,
            tabContent = shellCtx.inspectorTabContent,
        )
    }

    // 4. Session Topology Modal (Worker 4 contract)
    if (topologyHost != null) {
        val topologyVisible = activeModal == PadOverlayModalKind.TOPOLOGY
        val rawSessions = remember(directorySessions, topologyVisible) {
            if (topologyVisible) topologyHost.currentSessions() else emptyList()
        }
        SessionTopologyModal(
            visible = topologyVisible,
            focusSessionId = topologyFocusSessionId ?: activeSessionId,
            sessions = rawSessions,
            store = topologyHost.store,
            night = tokens.night,
            palette = tokens.palette,
            isLandscapePad = true,
            onSelectPrimary = onSelectPrimarySession,
            onSelectSecondarySplit = onSelectSecondarySession,
            onDismiss = onDismissModal,
        )
    }

    // Host dialogs and modals compose after shell BackHandlers.
    shellCtx.overlayContent.invoke(this)
}
