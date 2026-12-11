package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.ui.contract.host.LocalUiBackdropProvidedByShell
import com.lumi.agentpocket.ui.contract.host.LocalUiTopStatusInsetConsumed
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun UnifiedChatScreen(
    state: ChatProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    controller: ChatScreenController,
    maxContentWidth: Dp = Dp.Unspecified,
    topBarContent: @Composable (edgeLevel: () -> Int, onMeasuredHeight: (Int) -> Unit) -> Unit,
    composerContent: @Composable (edgeLevel: () -> Int, onMeasuredHeight: (Int) -> Unit) -> Unit,
    outlineSheetContent: @Composable (onDismiss: () -> Unit) -> Unit = {},
    overlaySheetsContent: @Composable () -> Unit = {},
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val night = tokens.night
    val palette = tokens.palette

    val actions = controller.actions
    val composer = actions.composer
    val queue = actions.queue
    val inspect = actions.inspect
    val density = LocalDensity.current
    val orchestrator = controller.orchestrator
    val snapshot = controller.snapshot
    val session = snapshot.session
    val chromeState = snapshot.chromeState
    val pureReadingMode = snapshot.pureReadingMode
    val openSubagentDashboard: () -> Unit = remember(orchestrator) { { orchestrator.openSubagentDashboard() } }
    val onOpenOutlineStable: () -> Unit = remember(continuity, inspect) {
        { continuity.openOutline(inspect::fetchOutline) }
    }
    val onViewProcessStable: (PocketModels.TurnNode) -> Unit = remember(inspect) {
        { node -> inspect.openProcess(node.id) }
    }
    val onImageTapStable: (SharedAttachment) -> Unit = remember(continuity) {
        { att -> continuity.openedAttachment.value = att }
    }
    val onRichMediaTapStable: (OpenedRichMediaImage) -> Unit = remember(continuity) {
        { media -> continuity.openedRichMedia.value = media }
    }
    val onOpenMarkdownDocStable: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit = remember(continuity) {
        { req -> continuity.openedReaderRequest.value = req }
    }
    val topChromeController = rememberImmersiveChromeBarController(session.id)
    val bottomChromeController = rememberImmersiveChromeBarController(session.id)
    val inChatSearch = controller.search
    val openExternalLink = controller.openExternalLink
    val reduceMotion = LocalReduceMotion.current

    // Track scroll-edge shadows strictly for docked (non-floating) chrome skins (zero overhead in floating mode).
    val edgesState = if (!tokens.capabilities.floatingChrome) {
        remember(session.id, state.chatOpenNonce) { mutableStateOf(JournalEdgeLevels()) }
    } else {
        null
    }
    val onEdgeLevelsStable: (JournalEdgeLevels) -> Unit = remember(edgesState) {
        { levels -> edgesState?.value = levels }
    }

    var topBarMeasuredHeightPx by remember { mutableIntStateOf(0) }
    var topBarOuterHeightPx by remember { mutableIntStateOf(0) }
    var composerMeasuredHeightPx by remember { mutableIntStateOf(0) }
    var composerOuterHeightPx by remember { mutableIntStateOf(0) }

    val statusTopDp = if (LocalUiTopStatusInsetConsumed.current) {
        0.dp
    } else {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    }
    val fullscreenImmersive = LocalFullscreenModeController.current.enabled
    val applyStatusFadeMask = ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive,
    )
    val effectiveStatusTopDp = ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(
        statusTopDp = statusTopDp.value,
        fullscreenImmersive = fullscreenImmersive,
    ).dp
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val effectiveTopHeightPx = maxOf(topBarOuterHeightPx, topBarMeasuredHeightPx)
    val effectiveComposerHeightPx = maxOf(composerOuterHeightPx, composerMeasuredHeightPx)
    val topBarPadDp = if (effectiveTopHeightPx > 0) {
        with(density) { effectiveTopHeightPx.toDp() }
    } else {
        effectiveStatusTopDp + if (tokens.capabilities.floatingChrome) 96.dp else 86.dp
    }
    // Avoid subscribing UnifiedChatScreen's outer composition scope to every IME animation frame once
    // the composer has reported its measured height (which already incorporates imePadding()).
    val composerPadDp = if (effectiveComposerHeightPx > 0) {
        with(density) { effectiveComposerHeightPx.toDp() }
    } else {
        val imeBottomDp = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        maxOf(navBottomDp, imeBottomDp) + if (tokens.capabilities.floatingChrome) 116.dp else 106.dp
    }

    val paddingAnimSpec = if (reduceMotion) {
        tween<Dp>(durationMillis = 80, easing = FastOutSlowInEasing)
    } else {
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    }
    // Keep animated padding values inside State holders so spring ticks only recompose narrow leaf
    // consumers (ProjectIdeasEdge & UnifiedMessageStream) instead of the full UnifiedChatScreen tree.
    val animatedTopPaddingState = animateDpAsState(
        targetValue = when {
            pureReadingMode -> effectiveStatusTopDp + if (tokens.capabilities.floatingChrome) 14.dp else 12.dp
            chromeState.isTopTucked -> effectiveStatusTopDp + if (tokens.capabilities.floatingChrome) 12.dp else 8.dp
            inChatSearch.open && !state.useMapMode -> topBarPadDp + 64.dp
            else -> topBarPadDp + if (tokens.capabilities.floatingChrome) 6.dp else 10.dp
        },
        animationSpec = paddingAnimSpec,
        label = "unifiedStreamTopPad",
    )
    val bottomChromeExpandedFractionState = androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pureReadingMode || chromeState.isBottomTucked) 0f else 1f,
        animationSpec = if (reduceMotion) {
            tween(durationMillis = 80, easing = FastOutSlowInEasing)
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        },
        label = "unifiedStreamBottomMode",
    )
    val collapsedBottomPadDp = if (pureReadingMode) navBottomDp + 24.dp else navBottomDp + 12.dp
    val expandedBottomPadDp = composerPadDp + if (tokens.capabilities.floatingChrome) 10.dp else 12.dp

    val topEdgeCompact = pureReadingMode || chromeState.isTopTucked
    val bottomEdgeCompact = pureReadingMode || chromeState.isBottomTucked
    val backdropProvidedByShell = LocalUiBackdropProvidedByShell.current

    val topEdgeLevel: () -> Int = remember(pureReadingMode, chromeState.isTopTucked, edgesState) {
        { if (pureReadingMode || chromeState.isTopTucked) 0 else edgesState?.value?.top ?: 0 }
    }
    val bottomEdgeLevel: () -> Int = remember(pureReadingMode, chromeState.isBottomTucked, edgesState) {
        { if (pureReadingMode || chromeState.isBottomTucked) 0 else edgesState?.value?.bottom ?: 0 }
    }
    val onTopBarMeasuredHeight: (Int) -> Unit = remember { { measuredPx -> topBarMeasuredHeightPx = measuredPx } }
    val onComposerMeasuredHeight: (Int) -> Unit = remember { { measuredPx -> composerMeasuredHeightPx = measuredPx } }

    val layerCOverlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        provider.ProvideSkinIndication(tokens) {
            Box(modifier = Modifier.fillMaxSize()) {
                val topChromeBinding = ImmersiveChromeBarBinding(
                    side = chromeState.topSide,
                    enabled = snapshot.topChromeTuckEnabled,
                    controller = topChromeController,
                    onSideChange = orchestrator::onTopChromeSideChange,
                )
                val bottomChromeBinding = ImmersiveChromeBarBinding(
                    side = chromeState.bottomSide,
                    enabled = snapshot.bottomChromeTuckEnabled,
                    controller = bottomChromeController,
                    onSideChange = orchestrator::onBottomChromeSideChange,
                )

                if (!state.useMapMode) {
                    provider.TopScrollEdge(
                        tokens = tokens,
                        statusTopDp = statusTopDp,
                        compact = topEdgeCompact,
                        applyStatusFadeMask = applyStatusFadeMask,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(),
                ) {
                    ImmersiveTuckableChromeBar(
                        binding = topChromeBinding,
                        modifier = Modifier.onSizeChanged { size ->
                            if (size.height > 0) topBarOuterHeightPx = size.height
                        },
                    ) {
                        topBarContent(topEdgeLevel, onTopBarMeasuredHeight)
                    }
                }

                AnimatedVisibility(
                    visible = inChatSearch.open && !pureReadingMode && !state.useMapMode,
                    enter = fadeIn(tween(120)) + expandVertically(),
                    exit = fadeOut(tween(100)) + shrinkVertically(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = if (chromeState.isTopTucked) effectiveStatusTopDp + 4.dp else topBarPadDp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(
                            modifier = if (maxContentWidth != Dp.Unspecified) {
                                Modifier.widthIn(max = maxContentWidth).fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth()
                            },
                        ) {
                            ChatInChatSearchBar(
                                query = inChatSearch.query,
                                localMatchesCount = inChatSearch.localMatches.size,
                                activeMatchIndex = inChatSearch.activeMatchIndex,
                                remoteSearch = state.chatMessageSearch,
                                loadedMessageIds = inChatSearch.loadedMessageIds,
                                hasOlderMessages = state.hasOlderMessages,
                                offlineDemoMode = state.offlineDemoMode,
                                paper = !tokens.capabilities.floatingChrome,
                                night = night,
                                palette = palette,
                                onQueryChange = inChatSearch.onQueryChange,
                                onPrevMatch = inChatSearch.onPrev,
                                onNextMatch = inChatSearch.onNext,
                                onSearchOlderNow = inChatSearch.onSearchOlderNow,
                                onSelectRemoteMatch = inChatSearch.onSelectRemoteMatch,
                                locatingMessageId = inChatSearch.locatingMessageId,
                                onClose = inChatSearch.onClose,
                            )
                        }
                    }
                }

                val topInsetConsumed = LocalUiTopStatusInsetConsumed.current
                AnimatedVisibility(
                    visible = pureReadingMode,
                    enter = if (tokens.capabilities.floatingChrome) fadeIn() else paperBookmarkEnter(fromTop = true),
                    exit = if (tokens.capabilities.floatingChrome) fadeOut() else paperBookmarkExit(toTop = true),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .then(if (topInsetConsumed) Modifier else Modifier.statusBarsPadding())
                        .padding(top = 8.dp, end = 12.dp),
                ) {
                    val exitPureDesc = stringResource(R.string.chat_exit_pure_reading_desc)
                    val exitTint = tokens.colors.sealAccent
                    Box(
                        modifier = Modifier
                            .semantics { contentDescription = exitPureDesc }
                            .then(
                                with(provider) {
                                    Modifier.floatingOverlaySurface(
                                        tokens = tokens,
                                        tint = exitTint,
                                    )
                                },
                            )
                            .then(
                                if (tokens.capabilities.floatingChrome) {
                                    Modifier.clickable { orchestrator.setPureReadingMode(false) }
                                } else {
                                    Modifier.paperStampClick(exitTint, bookmark = true) {
                                        orchestrator.setPureReadingMode(false)
                                        true
                                    }
                                },
                            )
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (tokens.capabilities.floatingChrome) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(tokens.colors.accent),
                                )
                            }
                            Text(
                                text = stringResource(R.string.chat_exit_pure_reading),
                                fontSize = 11.5.sp,
                                fontWeight = if (tokens.capabilities.floatingChrome) FontWeight.SemiBold else FontWeight.Bold,
                                color = tokens.colors.inkPrimary.copy(alpha = if (tokens.capabilities.floatingChrome) 0.88f else 1f),
                            )
                        }
                    }
                }

                if (!state.useMapMode) {
                    provider.BottomScrollEdge(
                        tokens = tokens,
                        baseHeightDp = if (bottomEdgeCompact) navBottomDp else composerPadDp,
                        compact = bottomEdgeCompact,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                ) {
                    ImmersiveTuckableChromeBar(
                        binding = bottomChromeBinding,
                        modifier = Modifier.onSizeChanged { size ->
                            if (size.height > 0) composerOuterHeightPx = size.height
                        },
                    ) {
                        composerContent(bottomEdgeLevel, onComposerMeasuredHeight)
                    }
                }

                ImmersiveChromeEarTab(
                    slot = ChromeTuckSlot.TOP,
                    side = chromeState.topSide,
                    visible = !pureReadingMode && !state.useMapMode,
                    paper = !tokens.capabilities.floatingChrome,
                    night = night,
                    palette = palette,
                    controller = topChromeController,
                    onRestore = orchestrator::untuckTop,
                )
                ImmersiveChromeEarTab(
                    slot = ChromeTuckSlot.BOTTOM,
                    side = chromeState.bottomSide,
                    visible = !pureReadingMode && !state.useMapMode,
                    paper = !tokens.capabilities.floatingChrome,
                    night = night,
                    palette = palette,
                    controller = bottomChromeController,
                    onRestore = orchestrator::untuckBottom,
                )

                UnifiedProjectIdeasEdgeHost(
                    state = state,
                    continuity = continuity,
                    animatedTopPaddingState = animatedTopPaddingState,
                    collapsedBottomPadDp = collapsedBottomPadDp,
                    expandedBottomPadDp = expandedBottomPadDp,
                    bottomChromeExpandedFractionState = bottomChromeExpandedFractionState,
                    updateDraft = composer::updateDraft,
                    topTuckedSide = chromeState.topSide,
                    suppressedByReadingMode = pureReadingMode || state.useMapMode,
                )

                if (continuity.showOutlineSheet.value) {
                    outlineSheetContent {
                        continuity.outlineQuery.value = ""
                        continuity.showOutlineSheet.value = false
                    }
                }
            }
        }
    }

    val latestLayerCOverlay = androidx.compose.runtime.rememberUpdatedState(layerCOverlay)
    val latestOverlaySheets = androidx.compose.runtime.rememberUpdatedState(overlaySheetsContent)
    val topEdgeCompactState = androidx.compose.runtime.rememberUpdatedState(topEdgeCompact)
    val bottomEdgeCompactState = androidx.compose.runtime.rememberUpdatedState(bottomEdgeCompact)
    val fallbackTopChromeHeightPx = with(density) { (effectiveStatusTopDp + 96.dp).roundToPx() }
    val fallbackBottomChromeHeightPx = with(density) { (navBottomDp + 116.dp).roundToPx() }
    val readTopChromeFadeHeightPx: () -> Int = remember(fallbackTopChromeHeightPx) {
        {
            if (topEdgeCompactState.value) {
                0
            } else {
                maxOf(topBarOuterHeightPx, topBarMeasuredHeightPx).takeIf { it > 0 } ?: fallbackTopChromeHeightPx
            }
        }
    }
    val readBottomChromeFadeHeightPx: () -> Int = remember(fallbackBottomChromeHeightPx) {
        {
            if (bottomEdgeCompactState.value) {
                0
            } else {
                maxOf(composerOuterHeightPx, composerMeasuredHeightPx).takeIf { it > 0 } ?: fallbackBottomChromeHeightPx
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val viewportLayers: UnifiedStreamLayers = remember(
            session.id,
            provider,
            tokens,
            state.useMapMode,
            applyStatusFadeMask,
            statusTopDp,
            navBottomDp,
            readTopChromeFadeHeightPx,
            readBottomChromeFadeHeightPx,
            continuity,
            reduceMotion,
        ) {
            { _, body, floating ->
                provider.ViewportBackdropHost(
                    tokens = tokens,
                    captureContent = true,
                    provideScreenBackdrop = true,
                    content = { onScrollInProgress ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    with(provider) {
                                        Modifier.chromeContentFadeMask(
                                            statusTopDp = if (applyStatusFadeMask) statusTopDp else 0.dp,
                                            topEnabled = !state.useMapMode,
                                            navBottomDp = navBottomDp,
                                            bottomEnabled = !state.useMapMode,
                                            topChromeHeightPx = readTopChromeFadeHeightPx,
                                            bottomChromeHeightPx = readBottomChromeFadeHeightPx,
                                        )
                                    },
                                )
                                .edgeArcStageBackdrop(continuity.edgeArcStage, reduceMotion = reduceMotion),
                        ) {
                            body(onScrollInProgress)
                        }
                    },
                    overlay = {
                        if (floating != null) {
                            Box(Modifier.matchParentSize().edgeArcStageBackdrop(continuity.edgeArcStage, reduceMotion)) {
                                floating()
                            }
                        }
                        latestLayerCOverlay.value.invoke(this)
                        latestOverlaySheets.value()
                    },
                )
            }
        }

        if (state.useMapMode) {
            viewportLayers(false, { _ ->
                OrganicArchipelagoCanvas(
                    mapData = state.mapData,
                    resources = resources,
                    nightMode = night,
                    streamingActive = state.chatStatus == "running" || state.chatStatus == "waiting",
                    hasOlder = state.hasOlderMessages,
                    loadingHistory = state.loadingHistory,
                    loadingHistoryHint = state.loadingHistoryHint,
                    justSentNonce = state.justSentNonce,
                    onLoadOlder = queue::loadOlder,
                    onTurnTap = controller::inspectTurn,
                    isSecondarySession = snapshot.isSecondarySession,
                    sessionRunning = snapshot.sessionRunning,
                    liveProgressTitle = snapshot.subagentLiveTitle,
                    liveProgressDetail = snapshot.subagentLiveDetail,
                    onOpenSubagents = openSubagentDashboard,
                )
            }, null)
        } else {
            UnifiedMessageStreamPaddingHost(
                animatedTopPaddingState = animatedTopPaddingState,
                collapsedBottomPadDp = collapsedBottomPadDp,
                expandedBottomPadDp = expandedBottomPadDp,
                bottomChromeExpandedFractionState = bottomChromeExpandedFractionState,
                onOpenOutline = onOpenOutlineStable,
                captureCanvasForStreamControls = !backdropProvidedByShell,
                viewportLayers = viewportLayers,
                continuity = continuity,
                mapData = state.mapData,
                resources = resources,
                agent = session.streamSource,
                chatActive = state.chatStatus == "running" || state.chatStatus == "streaming",
                hasOlder = state.hasOlderMessages,
                loadingHistory = state.loadingHistory,
                loadingHistoryHint = state.loadingHistoryHint,
                justSentNonce = state.justSentNonce,
                chatOpenNonce = state.chatOpenNonce,
                chatLoadedNonce = state.chatLoadedNonce,
                jumpTargetMessageId = orchestrator.jumpTargetMessageId,
                jumpNonce = orchestrator.jumpNonce,
                activeSearchMatchId = inChatSearch.activeMatchMessageId,
                pureReadingMode = pureReadingMode,
                streamPacePreset = state.streamPacePreset,
                xmlTagRules = state.xmlTagRules,
                maxContentWidth = maxContentWidth,
                onEdgeLevels = onEdgeLevelsStable,
                onLoadOlder = queue::loadOlder,
                onLoadAnchor = inspect::jumpToUnloadedAnchor,
                onTurnTap = controller::inspectTurn,
                onViewProcess = onViewProcessStable,
                onReEditTurn = controller::reEditFromStream,
                onQuoteTurn = controller::quoteFromStream,
                onImageTap = onImageTapStable,
                onRichMediaTap = onRichMediaTapStable,
                onOpenExternalLink = openExternalLink,
                onOpenMarkdownDoc = onOpenMarkdownDocStable,
                onRetryFailedSend = queue::retryFailedSend,
                onDismissFailedSend = queue::dismissFailedSend,
                isSecondarySession = snapshot.isSecondarySession,
                sessionRunning = snapshot.sessionRunning,
                liveProgressTitle = snapshot.subagentLiveTitle,
                liveProgressDetail = snapshot.subagentLiveDetail,
                edgeHandleLeft = state.edgeHandleLeft,
                onOpenSubagents = openSubagentDashboard,
            )
        }
    }
}

@Composable
private fun UnifiedProjectIdeasEdgeHost(
    state: ChatProjection,
    continuity: ChatContinuity,
    animatedTopPaddingState: State<Dp>,
    collapsedBottomPadDp: Dp,
    expandedBottomPadDp: Dp,
    bottomChromeExpandedFractionState: State<Float>,
    updateDraft: (String) -> Unit,
    topTuckedSide: ChromeTuckSide,
    suppressedByReadingMode: Boolean,
) {
    val top = animatedTopPaddingState.value
    val bottom = androidx.compose.ui.unit.lerp(
        collapsedBottomPadDp,
        expandedBottomPadDp,
        bottomChromeExpandedFractionState.value,
    )
    ProjectIdeasEdge(
        state = state,
        continuity = continuity,
        top = top,
        bottom = bottom,
        updateDraft = updateDraft,
        topTuckedSide = topTuckedSide,
        suppressedByReadingMode = suppressedByReadingMode,
    )
}

@Composable
private fun UnifiedMessageStreamPaddingHost(
    animatedTopPaddingState: State<Dp>,
    collapsedBottomPadDp: Dp,
    expandedBottomPadDp: Dp,
    bottomChromeExpandedFractionState: State<Float>,
    onOpenOutline: () -> Unit,
    captureCanvasForStreamControls: Boolean,
    viewportLayers: UnifiedStreamLayers,
    continuity: ChatContinuity,
    mapData: PocketModels.ConversationMapData,
    resources: ChatResources,
    agent: String,
    chatActive: Boolean,
    hasOlder: Boolean,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    justSentNonce: Long,
    chatOpenNonce: Long,
    chatLoadedNonce: Long,
    jumpTargetMessageId: String?,
    jumpNonce: Long,
    activeSearchMatchId: String?,
    pureReadingMode: Boolean,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    xmlTagRules: List<XmlTagRule>,
    maxContentWidth: Dp,
    onEdgeLevels: (JournalEdgeLevels) -> Unit,
    onLoadOlder: () -> Unit,
    onLoadAnchor: (String, (Boolean) -> Unit) -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit,
    onOpenExternalLink: (String) -> Unit,
    onOpenMarkdownDoc: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    onRetryFailedSend: (String) -> Unit,
    onDismissFailedSend: (String) -> Unit,
    isSecondarySession: Boolean,
    sessionRunning: Boolean,
    liveProgressTitle: String,
    liveProgressDetail: String,
    edgeHandleLeft: Boolean,
    onOpenSubagents: () -> Unit,
) {
    val topContentPadding = animatedTopPaddingState.value
    val bottomContentPadding = androidx.compose.ui.unit.lerp(
        collapsedBottomPadDp,
        expandedBottomPadDp,
        bottomChromeExpandedFractionState.value,
    )
    UnifiedMessageStream(
        onOpenOutline = onOpenOutline,
        captureCanvasForStreamControls = captureCanvasForStreamControls,
        viewportLayers = viewportLayers,
        continuity = continuity,
        mapData = mapData,
        resources = resources,
        agent = agent,
        chatActive = chatActive,
        hasOlder = hasOlder,
        loadingHistory = loadingHistory,
        loadingHistoryHint = loadingHistoryHint,
        justSentNonce = justSentNonce,
        chatOpenNonce = chatOpenNonce,
        chatLoadedNonce = chatLoadedNonce,
        jumpTargetMessageId = jumpTargetMessageId,
        jumpNonce = jumpNonce,
        activeSearchMatchId = activeSearchMatchId,
        pureReadingMode = pureReadingMode,
        streamPacePreset = streamPacePreset,
        xmlTagRules = xmlTagRules,
        topContentPadding = topContentPadding,
        bottomContentPadding = bottomContentPadding,
        maxContentWidth = maxContentWidth,
        onEdgeLevels = onEdgeLevels,
        onLoadOlder = onLoadOlder,
        onLoadAnchor = onLoadAnchor,
        onTurnTap = onTurnTap,
        onViewProcess = onViewProcess,
        onReEditTurn = onReEditTurn,
        onQuoteTurn = onQuoteTurn,
        onImageTap = onImageTap,
        onScrollInProgressChanged = null,
        onRichMediaTap = onRichMediaTap,
        onOpenExternalLink = onOpenExternalLink,
        onOpenMarkdownDoc = onOpenMarkdownDoc,
        onRetryFailedSend = onRetryFailedSend,
        onDismissFailedSend = onDismissFailedSend,
        isSecondarySession = isSecondarySession,
        sessionRunning = sessionRunning,
        liveProgressTitle = liveProgressTitle,
        liveProgressDetail = liveProgressDetail,
        edgeHandleLeft = edgeHandleLeft,
        onOpenSubagents = onOpenSubagents,
    )
}
