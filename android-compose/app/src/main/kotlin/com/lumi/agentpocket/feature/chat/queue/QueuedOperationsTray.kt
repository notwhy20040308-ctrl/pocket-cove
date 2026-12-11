package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Dedicated composer-docked Queued Messages tray (Antigravity Desktop style) for ISS-037 & ISS-091.
 * Renders cleanly in BOTH Paper Journal and Liquid Glass (Day/Night) with zero GlassProbe hits in Paper mode.
 */
@Composable
internal fun QueuedMessagesTray(
    items: List<QueuedOperationItem>,
    canCancelQueued: Boolean,
    supportsSteer: Boolean = false,
    busyOperations: Map<String, String> = emptyMap(),
    writable: Boolean,
    online: Boolean,
    night: Boolean,
    palette: String,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPollReceipt: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    val surfaceProvider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = night, palette = palette)
    val skinTokens = tokens
    val trayColors = resolveQueuedTrayColors(tokens, night)
    var expanded by remember { mutableStateOf(true) }
    var expandedItemId by remember { mutableStateOf<String?>(null) }
    var showFullSheet by remember { mutableStateOf(false) }

    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val warnAccent = skinTokens.colors.warn

    val cardMod = with(surfaceProvider) {
        modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .floatingOverlaySurface(
                tokens = skinTokens,
                tint = warnAccent,
                shape = skinTokens.shapes.card,
            )
    }

    Column(modifier = cardMod) {
        val headerDesc = stringResource(R.string.chat_queue_header_desc, items.size)
        val fullscreenDesc = stringResource(R.string.chat_queue_fullscreen_desc)
        val actionStrings = QueuedTrayActionStrings(
            checkReceiptDesc = stringResource(R.string.chat_queue_check_receipt_desc),
            promoteDesc = stringResource(R.string.chat_queue_promote_desc),
            editDesc = stringResource(R.string.chat_queue_edit_desc),
            cancelDesc = stringResource(R.string.chat_queue_cancel_desc),
            editActionLabel = stringResource(R.string.chat_queue_action_recall_edit)
        )

        // Collapsible Tray Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = headerDesc }
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(warnAccent)
            )
            Text(
                text = stringResource(R.string.chat_queue_title),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = inkMain
            )
            Box(
                modifier = Modifier
                    .clip(skinTokens.shapes.badge)
                    .background(warnAccent.copy(alpha = if (night) 0.24f else 0.14f))
                    .padding(horizontal = 5.5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = items.size.toString(),
                    fontSize = 10.sp,
                    fontFamily = skinTokens.typography.metaFont,
                    fontWeight = FontWeight.Bold,
                    color = warnAccent
                )
            }
            Text(
                text = stringResource(R.string.chat_queue_auto_send_hint),
                fontSize = 10.5.sp,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(skinTokens.shapes.control)
                    .background(warnAccent.copy(alpha = if (night) 0.22f else 0.13f))
                    .semantics { contentDescription = fullscreenDesc }
                    .clickable(role = Role.Button) { showFullSheet = true }
            ) {
                QueuedFullscreenIcon(tint = warnAccent)
            }
            Text(
                text = if (expanded) "▾" else "▸",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = inkSub
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 192.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                items.forEach { item ->
                    val isItemExpanded = expandedItemId == item.operationId
                    val availability = QueuedOperationsLogic.resolveItemActions(
                        item = item,
                        canCancelQueued = canCancelQueued,
                        supportsSteer = supportsSteer,
                        writable = writable,
                        online = online
                    )
                    QueuedTrayCompactItemRow(
                        item = item,
                        isItemExpanded = isItemExpanded,
                        availability = availability,
                        busyAction = busyOperations[item.operationId],
                        online = online,
                        night = night,
                        tokens = tokens,
                        trayColors = trayColors,
                        strings = actionStrings,
                        onToggleExpand = {
                            expandedItemId = if (isItemExpanded) null else item.operationId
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

    if (showFullSheet) {
        QueuedMessagesFullSheet(
            items = items,
            canCancelQueued = canCancelQueued,
            supportsSteer = supportsSteer,
            busyOperations = busyOperations,
            writable = writable,
            online = online,
            night = night,
            palette = palette,
            tokens = tokens,
            trayColors = trayColors,
            onPromoteQueued = onPromoteQueued,
            onEditQueued = { item ->
                showFullSheet = false
                onEditQueued(item)
            },
            onCancelQueuedOnly = onCancelQueuedOnly,
            onPollReceipt = onPollReceipt,
            onDismiss = { showFullSheet = false }
        )
    }
}

@Composable
private fun QueuedMessagesFullSheet(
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
    QueuedMessagesFullSheetContent(
        items = items,
        canCancelQueued = canCancelQueued,
        supportsSteer = supportsSteer,
        busyOperations = busyOperations,
        writable = writable,
        online = online,
        night = night,
        palette = palette,
        tokens = tokens,
        trayColors = trayColors,
        onPromoteQueued = onPromoteQueued,
        onEditQueued = onEditQueued,
        onCancelQueuedOnly = onCancelQueuedOnly,
        onPollReceipt = onPollReceipt,
        onDismiss = onDismiss
    )
}
