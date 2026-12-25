package com.lumi.agentpocket

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun StarBookmarkVectorIcon(
    filled: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.52f
        val outerR = minOf(size.width, size.height) * 0.44f
        val innerR = outerR * 0.44f
        val path = Path()
        for (i in 0 until 10) {
            val angleRad = (-90.0 + i * 36.0) * PI / 180.0
            val r = if (i % 2 == 0) outerR else innerR
            val x = cx + (r * cos(angleRad)).toFloat()
            val y = cy + (r * sin(angleRad)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (filled) {
            drawPath(path = path, color = tint, style = Fill)
        } else {
            drawPath(
                path = path,
                color = tint,
                style = Stroke(
                    width = 1.45.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

@Composable
internal fun JumpNorthEastVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.5.dp.toPx()
        val start = Offset(size.width * 0.24f, size.height * 0.76f)
        val tip = Offset(size.width * 0.76f, size.height * 0.24f)
        drawLine(color = tint, start = start, end = tip, strokeWidth = sw, cap = StrokeCap.Round)
        val head = Path().apply {
            moveTo(size.width * 0.36f, size.height * 0.24f)
            lineTo(tip.x, tip.y)
            lineTo(size.width * 0.76f, size.height * 0.64f)
        }
        drawPath(
            path = head,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun PromoteUpVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.5.dp.toPx()
        val cx = size.width * 0.5f
        val topY = size.height * 0.20f
        val bottomY = size.height * 0.80f
        drawLine(
            color = tint,
            start = Offset(cx, bottomY),
            end = Offset(cx, topY),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        val head = Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.46f)
            lineTo(cx, topY)
            lineTo(size.width * 0.76f, size.height * 0.46f)
        }
        drawPath(
            path = head,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun StarredDocGlyphBadge(
    hasMermaid: Boolean,
    isHtml: Boolean,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val label = when {
        hasMermaid -> stringResource(R.string.chat_bookmarks_glyph_diagram)
        isHtml -> "HTML"
        else -> "MD"
    }
    val tone = when {
        hasMermaid -> skinTokens.colors.accent
        isHtml -> skinTokens.colors.warn
        else -> skinTokens.colors.live
    }
    val shape = RoundedCornerShape(9.dp)
    val surfaceMod = with(surfaceProvider) {
        Modifier.tintedBadgeSurface(
            tokens = skinTokens,
            tone = tone,
            selected = false,
            shape = shape,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(32.dp)
            .then(surfaceMod),
    ) {
        Text(
            text = label,
            fontSize = if (label.length >= 4) 8.5.sp else if (label.length == 3) 9.5.sp else 11.sp,
            fontFamily = if (hasMermaid) skinTokens.typography.metaFont else FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = tone,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun StarredDocumentsModalSheet(
    activeDocKey: String? = null,
    activeSessionId: String? = null,
    onOpenDoc: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    onJumpToSession: (String) -> Unit,
    onDismiss: () -> Unit,
    onToast: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val starredHost = LocalStarredDocumentHost.current
    val records = starredHost?.store?.records?.value.orEmpty()
    val emitToast: (String) -> Unit = { msg ->
        if (onToast != null) {
            onToast(msg)
        } else {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = skinTokens.shapes.sheetTopCorner,
            contentColor = skinTokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            preset = UiSheetPreset.DENSE_READER,
            windowBlur = surfaceProvider.supportsLiveBackdrop,
        ),
        tokens = skinTokens,
        provider = surfaceProvider,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                StarBookmarkVectorIcon(
                    filled = true,
                    tint = skinTokens.colors.warn,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_bookmarks_sheet_title),
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontFamily = skinTokens.typography.titleFont,
                            fontWeight = FontWeight.Bold,
                            color = skinTokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (records.isNotEmpty()) {
                            val countMod = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = skinTokens.colors.warn,
                                    selected = false,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = countMod.padding(horizontal = 7.dp, vertical = 1.5.dp),
                            ) {
                                Text(
                                    text = records.size.toString(),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skinTokens.colors.warn,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.chat_bookmarks_sheet_subtitle),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        color = skinTokens.colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                )
            }

            surfaceProvider.ChromeDivider(skinTokens)

            if (records.isEmpty()) {
                StarredEmptyState(
                    title = stringResource(R.string.chat_bookmarks_empty_title),
                    subtitle = stringResource(R.string.chat_bookmarks_empty_subtitle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 26.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 500.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(items = records, key = { it.docKey }) { record ->
                        StarredDocumentCard(
                            record = record,
                            activeDocKey = activeDocKey,
                            activeSessionId = activeSessionId,
                            showUnstarButton = true,
                            showJumpButton = true,
                            onOpenDoc = { req ->
                                onOpenDoc(req)
                                onDismiss()
                            },
                            onJumpToSession = { targetSessionId ->
                                onJumpToSession(targetSessionId)
                                onDismiss()
                            },
                            onUnstar = starredHost?.let { host ->
                                {
                                    host.store.unstar(record.docKey)
                                    emitToast(ctx.getString(R.string.chat_reader_unstarred_toast))
                                }
                            },
                            onPromoteExecutor = starredHost?.let { host ->
                                { execSessionId ->
                                    val execLink = record.executorSessions.firstOrNull { it.sessionId == execSessionId }
                                    val resolvedName = resolveLinkDisplayTitle(execLink, host.sessionTitleResolver)
                                    host.store.promoteExecutor(record.docKey, execSessionId)
                                    emitToast(ctx.getString(R.string.chat_bookmarks_promoted_toast, resolvedName))
                                }
                            },
                            sessionTitleResolver = starredHost?.sessionTitleResolver,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun StarredDocumentCard(
    record: StarredDocumentRecord,
    activeDocKey: String? = null,
    activeSessionId: String? = null,
    showUnstarButton: Boolean = true,
    showJumpButton: Boolean = true,
    initiallyExpanded: Boolean = false,
    onOpenDoc: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    onJumpToSession: ((String) -> Unit)? = null,
    onUnstar: (() -> Unit)? = null,
    onPromoteExecutor: ((executorSessionId: String) -> Unit)? = null,
    sessionTitleResolver: ((String) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val isCurrent = activeDocKey != null && activeDocKey == record.docKey
    var expanded by remember(record.docKey) { mutableStateOf(initiallyExpanded) }
    val hasExecutors = record.executorSessions.isNotEmpty()
    val plannerLabel = remember(record.plannerSession, sessionTitleResolver) {
        resolveLinkDisplayTitle(record.plannerSession, sessionTitleResolver)
    }
    val parentDir = remember(record.displayPath) { extractParentDirPath(record.displayPath) }

    val cardMod = with(surfaceProvider) {
        Modifier.cardSurface(
            tokens = skinTokens,
            elevated = isCurrent,
            accentEdge = if (isCurrent) skinTokens.colors.accent else null,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(cardMod)
            .clickable(role = Role.Button) {
                onOpenDoc(record.toPreferredMarkdownRequest(activeSessionId))
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            StarredDocGlyphBadge(
                hasMermaid = record.hasMermaid,
                isHtml = record.isHtml,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = record.fileName,
                    fontSize = 13.5.sp,
                    lineHeight = 17.5.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = skinTokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (expanded && hasExecutors) {
                        val dirText = parentDir.ifEmpty { record.displayPath }
                        if (dirText.isNotBlank()) {
                            Text(
                                text = dirText,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                color = skinTokens.colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    } else if (hasExecutors) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(skinTokens.colors.accent),
                            )
                            Text(
                                text = plannerLabel,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontFamily = skinTokens.typography.metaFont,
                                color = skinTokens.colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val combinedSubtitle = remember(parentDir, plannerLabel, record.displayPath) {
                            listOf(parentDir, plannerLabel)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                                .ifEmpty { record.displayPath }
                        }
                        if (combinedSubtitle.isNotBlank()) {
                            Text(
                                text = combinedSubtitle,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontFamily = skinTokens.typography.metaFont,
                                color = skinTokens.colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }

                    if (hasExecutors) {
                        val pillShape = skinTokens.shapes.badge
                        val pillMod = with(surfaceProvider) {
                            Modifier.controlPillSurface(
                                tokens = skinTokens,
                                shape = pillShape,
                                active = expanded,
                                tint = skinTokens.colors.accent,
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .then(pillMod)
                                .clickable(role = Role.Button) { expanded = !expanded }
                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
                        ) {
                            Text(
                                text = if (expanded) {
                                    stringResource(R.string.chat_bookmarks_executors_collapse)
                                } else {
                                    stringResource(R.string.chat_bookmarks_executors_more, record.executorSessions.size)
                                },
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (expanded) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isCurrent) {
                    val badgeMod = with(surfaceProvider) {
                        Modifier.tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = skinTokens.colors.accent,
                            selected = false,
                            shape = skinTokens.shapes.badge,
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = badgeMod.padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_bookmarks_current_badge),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = skinTokens.colors.accent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else if (showUnstarButton && onUnstar != null) {
                    BookmarkIconActionButton(
                        contentDescription = stringResource(R.string.chat_reader_star_remove_desc),
                        active = true,
                        tint = skinTokens.colors.warn,
                        onClick = onUnstar,
                    ) {
                        StarBookmarkVectorIcon(
                            filled = true,
                            tint = skinTokens.colors.warn,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                val canJumpPlanner = showJumpButton &&
                    onJumpToSession != null &&
                    (!isCurrent || record.plannerSession.sessionId != activeSessionId)
                if (canJumpPlanner && onJumpToSession != null) {
                    BookmarkIconActionButton(
                        contentDescription = stringResource(R.string.chat_bookmarks_jump_session_desc),
                        active = false,
                        tint = skinTokens.colors.accent,
                        onClick = { onJumpToSession(record.plannerSession.sessionId) },
                    ) {
                        JumpNorthEastVectorIcon(
                            tint = skinTokens.colors.accent,
                            modifier = Modifier.size(14.5.dp),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = expanded && hasExecutors,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val guideColor = skinTokens.colors.accent.copy(alpha = 0.42f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                surfaceProvider.ChromeDivider(skinTokens)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, top = 2.dp)
                        .drawBehind {
                            val strokeW = 1.8.dp.toPx()
                            drawLine(
                                color = guideColor,
                                start = Offset(strokeW, 6.dp.toPx()),
                                end = Offset(strokeW, size.height - 6.dp.toPx()),
                                strokeWidth = strokeW,
                                cap = StrokeCap.Round,
                            )
                        }
                        .padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Planner (1) row
                    val plannerRowShape = skinTokens.shapes.input
                    val plannerRowMod = with(surfaceProvider) {
                        Modifier.tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = skinTokens.colors.accent,
                            selected = false,
                            shape = plannerRowShape,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(plannerRowMod)
                            .then(
                                if (onJumpToSession != null) {
                                    Modifier.clickable(role = Role.Button) {
                                        onJumpToSession(record.plannerSession.sessionId)
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(skinTokens.shapes.badge)
                                .background(skinTokens.colors.accent)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_bookmarks_role_planner),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = skinTokens.colors.onAccent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Text(
                            text = plannerLabel,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = skinTokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (onJumpToSession != null) {
                            BookmarkIconActionButton(
                                contentDescription = stringResource(R.string.chat_bookmarks_jump_session_desc),
                                active = false,
                                tint = skinTokens.colors.accent,
                                sizeDp = 28,
                                onClick = { onJumpToSession(record.plannerSession.sessionId) },
                            ) {
                                JumpNorthEastVectorIcon(
                                    tint = skinTokens.colors.accent,
                                    modifier = Modifier.size(13.5.dp),
                                )
                            }
                        }
                    }

                    // Executor (0..N) rows
                    record.executorSessions.forEach { exec ->
                        val execLabel = resolveLinkDisplayTitle(exec, sessionTitleResolver)
                        val execRowShape = skinTokens.shapes.input
                        val execRowMod = with(surfaceProvider) {
                            Modifier.codeBlockSurface(
                                tokens = skinTokens,
                                shape = execRowShape,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(execRowMod)
                                .then(
                                    if (onJumpToSession != null) {
                                        Modifier.clickable(role = Role.Button) {
                                            onJumpToSession(exec.sessionId)
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(skinTokens.shapes.badge)
                                    .background(skinTokens.colors.pillIdleBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.chat_bookmarks_role_executor),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = skinTokens.colors.inkSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Text(
                                text = execLabel,
                                fontSize = 12.sp,
                                color = skinTokens.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (onPromoteExecutor != null) {
                                BookmarkIconActionButton(
                                    contentDescription = stringResource(R.string.chat_bookmarks_promote_planner_desc),
                                    active = false,
                                    tint = skinTokens.colors.inkSecondary,
                                    sizeDp = 28,
                                    onClick = { onPromoteExecutor(exec.sessionId) },
                                ) {
                                    PromoteUpVectorIcon(
                                        tint = skinTokens.colors.inkSecondary,
                                        modifier = Modifier.size(13.5.dp),
                                    )
                                }
                            }
                            if (onJumpToSession != null) {
                                BookmarkIconActionButton(
                                    contentDescription = stringResource(R.string.chat_bookmarks_jump_session_desc),
                                    active = false,
                                    tint = skinTokens.colors.inkSecondary,
                                    sizeDp = 28,
                                    onClick = { onJumpToSession(exec.sessionId) },
                                ) {
                                    JumpNorthEastVectorIcon(
                                        tint = skinTokens.colors.inkSecondary,
                                        modifier = Modifier.size(13.5.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SideDrawerDocsContent(
    sessionId: String,
    sessionDocuments: List<SessionDocumentMention>,
    query: String,
    onOpenDocument: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    onJumpToSession: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val starredHost = LocalStarredDocumentHost.current
    val allStarred = starredHost?.store?.records?.value.orEmpty()
    var showAllStarred by remember(sessionId) { mutableStateOf(false) }

    val cleanQuery = query.trim()
    val sessionMentionKeys = remember(sessionDocuments) {
        sessionDocuments.mapTo(HashSet(sessionDocuments.size)) { it.docKey }
    }
    val sessionStarred = remember(allStarred, sessionId, sessionMentionKeys, cleanQuery) {
        allStarred.filter { rec ->
            (rec.roleOf(sessionId) != StarredDocumentRole.NONE || rec.docKey in sessionMentionKeys) &&
                rec.matchesQuery(cleanQuery)
        }
    }
    val starredKeySet = remember(allStarred) {
        allStarred.mapTo(HashSet(allStarred.size)) { it.docKey }
    }
    val unstarredMentions = remember(sessionDocuments, starredKeySet, cleanQuery) {
        sessionDocuments
            .distinctBy { it.docKey }
            .filter { it.docKey !in starredKeySet && it.matchesQuery(cleanQuery) }
    }
    val filteredAllStarred = remember(allStarred, cleanQuery) {
        allStarred.filter { it.matchesQuery(cleanQuery) }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 2-segment toggle: This Chat | All Starred · N
        val trackShape = skinTokens.shapes.input
        val pillShape = skinTokens.shapes.badge
        val trackMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .codeBlockSurface(tokens = skinTokens, shape = trackShape)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = trackMod
                .padding(2.dp)
                .selectableGroup(),
        ) {
            DrawerDocsSegmentPill(
                label = stringResource(R.string.chat_bookmarks_tab_session),
                selected = !showAllStarred,
                shape = pillShape,
                onClick = { showAllStarred = false },
                modifier = Modifier.weight(1f),
            )
            DrawerDocsSegmentPill(
                label = stringResource(R.string.chat_bookmarks_tab_all_count, allStarred.size),
                selected = showAllStarred,
                shape = pillShape,
                onClick = { showAllStarred = true },
                modifier = Modifier.weight(1f),
            )
        }

        if (!showAllStarred) {
            val executorDoc = remember(sessionStarred, sessionId) {
                sessionStarred.firstOrNull { it.roleOf(sessionId) == StarredDocumentRole.EXECUTOR }
            }
            if (executorDoc != null) {
                val plannerName = resolveLinkDisplayTitle(
                    executorDoc.plannerSession,
                    starredHost?.sessionTitleResolver,
                )
                val bannerShape = skinTokens.shapes.input
                val bannerMod = with(surfaceProvider) {
                    Modifier.tintedBadgeSurface(
                        tokens = skinTokens,
                        tone = skinTokens.colors.accent,
                        selected = false,
                        shape = bannerShape,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(bannerMod)
                        .clickable(role = Role.Button) {
                            onJumpToSession(executorDoc.plannerSession.sessionId)
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_bookmarks_executor_banner, plannerName),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = skinTokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    JumpNorthEastVectorIcon(
                        tint = skinTokens.colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            if (sessionStarred.isEmpty() && unstarredMentions.isEmpty()) {
                StarredEmptyState(
                    title = if (cleanQuery.isNotEmpty()) {
                        stringResource(R.string.hub_drawer_empty_query)
                    } else {
                        stringResource(R.string.chat_bookmarks_session_empty)
                    },
                    subtitle = if (cleanQuery.isEmpty() && allStarred.isEmpty()) {
                        stringResource(R.string.chat_bookmarks_empty_subtitle)
                    } else {
                        ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    if (sessionStarred.isNotEmpty()) {
                        item(key = "section-starred") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                            ) {
                                StarBookmarkVectorIcon(
                                    filled = true,
                                    tint = skinTokens.colors.warn,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = stringResource(R.string.chat_bookmarks_section_starred),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skinTokens.colors.inkSecondary,
                                )
                            }
                        }
                        items(items = sessionStarred, key = { "starred:${it.docKey}" }) { record ->
                            StarredDocumentCard(
                                record = record,
                                activeSessionId = sessionId,
                                showUnstarButton = true,
                                showJumpButton = record.plannerSession.sessionId != sessionId,
                                onOpenDoc = onOpenDocument,
                                onJumpToSession = onJumpToSession,
                                onUnstar = starredHost?.let { host ->
                                    { host.store.unstar(record.docKey) }
                                },
                                onPromoteExecutor = starredHost?.let { host ->
                                    { execId ->
                                        val execLink = record.executorSessions.firstOrNull { it.sessionId == execId }
                                        val title = resolveLinkDisplayTitle(execLink, host.sessionTitleResolver)
                                        host.store.promoteExecutor(record.docKey, execId)
                                        Toast.makeText(
                                            ctx,
                                            ctx.getString(R.string.chat_bookmarks_promoted_toast, title),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                                sessionTitleResolver = starredHost?.sessionTitleResolver,
                            )
                        }
                    }

                    if (unstarredMentions.isNotEmpty()) {
                        item(key = "section-mentions") {
                            Text(
                                text = stringResource(R.string.chat_bookmarks_section_session_docs),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = skinTokens.colors.inkSecondary,
                                modifier = Modifier.padding(top = if (sessionStarred.isNotEmpty()) 6.dp else 2.dp, bottom = 2.dp),
                            )
                        }
                        items(items = unstarredMentions, key = { "mention:${it.docKey}" }) { mention ->
                            SessionMentionDocumentCard(
                                mention = mention,
                                canStar = starredHost != null,
                                onOpenDoc = { onOpenDocument(mention.toMarkdownRequest()) },
                                onStar = {
                                    starredHost?.store?.toggleStar(mention)
                                },
                            )
                        }
                    }
                }
            }
        } else {
            if (filteredAllStarred.isEmpty()) {
                StarredEmptyState(
                    title = if (cleanQuery.isNotEmpty()) {
                        stringResource(R.string.hub_drawer_empty_query)
                    } else {
                        stringResource(R.string.chat_bookmarks_empty_title)
                    },
                    subtitle = if (cleanQuery.isEmpty()) {
                        stringResource(R.string.chat_bookmarks_empty_subtitle)
                    } else {
                        ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(items = filteredAllStarred, key = { "all:${it.docKey}" }) { record ->
                        StarredDocumentCard(
                            record = record,
                            activeSessionId = sessionId,
                            showUnstarButton = true,
                            showJumpButton = true,
                            onOpenDoc = onOpenDocument,
                            onJumpToSession = onJumpToSession,
                            onUnstar = starredHost?.let { host ->
                                { host.store.unstar(record.docKey) }
                            },
                            onPromoteExecutor = starredHost?.let { host ->
                                { execId ->
                                    val execLink = record.executorSessions.firstOrNull { it.sessionId == execId }
                                    val title = resolveLinkDisplayTitle(execLink, host.sessionTitleResolver)
                                    host.store.promoteExecutor(record.docKey, execId)
                                    Toast.makeText(
                                        ctx,
                                        ctx.getString(R.string.chat_bookmarks_promoted_toast, title),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            sessionTitleResolver = starredHost?.sessionTitleResolver,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerDocsSegmentPill(
    label: String,
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val segMod = if (selected) {
        with(surfaceProvider) {
            Modifier.controlPillSurface(
                tokens = skinTokens,
                shape = shape,
                active = true,
                tint = skinTokens.colors.accent,
            )
        }
    } else {
        Modifier.clip(shape)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 30.dp)
            .then(segMod)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SessionMentionDocumentCard(
    mention: SessionDocumentMention,
    canStar: Boolean,
    onOpenDoc: () -> Unit,
    onStar: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val parentDir = remember(mention.displayPath) {
        extractParentDirPath(mention.displayPath).ifEmpty { mention.displayPath }
    }
    val cardMod = with(surfaceProvider) {
        Modifier.cardSurface(tokens = skinTokens, elevated = false, accentEdge = null)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(cardMod)
            .clickable(role = Role.Button, onClick = onOpenDoc)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        StarredDocGlyphBadge(
            hasMermaid = false,
            isHtml = mention.docKind.equals("html", ignoreCase = true),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = mention.fileName,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Medium,
                color = skinTokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (parentDir.isNotBlank()) {
                Text(
                    text = parentDir,
                    fontSize = 10.5.sp,
                    lineHeight = 13.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = skinTokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (canStar) {
            BookmarkIconActionButton(
                contentDescription = stringResource(R.string.chat_reader_star_add_desc),
                active = false,
                tint = skinTokens.colors.warn,
                onClick = onStar,
            ) {
                StarBookmarkVectorIcon(
                    filled = false,
                    tint = skinTokens.colors.inkSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun BookmarkIconActionButton(
    contentDescription: String,
    active: Boolean,
    tint: Color,
    sizeDp: Int = 32,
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
            tint = tint,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .then(surfaceMod)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        icon()
    }
}

@Composable
private fun StarredEmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.padding(horizontal = 16.dp),
    ) {
        StarBookmarkVectorIcon(
            filled = false,
            tint = skinTokens.colors.inkSecondary.copy(alpha = 0.55f),
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = skinTokens.colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = skinTokens.colors.inkSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun resolveLinkDisplayTitle(
    link: DocumentSessionLink?,
    sessionTitleResolver: ((String) -> String)?,
): String {
    if (link == null) return ""
    val live = sessionTitleResolver?.invoke(link.sessionId)?.trim().orEmpty()
    if (live.isNotEmpty()) return live
    return link.sessionTitle.trim().ifEmpty { link.sessionId }
}
