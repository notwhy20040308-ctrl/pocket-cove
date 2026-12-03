package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

@Immutable
internal data class HostHubController(
    val wired: Boolean = false,
    val index: HostIndex = HostIndex(HostIndex.DEFAULT, listOf(HostEntry(HostIndex.DEFAULT, "", slotNumber = 1))),
    val onOpenDeviceHub: () -> Unit = {},
    val onQuickSwitchHost: () -> Unit = {},
    val onSelectHost: (String) -> Unit = {},
    val onUpdateIdentity: (hostId: String, shortLabel: String, alias: String) -> Unit = { _, _, _ -> },
    val onToggleLiveWatch: (hostId: String, enabled: Boolean) -> Unit = { _, _ -> },
    val onUpdateSyncWindows: (hostId: String, hotDays: Int, warmDays: Int) -> Unit = { _, _, _ -> },
    val onRemoveHost: (hostId: String) -> Unit = {},
    val onOpenScanPair: () -> Unit = {},
    val onOpenDiagnostics: () -> Unit = {},
    val onOpenConnectionSettings: () -> Unit = {},
)

internal val LocalHostHubController = staticCompositionLocalOf { HostHubController() }
