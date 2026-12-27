package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun formatBoardShortTimestamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return ""
    val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val sameDay = targetCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
        targetCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestampMs))
}

@Composable
internal fun HomeProjectBoardStrip(
    boards: List<ProjectBoardSummary>,
    hasUnread: (ProjectBoardSummary) -> Boolean,
    richMediaClient: RichMediaClient?,
    onOpenBoard: (ProjectBoardSummary) -> Unit,
    onOpenAllBoards: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = boards.firstOrNull() ?: return
    ProjectBoardPreviewStrip(
        primary = primary,
        totalCount = boards.size,
        unread = hasUnread(primary),
        richMediaClient = richMediaClient,
        compact = false,
        onOpenPrimary = { onOpenBoard(primary) },
        onOpenAll = if (boards.size >= 2) onOpenAllBoards else null,
        modifier = modifier,
    )
}

@Composable
internal fun HubProjectBoardStrip(
    boards: List<ProjectBoardSummary>,
    hasUnread: (ProjectBoardSummary) -> Boolean,
    richMediaClient: RichMediaClient?,
    onOpenBoard: (ProjectBoardSummary) -> Unit,
    onOpenAllBoards: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = boards.firstOrNull() ?: return
    ProjectBoardPreviewStrip(
        primary = primary,
        totalCount = boards.size,
        unread = hasUnread(primary),
        richMediaClient = richMediaClient,
        compact = true,
        onOpenPrimary = { onOpenBoard(primary) },
        onOpenAll = if (boards.size >= 2) onOpenAllBoards else null,
        modifier = modifier,
    )
}

@Composable
private fun ProjectBoardPreviewStrip(
    primary: ProjectBoardSummary,
    totalCount: Int,
    unread: Boolean,
    richMediaClient: RichMediaClient?,
    compact: Boolean,
    onOpenPrimary: () -> Unit,
    onOpenAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val updatedShort = remember(primary.effectiveUpdatedMs) {
        formatBoardShortTimestamp(primary.effectiveUpdatedMs)
    }
    val metaLine = buildString {
        append(primary.projectDisplayName)
        if (!primary.available) {
            append(" · ")
            append(stringResource(R.string.project_board_unavailable_badge))
        } else if (updatedShort.isNotEmpty()) {
            append(" · ")
            append(stringResource(R.string.project_board_updated_at, updatedShort))
        }
    }

    PocketSurface(
        role = UiSurfaceRole.CARD,
        shape = tokens.shapes.card,
        tint = tokens.colors.accent,
        modifier = modifier
            .fillMaxWidth()
            .clip(tokens.shapes.card)
            .clickable(role = Role.Button, onClick = onOpenPrimary),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (compact) 11.dp else 12.dp,
                    vertical = if (compact) 9.dp else 10.dp,
                ),
        ) {
            ProjectBoardCoverThumb(
                board = primary,
                richMediaClient = richMediaClient,
                modifier = Modifier.size(width = if (compact) 48.dp else 56.dp, height = if (compact) 36.dp else 42.dp),
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = primary.title,
                        fontSize = if (compact) 13.5.sp else 14.sp,
                        lineHeight = 18.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (unread) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(tokens.colors.live),
                        )
                    }
                }
                Text(
                    text = metaLine,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = if (primary.available) tokens.colors.inkSecondary else tokens.colors.warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (onOpenAll != null && totalCount >= 2) {
                val pillShape = tokens.shapes.badge
                val pillMod = with(provider) {
                    Modifier.controlPillSurface(
                        tokens = tokens,
                        shape = pillShape,
                        active = false,
                        tint = tokens.colors.accent,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(pillShape)
                        .then(pillMod)
                        .clickable(role = Role.Button, onClick = onOpenAll)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.project_board_all_count, totalCount),
                        fontSize = 11.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ProjectBoardCoverThumb(
    board: ProjectBoardSummary,
    richMediaClient: RichMediaClient?,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val coverRef = remember(board.coverMedia) { board.coverMedia?.toRichMediaRef() }
    val mediaScope = remember(board.boardId) { boardMediaScopeId(board.boardId) }
    var bitmap by remember(board.boardId, coverRef?.mediaId, coverRef?.revision) {
        mutableStateOf<Bitmap?>(
            if (coverRef != null && richMediaClient != null) {
                richMediaClient.getCachedThumbBitmapMemoryOnly(mediaScope, coverRef, 256)
            } else {
                null
            },
        )
    }

    LaunchedEffect(board.boardId, coverRef?.mediaId, coverRef?.revision, richMediaClient) {
        if (coverRef == null || richMediaClient == null || bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                richMediaClient.loadThumbBitmap(mediaScope, "board-cover", coverRef, 256).first
            }.getOrNull()
        }
        if (loaded != null && !loaded.isRecycled) {
            bitmap = loaded
        }
    }

    val shape = tokens.shapes.badge
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(shape)
            .background(tokens.colors.accent.copy(alpha = 0.12f)),
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            ProjectBoardGridIcon(
                tint = tokens.colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun ProjectBoardGridIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val gap = size.width * 0.14f
        val cell = (size.width - gap) * 0.5f
        val r = CornerRadius(cell * 0.24f, cell * 0.24f)
        drawRoundRect(color = tint, topLeft = Offset(0f, 0f), size = Size(cell, cell * 1.15f), cornerRadius = r)
        drawRoundRect(color = tint, topLeft = Offset(cell + gap, 0f), size = Size(cell, cell * 0.72f), cornerRadius = r)
        drawRoundRect(color = tint, topLeft = Offset(0f, cell * 1.15f + gap), size = Size(cell, size.height - cell * 1.15f - gap), cornerRadius = r)
        drawRoundRect(color = tint, topLeft = Offset(cell + gap, cell * 0.72f + gap), size = Size(cell, size.height - cell * 0.72f - gap), cornerRadius = r)
    }
}

@Composable
internal fun ProjectBoardsSwitcherSheet(
    boards: List<ProjectBoardSummary>,
    hasUnread: (ProjectBoardSummary) -> Boolean,
    richMediaClient: RichMediaClient?,
    onOpenBoard: (ProjectBoardSummary) -> Unit,
    onUnbindBoard: (ProjectBoardSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            preset = UiSheetPreset.LIGHT_ACTION,
            containerColor = tokens.colors.modalBg,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.project_board_sheet_title),
                        fontSize = 16.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.project_board_sheet_subtitle),
                        fontSize = 12.sp,
                        fontFamily = tokens.typography.metaFont,
                        color = tokens.colors.inkSecondary,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.common_close_panel),
                        tint = tokens.colors.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                items(boards, key = { it.boardId }) { board ->
                    val unread = hasUnread(board)
                    val updated = formatBoardShortTimestamp(board.effectiveUpdatedMs)
                    PocketSurface(
                        role = UiSurfaceRole.CARD,
                        shape = tokens.shapes.card,
                        tint = tokens.colors.accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(tokens.shapes.card)
                            .clickable(role = Role.Button) { onOpenBoard(board) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            ProjectBoardCoverThumb(
                                board = board,
                                richMediaClient = richMediaClient,
                                modifier = Modifier.size(width = 52.dp, height = 38.dp),
                            )
                            Column(
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = board.title,
                                        fontSize = 14.sp,
                                        fontFamily = tokens.typography.titleFont,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.colors.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (unread) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(tokens.colors.live),
                                        )
                                    }
                                }
                                Text(
                                    text = buildString {
                                        append(board.projectDisplayName)
                                        if (updated.isNotEmpty()) {
                                            append(" · ")
                                            append(stringResource(R.string.project_board_updated_at, updated))
                                        }
                                    },
                                    fontSize = 11.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    color = tokens.colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onUnbindBoard(board) },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.project_board_unpin_action),
                                    tint = tokens.colors.inkSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
