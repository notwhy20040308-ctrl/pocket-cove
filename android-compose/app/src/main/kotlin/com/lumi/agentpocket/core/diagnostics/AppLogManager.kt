package com.lumi.agentpocket

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Always-on lightweight ANR Watchdog, Uncaught Crash Logger, Rolling Runtime Log,
 * and One-Tap Diagnostic Export manager.
 *
 * All routine log/ANR disk I/O runs asynchronously on a dedicated single background daemon thread
 * ("AgentPocketLogWriter") so the Main Thread is never blocked by file I/O.
 */
object AppLogManager {
    const val ANR_MARKER = "=== ANR_STALL ==="
    const val CRASH_MARKER = "=== CRASH ==="

    private const val LOG_DIR_NAME = "pocket-logs"
    private const val EXPORT_CACHE_DIR_NAME = "exported-logs"
    private const val RUNTIME_FILE = "runtime.log"
    private const val RUNTIME_PREV_FILE = "runtime.prev.log"
    private const val ANR_FILE = "anr.log"
    private const val ANR_PREV_FILE = "anr.prev.log"
    private const val CRASH_FILE = "crash.log"
    private const val CRASH_PREV_FILE = "crash.prev.log"

    private const val RUNTIME_SEGMENT_BYTES = 256L * 1024L
    private const val ANR_SEGMENT_BYTES = 256L * 1024L
    private const val CRASH_SEGMENT_BYTES = 128L * 1024L

    private const val WATCHDOG_INTERVAL_MS = 1_500L
    private const val ANR_THRESHOLD_MS = 3_000L
    private const val ANR_DEBOUNCE_MS = 10_000L
    private const val MAX_EXPORT_FILES = 3
    private const val LOGCAT_LINES = 300
    private const val LOGCAT_TIMEOUT_SEC = 3L

    private val WORKER_KEYWORDS = listOf(
        "com.lumi.agentpocket",
        "okhttp",
        "sqlite",
        "pocketstream",
        "defaultdispatcher"
    )

    private val LOCAL_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val FILE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    // Redaction regexes compiled once
    private val PEM_PRIVATE_KEY_RE =
        Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----")
    private val PEM_HEADER_LINE_RE =
        Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[^\\r\\n]*")
    private val AUTH_BEARER_HEADER_RE =
        Regex("(?i)(Authorization\\s*[:=]\\s*Bearer\\s+)([^\\s\"',;\\r\\n}]+)")
    private val STANDALONE_BEARER_RE =
        Regex("(?i)(\\bBearer\\s+)([A-Za-z0-9._~+/=-]{8,})")
    private val POCKET_APP_KEY_HEADER_RE =
        Regex("(?i)(X-Pocket-App-Key\\s*[:=]\\s*\"?)([^\\s\"',;\\r\\n}]+)")
    private val AP_SIG_V1_RE =
        Regex("(?i)(AP-SIG-V1)([:=\\s]+)([^\\s\"',;\\r\\n}]+)")
    private val POCKET_SIG_HEADER_RE =
        Regex("(?i)(X-Pocket-Sig\\s*[:=]\\s*\"?(?:AP-SIG-V1[:=\\s]+)?)([^\\s\"',;\\r\\n}]+)")
    private val JSON_SECRET_RE =
        Regex("(?i)(\"(?:runtimeToken|runtime_token|appKey|app_key|privateKey|private_key|pem)\"\\s*:\\s*\")([^\"]*)(\")")
    private val KV_SECRET_RE =
        Regex("(?i)(\\b(?:runtimeToken|runtime_token|appKey|app_key|privateKey|private_key|pem)\\s*[:=]\\s*\"?)([^\\s\"',;\\r\\n}]+)")
    private val INVITE_QUERY_RE =
        Regex("(?i)(\\binvite=)([^\\s&\"',;\\r\\n#]+)")

    data class LogSummary(
        val anrCount: Int,
        val crashCount: Int,
        val totalBytes: Long,
        val latestAnrPreview: String,
        val latestCrashPreview: String
    )

    private val foregroundLock = Any()

    @Volatile
    private var watchdogRunning: Boolean = true

    @Volatile
    private var _appInForeground: Boolean = true

    var appInForeground: Boolean
        get() = _appInForeground
        set(value) {
            if (value) onForeground() else onBackground()
        }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    fun onForeground() {
        synchronized(foregroundLock) {
            _appInForeground = true
            (foregroundLock as java.lang.Object).notifyAll()
        }
    }

    fun onBackground() {
        synchronized(foregroundLock) {
            _appInForeground = false
        }
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    internal fun shutdownWatchdog() {
        synchronized(foregroundLock) {
            watchdogRunning = false
            (foregroundLock as java.lang.Object).notifyAll()
        }
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun parkWhileBackgrounded() {
        synchronized(foregroundLock) {
            while (!_appInForeground && watchdogRunning && !Thread.currentThread().isInterrupted) {
                (foregroundLock as java.lang.Object).wait()
            }
        }
    }

    private val installed = AtomicBoolean(false)
    private val fileLock = Any()
    private val exportLock = Any()

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var logDirRef: File? = null

    @Volatile
    private var cachedVersionName: String = ""

    @Volatile
    private var cachedVersionCode: Long = 0L

    private val logWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AgentPocketLogWriter").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    /**
     * Installs the singleton ANR watchdog and uncaught exception handler.
     * Safe to call multiple times; never performs disk I/O on the calling (Main) thread.
     */
    fun install(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        if (!installed.compareAndSet(false, true)) return

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeCrashSync(appCtx, thread, throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        // Resolve log directory, app version, and record startup asynchronously off Main Thread.
        logWriter.execute {
            runCatching {
                val dir = ensureLogDir(appCtx)
                logDirRef = dir
                resolveAppVersion(appCtx)
                val line = formatRuntimeLine(
                    "app",
                    "AppLogManager installed v${cachedVersionName.ifBlank { "?" }} (${cachedVersionCode}) " +
                        "SDK=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER} ${Build.MODEL}"
                )
                synchronized(fileLock) {
                    appendRollingFile(
                        File(dir, RUNTIME_FILE),
                        File(dir, RUNTIME_PREV_FILE),
                        RUNTIME_SEGMENT_BYTES,
                        sanitizeForExport(line)
                    )
                }
            }
        }

        startAnrWatchdog(appCtx)
    }

    /**
     * Non-blocking asynchronous runtime log entry. Safe to call from any thread including Main Thread.
     */
    fun log(tag: String, message: String) {
        val ctx = appContextRef ?: return
        val now = Instant.now()
        val line = formatRuntimeLine(tag, message, now)
        runCatching {
            logWriter.execute {
                runCatching {
                    val dir = logDirRef ?: ensureLogDir(ctx).also { logDirRef = it }
                    val safeLine = sanitizeForExport(line)
                    synchronized(fileLock) {
                        appendRollingFile(
                            File(dir, RUNTIME_FILE),
                            File(dir, RUNTIME_PREV_FILE),
                            RUNTIME_SEGMENT_BYTES,
                            safeLine
                        )
                    }
                }
            }
        }
    }

    fun defaultExportFilename(now: Instant = Instant.now()): String {
        val stamp = FILE_TIME_FMT.format(now.atZone(ZoneId.systemDefault()))
        return "agentpocket-logs-$stamp.txt"
    }

    /**
     * Reads summary counts, total log bytes, and latest ANR/crash previews.
     * Call on Dispatchers.IO.
     */
    fun readSummary(context: Context): LogSummary {
        flushWriterBriefly()
        val dir = ensureLogDir(context.applicationContext ?: context)
        val anrText: String
        val crashText: String
        val totalBytes: Long
        synchronized(fileLock) {
            val files = listOf(
                File(dir, RUNTIME_PREV_FILE),
                File(dir, RUNTIME_FILE),
                File(dir, ANR_PREV_FILE),
                File(dir, ANR_FILE),
                File(dir, CRASH_PREV_FILE),
                File(dir, CRASH_FILE)
            )
            totalBytes = files.sumOf { if (it.isFile) it.length() else 0L }
            anrText = readCombined(File(dir, ANR_PREV_FILE), File(dir, ANR_FILE))
            crashText = readCombined(File(dir, CRASH_PREV_FILE), File(dir, CRASH_FILE))
        }
        return LogSummary(
            anrCount = countHeaderMarkers(anrText, ANR_MARKER),
            crashCount = countHeaderMarkers(crashText, CRASH_MARKER),
            totalBytes = totalBytes,
            latestAnrPreview = sanitizeForExport(extractLatestBlock(anrText, ANR_MARKER)),
            latestCrashPreview = sanitizeForExport(extractLatestBlock(crashText, CRASH_MARKER))
        )
    }

    /**
     * Builds a concise sanitized snippet suitable for copying to clipboard and pasting in chat.
     * Call on Dispatchers.IO.
     */
    fun readCopyableSummary(context: Context): String {
        val summary = readSummary(context)
        val appName = runCatching { context.localizedString(R.string.app_name) }
            .getOrDefault("Pocket Cove")
            .ifBlank { "Pocket Cove" }
        val header = runCatching {
            context.localizedString(
                R.string.diag_copy_summary_header,
                appName,
                summary.anrCount,
                summary.crashCount
            )
        }.getOrDefault("$appName Diagnostic Summary (ANRs: ${summary.anrCount} · Crashes: ${summary.crashCount})")
        val sb = StringBuilder()
        sb.appendLine(header)
        if (summary.latestAnrPreview.isNotBlank()) {
            sb.appendLine()
            sb.appendLine(summary.latestAnrPreview)
        }
        if (summary.latestCrashPreview.isNotBlank()) {
            sb.appendLine()
            sb.appendLine(summary.latestCrashPreview)
        }
        if (summary.latestAnrPreview.isBlank() && summary.latestCrashPreview.isBlank()) {
            val dir = ensureLogDir(context.applicationContext ?: context)
            val runtimeText = synchronized(fileLock) {
                readCombined(File(dir, RUNTIME_PREV_FILE), File(dir, RUNTIME_FILE))
            }
            val tail = runtimeText
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(40)
                .joinToString("\n")
            val emptyRuntime = runCatching { context.localizedString(R.string.diag_copy_summary_no_runtime) }
                .getOrDefault("(No runtime log entries yet)")
            sb.appendLine()
            sb.appendLine(if (tail.isNotBlank()) tail else emptyRuntime)
        }
        return sanitizeForExport(sb.toString().trim())
    }

    /**
     * Reads newly appended sanitized runtime log lines after [afterLine] for incremental live upload.
     * Returns (deltaText, latestLineMarker). Call on Dispatchers.IO.
     */
    fun readRuntimeLogDelta(context: Context, afterLine: String?): Pair<String, String> {
        flushWriterBriefly()
        val dir = ensureLogDir(context.applicationContext ?: context)
        val raw = synchronized(fileLock) {
            readCombined(File(dir, RUNTIME_PREV_FILE), File(dir, RUNTIME_FILE))
        }
        val lines = raw.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return "" to afterLine.orEmpty()
        val lastMarker = lines.last()
        val startIdx = if (afterLine.isNullOrBlank()) {
            (lines.size - 120).coerceAtLeast(0)
        } else {
            val idx = lines.lastIndexOf(afterLine)
            if (idx >= 0) idx + 1 else (lines.size - 120).coerceAtLeast(0)
        }
        if (startIdx >= lines.size) return "" to lastMarker
        val delta = lines.subList(startIdx, lines.size).joinToString("\n")
        return sanitizeForExport(delta) to lastMarker
    }

    /**
     * Clears both AppLogManager rolling logs and PocketDiagnostics TSV storage.
     * Call on Dispatchers.IO.
     */
    fun clearAll(context: Context) {
        flushWriterBriefly()
        val appCtx = context.applicationContext ?: context
        val dir = ensureLogDir(appCtx)
        synchronized(fileLock) {
            listOf(
                RUNTIME_FILE,
                RUNTIME_PREV_FILE,
                ANR_FILE,
                ANR_PREV_FILE,
                CRASH_FILE,
                CRASH_PREV_FILE
            ).forEach { name ->
                runCatching { File(dir, name).delete() }
            }
        }
        runCatching { PocketDiagnostics.clear(appCtx) }
    }

    /**
     * Assembles the complete diagnostic report with all 5 sections and redacts all secrets.
     * Call on Dispatchers.IO. Never throws on missing optional sections.
     */
    @JvmOverloads
    fun buildExportReport(context: Context, versionName: String, versionCode: Long,
                          scope: DiagnosticExportScope = DiagnosticExportScope.All): String {
        flushWriterBriefly()
        val appCtx = context.applicationContext ?: context
        val dir = ensureLogDir(appCtx)
        if (cachedVersionName.isBlank() || cachedVersionCode <= 0L) {
            runCatching { resolveAppVersion(appCtx) }
        }
        val effectiveVersionName = versionName.ifBlank { cachedVersionName }.ifBlank { "unknown" }
        val effectiveVersionCode = if (versionCode > 0L) versionCode else cachedVersionCode

        val anrText: String
        val crashText: String
        val runtimeText: String
        val runtimeBytes: Long
        synchronized(fileLock) {
            val runtimePrev = File(dir, RUNTIME_PREV_FILE)
            val runtimeActive = File(dir, RUNTIME_FILE)
            runtimeBytes = (if (runtimePrev.isFile) runtimePrev.length() else 0L) +
                (if (runtimeActive.isFile) runtimeActive.length() else 0L)
            anrText = readCombined(File(dir, ANR_PREV_FILE), File(dir, ANR_FILE))
            crashText = readCombined(File(dir, CRASH_PREV_FILE), File(dir, CRASH_FILE))
            runtimeText = readCombined(runtimePrev, runtimeActive)
        }

        val tsvText = runCatching {
            String(PocketDiagnostics.exportTsv(appCtx), StandardCharsets.UTF_8)
        }.getOrElse { "(读取网络诊断 TSV 失败: ${it.message ?: it.javaClass.simpleName})" }
        val now = Instant.now()
        val localNow = LOCAL_TIME_FMT.format(now.atZone(ZoneId.systemDefault()))
        val rt = Runtime.getRuntime()
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val totalMb = rt.totalMemory() / (1024L * 1024L)
        val freeMb = rt.freeMemory() / (1024L * 1024L)
        val usedMb = (totalMb - freeMb).coerceAtLeast(0L)

        val reportAppName = runCatching { appCtx.localizedString(R.string.app_name) }
            .getOrDefault("Pocket Cove")
            .ifBlank { "Pocket Cove" }
        val report = buildString {
            appendLine("============================================================")
            appendLine("$reportAppName Diagnostic Report")
            appendLine("============================================================")
            appendLine("Export Time : $localNow (${now})")
            appendLine("App Version : v$effectiveVersionName (versionCode=$effectiveVersionCode)")
            appendLine("Android     : Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device      : ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("JVM Memory  : used=${usedMb}MB / allocated=${totalMb}MB / max=${maxMb}MB")
            if (scope is DiagnosticExportScope.Recent) {
                appendLine()
                append(IncidentExport.recentReport(scope, anrText, crashText, runtimeText, tsvText))
                return@buildString
            }
            val anrCount = countHeaderMarkers(anrText, ANR_MARKER)
            val crashCount = countHeaderMarkers(crashText, CRASH_MARKER)
            val networkEventCount = tsvText.lineSequence().drop(1).count { it.isNotBlank() }
            appendLine("Summary     : ANR/Stall=$anrCount | Crash=$crashCount | RuntimeLog=${formatBytes(runtimeBytes)} | NetworkEvents=$networkEventCount")
            appendLine()

            appendLine("------------------------------------------------------------")
            appendLine("[1] ANR / 主线程卡顿堆栈记录")
            appendLine("------------------------------------------------------------")
            appendLine(anrText.trim().ifBlank { "(无记录)" })
            appendLine()

            appendLine("------------------------------------------------------------")
            appendLine("[2] 崩溃堆栈记录")
            appendLine("------------------------------------------------------------")
            appendLine(crashText.trim().ifBlank { "(无记录)" })
            appendLine()

            appendLine("------------------------------------------------------------")
            appendLine("[3] 应用运行日志")
            appendLine("------------------------------------------------------------")
            appendLine(runtimeText.trim().ifBlank { "(无记录)" })
            appendLine()

            appendLine("------------------------------------------------------------")
            appendLine("[4] 网络诊断事件 (PocketDiagnostics TSV)")
            appendLine("------------------------------------------------------------")
            appendLine(tsvText.trim().ifBlank { "(无记录)" })
            appendLine()

            appendLine("------------------------------------------------------------")
            appendLine("[5] 系统进程日志 (logcat 最近 $LOGCAT_LINES 行，已脱敏)")
            appendLine("------------------------------------------------------------")
            appendLine(captureProcessLogcat().trim().ifBlank { "(无记录)" })
        }
        return sanitizeForExport(report)
    }

    /**
     * Generates a temporary shareable .txt report file under cacheDir/exported-logs/
     * and prunes older temporary exports (keeping the latest 3).
     * Call on Dispatchers.IO.
     */
    @JvmOverloads
    fun writeShareableReportFile(context: Context, versionName: String, versionCode: Long,
                                 scope: DiagnosticExportScope = DiagnosticExportScope.All): File {
        val appCtx = context.applicationContext ?: context
        val exportDir = File(appCtx.cacheDir, EXPORT_CACHE_DIR_NAME)
        if (!exportDir.exists()) exportDir.mkdirs()

        val report = buildExportReport(appCtx, versionName, versionCode, scope)
        return synchronized(exportLock) {
            val outFile = File.createTempFile(defaultExportFilename().removeSuffix(".txt") + "-", ".txt", exportDir)
            try {
                outFile.writeText(report, StandardCharsets.UTF_8)
            } catch (e: Exception) {
                outFile.delete()
                throw e
            }
            runCatching {
                exportDir.listFiles { file -> file != outFile && file.isFile &&
                    file.name.startsWith("agentpocket-logs-") && file.name.endsWith(".txt") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(MAX_EXPORT_FILES - 1)?.forEach { it.delete() }
            }
            outFile
        }
    }

    // -------------------------------------------------------------------------
    // Pure JVM-Testable Helpers (zero Android framework calls)
    // -------------------------------------------------------------------------

    /**
     * Redacts credentials, tokens, signatures, and private keys from log/export text.
     */
    fun sanitizeForExport(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        out = PEM_PRIVATE_KEY_RE.replace(out, "[REDACTED_PRIVATE_KEY]")
        out = PEM_HEADER_LINE_RE.replace(out, "[REDACTED_PRIVATE_KEY]")
        out = AUTH_BEARER_HEADER_RE.replace(out, "$1[REDACTED]")
        out = STANDALONE_BEARER_RE.replace(out, "$1[REDACTED]")
        out = POCKET_APP_KEY_HEADER_RE.replace(out, "$1[REDACTED]")
        out = AP_SIG_V1_RE.replace(out, "$1$2[REDACTED]")
        out = POCKET_SIG_HEADER_RE.replace(out, "$1[REDACTED]")
        out = JSON_SECRET_RE.replace(out, "$1[REDACTED]$3")
        out = KV_SECRET_RE.replace(out, "$1[REDACTED]")
        out = INVITE_QUERY_RE.replace(out, "$1[REDACTED]")
        return out
    }

    /**
     * Formats an ANR / main-thread stall dump with Main Thread stack and top relevant worker threads.
     */
    fun formatAnrDump(
        timestampIso: String,
        timestampLocal: String,
        stallMs: Long,
        versionName: String,
        versionCode: Long,
        deviceInfo: String,
        mainThreadName: String,
        mainStack: Array<StackTraceElement>,
        allStacks: Map<Thread, Array<StackTraceElement>>,
        maxWorkerThreads: Int = 12
    ): String {
        val sb = StringBuilder()
        sb.appendLine(ANR_MARKER)
        sb.appendLine("Time    : $timestampLocal ($timestampIso)")
        sb.appendLine("StallMs : ${stallMs}ms")
        sb.appendLine("Version : v${versionName.ifBlank { "unknown" }} ($versionCode)")
        sb.appendLine("Device  : $deviceInfo")
        sb.appendLine()
        sb.appendLine("[Main Thread] \"$mainThreadName\"")
        if (mainStack.isEmpty()) {
            sb.appendLine("  (empty stack trace)")
        } else {
            mainStack.forEach { frame ->
                sb.appendLine("  at $frame")
            }
        }

        val workers = allStacks.entries
            .asSequence()
            .filter { (thread, stack) ->
                val tName = thread.name
                tName != mainThreadName &&
                    tName != "AgentPocketAnrWatchdog" &&
                    tName != "AgentPocketLogWriter" &&
                    isRelevantWorkerThread(tName, stack)
            }
            .sortedWith(
                compareBy<Map.Entry<Thread, Array<StackTraceElement>>> { threadStatePriority(it.key.state) }
                    .thenBy { it.key.name }
            )
            .take(maxWorkerThreads.coerceAtLeast(0))
            .toList()

        if (workers.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("[Relevant Worker Threads] (${workers.size})")
            workers.forEach { (thread, stack) ->
                sb.appendLine("  \"${thread.name}\" state=${thread.state}")
                stack.take(20).forEach { frame ->
                    sb.appendLine("    at $frame")
                }
                if (stack.size > 20) {
                    sb.appendLine("    ... (${stack.size - 20} more frames)")
                }
            }
        }
        sb.appendLine()
        return sanitizeForExport(sb.toString())
    }

    /**
     * Appends [entry] to [activeFile], rotating [activeFile] -> [prevFile] whenever adding
     * [entry] would exceed [maxSegmentBytes].
     */
    fun appendRollingFile(
        activeFile: File,
        prevFile: File,
        maxSegmentBytes: Long,
        entry: String
    ) {
        if (maxSegmentBytes <= 0L || entry.isEmpty()) return
        activeFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val normalized = if (entry.endsWith("\n")) entry else "$entry\n"
        var bytes = normalized.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > maxSegmentBytes) {
            val truncated = truncateUtf8ToMaxBytes(normalized, maxSegmentBytes.toInt())
            bytes = truncated.toByteArray(StandardCharsets.UTF_8)
        }
        if (activeFile.exists() && activeFile.length() + bytes.size > maxSegmentBytes) {
            rotateFile(activeFile, prevFile)
        }
        Files.write(
            activeFile.toPath(),
            bytes,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND
        )
    }

    /**
     * Counts lines matching [marker] inside a log buffer.
     */
    fun countHeaderMarkers(content: String, marker: String): Int {
        if (content.isEmpty() || marker.isEmpty()) return 0
        var count = 0
        content.lineSequence().forEach { line ->
            if (line.trim() == marker) count++
        }
        return count
    }

    /**
     * Extracts the latest block starting with [marker] from [content].
     */
    fun extractLatestBlock(content: String, marker: String, maxChars: Int = 2400): String {
        if (content.isBlank() || marker.isEmpty()) return ""
        val idx = content.lastIndexOf(marker)
        if (idx < 0) return ""
        val block = content.substring(idx).trim()
        return if (block.length <= maxChars) {
            block
        } else {
            block.substring(0, maxChars).trimEnd() + "\n…(内容较长，请导出完整日志查看)"
        }
    }

    // -------------------------------------------------------------------------
    // Internal Watchdog, Crash & IO Machinery
    // -------------------------------------------------------------------------

    /**
     * Detects when the watchdog thread itself was paused far beyond its sleep interval
     * (e.g., Android 15 cached-app freezer / Doze suspend) so thaw jitter is never reported as ANR.
     */
    fun isLikelyProcessFreeze(actualSleepMs: Long, expectedIntervalMs: Long = WATCHDOG_INTERVAL_MS): Boolean =
        actualSleepMs > expectedIntervalMs * 2L

    private fun startAnrWatchdog(appCtx: Context) {
        val mainHandler = Handler(Looper.getMainLooper())
        val mainThread = Looper.getMainLooper().thread
        val ackedTickId = AtomicLong(0L)

        val watchdog = Thread({
            var currentTickId = 0L
            var tickPending = false
            var tickPostedUptimeMs = 0L
            var capturedCurrentStall = false
            var lastCaptureUptimeMs = 0L

            while (watchdogRunning && !Thread.currentThread().isInterrupted) {
                try {
                    if (!appInForeground) {
                        tickPending = false
                        capturedCurrentStall = false
                        parkWhileBackgrounded()
                        continue
                    }
                    if (Debug.isDebuggerConnected()) {
                        tickPending = false
                        capturedCurrentStall = false
                        Thread.sleep(WATCHDOG_INTERVAL_MS)
                        continue
                    }

                    if (!tickPending) {
                        val nextId = ++currentTickId
                        tickPostedUptimeMs = SystemClock.uptimeMillis()
                        tickPending = true
                        mainHandler.post { ackedTickId.set(nextId) }
                    }

                    val sleepStartUptime = SystemClock.uptimeMillis()
                    Thread.sleep(WATCHDOG_INTERVAL_MS)
                    val actualSleepMs = (SystemClock.uptimeMillis() - sleepStartUptime).coerceAtLeast(0L)

                    if (!appInForeground || Debug.isDebuggerConnected() || isLikelyProcessFreeze(actualSleepMs)) {
                        tickPending = false
                        capturedCurrentStall = false
                        continue
                    }

                    val nowUptime = SystemClock.uptimeMillis()
                    if (ackedTickId.get() >= currentTickId) {
                        if (capturedCurrentStall) {
                            val totalStall = (nowUptime - tickPostedUptimeMs).coerceAtLeast(0L)
                            log("anr", "Main thread recovered after ${totalStall}ms")
                        }
                        tickPending = false
                        capturedCurrentStall = false
                        continue
                    }

                    val elapsedMs = (nowUptime - tickPostedUptimeMs).coerceAtLeast(0L)
                    val debounceReady = lastCaptureUptimeMs == 0L || (nowUptime - lastCaptureUptimeMs) >= ANR_DEBOUNCE_MS
                    if (elapsedMs >= ANR_THRESHOLD_MS && !capturedCurrentStall && debounceReady) {
                        capturedCurrentStall = true
                        lastCaptureUptimeMs = nowUptime

                        val now = Instant.now()
                        val localNow = LOCAL_TIME_FMT.format(now.atZone(ZoneId.systemDefault()))
                        val mainStack = mainThread.stackTrace
                        val allStacks = runCatching { Thread.getAllStackTraces() }.getOrElse { emptyMap() }
                        val topFrame = mainStack.firstOrNull()?.toString() ?: "unknown"
                        val dump = formatAnrDump(
                            timestampIso = now.toString(),
                            timestampLocal = localNow,
                            stallMs = elapsedMs,
                            versionName = cachedVersionName,
                            versionCode = cachedVersionCode,
                            deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                            mainThreadName = mainThread.name,
                            mainStack = mainStack,
                            allStacks = allStacks
                        )

                        // Persist asynchronously on AgentPocketLogWriter single thread
                        logWriter.execute {
                            runCatching {
                                val dir = logDirRef ?: ensureLogDir(appCtx).also { logDirRef = it }
                                val runtimeSummary = sanitizeForExport(
                                    formatRuntimeLine(
                                        "anr",
                                        "Main thread stall ${elapsedMs}ms top=$topFrame",
                                        now
                                    )
                                )
                                synchronized(fileLock) {
                                    appendRollingFile(
                                        File(dir, ANR_FILE),
                                        File(dir, ANR_PREV_FILE),
                                        ANR_SEGMENT_BYTES,
                                        dump
                                    )
                                    appendRollingFile(
                                        File(dir, RUNTIME_FILE),
                                        File(dir, RUNTIME_PREV_FILE),
                                        RUNTIME_SEGMENT_BYTES,
                                        runtimeSummary
                                    )
                                }
                            }
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Throwable) {
                    // Never crash the app from watchdog monitoring
                }
            }
        }, "AgentPocketAnrWatchdog")
        watchdog.isDaemon = true
        watchdog.priority = Thread.MIN_PRIORITY + 1
        watchdog.start()
    }

    private fun writeCrashSync(context: Context, thread: Thread, throwable: Throwable) {
        val dir = logDirRef ?: ensureLogDir(context)
        if (cachedVersionName.isBlank() || cachedVersionCode <= 0L) {
            runCatching { resolveAppVersion(context) }
        }
        val now = Instant.now()
        val localNow = LOCAL_TIME_FMT.format(now.atZone(ZoneId.systemDefault()))
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val entry = sanitizeForExport(
            buildString {
                appendLine(CRASH_MARKER)
                appendLine("Time    : $localNow ($now)")
                appendLine("Version : v${cachedVersionName.ifBlank { "unknown" }} ($cachedVersionCode)")
                appendLine("Device  : ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                @Suppress("DEPRECATION")
                val tid = thread.id
                appendLine("Thread  : \"${thread.name}\" (id=$tid)")
                appendLine(sw.toString().trimEnd())
                appendLine()
            }
        )
        synchronized(fileLock) {
            appendRollingFile(
                File(dir, CRASH_FILE),
                File(dir, CRASH_PREV_FILE),
                CRASH_SEGMENT_BYTES,
                entry
            )
        }
    }

    private fun captureProcessLogcat(): String {
        val pid = Process.myPid()
        return runCatching {
            val process = ProcessBuilder(
                "logcat",
                "-d",
                "-v",
                "time",
                "-t",
                LOGCAT_LINES.toString(),
                "--pid=$pid"
            ).redirectErrorStream(true).start()

            val sb = StringBuilder()
            val readerThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { br ->
                        var lines = 0
                        while (lines < LOGCAT_LINES + 50) {
                            val line = br.readLine() ?: break
                            sb.appendLine(line)
                            lines++
                        }
                    }
                }
            }, "AgentPocketLogcatReader").apply { isDaemon = true }
            readerThread.start()

            val finished = process.waitFor(LOGCAT_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
            }
            readerThread.join(500L)
            sb.toString().ifBlank { "(logcat 无输出)" }
        }.getOrElse { err ->
            "(无法采集 logcat: ${err.message ?: err.javaClass.simpleName})"
        }
    }

    private fun ensureLogDir(context: Context): File {
        val dir = File(context.noBackupFilesDir, LOG_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun resolveAppVersion(context: Context) {
        runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            cachedVersionName = info.versionName.orEmpty()
            cachedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        }
    }

    private fun flushWriterBriefly() {
        runCatching {
            logWriter.submit {}.get(300L, TimeUnit.MILLISECONDS)
        }
    }

    private fun readCombined(prev: File, active: File): String {
        val sb = StringBuilder()
        if (prev.isFile) {
            runCatching { sb.append(prev.readText(StandardCharsets.UTF_8)) }
        }
        if (active.isFile) {
            if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
            runCatching { sb.append(active.readText(StandardCharsets.UTF_8)) }
        }
        return sb.toString()
    }

    private fun formatRuntimeLine(tag: String, message: String, now: Instant = Instant.now()): String {
        val ts = LOCAL_TIME_FMT.format(now.atZone(ZoneId.systemDefault()))
        val cleanMsg = message.replace('\r', ' ').replace('\n', ' ').trim()
        return "$ts [$tag] $cleanMsg\n"
    }

    private fun isRelevantWorkerThread(threadName: String, stack: Array<StackTraceElement>): Boolean {
        val lowerName = threadName.lowercase(Locale.ROOT)
        if (WORKER_KEYWORDS.any { it in lowerName }) return true
        return stack.any { frame ->
            val cls = frame.className.lowercase(Locale.ROOT)
            WORKER_KEYWORDS.any { it in cls }
        }
    }

    private fun threadStatePriority(state: Thread.State): Int = when (state) {
        Thread.State.BLOCKED -> 0
        Thread.State.RUNNABLE -> 1
        Thread.State.WAITING -> 2
        Thread.State.TIMED_WAITING -> 3
        else -> 4
    }

    private fun rotateFile(activeFile: File, prevFile: File) {
        runCatching {
            Files.move(activeFile.toPath(), prevFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            runCatching {
                if (prevFile.exists()) prevFile.delete()
                if (!activeFile.renameTo(prevFile)) {
                    activeFile.copyTo(prevFile, overwrite = true)
                    activeFile.delete()
                }
            }
        }
    }

    private fun truncateUtf8ToMaxBytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        // Keep the trailing portion up to maxBytes without splitting a multi-byte UTF-8 char
        var start = bytes.size - maxBytes
        while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) {
            start++
        }
        return String(bytes, start, bytes.size - start, StandardCharsets.UTF_8)
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "${bytes} B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
