package com.lumi.agentpocket

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

private val diagnosticsTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

internal data class DiagnosticsInitialSnapshot(
    val recording: Boolean,
    val eventsResult: Result<List<PocketDiagnostics.Event>>,
    val summaryResult: Result<AppLogManager.LogSummary>,
)

internal suspend fun loadInitialDiagnosticsSnapshot(context: Context): DiagnosticsInitialSnapshot =
    withContext(Dispatchers.IO) {
        val recording = PocketDiagnostics.isEnabled(context)
        PocketDiagnostics.record(context, "ui", "diagnostics", "none", "open", -1, 0, null)
        DiagnosticsInitialSnapshot(
            recording = recording,
            eventsResult = runCatching { PocketDiagnostics.recent(context) },
            summaryResult = runCatching { AppLogManager.readSummary(context) },
        )
    }

internal suspend fun pollDiagnosticsSnapshot(
    context: Context,
): Pair<Result<List<PocketDiagnostics.Event>>, Result<AppLogManager.LogSummary>> =
    withContext(Dispatchers.IO) {
        runCatching { PocketDiagnostics.recent(context) } to
            runCatching { AppLogManager.readSummary(context) }
    }

internal suspend fun clearDiagnosticLogsOnIo(context: Context): Result<AppLogManager.LogSummary> =
    withContext(Dispatchers.IO) {
        runCatching {
            AppLogManager.clearAll(context)
            AppLogManager.readSummary(context)
        }
    }

internal suspend fun toggleDiagnosticRecordingOnIo(context: Context, checked: Boolean): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            PocketDiagnostics.setEnabled(context, checked)
            if (checked) {
                PocketDiagnostics.record(context, "ui", "recording", "none", "enabled", -1, 0, null)
            }
        }
    }

internal fun launchDiagnosticShareChooser(
    context: Context,
    file: File,
    shareScope: DiagnosticExportScope,
): String {
    val appName = context.getString(R.string.app_name)
    val launched = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diag_share_subject, appName, file.name))
            clipData = ClipData.newRawUri(context.getString(R.string.diag_share_clip_label, appName), uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, context.getString(R.string.diag_share_chooser_title, appName)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
    return if (launched.isSuccess) localizedExportSharedNotice(context, shareScope) else context.getString(R.string.diag_share_open_failed)
}

internal fun copyDiagnosticSummaryToClipboard(context: Context, copyText: String, hasPreview: Boolean): String {
    val appName = context.getString(R.string.app_name)
    val copied = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.diag_copy_clip_label, appName), copyText))
    }
    return context.getString(
        when {
            !copied.isSuccess -> R.string.diag_copy_failed
            hasPreview -> R.string.diag_copied_issue_summary
            else -> R.string.diag_copied_runtime_summary
        }
    )
}

@Composable
internal fun DiagnosticsSummaryHeader(
    hasIssues: Boolean,
    anrCount: Int,
    crashCount: Int,
    totalBytes: Long,
    eventsCount: Int,
    inkMain: Color,
    inkSub: Color,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val statusTone = if (hasIssues) skinTokens.colors.warn else skinTokens.colors.live
    val statusBadgeMod = with(surfaceProvider) {
        Modifier.tintedBadgeSurface(
            tokens = skinTokens,
            tone = statusTone,
            selected = false,
            shape = skinTokens.shapes.badge,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(statusTone))
        Text(
            text = stringResource(R.string.diag_card_title),
            color = inkMain,
            fontSize = 15.5.sp,
            fontFamily = skinTokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Box(modifier = statusBadgeMod.padding(horizontal = 8.dp, vertical = 2.dp)) {
            Text(
                text = stringResource(R.string.diag_recording_on),
                color = statusTone,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    Text(
        text = stringResource(R.string.diag_stats_line, anrCount, crashCount, formatLogSizeKb(totalBytes), eventsCount),
        color = inkSub,
        fontSize = 12.5.sp,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
    )
}

@Composable
internal fun DiagnosticsIssuePreviewCard(
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    night: Boolean,
    glassEdge: Color,
    inkMain: Color,
    inkSub: Color,
    crashCount: Int,
    latestAnrPreview: String,
    latestCrashPreview: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    SettingsCardGroup(night, glassEdge) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleExpanded).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = if (crashCount > 0) skinTokens.colors.danger else skinTokens.colors.warn,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(
                        when {
                            latestAnrPreview.isNotBlank() && latestCrashPreview.isNotBlank() -> R.string.diag_preview_both
                            latestCrashPreview.isNotBlank() -> R.string.diag_preview_crash
                            else -> R.string.diag_preview_anr
                        }
                    ),
                    color = inkMain,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                    tint = inkSub,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    thickness = 0.7.dp,
                    color = skinTokens.colors.divider,
                )
                SelectionContainer {
                    val previewContainerModifier = with(surfaceProvider) {
                        Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.input)
                            .padding(10.dp)
                    }
                    Column(modifier = previewContainerModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (latestAnrPreview.isNotBlank()) {
                            Text(latestAnrPreview, color = inkMain, fontSize = 11.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace)
                        }
                        if (latestCrashPreview.isNotBlank()) {
                            Text(latestCrashPreview, color = skinTokens.colors.danger, fontSize = 11.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticsPerformanceModuleCard(
    night: Boolean,
    glassEdge: Color,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    buttonShape: androidx.compose.ui.graphics.Shape,
    captureEnabled: Boolean,
    autoUploadEnabled: Boolean,
    queueStats: PerformanceReportQueue.QueueStats,
    flushing: Boolean,
    enabled: Boolean,
    onToggleCapture: (Boolean) -> Unit,
    onToggleAutoUpload: (Boolean) -> Unit,
    onFlushNow: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    SettingsCardGroup(night, glassEdge) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
                title = stringResource(R.string.diag_perf_capture_title),
                subtitle = stringResource(R.string.diag_perf_capture_sub),
                checked = captureEnabled,
                icon = { Icon(Icons.Rounded.Build, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                enabled = enabled,
                onCheckedChange = onToggleCapture,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.7.dp,
                color = skinTokens.colors.divider,
            )
            SettingsToggleRow(
                title = stringResource(R.string.diag_perf_auto_upload_title),
                subtitle = stringResource(R.string.diag_perf_auto_upload_sub),
                checked = autoUploadEnabled,
                icon = { Icon(Icons.Rounded.Send, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                enabled = enabled,
                onCheckedChange = onToggleAutoUpload,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.7.dp,
                color = skinTokens.colors.divider,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.diag_perf_queue_stats_fmt,
                        queueStats.pendingCount,
                        queueStats.sentCount,
                        queueStats.attentionCount,
                    ),
                    color = inkSub,
                    fontSize = 12.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                )
                if (queueStats.lastStatus.isNotBlank()) {
                    Text(
                        text = queueStats.lastStatus,
                        color = inkSub,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                OutlinedButton(
                    onClick = onFlushNow,
                    enabled = enabled && !flushing,
                    shape = buttonShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(if (flushing) R.string.diag_perf_flushing else R.string.diag_perf_flush_now),
                        color = inkMain,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticsPcUploadCard(
    night: Boolean,
    glassEdge: Color,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    buttonShape: androidx.compose.ui.graphics.Shape,
    continuousEnabled: Boolean,
    lastUploadSummary: String,
    uploading: Boolean,
    enabled: Boolean,
    onUploadNow: () -> Unit,
    onToggleContinuous: (Boolean) -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    SettingsCardGroup(night, glassEdge) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
                title = stringResource(R.string.diag_pc_upload_continuous_title),
                subtitle = stringResource(R.string.diag_pc_upload_continuous_sub),
                checked = continuousEnabled,
                icon = { Icon(Icons.Rounded.Send, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                enabled = enabled,
                onCheckedChange = onToggleContinuous,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.7.dp,
                color = skinTokens.colors.divider,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onUploadNow,
                    enabled = enabled && !uploading,
                    shape = buttonShape,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = skinTokens.colors.onAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Send, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(if (uploading) R.string.diag_pc_upload_busy else R.string.diag_pc_upload_btn),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (lastUploadSummary.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.diag_pc_upload_last_fmt, lastUploadSummary),
                        color = inkSub,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticsNetworkToggleCard(
    night: Boolean,
    glassEdge: Color,
    accent: Color,
    inkMain: Color,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsCardGroup(night, glassEdge) {
        SettingsToggleRow(
            title = stringResource(R.string.diag_toggle_network),
            checked = checked,
            icon = { Icon(Icons.Rounded.Build, null, tint = accent, modifier = Modifier.size(18.dp)) },
            inkMain = inkMain,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
internal fun DiagnosticsEventsHeaderRow(
    eventsCount: Int,
    inkMain: Color,
    canClear: Boolean,
    confirmClear: Boolean,
    onRequestClear: () -> Unit,
    onCancelClear: () -> Unit,
    onConfirmClear: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.diag_network_events_header, eventsCount),
            color = inkMain,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (confirmClear) {
            TextButton(onClick = onCancelClear) { Text(stringResource(R.string.common_cancel)) }
            TextButton(onClick = onConfirmClear) { Text(stringResource(R.string.diag_confirm_clear), color = skinTokens.colors.danger) }
        } else {
            TextButton(
                enabled = canClear,
                colors = ButtonDefaults.textButtonColors(contentColor = skinTokens.colors.danger),
                onClick = onRequestClear,
            ) {
                Text(stringResource(R.string.diag_clear_all_btn))
            }
        }
    }
}

@Composable
internal fun DiagnosticsEventRow(
    event: PocketDiagnostics.Event,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    glassEdge: Color,
) {
    val route = when (event.route) {
        "relay" -> stringResource(R.string.diag_route_relay)
        "direct_mtls" -> stringResource(R.string.diag_route_direct)
        "lan" -> stringResource(R.string.diag_route_lan)
        "local" -> stringResource(R.string.diag_route_local)
        "auto" -> stringResource(R.string.diag_route_auto)
        "other" -> stringResource(R.string.diag_route_other)
        else -> null
    }
    val action = when (event.action) {
        "health" -> stringResource(R.string.diag_action_health)
        "pair" -> stringResource(R.string.diag_action_pair)
        "connect" -> stringResource(R.string.diag_action_connect)
        "reconnect" -> stringResource(R.string.diag_action_reconnect)
        "request" -> stringResource(R.string.diag_action_request)
        "sessions", "session_list" -> stringResource(R.string.diag_action_sessions)
        "history", "session_history" -> stringResource(R.string.diag_action_history)
        "messages" -> stringResource(R.string.diag_action_messages)
        "stream", "sse" -> stringResource(R.string.diag_action_stream)
        "send" -> stringResource(R.string.diag_action_send)
        "receipt" -> stringResource(R.string.diag_action_receipt)
        "chat" -> stringResource(R.string.diag_action_chat)
        "download" -> stringResource(R.string.diag_action_download)
        "update" -> stringResource(R.string.diag_action_update)
        "upload", "upload_init", "upload_status", "upload_chunk", "upload_finish" -> stringResource(R.string.diag_action_upload)
        "recording" -> stringResource(R.string.diag_action_recording)
        "diagnostics" -> stringResource(R.string.diag_action_diagnostics)
        "export" -> stringResource(R.string.diag_action_export)
        else -> {
            val extRes = PocketExtensionRegistry.diagnosticLabelRes(event.action, event.category)
            if (extRes != 0) stringResource(extRes) else event.action
        }
    }
    val phase = when (event.phase) {
        "start" -> stringResource(R.string.diag_phase_start)
        "success" -> stringResource(R.string.diag_phase_success)
        "failure", "failed", "error" -> stringResource(R.string.diag_phase_failure)
        "timeout" -> stringResource(R.string.diag_phase_timeout)
        "retry" -> stringResource(R.string.diag_phase_retry)
        "fallback" -> stringResource(R.string.diag_phase_fallback)
        "open", "opened" -> stringResource(R.string.diag_phase_open)
        "close", "closed" -> stringResource(R.string.diag_phase_close)
        "enabled" -> stringResource(R.string.diag_phase_enabled)
        "connected" -> stringResource(R.string.diag_phase_connected)
        "disconnected" -> stringResource(R.string.diag_phase_disconnected)
        "response" -> stringResource(R.string.diag_phase_response)
        "resume" -> stringResource(R.string.diag_phase_resume)
        "reset" -> stringResource(R.string.diag_phase_reset)
        "end" -> stringResource(R.string.diag_phase_end)
        else -> event.phase
    }
    val detail = listOfNotNull(
        route,
        phase,
        "${event.durationMs} ms".takeIf { event.durationMs >= 0 },
        "HTTP ${event.status}".takeIf { event.status > 0 },
        event.code.takeUnless { it == "NONE" || it == "OK" },
    ).joinToString(" · ")
    val skinTokens = LocalUiSkinTokens.current
    SettingsCardGroup(night, glassEdge) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(action, color = inkMain, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Text(diagnosticsTime.format(Instant.ofEpochMilli(event.timestampMs).atZone(ZoneId.systemDefault())), color = inkSub, fontSize = 12.sp)
            }
            val failed = event.phase in listOf("failure", "failed", "error", "timeout") || event.status >= 400
            Text(detail, color = if (failed) skinTokens.colors.warn else inkSub, style = MaterialTheme.typography.bodySmall)
        }
    }
}
