package com.lumi.agentpocket

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

internal sealed class MediaGallerySaveResult {
    data class Saved(val displayName: String) : MediaGallerySaveResult()
    data class NeedsSafFallback(val displayName: String, val mimeType: String) : MediaGallerySaveResult()
    data class Failed(val message: String) : MediaGallerySaveResult()
}

internal object MediaExportHelper {
    private const val PREVIEW_CACHE_SUBDIR = "attachment-previews"
    private const val GALLERY_ALBUM_SUBDIR = "AgentPocket"
    private const val CLIP_COPY_CHUNK_BYTES = 256 * 1024
    private const val STALE_SHARE_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    internal fun sanitizeMediaFileName(
        rawName: String,
        defaultBase: String,
        defaultExtension: String,
    ): String {
        val extClean = defaultExtension.trim().trimStart('.').lowercase(Locale.ROOT)
        val leaf = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_")
            .trim()
            .trimStart('.')
            .take(80)
            .ifBlank { defaultBase }
        val existingExt = leaf.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val validExistingExt = existingExt.isNotEmpty() &&
            existingExt.length in 2..5 &&
            existingExt.all { it in 'a'..'z' || it in '0'..'9' } &&
            leaf.contains('.')
        if (extClean.isEmpty()) return leaf
        return if (validExistingExt) {
            if (existingExt == extClean) leaf else "${leaf.substringBeforeLast('.')}.$extClean"
        } else {
            "$leaf.$extClean"
        }
    }

    internal fun inferImageMimeAndExtension(
        file: File,
        requestedLossless: Boolean,
        displayName: String,
    ): Pair<String, String> {
        val header = ByteArray(12)
        val read = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        if (read >= 4 &&
            header[0] == 0x89.toByte() &&
            header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() &&
            header[3] == 0x47.toByte()
        ) {
            return "image/png" to "png"
        }
        if (read >= 3 &&
            header[0] == 0xFF.toByte() &&
            header[1] == 0xD8.toByte() &&
            header[2] == 0xFF.toByte()
        ) {
            return "image/jpeg" to "jpg"
        }
        if (read >= 12 &&
            header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() &&
            header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() &&
            header[11] == 'P'.code.toByte()
        ) {
            return "image/webp" to "webp"
        }
        if (read >= 4 &&
            header[0] == 'G'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == '8'.code.toByte()
        ) {
            return "image/gif" to "gif"
        }
        if (requestedLossless) return "image/png" to "png"
        val lower = displayName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".png") -> "image/png" to "png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg" to "jpg"
            lower.endsWith(".gif") -> "image/gif" to "gif"
            lower.endsWith(".heic") -> "image/heic" to "heic"
            else -> "image/webp" to "webp"
        }
    }

    internal fun extensionForMime(mimeType: String, isVideo: Boolean): String =
        when (mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-matroska" -> "mkv"
            else -> if (isVideo) "mp4" else "png"
        }

    suspend fun saveMediaToDeviceGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
        isVideo: Boolean,
    ): MediaGallerySaveResult = withContext(Dispatchers.IO) {
        if (!sourceFile.isFile || sourceFile.length() <= 0L) {
            return@withContext MediaGallerySaveResult.Failed(
                context.localizedString(R.string.media_lightbox_save_failed)
            )
        }
        val safeMime = mimeType.ifBlank { if (isVideo) "video/mp4" else "image/png" }
        val ext = extensionForMime(safeMime, isVideo)
        val safeName = sanitizeMediaFileName(
            rawName = displayName,
            defaultBase = if (isVideo) "video" else "image",
            defaultExtension = ext,
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext MediaGallerySaveResult.NeedsSafFallback(safeName, safeMime)
        }
        val resolver = context.contentResolver
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val relativeDir = (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) +
            "/$GALLERY_ALBUM_SUBDIR"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, safeMime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val insertedUri = runCatching { resolver.insert(collection, values) }.getOrNull()
            ?: return@withContext MediaGallerySaveResult.Failed(
                context.localizedString(R.string.media_lightbox_save_failed)
            )
        try {
            val out = resolver.openOutputStream(insertedUri)
                ?: throw IOException("Unable to open MediaStore output stream")
            out.use { output ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
                output.flush()
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            MediaGallerySaveResult.Saved(safeName)
        } catch (error: Exception) {
            runCatching { resolver.delete(insertedUri, null, null) }
            MediaGallerySaveResult.Failed(
                error.localizedMessage ?: context.localizedString(R.string.media_lightbox_save_failed)
            )
        }
    }

    suspend fun shareMediaFile(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
    ): Boolean {
        val shareTarget = withContext(Dispatchers.IO) {
            if (!sourceFile.isFile || sourceFile.length() <= 0L) return@withContext null
            val isVideo = mimeType.startsWith("video/", ignoreCase = true)
            val safeMime = mimeType.ifBlank { if (isVideo) "video/mp4" else "image/png" }
            val ext = extensionForMime(safeMime, isVideo)
            val safeName = sanitizeMediaFileName(
                rawName = displayName,
                defaultBase = if (isVideo) "video" else "image",
                defaultExtension = ext,
            )
            val previewDir = File(context.cacheDir, PREVIEW_CACHE_SUBDIR).apply { mkdirs() }
            pruneStaleShareFiles(previewDir)
            val targetFile = if (sourceFile.parentFile == previewDir && sourceFile.name.startsWith("share-")) {
                sourceFile
            } else {
                val dest = File(previewDir, "share-$safeName")
                val tmp = File(previewDir, "share-${System.nanoTime()}.tmp")
                try {
                    FileInputStream(sourceFile).use { input ->
                        FileOutputStream(tmp).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                            output.flush()
                        }
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    dest
                } catch (_: Exception) {
                    tmp.delete()
                    return@withContext null
                }
            }
            Triple(targetFile, safeName, safeMime)
        } ?: return false

        val (targetFile, safeName, safeMime) = shareTarget
        return withContext(Dispatchers.Main) {
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", targetFile)
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = safeMime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, safeName)
                    clipData = ClipData.newRawUri(safeName, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(
                    sendIntent,
                    context.localizedString(R.string.media_lightbox_share_chooser_title),
                )
                if (context !is Activity) {
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Streams a [ClipRangeReader] in 256 KiB chunks into `cacheDir/attachment-previews/` so a
     * streaming MP4 clip can be saved to the device gallery or shared via [FileProvider].
     */
    suspend fun materializeClipToCacheFile(
        context: Context,
        reader: ClipRangeReader,
        cacheKey: String,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val previewDir = File(context.cacheDir, PREVIEW_CACHE_SUBDIR).apply { mkdirs() }
        val keyDigest = RichMediaCacheKey.sha256Hex(cacheKey.toByteArray(StandardCharsets.UTF_8)).take(24)
        val target = File(previewDir, "clip-$keyDigest.mp4")
        val tmp = File(previewDir, "clip-$keyDigest-${System.nanoTime()}.part")
        var completed = false
        try {
            reader.use { source ->
                currentCoroutineContext().ensureActive()
                val totalBytes = source.size()
                if (totalBytes <= 0L || totalBytes > RichMediaVariant.CLIP.maxBytes) {
                    throw IOException("Clip size out of bounds: $totalBytes")
                }
                if (target.isFile && target.length() == totalBytes) {
                    onProgress(1f)
                    completed = true
                    return@withContext target
                }
                val buffer = ByteArray(CLIP_COPY_CHUNK_BYTES)
                var offset = 0L
                FileOutputStream(tmp).use { output ->
                    while (offset < totalBytes) {
                        currentCoroutineContext().ensureActive()
                        val want = minOf(CLIP_COPY_CHUNK_BYTES.toLong(), totalBytes - offset).toInt()
                        val read = source.read(offset, buffer, 0, want)
                        if (read <= 0) {
                            throw IOException("Unexpected end of clip stream at $offset/$totalBytes")
                        }
                        output.write(buffer, 0, read)
                        offset += read.toLong()
                        onProgress((offset.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                    }
                    output.flush()
                }
                if (offset != totalBytes || tmp.length() != totalBytes) {
                    throw IOException("Incomplete clip export: $offset/$totalBytes")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                completed = true
                target
            }
        } finally {
            if (!completed) {
                tmp.delete()
            }
        }
    }

    suspend fun copyFileToUri(context: Context, sourceFile: File, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val out = context.contentResolver.openOutputStream(uri) ?: error("Unable to open destination URI")
            out.use { output ->
                FileInputStream(sourceFile).use { input -> input.copyTo(output, bufferSize = 64 * 1024) }
                output.flush()
            }
        }.isSuccess
    }

    private fun pruneStaleShareFiles(previewDir: File) {
        val cutoff = System.currentTimeMillis() - STALE_SHARE_MAX_AGE_MS
        previewDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.startsWith("share-") || file.name.endsWith(".part")) &&
                file.lastModified() in 1L until cutoff
            ) {
                file.delete()
            }
        }
    }
}
