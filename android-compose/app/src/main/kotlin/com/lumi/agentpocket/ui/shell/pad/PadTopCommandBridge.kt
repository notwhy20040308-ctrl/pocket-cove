package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun PadTopCommandBridge(
    activeSession: SessionProjection?,
    runProgressSlice: StateFlow<RunProgressSlice>,
    isSplitActive: Boolean,
    inspectorOpen: Boolean,
    railOnRight: Boolean,
    onOpenHomeHub: () -> Unit,
    onOpenTopology: () -> Unit,
    onOpenProgress: () -> Unit,
    onOpenOutline: () -> Unit,
    onToggleSplit: () -> Unit,
    onToggleInspector: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleRailSide: () -> Unit,
    onCollapseRail: () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val barBg = padShellPaneBackground(tokens = tokens, elevated = false)
    val homeLabel = stringResource(R.string.pad_cmd_home)
    val topoLabel = stringResource(R.string.pad_cmd_topology)
    val splitLabel = stringResource(if (isSplitActive) R.string.pad_cmd_split_active else R.string.pad_cmd_split)
    val settingsDesc = stringResource(R.string.pad_cmd_settings)
    if (!isSplitActive) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(barBg)
            .heightIn(min = 40.dp)
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Left cluster: [Home] + [Topology]
        PadCommandBridgePill(
            label = homeLabel,
            active = false,
            onClick = onOpenHomeHub,
        ) { tint ->
            Icon(
                imageVector = Icons.Rounded.Home,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }

        PadCommandBridgePill(
            label = topoLabel,
            active = false,
            onClick = onOpenTopology,
        ) { tint ->
            PadTopologyGraphGlyph(tint = tint, size = 16.dp)
        }

        Spacer(Modifier.weight(1f))

        // Right cluster: [Exit Split] + [Settings] (omit ambiguous shared Inspector button in split mode)
        PadCommandBridgePill(
            label = splitLabel,
            active = isSplitActive,
            onClick = onToggleSplit,
        ) { tint ->
            PadSplitPaneGlyph(tint = tint, size = 16.dp, active = isSplitActive)
        }

        val settingsMod = with(surfaceProvider) {
            Modifier.toolbarButtonSurface(tokens = tokens, active = false)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .clip(tokens.shapes.control)
                .semantics { contentDescription = settingsDesc }
                .clickable(role = Role.Button, onClick = onOpenSettings),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(tokens.shapes.control)
                    .then(settingsMod),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    tint = tokens.colors.inkPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun PadCommandBridgePill(
    label: String,
    active: Boolean,
    badgeCount: Int = 0,
    badgeDotColor: Color? = null,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val iconMod = with(surfaceProvider) {
        Modifier.toolbarButtonSurface(tokens = tokens, active = active)
    }
    val tint = if (active) tokens.colors.onAccent else tokens.colors.inkPrimary

    // Pure icon + long-press micro-tooltip (zero text labels so English/Chinese stay compact & uniform)
    ComposerMicroTooltipAnchor(
        tooltipText = label,
        paper = !tokens.capabilities.floatingChrome,
        night = tokens.night,
        palette = tokens.palette,
        clickEnabled = true,
        onClick = onClick,
        modifier = Modifier
            .size(38.dp)
            .semantics { contentDescription = label },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(tokens.shapes.control)
                .then(iconMod),
        ) {
            icon(tint)
            if (badgeDotColor != null && badgeCount <= 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(badgeDotColor),
                )
            }
        }
    }
}
