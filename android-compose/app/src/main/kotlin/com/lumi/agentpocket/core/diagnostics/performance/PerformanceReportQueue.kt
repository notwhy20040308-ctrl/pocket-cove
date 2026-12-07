package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Atomic local disk queue & single-flight uploader for structured v1 performance reports
 * (`POST /api/app/performance/reports`).
 *
 * Guarantees per docs/designs/android-performance-diagnostics.md:
 * - GZIP bodies and atomic writes under the app-private directory.
 * - Successful uploads retain an empty receipt for queue statistics.
 * - Pending / Sent / Needs-Attention lifecycle; never deletes pending on timeout/5xx/network loss.
 * - Retains up to 32 MiB / 7 days, pruning sent files first.
 */
internal object PerformanceReportQueue {
    private const val DIR_NAME = "perf-reports"
    private const val PENDING_DIR = "pending"
    private const val SENT_DIR = "sent"
    private const val ATTENTION_DIR = "needs-attention"
    private const val LEGACY_SUFFIX = ".json"
    private const val BODY_SUFFIX = ".json.gz"
    private const val RECEIPT_SUFFIX = ".sent"
    private const val MAX_BYTES = 32L * 1024L * 1024L
    private const val MAX_AGE_MS = 7L * 86_400_000L
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    data class QueueStats(
        val pendingCount: Int = 0,
        val sentCount: Int = 0,
        val attentionCount: Int = 0,
        val droppedOnCapCount: Int = 0,
        val lastStatus: String = "",
    )

    private val uploadMutex = Mutex()
    private val fileLock = Any()
    private var uploadingFile: File? = null
    private var droppedOnCap = 0
    private var lastStatus = ""

    private val _stats = MutableStateFlow(QueueStats())
    val statsFlow: StateFlow<QueueStats> = _stats.asStateFlow()

    private fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME)

    private fun subDir(root: File, name: String): File =
        File(root, name).apply { mkdirs() }

    fun enqueueAtomic(context: Context, reportId: String, jsonText: String): File? =
        enqueueAtomic(rootDir(context), reportId, jsonText)

    internal fun enqueueAtomic(root: File, reportId: String, jsonText: String): File? {
        val safeId = reportId.replace(Regex("[^a-zA-Z0-9-]"), "").ifBlank { return null }
        return synchronized(fileLock) {
            migrateLegacyLocked(root)
            val pending = subDir(root, PENDING_DIR)
            val dst = File(pending, "$safeId$BODY_SUFFIX")
            val legacy = File(pending, "$safeId$LEGACY_SUFFIX")
            val ok = writeAtomically(dst) { tmp ->
                GZIPOutputStream(tmp.outputStream()).bufferedWriter(Charsets.UTF_8).use { it.write(jsonText) }
            }
            if (ok) {
                if (uploadingFile == dst || uploadingFile == legacy) uploadingFile = null
                legacy.delete()
            }
            pruneLocked(root)
            refreshStatsLocked(root)
            if (ok) dst else null
        }
    }

    fun refreshStats(context: Context) {
        synchronized(fileLock) {
            val root = rootDir(context)
            pruneLocked(root)
            migrateLegacyLocked(root)
            refreshStatsLocked(root)
        }
    }

    fun clearAll(context: Context) {
        synchronized(fileLock) {
            val root = rootDir(context)
            listOf(PENDING_DIR, SENT_DIR, ATTENTION_DIR).forEach { name ->
                subDir(root, name).listFiles()?.forEach { it.delete() }
            }
            if (uploadingFile?.parentFile?.parentFile == root) uploadingFile = null
            droppedOnCap = 0
            lastStatus = ""
            refreshStatsLocked(root)
        }
    }

    suspend fun flushPending(context: Context, store: PocketStore): Int =
        flushPending(rootDir(context)) { payload ->
            PocketHttp.request(context.applicationContext, store, "POST", "/api/app/performance/reports", payload)
        }

    internal suspend fun flushPending(root: File, upload: suspend (JSONObject) -> JSONObject): Int = withContext(Dispatchers.IO) {
        uploadMutex.withLock {
            val pendingFiles = synchronized(fileLock) {
                migrateLegacyLocked(root)
                pruneLocked(root)
                queueEntries(subDir(root, PENDING_DIR)).sortedBy { it.lastModified() }
            }
            var uploaded = 0
            for (file in pendingFiles) {
                val payload = synchronized(fileLock) {
                    if (!file.isFile) return@synchronized null
                    uploadingFile = file
                    val raw = try {
                        readBody(file)
                    } catch (_: IOException) {
                        // Keep unreadable reports queued for a later attempt.
                        uploadingFile = null
                        return@synchronized null
                    }
                    val decoded = runCatching { JSONObject(raw) }.getOrNull()
                    if (decoded == null) finishUploadLocked(root, file, ATTENTION_DIR, "invalid_json")
                    decoded
                } ?: continue
                try {
                    val res = upload(payload)
                    val status = res.optString("status")
                    if (res.optString("reportId") != entryId(file) ||
                        (status != "stored" && status != "alreadyStored")
                    ) {
                        recordStatus(root, "retry_later (unconfirmed_receipt)")
                        break
                    }
                    synchronized(fileLock) {
                        finishUploadLocked(root, file, SENT_DIR, "$status ${entryId(file).take(8)}")
                    }
                    uploaded++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (api: PocketHttp.ApiError) {
                    when (api.status) {
                        404 -> {
                            recordStatus(root, "gateway_v1_missing (HTTP 404)")
                            break
                        }
                        409, 422, 400 -> {
                            synchronized(fileLock) {
                                finishUploadLocked(root, file, ATTENTION_DIR, "HTTP ${api.status} ${api.code}")
                            }
                        }
                        else -> {
                            recordStatus(root, "retry_later (HTTP ${api.status})")
                            break
                        }
                    }
                } catch (err: Exception) {
                    recordStatus(root, "offline_queued (${err.javaClass.simpleName})")
                    break
                } finally {
                    synchronized(fileLock) { uploadingFile = null }
                }
            }
            synchronized(fileLock) {
                pruneLocked(root)
                refreshStatsLocked(root)
            }
            uploaded
        }
    }

    private fun finishUploadLocked(root: File, src: File, targetDirName: String, statusNote: String) {
        if (uploadingFile != src || !src.isFile) return
        uploadingFile = null
        val targetDir = subDir(root, targetDirName)
        val stored = if (targetDirName == SENT_DIR) {
            writeReceipt(src, File(targetDir, "${entryId(src)}$RECEIPT_SUFFIX"))
        } else {
            val dst = File(targetDir, "${entryId(src)}$BODY_SUFFIX")
            if (src.name.endsWith(BODY_SUFFIX)) {
                runCatching { atomicMove(src, dst) }.isSuccess
            } else {
                compressLegacy(src, dst)
            }
        }
        recordStatus(root, if (stored) statusNote else "retry_later (local_queue_write)")
    }

    private fun readBody(file: File): String =
        if (file.name.endsWith(BODY_SUFFIX)) {
            file.inputStream().use { input ->
                GZIPInputStream(input).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } else {
            file.readText(Charsets.UTF_8)
        }

    private fun atomicMove(src: File, dst: File) {
        Files.move(src.toPath(), dst.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun writeAtomically(dst: File, write: (File) -> Unit): Boolean {
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        return try {
            write(tmp)
            atomicMove(tmp, dst)
            true
        } catch (_: IOException) {
            false
        } finally {
            tmp.delete()
        }
    }

    private fun compressLegacy(src: File, dst: File): Boolean {
        if (!writeAtomically(dst) { tmp ->
                src.inputStream().use { input ->
                    GZIPOutputStream(tmp.outputStream()).use { output -> input.copyTo(output) }
                }
                Files.setLastModifiedTime(tmp.toPath(), FileTime.fromMillis(src.lastModified()))
            }) return false
        return src.delete()
    }

    private fun writeReceipt(src: File, dst: File): Boolean {
        if (!writeAtomically(dst) { tmp ->
                tmp.writeBytes(ByteArray(0))
                Files.setLastModifiedTime(tmp.toPath(), FileTime.fromMillis(src.lastModified()))
            }) return false
        return src.delete()
    }

    private fun migrateLegacyLocked(root: File) {
        val sent = subDir(root, SENT_DIR)
        for (dir in listOf(subDir(root, PENDING_DIR), subDir(root, ATTENTION_DIR), sent)) {
            for (legacy in dir.listFiles { f -> f.isFile && f.name.endsWith(LEGACY_SUFFIX) }.orEmpty()) {
                if (legacy == uploadingFile) continue
                val id = entryId(legacy)
                if (dir == sent) {
                    val receipt = File(dir, "$id$RECEIPT_SUFFIX")
                    if (receipt.isFile) legacy.delete() else writeReceipt(legacy, receipt)
                } else {
                    val compressed = File(dir, "$id$BODY_SUFFIX")
                    if (compressed.isFile) legacy.delete() else compressLegacy(legacy, compressed)
                }
            }
        }
    }

    private fun entryId(file: File): String =
        file.name.removeSuffix(BODY_SUFFIX).removeSuffix(LEGACY_SUFFIX).removeSuffix(RECEIPT_SUFFIX)

    private fun queueEntries(dir: File): List<File> {
        val currentSuffix = if (dir.name == SENT_DIR) RECEIPT_SUFFIX else BODY_SUFFIX
        return dir.listFiles { f -> f.isFile && (f.name.endsWith(currentSuffix) || f.name.endsWith(LEGACY_SUFFIX)) }
            .orEmpty()
            .sortedBy { it.name.endsWith(LEGACY_SUFFIX) }
            .distinctBy(::entryId)
    }

    private fun recordStatus(root: File, statusNote: String) {
        synchronized(fileLock) {
            lastStatus = "${TIME_FMT.format(Instant.now().atZone(ZoneId.systemDefault()))} · $statusNote"
            refreshStatsLocked(root)
        }
    }

    private fun pruneLocked(root: File) {
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        // The list keeps sent before attention before pending for size-based pruning.
        val files = listOf(SENT_DIR, ATTENTION_DIR, PENDING_DIR).flatMap { name ->
            subDir(root, name).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()
        }
        var totalBytes = files.sumOf { it.length() }
        fun remove(file: File) {
            if (file == uploadingFile) return
            val size = file.length()
            if (file.delete()) {
                totalBytes -= size
                if (file.parentFile?.name == PENDING_DIR && !file.name.endsWith(".tmp")) droppedOnCap++
            }
        }
        files.filter { it.lastModified() < cutoff }.forEach(::remove)
        if (totalBytes <= MAX_BYTES) return
        for (file in files) {
            if (file.isFile) remove(file)
            if (totalBytes <= MAX_BYTES) return
        }
    }

    private fun refreshStatsLocked(root: File) {
        _stats.value = QueueStats(
            pendingCount = queueEntries(subDir(root, PENDING_DIR)).size,
            sentCount = queueEntries(subDir(root, SENT_DIR)).size,
            attentionCount = queueEntries(subDir(root, ATTENTION_DIR)).size,
            droppedOnCapCount = droppedOnCap,
            lastStatus = lastStatus,
        )
    }
}
