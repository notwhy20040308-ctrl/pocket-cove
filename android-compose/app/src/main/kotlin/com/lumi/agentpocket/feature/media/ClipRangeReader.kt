package com.lumi.agentpocket

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Random access for the platform MP4 extractor. Only the current bounded block stays in memory. */
internal class ClipRangeReader(
    private val transport: RichMediaTransport,
    private val path: String,
    private val authorized: () -> Boolean
) : Closeable {
    private val closed = AtomicBoolean()
    private val connection = AtomicReference<Closeable?>()
    private var validator = ""
    private var length = -1L
    private var nextGrantCheckNanos = 0L
    private var blockStart = -1L
    private var block = ByteArray(0)

    @Synchronized fun size(): Long {
        checkOpen()
        if (length < 0) load(0)
        return length
    }

    @Synchronized fun read(position: Long, destination: ByteArray, offset: Int, size: Int): Int {
        checkOpen()
        require(position >= 0 && offset in 0..destination.size && size in 0..(destination.size - offset))
        if (size == 0) return 0
        if (length >= 0 && position >= length) return -1
        if (position < blockStart || position >= blockStart + block.size) {
            if (length < 0 && position > 0) size()
            if (length >= 0 && position >= length) return -1
            load(position)
        }
        checkOpen()
        val index = (position - blockStart).toInt()
        val count = minOf(size, block.size - index)
        block.copyInto(destination, offset, index, index + count)
        return count
    }

    private fun load(position: Long) {
        val start = position / BLOCK * BLOCK
        val end = minOf(start + BLOCK - 1, if (length >= 0) length - 1 else Long.MAX_VALUE)
        checkOpen(force = true)
        val request = RichMediaTransport.Request(path, rangeStart = start, rangeEnd = end,
            ifRange = validator.ifEmpty { null }, onConnect = { socket ->
                connection.set(socket)
                if (closed.get()) connection.getAndSet(null)?.close()
            })
        try {
            transport.execute(request, closed::get).use { response ->
                checkOpen()
                val range = RichMediaClient.parseContentRange(response.contentRange)
                if (response.status != 206 || !response.contentType.substringBefore(';').trim().equals("video/mp4", true) ||
                    range == null || range.start != start || range.total > RichMediaVariant.CLIP.maxBytes ||
                    range.end != minOf(end, range.total - 1) || (length >= 0 && length != range.total) ||
                    !RichMediaCache.isStrongEtag(response.etag) || (validator.isNotEmpty() && response.etag != validator)) {
                    throw IOException("Clip range or revision changed")
                }
                val bytes = ByteArray((range.end - range.start + 1).toInt())
                if (response.contentLength >= 0 && response.contentLength != bytes.size.toLong()) throw IOException("Invalid clip length")
                val stream = response.openStream() ?: throw IOException("Missing clip body")
                stream.use {
                    var written = 0
                    while (written < bytes.size) {
                        checkOpen()
                        val n = it.read(bytes, written, bytes.size - written)
                        if (n <= 0) throw IOException("Incomplete clip range")
                        written += n
                    }
                }
                checkOpen()
                length = range.total
                validator = response.etag
                blockStart = start
                block = bytes
            }
        } finally {
            connection.set(null)
        }
    }

    private fun checkOpen(force: Boolean = false) {
        if (closed.get()) throw IOException("Clip closed")
        val now = System.nanoTime()
        if (force || nextGrantCheckNanos == 0L || now - nextGrantCheckNanos >= 0L) {
            if (!authorized()) throw IOException("Clip authorization expired")
            nextGrantCheckNanos = now + 250_000_000L
        }
    }

    override fun close() {
        closed.set(true)
        connection.getAndSet(null)?.close()
    }

    private companion object { const val BLOCK = 256 * 1024L }
}
