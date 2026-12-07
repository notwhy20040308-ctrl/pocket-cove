package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReaderHeaderRow(
    fileName: String,
    parentDirSubtitle: String,
    request: ReaderSheetRequest,
    loadState: ReaderLoadState,
    tokens: ReaderSheetVisualTokens,
    copyEnabled: Boolean,
    justCopied: Boolean,
    showWrapToggle: Boolean,
    wrapLines: Boolean,
    onToggleWrap: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: (() -> Unit)?,
    onDockToRightSplit: (() -> Unit)? = null,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val badgeShape: Shape = skinTokens.badgeShape
    val btnShape: Shape = skinTokens.controlShape
    val visualBtnSize = 32.dp
    val copyDesc = stringResource(
        if (justCopied) R.string.chat_reader_copied_content_desc else R.string.chat_reader_copy_content_desc
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = fileName,
                    fontSize = 15.5.sp,
                    fontFamily = skinTokens.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (parentDirSubtitle.isNotEmpty()) {
                    Text(
                        text = parentDirSubtitle,
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            // 42dp touch target around crisp 32dp visual copy orb
            val copySurfaceMod = with(surfaceProvider) {
                Modifier.controlPillSurface(
                    tokens = skinTokens,
                    shape = btnShape,
                    active = justCopied,
                    tint = tokens.addedAccent,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .semantics { contentDescription = copyDesc }
                    .clickable(enabled = copyEnabled, role = Role.Button, onClick = onCopy)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(visualBtnSize)
                        .then(copySurfaceMod)
                ) {
                    val copyTint = when {
                        justCopied -> tokens.addedAccent
                        copyEnabled -> tokens.inkPrimary
                        else -> tokens.inkSecondary.copy(alpha = 0.42f)
                    }
                    if (justCopied) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = copyTint,
                            modifier = Modifier.size(15.5.dp)
                        )
                    } else {
                        ReaderCopyVectorIcon(
                            tint = copyTint,
                            modifier = Modifier.size(15.5.dp)
                        )
                    }
                }
            }

            if (onDismiss != null) {
                val closeDesc = stringResource(R.string.common_close_panel)
                val closeSurfaceMod = with(surfaceProvider) {
                    Modifier.controlPillSurface(
                        tokens = skinTokens,
                        shape = btnShape,
                        active = false,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .semantics { contentDescription = closeDesc }
                        .clickable(role = Role.Button, onClick = onDismiss)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(visualBtnSize)
                            .then(closeSurfaceMod)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = tokens.inkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Secondary meta row: badges + wrap/scroll toggle (keeps filename spacious on 360dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            when {
                loadState is ReaderLoadState.DiffLoaded -> {
                    val scope = normalizeDiffScope(loadState.payload.diffScope)
                    if (scope == "snapshot") {
                        ReaderMetaChip(
                            label = stringResource(R.string.chat_reader_badge_write_snapshot),
                            shape = badgeShape,
                            tokens = tokens
                        )
                    } else {
                        ReaderDiffStatsBadge(
                            added = loadState.payload.added,
                            removed = loadState.payload.removed,
                            shape = badgeShape,
                            tokens = tokens
                        )
                        if (scope == "snippet") {
                            ReaderMetaChip(
                                label = stringResource(R.string.chat_reader_badge_snippet_diff),
                                shape = badgeShape,
                                tokens = tokens
                            )
                        }
                    }
                }
                request is ReaderSheetRequest.ToolChildDiff && (request.added != null || request.removed != null) -> {
                    ReaderDiffStatsBadge(
                        added = request.added ?: 0,
                        removed = request.removed ?: 0,
                        shape = badgeShape,
                        tokens = tokens
                    )
                }
                request is ReaderSheetRequest.MessageMarkdownDoc || loadState is ReaderLoadState.MarkdownLoaded -> {
                    ReaderMetaChip(
                        label = stringResource(R.string.chat_reader_badge_md),
                        shape = badgeShape,
                        tokens = tokens,
                        monospace = true
                    )
                    val isCurrentFile = loadState !is ReaderLoadState.MarkdownLoaded ||
                        normalizeMarkdownSourceKind(loadState.payload.sourceKind) == "current_file"
                    if (isCurrentFile) {
                        ReaderMetaChip(
                            label = stringResource(R.string.chat_reader_badge_current_file),
                            shape = badgeShape,
                            tokens = tokens
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            if (onDockToRightSplit != null) {
                val splitDockMod = with(surfaceProvider) {
                    Modifier.controlPillSurface(
                        tokens = skinTokens,
                        shape = badgeShape,
                        active = true,
                        tint = skinTokens.accent,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(badgeShape)
                        .then(splitDockMod)
                        .semantics { contentDescription = "右侧分屏" }
                        .clickable(role = Role.Button, onClick = onDockToRightSplit)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "右侧分屏",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.segmentActiveInk,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (showWrapToggle) {
                val toggleLabel = stringResource(
                    if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines
                )
                val toggleMod = with(surfaceProvider) {
                    Modifier.controlPillSurface(
                        tokens = skinTokens,
                        shape = badgeShape,
                        active = wrapLines,
                        tint = skinTokens.accent,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .then(toggleMod)
                        .clickable(role = Role.Button, onClick = onToggleWrap)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = toggleLabel,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (wrapLines) tokens.segmentActiveInk else tokens.inkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderCopyVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sw = 1.4.dp.toPx()
        val r = 2.dp.toPx()
        val frontLeft = size.width * 0.30f
        val frontTop = size.height * 0.28f
        val frontW = size.width * 0.56f
        val frontH = size.height * 0.60f
        drawRoundRect(
            color = tint,
            topLeft = Offset(frontLeft, frontTop),
            size = Size(frontW, frontH),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val backPath = Path().apply {
            val bl = size.width * 0.14f
            val bt = size.height * 0.12f
            val br = size.width * 0.66f
            val bb = size.height * 0.68f
            moveTo(frontLeft - sw * 0.6f, bb)
            lineTo(bl + r, bb)
            quadraticTo(bl, bb, bl, bb - r)
            lineTo(bl, bt + r)
            quadraticTo(bl, bt, bl + r, bt)
            lineTo(br - r, bt)
            quadraticTo(br, bt, br, bt + r)
            lineTo(br, frontTop - sw * 0.6f)
        }
        drawPath(
            path = backPath,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun ReaderMetaChip(
    label: String,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
    monospace: Boolean = false
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val chipMod = with(surfaceProvider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = shape)
    }
    Box(
        modifier = chipMod.padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else skinTokens.metaFont,
            fontWeight = FontWeight.SemiBold,
            color = tokens.inkSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun ReaderDiffStatsBadge(
    added: Int,
    removed: Int,
    shape: Shape,
    tokens: ReaderSheetVisualTokens
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val badgeMod = with(surfaceProvider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = shape)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = badgeMod.padding(horizontal = 6.5.dp, vertical = 2.dp)
    ) {
        Text(
            text = "+$added",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.addedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = "-$removed",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.removedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun ReaderViewModeSegmentedBar(
    selectedMode: DocumentViewMode,
    tokens: ReaderSheetVisualTokens,
    onSelect: (DocumentViewMode) -> Unit
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val trackShape: Shape = skinTokens.inputShape
    val pillShape: Shape = skinTokens.badgeShape
    val options = listOf(
        DocumentViewMode.RENDERED to stringResource(R.string.chat_reader_mode_rendered),
        DocumentViewMode.RAW to stringResource(R.string.chat_reader_mode_raw)
    )
    val trackMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .codeBlockSurface(tokens = skinTokens, shape = trackShape)
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = trackMod
            .padding(3.dp)
            .selectableGroup()
    ) {
        options.forEach { (mode, label) ->
            val isSelected = selectedMode == mode
            val segMod = if (isSelected) {
                with(surfaceProvider) {
                    Modifier.controlPillSurface(
                        tokens = skinTokens,
                        shape = pillShape,
                        active = true,
                        tint = skinTokens.accent,
                    )
                }
            } else {
                Modifier.clip(pillShape)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 32.dp)
                    .then(segMod)
                    .semantics { selected = isSelected }
                    .clickable(role = Role.RadioButton) { onSelect(mode) }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) tokens.segmentActiveInk else tokens.inkSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
