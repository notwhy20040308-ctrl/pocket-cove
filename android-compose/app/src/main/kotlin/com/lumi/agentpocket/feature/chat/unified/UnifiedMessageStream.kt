package com.lumi.agentpocket

import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal typealias UnifiedStreamLayers = @Composable (
    needsCanvasBackdrop: Boolean,
    body: @Composable BoxScope.(onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit,
    floating: (@Composable BoxScope.() -> Unit)?,
) -> Unit

internal fun resolveChatFastScrollerHitWidth(isLandscapePad: Boolean): Dp =
    if (isLandscapePad) FastScrollHitWidth else 22.dp

@Composable
internal fun UnifiedMessageStream(
    onOpenOutline: () -> Unit,
    captureCanvasForStreamControls: Boolean,
    viewportLayers: UnifiedStreamLayers,
    continuity: ChatContinuity,
    mapData: PocketModels.ConversationMapData,
    resources: ChatResources,
    agent: String = "",
    chatActive: Boolean = true,
    hasOlder: Boolean,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    justSentNonce: Long,
    chatOpenNonce: Long,
    chatLoadedNonce: Long,
    jumpTargetMessageId: String?,
    jumpNonce: Long,
    activeSearchMatchId: String? = null,
    pureReadingMode: Boolean = false,
    streamPacePreset: StreamingRenderPacer.PacePreset = StreamingRenderPacer.PacePreset.BALANCED,
    xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    topContentPadding: Dp = 10.dp,
    bottomContentPadding: Dp = 10.dp,
    maxContentWidth: Dp = Dp.Unspecified,
    onEdgeLevels: (JournalEdgeLevels) -> Unit = {},
    onLoadOlder: () -> Unit,
    onLoadAnchor: (String, (Boolean) -> Unit) -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit = {},
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenMarkdownDoc: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)? = null,
    onRetryFailedSend: ((String) -> Unit)? = null,
    onDismissFailedSend: ((String) -> Unit)? = null,
    isSecondarySession: Boolean = false,
    sessionRunning: Boolean = false,
    liveProgressTitle: String = "",
    liveProgressDetail: String = "",
    edgeHandleLeft: Boolean = false,
    onOpenSubagents: (() -> Unit)? = null,
    onScrollInProgressChanged: ((Boolean) -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val nightMode = tokens.night
    val palette = tokens.palette

    val platformRenderer = LocalChatPlatformRegistry.current.resolve(agent).renderer
    val viewport = rememberStreamViewport(
        continuity = continuity,
        mapData = mapData,
        chatActive = chatActive,
        chatOpenNonce = chatOpenNonce,
        chatLoadedNonce = chatLoadedNonce,
        justSentNonce = justSentNonce,
        jumpTargetMessageId = jumpTargetMessageId,
        jumpNonce = jumpNonce,
        pureReadingMode = pureReadingMode,
        bottomContentPadding = bottomContentPadding,
        loadingHistory = loadingHistory,
        hasOlder = hasOlder,
        onLoadOlder = onLoadOlder,
        onLoadAnchor = onLoadAnchor,
        renderer = platformRenderer,
    )
    val reversedTurns = viewport.rows
    val latestScrollInProgress = rememberUpdatedState(onScrollInProgressChanged)
    val stickyHost = rememberStickyThoughtsHost(viewport.listState, topContentPadding, bottomContentPadding)
    val printedReply = remember(mapData.sessionId) { mutableStateOf<String?>(null) }

    val messageGutter = if (pureReadingMode) tokens.metrics.streamPureReadingGutter else tokens.metrics.streamGutter
    val baseSpacingDp = tokens.metrics.streamItemSpacing.value.toInt()
    val nativeSpacingDp = if (pureReadingMode) (baseSpacingDp - 2).coerceAtLeast(8) else baseSpacingDp

    if (!tokens.capabilities.floatingChrome) {
        UnifiedStreamEdgeTracker(
            viewport = viewport,
            pureReadingMode = pureReadingMode,
            onEdgeLevels = onEdgeLevels,
        )
    }

    val jumpPillTransition = if (tokens.capabilities.supportsLiveBackdrop && !pureReadingMode && reversedTurns.isNotEmpty()) {
        val visible = rememberJumpPillVisible(
            listState = viewport.listState,
            hasHiddenUpdates = viewport.hiddenUpdates,
            suppressBottomOffsetPill = viewport.suppressBottomPill,
        )
        updateTransition(targetState = visible, label = "UnifiedJumpPillVisibility")
    } else {
        null
    }
    val needsCanvasBackdrop = when {
        !captureCanvasForStreamControls -> false
        reversedTurns.isEmpty() -> isSecondarySession && !loadingHistory && !hasOlder
        !hasOlder -> false
        else -> {
            val listState = viewport.listState
            remember(listState) {
                derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == "older" } }
            }.value
        }
    }
    val constrainInnerWidth = maxContentWidth != Dp.Unspecified

    val body: @Composable BoxScope.(onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit = { hostScrollCallback ->
        val hasAnyScrollObserver = hostScrollCallback != null || onScrollInProgressChanged != null
        if (hasAnyScrollObserver) {
            LaunchedEffect(viewport.listState, hostScrollCallback) {
                var lastScrolling = false
                try {
                    snapshotFlow { viewport.listState.isScrollInProgress }
                        .distinctUntilChanged()
                        .collect { scrolling ->
                            lastScrolling = scrolling
                            hostScrollCallback?.invoke(scrolling)
                            val external = latestScrollInProgress.value
                            if (external != null && external !== hostScrollCallback) {
                                external(scrolling)
                            }
                        }
                } finally {
                    if (lastScrolling) {
                        hostScrollCallback?.invoke(false)
                        val external = latestScrollInProgress.value
                        if (external != null && external !== hostScrollCallback) {
                            external(false)
                        }
                    }
                }
            }
        }
        if (reversedTurns.isEmpty()) {
            HistoryEmptyOverlay(
                loadingHistory = loadingHistory,
                loadingHistoryHint = loadingHistoryHint,
                hasOlder = hasOlder,
                nightMode = nightMode,
                onLoadOlder = viewport::loadOlder,
                modifier = Modifier
                    .align(Alignment.Center)
                    .then(if (constrainInnerWidth) Modifier.widthIn(max = maxContentWidth) else Modifier),
                isSecondarySession = isSecondarySession,
                sessionRunning = sessionRunning,
                liveProgressTitle = liveProgressTitle,
                liveProgressDetail = liveProgressDetail,
                onOpenSubagents = onOpenSubagents,
            )
        } else {
            val singleProcessTriggerIds = remember(reversedTurns, viewport.projection) {
                resolveSingleProcessTriggerIds(reversedTurns, viewport.projection)
            }
            // Seamless auto-load-older when user scrolls near the oldest loaded message (P-2H6).
            LaunchedEffect(viewport.listState, hasOlder, loadingHistory, reversedTurns.size) {
                if (!hasOlder || loadingHistory || reversedTurns.isEmpty()) return@LaunchedEffect
                snapshotFlow {
                    val lastVisible = viewport.listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    val total = viewport.listState.layoutInfo.totalItemsCount
                    total > 0 && lastVisible >= (total - 4).coerceAtLeast(0)
                }.collect { nearOldest ->
                    if (nearOldest && hasOlder && !loadingHistory) {
                        viewport.loadOlder()
                    }
                }
            }
            StreamViewportList(
                viewport = viewport,
                continuity = continuity,
                sessionId = mapData.sessionId,
                chatOpenNonce = chatOpenNonce,
                resources = resources,
                nightMode = nightMode,
                palette = palette,
                pureReadingMode = pureReadingMode,
                messageGutter = messageGutter,
                nativeSpacingDp = nativeSpacingDp,
                topContentPadding = topContentPadding,
                bottomContentPadding = bottomContentPadding,
                stickyHost = stickyHost,
                alignTucksByRole = tokens.capabilities.alignTucksByRole,
                olderContent = if (hasOlder) {
                    {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            UnifiedStreamLoadOlder(
                                tokens = tokens,
                                provider = provider,
                                messageGutter = messageGutter,
                                loadingHistory = loadingHistory,
                                loadingHistoryHint = loadingHistoryHint,
                                loadOlder = viewport::loadOlder,
                                modifier = if (constrainInnerWidth) {
                                    Modifier.widthIn(max = maxContentWidth).fillMaxWidth()
                                } else {
                                    Modifier.fillMaxWidth()
                                },
                            )
                        }
                    }
                } else {
                    null
                },
            ) { index, node, older, quoteJump ->
                val bubbleContent: @Composable () -> Unit = {
                    val processCount = remember(viewport.projection, node.id) {
                        viewport.projection.processEntries(node.id).size
                    }
                    val processMainId = remember(viewport.projection, node.id) {
                        viewport.projection.hierarchy.ownerOf(node.id) ?: node.id
                    }
                    val isFoldedProcessChild = node.id !in singleProcessTriggerIds
                    UnifiedMessageBubble(
                        node = node,
                        older = older,
                        sessionId = mapData.sessionId,
                        agent = agent,
                        platformRenderer = platformRenderer,
                        resources = resources,
                        markers = viewport.markers,
                        isHighlighted = viewport.highlightedId == node.id || activeSearchMatchId == node.id,
                        canStreamLive = chatActive && index == 0,
                        freezeDisplay = index == 0 && viewport.away,
                        isBottomTail = index == 0,
                        userScrolledAway = viewport.away,
                        pureReadingMode = pureReadingMode,
                        streamPacePreset = streamPacePreset,
                        xmlTagRules = xmlTagRules,
                        fusedProcessCount = processCount,
                        processMainId = processMainId,
                        turnProcessUiState = viewport.processUiState,
                        printedReply = printedReply,
                        quoteJumpHandler = quoteJump,
                        onTurnTap = onTurnTap,
                        onReEditTurn = onReEditTurn,
                        onQuoteTurn = onQuoteTurn,
                        onViewProcess = onViewProcess,
                        onImageTap = onImageTap,
                        onRichMediaTap = onRichMediaTap,
                        onOpenExternalLink = onOpenExternalLink,
                        onOpenMarkdownDoc = onOpenMarkdownDoc,
                        onRetryFailedSend = onRetryFailedSend,
                        onDismissFailedSend = onDismissFailedSend,
                        isSecondarySession = isSecondarySession,
                        isFoldedProcessChild = isFoldedProcessChild,
                    )
                }
                CompositionLocalProvider(LocalQuoteBlockJump provides quoteJump) {
                    if (constrainInnerWidth) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(modifier = Modifier.widthIn(max = maxContentWidth + LocalReplyMarginWidth.current).fillMaxWidth()) {
                                bubbleContent()
                            }
                        }
                    } else {
                        bubbleContent()
                    }
                }
            }
        }
    }
    val isLandscapePad = LocalPadWorkbenchBridge.current?.isLandscapePad == true
    val fastScrollerSide = resolveFastScrollerSide(edgeHandleLeft)
    val floating: (@Composable BoxScope.() -> Unit)? = if (reversedTurns.isNotEmpty()) {
        {
            LazyPixelFastScroller(
                listState = viewport.listState,
                description = stringResource(R.string.common_fast_scroll),
                tokens = tokens,
                modifier = Modifier.matchParentSize()
                    .padding(top = topContentPadding, bottom = bottomContentPadding),
                onScrubbingChange = viewport::onScrollbarScrubbingChange,
                onScrubTargetIndex = viewport::onJumpTargetHint,
                hitWidth = resolveChatFastScrollerHitWidth(isLandscapePad),
                requireThumbHit = false,
                side = fastScrollerSide,
            )
            StickyThoughtsOverlay(
                host = stickyHost,
                nightMode = nightMode,
                palette = palette,
                topContentPadding = topContentPadding,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .then(if (constrainInnerWidth) Modifier.widthIn(max = maxContentWidth) else Modifier),
                listState = viewport.listState,
                expandedProcessSpans = viewport.expandedSpans,
                onCollapseProcess = { viewport.collapse(it, true) },
                onOpenProcess = { banner ->
                    mapData.turns.lastOrNull { it.id == banner.finalReplyId }?.let(onViewProcess)
                },
            )

            if (!pureReadingMode) {
                UnifiedStreamJumpOverlay(
                    tokens = tokens,
                    viewport = viewport,
                    reversedTurns = reversedTurns,
                    bottomPadding = (bottomContentPadding - 2.dp).coerceAtLeast(8.dp),
                    jumpPillTransition = jumpPillTransition,
                    onOpenOutline = onOpenOutline,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    } else null
    viewportLayers(needsCanvasBackdrop, body, floating)
}

@Composable
private fun UnifiedStreamJumpOverlay(
    tokens: UiSkinTokens,
    viewport: StreamViewportController,
    reversedTurns: List<PocketModels.TurnNode>,
    bottomPadding: Dp,
    jumpPillTransition: Transition<Boolean>?,
    onOpenOutline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tokens.capabilities.floatingChrome) {
        CompositionLocalProvider(LocalGlassJumpPillTransition provides jumpPillTransition) {
            FloatingJumpPill(
                renderer = viewport.renderer,
                listState = viewport.listState,
                reversedTurns = reversedTurns,
                hasHiddenUpdates = viewport.hiddenUpdates,
                suppressBottomOffsetPill = viewport.suppressBottomPill,
                nightMode = tokens.night,
                palette = tokens.palette,
                accent = tokens.colors.accent,
                inkMain = tokens.colors.inkPrimary,
                inkSub = tokens.colors.inkSecondary,
                bottomPadding = bottomPadding,
                onJumpPrevUser = viewport::jumpPrevious,
                onOpenOutline = onOpenOutline,
                onJumpLatest = viewport::jumpLatest,
                modifier = modifier,
            )
        }
    } else {
        PaperBookmarkJumpTab(
            renderer = viewport.renderer,
            listState = viewport.listState,
            reversedTurns = reversedTurns,
            hasHiddenUpdates = viewport.hiddenUpdates,
            suppressBottomOffsetPill = viewport.suppressBottomPill,
            nightMode = tokens.night,
            palette = tokens.palette,
            bottomPadding = bottomPadding,
            onJumpPrevUser = viewport::jumpPrevious,
            onOpenOutline = onOpenOutline,
            onJumpLatest = viewport::jumpLatest,
            modifier = modifier,
        )
    }
}

@Composable
private fun UnifiedStreamLoadOlder(
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    messageGutter: Dp,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    loadOlder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
    val surfaceMod = if (tokens.capabilities.floatingChrome) {
        with(provider) { Modifier.floatingOverlaySurface(tokens = tokens, tint = tokens.colors.accent) }
    } else {
        with(provider) { Modifier.cardSurface(tokens = tokens) }
    }
    Row(
        modifier = modifier
            .padding(horizontal = messageGutter)
            .semantics { contentDescription = loadOlderDesc }
            .then(surfaceMod)
            .clickable(enabled = !loadingHistory, onClick = loadOlder)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loadingHistory) {
            CircularProgressIndicator(
                modifier = Modifier.size(if (tokens.capabilities.floatingChrome) 14.dp else 13.dp),
                strokeWidth = 1.8.dp,
                color = tokens.colors.accent,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = loadingHistoryHint.ifBlank {
                    stringResource(
                        if (tokens.capabilities.showEditorialDoubleRules) R.string.chat_paper_loading_older_hint
                        else R.string.chat_loading_older_hint,
                    )
                },
                color = tokens.colors.inkPrimary,
                fontSize = if (tokens.capabilities.floatingChrome) 12.5.sp else 12.sp,
                fontWeight = FontWeight.Medium,
            )
        } else {
            Text(
                text = stringResource(
                    if (tokens.capabilities.showEditorialDoubleRules) R.string.chat_paper_load_older_button
                    else R.string.chat_load_older_button,
                ),
                color = tokens.colors.inkPrimary,
                fontSize = if (tokens.capabilities.floatingChrome) 12.5.sp else 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun UnifiedStreamEdgeTracker(
    viewport: StreamViewportController,
    pureReadingMode: Boolean,
    onEdgeLevels: (JournalEdgeLevels) -> Unit,
) {
    val rampPx = with(LocalDensity.current) { 24.dp.toPx() }
    val publishEdges by rememberUpdatedState(onEdgeLevels)
    val listState = viewport.listState
    val empty = viewport.rows.isEmpty()
    LaunchedEffect(listState, rampPx, pureReadingMode, empty) {
        // Bound the measured prefix by the actual item spacing so tiny rows passing index zero
        // still ramp the bottom edge cleanly across the 24dp band.
        val prefixSizes = mutableMapOf<Int, Pair<Any, Int>>()
        snapshotFlow {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            val full = kotlin.math.ceil(rampPx).toInt()
            val spacing = info.mainAxisItemSpacing.coerceAtLeast(1)
            val prefixCount = full / spacing + 1
            for (item in visible) {
                if (item.index >= prefixCount) break
                prefixSizes[item.index] = item.key to item.size
            }
            val oldest = visible.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
            val history = oldest?.let {
                it.offset + it.size - (info.viewportEndOffset - info.afterContentPadding)
            } ?: full
            val index = listState.firstVisibleItemIndex
            val latest = when {
                index == 0 -> listState.firstVisibleItemScrollOffset
                visible.firstOrNull()?.index == 0 -> -visible.first().offset
                index >= prefixCount -> full
                else -> listState.firstVisibleItemScrollOffset + (0 until index).sumOf { i ->
                    val turn = viewport.rows.getOrNull(i)
                    val cached = prefixSizes[i]?.takeIf { it.first == turn?.streamRowKey() }
                    (cached?.second ?: full) + spacing
                }
            }
            journalEdgeLevels(
                ready = !empty && !pureReadingMode && visible.isNotEmpty(),
                forward = listState.canScrollForward,
                backward = listState.canScrollBackward,
                historyDistancePx = history,
                latestDistancePx = latest,
                rampPx = rampPx,
            )
        }.collect { publishEdges(it) }
    }
}

/**
 * Keeps at most one process-heartbeat trigger per contiguous assistant burst in [reversedRows]
 * (newest-first display order). Folded process children inside expanded turns never duplicate
 * the concluding reply's icon, and multi-bubble live bursts before a final reply show only one
 * trigger on the latest bubble with process data (P-2FI / P-2H0).
 */
internal fun resolveSingleProcessTriggerIds(
    reversedRows: List<PocketModels.TurnNode>,
    projection: TurnStreamProjection,
): Set<String> {
    if (reversedRows.isEmpty()) return emptySet()
    val allowed = HashSet<String>()
    var burstClaimed = false
    for (node in reversedRows) {
        if (node.role == "user") {
            burstClaimed = false
            continue
        }
        if (projection.hostId(node.id) != node.id) {
            continue
        }
        if (node.canViewProcess() && !burstClaimed) {
            allowed.add(node.id)
            burstClaimed = true
        }
    }
    return allowed
}
