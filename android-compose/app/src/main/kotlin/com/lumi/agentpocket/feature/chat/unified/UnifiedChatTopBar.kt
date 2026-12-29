package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Single-copy chat top chrome driven purely by [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 * Supports both floating island chrome (including the Landscape Pad three-island dock) and
 * edge-to-edge editorial folio chrome, with optional [maxContentWidth] centering for wide tablet panes.
 */
@Composable
internal fun BoxScope.UnifiedChatTopBar(
    state: ChatProjection,
    continuity: ChatContinuity,
    onBack: () -> Unit,
    onToggleNight: () -> Unit,
    onCyclePalette: () -> Unit,
    onCycleStreamPace: () -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit = {},
    onToggleMapMode: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAppUpdate: () -> Unit,
    onStop: () -> Unit,
    onSessionMenu: (Boolean) -> Unit,
    onFetchOutline: () -> Unit,
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    onRefreshStatus: () -> Unit,
    session: SessionProjection,
    pureReadingMode: Boolean,
    onReadingModeChange: (Boolean) -> Unit,
    onHeightChange: (Int) -> Unit,
    browserPreview: @Composable () -> Unit = {},
    statusTopDp: Dp = 0.dp,
    hasModelSettings: Boolean,
    onOpenSessionInfo: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenRemoteModelControls: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)? = null,
    onOpenAntigravityPermissions: (() -> Unit)? = null,
    onOpenXmlTagRules: () -> Unit,
    subagents: SubagentCounts,
    chromeTuck: ImmersiveChromeBarBinding? = null,
    edgeLevel: () -> Int = { 0 },
    maxContentWidth: Dp = Dp.Unspecified,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val padBridge = LocalPadWorkbenchBridge.current
    val isLandscapePad = padBridge?.isLandscapePad == true
    val isPadSplitPane = isLandscapePad && padBridge?.isSplitActive == true
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val densityCacheKey = remember(appContext, session.id) {
        val sid = session.id.trim()
        if (sid.isEmpty()) "" else "${PairedHostRegistry.activeId(appContext)}:$sid"
    }
    val chromeDensityRev by ChatChromeDensityBus.revision.collectAsState()
    var chromeDensity by remember(densityCacheKey) {
        mutableStateOf(
            if (densityCacheKey.isEmpty()) {
                ChatChromeDensitySnapshot(
                    scope = ChatChromeDensityScope.DEFAULT,
                    topTier = ChatTopBarDensityTier.DEFAULT,
                    bottomTier = RunProgressDensityTier.DEFAULT,
                )
            } else {
                ChatChromeDensityBus.cachedOrNull(densityCacheKey) ?: runCatching {
                    PocketStore(appContext).use { store ->
                        ChatChromeDensityPolicy.readSnapshot(store, session.id)
                    }
                }.getOrDefault(
                    ChatChromeDensitySnapshot(
                        scope = ChatChromeDensityScope.DEFAULT,
                        topTier = ChatTopBarDensityTier.DEFAULT,
                        bottomTier = RunProgressDensityTier.DEFAULT,
                    ),
                ).also { loaded ->
                    ChatChromeDensityBus.seedIfAbsent(densityCacheKey, loaded)
                }
            },
        )
    }
    LaunchedEffect(densityCacheKey, session.id, chromeDensityRev) {
        if (densityCacheKey.isEmpty()) return@LaunchedEffect
        val cached = ChatChromeDensityBus.cachedOrNull(densityCacheKey)
        if (cached != null) {
            chromeDensity = cached
        } else {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    PocketStore(appContext).use { store ->
                        ChatChromeDensityPolicy.readSnapshot(store, session.id)
                    }
                }.getOrNull()
            }
            if (loaded != null) {
                ChatChromeDensityBus.seedIfAbsent(densityCacheKey, loaded)
                chromeDensity = loaded
            }
        }
    }
    val densityTier = chromeDensity.topTier
    val onSelectDensityTier: (ChatTopBarDensityTier) -> Unit = remember(densityCacheKey, session.id, appContext, haptics, coroutineScope) {
        { next ->
            val current = chromeDensity
            if (current.topTier != next) {
                val isGlobal = current.scope == ChatChromeDensityScope.GLOBAL_SYNC
                val optimistic = current.copy(
                    topTier = next,
                    epoch = if (isGlobal) current.epoch + 1L else current.epoch,
                )
                chromeDensity = optimistic
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                ChatChromeDensityBus.publish(densityCacheKey, optimistic, invalidateOthers = isGlobal)
                val sid = session.id.trim()
                if (sid.isNotEmpty()) {
                    coroutineScope.launch(Dispatchers.IO) {
                        runCatching {
                            PocketStore(appContext).use { store ->
                                ChatChromeDensityPolicy.writeTopTier(store, sid, next)
                            }
                        }
                    }
                }
            }
        }
    }
    val onSelectBottomDensityTier: (RunProgressDensityTier) -> Unit = remember(densityCacheKey, session.id, appContext, haptics, coroutineScope) {
        { next ->
            val current = chromeDensity
            if (current.bottomTier != next) {
                val isGlobal = current.scope == ChatChromeDensityScope.GLOBAL_SYNC
                val optimistic = current.copy(
                    bottomTier = next,
                    epoch = if (isGlobal) current.epoch + 1L else current.epoch,
                )
                chromeDensity = optimistic
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                ChatChromeDensityBus.publish(densityCacheKey, optimistic, invalidateOthers = isGlobal)
                val sid = session.id.trim()
                if (sid.isNotEmpty()) {
                    coroutineScope.launch(Dispatchers.IO) {
                        runCatching {
                            PocketStore(appContext).use { store ->
                                ChatChromeDensityPolicy.writeBottomTier(store, sid, next)
                            }
                        }
                    }
                }
            }
        }
    }
    val onSelectDensityScope: (ChatChromeDensityScope) -> Unit = remember(densityCacheKey, session.id, appContext, haptics, coroutineScope) {
        { nextScope ->
            val current = chromeDensity
            if (current.scope != nextScope) {
                val enteringGlobal = nextScope == ChatChromeDensityScope.GLOBAL_SYNC
                val optimistic = current.copy(
                    scope = nextScope,
                    epoch = if (enteringGlobal) current.epoch + 1L else current.epoch,
                )
                chromeDensity = optimistic
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                ChatChromeDensityBus.publish(densityCacheKey, optimistic, invalidateOthers = true)
                val sid = session.id.trim()
                coroutineScope.launch(Dispatchers.IO) {
                    runCatching {
                        PocketStore(appContext).use { store ->
                            ChatChromeDensityPolicy.setScope(
                                store = store,
                                sessionId = sid,
                                newScope = nextScope,
                                activeTopTier = current.topTier,
                                activeBottomTier = current.bottomTier,
                            )
                        }
                    }
                }
            }
        }
    }
    val onApplyGlobalDensityOverride: () -> Unit = remember(densityCacheKey, appContext, haptics, coroutineScope) {
        {
            val current = chromeDensity
            val optimistic = current.copy(epoch = current.epoch + 1L)
            chromeDensity = optimistic
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            ChatChromeDensityBus.publish(densityCacheKey, optimistic, invalidateOthers = true)
            coroutineScope.launch(Dispatchers.IO) {
                runCatching {
                    PocketStore(appContext).use { store ->
                        ChatChromeDensityPolicy.applyGlobalOverride(
                            store = store,
                            topTier = current.topTier,
                            bottomTier = current.bottomTier,
                        )
                    }
                }
            }
        }
    }
    val densityControl = remember(
        isLandscapePad,
        chromeDensity,
        onSelectDensityTier,
        onSelectBottomDensityTier,
        onSelectDensityScope,
        onApplyGlobalDensityOverride,
    ) {
        if (isLandscapePad) {
            null
        } else {
            ChatTopBarDensityControl(
                scope = chromeDensity.scope,
                tier = chromeDensity.topTier,
                bottomTier = chromeDensity.bottomTier,
                onSelect = onSelectDensityTier,
                onSelectBottom = onSelectBottomDensityTier,
                onSelectScope = onSelectDensityScope,
                onApplyGlobalOverride = onApplyGlobalDensityOverride,
            )
        }
    }

    var showRenameDialog by continuity.showRenameDialog
    var showOutlineSheet by continuity.showOutlineSheet
    var showModelSettingsSheet by continuity.showModelSettingsSheet
    val showHeaderMenu by continuity.showHeaderMenu
    var showSubagentsSheet by continuity.showSubagentsSheet
    var showRunProgressSheet by continuity.showRunProgressSheet

    val isSecondary = session.isSecondarySession()
    val secondarySessionRunning = isSecondary && isChatSessionRunning(
        chatStatus = state.chatStatus,
        sessionStatus = session.status,
        runProgress = state.runProgress,
    )
    val openSubagentDashboard: () -> Unit = {
        when {
            isLandscapePad && subagents.total > 0 -> {
                padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.SUBAGENTS)
            }
            isLandscapePad && (state.runProgress != null || state.lastCompletedRunProgress != null ||
                state.liveTools.isNotEmpty() || state.planSteps.isNotEmpty()) -> {
                padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.PROGRESS)
            }
            isLandscapePad -> {
                onRefreshStatus()
                padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.TELEMETRY)
            }
            subagents.total > 0 -> showSubagentsSheet = true
            state.runProgress != null || state.lastCompletedRunProgress != null ||
                state.liveTools.isNotEmpty() || state.planSteps.isNotEmpty() -> {
                showRunProgressSheet = true
            }
            else -> {
                onRefreshStatus()
                showModelSettingsSheet = true
            }
        }
    }

    if (!tokens.capabilities.floatingChrome && !isLandscapePad && statusTopDp > 0.dp) {
        UnifiedTopBarEdgeScrim(
            statusTopDp = statusTopDp,
            pureReadingMode = pureReadingMode,
            chromeTuck = chromeTuck,
            night = tokens.night,
        )
    }

    val widthCapModifier = if (maxContentWidth != Dp.Unspecified) {
        Modifier.widthIn(max = maxContentWidth)
    } else {
        Modifier
    }

    val reduceMotion = LocalReduceMotion.current
    AnimatedVisibility(
        visible = !pureReadingMode,
        enter = if (reduceMotion) fadeIn(tween(80)) else fadeIn() + slideInVertically { -it / 2 },
        exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut() + slideOutVertically { -it / 2 },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth(),
    ) {
        val openPermissions: (() -> Unit)? = when (session.permissionEditor) {
            ComposerPermissionPlatform.CODEX -> onOpenCodexPermissions
            ComposerPermissionPlatform.ANTIGRAVITY -> onOpenAntigravityPermissions
            null -> null
        }

        val trailingActions: @Composable () -> Unit = {
            CompositionLocalProvider(LocalChatTopBarDensityControl provides densityControl) {
                UnifiedTopBarTrailingActions(
                    state = state,
                    session = session,
                    tokens = tokens,
                    provider = provider,
                    showHeaderMenu = showHeaderMenu,
                    showOutlineSheet = showOutlineSheet,
                    subagents = subagents,
                    secondarySessionRunning = secondarySessionRunning,
                    isLandscapePad = isLandscapePad,
                    padBridge = padBridge,
                    onReadingModeChange = onReadingModeChange,
                    onToggleLandscape = onToggleLandscape,
                    onSessionMenu = onSessionMenu,
                    onOpenAppUpdate = onOpenAppUpdate,
                    onOpenSearch = onOpenSearch,
                    onOpenDocs = { continuity.showSessionDocsSheet.value = true },
                    onFetchOutline = onFetchOutline,
                    onShowOutlineSheet = { showOutlineSheet = true },
                    onOpenRemoteModelControls = onOpenRemoteModelControls,
                    onOpenCodexPermissions = onOpenCodexPermissions,
                    onOpenAntigravityPermissions = onOpenAntigravityPermissions,
                    onOpenXmlTagRules = onOpenXmlTagRules,
                    onOpenSubagentDashboard = openSubagentDashboard,
                    onToggleMapMode = onToggleMapMode,
                    onToggleNight = onToggleNight,
                    onCyclePalette = onCyclePalette,
                    onCycleStreamPace = onCycleStreamPace,
                    onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                    onRenameRequest = { showRenameDialog = true },
                    onOpenSettings = onOpenSettings,
                    onOpenDeviceSend = { continuity.showDeviceSendSheet.value = true },
                    onStop = onStop,
                )
            }
        }

        val headerBody: @Composable ColumnScope.() -> Unit = {
            if (!isLandscapePad) {
                UnifiedPhoneChatTopBarContent(
                    state = state,
                    session = session,
                    continuity = continuity,
                    tokens = tokens,
                    hasModelSettings = hasModelSettings,
                    subagents = subagents,
                    openPermissions = openPermissions,
                    densityTier = densityTier,
                    onDensityTierChange = onSelectDensityTier,
                    onBack = onBack,
                    onOpenSessionInfo = onOpenSessionInfo,
                    onOpenSubagentDashboard = openSubagentDashboard,
                    onOpenModelPanel = onOpenModelPanel,
                    onOpenContextPanel = onOpenContextPanel,
                    trailingActions = trailingActions,
                )
            } else {
                UnifiedPadChatTopBarContent(
                    state = state,
                    session = session,
                    continuity = continuity,
                    tokens = tokens,
                    isPadSplitPane = isPadSplitPane,
                    padBridge = padBridge,
                    hasModelSettings = hasModelSettings,
                    subagents = subagents,
                    openPermissions = openPermissions,
                    onOpenSubagentDashboard = openSubagentDashboard,
                    onOpenModelPanel = onOpenModelPanel,
                    trailingActions = trailingActions,
                )
            }
            browserPreview()
        }

        val chromeContent: @Composable () -> Unit = {
            UnifiedTopBarSurfaceHost(
                sessionId = session.id,
                tokens = tokens,
                provider = provider,
                isLandscapePad = isLandscapePad,
                isPadSplitPane = isPadSplitPane,
                densityTier = densityTier,
                padBridge = padBridge,
                widthCapModifier = widthCapModifier,
                edgeLevel = edgeLevel,
                onHeightChange = onHeightChange,
                trailingActions = trailingActions,
                headerBody = headerBody,
            )
        }

        if (chromeTuck != null) {
            ImmersiveTuckableChromeBar(binding = chromeTuck, content = chromeContent)
        } else {
            chromeContent()
        }
    }
}

@Composable
private fun BoxScope.UnifiedTopBarEdgeScrim(
    statusTopDp: Dp,
    pureReadingMode: Boolean,
    chromeTuck: ImmersiveChromeBarBinding?,
    night: Boolean,
) {
    val scrimBg = MaterialTheme.colorScheme.background
    val topChromeTucked = chromeTuck?.side != null && chromeTuck.side != ChromeTuckSide.NONE
    val topScrimHeight by animateDpAsState(
        targetValue = statusTopDp + if (pureReadingMode || topChromeTucked) 18.dp else 46.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "unifiedTopScrimHeight",
    )
    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(topScrimHeight)
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to scrimBg.copy(alpha = if (night) 0.98f else 0.96f),
                        0.62f to scrimBg.copy(alpha = if (night) 0.80f else 0.78f),
                        1.0f to Color.Transparent,
                    ),
                ),
            ),
    )
}

@Composable
private fun UnifiedTopBarSurfaceHost(
    sessionId: String,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    isLandscapePad: Boolean,
    isPadSplitPane: Boolean,
    densityTier: ChatTopBarDensityTier,
    padBridge: PadWorkbenchBridgeActions?,
    widthCapModifier: Modifier,
    edgeLevel: () -> Int,
    onHeightChange: (Int) -> Unit,
    trailingActions: @Composable () -> Unit,
    headerBody: @Composable ColumnScope.() -> Unit,
) {
    if (tokens.capabilities.floatingChrome) {
        val compactPadTrio = isLandscapePad && !isPadSplitPane && padBridge != null
        val glassTopPad = when {
            isLandscapePad -> 4.dp
            densityTier == ChatTopBarDensityTier.MINIMAL_NUMERIC -> 3.dp
            densityTier == ChatTopBarDensityTier.COMPACT_SINGLE -> 4.dp
            else -> 8.dp
        }
        val glassBottomPad = when {
            isLandscapePad -> 4.dp
            densityTier == ChatTopBarDensityTier.FULL_EXPANDED -> 3.dp
            else -> 2.dp
        }
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { onHeightChange(it.height) }
                .then(if (isLandscapePad) Modifier else Modifier.statusBarsPadding())
                .padding(
                    horizontal = tokens.metrics.chromeHorizontalMargin,
                    vertical = 6.dp,
                ),
        ) {
            if (compactPadTrio && padBridge != null) {
                UnifiedPadThreeIslandTopDock(
                    sessionId = sessionId,
                    padBridge = padBridge,
                    tokens = tokens,
                    provider = provider,
                    trailingActions = trailingActions,
                    centerContent = headerBody,
                )
            } else {
                Column(
                    modifier = Modifier
                        .then(widthCapModifier)
                        .fillMaxWidth()
                        .let { mod -> with(provider) { mod.chromeBarSurface(tokens = tokens, topBar = true, focused = false, edgeLevel = edgeLevel) } }
                        .padding(
                            start = ChatTopBarMetrics.GLASS_INNER_HORIZONTAL_PADDING_DP.dp,
                            end = ChatTopBarMetrics.GLASS_INNER_HORIZONTAL_PADDING_DP.dp,
                            top = glassTopPad,
                            bottom = glassBottomPad,
                        ),
                    content = headerBody,
                )
            }
        }
    } else {
        val dockedTopPad = when {
            isLandscapePad -> 2.dp
            densityTier == ChatTopBarDensityTier.MINIMAL_NUMERIC -> 2.dp
            densityTier == ChatTopBarDensityTier.COMPACT_SINGLE -> 4.dp
            else -> 6.dp
        }
        val dockedBottomPad = when {
            isLandscapePad -> 2.dp
            densityTier == ChatTopBarDensityTier.FULL_EXPANDED -> 3.dp
            else -> 2.dp
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { onHeightChange(it.height) }
                .let { mod -> with(provider) { mod.chromeBarSurface(tokens = tokens, topBar = true, focused = false, edgeLevel = edgeLevel) } }
                .then(if (isLandscapePad) Modifier else Modifier.statusBarsPadding()),
        ) {
            Column(
                modifier = Modifier
                    .then(widthCapModifier)
                    .fillMaxWidth()
                    .padding(
                        start = ChatTopBarMetrics.PAPER_HORIZONTAL_PADDING_DP.dp,
                        end = ChatTopBarMetrics.PAPER_HORIZONTAL_PADDING_DP.dp,
                        top = dockedTopPad,
                        bottom = dockedBottomPad,
                    ),
                content = headerBody,
            )
            Box(
                modifier = Modifier
                    .then(widthCapModifier)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
            ) {
                provider.ChromeDivider(tokens)
            }
        }
    }
}
