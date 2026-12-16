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

    @Test fun losslessPngRequiresDeclarationAndReusesLocalCacheAcrossMediaIdRotation() = runBlocking {
        val raster = java.awt.image.BufferedImage(2, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        raster.setRGB(1, 0, 0xff123456.toInt())
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(raster, "png", it) }.toByteArray()
        val requests = mutableListOf<RichMediaTransport.Request>()
        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                requests += request
                return FakeResponse(200, png, etag = "\"png-v1\"", contentType = "image/png")
            }
        }
        var now = 10_000L
        val cache = RichMediaCache(tempFolder.newFolder("png"), clock = { now })
        val client = RichMediaClient(cache, transport, { "gateway" }, clock = { now })
        val legacy = client.loadFullBitmap("codex:s", "m", sampleRef(), variant = RichMediaVariant.LOSSLESS)
        assertTrue(legacy.second is RichMediaOutcome.Failed)
        assertTrue(requests.isEmpty())
        fun makePngRef(mediaId: String, expiresAtMs: Long): PocketModels.RichMediaRef {
            val input = org.json.JSONObject()
                .put("start", 0)
                .put("end", 1)
                .put("kind", "image")
                .put("mediaId", mediaId)
                .put("revision", "v1")
                .put("expiresAt", java.time.Instant.ofEpochMilli(expiresAtMs).toString())
                .put("variants", org.json.JSONArray().put("lossless"))
            return PocketModels.parseRichRefs(org.json.JSONArray().put(input), "x").single()
        }
        val firstRef = makePngRef("H2IspQqOmaAR7hnwOHH1WQ", now + 900_000L)
        val first = client.loadFullBitmap("codex:s", "m", firstRef, variant = RichMediaVariant.LOSSLESS).second
        assertArrayEquals(png, (first as RichMediaOutcome.Success).file.readBytes())
        assertFalse(first.fromCache)

        // Advance past 15-min grant TTL and rotate ephemeral mediaId: must still hit local cache with 0 network calls!
        now += 86_400_000L
        val rotatedExpiredRef = makePngRef("Z9OtherGrantId01234567", now - 60_000L)
        val reopened = client.loadFullBitmap("codex:s", "m", rotatedExpiredRef, variant = RichMediaVariant.LOSSLESS).second
        assertTrue(reopened is RichMediaOutcome.Success && reopened.fromCache)
        assertArrayEquals(png, (reopened as RichMediaOutcome.Success).file.readBytes())
        assertEquals(1, requests.size)
        assertTrue(requests.single().path.endsWith("/lossless"))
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

    @Test
    fun cachedImagesAndVideosSurviveExpiryMediaIdRotationAndAppRestart() = runBlocking {
        val root = tempFolder.newFolder("persist_restart_expiry")
        var now = 1_700_000_000_000L
        val requests = CopyOnWriteArrayList<String>()
        val refreshCount = AtomicInteger(0)

        val thumbBytes = ByteArray(1024) { (it % 211).toByte() }
        val fullBytes = ByteArray(8192) { ((it * 3) % 233).toByte() }
        val posterBytes = ByteArray(2048) { ((it * 5) % 241).toByte() }
        val clipBytes = ByteArray(32_768) { ((it * 7) % 251).toByte() }

        val transport = object : RichMediaTransport {
            override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
                requests.add(request.path)
                return when {
                    request.path.endsWith("/thumb") -> FakeResponse(200, thumbBytes, etag = "\"t1\"", contentType = "image/webp")
                    request.path.endsWith("/full") -> FakeResponse(200, fullBytes, etag = "\"f1\"", contentType = "image/webp")
                    request.path.endsWith("/poster") -> FakeResponse(200, posterBytes, etag = "\"p1\"", contentType = "image/webp")
                    request.path.endsWith("/clip") -> FakeResponse(200, clipBytes, etag = "\"c1\"", contentType = "video/mp4")
                    else -> FakeResponse(404)
                }
            }
        }

        fun makeRef(kind: String, mediaId: String, revision: String, variants: List<String>, expiresAtMs: Long): PocketModels.RichMediaRef {
            val obj = org.json.JSONObject()
                .put("start", 0)
                .put("end", 4)
                .put("kind", kind)
                .put("label", "media")
                .put("mediaId", mediaId)
                .put("revision", revision)
                .put("expiresAt", java.time.Instant.ofEpochMilli(expiresAtMs).toString())
                .put("variants", org.json.JSONArray(variants))
            return PocketModels.parseRichRefs(org.json.JSONArray().put(obj), "clip").single()
        }

        val initialCache = RichMediaCache(root, initialQuotaBytes = 16L * 1024L * 1024L, clock = { now })
        val initialClient = RichMediaClient(
            cache = initialCache,
            transport = transport,
            scopeProvider = { "gw:home" },
            authScopeProvider = { "auth:home" },
            clock = { now },
            onSourceMessageRefresh = { _, _ -> refreshCount.incrementAndGet(); true },
        )

        val imgRef1 = makeRef("image", "ImgGrantFirst123456", "rev-img-stable", listOf("thumb", "full"), now + 900_000L)
        val vidRef1 = makeRef("video", "VidGrantFirst123456", "rev-vid-stable", listOf("poster", "clip"), now + 900_000L)

        assertTrue(initialClient.fetchThumb("antigravity:s1", "m1", imgRef1) is RichMediaOutcome.Success)
        assertTrue(initialClient.fetchFull("antigravity:s1", "m1", imgRef1) is RichMediaOutcome.Success)
        assertTrue(initialClient.fetchThumb("antigravity:s1", "m1", vidRef1) is RichMediaOutcome.Success)
        assertTrue(initialClient.loadClipFile("antigravity:s1", "m1", vidRef1) is RichMediaOutcome.Success)
        assertEquals(4, requests.size)

        // Simulate cold app restart + 24 hours elapsed + brand-new random gateway mediaIds (same content revision)
        now += 86_400_000L
        val restartedCache = RichMediaCache(root, initialQuotaBytes = 16L * 1024L * 1024L, clock = { now })
        val restartedClient = RichMediaClient(
            cache = restartedCache,
            transport = transport,
            scopeProvider = { "gw:home" },
            authScopeProvider = { "auth:home" },
            clock = { now },
            onSourceMessageRefresh = { _, _ -> refreshCount.incrementAndGet(); true },
        )

        val imgRefExpiredRotated = makeRef("image", "ImgGrantRotated9999", "rev-img-stable", listOf("thumb", "full"), now - 3_600_000L)
        val vidRefExpiredRotated = makeRef("video", "VidGrantRotated9999", "rev-vid-stable", listOf("poster", "clip"), now - 3_600_000L)

        val imgThumbHit = restartedClient.fetchThumb("antigravity:s1", "m1", imgRefExpiredRotated)
        val imgFullHit = restartedClient.fetchFull("antigravity:s1", "m1", imgRefExpiredRotated)
        val vidPosterHit = restartedClient.fetchThumb("antigravity:s1", "m1", vidRefExpiredRotated)
        val vidClipHit = restartedClient.loadClipFile("antigravity:s1", "m1", vidRefExpiredRotated)

        assertTrue("Cached image thumb must survive expiry & restart", imgThumbHit is RichMediaOutcome.Success && imgThumbHit.fromCache)
        assertTrue("Cached image full must survive expiry & restart", imgFullHit is RichMediaOutcome.Success && imgFullHit.fromCache)
        assertTrue("Cached video poster must survive mediaId rotation, expiry & restart", vidPosterHit is RichMediaOutcome.Success && vidPosterHit.fromCache)
        assertTrue("Cached MP4 clip must survive orphan sweep, mediaId rotation, expiry & restart", vidClipHit is RichMediaOutcome.Success && vidClipHit.fromCache)
        assertArrayEquals(thumbBytes, (imgThumbHit as RichMediaOutcome.Success).file.readBytes())
        assertArrayEquals(fullBytes, (imgFullHit as RichMediaOutcome.Success).file.readBytes())
        assertArrayEquals(posterBytes, (vidPosterHit as RichMediaOutcome.Success).file.readBytes())
        assertArrayEquals(clipBytes, (vidClipHit as RichMediaOutcome.Success).file.readBytes())
        assertEquals("All 4 cached hits must issue 0 network requests", 4, requests.size)
        assertEquals(0, refreshCount.get())

        // Uncached ref whose grant expired MUST still trigger single source refresh and return Expired
        val uncachedExpired = makeRef("image", "UncachedExpired1234", "rev-never-cached", listOf("thumb"), now - 1000L)
        val miss = restartedClient.fetchThumb("antigravity:s1", "m2", uncachedExpired)
        assertTrue(miss is RichMediaOutcome.Expired)
        assertEquals(1, refreshCount.get())
        assertEquals(4, requests.size)
    }

    @Test
    fun activityImageResourcesUsesLocalCacheBeforeReloadingExpiredRef() = runBlocking {
        fun makeActRef(mediaId: String, revision: String, expiresAtMs: Long): PocketModels.RichMediaRef {
            val obj = org.json.JSONObject()
                .put("start", 0)
                .put("end", 4)
                .put("kind", "image")
                .put("label", "img")
                .put("mediaId", mediaId)
                .put("revision", revision)
                .put("expiresAt", java.time.Instant.ofEpochMilli(expiresAtMs).toString())
                .put("variants", org.json.JSONArray(listOf("thumb", "full")))
            return PocketModels.parseRichRefs(org.json.JSONArray().put(obj), "clip").single()
        }
        val expiredRef = makeActRef("ActExpiredGrant1234", "rev-act-1", System.currentTimeMillis() - 60_000L)
        val renewedRef = makeActRef("ActRenewedGrant5678", "rev-act-1", System.currentTimeMillis() + 900_000L)
        val cachedFile = tempFolder.newFile("act-cached.webp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        var reloadCount = 0
        var serveCached = true
        val delegate = object : ChatResources {
            override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
            override fun camera(): String = ""
            override fun saveCamera(value: String) {}
            override fun thumbnail(url: String): android.graphics.Bitmap? = null
            override fun attachment(url: String): File = cachedFile
            override fun children(): List<PocketModels.SessionItem> = emptyList()
            override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView =
                throw UnsupportedOperationException()

            override suspend fun richMediaThumb(messageId: String, ref: PocketModels.RichMediaRef): Pair<android.graphics.Bitmap?, RichMediaOutcome> {
                return if (serveCached || ref.mediaId == renewedRef.mediaId) {
                    null to RichMediaOutcome.Success(cachedFile, fromCache = serveCached)
                } else {
                    null to RichMediaOutcome.Expired()
                }
            }
        }
        val wrapped = ActivityImageResources(delegate) {
            reloadCount++
            ToolActivityDetail(
                text = "",
                images = listOf(renewedRef),
                children = emptyList(),
                childrenTruncated = false,
            )
        }

        // Cached expired ref must hit local cache without reloading activity detail
        val hit = wrapped.richMediaThumb("act-1", expiredRef)
        assertTrue(hit.second is RichMediaOutcome.Success && (hit.second as RichMediaOutcome.Success).fromCache)
        assertEquals(0, reloadCount)

        // Uncached expired ref must reload activity detail and retry with renewed grant
        serveCached = false
        val renewed = wrapped.richMediaThumb("act-1", expiredRef)
        assertTrue(renewed.second is RichMediaOutcome.Success && !(renewed.second as RichMediaOutcome.Success).fromCache)
        assertEquals(1, reloadCount)
    }

    @Test
    fun imageAndVideoCachePoolsEvictClearAndMigrateIndependently() {
        val root = tempFolder.newFolder("split-pools")
        var now = 10_000L
        val cache = RichMediaCache(
            rootDir = root,
            initialQuotaBytes = 2000L,
            initialVideoQuotaBytes = 2500L,
            clock = { now }
        )

        fun writeEntry(rev: String, variant: RichMediaVariant, size: Int, fill: Byte): RichMediaCacheKey {
            now += 100L
            val key = RichMediaCacheKey("gw:home", "auth:home", "antigravity:s1", rev, variant)
            val res = cache.reserve(key, size.toLong())
            assertNotNull("reserve failed for $rev $variant", res)
            res!!.partFile.writeBytes(ByteArray(size) { fill })
            val committed = cache.commit(res, size.toLong(), "\"etag-$rev\"", if (variant == RichMediaVariant.CLIP) "video/mp4" else "image/webp", now + 60_000L)
            assertNotNull("commit failed for $rev $variant", committed)
            return key
        }

        // Populate image pool (thumb + full = 1600 B <= 2000 B)
        val imgThumb = writeEntry("img-t1", RichMediaVariant.THUMB, 400, 1)
        val imgFull = writeEntry("img-f1", RichMediaVariant.FULL, 1200, 2)

        // Fill video pool beyond 2500 B: clip1 (1400) + clip2 (1400) must evict clip1 ONLY, NEVER images!
        val clip1 = writeEntry("vid-c1", RichMediaVariant.CLIP, 1400, 3)
        val clip2 = writeEntry("vid-c2", RichMediaVariant.CLIP, 1400, 4)

        assertNull("Oldest video must be evicted by video pool cap", cache.getCachedFile(clip1, "antigravity:s1", 0L))
        assertNotNull("Newest video must remain cached", cache.getCachedFile(clip2, "antigravity:s1", 0L))
        assertNotNull("Image thumb must NOT be evicted by video pool pressure", cache.getCachedFile(imgThumb, "antigravity:s1", 0L))
        assertNotNull("Image full must NOT be evicted by video pool pressure", cache.getCachedFile(imgFull, "antigravity:s1", 0L))

        val snap1 = cache.usageSnapshot()
        assertEquals(1600L, snap1.imageBytes)
        assertEquals(1400L, snap1.videoBytes)
        assertEquals(3000L, snap1.totalBytes)
        assertEquals(2, snap1.imageEntryCount)
        assertEquals(1, snap1.videoEntryCount)
        assertEquals(2000L, snap1.quotaBytes)
        assertEquals(2500L, snap1.videoQuotaBytes)

        // Filling image pool past 2000 B must evict oldest image ONLY, NEVER clip2!
        val imgFull2 = writeEntry("img-f2", RichMediaVariant.FULL, 1200, 5)
        assertNotNull("Video clip2 must NOT be evicted by image pool pressure", cache.getCachedFile(clip2, "antigravity:s1", 0L))
        assertNotNull(cache.getCachedFile(imgFull2, "antigravity:s1", 0L))

        // Clearing video pool leaves image pool completely intact
        cache.clearPool(RichMediaCachePool.VIDEO)
        assertNull(cache.getCachedFile(clip2, "antigravity:s1", 0L))
        assertNotNull(cache.getCachedFile(imgFull2, "antigravity:s1", 0L))
        assertEquals(0L, cache.usageSnapshot().videoBytes)
        assertTrue(cache.usageSnapshot().imageBytes > 0L)

        // Legacy upgrade migration: a CLIP file sitting in fullDir is seamlessly migrated to videoDir on restart
        val clip3 = writeEntry("vid-c3", RichMediaVariant.CLIP, 900, 6)
        val videoFile = File(File(root, "video"), "${clip3.hash}.bin")
        val legacyFile = File(File(root, "full"), "${clip3.hash}.bin")
        assertTrue(videoFile.renameTo(legacyFile))
        assertFalse(videoFile.exists())

        val restarted = RichMediaCache(rootDir = root, initialQuotaBytes = 2000L, initialVideoQuotaBytes = 2500L, clock = { now })
        val migrated = restarted.getCachedFile(clip3, "antigravity:s1", 0L)
        assertNotNull("Legacy CLIP file in fullDir must migrate into videoDir on restart", migrated)
        assertTrue(videoFile.isFile)
        assertFalse(legacyFile.exists())
        assertEquals(900L, restarted.usageSnapshot().videoBytes)
        assertEquals(RichMediaVideoCacheQuota.MB_128, RichMediaVideoCacheQuota.DEFAULT)
        assertEquals(RichMediaVideoCacheQuota.MB_64, RichMediaVideoCacheQuota.parse("64"))
        assertEquals(RichMediaVideoCacheQuota.MB_256, RichMediaVideoCacheQuota.parse("256"))
    }
}
