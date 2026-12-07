package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

internal enum class PadShortcutAction {
    SEND_DRAFT,
    FOCUS_SEARCH,
    NEW_SESSION,
    TOGGLE_LEFT_RAIL,
    TOGGLE_RIGHT_DOCK,
    SELECT_DOCK_TAB_1,
    SELECT_DOCK_TAB_2,
    SELECT_DOCK_TAB_3,
    SELECT_DOCK_TAB_4,
    SELECT_DOCK_TAB_5,
    SELECT_DOCK_TAB_6,
    OPEN_SETTINGS,
    PREV_SESSION,
    NEXT_SESSION,
    ESCAPE,
}

internal fun PadShortcutAction.toInspectorTab(): PadInspectorTab? = when (this) {
    PadShortcutAction.SELECT_DOCK_TAB_1 -> PadInspectorTab.GOAL
    PadShortcutAction.SELECT_DOCK_TAB_2 -> PadInspectorTab.PROGRESS
    PadShortcutAction.SELECT_DOCK_TAB_3 -> PadInspectorTab.SUBAGENTS
    PadShortcutAction.SELECT_DOCK_TAB_4 -> PadInspectorTab.READER
    PadShortcutAction.SELECT_DOCK_TAB_5 -> PadInspectorTab.TELEMETRY
    PadShortcutAction.SELECT_DOCK_TAB_6 -> PadInspectorTab.OUTLINE
    else -> null
}

internal fun resolvePadShortcutAction(
    key: Key,
    isCtrlOrMeta: Boolean,
    isAlt: Boolean,
    isShift: Boolean,
    slashMenuOpen: Boolean,
): PadShortcutAction? {
    if (slashMenuOpen && (
            key == Key.DirectionUp ||
                key == Key.DirectionDown ||
                key == Key.Enter ||
                key == Key.NumPadEnter ||
                key == Key.Escape
            )
    ) {
        return null
    }

    if (isCtrlOrMeta && !isAlt && !isShift) {
        return when (key) {
            Key.Enter, Key.NumPadEnter -> PadShortcutAction.SEND_DRAFT
            Key.K -> PadShortcutAction.FOCUS_SEARCH
            Key.N -> PadShortcutAction.NEW_SESSION
            Key.B -> PadShortcutAction.TOGGLE_LEFT_RAIL
            Key.Backslash -> PadShortcutAction.TOGGLE_RIGHT_DOCK
            Key.One, Key.NumPad1 -> PadShortcutAction.SELECT_DOCK_TAB_1
            Key.Two, Key.NumPad2 -> PadShortcutAction.SELECT_DOCK_TAB_2
            Key.Three, Key.NumPad3 -> PadShortcutAction.SELECT_DOCK_TAB_3
            Key.Four, Key.NumPad4 -> PadShortcutAction.SELECT_DOCK_TAB_4
            Key.Five, Key.NumPad5 -> PadShortcutAction.SELECT_DOCK_TAB_5
            Key.Six, Key.NumPad6 -> PadShortcutAction.SELECT_DOCK_TAB_6
            Key.Comma -> PadShortcutAction.OPEN_SETTINGS
            else -> null
        }
    }

    if (isAlt && !isCtrlOrMeta && !isShift) {
        return when (key) {
            Key.DirectionUp -> PadShortcutAction.PREV_SESSION
            Key.DirectionDown -> PadShortcutAction.NEXT_SESSION
            else -> null
        }
    }

    if (!isCtrlOrMeta && !isAlt && !isShift && key == Key.Escape) {
        return PadShortcutAction.ESCAPE
    }

    return null
}

internal fun Modifier.padKeyboardShortcuts(
    slashMenuOpen: () -> Boolean,
    onAction: (PadShortcutAction) -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val action = resolvePadShortcutAction(
        key = event.key,
        isCtrlOrMeta = event.isCtrlPressed || event.isMetaPressed,
        isAlt = event.isAltPressed,
        isShift = event.isShiftPressed,
        slashMenuOpen = slashMenuOpen(),
    ) ?: return@onPreviewKeyEvent false
    onAction(action)
    true
}
