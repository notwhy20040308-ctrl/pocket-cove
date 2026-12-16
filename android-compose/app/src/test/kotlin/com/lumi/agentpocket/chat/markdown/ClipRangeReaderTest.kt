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

    @Test fun rangeReaderCachesRecentInterleavedBlocksAndRetriesTransientBusyResponses() {
        var failRemaining = 2
        val sleeps = mutableListOf<Long>()
        val flakyTransport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                if (failRemaining > 0) {
                    requests.add(request)
                    failRemaining--
                    return object : RichMediaTransport.Response {
                        override val status = 429
                        override val contentLength = 0L
                        override val etag = ""
                        override val contentType = "application/json"
                        override val contentRange = ""
                        override val retryAfterSeconds = 1L
                        override val errorCode = "RELAY_BUSY"
                        override fun openStream() = null
                        override fun close() {}
                    }
                }
                return transport.execute(request, isCancelled)
            }
        }
        ClipRangeReader(flakyTransport, path, sleepFn = { sleeps.add(it) }) { true }.use { reader ->
            val buf = ByteArray(16)
            // First read recovers after 2 transient 429 RELAY_BUSY responses
            assertEquals(16, reader.read(0, buf, 0, 16))
            assertArrayEquals(payload.copyOfRange(0, 16), buf)
            assertEquals(listOf(1000L, 1000L), sleeps)
            val afterFirst = requests.size
            // Interleaved read into block 2, then jump back to block 0 -> hits multi-block LRU (0 extra HTTP!)
            assertEquals(16, reader.read(524_288, buf, 0, 16))
            assertArrayEquals(payload.copyOfRange(524_288, 524_304), buf)
            assertEquals(afterFirst + 1, requests.size)
            assertEquals(16, reader.read(32, buf, 0, 16))
            assertArrayEquals(payload.copyOfRange(32, 48), buf)
            assertEquals("Block 0 must stay cached across interleaved track read", afterFirst + 1, requests.size)
        }
    }

    @Test fun loadClipFileStreamsOnceCoalescesPlayAndSaveAndResumesAfterDrop() = kotlinx.coroutines.runBlocking {
        val tempRoot = java.nio.file.Files.createTempDirectory("clip-cache-test").toFile()
        try {
            val cache = RichMediaCache(tempRoot, initialQuotaBytes = 16L * 1024L * 1024L)
            val clipBytes = ByteArray(180_000) { ((it * 7) % 251).toByte() }
            val futureIso = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 600_000L).toString()
            val msgJson = org.json.JSONObject()
                .put("id", "msg-1")
                .put("role", "assistant")
                .put("status", "final")
                .put("text", "render_1080p.mp4")
                .put(
                    "richRefs",
                    org.json.JSONArray().put(
                        org.json.JSONObject()
                            .put("start", 0)
                            .put("end", 16)
                            .put("kind", "video")
                            .put("label", "render_1080p.mp4")
                            .put("mediaId", "0123456789abcdefgh")
                            .put("revision", "rev-clip-1")
                            .put("expiresAt", futureIso)
                            .put("aspectRatio", 16.0 / 9.0)
                            .put("variants", org.json.JSONArray().put("poster").put("clip"))
                            .put("durationMs", 7000L)
                            .put("sizeBytes", clipBytes.size.toLong()),
                    ),
                )
            val clipRef = PocketModels.buildMapFromMessages("codex:test", listOf(msgJson)).turns[0].richRefs[0]
            assertTrue("Video ref should report playable clip", clipRef.isPlayableClip)
            val clipCalls = java.util.concurrent.atomic.AtomicInteger(0)
            var dropFirstAt = 65_536
            val streamTransport = object : RichMediaTransport {
                override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                    val call = clipCalls.incrementAndGet()
                    if (call == 1) {
                        // First call: transient 429 RELAY_BUSY -> client backs off and retries cleanly
                        return object : RichMediaTransport.Response {
                            override val status = 429
                            override val contentLength = 0L
                            override val etag = ""
                            override val contentType = "application/json"
                            override val contentRange = ""
                            override val retryAfterSeconds = 1L
                            override val errorCode = "RELAY_BUSY"
                            override fun openStream() = null
                            override fun close() {}
                        }
                    }
                    val start = request.rangeStart?.toInt() ?: 0
                    val isPartial = start > 0
                    val slice = if (!isPartial && dropFirstAt > 0) {
                        val cut = dropFirstAt
                        dropFirstAt = 0
                        clipBytes.copyOfRange(0, cut)
                    } else {
                        clipBytes.copyOfRange(start, clipBytes.size)
                    }
                    return object : RichMediaTransport.Response {
                        override val status = if (isPartial) 206 else 200
                        override val contentLength = if (isPartial) slice.size.toLong() else clipBytes.size.toLong()
                        override val etag = "\"clip-etag-v1\""
                        override val contentType = "video/mp4"
                        override val contentRange = if (isPartial) "bytes $start-${clipBytes.lastIndex}/${clipBytes.size}" else ""
                        override val retryAfterSeconds: Long? = null
                        override val errorCode = ""
                        override fun openStream() = ByteArrayInputStream(slice)
                        override fun close() {}
                    }
                }
            }
            val client = RichMediaClient(
                cache = cache,
                transport = streamTransport,
                scopeProvider = { "gw-1" },
                authScopeProvider = { "auth-1" },
                sleepFn = {},
            )
            // First attempt hits 429 -> retries -> receives truncated 200 -> saves partial .part + strong ETag
            val partialFail = client.loadClipFile("codex:test", "msg-1", clipRef)
            assertTrue("Truncated stream should fail cleanly keeping resume state", partialFail is RichMediaOutcome.Failed)
            // Second attempt resumes from byte 65_536 via single HTTP 206 and commits full clip
            val resumed = client.loadClipFile("codex:test", "msg-1", clipRef)
            assertTrue("Resume must succeed, got $resumed", resumed is RichMediaOutcome.Success)
            val savedFile = (resumed as RichMediaOutcome.Success).file
            assertArrayEquals(clipBytes, savedFile.readBytes())
            // Subsequent play/save/share calls hit local disk cache with 0 extra HTTP requests!
            val callsBeforeHit = clipCalls.get()
            val cached = client.loadClipFile("codex:test", "msg-1", clipRef)
            assertTrue(cached is RichMediaOutcome.Success && cached.fromCache)
            assertEquals("Cached clip replay/save must issue 0 network requests", callsBeforeHit, clipCalls.get())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
