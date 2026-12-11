package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

// The host owns the hub return route and picker. Skins supply the composer slot.
internal val LocalHandoffDraftSlot = compositionLocalOf<@Composable (String) -> Unit> { {} }

internal data class HandoffColors(val fill: Color, val ink: Color, val action: Color)

internal fun handoffColors(tokens: UiSkinTokens): HandoffColors = HandoffColors(
    fill = if (tokens.capabilities.floatingChrome) {
        tokens.colors.modalBg.copy(alpha = if (tokens.night) 0.92f else 0.88f)
    } else {
        tokens.colors.cardBg
    },
    ink = tokens.colors.inkPrimary,
    action = if (tokens.capabilities.floatingChrome) tokens.colors.inkPrimary.copy(alpha = 0.86f) else tokens.colors.accent
)

internal fun handoffColors(paper: Boolean, night: Boolean, palette: String): HandoffColors =
    handoffColors(
        BuiltInSkinsBootstrap.resolveSkinTokens(
            editorialSurface = paper,
            night = night,
            palette = palette,
        )
    )

@Composable
internal fun HandoffDraftAccessory(
    state: AgentPocketUiState,
    sessionId: String,
    onMove: (PendingHandoffDraft, PocketModels.SessionItem) -> Unit,
    onUndo: (PendingHandoffDraft) -> Unit
) {
    val pending = state.handoffDrafts[sessionId] ?: return
    if (state.activeSession?.id != sessionId) return
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val colors = handoffColors(tokens)
    val enabled = sessionId !in state.sendingOperations && state.activeDraft.pendingOperationId == null
    var picking by rememberSaveable(pending.origin.hubKey, sessionId) { mutableStateOf(false) }
    val surfaceMod = with(provider) {
        Modifier.floatingOverlaySurface(
            tokens = tokens,
            tint = Color.Unspecified,
            shape = tokens.shapes.card,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .then(surfaceMod)
            .padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            SculptedStarburstIcon(
                tint = colors.action,
                modifier = Modifier.size(11.dp)
            )
            Text(
                text = stringResource(R.string.handoff_loaded_entry, pending.entryId),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = colors.ink
            )
        }
        HandoffAction(stringResource(R.string.handoff_switch_window), colors.action, enabled) { picking = true }
        Text("·", color = colors.action, fontSize = 11.sp)
        HandoffAction(stringResource(R.string.handoff_undo), colors.action, enabled) { onUndo(pending) }
    }
    if (picking && enabled) {
        HubCoordinatorPickerSheet(
            projectId = pending.projectId, sessions = state.sessions, currentBoundSessionId = sessionId,
            night = state.nightMode, palette = state.themePalette,
            onSelect = { target ->
                picking = false
                onMove(pending, target)
            },
            onDismiss = { picking = false }
        )
    }
}

@Composable
private fun HandoffAction(label: String, ink: Color, enabled: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 32.dp).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 12.sp, color = ink, maxLines = 1, softWrap = false)
    }
}
