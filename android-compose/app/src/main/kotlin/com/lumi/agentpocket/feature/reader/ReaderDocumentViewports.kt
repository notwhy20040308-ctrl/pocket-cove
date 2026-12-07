package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReaderMarkdownRenderedBody(
    chunks: List<String>,
    stableKey: String,
    truncated: Boolean,
    night: Boolean,
    tokens: ReaderSheetVisualTokens,
    onOpenExternalLink: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val skinTokens = LocalPocketSkinTokens.current
    val viewportShape: Shape = skinTokens.cardShape
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(viewportShape)
                .background(tokens.viewportBg)
                .border(if (skinTokens.floatingChrome) 0.85.dp else 1.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val mdListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showMdRail by remember(mdListState, chunks.size) {
                derivedStateOf { mdListState.showOverflowFastScroller(chunks.size, minItems = 2) }
            }
            LazyColumn(
                state = mdListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, top = 12.dp, end = if (showMdRail) 24.dp else 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    items = chunks,
                    key = { index, _ -> "$stableKey#$index" }
                ) { index, chunk ->
                    CompositionLocalProvider(LocalContentColor provides tokens.inkPrimary) {
                        SelectionContainer {
                            ChatMarkdown(
                                content = chunk,
                                modifier = Modifier.fillMaxWidth(),
                                nightMode = night,
                                accent = tokens.accent,
                                onAccentSurface = false,
                                stableKey = "$stableKey#$index",
                                isStreaming = false,
                                onOpenExternalLink = onOpenExternalLink
                            )
                        }
                    }
                }
            }
            if (showMdRail && chunks.isNotEmpty()) {
                ListFastScroller(
                    rowCount = chunks.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        chunks.getOrNull(idx)?.let { ch ->
                            val firstLine = ch.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                            FastScrollPreview(
                                position = "${idx + 1} / ${chunks.size}",
                                title = firstLine.ifBlank { "#${idx + 1}" }
                            )
                        }
                    },
                    listState = mdListState,
                    hasHeaderRow = false,
                    paper = !skinTokens.floatingChrome,
                    night = night,
                    palette = palette,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (truncated) {
            ReaderTruncatedFootnote(tokens = tokens)
        }
    }
}

@Composable
internal fun ReaderRawSourceBody(
    prepared: PreparedSourceDocument,
    contentKey: String,
    truncated: Boolean,
    wrapLines: Boolean,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val digits = remember(prepared.maxLineNumber) {
        maxOf(2, prepared.maxLineNumber.toString().length)
    }
    val numColWidthDp: Dp = remember(digits, fontScale) {
        ((digits * 7.5f + 12f) * fontScale).dp
    }
    val boundedCodeWidthDp: Dp = remember(prepared.boundedScrollWidthDp, fontScale) {
        (prepared.boundedScrollWidthDp * fontScale)
            .coerceIn(READER_MIN_SCROLL_VIEWPORT_DP, READER_MAX_SCROLL_VIEWPORT_DP)
            .dp
    }
    val skinTokens = LocalPocketSkinTokens.current
    val viewportShape: Shape = skinTokens.cardShape
    val dividerColor = tokens.hairlineBorder.copy(alpha = if (skinTokens.floatingChrome) 0.50f else 0.70f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(viewportShape)
                .background(tokens.viewportBg)
                .border(if (skinTokens.floatingChrome) 0.85.dp else 1.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val availableCodeWidthDp = (maxWidth - numColWidthDp).coerceAtLeast(120.dp)
            val effectiveCodeWidthDp = maxOf(availableCodeWidthDp, boundedCodeWidthDp)
            val maxHScrollPx = with(density) { (effectiveCodeWidthDp - availableCodeWidthDp).toPx().coerceAtLeast(0f) }
            var hScrollPx by remember(contentKey, wrapLines) { mutableFloatStateOf(0f) }
            LaunchedEffect(maxHScrollPx) {
                if (hScrollPx > maxHScrollPx) hScrollPx = maxHScrollPx
            }
            val hScrollableState = rememberScrollableState { delta ->
                if (maxHScrollPx <= 0f) {
                    0f
                } else {
                    val next = (hScrollPx - delta).coerceIn(0f, maxHScrollPx)
                    val consumed = hScrollPx - next
                    hScrollPx = next
                    consumed
                }
            }
            val panMod = if (!wrapLines && maxHScrollPx > 0f) {
                Modifier
                    .scrollable(state = hScrollableState, orientation = Orientation.Horizontal)
                    .systemGestureExclusion { coords ->
                        val w = coords.size.width.toFloat()
                        val h = coords.size.height.toFloat()
                        Rect(0f, h * 0.12f, w, h * 0.88f)
                    }
            } else {
                Modifier
            }

            val rawListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showRawRail by remember(rawListState, prepared.lines.size) {
                derivedStateOf { rawListState.showOverflowFastScroller(prepared.lines.size, minItems = 4) }
            }
            LazyColumn(
                state = rawListState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(panMod),
                contentPadding = PaddingValues(top = 6.dp, end = if (showRawRail) 12.dp else 0.dp, bottom = 6.dp)
            ) {
                itemsIndexed(
                    items = prepared.lines,
                    key = { index, _ -> index }
                ) { _, line ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = line.lineNumber?.toString().orEmpty(),
                            fontSize = 10.5.sp,
                            lineHeight = 18.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = tokens.gutterInk,
                            textAlign = TextAlign.End,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .width(numColWidthDp)
                                .background(tokens.gutterBg)
                                .drawBehind {
                                    val strokePx = 0.6.dp.toPx()
                                    drawLine(
                                        color = dividerColor,
                                        start = Offset(size.width - strokePx * 0.5f, 0f),
                                        end = Offset(size.width - strokePx * 0.5f, size.height),
                                        strokeWidth = strokePx
                                    )
                                }
                                .padding(end = 6.dp, top = 1.dp, bottom = 1.dp)
                        )
                        if (wrapLines) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 1.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = line.text.ifEmpty { " " },
                                        fontSize = 12.sp,
                                        lineHeight = 18.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = tokens.inkPrimary,
                                        softWrap = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 8.dp, end = 10.dp)
                                    )
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clipToBounds()
                                    .padding(vertical = 1.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = line.text.ifEmpty { " " },
                                        fontSize = 12.sp,
                                        lineHeight = 18.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = tokens.inkPrimary,
                                        softWrap = false,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                            .width(effectiveCodeWidthDp)
                                            .graphicsLayer { translationX = -hScrollPx }
                                            .padding(start = 8.dp, end = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (showRawRail && prepared.lines.isNotEmpty()) {
                ListFastScroller(
                    rowCount = prepared.lines.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        prepared.lines.getOrNull(idx)?.let { ln ->
                            val lineNum = ln.lineNumber ?: (idx + 1)
                            FastScrollPreview(
                                position = "L$lineNum",
                                title = ln.text.trim().ifBlank { "${idx + 1} / ${prepared.lines.size}" }
                            )
                        }
                    },
                    listState = rawListState,
                    hasHeaderRow = false,
                    paper = !skinTokens.floatingChrome,
                    night = tokens.night,
                    palette = palette,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (truncated) {
            ReaderTruncatedFootnote(tokens = tokens)
        }
    }
}
