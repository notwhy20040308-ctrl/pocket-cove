package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder

internal const val BROWSER_PREVIEW_THUMB_MAX_PX = 320

internal data class BrowserFrame(
    val etag: String?,
    val bitmap: Bitmap?,
    val jpegBytes: ByteArray? = null,
) {
    /**
     * Decodes the full-resolution bitmap on demand when the user opens the expanded preview dialog,
     * keeping the compact 72x44dp card backed solely by its downsampled thumbnail bitmap.
     */
    fun decodeFullBitmap(): Bitmap? {
        val raw = jpegBytes ?: return bitmap
        return decodeBrowserFrameBitmap(raw, maxDimensionPx = 0) ?: bitmap
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BrowserFrame) return false
        return etag == other.etag &&
            bitmap == other.bitmap &&
            (jpegBytes === other.jpegBytes || (jpegBytes != null && other.jpegBytes != null && jpegBytes.contentEquals(other.jpegBytes)))
    }

    override fun hashCode(): Int {
        var result = etag?.hashCode() ?: 0
        result = 31 * result + (bitmap?.hashCode() ?: 0)
        result = 31 * result + (jpegBytes?.contentHashCode() ?: 0)
        return result
    }
}

internal fun computeBrowserFrameSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    maxDimensionPx: Int,
): Int {
    if (maxDimensionPx <= 0 || srcWidth <= 0 || srcHeight <= 0) return 1
    var sampleSize = 1
    val halfWidth = srcWidth / 2
    val halfHeight = srcHeight / 2
    while (halfWidth / sampleSize >= maxDimensionPx || halfHeight / sampleSize >= maxDimensionPx) {
        sampleSize *= 2
    }
    return sampleSize
}

internal fun decodeBrowserFrameBitmap(
    raw: ByteArray,
    maxDimensionPx: Int = BROWSER_PREVIEW_THUMB_MAX_PX,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = computeBrowserFrameSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
        if (maxDimensionPx > 0) {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
    }
    return BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
}

internal fun fetchBrowserFrame(
    context: Context,
    store: PocketStore,
    sessionId: String,
    etag: String?,
    maxDimensionPx: Int = BROWSER_PREVIEW_THUMB_MAX_PX,
): BrowserFrame? {
    val path = "/api/agents/sessions/${URLEncoder.encode(sessionId, "UTF-8")}/browser/frame"
    var failure: IOException? = null
    val routes = try { PocketHttp.orderedCandidatesForRequest(context, store) }
    catch (error: IOException) { throw error }
    catch (error: Exception) { throw IOException(error.message ?: "No gateway", error) }
    for (endpoint in routes) {
        val conn = try { PocketHttp.open(context, store, endpoint, path, "GET", 3000, 5000, MobileTransport.etag(etag)) }
        catch (error: IOException) { failure = error; continue }
        try {
            conn.instanceFollowRedirects = false
            when (MobileTransport.responseCode(conn)) {
                304 -> return BrowserFrame(etag, null)
                401, 403, 404 -> return null
                200 -> Unit
                else -> throw IOException("HTTP ${conn.responseCode}")
            }
            if (conn.contentType != "image/jpeg") throw IOException("Unexpected frame format")
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val chunk = ByteArray(8192)
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    if (bytes.size() + count > 192 * 1024) throw IOException("Frame too large")
                    bytes.write(chunk, 0, count)
                }
            }
            val raw = bytes.toByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) throw IOException("Invalid dimensions")
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = computeBrowserFrameSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
                if (maxDimensionPx > 0) {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            }
            val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOptions) ?: throw IOException("Invalid JPEG")
            return BrowserFrame(conn.getHeaderField("ETag"), bitmap, raw)
        } catch (error: IOException) {
            failure = error
        } finally { conn.disconnect() }
    }
    throw failure ?: IOException("No gateway")
}
