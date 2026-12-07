package com.lumi.agentpocket

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Developer diagnostic log uploader targeting the paired PC gateway
 * (`POST /api/diagnostics/client-logs` -> `<gateway-data-dir>/client-logs/`).
 */
object ClientLogUploader {
    private const val PREFS_NAME = "agent_pocket_dev_log_upload"
    private const val KEY_CONTINUOUS = "continuous_upload_enabled"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_LAST_MARKER = "last_stream_marker"
    private const val KEY_LAST_UPLOAD = "last_upload_summary"
    private const val MAX_SNAPSHOT_CHARS = 850_000
    private const val MAX_STREAM_CHARS = 96_000
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    data class UploadReceipt(
        val savedPath: String,
        val bytes: Int,
        val mode: String,
        val receivedAt: String,
    )

    private val _continuousEnabled = MutableStateFlow(false)
    val continuousEnabledFlow: StateFlow<Boolean> = _continuousEnabled.asStateFlow()

    private val _lastUploadSummary = MutableStateFlow("")
    val lastUploadSummaryFlow: StateFlow<String> = _lastUploadSummary.asStateFlow()

    @Volatile
    private var initialized = false

    fun initialize(context: Context) {
        if (initialized) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _continuousEnabled.value = prefs.getBoolean(KEY_CONTINUOUS, false)
        _lastUploadSummary.value = prefs.getString(KEY_LAST_UPLOAD, "").orEmpty()
        initialized = true
    }

    fun isContinuousEnabled(context: Context): Boolean {
        initialize(context)
        return _continuousEnabled.value
    }

    fun setContinuousEnabled(context: Context, enabled: Boolean) {
        initialize(context)
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONTINUOUS, enabled)
            .apply()
        _continuousEnabled.value = enabled
        if (enabled) {
            runCatching { PocketDiagnostics.setEnabled(appCtx, true) }
        }
        AppLogManager.log("dev_log", "continuous_upload=$enabled")
    }

    private fun stableDeviceId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        if (existing.isNotEmpty()) return existing
        val created = UUID.randomUUID().toString().replace("-", "").take(10)
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    private fun deviceModelLabel(): String {
        val mfr = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            mfr.isBlank() -> model.ifBlank { "Android" }
            model.startsWith(mfr, ignoreCase = true) -> model
            else -> "$mfr $model".trim()
        }
    }

    suspend fun uploadSnapshot(
        context: Context,
        store: PocketStore,
        versionName: String,
        versionCode: Long,
        scope: DiagnosticExportScope = DiagnosticExportScope.All,
        reason: String = "manual",
    ): Result<UploadReceipt> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            initialize(appCtx)
            val fullReport = AppLogManager.buildExportReport(
                context = appCtx,
                versionName = versionName,
                versionCode = versionCode,
                scope = scope,
            )
            val trimmed = if (fullReport.length > MAX_SNAPSHOT_CHARS) {
                "...(truncated older lines)...\n" + fullReport.takeLast(MAX_SNAPSHOT_CHARS)
            } else {
                fullReport
            }
            val receipt = postLogPayload(
                context = appCtx,
                store = store,
                versionName = versionName,
                versionCode = versionCode,
                mode = "snapshot",
                reason = reason,
                content = trimmed,
            )
            recordLastUpload(appCtx, receipt)
            receipt
        }
    }

    suspend fun flushIncrementalIfEnabled(
        context: Context,
        store: PocketStore,
        versionName: String,
        versionCode: Long,
        reason: String = "auto_periodic",
    ): Result<UploadReceipt?> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            if (!isContinuousEnabled(appCtx)) return@runCatching null
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastMarker = prefs.getString(KEY_LAST_MARKER, null)
            val (delta, nextMarker) = AppLogManager.readRuntimeLogDelta(appCtx, lastMarker)
            if (delta.isBlank()) return@runCatching null
            val trimmed = if (delta.length > MAX_STREAM_CHARS) delta.takeLast(MAX_STREAM_CHARS) else delta
            val receipt = postLogPayload(
                context = appCtx,
                store = store,
                versionName = versionName,
                versionCode = versionCode,
                mode = "stream",
                reason = reason,
                content = trimmed,
            )
            prefs.edit().putString(KEY_LAST_MARKER, nextMarker).apply()
            recordLastUpload(appCtx, receipt)
            receipt
        }
    }

    private fun postLogPayload(
        context: Context,
        store: PocketStore,
        versionName: String,
        versionCode: Long,
        mode: String,
        reason: String,
        content: String,
    ): UploadReceipt {
        val payload = JSONObject().apply {
            put("deviceId", stableDeviceId(context))
            put("deviceModel", deviceModelLabel())
            put("appVersion", versionName.ifBlank { "unknown" })
            put("versionCode", versionCode)
            put("mode", mode)
            put("reason", reason)
            put("content", content)
        }
        val res = PocketHttp.request(context, store, "POST", "/api/diagnostics/client-logs", payload)
        return UploadReceipt(
            savedPath = res.optString("savedPath", ""),
            bytes = res.optInt("bytes", content.toByteArray().size),
            mode = res.optString("mode", mode),
            receivedAt = res.optString("receivedAt", PocketModels.nowIsoUtc()),
        )
    }

    private fun recordLastUpload(context: Context, receipt: UploadReceipt) {
        val stamp = TIME_FMT.format(Instant.now().atZone(ZoneId.systemDefault()))
        val fileName = receipt.savedPath.substringAfterLast('/').ifBlank { receipt.savedPath }
        val summary = "$stamp · $fileName (${(receipt.bytes / 1024).coerceAtLeast(1)} KB)"
        _lastUploadSummary.value = summary
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_UPLOAD, summary)
            .apply()
    }
}
