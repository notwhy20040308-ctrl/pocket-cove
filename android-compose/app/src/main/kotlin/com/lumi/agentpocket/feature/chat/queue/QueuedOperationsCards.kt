package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class QueuedTrayActionStrings(
    val checkReceiptDesc: String,
    val promoteDesc: String,
    val editDesc: String,
    val cancelDesc: String,
    val editActionLabel: String
)

@Composable
internal fun QueuedTrayCompactItemRow(
    item: QueuedOperationItem,
    isItemExpanded: Boolean,
    availability: QueuedItemActionAvailability,
    busyAction: String?,
    online: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    trayColors: QueuedTrayColors,
    strings: QueuedTrayActionStrings,
    onToggleExpand: () -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = tokens
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val ruleColor = skinTokens.colors.divider
    val primaryAccent = skinTokens.colors.accent
    val warnAccent = skinTokens.colors.warn
    val dangerAccent = skinTokens.colors.danger
    val promoteInk = trayColors.promoteInk
    val dangerInk = trayColors.dangerInk
    val pillShape = skinTokens.shapes.chip
    val ref = item.displayRef()
    val isBusy = busyAction != null

    HorizontalDivider(
        thickness = 0.6.dp,
        color = ruleColor.copy(alpha = 0.72f),
        modifier = Modifier.padding(horizontal = 10.dp)
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(horizontal = 10.dp, vertical = 7.5.dp)
    ) {
        // Top metadata row: monospace ref + concise wait status, clean whitespace on right
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (ref.isNotBlank()) {
                Text(
                    text = ref,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = warnAccent,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Text(
                text = item.localizedWaitReasonLabel(),
                fontSize = 10.sp,
                fontFamily = skinTokens.typography.metaFont,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isItemExpanded && online && !availability.showPollReceipt) {
                Text(
                    text = stringResource(R.string.chat_queue_action_verify),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub.copy(alpha = 0.78f),
                    modifier = Modifier
                        .clip(pillShape)
                        .semantics { contentDescription = strings.checkReceiptDesc }
                        .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }

        // Full-width message body (2 lines default, tap to expand up to 12 lines)
        Text(
            text = item.text.ifBlank { stringResource(R.string.chat_queue_waiting_ellipsis) },
            fontSize = 12.5.sp,
            lineHeight = 17.5.sp,
            color = inkMain,
            maxLines = if (isItemExpanded) 12 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )

        // Bottom compact action strip (active only when writable && online, or fallback verify)
        if (availability.hasPrimaryActions) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 1.dp)
            ) {
                if (availability.canPromote) {
                    val activePromote = busyAction == "promote"
                    val promoteMod = with(surfaceProvider) {
                        Modifier
                            .alpha(if (isBusy && !activePromote) 0.45f else 1f)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = pillShape,
                                active = true,
                                tint = primaryAccent,
                            )
                            .semantics { contentDescription = strings.promoteDesc }
                            .clickable(enabled = !isBusy) { onPromoteQueued(item) }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                        modifier = promoteMod
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = null,
                            tint = promoteInk,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = stringResource(if (activePromote) R.string.chat_queue_sending else R.string.chat_queue_send_now),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = promoteInk,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (availability.canEdit) {
                    val activeEdit = busyAction == "edit"
                    val editMod = with(surfaceProvider) {
                        Modifier
                            .alpha(if (isBusy && !activeEdit) 0.45f else 1f)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = pillShape,
                                active = false,
                                tint = primaryAccent,
                            )
                            .semantics { contentDescription = strings.editDesc }
                            .clickable(enabled = !isBusy) { onEditQueued(item) }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    }
                    Box(modifier = editMod) {
                        Text(
                            text = if (activeEdit) stringResource(R.string.chat_queue_recalling) else strings.editActionLabel,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain.copy(alpha = if (night) 0.90f else 0.86f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (availability.canCancel) {
                    val activeCancel = busyAction == "cancel"
                    val cancelMod = with(surfaceProvider) {
                        Modifier
                            .alpha(if (isBusy && !activeCancel) 0.45f else 1f)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = pillShape,
                                active = true,
                                tint = dangerAccent,
                            )
                            .semantics { contentDescription = strings.cancelDesc }
                            .clickable(enabled = !isBusy) { onCancelQueuedOnly(item) }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    }
                    Box(modifier = cancelMod) {
                        Text(
                            text = stringResource(if (activeCancel) R.string.chat_queue_cancelling else R.string.chat_queue_action_cancel),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = dangerInk,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (availability.showPollReceipt) {
                    val pollMod = with(surfaceProvider) {
                        Modifier
                            .alpha(if (isBusy) 0.45f else 1f)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = pillShape,
                                active = false,
                                tint = primaryAccent,
                            )
                            .semantics { contentDescription = strings.checkReceiptDesc }
                            .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                            .padding(horizontal = 8.5.dp, vertical = 4.dp)
                    }
                    Box(modifier = pollMod) {
                        Text(
                            text = stringResource(R.string.chat_queue_action_verify),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun QueuedFullscreenIcon(tint: Color) {
    Canvas(Modifier.size(12.5.dp)) {
        val sw = 1.5.dp.toPx()
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topRight = Path().apply {
            moveTo(w * 0.56f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.44f)
        }
        val bottomLeft = Path().apply {
            moveTo(w * 0.44f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.56f)
        }
        drawPath(topRight, color = tint, style = stroke)
        drawPath(bottomLeft, color = tint, style = stroke)
    }
}

@Composable
internal fun QueuedFullSheetActionRow(
    item: QueuedOperationItem,
    availability: QueuedItemActionAvailability,
    busyAction: String?,
    online: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    tokens: UiSkinTokens,
    trayColors: QueuedTrayColors,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = tokens
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val primaryAccent = skinTokens.colors.accent
    val dangerAccent = skinTokens.colors.danger
    val promoteInk = trayColors.promoteInk
    val dangerInk = trayColors.dangerInk
    val isBusy = busyAction != null
    val pillShape = skinTokens.shapes.chip

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (availability.canPromote) {
            val activePromote = busyAction == "promote"
            val promoteMod = with(surfaceProvider) {
                Modifier
                    .alpha(if (isBusy && !activePromote) 0.45f else 1f)
                    .controlPillSurface(
                        tokens = skinTokens,
                        shape = pillShape,
                        active = true,
                        tint = primaryAccent,
                    )
                    .clickable(enabled = !isBusy) { onPromoteQueued(item) }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = promoteMod
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    tint = promoteInk,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = stringResource(if (activePromote) R.string.chat_queue_sending else R.string.chat_queue_send_now),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = promoteInk
                )
            }
        }
        if (availability.canEdit) {
            val activeEdit = busyAction == "edit"
            QueuedFullSheetActionPill(
                label = stringResource(if (activeEdit) R.string.chat_queue_recalling else R.string.chat_queue_action_recall_edit),
                textColor = inkMain,
                tokens = skinTokens,
                active = false,
                tint = primaryAccent,
                dimmed = isBusy && !activeEdit,
                enabled = !isBusy,
                onClick = { onEditQueued(item) }
            )
        }
        if (availability.canCancel) {
            val activeCancel = busyAction == "cancel"
            QueuedFullSheetActionPill(
                label = stringResource(if (activeCancel) R.string.chat_queue_cancelling else R.string.chat_queue_action_cancel),
                textColor = dangerInk,
                tokens = skinTokens,
                active = true,
                tint = dangerAccent,
                dimmed = isBusy && !activeCancel,
                enabled = !isBusy,
                onClick = { onCancelQueuedOnly(item) }
            )
        }
        if (availability.showPollReceipt || online) {
            Box(
                modifier = Modifier
                    .alpha(if (isBusy) 0.45f else 1f)
                    .clip(pillShape)
                    .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_queue_action_verify),
                    fontSize = 11.sp,
                    color = inkSub
                )
            }
        }
    }
}

@Composable
private fun QueuedFullSheetActionPill(
    label: String,
    textColor: Color,
    tokens: UiSkinTokens,
    active: Boolean,
    tint: Color,
    dimmed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val pillMod = with(surfaceProvider) {
        Modifier
            .alpha(if (dimmed) 0.45f else 1f)
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.chip,
                active = active,
                tint = tint,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    }
    Box(modifier = pillMod) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}
