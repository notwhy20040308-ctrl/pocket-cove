package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
    onLoadAnchor: (String, (Boolean) -> Unit) -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    dispatchPackIntent: (PackIntent) -> Boolean,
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
    val platformRenderer = LocalChatPlatformRegistry.current.resolve(agent).renderer
    val viewport = rememberStreamViewport(
        continuity, mapData, chatActive, chatOpenNonce, chatLoadedNonce, justSentNonce,
        jumpTargetMessageId, jumpNonce, pureReadingMode, bottomContentPadding,
        loadingHistory, hasOlder, onLoadOlder, onLoadAnchor, platformRenderer
    )
    val reversedTurns = viewport.rows
    val stickyHost = rememberStickyThoughtsHost(viewport.listState, topContentPadding, bottomContentPadding)
    val messageGutter = if (pureReadingMode) 12.dp else 16.dp
    val printedReply = remember(mapData.sessionId) { mutableStateOf<String?>(null) }
    JournalStreamEdges(viewport, pureReadingMode, onEdgeLevels)

    Box(modifier = Modifier.fillMaxSize()) {
        if (reversedTurns.isEmpty()) {
            HistoryEmptyOverlay(
                loadingHistory = loadingHistory,
                loadingHistoryHint = loadingHistoryHint,
                hasOlder = hasOlder,
                nightMode = nightMode,
                onLoadOlder = viewport::loadOlder,
                modifier = Modifier.align(Alignment.Center),
                isSecondarySession = isSecondarySession,
                sessionRunning = sessionRunning,
                liveProgressTitle = liveProgressTitle,
                liveProgressDetail = liveProgressDetail,
                onOpenSubagents = onOpenSubagents
            )
        } else {
            StreamViewportList(
                viewport = viewport, continuity = continuity, sessionId = mapData.sessionId,
                chatOpenNonce = chatOpenNonce, resources = resources, nightMode = nightMode, palette = palette,
                pureReadingMode = pureReadingMode, messageGutter = messageGutter,
                nativeSpacingDp = if (pureReadingMode) 14 else 18,
                topContentPadding = topContentPadding, bottomContentPadding = bottomContentPadding,
                dispatchPackIntent = dispatchPackIntent, stickyHost = stickyHost, alignTucksByRole = true,
                olderContent = if (hasOlder) {
                    { JournalStreamLoadOlder(nightMode, palette, messageGutter, loadingHistory, loadingHistoryHint, viewport::loadOlder) }
                } else null
            ) { index, node, older, quoteJump ->
                JournalMessageBubble(
                    node = node, older = older, sessionId = mapData.sessionId, agent = agent,
                    platformRenderer = platformRenderer, resources = resources, markers = viewport.markers,
                    isHighlighted = viewport.highlightedId == node.id || activeSearchMatchId == node.id,
                    isBottomTail = index == 0, userScrolledAway = viewport.away, chatActive = chatActive,
                    pureReadingMode = pureReadingMode, isSecondarySession = isSecondarySession,
                    nightMode = nightMode, palette = palette, streamPacePreset = streamPacePreset, xmlTagRules = xmlTagRules,
                    displayedProjection = viewport.projection, turnProcessUiState = viewport.processUiState,
                    printedReply = printedReply, quoteJumpHandler = quoteJump,
                    onTurnTap = onTurnTap, onReEditTurn = onReEditTurn, onQuoteTurn = onQuoteTurn, onViewProcess = onViewProcess,
                    onImageTap = onImageTap, onRichMediaTap = onRichMediaTap, onOpenExternalLink = onOpenExternalLink,
                    onOpenMarkdownDoc = onOpenMarkdownDoc
                )
            }
        }

        if (reversedTurns.isNotEmpty()) {
            StickyThoughtsOverlay(
                host = stickyHost,
                nightMode = nightMode,
                palette = palette,
                topContentPadding = topContentPadding,
                modifier = Modifier.align(Alignment.TopCenter),
                listState = viewport.listState,
                expandedProcessSpans = viewport.expandedSpans,
                onCollapseProcess = { viewport.collapse(it, true) }
            )
        }
        if (!pureReadingMode && reversedTurns.isNotEmpty()) {
            PaperBookmarkJumpTab(
                renderer = viewport.renderer,
                listState = viewport.listState, reversedTurns = reversedTurns,
                hasHiddenUpdates = viewport.hiddenUpdates, suppressBottomOffsetPill = viewport.suppressBottomPill,
                nightMode = nightMode, palette = palette, bottomPadding = (bottomContentPadding - 2.dp).coerceAtLeast(8.dp),
                onOpenOutline = onOpenOutline, onJumpPrevUser = viewport::jumpPrevious,
                onJumpLatest = viewport::jumpLatest, modifier = Modifier.align(Alignment.BottomEnd)
            )
        }
    }
}

@Composable
private fun JournalStreamLoadOlder(
    nightMode: Boolean, palette: String, messageGutter: Dp, loadingHistory: Boolean,
    loadingHistoryHint: String, loadOlder: () -> Unit
) {
    val ink = JournalPaper.ink(nightMode)
    val stamp = JournalPaper.stamp(palette, nightMode)
    val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = messageGutter)
            .semantics { contentDescription = loadOlderDesc }
            .journalCard(night = nightMode, cornerRadius = 5.dp, stackedShadow = false)
            .clickable(enabled = !loadingHistory, onClick = loadOlder)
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

@Composable
private fun JournalStreamEdges(
    viewport: StreamViewportController,
    pureReadingMode: Boolean,
    onEdgeLevels: (JournalEdgeLevels) -> Unit
) {
    val rampPx = with(LocalDensity.current) { 24.dp.toPx() }
    val publishEdges by rememberUpdatedState(onEdgeLevels)
    val listState = viewport.listState
    val empty = viewport.rows.isEmpty()
    LaunchedEffect(listState, rampPx, pureReadingMode, empty) {
        // Bound the measured prefix by the actual item spacing. This covers tiny rows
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
                    val turn = viewport.rows.getOrNull(i)
                    val cached = prefixSizes[i]?.takeIf { it.first == turn?.streamRowKey() }
                    (cached?.second ?: full) + spacing
                }
            }
            journalEdgeLevels(!empty && !pureReadingMode && visible.isNotEmpty(),
                listState.canScrollForward, listState.canScrollBackward, history, latest, rampPx)
        }.collect { publishEdges(it) }
    }
}
