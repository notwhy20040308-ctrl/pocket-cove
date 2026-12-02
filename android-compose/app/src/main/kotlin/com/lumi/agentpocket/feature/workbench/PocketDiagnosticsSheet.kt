package com.lumi.agentpocket

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val diagnosticsTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

@Composable
internal fun PocketDiagnosticsSheet(
    night: Boolean,
    palette: String,
    versionName: String = "",
    versionCode: Long = 0L
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var events by remember { mutableStateOf(emptyList<PocketDiagnostics.Event>()) }
    var summary by remember { mutableStateOf<AppLogManager.LogSummary?>(null) }
    var previewExpanded by rememberSaveable { mutableStateOf(false) }
    var exportState by rememberSaveable(stateSaver = DiagnosticExportUiStateSaver) {
        mutableStateOf(DiagnosticExportUiState())
    }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }

    fun clearLogs() {
        confirmClear = false
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AppLogManager.clearAll(context)
                    AppLogManager.readSummary(context)
                }
            }
            result.onSuccess {
                events = emptyList()
                summary = it
                previewExpanded = false
            }
            notice = context.getString(
                if (result.isSuccess) R.string.diag_cleared_all else R.string.diag_clear_failed
            )
            busy = false
        }
    }

    LaunchedEffect(context) {
        withFrameNanos { }
        val (recording, eventsResult, summaryResult) = withContext(Dispatchers.IO) {
            val recording = PocketDiagnostics.isEnabled(context)
            PocketDiagnostics.record(context, "ui", "diagnostics", "none", "open", -1, 0, null)
            Triple(
                recording,
                runCatching { PocketDiagnostics.recent(context) },
                runCatching { AppLogManager.readSummary(context) }
            )
        }
        enabled = recording
        eventsResult.onSuccess { events = it }.onFailure { notice = context.getString(R.string.diag_read_events_failed) }
        summaryResult.onSuccess { summary = it }
        loaded = true
    }

    LaunchedEffect(context, enabled, busy) {
        if (enabled != true || busy) return@LaunchedEffect
        while (true) {
            delay(2_000)
            val (eventsResult, summaryResult) = withContext(Dispatchers.IO) {
                runCatching { PocketDiagnostics.recent(context) } to
                    runCatching { AppLogManager.readSummary(context) }
            }
            eventsResult.onSuccess { events = it }.onFailure { notice = context.getString(R.string.diag_read_events_failed) }
            summaryResult.onSuccess { summary = it }
        }
    }

    val saveLogDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val (clearedState, lockedScope) = exportState.consumePendingSaveScope()
        exportState = clearedState
        val scopeToWrite = lockedScope ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                val exported = runCatching {
                    val report = AppLogManager.buildExportReport(
                        context = context,
                        versionName = versionName,
                        versionCode = versionCode,
                        scope = scopeToWrite
                    )
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("Document output unavailable")
                    output.use { it.write(report.toByteArray(StandardCharsets.UTF_8)) }
                }
                PocketDiagnostics.record(
                    context, "ui", "export", "none",
                    if (exported.isSuccess) "success" else "failure", -1, 0,
                    if (exported.isSuccess) null else "EXPORT_FAILED"
                )
                exported
            }
            notice = if (result.isSuccess) localizedExportSavedNotice(context, scopeToWrite) else context.getString(R.string.diag_save_failed)
            busy = false
        }
    }

    val anrCount = summary?.anrCount ?: 0
    val crashCount = summary?.crashCount ?: 0
    val totalBytes = summary?.totalBytes ?: 0L
    val hasIssues = anrCount > 0 || crashCount > 0
    val latestAnrPreview = summary?.latestAnrPreview.orEmpty()
    val latestCrashPreview = summary?.latestCrashPreview.orEmpty()
    val hasPreview = latestAnrPreview.isNotBlank() || latestCrashPreview.isNotBlank()
    val canClear = (events.isNotEmpty() || totalBytes > 0L) && !busy
    val activeScope = exportState.activeScope
    val primaryButtonShape = if (paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(14.dp)
    val secondaryButtonShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(13.dp)
    val secondaryBorderColor = if (paper) tokens.edge else glassEdge.copy(alpha = if (night) 0.25f else 0.9f)
    val headerRowCount = if (!loaded) 1 else {
        4 + (if (notice.isNotEmpty()) 1 else 0) + (if (hasPreview) 1 else 0)
    }
    val totalDiagRows = if (!loaded) 1 else headerRowCount + events.size.coerceAtLeast(1)
    val showRail by remember(listState, totalDiagRows) {
        derivedStateOf { listState.showOverflowFastScroller(totalDiagRows, minItems = 3) }
    }
    val diagCardTitle = stringResource(R.string.diag_card_title)
    val diagNetworkTitle = stringResource(R.string.diag_toggle_network)

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, top = 10.dp, end = if (showRail) 26.dp else 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!loaded) {
            item { Text(stringResource(R.string.diag_loading_logs), color = inkSub, fontSize = 13.sp) }
            return@LazyColumn
        }
        // Top Card: ANR Watchdog, Crash Logger & Scoped Export (ISS-214)
        item {
            SettingsCardGroup(night, glassEdge) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (hasIssues) DreamColors.Warn else DreamColors.Live)
                        )
                        Text(
                            text = stringResource(R.string.diag_card_title),
                            color = inkMain,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.diag_recording_on),
                            color = if (hasIssues) DreamColors.Warn else DreamColors.Live,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.diag_stats_line,
                            anrCount,
                            crashCount,
                            formatLogSizeKb(totalBytes),
                            events.size
                        ),
                        color = inkSub,
                        fontSize = 12.5.sp,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )

                    if (paper) {
                        PaperDiagnosticExportScopePanel(
                            state = exportState,
                            night = night,
                            inkMain = inkMain,
                            inkSub = inkSub,
                            accent = accent,
                            rule = tokens.edge,
                            enabled = !busy,
                            onStateChange = { exportState = it }
                        )
                    } else {
                        GlassDiagnosticExportScopePanel(
                            state = exportState,
                            night = night,
                            palette = palette,
                            inkMain = inkMain,
                            inkSub = inkSub,
                            accent = accent,
                            enabled = !busy,
                            onStateChange = { exportState = it }
                        )
                    }

                    // Primary button: Save scoped log via SAF (locks scope at click time)
                    Button(
                        onClick = {
                            val (lockedState, lockedScope) = exportState.beginSave()
                            exportState = lockedState
                            runCatching {
                                saveLogDocument.launch(buildExportFileName(lockedScope))
                            }.onFailure {
                                exportState = exportState.consumePendingSaveScope().first
                                notice = context.getString(R.string.diag_open_picker_failed)
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = primaryButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = localizedExportPrimaryActionLabel(activeScope, busy),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // Secondary actions: Share scoped file & Copy summary
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val committed = exportState.commitRecentCountInput()
                                exportState = committed
                                val shareScope = committed.activeScope
                                scope.launch {
                                    busy = true
                                    val shareResult = withContext(Dispatchers.IO) {
                                        runCatching {
                                            AppLogManager.writeShareableReportFile(
                                                context = context,
                                                versionName = versionName,
                                                versionCode = versionCode,
                                                scope = shareScope
                                            )
                                        }
                                    }
                                    shareResult.onSuccess { file ->
                                        val appName = context.getString(R.string.app_name)
                                        val launched = runCatching {
                                            val uri = FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.attachments",
                                                file
                                            )
                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(
                                                    Intent.EXTRA_SUBJECT,
                                                    context.getString(R.string.diag_share_subject, appName, file.name)
                                                )
                                                clipData = ClipData.newRawUri(
                                                    context.getString(R.string.diag_share_clip_label, appName),
                                                    uri
                                                )
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            val chooser = Intent.createChooser(
                                                sendIntent,
                                                context.getString(R.string.diag_share_chooser_title, appName)
                                            ).apply {
                                                if (context !is Activity) {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            }
                                            context.startActivity(chooser)
                                        }
                                        notice = if (launched.isSuccess) {
                                            localizedExportSharedNotice(context, shareScope)
                                        } else {
                                            context.getString(R.string.diag_share_open_failed)
                                        }
                                    }.onFailure {
                                        notice = context.getString(R.string.diag_share_gen_failed)
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            shape = secondaryButtonShape,
                            border = BorderStroke(1.dp, secondaryBorderColor),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = inkMain),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(R.string.diag_btn_share), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val copyText = withContext(Dispatchers.IO) {
                                        runCatching { AppLogManager.readCopyableSummary(context) }.getOrNull()
                                    }
                                    if (copyText != null) {
                                        val appName = context.getString(R.string.app_name)
                                        val copied = runCatching {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(
                                                ClipData.newPlainText(
                                                    context.getString(R.string.diag_copy_clip_label, appName),
                                                    copyText
                                                )
                                            )
                                        }
                                        notice = context.getString(
                                            when {
                                                !copied.isSuccess -> R.string.diag_copy_failed
                                                hasPreview -> R.string.diag_copied_issue_summary
                                                else -> R.string.diag_copied_runtime_summary
                                            }
                                        )
                                    } else {
                                        notice = context.getString(R.string.diag_read_summary_failed)
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            shape = secondaryButtonShape,
                            border = BorderStroke(1.dp, secondaryBorderColor),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = inkMain),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Text(stringResource(R.string.diag_btn_copy_summary), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }

        if (notice.isNotEmpty()) {
            item {
                Text(
                    text = notice,
                    color = accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        // Compact expandable preview card for latest ANR / Crash stack trace
        if (hasPreview) {
            item {
                SettingsCardGroup(night, glassEdge) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { previewExpanded = !previewExpanded }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = if (crashCount > 0) DreamColors.Danger else DreamColors.Warn,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(
                                    when {
                                        latestAnrPreview.isNotBlank() && latestCrashPreview.isNotBlank() ->
                                            R.string.diag_preview_both
                                        latestCrashPreview.isNotBlank() -> R.string.diag_preview_crash
                                        else -> R.string.diag_preview_anr
                                    }
                                ),
                                color = inkMain,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (previewExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = stringResource(
                                    if (previewExpanded) R.string.common_collapse else R.string.common_expand
                                ),
                                tint = inkSub,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        if (previewExpanded) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 0.7.dp,
                                color = glassEdge.copy(alpha = if (night) 0.16f else 0.72f)
                            )
                            SelectionContainer {
                                val previewContainerModifier = if (paper) {
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .journalInset(night = night)
                                        .border(0.8.dp, tokens.edge, RoundedCornerShape(6.dp))
                                        .padding(10.dp)
                                } else {
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                        .clip(ContinuousRoundedRectangle(12.dp))
                                        .background(DreamColors.glassInset(night))
                                        .padding(10.dp)
                                }
                                Column(
                                    modifier = previewContainerModifier,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (latestAnrPreview.isNotBlank()) {
                                        Text(
                                            text = latestAnrPreview,
                                            color = inkMain,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    if (latestCrashPreview.isNotBlank()) {
                                        Text(
                                            text = latestCrashPreview,
                                            color = DreamColors.Danger,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Network Diagnostics TSV toggle
        item {
            SettingsCardGroup(night, glassEdge) {
                SettingsToggleRow(
                    title = stringResource(R.string.diag_toggle_network),
                    checked = enabled == true,
                    icon = { Icon(Icons.Rounded.Build, null, tint = accent, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    enabled = enabled != null && !busy,
                    onCheckedChange = { checked ->
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    PocketDiagnostics.setEnabled(context, checked)
                                    if (checked) {
                                        PocketDiagnostics.record(context, "ui", "recording", "none", "enabled", -1, 0, null)
                                    }
                                }
                            }
                            result.onSuccess { enabled = checked }
                            notice = if (result.isFailure) context.getString(R.string.diag_toggle_failed) else ""
                            busy = false
                        }
                    }
                )
            }
        }
        item {
            Text(
                stringResource(R.string.diag_local_storage_hint),
                color = inkSub,
                style = MaterialTheme.typography.bodySmall
            )
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.diag_network_events_header, events.size),
                    color = inkMain,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (confirmClear) {
                    TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.common_cancel)) }
                    TextButton(onClick = { clearLogs() }) { Text(stringResource(R.string.diag_confirm_clear), color = DreamColors.Danger) }
                } else {
                    TextButton(
                        enabled = canClear,
                        colors = ButtonDefaults.textButtonColors(contentColor = DreamColors.Danger),
                        onClick = { confirmClear = true }
                    ) {
                        Text(stringResource(R.string.diag_clear_all_btn))
                    }
                }
            }
        }
        if (events.isEmpty()) {
            item {
                val message = stringResource(
                    when (enabled) {
                        null -> R.string.diag_events_loading
                        true -> R.string.diag_events_waiting
                        false -> R.string.diag_events_disabled
                    }
                )
                Text(message, color = inkSub, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            items(events) { event ->
                DiagnosticsEventRow(event, night, inkMain, inkSub, glassEdge)
            }
        }
    }
    if (showRail && loaded) {
        ListFastScroller(
            rowCount = totalDiagRows,
            description = stringResource(
                R.string.common_fast_scroll_named,
                stringResource(R.string.settings_dest_diagnostics)
            ),
            previewAt = { idx ->
                val eventIdx = idx - headerRowCount
                val ev = events.getOrNull(eventIdx)
                if (ev != null) {
                    FastScrollPreview(
                        position = "#${eventIdx + 1}",
                        title = "${ev.category} · ${ev.action}",
                        detail = ev.phase
                    )
                } else {
                    FastScrollPreview(
                        position = "${idx + 1} / $totalDiagRows",
                        title = if (idx == 0) diagCardTitle else diagNetworkTitle
                    )
                }
            },
            listState = listState,
            hasHeaderRow = false,
            paper = paper,
            night = night,
            palette = palette,
            ink = inkMain,
            secondary = inkSub,
            accent = accent,
            modifier = Modifier.fillMaxSize()
        )
    }
    }

}

@Composable
private fun localizedExportScopeHint(scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> stringResource(R.string.diag_scope_hint_recent, scope.count)
    DiagnosticExportScope.All -> stringResource(R.string.diag_scope_hint_all)
}

@Composable
private fun localizedExportPrimaryActionLabel(scope: DiagnosticExportScope, busy: Boolean): String = when {
    busy -> stringResource(R.string.diag_export_btn_busy)
    scope is DiagnosticExportScope.Recent -> stringResource(R.string.diag_export_btn_recent, scope.count)
    else -> stringResource(R.string.diag_export_btn_all)
}

private fun localizedExportSavedNotice(context: Context, scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> context.getString(R.string.diag_export_saved_recent, scope.count)
    DiagnosticExportScope.All -> context.getString(R.string.diag_export_saved_all)
}

private fun localizedExportSharedNotice(context: Context, scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> context.getString(R.string.diag_export_shared_recent, scope.count)
    DiagnosticExportScope.All -> context.getString(R.string.diag_export_shared_all)
}

private fun formatLogSizeKb(bytes: Long): String = when {
    bytes <= 0L -> "0 KB"
    bytes < 1024L -> "< 1 KB"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}

/**
 * Liquid Glass scoped diagnostic export selector (ISS-214).
 * Uses strictly single-layer [GlassMaterialTier.INLAY_CONTROL] inlays inside the card container
 * (no `surfaceVariant`, no second-layer glass blur, no emoji).
 */
@Composable
private fun GlassDiagnosticExportScopePanel(
    state: DiagnosticExportUiState,
    night: Boolean,
    palette: String,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    enabled: Boolean,
    onStateChange: (DiagnosticExportUiState) -> Unit
) {
    val focusManager = LocalFocusManager.current
    val inlaySpec = resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette)
    val trackShape = ContinuousRoundedRectangle(12.dp)
    val segShape = ContinuousRoundedRectangle(9.dp)
    val activeEdge = accent.copy(alpha = if (night) 0.50f else 0.38f)
    val idleEdge = inkMain.copy(alpha = if (night) 0.14f else 0.09f)

    val decCd = stringResource(R.string.diag_scope_dec_cd)
    val inputCd = stringResource(R.string.diag_scope_input_cd)
    val incCd = stringResource(R.string.diag_scope_inc_cd)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Segmented toggle: Recent Incidents | All Logs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassTier(
                    tier = GlassMaterialTier.INLAY_CONTROL,
                    shape = trackShape,
                    night = night,
                    palette = palette
                )
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                DiagnosticExportMode.RECENT to stringResource(R.string.diag_scope_recent),
                DiagnosticExportMode.ALL to stringResource(R.string.diag_scope_all)
            ).forEach { (mode, label) ->
                val selected = state.mode == mode
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                        .clip(segShape)
                        .then(
                            if (selected) {
                                Modifier
                                    .background(inlaySpec.inlayActiveFill, segShape)
                                    .border(0.75.dp, activeEdge, segShape)
                            } else {
                                Modifier
                            }
                        )
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = {
                                focusManager.clearFocus()
                                onStateChange(state.selectMode(mode))
                            }
                        )
                        .padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) (if (night) Color.White else accent) else inkSub,
                        maxLines = 1
                    )
                }
            }
        }

        if (state.mode == DiagnosticExportMode.RECENT) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiagnosticExportDefaults.QUICK_PRESETS.forEach { preset ->
                    val selected = state.effectiveRecentCount == preset
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 36.dp, minHeight = 32.dp)
                            .clip(ContinuousCapsule)
                            .background(if (selected) inlaySpec.inlayActiveFill else inlaySpec.inlayFill, ContinuousCapsule)
                            .border(0.75.dp, if (selected) activeEdge else idleEdge, ContinuousCapsule)
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = {
                                    focusManager.clearFocus()
                                    onStateChange(state.selectRecentPreset(preset))
                                }
                            )
                            .padding(horizontal = 10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.diag_scope_preset_fmt, preset),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) (if (night) Color.White else accent) else inkMain,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                // Compact - / numeric input / + stepper
                val stepperShape = ContinuousRoundedRectangle(10.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(32.dp)
                        .clip(stepperShape)
                        .background(inlaySpec.inlayFill, stepperShape)
                        .border(0.75.dp, idleEdge, stepperShape)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 32.dp, height = 32.dp)
                            .semantics { contentDescription = decCd }
                            .clickable(enabled = enabled && state.canDecrementRecent) {
                                focusManager.clearFocus()
                                onStateChange(state.stepRecentCount(-1))
                            }
                    ) {
                        Text(
                            text = "−",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled && state.canDecrementRecent) inkMain else inkSub.copy(alpha = 0.4f)
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(38.dp)
                            .fillMaxHeight()
                    ) {
                        BasicTextField(
                            value = state.recentCountInput,
                            onValueChange = { onStateChange(state.updateRecentCountInput(it)) },
                            enabled = enabled,
                            singleLine = true,
                            textStyle = TextStyle(
                                color = inkMain,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                fontFeatureSettings = "tnum"
                            ),
                            cursorBrush = SolidColor(accent),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    onStateChange(state.commitRecentCountInput())
                                    focusManager.clearFocus()
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = inputCd }
                                .onFocusChanged { focusState ->
                                    if (!focusState.isFocused && state.recentCountInput != state.effectiveRecentCount.toString()) {
                                        onStateChange(state.commitRecentCountInput())
                                    }
                                }
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 32.dp, height = 32.dp)
                            .semantics { contentDescription = incCd }
                            .clickable(enabled = enabled && state.canIncrementRecent) {
                                focusManager.clearFocus()
                                onStateChange(state.stepRecentCount(1))
                            }
                    ) {
                        Text(
                            text = "+",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled && state.canIncrementRecent) inkMain else inkSub.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        }

        Text(
            text = localizedExportScopeHint(state.activeScope),
            color = inkSub,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}

/**
 * Paper Journal scoped diagnostic export selector (ISS-214).
 * Strictly pure cotton-paper stationery surfaces ([journalStamp] / [journalInset] / [JournalPaper])
 * with ZERO Liquid Glass or GlassProbe calls.
 */
@Composable
private fun PaperDiagnosticExportScopePanel(
    state: DiagnosticExportUiState,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    rule: Color,
    enabled: Boolean,
    onStateChange: (DiagnosticExportUiState) -> Unit
) {
    val focusManager = LocalFocusManager.current
    val stampShape = RoundedCornerShape(6.dp)
    val decCd = stringResource(R.string.diag_scope_dec_cd)
    val inputCd = stringResource(R.string.diag_scope_input_cd)
    val incCd = stringResource(R.string.diag_scope_inc_cd)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Stationery stamp segmented toggle: Recent Incidents | All Logs
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                DiagnosticExportMode.RECENT to stringResource(R.string.diag_scope_recent),
                DiagnosticExportMode.ALL to stringResource(R.string.diag_scope_all)
            ).forEach { (mode, label) ->
                val selected = state.mode == mode
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(stampShape)
                        .journalStamp(night = night, tint = accent, selected = selected, cornerRadius = 6.dp)
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = {
                                focusManager.clearFocus()
                                onStateChange(state.selectMode(mode))
                            }
                        )
                        .padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) accent else inkMain,
                        maxLines = 1
                    )
                }
            }
        }

        if (state.mode == DiagnosticExportMode.RECENT) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiagnosticExportDefaults.QUICK_PRESETS.forEach { preset ->
                    val selected = state.effectiveRecentCount == preset
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 36.dp, minHeight = 32.dp)
                            .clip(stampShape)
                            .journalStamp(night = night, tint = accent, selected = selected, cornerRadius = 6.dp)
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = {
                                    focusManager.clearFocus()
                                    onStateChange(state.selectRecentPreset(preset))
                                }
                            )
                            .padding(horizontal = 9.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.diag_scope_preset_fmt, preset),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) accent else inkMain,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                // Paper inset - / numeric input / + stepper
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(32.dp)
                        .clip(stampShape)
                        .journalInset(night = night)
                        .border(0.9.dp, rule, stampShape)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 32.dp, height = 32.dp)
                            .semantics { contentDescription = decCd }
                            .clickable(enabled = enabled && state.canDecrementRecent) {
                                focusManager.clearFocus()
                                onStateChange(state.stepRecentCount(-1))
                            }
                    ) {
                        Text(
                            text = "−",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled && state.canDecrementRecent) inkMain else inkSub.copy(alpha = 0.4f)
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(38.dp)
                            .fillMaxHeight()
                    ) {
                        BasicTextField(
                            value = state.recentCountInput,
                            onValueChange = { onStateChange(state.updateRecentCountInput(it)) },
                            enabled = enabled,
                            singleLine = true,
                            textStyle = TextStyle(
                                color = inkMain,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                fontFeatureSettings = "tnum"
                            ),
                            cursorBrush = SolidColor(accent),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    onStateChange(state.commitRecentCountInput())
                                    focusManager.clearFocus()
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = inputCd }
                                .onFocusChanged { focusState ->
                                    if (!focusState.isFocused && state.recentCountInput != state.effectiveRecentCount.toString()) {
                                        onStateChange(state.commitRecentCountInput())
                                    }
                                }
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 32.dp, height = 32.dp)
                            .semantics { contentDescription = incCd }
                            .clickable(enabled = enabled && state.canIncrementRecent) {
                                focusManager.clearFocus()
                                onStateChange(state.stepRecentCount(1))
                            }
                    ) {
                        Text(
                            text = "+",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled && state.canIncrementRecent) inkMain else inkSub.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        }

        Text(
            text = localizedExportScopeHint(state.activeScope),
            color = inkSub,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun DiagnosticsEventRow(
    event: PocketDiagnostics.Event, night: Boolean, inkMain: Color, inkSub: Color, glassEdge: Color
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
        else -> event.action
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
        event.code.takeUnless { it == "NONE" || it == "OK" }
    ).joinToString(" · ")
    SettingsCardGroup(night, glassEdge) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    action, color = inkMain, fontWeight = FontWeight.Medium, fontSize = 14.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Text(
                    diagnosticsTime.format(Instant.ofEpochMilli(event.timestampMs).atZone(ZoneId.systemDefault())),
                    color = inkSub,
                    fontSize = 12.sp
                )
            }
            val failed = event.phase in listOf("failure", "failed", "error", "timeout") || event.status >= 400
            Text(detail, color = if (failed) DreamColors.Warn else inkSub, style = MaterialTheme.typography.bodySmall)
        }
    }
}
