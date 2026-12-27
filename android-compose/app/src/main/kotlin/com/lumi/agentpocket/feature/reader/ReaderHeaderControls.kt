package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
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
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenu
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenuItem
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ReaderFloatingTopBar(
    fileName: String,
    parentDirSubtitle: String,
    onNavigateBack: (() -> Unit)? = null,
    activeHeadingTitle: String?,
    scrollProgress: Float,
    showHeadingSubtitle: Boolean,
    request: ReaderSheetRequest,
    loadState: ReaderLoadState,
    tokens: ReaderSheetVisualTokens,
    canStar: Boolean,
    isStarred: Boolean,
    onToggleStar: () -> Unit,
    headings: List<MarkdownHeadingItem>,
    onJumpToHeading: (MarkdownHeadingItem) -> Unit,
    viewMode: DocumentViewMode,
    showModeSwitcher: Boolean,
    showDiffTab: Boolean,
    onSelectViewMode: (DocumentViewMode) -> Unit,
    version: ReaderVersion?,
    versionAvailable: Boolean,
    historyOpen: Boolean,
    selectedEvent: String?,
    isVersionReviewed: Boolean,
    onToggleHistory: () -> Unit,
    onMarkReviewed: () -> Unit,
    onSelectLatestVersion: () -> Unit,
    copyEnabled: Boolean,
    justCopied: Boolean,
    onCopy: () -> Unit,
    showWrapToggle: Boolean,
    wrapLines: Boolean,
    onToggleWrapLines: () -> Unit,
    onApprovePlan: (() -> Unit)?,
    onDockToRightSplit: (() -> Unit)?,
    isHtmlRenderedActive: Boolean,
    htmlViewportMode: HtmlReportViewportMode,
    htmlTextZoom: Int,
    onToggleHtmlViewport: () -> Unit,
    onCycleHtmlTextZoom: () -> Unit,
    onEnterHtmlFullscreen: () -> Unit,
    deltaBadgeText: String?,
    statusSubtitleOverride: String? = null,
    onRefreshBoard: (() -> Unit)? = null,
    isRefreshingBoard: Boolean = false,
    canPinAsBoard: Boolean = false,
    isPinnedAsBoard: Boolean = false,
    boardPinBusy: Boolean = false,
    onTogglePinAsBoard: (() -> Unit)? = null,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val animatedProgress by animateFloatAsState(
        targetValue = scrollProgress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120),
        label = "readerReadingProgress",
    )

    val displaySubtitle = remember(statusSubtitleOverride, showHeadingSubtitle, activeHeadingTitle, parentDirSubtitle) {
        if (!statusSubtitleOverride.isNullOrBlank()) {
            statusSubtitleOverride
        } else if (showHeadingSubtitle && !activeHeadingTitle.isNullOrBlank()) {
            activeHeadingTitle
        } else {
            parentDirSubtitle.ifBlank { activeHeadingTitle.orEmpty() }
        }
    }

    PocketSurface(
        role = UiSurfaceRole.CHROME,
        shape = skinTokens.shapes.island,
        tint = skinTokens.colors.accent,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .padding(start = if (onNavigateBack != null) 8.dp else 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            ) {
                if (onNavigateBack != null) {
                    ReaderTopBarIconButton(
                        contentDescription = stringResource(R.string.common_back),
                        active = false,
                        activeTint = skinTokens.colors.accent,
                        onClick = onNavigateBack,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = null,
                            tint = tokens.inkPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = fileName,
                        fontSize = 14.5.sp,
                        lineHeight = 18.sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (displaySubtitle.isNotEmpty()) {
                        AnimatedContent(
                            targetState = displaySubtitle,
                            transitionSpec = {
                                fadeIn(tween(140)) togetherWith fadeOut(tween(110))
                            },
                            label = "readerHeaderSubtitle",
                        ) { subtitle ->
                            val isMono = subtitle == parentDirSubtitle && parentDirSubtitle.isNotEmpty()
                            Text(
                                text = subtitle,
                                fontSize = 10.5.sp,
                                lineHeight = 13.sp,
                                fontFamily = if (isMono) FontFamily.Monospace else skinTokens.typography.metaFont,
                                color = tokens.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Compact monospace diff counters strictly for tool child diffs
                if (loadState is ReaderLoadState.DiffLoaded) {
                    val scope = normalizeDiffScope(loadState.payload.diffScope)
                    if (scope != "snapshot") {
                        ReaderDiffStatsBadge(
                            added = loadState.payload.added,
                            removed = loadState.payload.removed,
                            shape = skinTokens.shapes.badge,
                            tokens = tokens,
                        )
                    }
                } else if (request is ReaderSheetRequest.ToolChildDiff && (request.added != null || request.removed != null)) {
                    ReaderDiffStatsBadge(
                        added = request.added ?: 0,
                        removed = request.removed ?: 0,
                        shape = skinTokens.shapes.badge,
                        tokens = tokens,
                    )
                }

                // 1. Star toggle icon button (☆ / ★)
                if (canStar) {
                    ReaderTopBarIconButton(
                        contentDescription = stringResource(
                            if (isStarred) R.string.chat_reader_star_remove_desc else R.string.chat_reader_star_add_desc,
                        ),
                        active = isStarred,
                        activeTint = skinTokens.colors.warn,
                        onClick = onToggleStar,
                    ) {
                        StarBookmarkVectorIcon(
                            filled = isStarred,
                            tint = if (isStarred) skinTokens.colors.warn else tokens.inkPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // 2. Outline icon button (☰) — only when >= 2 headings
                if (headings.size >= 2) {
                    ReaderOutlineIconButton(
                        headings = headings,
                        activeHeadingTitle = activeHeadingTitle,
                        tokens = tokens,
                        onJumpToHeading = onJumpToHeading,
                    )
                }

                // 2.5 Refresh live board button
                if (onRefreshBoard != null) {
                    ReaderTopBarIconButton(
                        contentDescription = stringResource(R.string.project_board_refresh_desc),
                        active = isRefreshingBoard,
                        activeTint = skinTokens.colors.accent,
                        enabled = !isRefreshingBoard,
                        onClick = onRefreshBoard,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = if (isRefreshingBoard) skinTokens.colors.accent else tokens.inkPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // 3. More options overflow button (···)
                ReaderMoreOptionsButton(
                    tokens = tokens,
                    viewMode = viewMode,
                    showModeSwitcher = showModeSwitcher,
                    showDiffTab = showDiffTab,
                    onSelectViewMode = onSelectViewMode,
                    version = version,
                    versionAvailable = versionAvailable,
                    historyOpen = historyOpen,
                    selectedEvent = selectedEvent,
                    isVersionReviewed = isVersionReviewed,
                    onToggleHistory = onToggleHistory,
                    onMarkReviewed = onMarkReviewed,
                    onSelectLatestVersion = onSelectLatestVersion,
                    copyEnabled = copyEnabled,
                    justCopied = justCopied,
                    onCopy = onCopy,
                    showWrapToggle = showWrapToggle,
                    wrapLines = wrapLines,
                    onToggleWrapLines = onToggleWrapLines,
                    onApprovePlan = onApprovePlan,
                    onDockToRightSplit = onDockToRightSplit,
                    isHtmlRenderedActive = isHtmlRenderedActive,
                    htmlViewportMode = htmlViewportMode,
                    htmlTextZoom = htmlTextZoom,
                    onToggleHtmlViewport = onToggleHtmlViewport,
                    onCycleHtmlTextZoom = onCycleHtmlTextZoom,
                    onEnterHtmlFullscreen = onEnterHtmlFullscreen,
                    deltaBadgeText = deltaBadgeText,
                    canPinAsBoard = canPinAsBoard,
                    isPinnedAsBoard = isPinnedAsBoard,
                    boardPinBusy = boardPinBusy,
                    onTogglePinAsBoard = onTogglePinAsBoard,
                )

                // 4. Close icon button (×)
                if (onDismiss != null) {
                    ReaderTopBarIconButton(
                        contentDescription = stringResource(R.string.common_close_panel),
                        active = false,
                        activeTint = skinTokens.colors.accent,
                        onClick = onDismiss,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = tokens.inkPrimary,
                            modifier = Modifier.size(15.5.dp),
                        )
                    }
                }
            }

            // 2dp thin reading progress hairline along bottom edge of floating top bar
            val progressTrackColor = skinTokens.colors.divider.copy(alpha = 0.25f)
            val progressStart = skinTokens.colors.accent.copy(alpha = 0.58f)
            val progressEnd = skinTokens.colors.accent
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            ) {
                if (animatedProgress > 0.002f) {
                    drawRect(
                        color = progressTrackColor,
                        topLeft = Offset.Zero,
                        size = size,
                    )
                    val fillW = (size.width * animatedProgress).coerceIn(0f, size.width)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(progressStart, progressEnd),
                            startX = 0f,
                            endX = fillW.coerceAtLeast(1f),
                        ),
                        topLeft = Offset.Zero,
                        size = Size(fillW, size.height),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderTopBarIconButton(
    contentDescription: String,
    active: Boolean,
    activeTint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val shape = skinTokens.shapes.control
    val surfaceMod = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = shape,
            active = active,
            tint = activeTint,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .semantics { this.contentDescription = contentDescription }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .then(surfaceMod),
        ) {
            icon()
        }
    }
}

@Composable
private fun ReaderOutlineIconButton(
    headings: List<MarkdownHeadingItem>,
    activeHeadingTitle: String?,
    tokens: ReaderSheetVisualTokens,
    onJumpToHeading: (MarkdownHeadingItem) -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    var expanded by remember(headings) { mutableStateOf(false) }
    val outlineDesc = stringResource(R.string.chat_reader_outline_desc)

    Box {
        ReaderTopBarIconButton(
            contentDescription = outlineDesc,
            active = expanded,
            activeTint = skinTokens.colors.accent,
            onClick = { expanded = !expanded },
        ) {
            ReaderOutlineLinesIcon(
                tint = if (expanded) skinTokens.colors.accent else tokens.inkPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
        PocketDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            minWidth = 200.dp,
            maxWidth = 300.dp,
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

@Composable
private fun ReaderMoreOptionsButton(
    tokens: ReaderSheetVisualTokens,
    viewMode: DocumentViewMode,
    showModeSwitcher: Boolean,
    showDiffTab: Boolean,
    onSelectViewMode: (DocumentViewMode) -> Unit,
    version: ReaderVersion?,
    versionAvailable: Boolean,
    historyOpen: Boolean,
    selectedEvent: String?,
    isVersionReviewed: Boolean,
    onToggleHistory: () -> Unit,
    onMarkReviewed: () -> Unit,
    onSelectLatestVersion: () -> Unit,
    copyEnabled: Boolean,
    justCopied: Boolean,
    onCopy: () -> Unit,
    showWrapToggle: Boolean,
    wrapLines: Boolean,
    onToggleWrapLines: () -> Unit,
    onApprovePlan: (() -> Unit)?,
    onDockToRightSplit: (() -> Unit)?,
    isHtmlRenderedActive: Boolean,
    htmlViewportMode: HtmlReportViewportMode,
    htmlTextZoom: Int,
    onToggleHtmlViewport: () -> Unit,
    onCycleHtmlTextZoom: () -> Unit,
    onEnterHtmlFullscreen: () -> Unit,
    deltaBadgeText: String?,
    canPinAsBoard: Boolean = false,
    isPinnedAsBoard: Boolean = false,
    boardPinBusy: Boolean = false,
    onTogglePinAsBoard: (() -> Unit)? = null,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var expanded by remember { mutableStateOf(false) }
    val moreDesc = stringResource(R.string.chat_reader_more_menu_desc)

    Box {
        ReaderTopBarIconButton(
            contentDescription = moreDesc,
            active = expanded || historyOpen || selectedEvent != null,
            activeTint = skinTokens.colors.accent,
            onClick = { expanded = !expanded },
        ) {
            ReaderMoreDotsIcon(
                tint = if (expanded || historyOpen) skinTokens.colors.accent else tokens.inkPrimary,
                modifier = Modifier.size(16.dp),
            )
        }

        PocketDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            minWidth = 228.dp,
            maxWidth = 296.dp,
        ) {
            if (showModeSwitcher) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    ReaderViewModeSegmentedBar(
                        selectedMode = viewMode,
                        tokens = tokens,
                        onSelect = { next ->
                            expanded = false
                            onSelectViewMode(next)
                        },
                        showDiffTab = showDiffTab,
                        compact = false,
                    )
                }
                surfaceProvider.ChromeDivider(skinTokens)
            }

            if (isHtmlRenderedActive) {
                val isDesktop = htmlViewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA
                PocketDropdownMenuItem(
                    text = stringResource(
                        if (isDesktop) R.string.chat_reader_html_viewport_desktop
                        else R.string.chat_reader_html_viewport_mobile,
                    ),
                    selected = isDesktop,
                    onClick = {
                        expanded = false
                        onToggleHtmlViewport()
                    },
                )
                if (!isDesktop) {
                    PocketDropdownMenuItem(
                        text = "A $htmlTextZoom%",
                        selected = htmlTextZoom != 100,
                        onClick = {
                            onCycleHtmlTextZoom()
                        },
                    )
                }
                PocketDropdownMenuItem(
                    text = stringResource(R.string.chat_reader_html_fullscreen),
                    onClick = {
                        expanded = false
                        onEnterHtmlFullscreen()
                    },
                )
                if (canPinAsBoard && onTogglePinAsBoard != null) {
                    PocketDropdownMenuItem(
                        text = stringResource(
                            if (isPinnedAsBoard) R.string.project_board_unpin_action
                            else R.string.project_board_pin_action,
                        ),
                        enabled = !boardPinBusy,
                        selected = isPinnedAsBoard,
                        leadingIcon = { tint ->
                            ProjectBoardGridIcon(
                                tint = tint,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                        onClick = {
                            expanded = false
                            onTogglePinAsBoard()
                        },
                    )
                }
                surfaceProvider.ChromeDivider(skinTokens)
            }

            if (version != null) {
                PocketDropdownMenuItem(
                    text = stringResource(R.string.chat_reader_version_history),
                    selected = historyOpen || selectedEvent != null,
                    leadingIcon = { tint ->
                        ReaderHistoryClockIcon(
                            tint = tint,
                            modifier = Modifier.size(15.dp),
                        )
                    },
                    trailingIcon = if (selectedEvent != null || deltaBadgeText != null) {
                        { _ ->
                            val badgeText = if (selectedEvent != null) {
                                selectedEvent.take(6)
                            } else {
                                deltaBadgeText.orEmpty()
                            }
                            ReaderMetaChip(
                                label = badgeText,
                                shape = skinTokens.shapes.badge,
                                tokens = tokens,
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onToggleHistory()
                    },
                )

                if (selectedEvent != null) {
                    PocketDropdownMenuItem(
                        text = stringResource(R.string.file_review_latest),
                        onClick = {
                            expanded = false
                            onSelectLatestVersion()
                        },
                    )
                }

                if (versionAvailable) {
                    PocketDropdownMenuItem(
                        text = stringResource(
                            if (isVersionReviewed) R.string.chat_reader_marked_reviewed
                            else R.string.chat_reader_mark_reviewed,
                        ),
                        enabled = !isVersionReviewed,
                        selected = isVersionReviewed,
                        leadingIcon = { tint ->
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                        onClick = {
                            expanded = false
                            onMarkReviewed()
                        },
                    )
                }
            }

            if (copyEnabled) {
                PocketDropdownMenuItem(
                    text = stringResource(
                        if (justCopied) R.string.chat_reader_copied_content_desc
                        else R.string.chat_reader_copy_full,
                    ),
                    selected = justCopied,
                    leadingIcon = { tint ->
                        if (justCopied) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = tokens.addedAccent,
                                modifier = Modifier.size(15.dp),
                            )
                        } else {
                            ReaderCopyVectorIcon(
                                tint = tint,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onCopy()
                    },
                )
            }

            if (showWrapToggle) {
                PocketDropdownMenuItem(
                    text = stringResource(
                        if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines,
                    ),
                    selected = wrapLines,
                    onClick = {
                        expanded = false
                        onToggleWrapLines()
                    },
                )
            }

            if (onDockToRightSplit != null) {
                PocketDropdownMenuItem(
                    text = stringResource(R.string.chat_reader_split_pane),
                    onClick = {
                        expanded = false
                        onDockToRightSplit()
                    },
                )
            }

            if (onApprovePlan != null) {
                surfaceProvider.ChromeDivider(skinTokens)
                PocketDropdownMenuItem(
                    text = stringResource(R.string.chat_reader_review_approve),
                    leadingIcon = { _ ->
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = tokens.addedAccent,
                            modifier = Modifier.size(15.dp),
                        )
                    },
                    onClick = {
                        expanded = false
                        onApprovePlan()
                    },
                )
            }
        }
    }
}

@Composable
private fun ReaderOutlineLinesIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.55.dp.toPx()
        val xStart = size.width * 0.14f
        drawLine(
            color = tint,
            start = Offset(xStart, size.height * 0.24f),
            end = Offset(size.width * 0.86f, size.height * 0.24f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(xStart, size.height * 0.50f),
            end = Offset(size.width * 0.72f, size.height * 0.50f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(xStart, size.height * 0.76f),
            end = Offset(size.width * 0.56f, size.height * 0.76f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun ReaderMoreDotsIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val r = 1.45.dp.toPx()
        val cy = size.height * 0.5f
        drawCircle(color = tint, radius = r, center = Offset(size.width * 0.22f, cy))
        drawCircle(color = tint, radius = r, center = Offset(size.width * 0.50f, cy))
        drawCircle(color = tint, radius = r, center = Offset(size.width * 0.78f, cy))
    }
}

@Composable
private fun ReaderHistoryClockIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.35.dp.toPx()
        val r = minOf(size.width, size.height) * 0.40f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = tint,
            radius = r,
            center = center,
            style = Stroke(width = sw),
        )
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x, center.y - r * 0.55f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x + r * 0.45f, center.y + r * 0.22f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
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
            .padding(horizontal = 8.dp, vertical = 2.dp),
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
            softWrap = false,
        )
    }
}

@Composable
internal fun ReaderCopyVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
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
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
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
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun ReaderMetaChip(
    label: String,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
    monospace: Boolean = false,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val chipMod = with(surfaceProvider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = shape)
    }
    Box(
        modifier = chipMod.padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else skinTokens.typography.metaFont,
            fontWeight = FontWeight.SemiBold,
            color = tokens.inkSecondary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun ReaderDiffStatsBadge(
    added: Int,
    removed: Int,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val badgeMod = with(surfaceProvider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = shape)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = badgeMod.padding(horizontal = 6.5.dp, vertical = 2.dp),
    ) {
        Text(
            text = "+$added",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.addedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = "-$removed",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.removedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
        )
    }
}

internal fun formatCompactBytes(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024f * 1024f))
    bytes >= 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024f)
    else -> "$bytes B"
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
            .selectableGroup(),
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
                        vertical = if (compact) 3.dp else 5.dp,
                    ),
            ) {
                Text(
                    text = label,
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) tokens.segmentActiveInk else tokens.inkSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
