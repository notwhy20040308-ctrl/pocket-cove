package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenu
import com.lumi.agentpocket.ui.components.controls.PocketDropdownMenuItem
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CollaborationCard(index: HostIndex, ink: Color, sub: Color, accent: Color, card: Color) {
    val hosts = index.hosts.filter { it.gatewayId.isNotBlank() }
        .groupBy { it.gatewayId.lowercase() }.values.mapNotNull { it.singleOrNull() }
    if (hosts.size < 2) return
    val ids = hosts.map { it.gatewayId }
    var fromId by remember(ids, index.active) {
        mutableStateOf((hosts.find { it.hostId == index.active } ?: hosts.first()).gatewayId)
    }
    var toId by remember(ids, index.active) { mutableStateOf(ids.first { it != fromId }) }
    val from = hosts.first { it.gatewayId == fromId }
    val to = hosts.first { it.gatewayId == toId }
    val context = LocalContext.current.applicationContext
    val shape = LocalUiSkinTokens.current.shapes.card
    key(from.hostId, fromId, to.hostId, toId) {
        var action by remember { mutableStateOf<LinkAction?>(LinkAction.Inspect) }
        var result by remember { mutableStateOf<LinkResult?>(null) }
        var error by remember { mutableIntStateOf(0) }
        val idle = action == null
        LaunchedEffect(action) {
            val command = action ?: return@LaunchedEffect
            error = 0
            try {
                result = withContext(Dispatchers.IO) { updateCollaboration(context, from, to, command) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PocketHttp.ApiError) {
                error = when {
                    e.status == 404 || e.status == 405 -> R.string.pc_link_upgrade
                    e.code == "MANUAL_PAIRING" -> R.string.pc_link_manual
                    e.code == "PEER_UNREACHABLE" -> R.string.pc_link_route
                    else -> R.string.pc_link_failed
                }
            } catch (_: Exception) {
                error = R.string.pc_link_failed
            } finally {
                action = null
            }
        }
        Column(Modifier.fillMaxWidth().background(card, shape).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(stringResource(R.string.pc_link_title), fontWeight = FontWeight.SemiBold, color = ink)
            Row(verticalAlignment = Alignment.CenterVertically) {
                DeviceChoice(from, hosts, idle, accent, Modifier.weight(1f)) {
                    if (it == toId) toId = fromId
                    fromId = it
                }
                Text("→", color = sub)
                DeviceChoice(to, hosts, idle, accent, Modifier.weight(1f)) {
                    if (it == fromId) fromId = toId
                    toId = it
                }
            }
            Text(stringResource(R.string.pc_link_scope, from.displayTitle(), to.displayTitle()),
                color = sub, fontSize = 13.sp)
            val label = when {
                !idle -> R.string.pc_link_checking
                error != 0 -> error
                result == LinkResult.Available -> R.string.pc_link_ready
                result == LinkResult.Incomplete -> R.string.pc_link_partial
                result == LinkResult.Revoked -> R.string.pc_link_revoked
                result == LinkResult.CleanupPending -> R.string.pc_link_cleanup
                else -> R.string.pc_link_off
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(label), color = ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (idle) {
                    if (result == LinkResult.Available || result == LinkResult.Incomplete || result == LinkResult.CleanupPending) {
                        PocketButton(stringResource(R.string.pc_link_revoke),
                            { action = LinkAction.Revoke }, tone = PocketButtonTone.GHOST, compact = true, accentColor = accent)
                    }
                    if (result != LinkResult.Available || error != 0) {
                        PocketButton(stringResource(if (error != 0) R.string.pc_link_retry else R.string.pc_link_allow),
                            { action = if (error != 0) LinkAction.Inspect else LinkAction.Allow }, tone = PocketButtonTone.GHOST, compact = true, accentColor = accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceChoice(
    selected: HostEntry, hosts: List<HostEntry>, enabled: Boolean, accent: Color, modifier: Modifier, select: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        PocketButton(selected.displayTitle() + " ▾", { open = true }, enabled = enabled,
            tone = PocketButtonTone.GHOST, compact = true, accentColor = accent)
        PocketDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            hosts.forEach { host ->
                PocketDropdownMenuItem(
                    text = host.displayTitle() + " · #" + host.slotNumber, selected = selected.hostId == host.hostId,
                    onClick = { open = false; select(host.gatewayId) },
                )
            }
        }
    }
}
