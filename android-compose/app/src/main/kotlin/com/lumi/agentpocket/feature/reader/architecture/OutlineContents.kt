package com.lumi.agentpocket

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.SessionCapabilities.OutlineAnchor
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Session Outline v2 — dual-skin (Liquid Glass frosted crystal / Paper Journal stationery dossier):
 * - Main question turns with compact rows for interruptions and commentary.
 * - Distilled headline hierarchy: strips machine prefixes (`[来自手机 AgentPocket · P-XX]`, `【P-XX · ISS-YYY】`)
 *   into a whisper-quiet micro-badge so the user's real question takes top visual focus.
 * - Right-edge draggable Fast Scroller with live `#N · HH:mm` floating preview bubble and haptic ticks.
 * - Strict Paper Journal isolation: zero `GlassProbe` hits when `paper == true`.
 */
@Composable
internal fun OutlineContents(
    state: ChatProjection,
    continuity: ChatContinuity,
    readingId: String?,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    ink: Color,
    secondary: Color,
    accent: Color,
    onDismiss: () -> Unit,
    onLoadOlder: () -> Unit,
    onJump: (String) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    searchHistory: suspend (String) -> ChatRemoteSearchState?,
    docked: Boolean = false,
) {
    val night = state.nightMode
    val palette = state.themePalette
    val turns = state.mapData.turns
    val expandedTurnProcessKeys = rememberTurnProcessUiState(continuity).expandedTurnProcessKeys
    val tailActive = state.chatStatus == "running" || state.chatStatus == "streaming"
    val renderer = LocalChatPlatformRegistry.current.resolve(state.activeSession?.agent).renderer
    val index = remember(turns, state.remoteOutline, tailActive, renderer) {
        HierarchicalOutline(turns, state.remoteOutline, tailActive = tailActive, renderer = renderer)
    }
    var query by continuity.outlineQuery
    val trimmedQuery = query.trim()
    val searching = trimmedQuery.isNotEmpty()
    val rows = remember(index, trimmedQuery, expandedTurnProcessKeys) { index.filter(trimmedQuery, expandedTurnProcessKeys) }
    val loadedIds = remember(turns) { turns.mapNotNull { it.id }.toHashSet() }
    val sessionId = state.activeSession?.id.orEmpty()
    val canSearch = state.offlineDemoMode || (state.connMeta.online && !state.connMeta.stale)
    var retry by remember(sessionId, trimmedQuery) { mutableIntStateOf(0) }
    var historyResult by remember(sessionId, trimmedQuery, canSearch, retry) {
        mutableStateOf<OutlineHistoryResult?>(null)
    }
    LaunchedEffect(sessionId, trimmedQuery, canSearch, retry) {
        if (searching && canSearch && sessionId.isNotEmpty()) {
            if (retry == 0) delay(350)
            historyResult = searchOutlineHistory(sessionId, trimmedQuery, searchHistory)
        }
    }
    val historyStatus = if (searching && (!canSearch || sessionId.isEmpty())) OutlineHistoryResult.Unavailable else historyResult
    val historyPage = historyStatus as? OutlineHistoryResult.Loaded
    val remoteMatches = remember(historyPage, rows) {
        val localIds = rows.mapTo(HashSet(rows.size)) { it.messageId }
        historyPage?.additionalMatches(localIds).orEmpty()
    }
    val mainCount = remember(index, rows) { rows.count { index.headingOf(it.messageId)?.kind == TurnNodeKind.QUESTION } }
    val current = remember(index, readingId, expandedTurnProcessKeys) { index.currentId(readingId, expandedTurnProcessKeys) }
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val heading = skinTokens.typography.titleFont
    val actionShape = skinTokens.shapes.card
    val searchShape = skinTokens.shapes.input

    var pending by remember(sessionId, trimmedQuery) { mutableStateOf<OutlineJump?>(null) }
    DisposableEffect(sessionId, trimmedQuery) { onDispose { pending = null } }

    fun go(id: String) {
        pending = null
        onJump(id)
        onDismiss()
    }

    fun selectTarget(id: String, loaded: Boolean) {
        if (loaded) {
            go(id)
        } else if (pending == null) {
            val request = OutlineJump(id)
            pending = request
            onJumpToUnloadedAnchor(id) { ok ->
                if (pending === request) {
                    pending = if (ok) request.copy(ready = true) else null
                }
            }
        }
    }

    // The history callback may arrive before the loaded page reaches the stream projection.
    val readyTarget = pending?.takeIf { it.ready }?.id
    LaunchedEffect(readyTarget, loadedIds) {
        if (readyTarget != null && readyTarget in loadedIds) go(readyTarget)
    }

    val actionPillBg = skinTokens.colors.pillIdleBg
    val headerIconShape = skinTokens.shapes.control

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(if (docked) 1f else 0.88f)
            .padding(start = 16.dp, end = 12.dp)
    ) {
        val jumpTopDesc = stringResource(R.string.chat_outline_jump_top)
        val jumpBottomDesc = stringResource(R.string.chat_outline_jump_bottom)
        val searchOutlineDesc = stringResource(R.string.chat_outline_search_desc)
        val fastScrollerDesc = stringResource(R.string.chat_outline_fast_scroller_desc)
        // Header row: clean title + turn counter + compact top/bottom/close actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 4.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(if (skinTokens.capabilities.showEditorialDoubleRules) R.string.chat_outline_title_paper else R.string.chat_outline_title),
                color = ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = heading
            )
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .clip(skinTokens.shapes.badge)
                    .background(actionPillBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (searching) {
                        stringResource(R.string.chat_outline_match_count, rows.size + remoteMatches.size)
                    } else {
                        stringResource(R.string.chat_outline_turn_count, mainCount)
                    },
                    color = secondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
            if (state.outlineLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(start = 6.dp).size(12.dp),
                    color = accent,
                    strokeWidth = 1.6.dp
                )
            }
            Spacer(Modifier.weight(1f))
            val earlier = index.entries.firstOrNull()?.takeIf { it.listIndex < 0 && state.hasOlderMessages }
            val topTarget = earlier?.messageId ?: rows.firstOrNull()?.messageId ?: turns.firstOrNull()?.id
            val bottomTarget = rows.lastOrNull()?.messageId ?: turns.lastOrNull()?.id
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(headerIconShape)
                        .background(actionPillBg)
                        .semantics { contentDescription = jumpTopDesc }
                        .clickable(enabled = topTarget != null, role = Role.Button) {
                            topTarget?.let { selectTarget(it, it != earlier?.messageId) }
                        }
                ) {
                    OutlineAlignTopIcon(
                        tint = if (topTarget != null) ink else ink.copy(alpha = 0.34f)
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(headerIconShape)
                        .background(actionPillBg)
                        .semantics { contentDescription = jumpBottomDesc }
                        .clickable(enabled = bottomTarget != null, role = Role.Button) {
                            bottomTarget?.let { selectTarget(it, (rows.lastOrNull()?.listIndex ?: 0) >= 0) }
                        }
                ) {
                    OutlineAlignBottomIcon(
                        tint = if (bottomTarget != null) ink else ink.copy(alpha = 0.34f)
                    )
                }
                if (!docked) {
                    val closeOutlineDesc = stringResource(R.string.chat_outline_close)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(headerIconShape)
                            .background(actionPillBg)
                            .semantics { contentDescription = closeOutlineDesc }
                            .clickable(role = Role.Button, onClick = onDismiss)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(17.dp), tint = ink)
                    }
                }
            }
        }

        val searchBoxMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .padding(end = 4.dp)
                .heightIn(min = 40.dp)
                .surfaceRole(
                    role = UiSurfaceRole.INSET,
                    tokens = skinTokens,
                    shape = searchShape,
                    tint = Color.Unspecified,
                    active = false,
                )
                .semantics { contentDescription = searchOutlineDesc }
        }
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            textStyle = TextStyle(color = ink, fontSize = 14.sp),
            cursorBrush = SolidColor(accent),
            modifier = searchBoxMod,
            decorationBox = { inner ->
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Search, null, Modifier.size(16.dp), tint = secondary)
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        if (query.isEmpty()) {
                            Text(stringResource(R.string.chat_outline_search_placeholder), color = secondary.copy(alpha = 0.78f), fontSize = 13.sp)
                        }
                        inner()
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { query = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.chat_outline_clear_search), Modifier.size(15.dp), tint = ink)
                        }
                    }
                }
            }
        )

        Spacer(Modifier.height(8.dp))

        val showLoadOlder = state.hasOlderMessages && !searching
        val statusLabel = when {
            searching && historyStatus == null -> R.string.chat_outline_searching
            historyStatus == OutlineHistoryResult.Unavailable -> R.string.chat_outline_search_unavailable
            historyStatus == OutlineHistoryResult.Failed -> R.string.chat_outline_search_failed
            rows.isEmpty() && remoteMatches.isEmpty() && historyPage?.page?.truncated != true ->
                if (searching) R.string.chat_outline_no_match else R.string.chat_outline_empty
            else -> null
        }
        val rowCount = rows.size + remoteMatches.size
        key(trimmedQuery) {
            val initial = if (query.isBlank()) current else null
            val scroll = rememberLazyListState(OutlineIndex.openingIndex(rows, initial, showLoadOlder))
            // A cold chat can receive its first anchor after the sheet has mounted.
            var positioned by remember { mutableStateOf(initial != null) }
            LaunchedEffect(initial) {
                if (!positioned && initial != null) {
                    scroll.scrollToItem(OutlineIndex.openingIndex(rows, initial, showLoadOlder))
                    positioned = true
                }
            }

            val showFastScroller = scroll.showFastScroller(rowCount)
            var isScrubbing by remember { mutableStateOf(false) }
            val scrubDimAlpha by animateFloatAsState(
                targetValue = if (isScrubbing) (if (night) 0.36f else 0.16f) else 0f,
                animationSpec = tween(120),
                label = "outlineScrubDim"
            )

            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = if (showFastScroller) FastScrollHitWidth else 4.dp),
                    state = scroll,
                    contentPadding = PaddingValues(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (showLoadOlder) {
                        item(key = "_load_older") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(actionShape)
                                    .clickable(enabled = !state.loadingHistory && pending == null, onClick = onLoadOlder)
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.loadingHistory) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.padding(end = 6.dp).size(12.dp),
                                        color = accent,
                                        strokeWidth = 1.5.dp
                                    )
                                }
                                Text(
                                    text = stringResource(if (state.loadingHistory) R.string.chat_outline_loading_older else R.string.chat_outline_load_older),
                                    color = accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                    if (statusLabel != null) {
                        item(key = "_search_status") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(statusLabel),
                                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                                    color = secondary,
                                    fontSize = 13.sp,
                                )
                                if (historyStatus == OutlineHistoryResult.Failed) {
                                    IconButton(onClick = { retry++ }) {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            contentDescription = stringResource(R.string.chat_outline_search_retry),
                                            tint = ink,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    items(rows, key = { it.messageId }) { row ->
                        OutlineRow(
                            row = row,
                            heading = index.headingOf(row.messageId),
                            current = current == row.messageId,
                            pending = pending?.id == row.messageId,
                            highlightQuery = trimmedQuery,
                            skinTokens = skinTokens,
                            family = heading,
                            ink = ink,
                            secondary = secondary,
                            accent = accent,
                            onClick = { selectTarget(row.messageId, row.listIndex >= 0) }
                        )
                    }
                    items(remoteMatches, key = { "history:" + it.messageId }) { match ->
                        OutlineRemoteMatchRow(
                            match = match,
                            query = trimmedQuery,
                            pending = pending?.id == match.messageId,
                            skinTokens = skinTokens,
                            ink = ink,
                            secondary = secondary,
                            accent = accent,
                            onClick = { selectTarget(match.messageId, match.messageId in loadedIds) },
                        )
                    }
                    if (historyPage?.page?.truncated == true) {
                        item(key = "_search_truncated") {
                            Text(
                                text = stringResource(R.string.chat_outline_search_truncated),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                color = secondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                if (scrubDimAlpha > 0.005f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(skinTokens.shapes.card)
                            .background(
                                skinTokens.colors.scrimColor.copy(alpha = scrubDimAlpha)
                            )
                    )
                }

                if (showFastScroller) {
                    ListFastScroller(
                        rowCount = rowCount,
                        description = fastScrollerDesc,
                        previewAt = { position ->
                            rows.getOrNull(position)?.let { row ->
                                FastScrollPreview(
                                    index.headingOf(row.messageId)?.numberLabel ?: "↳",
                                    distillOutlineTitle(row.snippet).title,
                                    row.timeLabel
                                )
                            } ?: remoteMatches.getOrNull(position - rows.size)?.let { match ->
                                FastScrollPreview(
                                    "#${position + 1}",
                                    SearchExcerpt.find(match.snippet, trimmedQuery)?.text ?: match.snippet,
                                    PocketModels.shortTime(match.createdAt),
                                )
                            }
                        },
                        listState = scroll,
                        hasHeaderRow = showLoadOlder || statusLabel != null,
                        paper = !skinTokens.capabilities.floatingChrome,
                        night = night,
                        palette = palette,
                        ink = ink,
                        secondary = secondary,
                        accent = accent,
                        onScrubbingChange = { isScrubbing = it },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun OutlineRow(
    row: OutlineAnchor,
    heading: TurnHierarchyNode?,
    current: Boolean,
    pending: Boolean,
    highlightQuery: String,
    skinTokens: UiSkinTokens,
    family: FontFamily,
    ink: Color,
    secondary: Color,
    accent: Color,
    onClick: () -> Unit
) {
    val parts = remember(row.snippet) { distillOutlineTitle(row.snippet) }
    val titleMatch = remember(parts.title, row.snippet, highlightQuery) {
        SearchExcerpt.find(parts.title, highlightQuery) ?: SearchExcerpt.find(row.snippet, highlightQuery)
    }
    val replyMatch = remember(row.reply, highlightQuery) { SearchExcerpt.find(row.reply, highlightQuery) }
    val replyExcerpt = remember(row.reply) { distillOutlineReply(row.reply) }
    val metaLine = remember(row.timeLabel, replyExcerpt) {
        listOfNotNull(
            row.timeLabel.takeIf { it.isNotBlank() },
            replyExcerpt.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
    }

    val rowShape = skinTokens.shapes.card
    val rowBg = if (!current) Color.Transparent else skinTokens.colors.softTint(accent, strong = false)
    val dividerColor = skinTokens.colors.divider.copy(alpha = 0.55f)
    val badgeBg = skinTokens.colors.badgeBacking
    val errorColor = skinTokens.colors.danger

    if (heading?.childNumber != null) {
        val isInterruption = heading.kind == TurnNodeKind.INTERRUPTION
        val kindLabel = stringResource(if (isInterruption) R.string.chat_outline_kind_interruption else R.string.chat_outline_kind_commentary)
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp)
                .clip(rowShape).background(rowBg)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(heading.numberLabel, color = if (current || pending) accent else secondary,
                fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
            Text(
                kindLabel,
                color = if (isInterruption) accent.copy(alpha = 0.88f) else secondary,
                fontSize = 11.sp,
                fontWeight = if (isInterruption) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1
            )
            if (row.snippet.isNotBlank()) {
                Text(parts.title, color = ink, fontSize = 12.sp, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (row.timeLabel.isNotBlank()) {
                Text(
                    row.timeLabel,
                    color = secondary.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(rowBg)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(start = 6.dp, end = 8.dp, top = 8.5.dp, bottom = 8.5.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Left accent focus rail for the active reading turn
            Box(
                modifier = Modifier
                    .padding(top = 2.dp, end = 7.dp)
                    .width(3.dp)
                    .height(if (current) 34.dp else 18.dp)
                    .clip(CircleShape)
                    .background(if (current) accent else Color.Transparent)
            )

            Column(modifier = Modifier.weight(1f)) {
                // Eyebrow: crisp turn index + optional distilled machine-code micro-badge + current pill + subtle meta markers
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = heading?.numberLabel ?: "↳",
                        color = if (current) accent else secondary.copy(alpha = 0.85f),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    if (!parts.badge.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(skinTokens.shapes.badge)
                                .background(badgeBg)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = parts.badge,
                                color = secondary.copy(alpha = 0.85f),
                                fontSize = 9.5.sp,
                                lineHeight = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (current || pending) {
                        Box(
                            modifier = Modifier
                                .clip(skinTokens.shapes.badge)
                                .background(skinTokens.colors.softTint(accent, strong = true))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = stringResource(if (pending) R.string.chat_outline_locating else R.string.chat_outline_current),
                                color = accent,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (row.hasAttachment) {
                        val hasAttachmentDesc = stringResource(R.string.chat_outline_has_attachment)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(skinTokens.shapes.control)
                                .background(badgeBg)
                                .semantics { contentDescription = hasAttachmentDesc }
                        ) {
                            OutlineAttachmentClipIcon(tint = secondary)
                        }
                    }
                    if (row.isError) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(errorColor)
                        )
                    }
                }

                // Primary focus: distilled user question headline (highlighted when searching)
                Text(
                    text = titleMatch?.highlighted(accent) ?: AnnotatedString(parts.title),
                    color = ink,
                    fontFamily = family,
                    fontSize = 14.sp,
                    lineHeight = 19.5.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                // De-emphasized secondary meta row: time · concise reply landing point (centered around keyword when searching)
                if (replyMatch != null || metaLine.isNotEmpty()) {
                    Text(
                        text = replyMatch?.highlighted(accent) ?: AnnotatedString(metaLine),
                        modifier = Modifier.padding(top = 3.dp),
                        color = secondary.copy(alpha = 0.78f),
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        maxLines = if (replyMatch != null) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (!current) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp, end = 6.dp),
                thickness = 0.5.dp,
                color = dividerColor
            )
        }
    }
}

@Composable
private fun OutlineAlignTopIcon(tint: Color) {
    Canvas(Modifier.size(16.dp)) {
        val sw = 1.65.dp.toPx()
        val cx = size.width * 0.50f
        drawLine(
            color = tint,
            start = Offset(size.width * 0.20f, size.height * 0.18f),
            end = Offset(size.width * 0.80f, size.height * 0.18f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(cx, size.height * 0.84f),
            end = Offset(cx, size.height * 0.36f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        val chevron = Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.56f)
            lineTo(cx, size.height * 0.33f)
            lineTo(size.width * 0.76f, size.height * 0.56f)
        }
        drawPath(
            path = chevron,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun OutlineAlignBottomIcon(tint: Color) {
    Canvas(Modifier.size(16.dp)) {
        val sw = 1.65.dp.toPx()
        val cx = size.width * 0.50f
        drawLine(
            color = tint,
            start = Offset(cx, size.height * 0.16f),
            end = Offset(cx, size.height * 0.64f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        val chevron = Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.44f)
            lineTo(cx, size.height * 0.67f)
            lineTo(size.width * 0.76f, size.height * 0.44f)
        }
        drawPath(
            path = chevron,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.20f, size.height * 0.82f),
            end = Offset(size.width * 0.80f, size.height * 0.82f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun OutlineAttachmentClipIcon(tint: Color) {
    Canvas(Modifier.size(12.dp)) {
        val sw = 1.35.dp.toPx()
        val w = size.width
        val h = size.height
        val clipPath = Path().apply {
            moveTo(w * 0.74f, h * 0.34f)
            lineTo(w * 0.38f, h * 0.70f)
            cubicTo(w * 0.25f, h * 0.83f, w * 0.08f, h * 0.66f, w * 0.21f, h * 0.53f)
            lineTo(w * 0.61f, h * 0.13f)
            cubicTo(w * 0.78f, h * -0.02f, w * 1.00f, h * 0.20f, w * 0.85f, h * 0.37f)
            lineTo(w * 0.43f, h * 0.79f)
            cubicTo(w * 0.25f, h * 0.96f, w * 0.02f, h * 0.72f, w * 0.20f, h * 0.54f)
        }
        drawPath(
            path = clipPath,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private data class OutlineJump(val id: String, val ready: Boolean = false)

@Composable
private fun OutlineRemoteMatchRow(
    match: ChatRemoteSearchMatch,
    query: String,
    pending: Boolean,
    skinTokens: UiSkinTokens,
    ink: Color,
    secondary: Color,
    accent: Color,
    onClick: () -> Unit
) {
    val rowShape = skinTokens.shapes.card
    val rowBg = if (pending) skinTokens.colors.softTint(accent, strong = false) else Color.Transparent
    val roleLabel = stringResource(
        if (match.role.equals("user", ignoreCase = true)) R.string.chat_outline_search_user else R.string.chat_outline_search_assistant
    )
    val timeText = remember(match.createdAt) {
        val raw = match.createdAt.trim()
        val tIdx = raw.indexOf('T')
        when {
            tIdx >= 10 && raw.length >= tIdx + 6 -> "${raw.substring(5, 10)} ${raw.substring(tIdx + 1, tIdx + 6)}"
            raw.length >= 16 -> raw.substring(0, 16)
            else -> raw
        }
    }
    val highlighted = remember(match.snippet, query, accent) {
        SearchExcerpt.find(match.snippet, query)?.highlighted(accent) ?: AnnotatedString(match.snippet)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowBg)
            .clickable(enabled = !pending, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = roleLabel,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (timeText.isNotEmpty()) {
                Text(
                    text = timeText,
                    color = secondary.copy(alpha = 0.78f),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
            if (pending) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.chat_outline_search_locating),
                    color = accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        Text(
            text = highlighted,
            color = ink,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}
