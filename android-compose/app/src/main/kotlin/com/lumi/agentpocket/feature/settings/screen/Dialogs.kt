@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun dialogFieldColors(tokens: UiSkinTokens): TextFieldColors =
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = tokens.colors.accent,
        unfocusedBorderColor = tokens.colors.divider,
        focusedContainerColor = tokens.colors.insetBg,
        unfocusedContainerColor = tokens.colors.insetBg,
        focusedTextColor = tokens.colors.inkPrimary,
        unfocusedTextColor = tokens.colors.inkPrimary,
        focusedLabelColor = tokens.colors.accent,
        unfocusedLabelColor = tokens.colors.inkSecondary,
        cursorColor = tokens.colors.accent
    )

@Composable
internal fun DialogChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    tokens: UiSkinTokens,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    onClick: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = tokens
    val chipMod = with(provider) {
        Modifier.chipSurface(
            tokens = skinTokens,
            tint = skinTokens.colors.accent,
            selected = selected,
        )
    }
    Box(
        modifier = chipMod
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = when {
                !enabled -> skinTokens.colors.inkSecondary.copy(alpha = 0.45f)
                selected -> skinTokens.colors.accent
                else -> skinTokens.colors.inkPrimary
            },
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun TelemetryDialog(
    state: AgentPocketUiState,
    store: PocketStore,
    onFetchMetrics: ((String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    embedded: Boolean = false,
    dockInChat: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val loadingMetricsText = stringResource(R.string.dialog_telemetry_loading)
    var gwMetrics by remember(loadingMetricsText) { mutableStateOf(loadingMetricsText) }
    var livePing by remember { mutableStateOf<PocketHttp.PingResult?>(null) }
    var pinging by remember { mutableStateOf(true) }

    fun runLivePing() {
        pinging = true
        scope.launch {
            livePing = withContext(Dispatchers.IO) { PocketHttp.pingActiveEndpoint(ctx, store) }
            pinging = false
        }
    }

    LaunchedEffect(Unit) {
        runLivePing()
        onFetchMetrics { gwMetrics = it }
    }

    val ep = PocketHttp.activeEndpoint(ctx, store)
    val routeKind = livePing?.routeKind?.takeIf { it.isNotBlank() } ?: PocketHttp.displayRouteKind(ep, store)
    val lanBypassedOverVpn = routeKind == "lan" && PocketHttp.isActiveLanBypassedOverVpn(ctx, store)
    val routeDisplay = when (routeKind) {
        "lan" -> if (lanBypassedOverVpn) {
            stringResource(R.string.dialog_telemetry_route_lan_bypass)
        } else {
            stringResource(R.string.dialog_telemetry_route_lan)
        }
        "tailscale" -> stringResource(R.string.dialog_telemetry_route_tailscale)
        "direct_mtls" -> stringResource(R.string.dialog_telemetry_route_mtls)
        "relay" -> stringResource(R.string.dialog_telemetry_route_relay)
        else -> stringResource(R.string.dialog_telemetry_not_configured)
    }
    val endpointHost = remember(livePing?.baseUrl, ep?.baseUrl) {
        val raw = livePing?.baseUrl?.takeIf { it.isNotBlank() } ?: ep?.baseUrl.orEmpty()
        runCatching { java.net.URI.create(raw).authority ?: raw }.getOrDefault(raw)
    }
    val night = state.nightMode
    val tokens = rememberUiSkinTokens(night, state.themePalette)
    val sectionColor = tokens.colors.accent
    val bodyInk = tokens.colors.inkPrimary
    val subInk = tokens.colors.inkSecondary

    val rttValue = livePing?.rttMs?.takeIf { it > 0 } ?: PocketHttp.effectiveNetworkRttMs()
    val rttText = when {
        pinging && livePing == null -> stringResource(R.string.dialog_telemetry_pinging)
        livePing != null && !livePing!!.ok -> stringResource(R.string.dialog_telemetry_unreachable, livePing!!.error)
        rttValue > 0 -> "$rttValue ms"
        else -> stringResource(R.string.dialog_telemetry_rtt_pending)
    }
    val telemetry = state.lastTelemetry
    val hasStreamSamples = telemetry != null &&
        (telemetry.optLong("ttfbMs", 0L) > 0L || telemetry.optDouble("charsPerSec", 0.0) > 0.01)

    val routeLine = stringResource(
        R.string.dialog_telemetry_live_route,
        if (endpointHost.isNotBlank()) "$routeDisplay · $endpointHost" else routeDisplay
    )
    val rttLine = stringResource(R.string.dialog_telemetry_live_rtt, rttText)
    val versionLine = livePing?.gatewayVersion?.takeIf { it.isNotBlank() }?.let {
        stringResource(R.string.dialog_telemetry_live_version, it)
    }
    val sseLine = stringResource(R.string.dialog_telemetry_live_sse, PocketStreamClient.sseReconnects.get())
    val remoteMetricsHint = stringResource(R.string.dialog_telemetry_remote_metrics_hint, routeDisplay)
    val repingLabel = stringResource(if (pinging) R.string.dialog_telemetry_pinging else R.string.dialog_telemetry_reping)

    val scroll = rememberScrollState()
    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier.verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.dialog_telemetry_channel_storage), fontWeight = FontWeight.Bold, color = sectionColor)
            val statusLines = listOfNotNull(routeLine, rttLine, versionLine, sseLine).joinToString("\n")
            Text(text = statusLines, fontSize = 12.5.sp, color = bodyInk, lineHeight = 19.sp)

            val streamTelemetry = telemetry?.takeIf { hasStreamSamples }
            if (streamTelemetry != null) {
                Text(stringResource(R.string.dialog_telemetry_stream_section), fontWeight = FontWeight.Bold, color = sectionColor)
                Text(
                    text = stringResource(
                        R.string.dialog_telemetry_stream_summary,
                        streamTelemetry.optLong("ttfbMs", 0),
                        streamTelemetry.optDouble("charsPerSec", 0.0),
                        streamTelemetry.optDouble("chunkRateHz", 0.0),
                        streamTelemetry.optInt("coalesceMs", 180),
                        streamTelemetry.optInt("queueDepth", 0),
                        streamTelemetry.optInt("droppedChunks", 0)
                    ),
                    fontSize = 12.5.sp,
                    color = bodyInk
                )
            }

            Text(stringResource(R.string.dialog_telemetry_pc_metrics), fontWeight = FontWeight.Bold, color = sectionColor)
            val metricsDisplay = if (routeKind in setOf("tailscale", "relay") &&
                (gwMetrics.contains("404") || gwMetrics.contains("PRIVATE_ROUTE") || gwMetrics.contains("RELAY_ROUTE") || gwMetrics != loadingMetricsText && !gwMetrics.contains("uptime", ignoreCase = true))
            ) {
                remoteMetricsHint
            } else {
                gwMetrics
            }
            Text(metricsDisplay, fontSize = 12.5.sp, color = subInk, lineHeight = 18.sp)
        }
    }
    if (embedded) {
        Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp)) { content() }
        return
    }
    val refreshButton: @Composable () -> Unit = {
        TextButton(
            onClick = { runLivePing(); onFetchMetrics { gwMetrics = it } },
            enabled = !pinging,
            colors = ButtonDefaults.textButtonColors(contentColor = subInk)
        ) {
            Text(repingLabel)
        }
    }
    val dock = if (dockInChat) LocalShellAuxiliaryDock.current else null
    if (dock != null) {
        val body = rememberAuxiliaryContent(docked = true) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { refreshButton() }
            }
        }
        dock.Present(ShellAuxiliaryKind.Telemetry, onDismiss, body)
        return
    }
    val skinTokens = tokens
    val telemetryDialogBg = skinTokens.colors.modalBg.copy(alpha = skinTokens.colors.modalBg.alpha.coerceAtLeast(0.95f))
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = telemetryDialogBg,
        titleContentColor = skinTokens.colors.inkPrimary,
        textContentColor = skinTokens.colors.inkPrimary,
        shape = skinTokens.shapes.dialog,
        title = {
            Text(
                text = stringResource(R.string.dialog_telemetry_title),
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = skinTokens.colors.inkPrimary
            )
        },
        text = content,
        dismissButton = refreshButton,
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = skinTokens.colors.accent)
            ) {
                Text(stringResource(R.string.common_close), fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

@Composable
fun ArchiveSessionConfirmDialog(
    session: PocketModels.SessionItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val detail = stringResource(
        if (session.agent == "codex") R.string.dialog_archive_detail_codex
        else R.string.dialog_archive_detail_other
    )
    val skinTokens = LocalUiSkinTokens.current
    val dialogBg = skinTokens.colors.modalBg.copy(alpha = skinTokens.colors.modalBg.alpha.coerceAtLeast(0.95f))
    val mutedCol = skinTokens.colors.inkSecondary
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = dialogBg,
        titleContentColor = skinTokens.colors.inkPrimary,
        textContentColor = skinTokens.colors.inkPrimary,
        shape = skinTokens.shapes.dialog,
        title = {
            Text(
                text = stringResource(R.string.dialog_archive_title),
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = skinTokens.colors.inkPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(session.displayTitle, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = skinTokens.colors.inkPrimary)
                Text(detail, fontSize = 12.5.sp, color = mutedCol)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.dialog_archive_confirm), color = skinTokens.colors.danger, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel), color = mutedCol) }
        }
    )
}
