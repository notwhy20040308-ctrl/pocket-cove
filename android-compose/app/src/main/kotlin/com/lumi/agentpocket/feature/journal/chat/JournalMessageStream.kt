package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun JournalMessageStream(
    onOpenOutline: () -> Unit,
    continuity: ChatContinuity,
    mapData: PocketModels.ConversationMapData,
    resources: ChatResources,
    agent: String,
    chatActive: Boolean,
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
    pureReadingMode: Boolean,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    onEdgeLevels: (JournalEdgeLevels) -> Unit,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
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
    val tucks = rememberMessageTucks(mapData.sessionId, chatOpenNonce)
    val tuckHintGate = rememberOneShotTuckHintGate(resources)
    DisposableEffect(continuity, tucks) {
        continuity.messageTucks = tucks
        onDispose { if (continuity.messageTucks === tucks) continuity.messageTucks = null }
    }
    val messageGutter = if (pureReadingMode) 12.dp else 16.dp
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
    val haptic = LocalHapticFeedback.current
    var userScrolledAway by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(saved?.following == false) }
    var frozenTurnsSnapshot by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf<List<PocketModels.TurnNode>?>(null) }
    var programmaticScroll by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(false) }
    var suppressBottomJumpPill by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(false) }
    var prevLastTurnId by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf(mapData.turns.lastOrNull()?.id.orEmpty()) }
    var highlightedTurnId by remember(mapData.sessionId) { mutableStateOf<String?>(null) }
    var jumpAnchorId by remember(mapData.sessionId, chatOpenNonce) { mutableStateOf<String?>(null) }
    val latestLiveTurns by rememberUpdatedState(mapData.turns)
    val printedReply = remember(mapData.sessionId) { mutableStateOf<String?>(null) }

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
            StreamScrollAnchor.FrozenStreamResult(mapData.turns, false, 0)
        }
    }
    val displayedProjection = remember(frozenResult, liveProjection, chatActive) {
        if (frozenResult.displayed === mapData.turns) liveProjection
        else TurnStreamProjection(frozenResult.displayed, chatActive || frozenResult.hasHiddenUpdates)
    }
    val reversedTurns = remember(displayedProjection, expandedProcessKeys) {
        displayedProjection.visibleTurns(expandedProcessKeys).asReversed()
    }
    val density = LocalDensity.current
    val rampPx = with(density) { 24.dp.toPx() }
    val jumpClearancePx = with(density) { ReverseStreamExpandCompensation.OUTLINE_JUMP_CLEARANCE_DP.dp.roundToPx() }
    val publishEdges by rememberUpdatedState(onEdgeLevels)
    val currentTurns by rememberUpdatedState(reversedTurns)
    val empty = reversedTurns.isEmpty()
    LaunchedEffect(listState, rampPx, pureReadingMode, empty) {
        // Bound the measured prefix by the 14/18dp item spacing. This covers tiny rows
        // passing index zero while the bottom edge is still within the 24dp ramp.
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
            val history = oldest?.let { it.offset + it.size - (info.viewportEndOffset - info.afterContentPadding) } ?: full
            val index = listState.firstVisibleItemIndex
            val latest = when {
                index == 0 -> listState.firstVisibleItemScrollOffset
                visible.firstOrNull()?.index == 0 -> -visible.first().offset
                index >= prefixCount -> full
                else -> listState.firstVisibleItemScrollOffset + (0 until index).sumOf { i ->
                    val turn = currentTurns.getOrNull(i)
                    val cached = prefixSizes[i]?.takeIf { it.first == "${turn?.id}_${turn?.turnIndex}" }
                    (cached?.second ?: full) + spacing
                }
            }
            journalEdgeLevels(!empty && !pureReadingMode && visible.isNotEmpty(),
                listState.canScrollForward, listState.canScrollBackward, history, latest, rampPx)
        }.collect { publishEdges(it) }
    }
    val bottomInset = LocalDensity.current.run { bottomContentPadding.toPx() }
    val capture = rememberUpdatedState<() -> ReadingAnchor?> {
        val turn = reversedTurns.getOrNull(listState.firstVisibleItemIndex)
        turn?.let {
            val edge = markers.edge() - bottomInset
            val nearest = markers.positions(it.id).filterValues { y -> y <= edge }.maxByOrNull { p -> p.value }
            ReadingAnchor(
                it.id,
                reversedTurns.map { node -> node.id },
                nearest?.key,
                nearest?.let { p -> (edge - p.value).toInt() } ?: 0,
                listState.firstVisibleItemScrollOffset,
                !userScrolledAway
            )
        }
    }
    DisposableEffect(continuity, listState) {
        continuity.captureReading = { capture.value() }
        onDispose { continuity.captureReading = null }
    }
    LaunchedEffect(listState) {
        val anchor = saved ?: return@LaunchedEffect
        if (!anchor.following && anchor.paragraph != null) {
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

    val ink = JournalPaper.ink(nightMode)
    val inkMuted = JournalPaper.inkMuted(nightMode)
    val rule = JournalPaper.rule(nightMode)
    val stamp = JournalPaper.stamp(palette, nightMode)
    val seal = JournalPaper.margin(nightMode)
    val platformRenderer = remember(agent) { PlatformRendererRegistry.resolve(agent) }

    LaunchedEffect(mapData.sessionId, mapData.turns.size) {
        val recentTexts = mapData.turns.takeLast(28).map { it.fullText }.filter { it.isNotBlank() && hasMarkdownSyntax(it) }
        if (recentTexts.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                for (t in recentTexts) MarkdownAstCache.getOrParse(t)
            }
        }
    }

    suspend fun scrollToLatestBottom(animate: Boolean) {
        if (latestLiveTurns.isEmpty()) return
        jumpAnchorId = null
        programmaticScroll = true
        try {
            if (animate) listState.animateScrollToItem(0, 0) else listState.scrollToItem(0, 0)
        } finally {
            programmaticScroll = false
        }
    }

    LaunchedEffect(listState) {
        var sawUserDrag = false
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling && !programmaticScroll) {
                    sawUserDrag = true
                    jumpAnchorId = null
                    suppressBottomJumpPill = false
                    if (!userScrolledAway) {
                        if (latestLiveTurns.isNotEmpty()) frozenTurnsSnapshot = latestLiveTurns
                        userScrolledAway = true
                    }
                } else if (!scrolling && sawUserDrag) {
                    sawUserDrag = false
                    val away = !StreamScrollAnchor.isAtBottom(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
                    userScrolledAway = away
                    if (!away) frozenTurnsSnapshot = null
                    else if (frozenTurnsSnapshot == null && latestLiveTurns.isNotEmpty()) frozenTurnsSnapshot = latestLiveTurns
                }
            }
    }

    val curLastTurnId = mapData.turns.lastOrNull()?.id.orEmpty()
    LaunchedEffect(mapData.sessionId, chatOpenNonce, chatLoadedNonce, curLastTurnId) {
        if (reversedTurns.isEmpty()) return@LaunchedEffect
        if (!userScrolledAway && !listState.isScrollInProgress) {
            val isLiveAppend = prevLastTurnId.isNotEmpty() && curLastTurnId != prevLastTurnId
            scrollToLatestBottom(animate = isLiveAppend)
        }
        prevLastTurnId = curLastTurnId
    }

    LaunchedEffect(justSentNonce) {
        val previous = continuity.seenSendNonce
        continuity.seenSendNonce = justSentNonce
        if (justSentNonce > 0L && previous != justSentNonce && latestLiveTurns.isNotEmpty() && (previous != null || saved == null)) {
            suppressBottomJumpPill = false
            userScrolledAway = false
            frozenTurnsSnapshot = null
            scrollToLatestBottom(animate = true)
        }
    }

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
                val resolvedIdx = if (expandOwner != null || currentTurns.getOrNull(targetIdx)?.id != jumpTargetMessageId) {
                    kotlinx.coroutines.withTimeoutOrNull(450L) {
                        snapshotFlow { currentTurns.indexOfFirst { it.id == jumpTargetMessageId } }
                            .filter { it >= 0 }
                            .first()
                    } ?: targetIdx
                } else {
                    targetIdx
                }
                highlightedTurnId = jumpTargetMessageId
                jumpAnchorId = jumpTargetMessageId
                val jumpOffset = ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                    targetReverseIndex = resolvedIdx,
                    pureReadingMode = pureReadingMode,
                    clearancePx = jumpClearancePx
                )
                programmaticScroll = true
                try { listState.animateScrollToItem(resolvedIdx, jumpOffset) } finally { programmaticScroll = false }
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
        val finalIdxBefore = currentTurns.indexOfFirst { it.id == banner.finalReplyId }
        val shouldAnchor = forceAnchor || (finalIdxBefore >= 0 && listState.firstVisibleItemIndex > finalIdxBefore)
        turnProcessUiState.setExpanded(banner.mainId, false)
        if (shouldAnchor) {
            scope.launch {
                val targetIdx = kotlinx.coroutines.withTimeoutOrNull(400L) {
                    snapshotFlow {
                        if (banner.mainId in turnProcessUiState.expandedTurnProcessKeys) -1
                        else currentTurns.indexOfFirst { it.id == banner.finalReplyId }
                    }.filter { it >= 0 }.first()
                } ?: return@launch
                val targetKey = currentTurns.getOrNull(targetIdx)?.let { "${it.id}_${it.turnIndex}" }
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
                    if (latestLiveTurns.isNotEmpty()) frozenTurnsSnapshot = latestLiveTurns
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
                        .onGloballyPositioned { coords ->
                            markers.viewport = coords
                            expandCompensator.updateViewportCoordinates(coords)
                            stickyThoughtsHost.updateViewportCoordinates(coords)
                        },
                    verticalArrangement = Arrangement.spacedBy(if (pureReadingMode) 14.dp else 18.dp, Alignment.Bottom),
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
                    val isUser = node.role == "user"
                    val isHighlighted = highlightedTurnId == node.id || activeSearchMatchId == node.id
                    val presentation = remember(platformRenderer.platformId, node.id, node.status, node.meta, node.raw) {
                        platformRenderer.inspectMessage(node, isUser)
                    }
                    val metaLabel = remember(node.createdAt, node.status, node.reference, node.operationId) {
                        val displayRef = WorkbenchModels.formatDisplayRef(node.reference, node.operationId)
                        buildString {
                            append(PocketModels.shortTime(node.createdAt))
                            if (node.status != "final" && node.status.isNotEmpty()) append(" · ").append(DreamColors.statusLabel(node.status))
                            if (displayRef.isNotEmpty() && node.status != "final") append(" · ").append(displayRef)
                        }
                    }
                    val older = reversedTurns.getOrNull(index + 1)
                    val date = remember(node.timestampMs, older?.timestampMs) {
                        val day = journalDay(node.timestampMs)
                        day?.takeIf { it != older?.let { turn -> journalDay(turn.timestampMs) } }
                    }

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
                        MessageSideTuck(
                            node, tucks, nightMode, palette, messageGutter,
                            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                            hintGate = tuckHintGate,
                        ) {
                        // Editorial centered date divider stamp
                        if (date != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, bottom = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = rule)
                                Text(
                                    text = "${date.year} · ${date.monthValue.toString().padStart(2, '0')} · ${date.dayOfMonth.toString().padStart(2, '0')}",
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 1.2.sp,
                                    color = inkMuted
                                )
                                HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = rule)
                            }
                        }

                        val qaRecord = remember(node.id, node.kind, node.meta, node.raw) {
                            parseQuestionAnswerRecord(node)
                        }
                        if (isUser && qaRecord != null) {
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                QuestionAnswerHistoryCard(
                                    record = qaRecord,
                                    night = nightMode,
                                    palette = palette,
                                    paper = true,
                                    highlighted = isHighlighted,
                                    onClick = { onTurnTap(node) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onTurnTap(node)
                                    },
                                    modifier = Modifier.widthIn(min = 212.dp, max = 318.dp)
                                )
                                if (!pureReadingMode && (metaLabel.isNotEmpty() || presentation.badges.isNotEmpty())) {
                                    Row(
                                        modifier = Modifier.padding(end = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        presentation.badges.forEach { badge ->
                                            JournalMetaStamp(badge = badge, night = nightMode, stamp = stamp, inkMuted = inkMuted)
                                        }
                                        if (metaLabel.isNotEmpty()) {
                                            Text(
                                                text = metaLabel,
                                                fontSize = 9.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (node.status == "uncertain") JournalPaper.warn(nightMode) else inkMuted
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (isUser) {
                            // USER MESSAGE: Right-aligned tactile sticky note card (strong visual hierarchy vs AI prose)
                            Box(
                                modifier = Modifier
                                    .widthIn(min = 128.dp, max = 312.dp)
                                    .journalStickyNote(night = nightMode, accent = seal, highlighted = isHighlighted)
                                    .combinedClickable(
                                        onClick = { onTurnTap(node) },
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onReEditTurn(node)
                                        }
                                    )
                                    .padding(start = 13.dp, end = 14.dp, top = 10.dp, bottom = 10.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    if (!pureReadingMode) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.chat_paper_user_note_header),
                                                fontSize = 9.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 0.8.sp,
                                                color = seal
                                            )
                                            if (metaLabel.isNotEmpty()) {
                                                Text(
                                                    text = metaLabel,
                                                    fontSize = 9.5.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = if (node.status == "uncertain") JournalPaper.warn(nightMode) else inkMuted
                                                )
                                            }
                                            presentation.badges.forEach { badge ->
                                                JournalMetaStamp(badge = badge, night = nightMode, stamp = stamp, inkMuted = inkMuted)
                                            }
                                        }
                                    }
                                    node.attachments.forEach { att ->
                                        AttachmentBubbleItem(
                                            att = att,
                                            resources = resources,
                                            onImageTap = onImageTap,
                                            nightMode = nightMode,
                                            palette = palette,
                                            onAccentSurface = false,
                                        )
                                    }
                                    if (node.fullText.isNotBlank()) {
                                        CompositionLocalProvider(
                                            LocalParagraphMarkers provides markers,
                                            LocalContentColor provides ink
                                        ) {
                                            CollapsibleUserMessage(
                                                messageKey = "${mapData.sessionId}:${node.id}",
                                                text = node.fullText,
                                                isSecondarySession = isSecondarySession
                                            ) {
                                                val handleUserLink: ((String) -> Unit)? = remember(
                                                    mapData.sessionId,
                                                    node.id,
                                                    node.fullText,
                                                    node.documentRefs,
                                                    node.hasServerDocumentRefs,
                                                    onOpenMarkdownDoc,
                                                    onOpenExternalLink
                                                ) {
                                                    if (onOpenMarkdownDoc == null && onOpenExternalLink == null) {
                                                        null
                                                    } else {
                                                        { href ->
                                                            val docReq = if (onOpenMarkdownDoc != null) {
                                                                resolveMarkdownDocRequest(
                                                                    sessionId = mapData.sessionId,
                                                                    messageId = node.id,
                                                                    messageText = node.fullText,
                                                                    tappedHref = href,
                                                                    documentRefs = node.documentRefs,
                                                                    hasServerDocumentRefs = node.hasServerDocumentRefs
                                                                )
                                                            } else {
                                                                null
                                                            }
                                                            if (docReq != null) {
                                                                onOpenMarkdownDoc?.invoke(docReq)
                                                            } else if (!isLocalMarkdownHref(href)) {
                                                                onOpenExternalLink?.invoke(href)
                                                            }
                                                        }
                                                    }
                                                }
                                                ChatMarkdown(
                                                    content = node.fullText,
                                                    nightMode = nightMode,
                                                    accent = seal,
                                                    onAccentSurface = false,
                                                    stableKey = node.id,
                                                    isStreaming = false,
                                                    onOpenExternalLink = handleUserLink
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // AI REPLY: Editorial prose written directly on cotton paper
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (!pureReadingMode) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (agent.isNotBlank()) {
                                            val finalStamp = if (index == 0 && !userScrolledAway) {
                                                Modifier.paperStateInk(mapData.sessionId to node.id, node.status, stamp) { before, after ->
                                                    val firstFinal = printsFinalReply(before, after) && printedReply.value != node.id
                                                    if (firstFinal) printedReply.value = node.id
                                                    firstFinal
                                                }
                                            } else Modifier
                                            Box(modifier = finalStamp) {
                                                PocketRoleTile(agent, 18.dp, nightMode)
                                            }
                                            Text(
                                                text = DreamColors.agentLabel(agent),
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Serif,
                                                fontWeight = FontWeight.Bold,
                                                color = ink,
                                                maxLines = 1
                                            )
                                        }
                                        if (metaLabel.isNotEmpty()) {
                                            Text(
                                                text = metaLabel,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (node.status == "uncertain") JournalPaper.warn(nightMode) else inkMuted,
                                                maxLines = 1
                                            )
                                        }
                                        presentation.badges.forEach { badge ->
                                            JournalMetaStamp(badge = badge, night = nightMode, stamp = stamp, inkMuted = inkMuted)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(start = 4.dp)
                                                .height(0.65.dp)
                                                .background(rule.copy(alpha = 0.7f))
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (isHighlighted) {
                                                Modifier.journalEntry(nightMode, user = false, highlighted = true)
                                            } else Modifier
                                        )
                                        .combinedClickable(
                                            onClick = { onTurnTap(node) },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onQuoteTurn(node)
                                            }
                                        )
                                        .padding(horizontal = 2.dp, vertical = 2.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val processCount = remember(displayedProjection, node.id) {
                                            displayedProjection.processEntries(node.id).size
                                        }
                                        if (processCount > 0) {
                                            TurnProcessToggleBar(
                                                processCount = processCount,
                                                mainId = displayedProjection.hierarchy.ownerOf(node.id) ?: node.id,
                                                uiState = turnProcessUiState,
                                                night = nightMode,
                                                palette = palette
                                            )
                                        }
                                        node.attachments.forEach { att ->
                                            AttachmentBubbleItem(
                                                att = att,
                                                resources = resources,
                                                onImageTap = onImageTap,
                                                nightMode = nightMode,
                                                palette = palette,
                                                onAccentSurface = false,
                                            )
                                        }
                                        val turnMeta = remember(node.id, node.meta, node.raw) {
                                            parseTurnMeta(node.meta ?: node.raw?.optJSONObject("meta"))
                                        }
                                        if (turnMeta.hasThoughts || turnMeta.thoughtsStreaming) {
                                            ModelThoughtsCard(
                                                thoughts = turnMeta.thoughts,
                                                streaming = turnMeta.thoughtsStreaming || (node.status == "streaming" && node.fullText.isBlank()),
                                                night = nightMode,
                                                palette = palette,
                                                messageKey = "${mapData.sessionId}:${node.id}"
                                            )
                                        }
                                        if (node.fullText.isNotBlank()) {
                                            CompositionLocalProvider(
                                                LocalParagraphMarkers provides markers,
                                                LocalContentColor provides ink
                                            ) {
                                                val isBottomTail = node.id == reversedTurns.firstOrNull()?.id
                                                val handleAiLink: ((String) -> Unit)? = remember(
                                                    mapData.sessionId,
                                                    node.id,
                                                    node.fullText,
                                                    node.documentRefs,
                                                    node.hasServerDocumentRefs,
                                                    onOpenMarkdownDoc,
                                                    onOpenExternalLink
                                                ) {
                                                    if (onOpenMarkdownDoc == null && onOpenExternalLink == null) {
                                                        null
                                                    } else {
                                                        { href ->
                                                            val docReq = if (onOpenMarkdownDoc != null) {
                                                                resolveMarkdownDocRequest(
                                                                    sessionId = mapData.sessionId,
                                                                    messageId = node.id,
                                                                    messageText = node.fullText,
                                                                    tappedHref = href,
                                                                    documentRefs = node.documentRefs,
                                                                    hasServerDocumentRefs = node.hasServerDocumentRefs
                                                                )
                                                            } else {
                                                                null
                                                            }
                                                            if (docReq != null) {
                                                                onOpenMarkdownDoc?.invoke(docReq)
                                                            } else if (!isLocalMarkdownHref(href)) {
                                                                onOpenExternalLink?.invoke(href)
                                                            }
                                                        }
                                                    }
                                                }
                                                JournalPacedProseBody(
                                                    messageId = node.id,
                                                    fullText = node.fullText,
                                                    status = node.status,
                                                    canStreamLive = chatActive && isBottomTail,
                                                    pacePreset = streamPacePreset,
                                                    freezeDisplay = userScrolledAway && isBottomTail,
                                                    nightMode = nightMode,
                                                    palette = palette,
                                                    xmlTagRules = xmlTagRules,
                                                    stamp = stamp,
                                                    inkMuted = inkMuted,
                                                    richRefs = node.richRefs,
                                                    onOpenExternalLink = handleAiLink
                                                )
                                            }
                                        }
                                        val richImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
                                        if (richImages.isNotEmpty()) {
                                            RichMediaImageGallery(
                                                sessionId = mapData.sessionId,
                                                messageId = node.id,
                                                refs = richImages,
                                                resources = resources,
                                                nightMode = nightMode,
                                                palette = palette,
                                                onOpenLightbox = onRichMediaTap
                                            )
                                        }
                                    }
                                }

                                if (node.canViewProcess() && !pureReadingMode) {
                                    Spacer(Modifier.height(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .journalStamp(night = nightMode, tint = seal, selected = false, cornerRadius = 4.dp)
                                            .clickable { onViewProcess(node) }
                                            .padding(horizontal = 8.dp, vertical = 3.5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.chat_paper_process_chevron),
                                            fontSize = 10.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            color = seal
                                        )
                                    }
                                }
                            }
                        }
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
                                .journalCard(night = nightMode, cornerRadius = 5.dp, stackedShadow = false)
                                .clickable(enabled = !loadingHistory) { onLoadOlder() }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (loadingHistory) {
                                CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = stamp)
                                Spacer(Modifier.width(8.dp))
                                Text(loadingHistoryHint.ifBlank { stringResource(R.string.chat_paper_loading_older_hint) }, color = ink, fontSize = 12.sp)
                            } else {
                                Text(stringResource(R.string.chat_paper_load_older_button), color = ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
            }
        }

        // Isolated unified mid-read sticky thoughts / process collapse ribbon (Paper Journal stationery style, zero GlassProbe hits)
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

        // Right-edge pure-vector Bookmark Jump Tab [ ↑ | ☰ | ↓ ] matching ArchipelagoMessageStream
        if (!pureReadingMode && reversedTurns.isNotEmpty()) {
            PaperBookmarkJumpTab(
                listState = listState,
                reversedTurns = reversedTurns,
                hasHiddenUpdates = hasHiddenStreamUpdates,
                suppressBottomOffsetPill = suppressBottomJumpPill,
                nightMode = nightMode,
                palette = palette,
                bottomPadding = (bottomContentPadding - 2.dp).coerceAtLeast(8.dp),
                onOpenOutline = onOpenOutline,
                onJumpPrevUser = { target ->
                    jumpAnchorId = reversedTurns.getOrNull(target)?.id
                    suppressBottomJumpPill = false
                    if (!userScrolledAway && latestLiveTurns.isNotEmpty()) frozenTurnsSnapshot = latestLiveTurns
                    userScrolledAway = true
                    val jumpOffset = ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                        targetReverseIndex = target,
                        pureReadingMode = pureReadingMode,
                        clearancePx = jumpClearancePx
                    )
                    scope.launch {
                        programmaticScroll = true
                        try { listState.animateScrollToItem(target, jumpOffset) } finally { programmaticScroll = false }
                    }
                },
                onJumpLatest = {
                    suppressBottomJumpPill = false
                    userScrolledAway = false
                    frozenTurnsSnapshot = null
                    scope.launch { scrollToLatestBottom(animate = true) }
                },
                modifier = Modifier.align(Alignment.BottomEnd)
            )
        }
    }
}

@Composable
private fun JournalMetaStamp(
    badge: MessageMetaBadge,
    night: Boolean,
    stamp: Color,
    inkMuted: Color
) {
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> stamp
        MessageMetaBadge.BadgeTone.WARN -> JournalPaper.warn(night)
        MessageMetaBadge.BadgeTone.LIVE -> JournalPaper.pine(night)
        MessageMetaBadge.BadgeTone.DANGER -> JournalPaper.margin(night)
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkMuted
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(col.copy(alpha = if (night) 0.07f else 0.045f))
            .border(0.65.dp, col.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(badge.localizedLabel(), fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = col, maxLines = 1)
    }
}

@Composable
private fun JournalPacedProseBody(
    messageId: String,
    fullText: String,
    status: String,
    canStreamLive: Boolean,
    pacePreset: StreamingRenderPacer.PacePreset,
    freezeDisplay: Boolean,
    nightMode: Boolean,
    palette: String = "mint",
    xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    stamp: Color,
    inkMuted: Color,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null
) {
    val isCurrentlyStreaming = canStreamLive && status == "streaming"
    var observedStreaming by remember(messageId) { mutableStateOf(isCurrentlyStreaming) }
    if (isCurrentlyStreaming && !observedStreaming) observedStreaming = true

    val shouldPace = StreamingRenderPacer.shouldPaceMessage(
        isUser = false,
        status = if (isCurrentlyStreaming) "streaming" else "final",
        preset = pacePreset,
        wasObservedStreaming = observedStreaming && isCurrentlyStreaming
    )
    var revealedCount by remember(messageId) { mutableIntStateOf(fullText.length) }
    if (!isCurrentlyStreaming && !freezeDisplay && revealedCount != fullText.length) {
        revealedCount = fullText.length
    } else if (revealedCount == 0 && fullText.length > 80) {
        revealedCount = fullText.length
    }
    var frozenRawLimit by remember(messageId) { mutableIntStateOf(-1) }
    if (freezeDisplay && !shouldPace && isCurrentlyStreaming) {
        if (frozenRawLimit < 0) frozenRawLimit = fullText.length
    } else if (!freezeDisplay && frozenRawLimit >= 0) {
        frozenRawLimit = -1
    }

    val latestFullText by rememberUpdatedState(fullText)
    val latestIsStreaming by rememberUpdatedState(isCurrentlyStreaming)
    val latestPreset by rememberUpdatedState(pacePreset)
    val latestFreezeDisplay by rememberUpdatedState(freezeDisplay)

    LaunchedEffect(messageId, shouldPace, pacePreset) {
        if (!shouldPace) {
            revealedCount = latestFullText.length
            return@LaunchedEffect
        }
        if (revealedCount > latestFullText.length) revealedCount = latestFullText.length
        var lastFrameNs = 0L
        var carry = 0.0
        while (true) {
            val target = latestFullText
            val targetLen = target.length
            if (!latestIsStreaming) {
                revealedCount = targetLen
                break
            }
            if (revealedCount > targetLen) {
                revealedCount = targetLen
                carry = 0.0
            }
            val backlog = targetLen - revealedCount
            if (latestFreezeDisplay || backlog <= 0) {
                lastFrameNs = 0L
                val displayedLen = revealedCount
                snapshotFlow {
                    Triple(latestFullText.length, latestFreezeDisplay, latestIsStreaming)
                }.first { (len, isFrozen, isStreaming) ->
                    !isStreaming || (!isFrozen && len != displayedLen)
                }
                continue
            }
            val frameNs = withFrameNanos { it }
            val dtMs = if (lastFrameNs == 0L) 16L else ((frameNs - lastFrameNs) / 1_000_000L).coerceIn(4L, 120L)
            lastFrameNs = frameNs
            val (step, nextCarry) = StreamingRenderPacer.computeFrameAdvance(
                preset = latestPreset,
                backlogChars = backlog,
                dtMs = dtMs,
                isFinal = false,
                fractionalCarry = carry
            )
            carry = nextCarry
            if (step > 0 && !latestFreezeDisplay) {
                revealedCount = StreamingRenderPacer.advanceSafeIndex(target, revealedCount, step)
            }
        }
    }

    val effectiveCount = when {
        !shouldPace && freezeDisplay && frozenRawLimit >= 0 -> frozenRawLimit.coerceIn(0, fullText.length)
        !shouldPace -> fullText.length
        else -> revealedCount.coerceIn(0, fullText.length)
    }
    val shownText = if (effectiveCount >= fullText.length) fullText else fullText.substring(0, effectiveCount)
    val activelyStreaming = shouldPace && !freezeDisplay && (status == "streaming" || effectiveCount < fullText.length)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (shownText.isNotEmpty()) {
            RichParsedMarkdownBody(
                text = shownText,
                rules = xmlTagRules,
                nightMode = nightMode,
                palette = palette,
                accent = stamp,
                onAccentSurface = false,
                stableKey = messageId,
                isStreaming = activelyStreaming,
                richRefs = if (!activelyStreaming && shownText.length == fullText.length) richRefs else emptyList(),
                onOpenExternalLink = onOpenExternalLink
            )
        }
        if (activelyStreaming) {
            val remaining = (fullText.length - effectiveCount).coerceAtLeast(0)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(stamp))
                Text(
                    text = if (remaining > 40) stringResource(R.string.chat_paper_streaming_pace, pacePreset.label) else stringResource(R.string.chat_paper_streaming_writing),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkMuted
                )
                if (remaining > 60) {
                    Text(
                        text = stringResource(R.string.chat_streaming_expand_now),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = stamp,
                        modifier = Modifier.clickable { revealedCount = fullText.length }
                    )
                }
            }
        }
    }
}
