package com.lumi.agentpocket

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class RichMediaCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeResponse(
        override val status: Int,
        private val body: ByteArray? = null,
        override val contentLength: Long = body?.size?.toLong() ?: -1L,
        override val etag: String = "",
        override val contentType: String = "image/webp",
        override val contentRange: String = "",
        override val retryAfterSeconds: Long? = null,
        override val errorCode: String = "",
        private val failAfterBytes: Int = -1
    ) : RichMediaTransport.Response {
        override fun openStream(): InputStream? {
            val data = body ?: return null
            if (failAfterBytes < 0) return ByteArrayInputStream(data)
            return object : InputStream() {
                private var pos = 0
                override fun read(): Int {
                    if (pos >= failAfterBytes) throw java.io.IOException("Simulated mid-stream drop")
                    return if (pos >= data.size) -1 else data[pos++].toInt() and 0xff
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= failAfterBytes) throw java.io.IOException("Simulated mid-stream drop")
                    if (pos >= data.size) return -1
                    val allowed = minOf(len, failAfterBytes - pos, data.size - pos)
                    System.arraycopy(data, pos, b, off, allowed)
                    pos += allowed
                    return allowed
                }
            }
        }
        override fun close() {}
    }

    @Test fun losslessPngRequiresDeclarationAndRevalidatesBeforeReopening() = runBlocking {
        val raster = java.awt.image.BufferedImage(2, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        raster.setRGB(1, 0, 0xff123456.toInt())
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(raster, "png", it) }.toByteArray()
        val requests = mutableListOf<RichMediaTransport.Request>()
        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                requests += request
                return if (request.ifNoneMatch != null) FakeResponse(304, etag = "\"png-v1\"")
                    else FakeResponse(200, png, etag = "\"png-v1\"", contentType = "image/png")
            }
        }
        val cache = RichMediaCache(tempFolder.newFolder("png"))
        val client = RichMediaClient(cache, transport, { "gateway" })
        val legacy = client.loadFullBitmap("codex:s", "m", sampleRef(), variant = RichMediaVariant.LOSSLESS)
        assertTrue(legacy.second is RichMediaOutcome.Failed)
        assertTrue(requests.isEmpty())
        val input = org.json.JSONObject().put("start",0).put("end",1).put("kind","image")
            .put("mediaId",sampleRef().mediaId).put("revision","v1").put("variants",org.json.JSONArray().put("lossless"))
        val ref = PocketModels.parseRichRefs(org.json.JSONArray().put(input), "x").single()
        repeat(2) {
            val result = client.loadFullBitmap("codex:s", "m", ref, variant = RichMediaVariant.LOSSLESS).second
            assertArrayEquals(png, (result as RichMediaOutcome.Success).file.readBytes())
        }
        assertTrue(requests.all { it.path.endsWith("/lossless") })
        assertEquals(listOf(null, "\"png-v1\""), requests.map { it.ifNoneMatch })
    }

    private fun sampleRef(
        mediaId: String = "H2IspQqOmaAR7hnwOHH1WQ",
        revision: String = "a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1",
        expiresAtMs: Long = Long.MAX_VALUE
    ) = PocketModels.RichMediaRef(
        0,
        3,
        "image",
        "结果图",
        mediaId,
        revision,
        "",
        expiresAtMs,
        1.5f,
        "",
        true
    )

    private fun writeEntry(
        cache: RichMediaCache,
        sessionId: String,
        revision: String,
        variant: RichMediaVariant,
        size: Int,
        etag: String = "\"etag-$revision\""
    ): Pair<RichMediaCacheKey, File> {
        val key = RichMediaCacheKey("gw:1", "default", sessionId, revision, variant)
        val reservation = cache.reserve(key, size.toLong())
        assertNotNull("Expected reservation for $revision ($size bytes)", reservation)
        reservation!!.partFile.writeBytes(ByteArray(size) { (it % 251).toByte() })
        val file = cache.commit(reservation, size.toLong(), etag, "image/webp", 0L)
        assertNotNull("Expected commit for $revision", file)
        return key to file!!
    }

    @Test
    fun quotaTiersMatchP0SpecAndDefaultTo192MiB() {
        assertEquals(RichMediaCacheQuota.MB_192, RichMediaCacheQuota.DEFAULT)
        assertEquals(150L * 1024L * 1024L, RichMediaCacheQuota.MB_150.bytes)
        assertEquals(192L * 1024L * 1024L, RichMediaCacheQuota.MB_192.bytes)
        assertEquals(256L * 1024L * 1024L, RichMediaCacheQuota.MB_256.bytes)
        assertEquals(RichMediaCacheQuota.MB_150, RichMediaCacheQuota.parse("150"))
        assertEquals(RichMediaCacheQuota.MB_192, RichMediaCacheQuota.parse("192"))
        assertEquals(RichMediaCacheQuota.MB_256, RichMediaCacheQuota.parse("256"))
        assertEquals(RichMediaCacheQuota.MB_192, RichMediaCacheQuota.parse("unknown"))
        assertEquals(48L * 1024L * 1024L, RichMediaCache(tempFolder.newFolder("q192"), RichMediaCacheQuota.MB_192.bytes).thumbSoftTargetBytes())
    }

    @Test
    fun startupCleansPartFilesAndUsesDigestOnlyFilenames() {
        val root = tempFolder.newFolder("startup_clean")
        val thumbDir = File(root, "thumb").apply { mkdirs() }
        val fullDir = File(root, "full").apply { mkdirs() }
        val orphanThumbPart = File(thumbDir, "deadbeef.abc.part").apply { writeBytes(ByteArray(128)) }
        val orphanFullPart = File(fullDir, "cafebabe.xyz.part").apply { writeBytes(ByteArray(256)) }

        val cache = RichMediaCache(root, initialQuotaBytes = 100_000L)
        assertFalse(orphanThumbPart.exists())
        assertFalse(orphanFullPart.exists())

        val (key, savedFile) = writeEntry(cache, "codex:secret-session", "rev-secret-path", RichMediaVariant.THUMB, 1024)
        assertTrue(savedFile.name.matches(Regex("^[0-9a-f]{64}\\.bin$")))
        assertFalse(savedFile.name.contains("codex"))
        assertFalse(savedFile.name.contains("secret"))
        assertEquals(key.hash + ".bin", savedFile.name)
    }

    @Test
    fun enforcesHardCapSoftTargetPriorityAndQuotaResizeWithPinnedFiles() {
        var now = 1_000L
        val root = tempFolder.newFolder("lru_soft_target")
        // Use 40 KiB quota -> thumb soft target = 10 KiB, full soft target = 30 KiB
        val cache = RichMediaCache(root, initialQuotaBytes = 40_000L, clock = { now })

        // Fill thumb beyond its 10 KiB soft target (3 x 6 KiB = 18 KiB)
        now = 1_000L; val (t1, _) = writeEntry(cache, "s1", "t1", RichMediaVariant.THUMB, 6_000)
        now = 2_000L; val (t2, _) = writeEntry(cache, "s1", "t2", RichMediaVariant.THUMB, 6_000)
        now = 3_000L; val (t3, _) = writeEntry(cache, "s1", "t3", RichMediaVariant.THUMB, 6_000)
        // Re-access t1 so t2 becomes oldest thumb!
        now = 4_000L; assertNotNull(cache.getCachedFile(t1, "s1", 0L))

        // Add full item (20 KiB -> total 38 KiB <= 40 KiB, full under 30 KiB soft target)
        now = 5_000L; val (f1, _) = writeEntry(cache, "s1", "f1", RichMediaVariant.FULL, 20_000)
        assertEquals(38_000L, cache.usageSnapshot().totalBytes)

        // Add another 8 KiB full item -> total would be 46 KiB > 40 KiB.
        // Because thumb (18 KiB) exceeds soft target (10 KiB) while full (20 KiB) is under 30 KiB,
        // LRU thumb (t2) MUST be evicted first while f1 and frequently-accessed t1 survive!
        now = 6_000L; val (f2, _) = writeEntry(cache, "s1", "f2", RichMediaVariant.FULL, 8_000)
        assertTrue(cache.usageSnapshot().totalBytes <= 40_000L)
        assertNull("Oldest thumb t2 should be evicted first when thumb > soft target", cache.getCachedFile(t2, "s1", 0L))
        assertNotNull("Recently accessed t1 should remain", cache.getCachedFile(t1, "s1", 0L))
        assertNotNull("Full f1 under soft target should remain", cache.getCachedFile(f1, "s1", 0L))
        assertNotNull("New f2 should be cached", cache.getCachedFile(f2, "s1", 0L))

        // Raise quota -> can cache more immediately
        cache.setQuotaBytes(80_000L)
        now = 7_000L; val (f3, _) = writeEntry(cache, "s1", "f3", RichMediaVariant.FULL, 25_000)
        assertTrue(cache.usageSnapshot().totalBytes > 40_000L)
        assertNotNull(cache.getCachedFile(f3, "s1", 0L))

        // Pin f3 (currently viewed in lightbox), then lower quota to 20 KiB.
        // Unpinned entries evict immediately; pinned f3 survives until unpinned, then converges <= 20 KiB!
        cache.pin(f3.hash)
        cache.setQuotaBytes(20_000L)
        assertNotNull("Pinned f3 must remain while viewed", cache.getCachedFile(f3, "s1", 0L))
        cache.unpin(f3.hash)
        assertTrue("After unpinning, total must converge <= 20 KiB", cache.usageSnapshot().totalBytes <= 20_000L)
        assertNull("f3 exceeds 20 KiB cap so must be evicted once released", cache.getCachedFile(f3, "s1", 0L))
    }

    @Test
    fun clearCacheGenerationBlocksInFlightWriteBack() {
        val root = tempFolder.newFolder("gen_guard")
        val cache = RichMediaCache(root, initialQuotaBytes = 200_000L)
        val key = RichMediaCacheKey("gw:1", "default", "s1", "rev-inflight", RichMediaVariant.THUMB)

        val genBefore = cache.currentGeneration()
        val res = cache.reserve(key, 2048, expectedGeneration = genBefore)
        assertNotNull(res)
        res!!.partFile.writeBytes(ByteArray(2048) { 7 })

        // User clears cache while download is in-flight
        cache.clearAll()
        assertEquals(0L, cache.usageSnapshot().totalBytes)

        // In-flight commit MUST be rejected and .part deleted
        val committed = cache.commit(res, 2048, "\"etag1\"", "image/webp", 0L)
        assertNull(committed)
        assertFalse(res.partFile.exists())
        assertEquals(0L, cache.usageSnapshot().totalBytes)
        assertNull(cache.getCachedFile(key, "s1", 0L))
    }

    @Test
    fun coldScrollNeverFetchesFullAnd304ReusesOrRefetchesOnceIfMissing() = runBlocking {
        val root = tempFolder.newFolder("client_304")
        var now = 10_000L
        val cache = RichMediaCache(root, initialQuotaBytes = 500_000L, clock = { now })
        val requests = CopyOnWriteArrayList<RichMediaTransport.Request>()
        val thumbPayload = ByteArray(1024) { 42 }
        val responseQueue = ArrayDeque<FakeResponse>()

        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                requests.add(request)
                return responseQueue.removeFirst()
            }
        }
        val client = RichMediaClient(
            cache = cache,
            transport = transport,
            scopeProvider = { "gw:test" },
            clock = { now },
            sleepFn = {}
        )

        // 1) Initial thumb fetch -> 200 OK
        val ref = sampleRef(expiresAtMs = 100_000L)
        responseQueue.addLast(FakeResponse(status = 200, body = thumbPayload, etag = "\"strong-thumb-1\""))
        val first = client.fetchThumb("codex:fixture", "msg-1", ref)
        assertTrue(first is RichMediaOutcome.Success)
        assertFalse((first as RichMediaOutcome.Success).fromCache)
        assertTrue(requests.all { it.path.endsWith("/thumb") })
        assertEquals(0, requests.count { it.path.endsWith("/full") })

        // 2) Revalidate with 304 Not Modified -> sends If-None-Match and reuses disk file
        now = 20_000L
        responseQueue.addLast(FakeResponse(status = 304, body = null, etag = "\"strong-thumb-1\""))
        val revalidated = client.fetchThumb("codex:fixture", "msg-1", ref, forceRevalidate = true)
        assertTrue(revalidated is RichMediaOutcome.Success)
        assertTrue((revalidated as RichMediaOutcome.Success).notModifiedRevalidated)
        assertEquals("\"strong-thumb-1\"", requests.last().ifNoneMatch)

        // 3) Simulate OS purging local file on disk -> 304 triggers automatic unconditional re-fetch ONCE
        revalidated.file.delete()
        responseQueue.addLast(FakeResponse(status = 304, body = null, etag = "\"strong-thumb-1\""))
        responseQueue.addLast(FakeResponse(status = 200, body = thumbPayload, etag = "\"strong-thumb-2\""))
        val recovered = client.fetchThumb("codex:fixture", "msg-1", ref, forceRevalidate = true)
        assertTrue(recovered is RichMediaOutcome.Success)
        assertTrue((recovered as RichMediaOutcome.Success).file.isFile)
        assertNull("Unconditional fallback after missing 304 must omit If-None-Match", requests.last().ifNoneMatch)
        assertEquals(0, requests.count { it.path.endsWith("/full") })
    }

    @Test
    fun http410And404TriggerSingleSourceRefreshAndNeverFallbackToFull() = runBlocking {
        val root = tempFolder.newFolder("client_410")
        val cache = RichMediaCache(root, initialQuotaBytes = 500_000L)
        val paths = CopyOnWriteArrayList<String>()
        val refreshCount = AtomicInteger(0)

        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                paths.add(request.path)
                return FakeResponse(status = 410, errorCode = "MEDIA_GONE")
            }
        }
        val client = RichMediaClient(
            cache = cache,
            transport = transport,
            scopeProvider = { "gw:test" },
            onSourceMessageRefresh = { _, _ ->
                refreshCount.incrementAndGet()
                true
            },
            sleepFn = {}
        )

        val ref = sampleRef()
        val first = client.fetchThumb("codex:fixture", "msg-1", ref)
        val second = client.fetchThumb("codex:fixture", "msg-1", ref)

        assertTrue(first is RichMediaOutcome.GoneOrNotFound)
        assertEquals(410, (first as RichMediaOutcome.GoneOrNotFound).status)
        assertEquals("MEDIA_GONE", first.code)
        assertTrue(first.triggeredRefresh)

        assertTrue(second is RichMediaOutcome.GoneOrNotFound)
        assertFalse("Second 410 for same ref must NOT loop source refresh", (second as RichMediaOutcome.GoneOrNotFound).triggeredRefresh)
        assertEquals(1, refreshCount.get())
        assertEquals(0, paths.count { it.endsWith("/full") })
    }

    @Test
    fun fullSupportsStrongIfRangeResume429BackoffAndCoalescing() = runBlocking {
        val root = tempFolder.newFolder("client_resume_429")
        val cache = RichMediaCache(root, initialQuotaBytes = 1_000_000L)
        val fullPayload = ByteArray(10_000) { (it % 199).toByte() }
        val seenRequests = CopyOnWriteArrayList<RichMediaTransport.Request>()
        val sleptMs = CopyOnWriteArrayList<Long>()
        val queue = ArrayDeque<FakeResponse>()

        // Attempt 1: interrupted after 4000 bytes with strong ETag -> retains partial
        queue.addLast(FakeResponse(status = 200, body = fullPayload, contentLength = 10_000L, etag = "\"full-strong-1\"", failAfterBytes = 4_000))
        // Attempt 2: 429 Retry-After: 2 -> sleeps 2000ms -> then 206 Partial Content for bytes 4000-9999/10000
        queue.addLast(FakeResponse(status = 429, retryAfterSeconds = 2L, errorCode = "MEDIA_BUSY"))
        queue.addLast(
            FakeResponse(
                status = 206,
                body = fullPayload.copyOfRange(4_000, 10_000),
                contentLength = 6_000L,
                etag = "\"full-strong-1\"",
                contentRange = "bytes 4000-9999/10000"
            )
        )

        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                seenRequests.add(request)
                return queue.removeFirst()
            }
        }
        val client = RichMediaClient(
            cache = cache,
            transport = transport,
            scopeProvider = { "gw:test" },
            sleepFn = { ms -> sleptMs.add(ms) }
        )
        val ref = sampleRef()

        val firstAttempt = client.fetchFull("codex:fixture", "msg-1", ref)
        assertTrue(firstAttempt is RichMediaOutcome.Failed)

        val resumed = client.fetchFull("codex:fixture", "msg-1", ref)
        assertTrue(resumed is RichMediaOutcome.Success)
        val saved = (resumed as RichMediaOutcome.Success).file
        assertArrayEquals(fullPayload, saved.readBytes())
        assertEquals(listOf(2_000L), sleptMs)
        assertEquals(4_000L, seenRequests.last().rangeStart)
        assertEquals("\"full-strong-1\"", seenRequests.last().ifRange)

        // Coalescing check: 4 concurrent thumb callers trigger only 1 network request
        val thumbCalls = AtomicInteger(0)
        val coalescingClient = RichMediaClient(
            cache = RichMediaCache(tempFolder.newFolder("coalesce"), initialQuotaBytes = 500_000L),
            transport = object : RichMediaTransport {
                override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                    thumbCalls.incrementAndGet()
                    Thread.sleep(60)
                    return FakeResponse(status = 200, body = ByteArray(512) { 9 }, etag = "\"coalesce-1\"")
                }
            },
            scopeProvider = { "gw:test" }
        )
        val results = (1..4).map {
            async { coalescingClient.fetchThumb("codex:fixture", "msg-c", sampleRef(revision = "rev-coalesce")) }
        }.awaitAll()
        assertTrue(results.all { it is RichMediaOutcome.Success })
        assertEquals("Concurrent same-key downloads must coalesce into 1 network request", 1, thumbCalls.get())
    }

    @Test
    fun rejectsUnknownOrOverBudgetThumbLengthBeforeWriting() = runBlocking {
        val root = tempFolder.newFolder("over_budget")
        val cache = RichMediaCache(root, initialQuotaBytes = 500_000L)
        val queue = ArrayDeque<FakeResponse>()
        queue.addLast(FakeResponse(status = 200, body = ByteArray(100), contentLength = -1L, etag = "\"unk\""))
        queue.addLast(FakeResponse(status = 200, body = ByteArray(70_000), contentLength = 70_000L, etag = "\"big\""))

        val client = RichMediaClient(
            cache = cache,
            transport = object : RichMediaTransport {
                override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean) = queue.removeFirst()
            },
            scopeProvider = { "gw:test" }
        )

        val unknownOutcome = client.fetchThumb("codex:fixture", "m1", sampleRef(revision = "rev-u"))
        assertTrue(unknownOutcome is RichMediaOutcome.Failed)
        val oversizedOutcome = client.fetchThumb("codex:fixture", "m2", sampleRef(revision = "rev-b"))
        assertTrue(oversizedOutcome is RichMediaOutcome.Failed)
        assertEquals(0L, cache.usageSnapshot().totalBytes)
    }

    @Test
    fun http503SourceUnavailableRetriesSameMediaIdWithRetryAfterAndDoesNotRefreshSource() = runBlocking {
        val root = tempFolder.newFolder("client_503")
        val cache = RichMediaCache(root, initialQuotaBytes = 500_000L)
        val seenPaths = CopyOnWriteArrayList<String>()
        val sleptMs = CopyOnWriteArrayList<Long>()
        val refreshCount = AtomicInteger(0)
        val payload = ByteArray(1024) { 17 }
        val queue = ArrayDeque<FakeResponse>()
        queue.addLast(FakeResponse(status = 503, retryAfterSeconds = 3L, errorCode = "MEDIA_SOURCE_UNAVAILABLE"))
        queue.addLast(FakeResponse(status = 200, body = payload, etag = "\"recovered-503\""))

        val client = RichMediaClient(
            cache = cache,
            transport = object : RichMediaTransport {
                override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                    seenPaths.add(request.path)
                    return queue.removeFirst()
                }
            },
            scopeProvider = { "gw:test" },
            onSourceMessageRefresh = { _, _ ->
                refreshCount.incrementAndGet()
                true
            },
            sleepFn = { ms -> sleptMs.add(ms) }
        )

        val ref = sampleRef(mediaId = "H2IspQqOmaAR7hnwOHH1WQ", revision = "rev-503")
        val outcome = client.fetchThumb("codex:fixture", "msg-503", ref)

        assertTrue(outcome is RichMediaOutcome.Success)
        assertArrayEquals(payload, (outcome as RichMediaOutcome.Success).file.readBytes())
        assertEquals(listOf(3_000L), sleptMs)
        assertEquals(0, refreshCount.get())
        assertEquals(2, seenPaths.size)
        assertEquals(seenPaths[0], seenPaths[1])
        assertTrue(seenPaths[0].contains("/media/H2IspQqOmaAR7hnwOHH1WQ/thumb"))
    }
}
