package com.lumi.agentpocket

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DeviceSendLabel(val resource: Int, val fileLimit: Int? = null) {
    @Composable
    fun text(): String = if (fileLimit == null) stringResource(resource)
    else stringResource(resource, fileLimit / (1024 * 1024))
}

private fun DeviceDelivery.label() = rejectedFileLimit?.let { DeviceSendLabel(R.string.device_send_peer_limit, it) }
    ?: DeviceSendLabel(statusLabel())

private fun DeviceDelivery.statusLabel() = when (state) {
    "staged" -> if (delegated) R.string.device_send_pc_staged else R.string.device_send_staged
    "claimed" -> R.string.device_send_claimed
    "transferring" -> R.string.device_send_transferring
    "returning" -> R.string.device_send_returning
    "returned" -> R.string.device_send_returned
    "return_rejected" -> R.string.device_send_return_failed
    "checking" -> R.string.device_send_check_result
    "cancelled" -> R.string.device_send_cancelled
    "queued" -> R.string.device_send_queued
    "accepted" -> if (delegated) R.string.device_send_target_received else R.string.device_send_accepted
    "running" -> R.string.device_send_running
    in TERMINAL_ACCEPTED_RECEIPT_STATES -> R.string.device_send_done
    in TERMINAL_ABORTED_RECEIPT_STATES -> R.string.device_send_failed
    else -> R.string.device_send_uncertain
}

@Composable
internal fun DeviceSendSheet(
    index: HostIndex,
    sessionId: String,
    initialText: String,
    attachments: List<ComposerAttachment>,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val client = remember(context) { DeviceSendClient(context) }
    val source = remember(index, sessionId) {
        runCatching { DeviceSessionTarget(index.activeEntry().gatewayId, sessionId) }.getOrNull()
    }
    val hosts = source?.let(index::destinations).orEmpty()
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initialText) }
    var file by remember {
        mutableStateOf(attachments.singleOrNull()?.takeIf { it.sourceUri.isNotBlank() }?.let {
            DeviceFile(Uri.parse(it.sourceUri), it.name, it.mimeType.ifBlank { "application/octet-stream" })
        })
    }
    var selected by remember(source) { mutableStateOf<DeviceDestination?>(null) }
    var busy by remember { mutableStateOf(false) }
    val progress = remember { MutableStateFlow<DeviceUploadProgress?>(null) }
    val transfer by progress.collectAsState()
    var failure by remember { mutableStateOf<DeviceSendLabel?>(null) }
    var result by remember(source) { mutableStateOf<DeviceDelivery?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var receipts by remember(source) { mutableStateOf(emptyList<DeviceDelivery>()) }
    var linked by remember(source) { mutableStateOf<Set<String>?>(null) }
    var stale by remember(source) { mutableStateOf(false) }
    val tracking = receipts.any { it.delegated && it.pending }
    LaunchedEffect(source, refresh, tracking) {
        if (source == null || hosts.isEmpty()) return@LaunchedEffect
        var wait = 3000L
        do {
            val peers = withContext(Dispatchers.IO) { runCatching { client.refreshDelegations(source) }.getOrNull() }
            stale = peers == null
            linked = peers ?: linked.orEmpty()
            if (!tracking) break
            delay(wait)
            wait = (wait * 2).coerceAtMost(30000L)
        } while (true)
    }
    val delegated = linked.orEmpty().any { it.equals(selected?.target?.gatewayId, true) }
    val revision by DeviceSendClient.revision.collectAsState()
    LaunchedEffect(source, revision, refresh) {
        if (source != null) {
            receipts = withContext(Dispatchers.IO) { runCatching { client.history(source) }.getOrDefault(emptyList()) }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val picked = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                    val meta = resolver.query(uri, columns, null, null, null)?.use {
                        if (it.moveToFirst()) {
                            val size = if (it.isNull(1)) null else it.getLong(1).takeIf { length -> length >= 0 }
                            it.getString(0) to size
                        } else null
                    }
                    DeviceFile(uri, meta?.first ?: "upload.bin", resolver.getType(uri) ?: "application/octet-stream", meta?.second)
                }.getOrNull()
            }
            file = picked
            failure = if (picked == null) DeviceSendLabel(R.string.device_send_file_error) else null
        }
    }

    fun send(stage: Boolean) {
        val owner = source ?: return
        val destination = selected ?: return
        if (busy) return
        busy = true
        failure = null
        progress.value = null
        val message = text.trim()
        val selectedFile = file
        val viaComputer = delegated
        scope.launch {
            try {
                result = withContext(Dispatchers.IO) {
                    client.submit(owner, destination, message, selectedFile, stage, viaComputer) { progress.value = it }
                }
            } catch (_: InvalidDeviceFile) {
                failure = DeviceSendLabel(R.string.device_send_file_error)
            } catch (e: DeviceFileTooLarge) {
                failure = DeviceSendLabel(R.string.device_send_peer_limit, e.limit)
            } catch (_: UnverifiedDeviceFile) {
                failure = DeviceSendLabel(R.string.device_send_integrity_error)
            } catch (_: DestinationUnavailable) {
                failure = DeviceSendLabel(if (viaComputer) R.string.device_send_source_offline else R.string.device_send_not_posted)
            } catch (_: DestinationRefused) {
                failure = DeviceSendLabel(R.string.device_send_refused)
            } catch (_: Exception) {
                failure = DeviceSendLabel(R.string.device_send_error)
            } finally {
                busy = false
            }
        }
    }

    PocketBottomSheetHost(
        onDismiss = dismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            fullBleedTop = false,
            animateEntrance = !LocalReduceMotion.current,
            preset = UiSheetPreset.LIGHT_ACTION,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.device_send_title), Modifier.weight(1f), fontSize = 17.sp)
                PocketButton(
                    stringResource(R.string.device_send_refresh),
                    onClick = {
                        refresh++
                        client.recoverAll()
                    },
                    tone = PocketButtonTone.GHOST,
                    compact = true,
                )
                PocketButton(stringResource(R.string.device_send_close), dismiss, tone = PocketButtonTone.GHOST, compact = true)
            }
            if (source == null || hosts.isEmpty()) {
                Text(stringResource(R.string.device_send_missing))
                return@Column
            }
            if (result == null) {
                PocketTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = stringResource(R.string.device_send_message), maxLines = 3,
                )
                selected?.let { destination ->
                    val host = hosts.singleOrNull { it.hostId == destination.hostId }
                    Text(
                        "${host?.displayShortBadge().orEmpty()} ${host?.displayTitle().orEmpty()} · ${destination.title}",
                        color = tokens.colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val mode = when {
                        linked == null -> stringResource(R.string.device_send_checking_route)
                        delegated -> stringResource(R.string.device_send_via_pc, index.activeEntry().displayTitle())
                        else -> stringResource(R.string.device_send_direct)
                    }
                    Text(mode, color = tokens.colors.inkSecondary, fontSize = 13.sp)
                }
                val size = file?.size
                val validSize = size == null || size in 1L..DeviceAttachmentLimits.CHUNKED.toLong()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PocketButton(
                        file?.name ?: stringResource(R.string.device_send_file),
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !busy, modifier = Modifier.weight(1f), tone = PocketButtonTone.GHOST, compact = true,
                    )
                    if (file != null) {
                        PocketButton(
                            stringResource(R.string.device_send_remove),
                            {
                                file = null
                                failure = null
                            },
                            enabled = !busy, tone = PocketButtonTone.GHOST, compact = true,
                        )
                    }
                    PocketButton(
                        stringResource(if (busy) R.string.device_send_sending else R.string.device_send_send),
                        enabled = !busy && linked != null && selected != null && (text.isNotBlank() || file != null) && validSize,
                        onClick = { send(false) },
                    )
                }
                val current = transfer
                when {
                    busy && current != null -> Text(
                        stringResource(R.string.device_send_progress, current.received, current.total),
                        color = tokens.colors.accent,
                    )
                    !validSize -> Text(stringResource(R.string.device_send_file_error))
                    failure?.resource == R.string.device_send_not_posted && selected != null && !delegated -> {
                        Text(stringResource(R.string.device_send_not_posted))
                        PocketButton(
                            stringResource(R.string.device_send_stage), { send(true) },
                            enabled = !busy, tone = PocketButtonTone.GHOST, compact = true,
                        )
                    }
                    failure != null -> failure?.let { Text(it.text()) }
                    size != null -> Text(stringResource(R.string.device_send_size, size), color = tokens.colors.inkSecondary)
                }
            }
            val recent = result?.let { sent -> receipts.firstOrNull { it.operationId == sent.operationId } ?: sent }
            if (recent != null) {
                Text("${recent.title} · ${recent.label().text()}", color = tokens.colors.accent)
            }
            if (tracking && stale) Text(stringResource(R.string.device_send_refresh_failed), color = tokens.colors.inkSecondary)
            DeviceSessionList(client, hosts, refresh, receipts, selected, showTargets = result == null) {
                if (!busy) {
                    selected = it
                    failure = null
                }
            }
        }
    }
}

@Composable
private fun DeviceSessionList(
    client: DeviceSendClient,
    hosts: List<HostEntry>,
    refresh: Int,
    receipts: List<DeviceDelivery>,
    selected: DeviceDestination?,
    showTargets: Boolean,
    select: (DeviceDestination?) -> Unit,
) {
    val keys = hosts.map { it.hostId to it.gatewayId }
    var query by remember { mutableStateOf("") }
    val search = query.trim()
    val cached = remember(keys) { mutableStateMapOf<String, List<DeviceDestination>>() }
    val pages = remember(keys, refresh, search) { mutableStateMapOf<String, DeviceSessionPage>() }
    val loading = remember(keys, refresh, search) { mutableStateMapOf<String, Boolean>() }
    val requested = remember(keys, refresh, search) { mutableStateMapOf<String, Pair<Int, Int>>() }
    val receiptScope = rememberCoroutineScope()
    val currentSelection by rememberUpdatedState(selected)
    var showHistory by remember { mutableStateOf(false) }
    var cancelFailed by remember(refresh) { mutableStateOf(false) }
    if (showTargets) {
        LaunchedEffect(keys) {
            val destination = currentSelection
            if (destination != null && hosts.none {
                    it.hostId == destination.hostId && it.gatewayId.equals(destination.target.gatewayId, true)
                }
            ) select(null)
        }
        for (host in hosts) key(host.hostId, host.gatewayId) {
            val id = host.hostId
            LaunchedEffect(keys) {
                cached[id] = withContext(Dispatchers.IO) { runCatching { client.cachedSessions(host) }.getOrDefault(emptyList()) }
            }
            val request = requested[id]
            LaunchedEffect(keys, refresh, search, request) {
                val offset = request?.first ?: 0
                loading[id] = true
                if (search.isNotEmpty() && offset == 0) delay(450)
                val page = withContext(Dispatchers.IO) { runCatching { client.sessions(host, search, offset) }.getOrNull() }
                if (page != null) {
                    pages[id] = pages[id]?.append(page) ?: page
                    val previous = currentSelection
                    val next = page.selection(previous)
                    if (previous != next) select(next)
                }
                loading[id] = false
            }
        }
        PocketTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = stringResource(R.string.device_send_search))
    }
    val colors = LocalUiSkinTokens.current.colors
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 350.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (receipts.isNotEmpty()) {
            item {
                PocketButton(
                    stringResource(R.string.device_send_history) + " (${receipts.size})",
                    { showHistory = !showHistory }, tone = PocketButtonTone.GHOST, compact = true,
                )
            }
            items(if (showTargets && !showHistory) receipts.take(1) else receipts) { entry ->
                val host = hosts.singleOrNull { it.gatewayId.equals(entry.target.gatewayId, true) }
                Text(
                    "${host?.displayTitle().orEmpty()} · ${entry.title} · ${entry.label().text()} · " +
                        entry.reference.ifBlank { entry.operationId.take(8) },
                    fontSize = 13.sp,
                )
                if (entry.state == "transferring" && entry.bytes > 0) {
                    Text(stringResource(R.string.device_send_progress, entry.transferred, entry.bytes), color = colors.accent)
                }
                if (entry.answer.isNotBlank()) {
                    Text(entry.answer, maxLines = if (showHistory) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                }
                if (entry.state == "staged") {
                    PocketButton(
                        stringResource(R.string.device_send_cancel_stage),
                        {
                            receiptScope.launch {
                                cancelFailed = withContext(Dispatchers.IO) { runCatching { client.cancel(entry) }.isFailure }
                            }
                        },
                        tone = PocketButtonTone.GHOST, compact = true,
                    )
                }
            }
            if (cancelFailed) item { Text(stringResource(R.string.device_send_cancel_failed)) }
        }
        if (showTargets) {
            for (host in hosts) {
                val id = host.hostId
                val page = pages[id]
                val rows = page?.rows ?: cached[id].orEmpty().filter {
                    it.title.contains(search, true) || it.target.sessionId.contains(search, true)
                }
                val pending = loading[id] != false
                item {
                    val suffix = if (page == null && rows.isNotEmpty()) " · " + stringResource(R.string.device_send_cached) else ""
                    Text("${host.displayShortBadge()} ${host.displayTitle()}$suffix", color = colors.accent)
                }
                items(rows, key = { host.hostId + "/" + it.target.sessionId }) { row ->
                    Row(Modifier.fillMaxWidth().clickable { select(row) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(row.target == selected?.target, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.target.sessionId, color = colors.inkSecondary, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
                when {
                    pending -> item { Text(stringResource(R.string.device_send_loading), color = colors.inkSecondary) }
                    page?.nextOffset != null -> item {
                        PocketButton(
                            stringResource(R.string.device_send_more),
                            { requested[id] = page.nextOffset to ((requested[id]?.second ?: 0) + 1) },
                            tone = PocketButtonTone.GHOST,
                        )
                    }
                    rows.isEmpty() -> item {
                        Text(stringResource(if (page == null) R.string.device_send_offline else R.string.device_send_empty))
                    }
                }
            }
        }
    }
}
