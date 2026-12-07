package com.lumi.agentpocket

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import java.io.ByteArrayOutputStream

private const val PACKAGE_MIME = "application/vnd.pocketcove.theme+zip"
private const val ARCHIVE_LIMIT = 12 * 1024 * 1024

internal fun incomingPocketPack(intent: Intent?): Uri? {
    if (intent == null) return null
    val uri: Uri? = when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        else -> null
    }
    if (uri?.scheme != ContentResolver.SCHEME_CONTENT) return null
    val namedArchive = intent.action == Intent.ACTION_VIEW &&
        intent.type in setOf("application/zip", "application/octet-stream") &&
        uri.lastPathSegment.orEmpty().endsWith(".aptheme", ignoreCase = true)
    return uri.takeIf { intent.type == PACKAGE_MIME || namedArchive }
}

internal fun readIncomingPocketPack(resolver: ContentResolver, uri: Uri): ByteArray {
    val input = requireNotNull(resolver.openInputStream(uri)) { "Unable to open theme document" }
    return input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            require(count > 0 && output.size() + count <= ARCHIVE_LIMIT) { "Theme archive exceeds 12 MiB" }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
}
