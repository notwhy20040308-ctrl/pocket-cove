package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import kotlinx.coroutines.flow.StateFlow
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal enum class PadHomeSessionFilter {
    ALL,
    PINNED,
    RECENT,
    RUNNING,
}

private val PAD_HOME_MAX_CONTENT_WIDTH = 1360.dp

@Composable
internal fun PadHomeDashboard(
    directorySlice: StateFlow<DirectorySlice>,
    modalsHubSlice: StateFlow<ModalsHubSlice>,
    activeSessionId: String?,
    searchFocusRequester: FocusRequester,
    onSelectSession: (String) -> Unit,
    onCreateSession: (String) -> Unit,
    onArchiveSession: (String) -> Unit,
    onLoadMoreSessions: () -> Unit,
    onRefreshDirectory: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleNightMode: () -> Unit,
    onOpenProjectHub: (Int) -> Unit,
    onOpenHeatmap: (String?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenArchitecture: () -> Unit = {},
    onLoadPlatformSessions: (String, Boolean) -> Unit = { _, _ -> },
    onLaunchPlatformBrowserBridge: (String) -> Unit = {},
    embeddedInModal: Boolean = false,
    onDismissModal: (() -> Unit)? = null,
    onOpenInSplit: ((String) -> Unit)? = null,
    onOpenTopology: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val effectiveHubEnabled = LocalEngineeringHubController.current.enabled
    remember { HomeBentoBuiltInWidgets.ensureRegistered() }
    LaunchedEffect(Unit) {
        HomeBentoBuiltInWidgets.ensureRegistered()
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf(PadHomeSessionFilter.ALL) }
    var platformFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var externalRefreshNonce by remember { mutableIntStateOf(0) }
    val handleRefresh: () -> Unit = {
        externalRefreshNonce++
        onRefreshDirectory()
        platformFilter?.let { onLoadPlatformSessions(it, true) }
    }

    val togglePlatformFilter: (String) -> Unit = { platform ->
        val next = if (platformFilter == platform) null else platform
        platformFilter = next
        if (next != null) {
            onLoadPlatformSessions(next, false)
        }
    }
    LaunchedEffect(platformFilter) {
        val selected = platformFilter
        if (selected != null) {
            onLoadPlatformSessions(selected, false)
        }
    }
    val homeWidgetContext = remember(
        directorySlice,
        modalsHubSlice,
        effectiveHubEnabled,
        platformFilter,
        onRefreshDirectory,
        onOpenHeatmap,
        onOpenProjectHub,
        onOpenSettings,
        onDismissModal,
        onOpenArchitecture,
        onOpenTopology,
        onCreateSession,
    ) {
        HomeBentoWidgetContext(
            directorySlice = directorySlice,
            modalsHubSlice = modalsHubSlice,
            actions = HomeBentoActions(
                onRefreshDirectory = onRefreshDirectory,
                onSelectPlatform = togglePlatformFilter,
                onOpenHeatmap = onOpenHeatmap,
                onOpenProjectHub = onOpenProjectHub,
                onOpenSettings = onOpenSettings,
                onDismissModal = onDismissModal,
                onOpenArchitecture = onOpenArchitecture,
                onOpenTopology = onOpenTopology,
                onCreateSession = onCreateSession,
            ),
            selectedPlatform = platformFilter,
            effectiveHubEnabled = effectiveHubEnabled,
        )
    }

    val updateSearch: (String) -> Unit = { next ->
        searchQuery = next
        onSearchQueryChange(next)
    }

    val useFloatingCommandOverlay = !embeddedInModal && tokens.capabilities.floatingChrome

    @Composable
    fun DashboardBody(
        topContentPadding: Dp,
        onScrollInProgressChanged: ((Boolean) -> Unit)?,
        bodyModifier: Modifier,
    ) {
        Box(
            modifier = bodyModifier,
            contentAlignment = Alignment.TopCenter,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = PAD_HOME_MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(horizontal = if (embeddedInModal) 16.dp else 20.dp),
            ) {
                val twoColumn = maxWidth >= 620.dp
                val scrollStateFlags = remember(onScrollInProgressChanged, twoColumn) { BooleanArray(2) }
                val onPrimaryScrollChanged: ((Boolean) -> Unit)? = remember(onScrollInProgressChanged, scrollStateFlags) {
                    if (onScrollInProgressChanged == null) {
                        null
                    } else {
                        { scrolling ->
                            if (scrollStateFlags[0] != scrolling) {
                                scrollStateFlags[0] = scrolling
                                onScrollInProgressChanged(scrollStateFlags[0] || scrollStateFlags[1])
                            }
                        }
                    }
                }
                val onSecondaryScrollChanged: ((Boolean) -> Unit)? = remember(onScrollInProgressChanged, scrollStateFlags) {
                    if (onScrollInProgressChanged == null) {
                        null
                    } else {
                        { scrolling ->
                            if (scrollStateFlags[1] != scrolling) {
                                scrollStateFlags[1] = scrolling
                                onScrollInProgressChanged(scrollStateFlags[0] || scrollStateFlags[1])
                            }
                        }
                    }
                }
                DisposableEffect(onScrollInProgressChanged, scrollStateFlags) {
                    onDispose {
                        if (scrollStateFlags[0] || scrollStateFlags[1]) {
                            scrollStateFlags[0] = false
                            scrollStateFlags[1] = false
                            onScrollInProgressChanged?.invoke(false)
                        }
                    }
                }
                if (twoColumn) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        PadHomeSessionsColumn(
                            directorySlice = directorySlice,
                            activeSessionId = activeSessionId,
                            selectedFilter = selectedFilter,
                            onSelectFilter = { selectedFilter = it },
                            platformFilter = platformFilter,
                            onClearPlatformFilter = { platformFilter = null },
                            searchQuery = searchQuery,
                            onSelectSession = onSelectSession,
                            onOpenInSplit = onOpenInSplit,
                            onArchiveSession = onArchiveSession,
                            onLoadMoreSessions = onLoadMoreSessions,
                            onLaunchPlatformBrowserBridge = onLaunchPlatformBrowserBridge,
                            onSearchQueryChange = updateSearch,
                            onDismissModal = onDismissModal,
                            externalRefreshNonce = externalRefreshNonce,
                            onScrollInProgressChanged = onPrimaryScrollChanged,
                            modifier = Modifier
                                .weight(0.50f)
                                .fillMaxHeight()
                                .padding(top = topContentPadding, bottom = 14.dp),
                        )
                        PadHomeBentoRightColumn(
                            directorySlice = directorySlice,
                            modalsHubSlice = modalsHubSlice,
                            effectiveHubEnabled = effectiveHubEnabled,
                            selectedPlatform = platformFilter,
                            onSelectPlatform = togglePlatformFilter,
                            onOpenHeatmap = onOpenHeatmap,
                            onOpenProjectHub = onOpenProjectHub,
                            onOpenArchitecture = onOpenArchitecture,
                            onRefreshDirectory = onRefreshDirectory,
                            onOpenSettings = onOpenSettings,
                            onDismissModal = onDismissModal,
                            onOpenTopology = onOpenTopology,
                            onCreateSession = onCreateSession,
                            topContentPadding = topContentPadding,
                            bottomContentPadding = 14.dp,
                            onScrollInProgressChanged = onSecondaryScrollChanged,
                            modifier = Modifier
                                .weight(0.50f)
                                .fillMaxHeight(),
                        )
                    }
                } else {
                    PadHomeScrollColumn(
                        modifier = Modifier.fillMaxSize(),
                        topContentPadding = topContentPadding,
                        bottomContentPadding = 14.dp,
                        onScrollInProgressChanged = onPrimaryScrollChanged,
                    ) {
                        PadHomeBentoWidgetDeck(
                            widgetContext = homeWidgetContext,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        PadHomeSessionsColumn(
                            directorySlice = directorySlice,
                            activeSessionId = activeSessionId,
                            selectedFilter = selectedFilter,
                            onSelectFilter = { selectedFilter = it },
                            platformFilter = platformFilter,
                            onClearPlatformFilter = { platformFilter = null },
                            searchQuery = searchQuery,
                            onSelectSession = onSelectSession,
                            onOpenInSplit = onOpenInSplit,
                            onArchiveSession = onArchiveSession,
                            onLoadMoreSessions = onLoadMoreSessions,
                            onLaunchPlatformBrowserBridge = onLaunchPlatformBrowserBridge,
                            onSearchQueryChange = updateSearch,
                            onDismissModal = onDismissModal,
                            externalRefreshNonce = externalRefreshNonce,
                            onScrollInProgressChanged = onSecondaryScrollChanged,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(460.dp),
                        )
                    }
                }
            }
        }
    }

    if (useFloatingCommandOverlay) {
        // Real floating CHROME Liquid Glass command islands over live GLES 3.0 / Kyant backdrop capture.
        Box(modifier = modifier.fillMaxSize()) {
            surfaceProvider.ViewportBackdropHost(
                tokens = tokens,
                captureContent = true,
                provideScreenBackdrop = true,
                content = { onScrollInProgress ->
                    DashboardBody(
                        topContentPadding = 72.dp,
                        onScrollInProgressChanged = onScrollInProgress,
                        bodyModifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    )
                },
                overlay = {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(top = 4.dp),
                    ) {
                        PadHomeCommandBar(
                            directorySlice = directorySlice,
                            modalsHubSlice = modalsHubSlice,
                            effectiveHubEnabled = effectiveHubEnabled,
                            searchQuery = searchQuery,
                            searchFocusRequester = searchFocusRequester,
                            embeddedInModal = false,
                            onSearchChange = updateSearch,
                            onRefresh = handleRefresh,
                            onCreateSession = { onCreateSession(platformFilter ?: "codex") },
                            onOpenTopology = onOpenTopology,
                            onOpenProjectHub = { onOpenProjectHub(0) },
                            onOpenArchitecture = onOpenArchitecture,
                            onToggleNightMode = onToggleNightMode,
                            onOpenSettings = onOpenSettings,
                            onDismissModal = onDismissModal,
                        )
                    }
                },
            )
        }
    } else {
        val outerModifier = if (embeddedInModal) {
            modifier.fillMaxSize()
        } else {
            modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        }
        Column(modifier = outerModifier) {
            PadHomeCommandBar(
                directorySlice = directorySlice,
                modalsHubSlice = modalsHubSlice,
                effectiveHubEnabled = effectiveHubEnabled,
                searchQuery = searchQuery,
                searchFocusRequester = searchFocusRequester,
                embeddedInModal = embeddedInModal,
                onSearchChange = updateSearch,
                onRefresh = handleRefresh,
                onCreateSession = { onCreateSession(platformFilter ?: "codex") },
                onOpenTopology = onOpenTopology,
                onOpenProjectHub = { onOpenProjectHub(0) },
                onOpenArchitecture = onOpenArchitecture,
                onToggleNightMode = onToggleNightMode,
                onOpenSettings = onOpenSettings,
                onDismissModal = onDismissModal,
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = padShellDividerColor(tokens),
            )
            DashboardBody(
                topContentPadding = 14.dp,
                onScrollInProgressChanged = null,
                bodyModifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        }
    }
}
