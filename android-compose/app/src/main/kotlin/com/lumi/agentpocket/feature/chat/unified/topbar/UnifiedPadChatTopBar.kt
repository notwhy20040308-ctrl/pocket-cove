package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.chrome.PocketFloatingIsland
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Landscape Pad top bar row (ISS-352):
 * - Single-pane floating mode pairs an elastic session title (`min = 120.dp, max = 340.dp`) with
 *   the inline telemetry capsule inside the centered floating island.
 * - Split-pane or docked editorial mode keeps a compact full-width single-row strip with trailing actions.
 */
@Composable
internal fun UnifiedPadChatTopBarContent(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    tokens: PocketSkinTokens,
    isPadSplitPane: Boolean,
    padBridge: PadWorkbenchBridgeActions?,
    hasModelSettings: Boolean,
    subagents: SubagentCounts,
    openPermissions: (() -> Unit)?,
    onOpenSubagentDashboard: () -> Unit,
    onOpenModelPanel: () -> Unit,
    trailingActions: @Composable () -> Unit,
) {
    val compactIsland = !isPadSplitPane && tokens.floatingChrome
    Row(
        modifier = if (compactIsland) Modifier else Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactIsland) 10.dp else 8.dp),
    ) {
        if (!isPadSplitPane) {
            Row(
                modifier = Modifier
                    .then(
                        if (compactIsland) {
                            Modifier.weight(1f, fill = false).widthIn(min = 120.dp, max = 340.dp)
                        } else {
                            Modifier.widthIn(max = 220.dp)
                        },
                    )
                    .clickable(role = Role.Button) { padBridge?.onOpenSessionSwitcher?.invoke(PadPaneSlot.PRIMARY) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PocketRoleTile(session.agent, 18.dp, tokens.night)
                Text(
                    text = localizedChatTopBarTitle(session),
                    color = tokens.inkPrimary,
                    fontFamily = tokens.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (compactIsland) {
                UnifiedTelemetryVerticalRule(tokens = tokens)
            }
        }
        Box(modifier = if (compactIsland) Modifier else Modifier.weight(1f)) {
            UnifiedTelemetryStrip(
                state = state,
                session = session,
                hasModelSettings = hasModelSettings,
                subagents = subagents,
                pillHeight = 28.dp,
                isLandscapePad = true,
                compactPadIsland = compactIsland,
                onOpenSubagents = onOpenSubagentDashboard,
                onOpenModelPanel = onOpenModelPanel,
                onOpenContextPanel = {
                    padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.TELEMETRY)
                },
                onOpenPermissions = openPermissions,
                onOpenGoalStatus = {
                    padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.GOAL)
                },
                onOpenScheduledTasks = {
                    continuity.showScheduledTasksSheet.value = true
                },
            )
        }
        if (!compactIsland || padBridge == null) {
            trailingActions()
        }
    }
}

/**
 * Symmetrical Landscape Pad Three-Island Top Dock (ISS-352):
 * `[Left 4-icon Wing]  <-- space -->  [Centered Session + Telemetry Island]  <-- space -->  [Right 3-icon Wing]`
 * Reuses `:core:ui-components` [PocketFloatingIsland] for the centered island and keeps right-wing
 * actions cleanly ordered (`面板 · 纯净阅读 · •••`) without duplicating the Settings gear.
 */
@Composable
internal fun UnifiedPadThreeIslandTopDock(
    sessionId: String,
    padBridge: PadWorkbenchBridgeActions,
    tokens: PocketSkinTokens,
    provider: PocketSurfaceProvider,
    trailingActions: @Composable () -> Unit,
    centerContent: @Composable ColumnScope.() -> Unit,
) {
    val activeUiProvider = LocalUiSurfaceProvider.current
    val activeUiTokens = LocalUiSkinTokens.current
    val bridgedProvider = if (activeUiProvider.skinId == provider.skinId) {
        activeUiProvider
    } else {
        rememberUiSurfaceProviderAdapter(provider)
    }
    val bridgedTokens = if (activeUiTokens.skinId == tokens.skinId &&
        activeUiTokens.night == tokens.night &&
        activeUiTokens.palette == tokens.palette
    ) {
        activeUiTokens
    } else {
        remember(tokens) { tokens.toUiSkinTokens() }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PadBottomDockLeftIsland(
            onHome = padBridge.onOpenHomeHub,
            onOutline = padBridge.onOpenOutline,
            onTopology = { padBridge.onOpenTopology(sessionId) },
            onSplit = padBridge.onToggleSplit,
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(
                LocalUiSurfaceProvider provides bridgedProvider,
                LocalUiSkinTokens provides bridgedTokens,
            ) {
                PocketFloatingIsland(
                    modifier = Modifier.heightIn(min = PAD_BOTTOM_DOCK_ISLAND_HEIGHT_DP.dp),
                    focused = false,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        content = centerContent,
                    )
                }
            }
        }
        PadBottomDockRightIsland(
            inspectorOpen = padBridge.inspectorOpen,
            hasAlert = padBridge.hasInspectorAlert,
            onInspector = padBridge.onToggleInspector,
            onSettings = padBridge.onOpenSettings,
            trailingSlot = {
                Spacer(Modifier.width(2.dp))
                trailingActions()
            },
        )
    }
}
