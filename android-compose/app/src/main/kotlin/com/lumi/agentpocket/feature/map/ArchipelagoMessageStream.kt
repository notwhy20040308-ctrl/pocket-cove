package com.lumi.agentpocket

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    val floatingChrome = LocalPocketSkinTokens.current.floatingChrome
    val tokens = rememberAdaptiveSheetTokens(night = nightMode, palette = palette)
    val messageGutter = if (pureReadingMode) 7.dp else 12.dp
    val glassJumpPillTransition = if (floatingChrome && !pureReadingMode && reversedTurns.isNotEmpty()) {
        val visible = rememberJumpPillVisible(viewport.listState, viewport.hiddenUpdates, viewport.suppressBottomPill)
        updateTransition(targetState = visible, label = "GlassJumpPillVisibility")
    } else null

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
                nativeSpacingDp = if (pureReadingMode) 10 else 14,
                topContentPadding = topContentPadding, bottomContentPadding = bottomContentPadding,
                dispatchPackIntent = dispatchPackIntent, stickyHost = stickyHost,
                modifier = Modifier,
                olderContent = if (hasOlder) {
                    {
                        GlassStreamLoadOlder(
                            messageGutter = messageGutter,
                            loadingHistory = loadingHistory,
                            loadingHistoryHint = loadingHistoryHint,
                            loadOlder = viewport::loadOlder,
                        )
                    }
                } else null
            ) { index, node, older, quoteJump ->
                CompositionLocalProvider(LocalQuoteBlockJump provides quoteJump) {
                    ArchipelagoMessageBubble(
                        node = node, older = older, sessionId = mapData.sessionId, agent = agent,
                        platformRenderer = platformRenderer, resources = resources, markers = viewport.markers,
                        isHighlighted = viewport.highlightedId == node.id || activeSearchMatchId == node.id,
                        canStreamLive = chatActive && index == 0, freezeDisplay = index == 0 && viewport.away,
                        pureReadingMode = pureReadingMode, nightMode = nightMode, palette = palette,
                        streamPacePreset = streamPacePreset, xmlTagRules = xmlTagRules,
                        fusedProcessCount = viewport.projection.processEntries(node.id).size,
                        processMainId = viewport.projection.hierarchy.ownerOf(node.id) ?: node.id,
                        turnProcessUiState = viewport.processUiState, onTurnTap = onTurnTap,
                        onReEditTurn = onReEditTurn, onQuoteTurn = onQuoteTurn, onViewProcess = onViewProcess,
                        onImageTap = onImageTap, onRichMediaTap = onRichMediaTap,
                        onOpenExternalLink = onOpenExternalLink, onOpenMarkdownDoc = onOpenMarkdownDoc,
                        isSecondarySession = isSecondarySession
                    )
                }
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
            val bottomPadding = (bottomContentPadding - 2.dp).coerceAtLeast(8.dp)
            if (!floatingChrome) {
                PaperBookmarkJumpTab(
                    renderer = viewport.renderer,
                    listState = viewport.listState, reversedTurns = reversedTurns,
                    hasHiddenUpdates = viewport.hiddenUpdates, suppressBottomOffsetPill = viewport.suppressBottomPill,
                    nightMode = nightMode, palette = palette, bottomPadding = bottomPadding,
                    onJumpPrevUser = viewport::jumpPrevious, onOpenOutline = onOpenOutline,
                    onJumpLatest = viewport::jumpLatest, modifier = Modifier.align(Alignment.BottomEnd)
                )
            } else {
                CompositionLocalProvider(LocalGlassJumpPillTransition provides glassJumpPillTransition) {
                    FloatingJumpPill(
                        renderer = viewport.renderer,
                        listState = viewport.listState, reversedTurns = reversedTurns,
                        hasHiddenUpdates = viewport.hiddenUpdates, suppressBottomOffsetPill = viewport.suppressBottomPill,
                        nightMode = nightMode, palette = palette, accent = tokens.accent,
                        inkMain = tokens.inkMain, inkSub = tokens.inkSub, bottomPadding = bottomPadding,
                        onJumpPrevUser = viewport::jumpPrevious,
                        onOpenOutline = onOpenOutline, onJumpLatest = viewport::jumpLatest,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassStreamLoadOlder(
    messageGutter: Dp,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    loadOlder: () -> Unit,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val accent = skinTokens.accent
    val inkMain = skinTokens.inkPrimary
    val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = messageGutter)
            .semantics { contentDescription = loadOlderDesc }
            .let { mod ->
                with(surfaceProvider) {
                    mod.floatingOverlaySurface(
                        tokens = skinTokens,
                        tint = accent,
                        shape = skinTokens.chipShape,
                    )
                }
            }
            .clickable(enabled = !loadingHistory, onClick = loadOlder)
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
