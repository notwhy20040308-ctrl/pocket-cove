package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal suspend fun readPocketStudioDocument(context: Context, uri: Uri): ByteArray =
    withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IOException()
        descriptor.use {
            val length = descriptor.declaredLength
            if (length > POCKET_STUDIO_DOCUMENT_LIMIT) throw PocketStudioSizeException()
            descriptor.createInputStream().use { input ->
                pocketStudioReadBounded(input, length) { ensureActive() }
            }
        }
    }

internal suspend fun previewPocketStudioDocument(
    studio: PocketPackStudio,
    bytes: ByteArray,
    sources: List<PocketPack>
): Boolean {
    val candidate = withContext(Dispatchers.IO) { pocketStudioDocumentCandidate(bytes, sources) }
    return studio.preview(candidate)
}

internal fun copyPocketStudioAuthorRequest(context: Context, label: String, request: String) {
    checkNotNull(context.getSystemService(ClipboardManager::class.java))
        .setPrimaryClip(ClipData.newPlainText(label, request))
}

internal fun sharePocketStudioAuthorRequest(context: Context, label: String, request: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, label)
        putExtra(Intent.EXTRA_TEXT, request)
    }
    context.startActivity(Intent.createChooser(send, label))
}

internal suspend fun exportPocketStudioPack(context: Context, uri: Uri, pack: PocketPack) =
    withContext(Dispatchers.IO) {
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
        output.use { it.write(pack.archive) }
    }

internal fun pocketStudioFilename(pack: PocketPack) = "${pack.identity.id}.aptheme"

internal suspend fun sharePocketStudioPack(context: Context, pack: PocketPack) {
    val uri = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "attachment-previews/theme-studio/${pack.digest}")
        directory.mkdirs()
        val file = File(directory, pocketStudioFilename(pack))
        if (!file.isFile || file.length() != pack.archive.size.toLong()) {
            val temporary = File.createTempFile("pack-", ".tmp", directory)
            try {
                temporary.writeBytes(pack.archive)
                if (!temporary.renameTo(file)) throw IOException()
            } finally {
                temporary.delete()
            }
        }
        FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = POCKET_STUDIO_MIME
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, pocketStudioFilename(pack), uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null))
}

internal suspend fun <T> pocketStudioResult(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
