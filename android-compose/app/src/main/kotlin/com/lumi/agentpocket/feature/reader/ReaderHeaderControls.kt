package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenu
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ReaderHeaderRow(
    fileName: String,
    parentDirSubtitle: String,
    request: ReaderSheetRequest,
    loadState: ReaderLoadState,
    tokens: ReaderSheetVisualTokens,
    copyEnabled: Boolean,
    justCopied: Boolean,
    onCopy: () -> Unit,
    onDismiss: (() -> Unit)?,
    headings: List<MarkdownHeadingItem> = emptyList(),
    activeHeadingTitle: String? = null,
    onJumpToHeading: ((MarkdownHeadingItem) -> Unit)? = null,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val badgeShape: Shape = skinTokens.shapes.badge
    val btnShape: Shape = skinTokens.shapes.control
    val visualBtnSize = 28.dp
    val copyDesc = stringResource(
        if (justCopied) R.string.chat_reader_copied_content_desc else R.string.chat_reader_copy_content_desc
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = fileName,
                fontSize = 14.5.sp,
                lineHeight = 18.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (parentDirSubtitle.isNotEmpty()) {
                Text(
                    text = parentDirSubtitle,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (loadState is ReaderLoadState.DiffLoaded) {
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
            }
        } else if (request is ReaderSheetRequest.ToolChildDiff && (request.added != null || request.removed != null)) {
            ReaderDiffStatsBadge(
                added = request.added ?: 0,
                removed = request.removed ?: 0,
                shape = badgeShape,
                tokens = tokens
            )
        }

        if (headings.size >= 2 && onJumpToHeading != null) {
            ReaderOutlineJumpButton(
                headings = headings,
                activeHeadingTitle = activeHeadingTitle,
                shape = badgeShape,
                tokens = tokens,
                onJumpToHeading = onJumpToHeading
            )
        }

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
                .size(34.dp)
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
                        modifier = Modifier.size(14.5.dp)
                    )
                } else {
                    ReaderCopyVectorIcon(
                        tint = copyTint,
                        modifier = Modifier.size(14.5.dp)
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
                    tint = skinTokens.colors.accent,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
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
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReaderCompactActionChip(
    label: String,
    active: Boolean,
    tokens: ReaderSheetVisualTokens,
    onClick: () -> Unit,
    enabled: Boolean = true,
    contentDesc: String? = null,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val shape: Shape = skinTokens.shapes.badge
    val chipMod = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = shape,
            active = active,
            tint = skinTokens.colors.accent,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 26.dp)
            .clip(shape)
            .then(chipMod)
            .then(if (contentDesc != null) Modifier.semantics { contentDescription = contentDesc } else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = when {
                active -> tokens.segmentActiveInk
                enabled -> tokens.inkSecondary
                else -> tokens.inkSecondary.copy(alpha = 0.55f)
            },
            maxLines = 1,
            softWrap = false
        )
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
internal fun ReaderMetaChip(
    label: String,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
    monospace: Boolean = false
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val chipMod = with(surfaceProvider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = shape)
    }
    Box(
        modifier = chipMod.padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else skinTokens.typography.metaFont,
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
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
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
private fun ReaderOutlineJumpButton(
    headings: List<MarkdownHeadingItem>,
    activeHeadingTitle: String?,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
    onJumpToHeading: (MarkdownHeadingItem) -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var expanded by remember(headings) { mutableStateOf(false) }
    val outlineLabel = stringResource(R.string.chat_reader_outline_button)
    val outlineDesc = stringResource(R.string.chat_reader_outline_desc)
    val btnMod = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = shape,
            active = expanded,
            tint = skinTokens.colors.accent,
        )
    }
    Box {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 26.dp)
                .clip(shape)
                .then(btnMod)
                .semantics { contentDescription = outlineDesc }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 8.dp, vertical = 2.dp)
        ) {
            Text(
                text = "$outlineLabel ▾",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (expanded) tokens.segmentActiveInk else tokens.inkSecondary,
                maxLines = 1,
                softWrap = false
            )
        }
        PocketDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            minWidth = 180.dp,
            maxWidth = 280.dp,
        ) {
            headings.forEach { heading ->
                val isActive = activeHeadingTitle != null && heading.title == activeHeadingTitle
                val indentDp = when (heading.level) {
                    1 -> 0.dp
                    2 -> 10.dp
                    else -> 20.dp
                }
                PocketDropdownMenuItem(
                    text = heading.title,
                    selected = isActive,
                    startIndent = indentDp,
                    fontSizeSp = if (heading.level == 1) 13f else 12f,
                    fontWeight = when {
                        isActive -> FontWeight.Bold
                        heading.level == 1 -> FontWeight.SemiBold
                        else -> FontWeight.Normal
                    },
                    onClick = {
                        expanded = false
                        onJumpToHeading(heading)
                    },
                )
            }
        }
    }
}

internal fun formatCompactBytes(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024f * 1024f))
    bytes >= 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024f)
    else -> "${bytes} B"
}

@Composable
internal fun ReaderViewModeSegmentedBar(
    selectedMode: DocumentViewMode,
    tokens: ReaderSheetVisualTokens,
    onSelect: (DocumentViewMode) -> Unit,
    showDiffTab: Boolean = false,
    compact: Boolean = false,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val trackShape: Shape = skinTokens.shapes.input
    val pillShape: Shape = skinTokens.shapes.badge
    val options = buildList {
        add(DocumentViewMode.RENDERED to stringResource(R.string.chat_reader_mode_rendered))
        add(DocumentViewMode.RAW to stringResource(R.string.chat_reader_mode_raw))
        if (showDiffTab) {
            add(DocumentViewMode.DIFF to stringResource(R.string.chat_reader_mode_diff))
        }
    }
    val trackMod = with(surfaceProvider) {
        (if (compact) Modifier else Modifier.fillMaxWidth())
            .codeBlockSurface(tokens = skinTokens, shape = trackShape)
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = trackMod
            .padding(2.dp)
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
                        tint = skinTokens.colors.accent,
                    )
                }
            } else {
                Modifier.clip(pillShape)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = (if (compact) Modifier else Modifier.weight(1f))
                    .heightIn(min = if (compact) 26.dp else 32.dp)
                    .then(segMod)
                    .semantics { selected = isSelected }
                    .clickable(role = Role.RadioButton) { onSelect(mode) }
                    .padding(
                        horizontal = if (compact) 10.dp else 8.dp,
                        vertical = if (compact) 3.dp else 5.dp
                    )
            ) {
                Text(
                    text = label,
                    fontSize = if (compact) 11.sp else 12.sp,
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
