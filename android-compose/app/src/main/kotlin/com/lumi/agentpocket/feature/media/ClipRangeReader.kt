package com.lumi.agentpocket

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Random access for the platform MP4 extractor with a bounded multi-block LRU window
 * (at most 8 × 256 KiB = 2 MiB) and Retry-After backoff for transient 429/503 responses.
 */
internal class ClipRangeReader(
    private val transport: RichMediaTransport,
    private val path: String,
    private val sleepFn: (Long) -> Unit = Thread::sleep,
    private val authorized: () -> Boolean
) : Closeable {
    private val closed = AtomicBoolean()
    private val connection = AtomicReference<Closeable?>()
    private var validator = ""
    private var length = -1L
    private var nextGrantCheckNanos = 0L
    private val blockCache = object : LinkedHashMap<Long, ByteArray>(MAX_CACHED_BLOCKS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_CACHED_BLOCKS
    }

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
        val blockStart = (position / BLOCK) * BLOCK
        var block = blockCache[blockStart]
        if (block == null) {
            if (length < 0 && position > 0) size()
            if (length >= 0 && position >= length) return -1
            block = load(position)
        }
        checkOpen()
        val index = (position - blockStart).toInt()
        if (index >= block.size) return -1
        val count = minOf(size, block.size - index)
        block.copyInto(destination, offset, index, index + count)
        return count
    }

    private fun load(position: Long): ByteArray {
        val start = (position / BLOCK) * BLOCK
        val end = minOf(start + BLOCK - 1, if (length >= 0) length - 1 else Long.MAX_VALUE)
        var transientAttempt = 0
        while (true) {
            checkOpen(force = true)
            val request = RichMediaTransport.Request(
                path = path,
                rangeStart = start,
                rangeEnd = end,
                ifRange = validator.ifEmpty { null },
                onConnect = { socket ->
                    connection.set(socket)
                    if (closed.get()) connection.getAndSet(null)?.close()
                }
            )
            var retryWaitMs: Long? = null
            try {
                transport.execute(request, closed::get).use { response ->
                    checkOpen()
                    if ((response.status == 429 || response.status == 503) && transientAttempt < MAX_TRANSIENT_RETRIES) {
                        transientAttempt++
                        retryWaitMs = ((response.retryAfterSeconds ?: 1L) * 1000L).coerceIn(250L, 2_500L)
                        return@use
                    }
                    val range = RichMediaClient.parseContentRange(response.contentRange)
                    if (response.status != 206 || !response.contentType.substringBefore(';').trim().equals("video/mp4", true) ||
                        range == null || range.start != start || range.total > RichMediaVariant.CLIP.maxBytes ||
                        range.end != minOf(end, range.total - 1) || (length >= 0 && length != range.total) ||
                        !RichMediaCache.isStrongEtag(response.etag) || (validator.isNotEmpty() && response.etag != validator)
                    ) {
                        throw IOException("Clip range or revision changed")
                    }
                    val bytes = ByteArray((range.end - range.start + 1).toInt())
                    if (response.contentLength >= 0 && response.contentLength != bytes.size.toLong()) {
                        throw IOException("Invalid clip length")
                    }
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
                    blockCache[start] = bytes
                    return bytes
                }
            } finally {
                connection.set(null)
            }
            if (retryWaitMs != null) {
                checkOpen(force = true)
                try {
                    sleepFn(retryWaitMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Clip retry interrupted")
                }
            }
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

    private companion object {
        const val BLOCK = 256 * 1024L
        const val MAX_CACHED_BLOCKS = 8
        const val MAX_TRANSIENT_RETRIES = 3
    }
}
