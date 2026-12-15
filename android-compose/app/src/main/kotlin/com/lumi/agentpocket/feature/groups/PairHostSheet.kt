package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val uiTokens = LocalUiSkinTokens.current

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
            Text(
                text = stringResource(R.string.groups_pair),
                fontSize = 20.sp,
                fontFamily = uiTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = uiTokens.colors.inkPrimary,
            )
            if (uri.isEmpty()) {
                PocketTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = stringResource(R.string.groups_paste),
                    isError = input.isNotEmpty() && result !is PairingParseResult.Valid,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (result is PairingParseResult.Valid) {
                val pc = result.payload
                var probedGatewayId by remember(pc) { mutableStateOf("") }
                val effectivePayload = remember(pc, probedGatewayId) {
                    if (pc.gatewayId.isNotBlank() || probedGatewayId.isBlank()) pc else pc.copy(gatewayId = probedGatewayId)
                }
                val known = remember(effectivePayload, vm.hostIndex.value) {
                    vm.hosts.findMatchingHost(effectivePayload, vm.hostIndex.value)
                }
                LaunchedEffect(pc) {
                    if (pc.gatewayId.isBlank() && known == null) {
                        val probed = withContext(Dispatchers.IO) { vm.probePairingGatewayId(pc) }
                        if (probed.isNotBlank()) probedGatewayId = probed
                    }
                }
                LaunchedEffect(pc.hostLabel, known?.hostId) {
                    if (known != null) {
                        if (shortLabel.isEmpty() && known.shortLabel.isNotBlank()) shortLabel = known.shortLabel
                        if (customAlias.isEmpty()) customAlias = known.alias.ifBlank { pc.hostLabel }
                    } else if (customAlias.isEmpty() && pc.hostLabel.isNotBlank()) {
                        customAlias = pc.hostLabel
                    }
                }
                Text(
                    text = listOf(pc.hostLabel, pc.lanBase, pc.tailscaleUrl, pc.relayBase, pc.publicBase)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString("\n"),
                    color = uiTokens.colors.inkSecondary,
                    fontSize = 12.5.sp
                )
                PocketTextField(
                    value = shortLabel,
                    onValueChange = { shortLabel = HostEntry.sanitizeShortLabel(it) },
                    label = stringResource(R.string.device_hub_pair_short_label),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                PocketTextField(
                    value = customAlias,
                    onValueChange = { customAlias = HostEntry.sanitizeAlias(it) },
                    label = stringResource(R.string.device_hub_pair_alias_label),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = if (known != null) {
                        stringResource(R.string.device_hub_pair_update_hint, known.displayTitle())
                    } else {
                        stringResource(R.string.device_hub_pair_window_hint)
                    },
                    fontSize = 11.5.sp,
                    color = if (known != null) uiTokens.colors.accent else uiTokens.colors.inkSecondary
                )
                PocketButton(
                    text = stringResource(if (known != null) R.string.groups_confirm_update else R.string.groups_confirm_pair),
                    tone = PocketButtonTone.PRIMARY,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                val enriched = effectivePayload.copy(hostLabel = customAlias.ifBlank { pc.hostLabel })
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
                )
            } else if (input.isNotEmpty()) {
                Text(stringResource(R.string.groups_bad_link), color = uiTokens.colors.inkSecondary)
            }
            if (error.isNotBlank()) Text(error, color = uiTokens.colors.danger)
            PocketButton(
                text = stringResource(R.string.groups_cancel),
                tone = PocketButtonTone.GHOST,
                enabled = !saving,
                onClick = onDismiss,
            )
        }
    }
}
