package com.lumi.agentpocket

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R

internal val LocalSessionPin = staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }

internal val sessionDirectoryOrder = compareByDescending<SessionProjection> { it.pinned }
    .thenByDescending { it.pinnedAt }
    .thenByDescending { it.timestampMs }
    .thenBy { it.id }

@Composable
internal fun SessionPinRow(
    session: SessionProjection, night: Boolean, palette: String, onOpen: () -> Unit,
    onArchive: (SessionProjection) -> Unit,
    modifier: Modifier, verticalAlignment: Alignment.Vertical, horizontalArrangement: Arrangement.Horizontal,
    content: @Composable RowScope.() -> Unit
) {
    val move = LocalGroupMove.current
    val canPin = LocalSessionPin.current != null && ("pin" in session.capabilities || session.pinPending)
    val haptics = LocalHapticFeedback.current
    var menu by remember(session.id) { mutableStateOf(false) }
    val longClickLabel = stringResource(R.string.home_cd_session_actions)
    Box {
        Row(Modifier.fillMaxWidth().combinedClickable(
            onClick = onOpen,
            onLongClickLabel = longClickLabel,
            onLongClick = if (canPin || session.canArchive || move != null) ({
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                menu = true
            }) else null
        ).then(modifier), horizontalArrangement, verticalAlignment, content)
        if (menu) {
            AdaptiveDropdownMenu(
                expanded = true,
                onDismissRequest = { menu = false },
                night = night,
                palette = palette
            ) {
                if (move != null) AdaptiveDropdownMenuItem(label = stringResource(R.string.groups_move), onClick = { menu = false; move(session.id) })
                SessionPinMenuItem(session) { menu = false }
                if (session.canArchive) SessionArchiveMenuItem {
                    menu = false
                    onArchive(session)
                }
            }
        }
    }
}

internal val SessionProjection.canArchive: Boolean get() = "archive" in capabilities

@Composable
internal fun SessionArchiveMenuItem(onClick: () -> Unit) {
    AdaptiveDropdownMenuItem(label = stringResource(R.string.home_action_archive_session), destructive = true,
        leadingIcon = { AdaptiveMenuIcons.Archive(it) }, onClick = onClick)
}

@Composable
internal fun SessionPinIcon(
    color: Color,
    description: String? = stringResource(R.string.home_cd_pinned),
    size: Dp = 15.dp
) {
    Icon(painterResource(R.drawable.ic_session_pin), description, Modifier.size(size), tint = color)
}

@Composable
internal fun SessionPinMenuItem(session: SessionProjection, dismiss: () -> Unit) {
    val change = LocalSessionPin.current ?: return
    if (!session.pinPending && "pin" !in session.capabilities) return
    AdaptiveDropdownMenuItem(
        label = stringResource(if (session.pinned) R.string.home_action_unpin else R.string.home_action_pin),
        enabled = !session.pinPending,
        leadingIcon = { SessionPinIcon(it, null) },
        onClick = {
            dismiss()
            change(session.id, !session.pinned)
        }
    )
}
