package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun QueuedMessagesFullSheetContent(
    items: List<QueuedOperationItem>,
    canCancelQueued: Boolean,
    supportsSteer: Boolean,
    busyOperations: Map<String, String>,
    writable: Boolean,
    online: Boolean,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    trayColors: QueuedTrayColors,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit,
    onDismiss: () -> Unit
) {
    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty()) onDismiss()
    }
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val clipboard = LocalClipboardManager.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val primaryAccent = skinTokens.colors.accent
    val (warnAccent, _, dangerAccent, dangerInk) = trayColors

    var copiedId by remember { mutableStateOf<String?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1_100L)
            copiedId = null
        }
    }

    val cancelableItems = remember(items, canCancelQueued, supportsSteer, writable, online, busyOperations) {
        items.filter { item ->
            busyOperations[item.operationId] == null &&
                QueuedOperationsLogic.resolveItemActions(
                    item = item,
                    canCancelQueued = canCancelQueued,
                    supportsSteer = supportsSteer,
                    writable = writable,
                    online = online
                ).canCancel
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = skinTokens.shapes.sheetTopCorner,
        peekFraction = 0.92f,
        fullBleedTop = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(warnAccent)
                )
                Text(
                    text = stringResource(R.string.chat_queue_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                Box(
                    modifier = Modifier
                        .clip(skinTokens.shapes.badge)
                        .background(skinTokens.colors.softTint(warnAccent, strong = true))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = items.size.toString(),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = warnAccent
                    )
                }
                Spacer(Modifier.weight(1f))
                if (cancelableItems.size >= 2 && !confirmClearAll) {
                    val cancelAllDesc = stringResource(R.string.chat_queue_cancel_all_desc)
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = dangerAccent,
                                selected = false,
                                shape = skinTokens.shapes.chip,
                            )
                        }
                            .semantics { contentDescription = cancelAllDesc }
                            .clickable { confirmClearAll = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_queue_cancel_all),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = dangerInk
                        )
                    }
                }
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            if (confirmClearAll && cancelableItems.isNotEmpty()) {
                val barShape = skinTokens.shapes.card
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(barShape)
                        .background(skinTokens.colors.softTint(dangerAccent))
                        .border(0.8.dp, dangerAccent.copy(alpha = 0.42f), barShape)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_queue_cancel_all_confirm_prompt, cancelableItems.size),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = stringResource(R.string.common_cancel),
                        fontSize = 12.sp,
                        color = inkSub,
                        modifier = Modifier
                            .clickable { confirmClearAll = false }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                    Text(
                        text = stringResource(R.string.chat_queue_confirm_cancel),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = dangerInk,
                        modifier = Modifier
                            .clickable {
                                confirmClearAll = false
                                cancelableItems.forEach(onCancelQueuedOnly)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = stringResource(R.string.chat_queue_sheet_subtitle),
                fontSize = 12.sp,
                color = inkSub
            )

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 18.dp)
            ) {
                items(items, key = { it.operationId }) { item ->
                    val availability = QueuedOperationsLogic.resolveItemActions(
                        item = item,
                        canCancelQueued = canCancelQueued,
                        supportsSteer = supportsSteer,
                        writable = writable,
                        online = online
                    )
                    QueuedFullSheetItemCard(
                        item = item,
                        availability = availability,
                        busyAction = busyOperations[item.operationId],
                        isCopied = copiedId == item.operationId,
                        online = online,
                        night = night,
                        tokens = tokens,
                        trayColors = trayColors,
                        primaryAccent = primaryAccent,
                        onCopy = {
                            runCatching {
                                clipboard.setText(AnnotatedString(item.text))
                                copiedId = item.operationId
                            }
                        },
                        onPromoteQueued = onPromoteQueued,
                        onEditQueued = onEditQueued,
                        onCancelQueuedOnly = onCancelQueuedOnly,
                        onPollReceipt = onPollReceipt
                    )
                }
            }
        }
    }
}

@Composable
private fun QueuedFullSheetItemCard(
    item: QueuedOperationItem,
    availability: QueuedItemActionAvailability,
    busyAction: String?,
    isCopied: Boolean,
    online: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    trayColors: QueuedTrayColors,
    primaryAccent: Color,
    onCopy: () -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit
) {
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val warnAccent = trayColors.warnAccent
    val ref = item.displayRef()
    val itemMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = skinTokens,
                elevated = false,
                accentEdge = warnAccent,
                shape = skinTokens.shapes.card,
                note = true,
            )
    }.padding(12.dp)

    Column(
        modifier = itemMod,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (ref.isNotBlank()) {
                Text(
                    text = ref,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = warnAccent
                )
            }
            Text(
                text = item.localizedWaitReasonLabel(),
                fontSize = 11.sp,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (item.text.isNotBlank()) {
                Text(
                    text = stringResource(if (isCopied) R.string.common_copied else R.string.common_copy),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryAccent,
                    modifier = Modifier
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }

        Text(
            text = item.text.ifBlank { stringResource(R.string.chat_queue_waiting_ellipsis) },
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            color = inkMain,
            modifier = Modifier.fillMaxWidth()
        )

        if (item.textTruncated) {
            Text(
                text = stringResource(R.string.chat_queue_truncated_preview),
                fontSize = 11.sp,
                color = inkSub
            )
        }

        if (availability.hasPrimaryActions) {
            QueuedFullSheetActionRow(
                item = item,
                availability = availability,
                busyAction = busyAction,
                online = online,
                night = night,
                tokens = tokens,
                trayColors = trayColors,
                onPromoteQueued = onPromoteQueued,
                onEditQueued = onEditQueued,
                onCancelQueuedOnly = onCancelQueuedOnly,
                onPollReceipt = onPollReceipt
            )
        }
    }
}
