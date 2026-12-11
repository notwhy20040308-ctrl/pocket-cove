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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ReaderDiffBody(
    prepared: PreparedDiffDocument,
    contentKey: String,
    truncated: Boolean,
    wrapLines: Boolean,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    if (prepared.lines.isEmpty()) {
        ReaderEmptyNote(
            message = stringResource(R.string.chat_reader_empty_diff),
            tokens = tokens,
            modifier = modifier
        )
        return
    }

    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val digits = remember(prepared.maxLineNumber) {
        maxOf(2, prepared.maxLineNumber.toString().length)
    }
    val numColWidthDp: Dp = remember(digits, fontScale) {
        ((digits * 7.5f + 9f) * fontScale).dp
    }
    val signColWidthDp: Dp = if (prepared.isSnapshot) 0.dp else (13f * fontScale).dp
    val gutterTotalWidthDp: Dp = if (prepared.isSnapshot) {
        numColWidthDp
    } else {
        numColWidthDp * 2 + signColWidthDp
    }
    val boundedCodeWidthDp: Dp = remember(prepared.boundedScrollWidthDp, fontScale) {
        (prepared.boundedScrollWidthDp * fontScale)
            .coerceIn(READER_MIN_SCROLL_VIEWPORT_DP, READER_MAX_SCROLL_VIEWPORT_DP)
            .dp
    }
    val skinTokens = LocalUiSkinTokens.current
    val viewportShape: Shape = skinTokens.shapes.card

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
                .border(if (skinTokens.capabilities.floatingChrome) 0.85.dp else 1.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val availableCodeWidthDp = (maxWidth - gutterTotalWidthDp).coerceAtLeast(120.dp)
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

            val diffListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showDiffRail by remember(diffListState, prepared.lines.size) {
                derivedStateOf { diffListState.showOverflowFastScroller(prepared.lines.size, minItems = 4) }
            }
            LazyColumn(
                state = diffListState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(panMod),
                contentPadding = PaddingValues(top = 4.dp, end = if (showDiffRail) 12.dp else 0.dp, bottom = 4.dp)
            ) {
                itemsIndexed(
                    items = prepared.lines,
                    key = { index, _ -> index }
                ) { _, line ->
                    DiffViewportLine(
                        line = line,
                        isSnapshot = prepared.isSnapshot,
                        numColWidth = numColWidthDp,
                        signColWidth = signColWidthDp,
                        effectiveCodeWidth = effectiveCodeWidthDp,
                        wrapLines = wrapLines,
                        hScrollOffsetProvider = { hScrollPx },
                        tokens = tokens,
                        floatingChrome = skinTokens.capabilities.floatingChrome
                    )
                }
            }
            if (showDiffRail && prepared.lines.isNotEmpty()) {
                ListFastScroller(
                    rowCount = prepared.lines.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        prepared.lines.getOrNull(idx)?.let { ln ->
                            val lineNum = ln.newLine ?: ln.oldLine ?: (idx + 1)
                            FastScrollPreview(
                                position = "L$lineNum",
                                title = ln.text.trim().ifBlank { "${idx + 1} / ${prepared.lines.size}" }
                            )
                        }
                    },
                    listState = diffListState,
                    hasHeaderRow = false,
                    paper = !skinTokens.capabilities.floatingChrome,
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

@Composable
private fun DiffViewportLine(
    line: PreparedDiffLine,
    isSnapshot: Boolean,
    numColWidth: Dp,
    signColWidth: Dp,
    effectiveCodeWidth: Dp,
    wrapLines: Boolean,
    hScrollOffsetProvider: () -> Float,
    tokens: ReaderSheetVisualTokens,
    floatingChrome: Boolean
) {
    if (line.kind == DiffLineKind.HUNK_HEADER) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .background(tokens.hunkBg)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            SelectionContainer {
                Text(
                    text = line.text,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = tokens.hunkInk,
                    softWrap = true,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }

    if (line.kind == DiffLineKind.META) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 1.5.dp)
        ) {
            SelectionContainer {
                Text(
                    text = line.text,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.inkSecondary.copy(alpha = 0.86f),
                    softWrap = true,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }

    val rowBg = when (line.kind) {
        DiffLineKind.ADDED -> tokens.addedBg
        DiffLineKind.REMOVED -> tokens.removedBg
        else -> Color.Transparent
    }
    val signGlyph = when {
        line.isContinuation -> " "
        line.kind == DiffLineKind.ADDED -> "+"
        line.kind == DiffLineKind.REMOVED -> "-"
        else -> " "
    }
    val signColor = when {
        line.isContinuation -> Color.Transparent
        line.kind == DiffLineKind.ADDED -> tokens.addedAccent
        line.kind == DiffLineKind.REMOVED -> tokens.removedAccent
        else -> Color.Transparent
    }
    val dividerColor = tokens.hairlineBorder.copy(alpha = if (floatingChrome) 0.50f else 0.70f)
    // Only paint gutterBg on neutral rows to avoid double-alpha darkening on added/removed lines
    val gutterBgMod = if (rowBg == Color.Transparent) Modifier.background(tokens.gutterBg) else Modifier

    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = gutterBgMod
                .drawBehind {
                    val strokePx = 0.6.dp.toPx()
                    drawLine(
                        color = dividerColor,
                        start = Offset(size.width - strokePx * 0.5f, 0f),
                        end = Offset(size.width - strokePx * 0.5f, size.height),
                        strokeWidth = strokePx
                    )
                }
                .padding(vertical = 1.5.dp)
        ) {
            if (!isSnapshot) {
                Text(
                    text = line.oldLine?.toString().orEmpty(),
                    fontSize = 10.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.gutterInk,
                    textAlign = TextAlign.End,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .width(numColWidth)
                        .padding(end = 4.dp)
                )
            }
            Text(
                text = line.newLine?.toString().orEmpty(),
                fontSize = 10.5.sp,
                lineHeight = 18.sp,
                fontFamily = FontFamily.Monospace,
                color = tokens.gutterInk,
                textAlign = TextAlign.End,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .width(numColWidth)
                    .padding(end = 5.dp)
            )
            if (!isSnapshot) {
                Text(
                    text = signGlyph,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = signColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(signColWidth)
                )
            }
        }

        if (wrapLines) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 1.5.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = line.text.ifEmpty { " " },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkPrimary,
                        softWrap = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 10.dp)
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clipToBounds()
                    .padding(vertical = 1.5.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = line.text.ifEmpty { " " },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkPrimary,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier
                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                            .width(effectiveCodeWidth)
                            .graphicsLayer { translationX = -hScrollOffsetProvider() }
                            .padding(start = 6.dp, end = 12.dp)
                    )
                }
            }
        }
    }
}
