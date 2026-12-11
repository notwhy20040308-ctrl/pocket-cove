package com.lumi.agentpocket

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun PocketDiagnosticsSheet(
    night: Boolean,
    palette: String,
    versionName: String = "",
    versionCode: Long = 0L,
    store: PocketStore? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeSkinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeSkinTokens.night == night && activeSkinTokens.palette == palette) {
        activeSkinTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val glassEdge = skinTokens.colors.divider
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var events by remember { mutableStateOf(emptyList<PocketDiagnostics.Event>()) }
    var summary by remember { mutableStateOf<AppLogManager.LogSummary?>(null) }
    var previewExpanded by rememberSaveable { mutableStateOf(false) }
    var exportState by rememberSaveable(stateSaver = DiagnosticExportUiStateSaver) {
        mutableStateOf(DiagnosticExportUiState())
    }
    var busy by remember { mutableStateOf(false) }
    var uploadingToPc by remember { mutableStateOf(false) }
    var flushingPerfQueue by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    remember(context) { ClientLogUploader.initialize(context) }
    val continuousUpload by ClientLogUploader.continuousEnabledFlow.collectAsState()
    val lastUploadSummary by ClientLogUploader.lastUploadSummaryFlow.collectAsState()
    val perfCaptureEnabled by PerformanceDiagnosticsRecorder.captureEnabledFlow.collectAsState()
    val perfAutoUpload by PerformanceDiagnosticsRecorder.autoUploadEnabledFlow.collectAsState()
    val perfQueueStats by PerformanceReportQueue.statsFlow.collectAsState()

    fun clearLogs() {
        confirmClear = false
        scope.launch {
            busy = true
            val result = clearDiagnosticLogsOnIo(context)
            result.onSuccess {
                events = emptyList()
                summary = it
                previewExpanded = false
            }
            notice = context.getString(if (result.isSuccess) R.string.diag_cleared_all else R.string.diag_clear_failed)
            busy = false
        }
    }

    LaunchedEffect(context) {
        withFrameNanos { }
        val snap = loadInitialDiagnosticsSnapshot(context)
        enabled = snap.recording
        snap.eventsResult.onSuccess { events = it }.onFailure { notice = context.getString(R.string.diag_read_events_failed) }
        snap.summaryResult.onSuccess { summary = it }
        loaded = true
    }

    LaunchedEffect(context, enabled, busy) {
        if (enabled != true || busy) return@LaunchedEffect
        while (true) {
            delay(2_000)
            val (eventsResult, summaryResult) = pollDiagnosticsSnapshot(context)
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
    val primaryButtonShape = skinTokens.shapes.input
    val secondaryButtonShape = skinTokens.shapes.input
    val secondaryBorderColor = skinTokens.colors.divider
    val headerRowCount = if (!loaded) 1 else 4 + (if (notice.isNotEmpty()) 1 else 0) + (if (hasPreview) 1 else 0)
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
            item {
                SettingsCardGroup(night, glassEdge) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DiagnosticsSummaryHeader(hasIssues, anrCount, crashCount, totalBytes, events.size, inkMain, inkSub)

                        DiagnosticExportScopePanel(
                            state = exportState,
                            skinTokens = skinTokens,
                            enabled = !busy,
                            onStateChange = { exportState = it },
                        )

                        DiagnosticsExportActionButtons(
                            activeScope = activeScope,
                            busy = busy,
                            accent = accent,
                            inkMain = inkMain,
                            primaryButtonShape = primaryButtonShape,
                            secondaryButtonShape = secondaryButtonShape,
                            secondaryBorderColor = secondaryBorderColor,
                            onSaveClick = {
                                val (lockedState, lockedScope) = exportState.beginSave()
                                exportState = lockedState
                                runCatching { saveLogDocument.launch(buildExportFileName(lockedScope)) }.onFailure {
                                    exportState = exportState.consumePendingSaveScope().first
                                    notice = context.getString(R.string.diag_open_picker_failed)
                                }
                            },
                            onShareClick = {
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
                                    notice = shareResult.fold(
                                        onSuccess = { file -> launchDiagnosticShareChooser(context, file, shareScope) },
                                        onFailure = { context.getString(R.string.diag_share_gen_failed) }
                                    )
                                    busy = false
                                }
                            },
                            onCopyClick = {
                                scope.launch {
                                    busy = true
                                    val copyText = withContext(Dispatchers.IO) {
                                        runCatching { AppLogManager.readCopyableSummary(context) }.getOrNull()
                                    }
                                    notice = if (copyText != null) {
                                        copyDiagnosticSummaryToClipboard(context, copyText, hasPreview)
                                    } else {
                                        context.getString(R.string.diag_read_summary_failed)
                                    }
                                    busy = false
                                }
                            },
                        )
                    }
                }
            }

            if (notice.isNotEmpty()) {
                item {
                    Text(notice, color = accent, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }

            if (hasPreview) {
                item {
                    DiagnosticsIssuePreviewCard(
                        night = night, glassEdge = glassEdge, inkMain = inkMain, inkSub = inkSub,
                        crashCount = crashCount, latestAnrPreview = latestAnrPreview, latestCrashPreview = latestCrashPreview,
                        expanded = previewExpanded, onToggleExpanded = { previewExpanded = !previewExpanded },
                    )
                }
            }

            if (store != null) {
                item {
                    DiagnosticsPerformanceModuleCard(
                        night = night,
                        glassEdge = glassEdge,
                        accent = accent,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        buttonShape = secondaryButtonShape,
                        captureEnabled = perfCaptureEnabled,
                        autoUploadEnabled = perfAutoUpload,
                        queueStats = perfQueueStats,
                        flushing = flushingPerfQueue,
                        enabled = !busy,
                        onToggleCapture = { checked ->
                            PerformanceDiagnosticsRecorder.setCaptureEnabled(context, checked)
                            if (!checked) {
                                scope.launch {
                                    flushingPerfQueue = true
                                    PerformanceReportQueue.flushPending(context, store)
                                    flushingPerfQueue = false
                                }
                            }
                        },
                        onToggleAutoUpload = { checked ->
                            PerformanceDiagnosticsRecorder.setAutoUploadEnabled(context, checked)
                            if (checked) {
                                scope.launch {
                                    flushingPerfQueue = true
                                    PerformanceReportQueue.flushPending(context, store)
                                    flushingPerfQueue = false
                                }
                            }
                        },
                        onFlushNow = {
                            scope.launch {
                                flushingPerfQueue = true
                                PerformanceDiagnosticsRecorder.flushSummaryNow()
                                delay(250L)
                                val sent = PerformanceReportQueue.flushPending(context, store)
                                notice = context.getString(R.string.diag_perf_flush_done_fmt, sent)
                                flushingPerfQueue = false
                            }
                        },
                    )
                }
                item {
                    DiagnosticsPcUploadCard(
                        night = night,
                        glassEdge = glassEdge,
                        accent = accent,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        buttonShape = primaryButtonShape,
                        continuousEnabled = continuousUpload,
                        lastUploadSummary = lastUploadSummary,
                        uploading = uploadingToPc,
                        enabled = !busy,
                        onUploadNow = {
                            val committed = exportState.commitRecentCountInput()
                            exportState = committed
                            val uploadScope = committed.activeScope
                            scope.launch {
                                uploadingToPc = true
                                val res = ClientLogUploader.uploadSnapshot(
                                    context = context,
                                    store = store,
                                    versionName = versionName,
                                    versionCode = versionCode,
                                    scope = uploadScope,
                                    reason = "manual",
                                )
                                notice = res.fold(
                                    onSuccess = { receipt ->
                                        context.getString(R.string.diag_pc_upload_success_fmt, receipt.savedPath.ifBlank { "${receipt.bytes}B" })
                                    },
                                    onFailure = { err ->
                                        context.getString(R.string.diag_pc_upload_failed_fmt, err.message ?: err.javaClass.simpleName)
                                    }
                                )
                                uploadingToPc = false
                            }
                        },
                        onToggleContinuous = { checked ->
                            ClientLogUploader.setContinuousEnabled(context, checked)
                            if (checked) {
                                enabled = true
                                scope.launch {
                                    uploadingToPc = true
                                    val res = ClientLogUploader.uploadSnapshot(
                                        context = context,
                                        store = store,
                                        versionName = versionName,
                                        versionCode = versionCode,
                                        scope = DiagnosticExportScope.All,
                                        reason = "continuous_start",
                                    )
                                    notice = res.fold(
                                        onSuccess = { receipt ->
                                            context.getString(R.string.diag_pc_upload_success_fmt, receipt.savedPath.ifBlank { "${receipt.bytes}B" })
                                        },
                                        onFailure = { err ->
                                            context.getString(R.string.diag_pc_upload_failed_fmt, err.message ?: err.javaClass.simpleName)
                                        }
                                    )
                                    uploadingToPc = false
                                }
                            }
                        },
                    )
                }
            }

            item {
                DiagnosticsNetworkToggleCard(
                    night = night, glassEdge = glassEdge, accent = accent, inkMain = inkMain,
                    checked = enabled == true, enabled = enabled != null && !busy,
                    onCheckedChange = { checked ->
                        scope.launch {
                            busy = true
                            val result = toggleDiagnosticRecordingOnIo(context, checked)
                            result.onSuccess { enabled = checked }
                            notice = if (result.isFailure) context.getString(R.string.diag_toggle_failed) else ""
                            busy = false
                        }
                    },
                )
            }
            item { Text(stringResource(R.string.diag_local_storage_hint), color = inkSub, style = MaterialTheme.typography.bodySmall) }
            item {
                DiagnosticsEventsHeaderRow(
                    eventsCount = events.size, inkMain = inkMain, canClear = canClear, confirmClear = confirmClear,
                    onRequestClear = { confirmClear = true }, onCancelClear = { confirmClear = false }, onConfirmClear = ::clearLogs,
                )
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
                items(events) { event -> DiagnosticsEventRow(event, night, inkMain, inkSub, glassEdge) }
            }
        }
        if (showRail && loaded) {
            ListFastScroller(
                rowCount = totalDiagRows,
                description = stringResource(R.string.common_fast_scroll_named, stringResource(R.string.settings_dest_diagnostics)),
                previewAt = { idx ->
                    val eventIdx = idx - headerRowCount
                    val ev = events.getOrNull(eventIdx)
                    if (ev != null) {
                        FastScrollPreview(position = "#${eventIdx + 1}", title = "${ev.category} · ${ev.action}", detail = ev.phase)
                    } else {
                        FastScrollPreview(position = "${idx + 1} / $totalDiagRows", title = if (idx == 0) diagCardTitle else diagNetworkTitle)
                    }
                },
                listState = listState, hasHeaderRow = false, paper = !skinTokens.capabilities.floatingChrome, night = night, palette = palette,
                ink = inkMain, secondary = inkSub, accent = accent, modifier = Modifier.fillMaxSize()
            )
        }
    }
}
