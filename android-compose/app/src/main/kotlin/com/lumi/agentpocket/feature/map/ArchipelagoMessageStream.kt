package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousCapsule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VerticalMarkdownStream(
    onOpenOutline: () -> Unit,
    continuity: ChatContinuity,
    mapData: PocketModels.ConversationMapData,
    resources: ChatResources,
    agent: String = "",
    chatActive: Boolean = true,
    nightMode: Boolean,
    palette: String,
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
    onLoadOlder: () -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit = {},
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenMarkdownDoc: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)? = null,
    isSecondarySession: Boolean = false,
    sessionRunning: Boolean = false,
    liveProgressTitle: String = "",
    liveProgressDetail: String = "",
    onOpenSubagents: (() -> Unit)? = null
) {
    // Bottom-anchored reverseLayout list: index 0 is ALWAYS the newest message flush above the composer,
    // immune to Markdown height-settling, async image loads, and floating bar padding changes.
    val tucks = rememberMessageTucks(mapData.sessionId, chatOpenNonce)
    val tuckHintGate = rememberOneShotTuckHintGate(resources)
    DisposableEffect(continuity, tucks) {
        continuity.messageTucks = tucks
        onDispose { if (continuity.messageTucks === tucks) continuity.messageTucks = null }
    }
    val messageGutter = if (pureReadingMode) 7.dp else 12.dp
    val turnProcessUiState = rememberTurnProcessUiState(continuity)
    val expandedProcessKeys = turnProcessUiState.expandedTurnProcessKeys
    val liveProjection = remember(mapData.turns, chatActive) { TurnStreamProjection(mapData.turns, chatActive) }
    val latestLiveProjection by rememberUpdatedState(liveProjection)
    val saved = remember {
        continuity.reading?.let { anchor ->
            val target = liveProjection.visibleAnchorId(anchor.messageId, expandedProcessKeys)
            if (target == anchor.messageId) anchor else anchor.copy(messageId = target, paragraph = null, messageOffset = 0)
        }
    }
    val initialIds = remember { liveProjection.visibleTurns(expandedProcessKeys).asReversed().map { it.id } }
    val initialIndex = saved?.resolveMessage(initialIds) ?: 0
    val markers = remember { ParagraphMarkers() }
    val listState = remember(mapData.sessionId, chatOpenNonce) {
        androidx.compose.foundation.lazy.LazyListState(
            firstVisibleItemIndex = initialIndex,
            firstVisibleItemScrollOffset = saved?.messageScrollOffset(initialIds.getOrNull(initialIndex)) ?: 0
        )
    }
    val scope = rememberCoroutineScope()
    var userScrolledAway by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(saved?.following == false) }
    var frozenTurnsSnapshot by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf<List<PocketModels.TurnNode>?>(null) }
    var programmaticScroll by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(false) }
    var suppressBottomJumpPill by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(false) }
    var prevLastTurnId by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(mapData.turns.lastOrNull()?.id.orEmpty()) }
    var highlightedTurnId by remember(mapData.sessionId) { mutableStateOf<String?>(null) }

    val latestLiveTurns by rememberUpdatedState(mapData.turns)

    // While the user has scrolled away to read earlier content, freeze the bottom streaming tail
    // (0px height growth -> 0px jitter) while keeping older-history prepends and background SSE intact.
    val frozenResult = remember(userScrolledAway, frozenTurnsSnapshot, mapData.turns) {
        val snap = frozenTurnsSnapshot
        if (userScrolledAway && !snap.isNullOrEmpty()) {
            StreamScrollAnchor.resolveFrozenStream(
                frozen = snap,
                live = mapData.turns,
                idOf = { it.id },
                contentSignatureOf = {
                    val metaObj = it.meta ?: it.raw?.optJSONObject("meta")
                    val thLen = metaObj?.optString("thoughts", "")?.length ?: 0
                    val qaHash = metaObj?.optJSONObject("questionAnswer")?.toString()?.hashCode() ?: 0
                    "${it.status}:${it.fullText.length}:${it.fullText.hashCode()}:$thLen:$qaHash:${it.richRefs.hashCode()}"
                }
            )
        } else {
            StreamScrollAnchor.FrozenStreamResult(
                displayed = mapData.turns,
                hasHiddenUpdates = false,
                hiddenNewCount = 0
            )
        }
    }
    val displayedProjection = remember(frozenResult, liveProjection, chatActive) {
        if (frozenResult.displayed === mapData.turns) liveProjection
        else TurnStreamProjection(frozenResult.displayed, chatActive || frozenResult.hasHiddenUpdates)
    }
    val reversedTurns = remember(displayedProjection, expandedProcessKeys) {
        displayedProjection.visibleTurns(expandedProcessKeys).asReversed()
    }
    val currentReversedTurns by rememberUpdatedState(reversedTurns)
    val bottomInset = LocalDensity.current.run { bottomContentPadding.toPx() }
    val capture = rememberUpdatedState<() -> ReadingAnchor?> {
        val turn = reversedTurns.getOrNull(listState.firstVisibleItemIndex)
        turn?.let {
            val edge = markers.edge() - bottomInset
            val nearest = markers.positions(it.id).filterValues { y -> y <= edge }.maxByOrNull { p -> p.value }
            ReadingAnchor(it.id, reversedTurns.map { node -> node.id }, nearest?.key,
                nearest?.let { p -> (edge - p.value).toInt() } ?: 0,
                listState.firstVisibleItemScrollOffset, !userScrolledAway)
        }
    }
    DisposableEffect(continuity, listState) {
        continuity.captureReading = { capture.value() }
        onDispose { continuity.captureReading = null }
    }
    LaunchedEffect(listState) {
        val anchor = saved ?: return@LaunchedEffect
        if (!anchor.following && anchor.paragraph != null) {
            // Markdown can install its parsed layout after the first frame.
            val id = initialIds.getOrNull(initialIndex)
            val shift = kotlinx.coroutines.withTimeoutOrNull(1200L) {
                snapshotFlow { anchor.paragraphShift(id, markers.positions(id), markers.edge() - bottomInset) }
                    .filterNotNull().first()
            }
            if (shift != null && !listState.isScrollInProgress) {
                programmaticScroll = true
                try { listState.scrollBy(shift) } finally { programmaticScroll = false }
            }
        }
    }
    val hasHiddenStreamUpdates = frozenResult.hasHiddenUpdates ||
        (userScrolledAway && mapData.turns.lastOrNull()?.status == "streaming")

    val paper = LocalChatSurfaces.current.isPaperSurface
    val tokens = rememberAdaptiveSheetTokens(night = nightMode, palette = palette)
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge
    val platformRenderer = remember(agent) { PlatformRendererRegistry.resolve(agent) }

    // Pre-warm GFM Markdown AST cache off the main thread for recent turns so fast 120Hz fling hits 0ms cache
    LaunchedEffect(mapData.sessionId, mapData.turns.size) {
        val recentTexts = mapData.turns.takeLast(28).map { it.fullText }.filter { it.isNotBlank() && hasMarkdownSyntax(it) }
        if (recentTexts.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                for (t in recentTexts) {
                    MarkdownAstCache.getOrParse(t)
                }
            }
        }
    }

    suspend fun scrollToLatestBottom(animate: Boolean) {
        if (latestLiveTurns.isEmpty()) return
        programmaticScroll = true
        try {
            if (animate) listState.animateScrollToItem(0, 0) else listState.scrollToItem(0, 0)
        } finally {
            programmaticScroll = false
        }
    }

    // Freeze streaming display the instant the user starts dragging (eliminates fighting finger drag
    // and post-frame scrollToItem jitter); unfreeze once scrolling settles back at the bottom edge.
    LaunchedEffect(listState) {
        var sawUserDrag = false
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling && !programmaticScroll) {
                    sawUserDrag = true
                    suppressBottomJumpPill = false
                    if (!userScrolledAway) {
                        if (latestLiveTurns.isNotEmpty()) {
                            frozenTurnsSnapshot = latestLiveTurns
                        }
                        userScrolledAway = true
                    }
                } else if (!scrolling && sawUserDrag) {
                    sawUserDrag = false
                    val away = !StreamScrollAnchor.isAtBottom(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset
                    )
                    userScrolledAway = away
                    if (!away) {
                        frozenTurnsSnapshot = null
                    } else if (frozenTurnsSnapshot == null && latestLiveTurns.isNotEmpty()) {
                        frozenTurnsSnapshot = latestLiveTurns
                    }
                }
            }
    }

    val curLastTurnId = mapData.turns.lastOrNull()?.id.orEmpty()

    // Pin index 0 (newest message) cleanly on initial open, authoritative load completion, and live appends;
    // when user scrolled up reading history or actively dragging, never steal scroll control.
    LaunchedEffect(mapData.sessionId, chatOpenNonce, chatLoadedNonce, curLastTurnId) {
        if (reversedTurns.isEmpty()) return@LaunchedEffect
        if (!userScrolledAway && !listState.isScrollInProgress) {
            val isLiveAppend = prevLastTurnId.isNotEmpty() && curLastTurnId != prevLastTurnId
            scrollToLatestBottom(animate = isLiveAppend)
        }
        prevLastTurnId = curLastTurnId
    }

    // Always unfreeze and jump to bottom when the USER sends a new message
    LaunchedEffect(justSentNonce) {
        val previous = continuity.seenSendNonce
        continuity.seenSendNonce = justSentNonce
        if (justSentNonce > 0L && previous != justSentNonce && latestLiveTurns.isNotEmpty() &&
            (previous != null || saved == null)) {
            suppressBottomJumpPill = false
            userScrolledAway = false
            frozenTurnsSnapshot = null
            scrollToLatestBottom(animate = true)
        }
    }

    val density = LocalDensity.current
    val jumpClearancePx = with(density) { ReverseStreamExpandCompensation.OUTLINE_JUMP_CLEARANCE_DP.dp.roundToPx() }
    // Jump to a specific anchor from the Outline Drawer (including expanded native process bubbles)
    // and flash a clean focus highlight directly on the target bubble.
    LaunchedEffect(jumpNonce) {
        if (jumpNonce > 0L && !jumpTargetMessageId.isNullOrBlank()) {
            val projection = latestLiveProjection
            val expandOwner = projection.processOwnerMainId(jumpTargetMessageId)
                ?.takeIf { it !in turnProcessUiState.expandedTurnProcessKeys }
            val effectiveExpanded = if (expandOwner != null) {
                turnProcessUiState.expandedTurnProcessKeys + expandOwner
            } else {
                turnProcessUiState.expandedTurnProcessKeys
            }
            val targetIdx = projection.visibleTurns(effectiveExpanded).asReversed()
                .indexOfFirst { it.id == jumpTargetMessageId }
            if (targetIdx >= 0) {
                if (expandOwner != null) {
                    turnProcessUiState.setExpanded(expandOwner, true)
                }
                suppressBottomJumpPill = false
                if (targetIdx > 0) {
                    frozenTurnsSnapshot = latestLiveTurns
                    userScrolledAway = true
                } else {
                    userScrolledAway = false
                    frozenTurnsSnapshot = null
                }
                val resolvedIdx = if (expandOwner != null || currentReversedTurns.getOrNull(targetIdx)?.id != jumpTargetMessageId) {
                    kotlinx.coroutines.withTimeoutOrNull(450L) {
                        snapshotFlow { currentReversedTurns.indexOfFirst { it.id == jumpTargetMessageId } }
                            .filter { it >= 0 }
                            .first()
                    } ?: targetIdx
                } else {
                    targetIdx
                }
                highlightedTurnId = jumpTargetMessageId
                val jumpOffset = ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                    targetReverseIndex = resolvedIdx,
                    pureReadingMode = pureReadingMode,
                    clearancePx = jumpClearancePx
                )
                programmaticScroll = true
                try {
                    listState.animateScrollToItem(resolvedIdx, jumpOffset)
                } finally {
                    programmaticScroll = false
                }
                delay(1450L)
                if (highlightedTurnId == jumpTargetMessageId) highlightedTurnId = null
            }
        }
    }

    val topAnchorInsetPx = with(density) { StickyProcessDefaults.TOP_LANDING_INSET_DP.dp.toPx() }
    val expandedProcessSpans = remember(displayedProjection, reversedTurns, expandedProcessKeys) {
        displayedProjection.expandedProcessSpans(reversedTurns, expandedProcessKeys)
    }
    val collapseProcessAndAnchor: (ExpandedProcessTopBanner, Boolean) -> Unit = { banner, forceAnchor ->
        val finalIdxBefore = currentReversedTurns.indexOfFirst { it.id == banner.finalReplyId }
        val shouldAnchor = forceAnchor || (finalIdxBefore >= 0 && listState.firstVisibleItemIndex > finalIdxBefore)
        turnProcessUiState.setExpanded(banner.mainId, false)
        if (shouldAnchor) {
            scope.launch {
                val targetIdx = kotlinx.coroutines.withTimeoutOrNull(400L) {
                    snapshotFlow {
                        if (banner.mainId in turnProcessUiState.expandedTurnProcessKeys) -1
                        else currentReversedTurns.indexOfFirst { it.id == banner.finalReplyId }
                    }.filter { it >= 0 }.first()
                } ?: return@launch
                val targetKey = currentReversedTurns.getOrNull(targetIdx)?.let { "${it.id}_${it.turnIndex}" }
                val jumpOffset = if (targetIdx == 0) 0 else ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                    targetReverseIndex = targetIdx,
                    pureReadingMode = pureReadingMode,
                    clearancePx = jumpClearancePx
                )
                programmaticScroll = true
                try {
                    listState.scrollToItem(targetIdx, jumpOffset)
                    val settledFinal = if (targetKey != null) {
                        kotlinx.coroutines.withTimeoutOrNull(250L) {
                            snapshotFlow {
                                val info = listState.layoutInfo
                                val item = info.visibleItemsInfo.firstOrNull { it.index == targetIdx && it.key == targetKey }
                                if (item != null) info to item else null
                            }.filterNotNull().first()
                        }
                    } else null
                    if (settledFinal != null) {
                        val (info, item) = settledFinal
                        val readableTopAxis = info.viewportEndOffset - info.afterContentPadding
                        val finalTopY = (readableTopAxis - (item.offset + item.size)).toFloat()
                        val deltaY = computeFinalReplyTopAnchorDeltaPx(
                            targetReverseIndex = targetIdx,
                            finalItemTopY = finalTopY,
                            desiredTopInsetPx = topAnchorInsetPx
                        )
                        if (deltaY > 1f) {
                            listState.scrollBy(deltaY)
                        } else if (deltaY < -1f) {
                            listState.animateScrollBy(deltaY, tween(220, easing = FastOutSlowInEasing))
                        }
                    }
                    val atBottom = StreamScrollAnchor.isAtBottom(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset
                    )
                    if (atBottom) {
                        suppressBottomJumpPill = false
                        userScrolledAway = false
                        frozenTurnsSnapshot = null
                    } else {
                        if (targetIdx == 0) suppressBottomJumpPill = true
                        userScrolledAway = true
                        if (frozenTurnsSnapshot == null && latestLiveTurns.isNotEmpty()) {
                            frozenTurnsSnapshot = latestLiveTurns
                        }
                    }
                } finally {
                    programmaticScroll = false
                }
            }
        }
    }

    val expandCompensator = rememberReverseStreamExpandCompensator(
        listState = listState,
        topContentPadding = topContentPadding,
        bottomContentPadding = bottomContentPadding,
        onExpandReadingShift = { scrolledOffBottom, returnedToBottom ->
            if (scrolledOffBottom) {
                suppressBottomJumpPill = true
                if (!userScrolledAway) {
                    if (latestLiveTurns.isNotEmpty()) {
                        frozenTurnsSnapshot = latestLiveTurns
                    }
                    userScrolledAway = true
                }
            } else if (returnedToBottom) {
                suppressBottomJumpPill = false
                userScrolledAway = false
                frozenTurnsSnapshot = null
            }
        }
    )
    val stickyThoughtsHost = rememberStickyThoughtsHost(
        listState = listState,
        topContentPadding = topContentPadding,
        bottomContentPadding = bottomContentPadding
    )
    val streamBackdrop = rememberLayerBackdrop()
    val bgBackdrop = LocalBgBackdrop.current
    val jumpPillBackdrop = if (!paper && !pureReadingMode) {
        if (bgBackdrop != null) rememberCombinedBackdrop(bgBackdrop, streamBackdrop) else streamBackdrop
    } else null

    Box(modifier = Modifier.fillMaxSize()) {
        if (reversedTurns.isEmpty()) {
            HistoryEmptyOverlay(
                loadingHistory = loadingHistory,
                loadingHistoryHint = loadingHistoryHint,
                hasOlder = hasOlder,
                nightMode = nightMode,
                onLoadOlder = onLoadOlder,
                modifier = Modifier.align(Alignment.Center),
                isSecondarySession = isSecondarySession,
                sessionRunning = sessionRunning,
                liveProgressTitle = liveProgressTitle,
                liveProgressDetail = liveProgressDetail,
                onOpenSubagents = onOpenSubagents
            )
        } else {
            CompositionLocalProvider(
                LocalReverseStreamExpandCompensator provides expandCompensator,
                LocalStickyThoughtsHost provides stickyThoughtsHost
            ) {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!paper && !pureReadingMode) Modifier.layerBackdrop(streamBackdrop) else Modifier)
                        .onGloballyPositioned { coords ->
                            markers.viewport = coords
                            expandCompensator.updateViewportCoordinates(coords)
                            stickyThoughtsHost.updateViewportCoordinates(coords)
                        },
                    verticalArrangement = Arrangement.spacedBy(if (pureReadingMode) 10.dp else 14.dp, Alignment.Bottom),
                    contentPadding = PaddingValues(top = topContentPadding, bottom = bottomContentPadding)
                ) {
                    itemsIndexed(
                        items = reversedTurns,
                        key = { _, node -> "${node.id}_${node.turnIndex}" },
                        contentType = { _, node ->
                            when {
                                parseQuestionAnswerRecord(node) != null -> "question_answer"
                                node.attachments.isNotEmpty() || node.hasRichImages() -> "media"
                                node.role == "user" -> if (hasMarkdownSyntax(node.fullText)) "user_md" else "user_plain"
                                else -> if (hasMarkdownSyntax(node.fullText)) "ai_md" else "ai_plain"
                            }
                        }
                    ) { index, node ->
                        val isBottomTail = node.id == reversedTurns.firstOrNull()?.id
                        val topBanner = displayedProjection.expandedTopBanner(node.id, expandedProcessKeys)
                            ?.takeIf { it.count >= 2 }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (topBanner != null) {
                                ExpandedProcessTopPill(
                                    count = topBanner.count,
                                    night = nightMode,
                                    palette = palette,
                                    horizontalPadding = messageGutter,
                                    onCollapse = { collapseProcessAndAnchor(topBanner, false) }
                                )
                            }
                            MessageSideTuck(node, tucks, nightMode, palette, messageGutter, hintGate = tuckHintGate) {
                                ArchipelagoMessageBubble(
                                    node = node,
                                    older = reversedTurns.getOrNull(index + 1),
                                    sessionId = mapData.sessionId,
                                    agent = agent,
                                    platformRenderer = platformRenderer,
                                    resources = resources,
                                    markers = markers,
                                    isHighlighted = highlightedTurnId == node.id || activeSearchMatchId == node.id,
                                    canStreamLive = chatActive && isBottomTail,
                                    freezeDisplay = isBottomTail && userScrolledAway,
                                    pureReadingMode = pureReadingMode,
                                    nightMode = nightMode,
                                    palette = palette,
                                    streamPacePreset = streamPacePreset,
                                    xmlTagRules = xmlTagRules,
                                    fusedProcessCount = displayedProjection.processEntries(node.id).size,
                                    processMainId = displayedProjection.hierarchy.ownerOf(node.id) ?: node.id,
                                    turnProcessUiState = turnProcessUiState,
                                    onTurnTap = onTurnTap,
                                    onReEditTurn = onReEditTurn,
                                    onQuoteTurn = onQuoteTurn,
                                    onViewProcess = onViewProcess,
                                    onImageTap = onImageTap,
                                    onRichMediaTap = onRichMediaTap,
                                    onOpenExternalLink = onOpenExternalLink,
                                    onOpenMarkdownDoc = onOpenMarkdownDoc,
                                    isSecondarySession = isSecondarySession,
                                )
                            }
                        }
                    }
                    if (hasOlder) {
                        item("older") {
                            val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = messageGutter)
                                    .semantics { contentDescription = loadOlderDesc }
                                    .then(
                                        if (paper) Modifier.clip(ContinuousCapsule)
                                            .background(tokens.cardBg)
                                            .border(0.9.dp, glassEdge, ContinuousCapsule)
                                        else Modifier.liquidGlassTier(
                                            tier = GlassMaterialTier.FLOATING_GEM, shape = ContinuousCapsule,
                                            night = nightMode, palette = palette, tint = accent,
                                            surfaceCore = DreamColors.chatPanelCore(nightMode, accent), elevation = 5.dp
                                        )
                                    )
                                    .clickable(enabled = !loadingHistory) { onLoadOlder() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (loadingHistory) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = loadingHistoryHint.ifBlank { stringResource(R.string.chat_loading_older_hint) },
                                        color = inkMain,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    Text(stringResource(R.string.chat_load_older_button), color = inkMain, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Isolated recomposition scope for unified mid-read sticky thoughts / process collapse ribbon
        if (reversedTurns.isNotEmpty()) {
            StickyThoughtsOverlay(
                host = stickyThoughtsHost,
                nightMode = nightMode,
                palette = palette,
                topContentPadding = topContentPadding,
                modifier = Modifier.align(Alignment.TopCenter),
                listState = listState,
                expandedProcessSpans = expandedProcessSpans,
                onCollapseProcess = { collapseProcessAndAnchor(it, true) }
            )
        }

        // Isolated recomposition scope so scroll offset changes never recompose the sibling LazyColumn
        if (!pureReadingMode && reversedTurns.isNotEmpty()) {
            val jumpPrevAction: (Int) -> Unit = { targetIdx ->
                suppressBottomJumpPill = false
                if (!userScrolledAway && latestLiveTurns.isNotEmpty()) {
                    frozenTurnsSnapshot = latestLiveTurns
                }
                userScrolledAway = true
                val jumpOffset = ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                    targetReverseIndex = targetIdx,
                    pureReadingMode = pureReadingMode,
                    clearancePx = jumpClearancePx
                )
                scope.launch {
                    programmaticScroll = true
                    try {
                        listState.animateScrollToItem(targetIdx, jumpOffset)
                    } finally {
                        programmaticScroll = false
                    }
                }
            }
            val jumpLatestAction: () -> Unit = {
                suppressBottomJumpPill = false
                userScrolledAway = false
                frozenTurnsSnapshot = null
                scope.launch { scrollToLatestBottom(animate = true) }
            }
            val jumpPillBottomPadding = (bottomContentPadding - 2.dp).coerceAtLeast(8.dp)
            if (paper) {
                PaperBookmarkJumpTab(
                    listState = listState,
                    reversedTurns = reversedTurns,
                    hasHiddenUpdates = hasHiddenStreamUpdates,
                    suppressBottomOffsetPill = suppressBottomJumpPill,
                    nightMode = nightMode,
                    palette = palette,
                    bottomPadding = jumpPillBottomPadding,
                    onJumpPrevUser = jumpPrevAction,
                    onOpenOutline = onOpenOutline,
                    onJumpLatest = jumpLatestAction,
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            } else {
                FloatingJumpPill(
                    listState = listState,
                    reversedTurns = reversedTurns,
                    hasHiddenUpdates = hasHiddenStreamUpdates,
                    suppressBottomOffsetPill = suppressBottomJumpPill,
                    nightMode = nightMode,
                    palette = palette,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    bottomPadding = jumpPillBottomPadding,
                    backdrop = jumpPillBackdrop,
                    onJumpPrevUser = jumpPrevAction,
                    onOpenOutline = onOpenOutline,
                    onJumpLatest = jumpLatestAction,
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }
        }
    }
}
