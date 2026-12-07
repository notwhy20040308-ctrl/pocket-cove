package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

internal enum class WindowLayoutClass { Compact, Medium, Expanded }

internal fun classifyWindowWidth(widthDp: Float): WindowLayoutClass = when {
    widthDp >= 840f -> WindowLayoutClass.Expanded
    widthDp >= 600f -> WindowLayoutClass.Medium
    else -> WindowLayoutClass.Compact
}

internal fun isPadWorkbenchWindow(widthDp: Float, heightDp: Float): Boolean =
    isLandscapePadWorkbench(widthDp, heightDp)

internal val LocalWindowLayoutClass = compositionLocalOf { WindowLayoutClass.Compact }

internal enum class ShellDirectory { Hidden, Drawer, Pinned }
internal enum class ShellCenter { Home, Chat, Empty }
internal enum class ShellBack { DismissAuxiliary, CloseDirectory, Delegate }

internal data class WorkbenchPanePlan(
    val directory: ShellDirectory,
    val center: ShellCenter,
    val showAuxiliary: Boolean,
) {
    fun back(): ShellBack = when {
        showAuxiliary -> ShellBack.DismissAuxiliary
        directory == ShellDirectory.Drawer -> ShellBack.CloseDirectory
        else -> ShellBack.Delegate
    }
}

// The shell projects a host selection. Only an explicit user action can open or leave a session.
internal fun workbenchPanes(
    layout: WindowLayoutClass,
    hasSession: Boolean,
    drawerOpen: Boolean,
    auxiliaryOpen: Boolean,
): WorkbenchPanePlan {
    val directory = when (layout) {
        WindowLayoutClass.Compact -> ShellDirectory.Hidden
        WindowLayoutClass.Medium -> if (drawerOpen) ShellDirectory.Drawer else ShellDirectory.Hidden
        WindowLayoutClass.Expanded -> ShellDirectory.Pinned
    }
    val center = when {
        hasSession -> ShellCenter.Chat
        layout == WindowLayoutClass.Compact -> ShellCenter.Home
        else -> ShellCenter.Empty
    }
    return WorkbenchPanePlan(directory, center, layout == WindowLayoutClass.Expanded && auxiliaryOpen)
}

internal enum class ShellAuxiliaryKind { Reader, Inspector, Outline, Telemetry }

// Feature hosts keep their selection, callbacks and loading state. Expanded supplies the destination for the body.
internal interface ShellAuxiliaryDock {
    @Composable
    fun Present(kind: ShellAuxiliaryKind, onDismiss: () -> Unit, content: @Composable () -> Unit)
}

internal val LocalShellAuxiliaryDock = compositionLocalOf<ShellAuxiliaryDock?> { null }
