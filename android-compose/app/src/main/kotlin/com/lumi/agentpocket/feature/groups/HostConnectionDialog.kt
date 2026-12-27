package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalPairingImport = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun HostConnectionDialog(
    onPair: (String) -> Unit,
    store: PocketStore, appUpdate: AppUpdater.AppUpdateUiState, connection: ConnectionProjection,
    onSave: (String, String, String, String, String, String, String) -> Unit,
    onProbe: ((ConnectionProbe) -> Unit) -> Unit, onDismiss: () -> Unit, embedded: Boolean = false,
) {
    CompositionLocalProvider(LocalPairingImport provides onPair) {
        ConnectionDialog(store, appUpdate, connection, onSave, onProbe, onDismiss, embedded)
    }
}
