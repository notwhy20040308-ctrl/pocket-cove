package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Authoritative predicate separating Portrait Pad / Phone / Narrow Split single-pane mode
 * from the independent Landscape Pad Command Workbench.
 */
internal fun isLandscapePadWorkbench(widthDp: Float, heightDp: Float): Boolean =
    widthDp >= 840f && widthDp > heightDp

internal enum class PadPaneSlot {
    PRIMARY,
    SECONDARY,
}

internal enum class PadOverlayModalKind {
    NONE,
    HOME_HUB,
    SESSION_SWITCHER,
    TOPOLOGY,
    INSPECTOR,
}

@Immutable
internal data class PadWorkbenchBridgeActions(
    val isLandscapePad: Boolean,
    val isSplitActive: Boolean,
    val paneSlot: PadPaneSlot = PadPaneSlot.PRIMARY,
    val onOpenHomeHub: () -> Unit,
    val onOpenTopology: (focusSessionId: String?) -> Unit,
    val onOpenSessionSwitcher: (PadPaneSlot) -> Unit,
    val onToggleSplit: () -> Unit,
    val onCloseSplitPane: (PadPaneSlot) -> Unit,
    val onOpenInspectorPopover: (PadInspectorTab) -> Unit,
    val onOpenOutline: () -> Unit = {},
    val onToggleInspector: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val inspectorOpen: Boolean = false,
    val hasInspectorAlert: Boolean = false,
)

internal val LocalPadWorkbenchBridge = staticCompositionLocalOf<PadWorkbenchBridgeActions?> { null }

/** The host supplies a session-scoped chat. The shell owns placement and pane focus. */
internal val LocalSecondaryChatContent =
    staticCompositionLocalOf<(@Composable (SessionProjection) -> Unit)?> { null }

internal val LocalChatPaneFocused = staticCompositionLocalOf { true }

/** Shell shortcuts reach only the mounted secondary session. Cleared when its pane leaves. */
internal class SecondaryPaneCommands {
    var displayed: SessionProjection? by mutableStateOf(null)
    var openInspector: ((PadInspectorTab) -> Unit)? = null
    var sendDraft: (() -> Unit)? = null
    var slashMenuOpen: (() -> Boolean)? = null
}

internal val LocalSecondaryPaneCommands = staticCompositionLocalOf<SecondaryPaneCommands?> { null }

/** Spare width outside the normal reading measure for per-reply attribution and tools. */
internal val LocalReplyMarginWidth = staticCompositionLocalOf { 0.dp }
