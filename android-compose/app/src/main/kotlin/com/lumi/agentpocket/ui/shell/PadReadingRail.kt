package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class PadRailDockState(
    val onRight: Boolean = false,
    val collapsed: Boolean = false,
) {
    fun toggleSide(): PadRailDockState = copy(onRight = !onRight)
    fun toggleCollapsed(): PadRailDockState = copy(collapsed = !collapsed)
}

internal const val PAD_BOTTOM_DOCK_MIN_WIDTH_DP = 760f
internal const val PAD_BOTTOM_DOCK_ISLAND_HEIGHT_DP = 44

/**
 * Pure deterministic visibility policy for the symmetrical landscape tablet wing islands.
 * Shown in single-pane landscape Pad mode when width allows a balanced centered header flanked
 * by both fixed-height (44dp) crystal icon islands.
 */
internal fun resolvePadBottomDockVisible(
    isLandscapePad: Boolean,
    isSplitActive: Boolean,
    imeVisible: Boolean,
    availableWidthDp: Float,
): Boolean = isLandscapePad && !isSplitActive && !imeVisible && availableWidthDp >= PAD_BOTTOM_DOCK_MIN_WIDTH_DP

internal fun resolvePadRailProgressLabel(
    isRunning: Boolean,
    elapsedCompact: String?,
    defaultLabel: String,
): String = if (isRunning && !elapsedCompact.isNullOrBlank()) elapsedCompact else defaultLabel

/**
 * Left wing of the Top Symmetrical Crystal Dock (fixed 44dp height, never shifts when composer grows):
 * Houses 4 pure-icon navigation triggers (`主页` · `大纲` · `拓扑` · `分屏`) with long-press micro-tooltips.
 */
@Composable
internal fun PadBottomDockLeftIsland(
    onHome: () -> Unit,
    onOutline: () -> Unit,
    onTopology: () -> Unit,
    onSplit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val islandShape = if (tokens.capabilities.floatingChrome) tokens.shapes.island else RoundedCornerShape(14.dp)
    val islandSurface = with(provider) {
        Modifier.floatingOverlaySurface(
            tokens = tokens,
            tint = Color.Unspecified,
            shape = islandShape,
        )
    }

    Row(
        modifier = modifier
            .height(PAD_BOTTOM_DOCK_ISLAND_HEIGHT_DP.dp)
            .then(islandSurface)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        PadBottomDockActionButton(
            label = stringResource(R.string.pad_cmd_home),
            onClick = onHome,
        ) { tint ->
            Icon(Icons.Rounded.Home, null, tint = tint, modifier = Modifier.size(17.dp))
        }
        PadBottomDockActionButton(
            label = stringResource(R.string.pad_shell_dock_tab_outline),
            onClick = onOutline,
        ) { tint ->
            PadInspectorTabGlyph(PadInspectorTab.OUTLINE, tint, size = 16.dp)
        }
        PadBottomDockActionButton(
            label = stringResource(R.string.pad_cmd_topology),
            onClick = onTopology,
        ) { tint ->
            PadTopologyGraphGlyph(tint = tint, size = 16.5.dp)
        }
        PadBottomDockActionButton(
            label = stringResource(R.string.pad_cmd_split),
            onClick = onSplit,
        ) { tint ->
            PadSplitPaneGlyph(tint = tint, size = 16.5.dp, active = false)
        }
    }
}

/**
 * Right wing of the Top Symmetrical Crystal Dock (fixed 44dp height, clean 3-icon rhythm):
 * Houses `面板` (with live dot) plus trailing actions (`纯净阅读` · `更多`).
 * Settings lives inside the `更多` overflow menu (avoiding duplicate Settings triggers, ISS-352).
 */
@Composable
internal fun PadBottomDockRightIsland(
    inspectorOpen: Boolean,
    hasAlert: Boolean,
    onInspector: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
    trailingSlot: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val islandShape = if (tokens.capabilities.floatingChrome) tokens.shapes.island else RoundedCornerShape(14.dp)
    val islandSurface = with(provider) {
        Modifier.floatingOverlaySurface(
            tokens = tokens,
            tint = Color.Unspecified,
            shape = islandShape,
        )
    }

    Row(
        modifier = modifier
            .height(PAD_BOTTOM_DOCK_ISLAND_HEIGHT_DP.dp)
            .then(islandSurface)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        PadBottomDockActionButton(
            label = stringResource(R.string.pad_cmd_inspector),
            selected = inspectorOpen,
            showAlertDot = hasAlert,
            onClick = onInspector,
        ) { tint ->
            PadInspectorDrawerGlyph(tint = tint, size = 17.dp)
        }
        if (trailingSlot != null) {
            trailingSlot()
        }
    }
}

@Composable
private fun PadBottomDockActionButton(
    label: String,
    selected: Boolean = false,
    showAlertDot: Boolean = false,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val bgColor = if (selected) {
        tokens.colors.accent.copy(alpha = if (tokens.night) 0.26f else 0.16f)
    } else {
        Color.Transparent
    }
    val iconTint = if (selected) tokens.colors.accent else tokens.colors.inkPrimary

    ComposerMicroTooltipAnchor(
        tooltipText = label,
        paper = !tokens.capabilities.floatingChrome,
        night = tokens.night,
        palette = tokens.palette,
        clickEnabled = true,
        onClick = onClick,
        modifier = Modifier
            .size(36.dp)
            .semantics { contentDescription = label },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(bgColor),
        ) {
            icon(iconTint)
            if (showAlertDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-4).dp, y = 4.dp)
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(tokens.colors.runningAccent),
                )
            }
        }
    }
}

/** Observe the initial down even when a nested editor or scrollable consumes the gesture. */
internal fun Modifier.trackPaneFocus(split: Boolean, onFocus: () -> Unit): Modifier =
    if (!split) this else onFocusChanged { if (it.hasFocus) onFocus() }.focusGroup()
        .pointerInput(onFocus) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                onFocus()
            }
        }
