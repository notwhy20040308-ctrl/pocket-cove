package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
internal fun PairHostSheet(
    uri: String, vm: AgentPocketViewModel, state: AgentPocketUiState,
    onDismiss: () -> Unit, onPaired: () -> Unit,
) {
    var input by remember(uri) { mutableStateOf(uri) }
    val result = remember(input) { parseAgentPocketPairingUri(input) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember(uri) { mutableStateOf("") }
    var shortLabel by remember(uri) { mutableStateOf("") }
    var customAlias by remember(uri) { mutableStateOf("") }
    val tokens = rememberAdaptiveSheetTokens(state.nightMode, state.themePalette)

    AdaptiveThemeBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        night = state.nightMode,
        palette = state.themePalette
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.groups_pair), style = MaterialTheme.typography.titleLarge, color = tokens.inkMain)
            if (uri.isEmpty()) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(stringResource(R.string.groups_paste)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (result is PairingParseResult.Valid) {
                val pc = result.payload
                LaunchedEffect(pc.hostLabel) {
                    if (customAlias.isEmpty() && pc.hostLabel.isNotBlank()) customAlias = pc.hostLabel
                }
                Text(
                    text = listOf(pc.hostLabel, pc.lanBase, pc.tailscaleUrl, pc.relayBase, pc.publicBase)
                        .filter { it.isNotBlank() }
                        .joinToString("\n"),
                    color = tokens.inkSub,
                    fontSize = 12.5.sp
                )
                OutlinedTextField(
                    value = shortLabel,
                    onValueChange = { shortLabel = HostEntry.sanitizeShortLabel(it) },
                    label = { Text(stringResource(R.string.device_hub_pair_short_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customAlias,
                    onValueChange = { customAlias = HostEntry.sanitizeAlias(it) },
                    label = { Text(stringResource(R.string.device_hub_pair_alias_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.device_hub_pair_window_hint),
                    fontSize = 11.5.sp,
                    color = tokens.inkSub
                )
                Button(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                val enriched = pc.copy(hostLabel = customAlias.ifBlank { pc.hostLabel })
                                val pairedId = vm.pairHost(enriched)
                                if (shortLabel.isNotBlank() || customAlias.isNotBlank()) {
                                    vm.hosts.updateIdentity(pairedId, shortLabel, customAlias.ifBlank { pc.hostLabel })
                                }
                                onPaired()
                            } catch (e: Exception) {
                                error = e.localizedMessage.orEmpty()
                                saving = false
                            }
                        }
                    }
                ) { Text(stringResource(R.string.groups_confirm_pair)) }
            } else if (input.isNotEmpty()) {
                Text(stringResource(R.string.groups_bad_link), color = tokens.inkSub)
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.groups_cancel)) }
        }
    }
}
