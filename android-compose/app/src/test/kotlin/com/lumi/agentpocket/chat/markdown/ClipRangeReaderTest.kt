package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClipRangeReaderTest {
    private val payload = ByteArray(620_000) { (it % 251).toByte() }
    private val path = "/api/agents/sessions/codex%3Atest/media/0123456789abcdefgh/clip"
    private val requests = mutableListOf<RichMediaTransport.Request>()
    private var etag = "\"v1\""
    private var statusCode = 206

    private val transport = object : RichMediaTransport {
        override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
            requests.add(request)
            assertEquals(path, request.path)
            val first = request.rangeStart!!.toInt()
            val end = minOf(request.rangeEnd!!.toInt(), payload.lastIndex)
            assertTrue(end - first < 256 * 1024)
            return object : RichMediaTransport.Response {
                override val status = statusCode
                override val contentLength = (end - first + 1).toLong()
                override val etag = this@ClipRangeReaderTest.etag
                override val contentType = "video/mp4"
                override val contentRange = "bytes $first-$end/${payload.size}"
                override val retryAfterSeconds: Long? = null
                override val errorCode = ""
                override fun openStream() = ByteArrayInputStream(payload, first, end - first + 1)
                override fun close() {}
            }
        }
    }

    @Test fun lazyOpenAndSeeksUseBoundedRangesAndSameStrongRevision() {
        ClipRangeReader(transport, path) { true }.use { reader ->
            assertTrue(requests.isEmpty())
            assertEquals(payload.size.toLong(), reader.size())
            val data = ByteArray(4)
            assertEquals(4, reader.read(24, data, 0, 4))
            assertArrayEquals(payload.copyOfRange(24, 28), data)
            assertEquals(1, requests.size)
            assertEquals(3, reader.read(payload.size - 3L, data, 0, 4))
            assertEquals(-1, reader.read(payload.size.toLong(), data, 0, 4))
            assertArrayEquals(payload.takeLast(3).toByteArray(), data.copyOf(3))
            assertNull(requests.first().ifRange)
            assertEquals(etag, requests.last().ifRange)
        }
    }

    @Test fun rejectsFullBodyChangedRevisionAndExpiredAccessOnSeek() {
        var valid = true
        val reader = ClipRangeReader(transport, path) { valid }
        statusCode = 200
        assertThrows(IOException::class.java) { reader.size() }
        statusCode = 206
        reader.size()
        etag = "\"v2\""
        assertThrows(IOException::class.java) { reader.read(400_000, ByteArray(1), 0, 1) }
        valid = false
        assertThrows(IOException::class.java) { reader.read(400_000, ByteArray(1), 0, 1) }
        reader.close()
        assertThrows(IOException::class.java) { reader.read(0, ByteArray(1), 0, 1) }
    }

    @Test fun dismissInterruptsAnOutstandingRange() {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val waiting = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                request.onConnect!!.invoke(Closeable { stopped.countDown() })
                started.countDown()
                assertTrue(stopped.await(2, TimeUnit.SECONDS))
                throw IOException("closed")
            }
        }
        val reader = ClipRangeReader(waiting, path) { true }
        val job = java.util.concurrent.FutureTask { runCatching { reader.size() }.isFailure }
        Thread(job).start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        reader.close()
        assertTrue(job.get(2, TimeUnit.SECONDS))
    }

    @Test fun onlyAdvertisedFormatsSurviveChatParsingAndRelativeSpans() {
        fun ref(kind: String, formats: List<String>) = PocketModels.parseRichRefs(JSONArray().put(
            JSONObject().put("kind",kind).put("start",0).put("end",4).put("mediaId","0123456789abcdefgh")
                .put("revision","v1").put("variants", JSONArray(formats)).put("sizeBytes",12000).put("durationMs",8400)
        ), "clip").single().relativeTo(0)
        assertFalse(ref("image", emptyList()).supportsLossless())
        assertFalse(ref("video", listOf("poster")).isPlayableClip)
        val video = ref("video", listOf("clip", "poster", "lossless"))
        assertTrue(video.supportsVariant(RichMediaVariant.POSTER))
        assertTrue(video.isPlayableClip)
        assertFalse(video.supportsLossless())
        assertEquals(8400L, video.durationMs)
        assertEquals(12000L, video.sizeBytes)
        assertTrue(ref("image", listOf("lossless")).supportsLossless())
    }
}
