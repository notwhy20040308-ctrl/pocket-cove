package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lumi.agentpocket.ui.contract.host.LocalUiBackdropProvidedByShell
import com.lumi.agentpocket.ui.contract.host.LocalUiTopStatusInsetConsumed
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal val LocalSecondaryChatRouteProbe = staticCompositionLocalOf<PerformanceScreenProbe?> { null }

internal object PadWorkbenchShell : WorkbenchShellPlugin {
    override val id: String = "pad_workbench"
    override val priority: Int = 100

    override fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean =
        isLandscapePadWorkbench(widthDp, heightDp)

    @Composable
    override fun Render(content: @Composable () -> Unit) {
        val shellCtx = LocalWorkbenchShellContext.current
        if (shellCtx == null) {
            content()
            return
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val widthDp = maxWidth.value
            val heightDp = maxHeight.value
            // Pad Portrait / narrow split automatically routes to single-pane PhoneWorkbenchShell (with wide bubbles).
            if (!isLandscapePadWorkbench(widthDp, heightDp)) {
                PhoneWorkbenchShell.Render(content)
                return@BoxWithConstraints
            }

            val tokens = LocalUiSkinTokens.current
            val surfaceProvider = LocalUiSurfaceProvider.current
            val context = LocalContext.current
            val reduceMotion = LocalReduceMotion.current
            val topologyHost = LocalPadTopologyHostBridge.current
            val layout = classifyWindowWidth(widthDp)

            val activeSessionFlow = remember(shellCtx.slices) {
                shellCtx.slices.chatStreamSlice
                    .map { it.activeSession }
                    .distinctUntilChanged()
            }
            val activeSession by activeSessionFlow.collectAsStateWithLifecycle(
                initialValue = shellCtx.slices.chatStreamSlice.value.activeSession
            )
            val activeSessionId = activeSession?.id

            val dirSessionsFlow = remember(shellCtx.slices) {
                shellCtx.slices.directorySlice
                    .map { it.sessions }
                    .distinctUntilChanged()
            }
            val directorySessions by dirSessionsFlow.collectAsStateWithLifecycle(
                initialValue = shellCtx.slices.directorySlice.value.sessions
            )

            var activeModal by rememberSaveable { mutableStateOf(PadOverlayModalKind.NONE) }
            var switcherTargetPane by rememberSaveable { mutableStateOf(PadPaneSlot.PRIMARY) }
            var topologyFocusSessionId by rememberSaveable { mutableStateOf<String?>(null) }
            var isSplitActive by rememberSaveable { mutableStateOf(false) }
            val splitProbe = rememberPerformanceScreenProbe("workbench")
            val secondaryChatProbe = rememberPerformanceScreenProbe("secondary")
            fun updateSplit(active: Boolean) {
                if (active == isSplitActive) return
                splitProbe.begin("split_toggle", active)
                isSplitActive = active
                if (!active) secondaryChatProbe.cancel("pane_closed")
            }
            if (isSplitActive && activeSessionId != null) {
                DisposableEffect(Unit) {
                    val mounted = Any()
                    PerformancePaneObservation.owner.value = mounted
                    onDispose { PerformancePaneObservation.owner.compareAndSet(mounted, null) }
                }
            }
            var secondarySessionId by rememberSaveable { mutableStateOf<String?>(null) }
            val pool = LocalDeskPool.current
            val index = LocalHostHubController.current.index
            var pickedRow by remember(index.active) { mutableStateOf<DeskSession?>(null) }
            val selectedRow = index.secondaryDeskRow(pickedRow, secondarySessionId)
            val remote = selectedRow?.takeIf { secondarySessionId == null && pool != null }
            var focusedPane by rememberSaveable { mutableStateOf(PadPaneSlot.PRIMARY) }
            var splitRatio by remember { mutableFloatStateOf(PadSplitRatioPrefs.load(context)) }
            var secondaryPaneMode by remember { mutableStateOf(PadSecondaryPaneMode.CHAT) }
            var splitCodeRequest by remember { mutableStateOf<ReaderSheetRequest?>(null) }
            var selectedDockTab by rememberSaveable { mutableStateOf(PadInspectorTab.GOAL) }
            var selectedCustomTabId by rememberSaveable { mutableStateOf<String?>(null) }
            var inspectorFullExpanded by rememberSaveable { mutableStateOf(false) }

            val auxiliaryDock = remember { WorkbenchAuxiliaryDock() }
            var dockOwner by remember { mutableStateOf(shellCtx.continuity) }
            if (dockOwner !== shellCtx.continuity) {
                SideEffect {
                    auxiliaryDock.dismissAll()
                    dockOwner = shellCtx.continuity
                }
            }

            val homeSearchFocusRequester = remember { FocusRequester() }
            val switcherSearchFocusRequester = remember { FocusRequester() }

            val openCodeInRightSplit: (ReaderSheetRequest) -> Unit = { req ->
                val next = PadSplitPaneState(
                    isSplitActive = isSplitActive,
                    splitRatio = splitRatio,
                    secondaryMode = secondaryPaneMode,
                    splitCodeRequest = splitCodeRequest,
                    focusedPane = focusedPane,
                ).openCodeInRightSplit(req)
                splitCodeRequest = next.splitCodeRequest
                secondaryPaneMode = next.secondaryMode
                if (next.isSplitActive && !isSplitActive) updateSplit(true)
                focusedPane = next.focusedPane
                if (auxiliaryDock.hasPanel) auxiliaryDock.dismissAll()
                if (activeModal == PadOverlayModalKind.INSPECTOR) {
                    activeModal = PadOverlayModalKind.NONE
                }
                if (shellCtx.continuity.openedReaderRequest.value == req) {
                    shellCtx.continuity.openedReaderRequest.value = null
                }
            }
            val latestOpenCodeInRightSplit by rememberUpdatedState(openCodeInRightSplit)
            val splitCodeHost = remember(isSplitActive) {
                PadSplitCodeHost(
                    isSplitActive = isSplitActive,
                    openInRightSplit = { req -> latestOpenCodeInRightSplit(req) },
                )
            }

            LaunchedEffect(auxiliaryDock.hasPanel) {
                if (auxiliaryDock.hasPanel) {
                    activeModal = PadOverlayModalKind.INSPECTOR
                }
            }
            val readerRequest = shellCtx.continuity.openedReaderRequest.value
            LaunchedEffect(readerRequest) {
                if (readerRequest != null) {
                    if (isSplitActive && secondaryPaneMode == PadSecondaryPaneMode.CODE_READER) {
                        openCodeInRightSplit(readerRequest)
                    } else {
                        selectedCustomTabId = null
                        selectedDockTab = PadInspectorTab.READER
                        activeModal = PadOverlayModalKind.INSPECTOR
                    }
                }
            }
            LaunchedEffect(activeModal) {
                if (activeModal == PadOverlayModalKind.SESSION_SWITCHER) {
                    runCatching { switcherSearchFocusRequester.requestFocus() }
                }
            }

            // Ensure secondary pane doesn't mirror primary session when switched
            LaunchedEffect(activeSessionId, secondarySessionId) {
                if (activeSessionId != null && secondarySessionId == activeSessionId) {
                    secondarySessionId = null
                }
            }

            val secondaryCommands = remember(secondarySessionId, remote) { SecondaryPaneCommands() }
            val openPrimarySession: (String) -> Unit = { id ->
                activeModal = PadOverlayModalKind.NONE
                focusedPane = PadPaneSlot.PRIMARY
                if (remote == null && (id == secondarySessionId || id == secondaryCommands.displayed?.id)) {
                    secondarySessionId = activeSessionId
                }
                shellCtx.callbacks.onSelectSession(id)
            }
            val openSecondarySession: (String) -> Unit = { id ->
                activeModal = PadOverlayModalKind.NONE
                if (activeSessionId == null) {
                    shellCtx.callbacks.onSelectSession(id)
                } else if (id == activeSessionId) {
                    focusedPane = PadPaneSlot.PRIMARY
                } else {
                    pickedRow = null
                    if (id != secondarySessionId) secondaryChatProbe.begin("chat_select", id)
                    secondarySessionId = id
                    secondaryPaneMode = PadSecondaryPaneMode.CHAT
                    updateSplit(true)
                    focusedPane = PadPaneSlot.SECONDARY
                }
            }
            val chooseDeskRow: (DeskSession) -> Unit = { row ->
                val host = index.resolveDeskHost(row.target)
                if (host?.hostId == index.active) {
                    openSecondarySession(row.target.sessionId)
                    if (secondarySessionId == row.target.sessionId) pickedRow = row
                } else if (host != null) {
                    activeModal = PadOverlayModalKind.NONE
                    pickedRow = row
                    secondarySessionId = null
                    secondaryPaneMode = PadSecondaryPaneMode.CHAT
                    updateSplit(true)
                    focusedPane = PadPaneSlot.SECONDARY
                }
            }
            val closeSplitPane: (PadPaneSlot) -> Unit = { slot ->
                pickedRow = null
                when (slot) {
                    PadPaneSlot.SECONDARY -> {
                        updateSplit(false)
                        secondarySessionId = null
                        focusedPane = PadPaneSlot.PRIMARY
                    }
                    PadPaneSlot.PRIMARY -> {
                        val promoteId = secondaryCommands.displayed?.id ?: secondarySessionId
                        updateSplit(false)
                        secondarySessionId = null
                        focusedPane = PadPaneSlot.PRIMARY
                        if (remote != null) {
                            pool?.openDeskSession(remote)
                        } else if (promoteId != null && promoteId != activeSessionId) {
                            shellCtx.callbacks.onSelectSession(promoteId)
                        }
                    }
                }
            }
            val swapSecondaryToPrimary: () -> Unit = {
                val secId = secondaryCommands.displayed?.id ?: secondarySessionId
                val prevPrimary = activeSessionId
                if (secId != null && secId != prevPrimary) {
                    secondarySessionId = prevPrimary
                    focusedPane = PadPaneSlot.PRIMARY
                    shellCtx.callbacks.onSelectSession(secId)
                }
            }
            val openInspectorTab: (PadInspectorTab) -> Unit = { tab ->
                selectedDockTab = tab
                selectedCustomTabId = null
                activeModal = PadOverlayModalKind.INSPECTOR
            }
            val openFocusedInspector: (PadInspectorTab) -> Unit = { tab ->
                if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) {
                    secondaryCommands.openInspector?.invoke(tab)
                } else {
                    openInspectorTab(tab)
                }
            }
            val openTopologyFor: (String?) -> Unit = { focusId ->
                topologyFocusSessionId = focusId ?: activeSessionId
                activeModal = PadOverlayModalKind.TOPOLOGY
            }
            val dismissActiveModal: () -> Boolean = {
                when {
                    auxiliaryDock.hasPanel -> {
                        auxiliaryDock.dismiss()
                        if (!auxiliaryDock.hasPanel && activeModal == PadOverlayModalKind.INSPECTOR) {
                            activeModal = PadOverlayModalKind.NONE
                        }
                        true
                    }
                    activeModal != PadOverlayModalKind.NONE -> {
                        activeModal = PadOverlayModalKind.NONE
                        true
                    }
                    else -> false
                }
            }

            val hasInspectorAlertFlow = remember(shellCtx.slices) {
                shellCtx.slices.runProgressSlice
                    .map { slice ->
                        slice.runProgress?.pendingApproval != null ||
                            slice.liveTools.any { it.state.equals("running", ignoreCase = true) } ||
                            slice.runProgress?.subagents?.any { it.status.lowercase(Locale.ROOT) in activeStates } == true
                    }
                    .distinctUntilChanged()
            }
            val hasInspectorAlert by hasInspectorAlertFlow.collectAsStateWithLifecycle(initialValue = false)
            val inspectorCurrentlyOpen = activeModal == PadOverlayModalKind.INSPECTOR || auxiliaryDock.hasPanel
            val togglePrimaryInspector: () -> Unit = {
                if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) {
                    secondaryCommands.openInspector?.invoke(selectedDockTab)
                } else {
                    activeModal = if (activeModal == PadOverlayModalKind.INSPECTOR || auxiliaryDock.hasPanel) {
                        if (auxiliaryDock.hasPanel) auxiliaryDock.dismissAll()
                        PadOverlayModalKind.NONE
                    } else {
                        PadOverlayModalKind.INSPECTOR
                    }
                }
            }

            val primaryBridge = remember(
                isSplitActive,
                activeSessionId,
                secondarySessionId,
                remote,
                inspectorCurrentlyOpen,
                hasInspectorAlert,
            ) {
                PadWorkbenchBridgeActions(
                    isLandscapePad = true,
                    isSplitActive = isSplitActive,
                    paneSlot = PadPaneSlot.PRIMARY,
                    onOpenHomeHub = { activeModal = PadOverlayModalKind.HOME_HUB },
                    onOpenTopology = openTopologyFor,
                    onOpenSessionSwitcher = { slot ->
                        switcherTargetPane = slot
                        activeModal = PadOverlayModalKind.SESSION_SWITCHER
                    },
                    onToggleSplit = {
                        updateSplit(!isSplitActive)
                        if (!isSplitActive) {
                            focusedPane = PadPaneSlot.PRIMARY
                        }
                    },
                    onCloseSplitPane = closeSplitPane,
                    onOpenInspectorPopover = openInspectorTab,
                    onOpenOutline = { openInspectorTab(PadInspectorTab.OUTLINE) },
                    onToggleInspector = togglePrimaryInspector,
                    onOpenSettings = shellCtx.callbacks.onOpenSettings,
                    inspectorOpen = inspectorCurrentlyOpen,
                    hasInspectorAlert = hasInspectorAlert,
                )
            }

            val topologyActions = remember(activeSessionId, secondarySessionId) {
                PadTopologyActions(
                    openTopology = openTopologyFor,
                    openInPrimary = openPrimarySession,
                    openInSecondarySplit = openSecondarySession,
                )
            }

            val handleShortcut: (PadShortcutAction) -> Unit = { action ->
                when (action) {
                    PadShortcutAction.SEND_DRAFT -> {
                        if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) secondaryCommands.sendDraft?.invoke()
                        else shellCtx.callbacks.onSendDraft()
                    }
                    PadShortcutAction.FOCUS_SEARCH -> {
                        if (activeSessionId == null) {
                            runCatching { homeSearchFocusRequester.requestFocus() }
                        } else {
                            switcherTargetPane = focusedPane
                            activeModal = PadOverlayModalKind.SESSION_SWITCHER
                        }
                    }
                    PadShortcutAction.NEW_SESSION -> shellCtx.callbacks.onCreateSession("codex")
                    PadShortcutAction.TOGGLE_LEFT_RAIL -> {
                        if (activeSessionId != null) {
                            activeModal = if (activeModal == PadOverlayModalKind.HOME_HUB) {
                                PadOverlayModalKind.NONE
                            } else {
                                PadOverlayModalKind.HOME_HUB
                            }
                        }
                    }
                    PadShortcutAction.TOGGLE_RIGHT_DOCK -> {
                        if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) {
                            secondaryCommands.openInspector?.invoke(selectedDockTab)
                        } else if (activeSessionId != null) {
                            activeModal = if (activeModal == PadOverlayModalKind.INSPECTOR) {
                                PadOverlayModalKind.NONE
                            } else {
                                PadOverlayModalKind.INSPECTOR
                            }
                        }
                    }
                    PadShortcutAction.SELECT_DOCK_TAB_1,
                    PadShortcutAction.SELECT_DOCK_TAB_2,
                    PadShortcutAction.SELECT_DOCK_TAB_3,
                    PadShortcutAction.SELECT_DOCK_TAB_4,
                    PadShortcutAction.SELECT_DOCK_TAB_5,
                    PadShortcutAction.SELECT_DOCK_TAB_6 -> {
                        val tab = action.toInspectorTab()
                        if (activeSessionId != null && tab != null) {
                            openFocusedInspector(tab)
                        }
                    }
                    PadShortcutAction.OPEN_SETTINGS -> shellCtx.callbacks.onOpenSettings()
                    PadShortcutAction.PREV_SESSION -> {
                        stepAdjacentSession(
                            sessions = directorySessions,
                            currentSessionId = if (focusedPane == PadPaneSlot.SECONDARY) secondarySessionId else activeSessionId,
                            delta = -1,
                            onSelectSession = if (focusedPane == PadPaneSlot.SECONDARY) openSecondarySession else openPrimarySession,
                        )
                    }
                    PadShortcutAction.NEXT_SESSION -> {
                        stepAdjacentSession(
                            sessions = directorySessions,
                            currentSessionId = if (focusedPane == PadPaneSlot.SECONDARY) secondarySessionId else activeSessionId,
                            delta = 1,
                            onSelectSession = if (focusedPane == PadPaneSlot.SECONDARY) openSecondarySession else openPrimarySession,
                        )
                    }
                    PadShortcutAction.ESCAPE -> {
                        dismissActiveModal()
                    }
                }
            }

            val secondarySession = selectedRow?.projection ?: remember(directorySessions, secondarySessionId) {
                secondarySessionId?.let { id -> directorySessions.firstOrNull { it.id == id } }
            }

            val primaryBackdropDemand = remember(activeSessionId) { mutableStateOf(activeSessionId != null) }
            val showHomeHubModal = activeSessionId != null && activeModal == PadOverlayModalKind.HOME_HUB
            val showSwitcherModal = activeModal == PadOverlayModalKind.SESSION_SWITCHER
            val showInspectorOverlay = activeSessionId != null &&
                (activeModal == PadOverlayModalKind.INSPECTOR || auxiliaryDock.hasPanel)
            val paneCovered = showHomeHubModal || showSwitcherModal || showInspectorOverlay ||
                activeModal == PadOverlayModalKind.TOPOLOGY || shellCtx.hostOverlayOpen
            val renderPolicy = LocalRenderPolicy.current
            val quietPolicy = remember(renderPolicy) { renderPolicy.copy(allowDecorativeAnimations = false) }
            val homeHubVisibility = updateTransition(showHomeHubModal, label = "padHomeHubVisibility")
            val switcherVisibility = updateTransition(showSwitcherModal, label = "padSwitcherVisibility")
            val inspectorVisibility = updateTransition(showInspectorOverlay, label = "padInspectorVisibility")
            // The dashboard filter, split command and open floating islands sample the shared canvas.
            val shellNeedsCanvas = activeSessionId == null || isSplitActive || shellCtx.hostOverlayOpen ||
                homeHubVisibility.hasVisibleContent || switcherVisibility.hasVisibleContent ||
                inspectorVisibility.hasVisibleContent
            val captureCanvas = tokens.capabilities.supportsLiveBackdrop && (shellNeedsCanvas || primaryBackdropDemand.value)
            val captureShellBackdropNow = paneCovered ||
                homeHubVisibility.hasVisibleContent || switcherVisibility.hasVisibleContent ||
                inspectorVisibility.hasVisibleContent

            // Editorial side margin in spacious single-pane landscape Pad utilizes the left gutter
            // beside assistant bubbles for timestamps & standalone expand/collapse triggers (P-2F9 / P-2JD).
            val replyMargin = if (!isSplitActive && widthDp >= 960f) 96.dp else 0.dp
            CompositionLocalProvider(
                LocalSecondaryDeskRow provides selectedRow,
                LocalDeskPicker provides chooseDeskRow,
                LocalWindowLayoutClass provides layout,
                LocalReplyMarginWidth provides replyMargin,
                LocalShellAuxiliaryDock provides auxiliaryDock,
                LocalPadWorkbenchBridge provides primaryBridge,
                LocalPadTopologyActions provides topologyActions,
                LocalPadSplitCodeHost provides splitCodeHost,
                LocalPadChatMaxWidth provides if (isSplitActive) Dp.Unspecified else PAD_CENTER_MAX_MEASURE_DP.dp,
            ) {
                surfaceProvider.ScreenBackdrop(
                    tokens = tokens,
                    captureContent = captureCanvas,
                ) {
                    CompositionLocalProvider(LocalUiBackdropProvidedByShell provides true) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padKeyboardShortcuts(
                                    slashMenuOpen = {
                                        if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) {
                                            secondaryCommands.slashMenuOpen?.invoke() == true
                                        } else {
                                            shellCtx.slashMenuOpen()
                                        }
                                    },
                                    onAction = handleShortcut,
                                ),
                        ) {
                            BackHandler(
                                enabled = !shellCtx.hostOverlayOpen &&
                                    (activeModal != PadOverlayModalKind.NONE || auxiliaryDock.hasPanel || isSplitActive)
                            ) {
                                if (!dismissActiveModal() && isSplitActive) {
                                    val next = PadSplitPaneState(
                                        isSplitActive = isSplitActive,
                                        splitRatio = splitRatio,
                                        secondaryMode = secondaryPaneMode,
                                        splitCodeRequest = splitCodeRequest,
                                        focusedPane = focusedPane,
                                    ).handleBack(hasSecondaryChat = secondarySessionId != null || remote != null)
                                    secondaryPaneMode = next.secondaryMode
                                    splitCodeRequest = next.splitCodeRequest
                                    if (next.isSplitActive != isSplitActive) updateSplit(next.isSplitActive)
                                    focusedPane = next.focusedPane
                                }
                            }

                            surfaceProvider.ViewportBackdropHost(
                                tokens = tokens,
                                captureContent = captureShellBackdropNow,
                                provideScreenBackdrop = false,
                                content = { _ ->
                            if (activeSessionId == null) {
                                // Clean full-canvas 2-column Bento dashboard on cold start (zero fixed sidebars)
                                PadHomeDashboard(
                                    directorySlice = shellCtx.slices.directorySlice,
                                    modalsHubSlice = shellCtx.slices.modalsHubSlice,
                                    activeSessionId = null,
                                    searchFocusRequester = homeSearchFocusRequester,
                                    onSelectSession = openPrimarySession,
                                    onCreateSession = shellCtx.callbacks.onCreateSession,
                                    onArchiveSession = shellCtx.callbacks.onArchiveSession,
                                    onLoadMoreSessions = shellCtx.callbacks.onLoadMoreSessions,
                                    onLoadPlatformSessions = shellCtx.callbacks.onLoadPlatformSessions,
                                    onLaunchPlatformBrowserBridge = shellCtx.callbacks.onLaunchPlatformBrowserBridge,
                                    onRefreshDirectory = shellCtx.callbacks.onRefreshDirectory,
                                    onOpenSettings = shellCtx.callbacks.onOpenSettings,
                                    onToggleNightMode = shellCtx.callbacks.onToggleNightMode,
                                    onOpenProjectHub = shellCtx.callbacks.onOpenProjectHub,
                                    onOpenArchitecture = shellCtx.callbacks.onOpenArchitecture,
                                    onOpenHeatmap = shellCtx.callbacks.onOpenHeatmap,
                                    onSearchQueryChange = shellCtx.callbacks.onSearchQueryChange,
                                    onOpenTopology = { openTopologyFor(null) },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                                )
                            } else {
                                // Zero-sidebar Landscape Command Workbench
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
                                ) {
                                    if (isSplitActive) {
                                        PadTopCommandBridge(
                                            activeSession = activeSession,
                                            runProgressSlice = shellCtx.slices.runProgressSlice,
                                            isSplitActive = isSplitActive,
                                            inspectorOpen = inspectorCurrentlyOpen,
                                            railOnRight = false,
                                            onOpenHomeHub = { activeModal = PadOverlayModalKind.HOME_HUB },
                                            onOpenTopology = { openTopologyFor(activeSessionId) },
                                            onOpenOutline = { openInspectorTab(PadInspectorTab.OUTLINE) },
                                            onToggleSplit = {
                                                updateSplit(!isSplitActive)
                                                if (!isSplitActive) focusedPane = PadPaneSlot.PRIMARY
                                            },
                                            onToggleInspector = {
                                                if (isSplitActive && focusedPane == PadPaneSlot.SECONDARY) {
                                                    secondaryCommands.openInspector?.invoke(selectedDockTab)
                                                } else {
                                                    activeModal = if (activeModal == PadOverlayModalKind.INSPECTOR) {
                                                        PadOverlayModalKind.NONE
                                                    } else {
                                                        PadOverlayModalKind.INSPECTOR
                                                    }
                                                }
                                            },
                                            onOpenSettings = shellCtx.callbacks.onOpenSettings,
                                            onOpenProgress = { shellCtx.continuity.showRunProgressSheet.value = true },
                                            onToggleRailSide = {},
                                            onCollapseRail = {},
                                        )
                                        HorizontalDivider(thickness = 0.5.dp, color = padShellDividerColor(tokens))
                                    }
                                    SideEffect { splitProbe.applied(isSplitActive, if (isSplitActive) "split_opened" else "split_closed") }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .performanceDraw(splitProbe),
                                    ) {
                                        CompositionLocalProvider(LocalUiTopStatusInsetConsumed provides true) {
                                            PadSplitWorkspace(
                                            activeSession = activeSession,
                                            activeSessionId = activeSessionId,
                                            secondarySession = secondarySession,
                                            directorySessions = directorySessions,
                                            isSplitActive = isSplitActive,
                                            focusedPane = focusedPane,
                                            paneCovered = paneCovered,
                                            primaryBackdropDemand = primaryBackdropDemand,
                                            primaryBridge = primaryBridge,
                                            secondaryCommands = secondaryCommands,
                                            secondaryChatProbe = secondaryChatProbe,
                                            renderPolicy = renderPolicy,
                                            quietPolicy = quietPolicy,
                                            onFocusPane = { focusedPane = it },
                                            onSwitchSession = { slot ->
                                                switcherTargetPane = slot
                                                activeModal = PadOverlayModalKind.SESSION_SWITCHER
                                            },
                                            onOpenPrimaryInspector = { openInspectorTab(PadInspectorTab.GOAL) },
                                            onOpenSecondaryInspector = { secondaryCommands.openInspector?.invoke(PadInspectorTab.SUBAGENTS) },
                                            onSelectSecondarySession = openSecondarySession,
                                            onSwapSecondaryToPrimary = swapSecondaryToPrimary,
                                            onCloseSplitPane = closeSplitPane,
                                            primaryContent = content,
                                            splitRatio = splitRatio,
                                            onSplitRatioChange = { next -> splitRatio = clampPadSplitRatio(next) },
                                            onSplitRatioReset = {
                                                splitRatio = PAD_SPLIT_RATIO_DEFAULT
                                                PadSplitRatioPrefs.save(context, PAD_SPLIT_RATIO_DEFAULT)
                                            },
                                            onSplitRatioCommit = {
                                                PadSplitRatioPrefs.save(context, splitRatio)
                                            },
                                            secondaryPaneMode = secondaryPaneMode,
                                            splitCodeRequest = splitCodeRequest,
                                            onSecondaryPaneModeChange = { mode ->
                                                secondaryPaneMode = mode
                                                focusedPane = PadPaneSlot.SECONDARY
                                            },
                                            onClearSplitCodeRequest = { splitCodeRequest = null },
                                            onOpenArchitectureDocs = shellCtx.callbacks.onOpenArchitecture,
                                            onSubmitReviewFeedback = shellCtx.callbacks.onSubmitReviewFeedback,
                                        )
                                        }
                                    }
                                }
                            }
                                },
                                overlay = {
                            PadShellOverlays(
                                shellCtx = shellCtx,
                                widthDp = widthDp,
                                heightDp = heightDp,
                                activeSessionId = activeSessionId,
                                secondarySessionId = secondarySessionId,
                                directorySessions = directorySessions,
                                activeModal = activeModal,
                                switcherTargetPane = switcherTargetPane,
                                topologyFocusSessionId = topologyFocusSessionId,
                                selectedDockTab = selectedDockTab,
                                selectedCustomTabId = selectedCustomTabId,
                                inspectorFullExpanded = inspectorFullExpanded,
                                auxiliaryDock = auxiliaryDock,
                                homeSearchFocusRequester = homeSearchFocusRequester,
                                switcherSearchFocusRequester = switcherSearchFocusRequester,
                                homeHubVisibility = homeHubVisibility,
                                switcherVisibility = switcherVisibility,
                                inspectorVisibility = inspectorVisibility,
                                showHomeHubModal = showHomeHubModal,
                                showSwitcherModal = showSwitcherModal,
                                showInspectorOverlay = showInspectorOverlay,
                                reduceMotion = reduceMotion,
                                topologyHost = topologyHost,
                                onDismissModal = { activeModal = PadOverlayModalKind.NONE },
                                onDismissInspector = {
                                    if (auxiliaryDock.hasPanel) auxiliaryDock.dismissAll()
                                    activeModal = PadOverlayModalKind.NONE
                                },
                                onSelectPrimarySession = openPrimarySession,
                                onSelectSecondarySession = openSecondarySession,
                                onOpenTopologyFor = openTopologyFor,
                                onSelectDockTab = { tab ->
                                    selectedDockTab = tab
                                    selectedCustomTabId = null
                                },
                                onSelectCustomTab = { id -> selectedCustomTabId = id },
                                onInspectorFullExpandedChange = { inspectorFullExpanded = it },
                            )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
