package com.lumi.agentpocket

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.SessionCapabilities.OutlineAnchor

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
    paper: Boolean,
    ink: Color,
    secondary: Color,
    accent: Color,
    onDismiss: () -> Unit,
    onLoadOlder: () -> Unit,
    onJump: (String) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit
) {
    val night = state.nightMode
    val palette = state.themePalette
    val turns = state.mapData.turns
    val expandedTurnProcessKeys = rememberTurnProcessUiState(continuity).expandedTurnProcessKeys
    val tailActive = state.chatStatus == "running" || state.chatStatus == "streaming"
    val index = remember(turns, state.remoteOutline, tailActive) {
        HierarchicalOutline(turns, state.remoteOutline, tailActive = tailActive)
    }
    var query by continuity.outlineQuery
    val rows = remember(index, query, expandedTurnProcessKeys) { index.filter(query, expandedTurnProcessKeys) }
    val mainCount = remember(index, rows) { rows.count { index.headingOf(it.messageId)?.kind == TurnNodeKind.QUESTION } }
    val current = remember(index, readingId, expandedTurnProcessKeys) { index.currentId(readingId, expandedTurnProcessKeys) }
    val heading = if (paper) FontFamily.Serif else FontFamily.SansSerif
    val actionShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val searchShape = if (paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(14.dp)

    var pending by remember { mutableStateOf<String?>(null) }
    var readyTarget by remember { mutableStateOf<String?>(null) }
    val jump by rememberUpdatedState(onJump)
    DisposableEffect(Unit) { onDispose { pending = null } }

    fun go(id: String) {
        pending = null
        jump(id)
        onDismiss()
    }

    fun selectTarget(id: String, loaded: Boolean) {
        if (loaded) {
            go(id)
        } else if (pending == null) {
            pending = id
            onJumpToUnloadedAnchor(id) { ok ->
                if (pending == id && continuity.showOutlineSheet.value) {
                    if (ok) readyTarget = id else pending = null
                }
            }
        }
    }

    // Wait for the fetched page to reach the chat projection before emitting its jump nonce.
    LaunchedEffect(readyTarget, turns) {
        val id = readyTarget
        if (id != null && turns.any { it.id == id }) go(id)
    }

    val searchWellColor = when {
        paper -> JournalPaper.inset(night)
        night -> Color.White.copy(alpha = 0.085f)
        else -> ink.copy(alpha = 0.06f)
    }
    val actionPillBg = when {
        paper -> JournalPaper.inset(night)
        else -> resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
    }
    val headerIconShape = if (paper) RoundedCornerShape(7.dp) else CircleShape

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.88f)
            .padding(start = 16.dp, end = 12.dp)
    ) {
        val jumpTopDesc = stringResource(R.string.chat_outline_jump_top)
        val jumpBottomDesc = stringResource(R.string.chat_outline_jump_bottom)
        val closeOutlineDesc = stringResource(R.string.chat_outline_close)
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
                text = stringResource(if (paper) R.string.chat_outline_title_paper else R.string.chat_outline_title),
                color = ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = heading
            )
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                    .background(actionPillBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_outline_turn_count, mainCount),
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

        // Borderless theme-frosted search inlay (Glass) / subtle stationery inset (Paper)
        val searchBoxMod = Modifier
            .fillMaxWidth()
            .padding(end = 4.dp)
            .heightIn(min = 40.dp)
            .clip(searchShape)
            .background(searchWellColor)
            .then(
                if (paper) Modifier.border(0.75.dp, JournalPaper.rule(night), searchShape)
                else Modifier
            )
            .semantics { contentDescription = searchOutlineDesc }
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

        val older = state.hasOlderMessages
        key(query) {
            val initial = if (query.isBlank()) current else null
            val scroll = rememberLazyListState(OutlineIndex.openingIndex(rows, initial, older))
            // A cold chat can receive its first anchor after the sheet has mounted.
            var positioned by remember { mutableStateOf(initial != null) }
            LaunchedEffect(initial) {
                if (!positioned && initial != null) {
                    scroll.scrollToItem(OutlineIndex.openingIndex(rows, initial, older))
                    positioned = true
                }
            }

            val showFastScroller = scroll.showFastScroller(rows.size)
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
                    if (older) {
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
                    if (rows.isEmpty()) {
                        item(key = "_empty") {
                            Text(
                                text = stringResource(if (query.isNotBlank()) R.string.chat_outline_no_match else R.string.chat_outline_empty),
                                modifier = Modifier.padding(vertical = 24.dp, horizontal = 4.dp),
                                color = secondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                    items(rows, key = { it.messageId }) { row ->
                        OutlineRow(
                            row = row,
                            heading = index.headingOf(row.messageId),
                            current = current == row.messageId,
                            pending = pending == row.messageId,
                            paper = paper,
                            night = night,
                            family = heading,
                            ink = ink,
                            secondary = secondary,
                            accent = accent,
                            onClick = { selectTarget(row.messageId, row.listIndex >= 0) }
                        )
                    }
                }

                if (scrubDimAlpha > 0.005f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(16.dp))
                            .background(
                                if (night) Color.Black.copy(alpha = scrubDimAlpha)
                                else Color(0xFF0F172A).copy(alpha = scrubDimAlpha)
                            )
                    )
                }

                if (showFastScroller) {
                    ListFastScroller(
                        rowCount = rows.size,
                        description = fastScrollerDesc,
                        previewAt = { position ->
                            rows.getOrNull(position)?.let { row ->
                                FastScrollPreview(
                                    index.headingOf(row.messageId)?.numberLabel ?: "↳",
                                    distillOutlineTitle(row.snippet).title,
                                    row.timeLabel
                                )
                            }
                        },
                        listState = scroll,
                        hasHeaderRow = older,
                        paper = paper,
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
    paper: Boolean,
    night: Boolean,
    family: FontFamily,
    ink: Color,
    secondary: Color,
    accent: Color,
    onClick: () -> Unit
) {
    val parts = remember(row.snippet) { distillOutlineTitle(row.snippet) }
    val replyExcerpt = remember(row.reply) { distillOutlineReply(row.reply) }
    val metaLine = remember(row.timeLabel, replyExcerpt) {
        listOfNotNull(
            row.timeLabel.takeIf { it.isNotBlank() },
            replyExcerpt.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
    }

    val rowShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    val rowBg = when {
        !current -> Color.Transparent
        paper -> JournalPaper.note(night)
        night -> accent.copy(alpha = 0.19f)
        else -> accent.copy(alpha = 0.11f)
    }
    val dividerColor = if (paper) JournalPaper.rule(night).copy(alpha = 0.55f) else secondary.copy(alpha = 0.14f)
    val badgeBg = if (paper) JournalPaper.inset(night) else ink.copy(alpha = if (night) 0.10f else 0.065f)
    val errorColor = if (paper) JournalPaper.margin(night) else DreamColors.Danger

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
                                .clip(if (paper) RoundedCornerShape(3.dp) else ContinuousCapsule)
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
                                .clip(if (paper) RoundedCornerShape(3.dp) else ContinuousCapsule)
                                .background(accent.copy(alpha = if (night) 0.24f else 0.15f))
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
                                .clip(if (paper) RoundedCornerShape(4.dp) else CircleShape)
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

                // Primary focus: distilled user question headline
                Text(
                    text = parts.title,
                    color = ink,
                    fontFamily = family,
                    fontSize = 14.sp,
                    lineHeight = 19.5.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                // De-emphasized secondary meta row: time · concise reply landing point
                if (metaLine.isNotEmpty()) {
                    Text(
                        text = metaLine,
                        modifier = Modifier.padding(top = 3.dp),
                        color = secondary.copy(alpha = 0.78f),
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        maxLines = 1,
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
