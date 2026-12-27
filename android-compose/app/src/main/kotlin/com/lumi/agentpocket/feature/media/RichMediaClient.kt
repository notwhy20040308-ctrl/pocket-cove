package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

internal interface RichMediaTransport {
    data class Request(
        val path: String,
        val ifNoneMatch: String? = null,
        val rangeStart: Long? = null,
        val ifRange: String? = null,
        val rangeEnd: Long? = null,
        val onConnect: ((Closeable) -> Unit)? = null
    )

    interface Response : Closeable {
        val status: Int
        val contentLength: Long
        val etag: String
        val contentType: String
        val contentRange: String
        val retryAfterSeconds: Long?
        val errorCode: String
        fun openStream(): InputStream?
    }

    @Throws(Exception::class)
    fun execute(request: Request, isCancelled: () -> Boolean): Response
}

internal val PocketModels.RichMediaRef.thumbnailVariant: RichMediaVariant
    get() = if (isPlayableClip) RichMediaVariant.POSTER else RichMediaVariant.THUMB

internal fun PocketModels.RichMediaRef.supportsVariant(variant: RichMediaVariant): Boolean = when (variant) {
    RichMediaVariant.THUMB, RichMediaVariant.FULL -> isFetchableImage
    RichMediaVariant.LOSSLESS -> supportsLossless()
    RichMediaVariant.POSTER -> isPlayableClip && "poster" in variants
    RichMediaVariant.CLIP -> isPlayableClip
    RichMediaVariant.AUDIO -> isPlayableAudio
}

internal sealed class RichMediaOutcome {
    data class Success(
        val file: File,
        val fromCache: Boolean,
        val notModifiedRevalidated: Boolean = false,
        val etag: String = ""
    ) : RichMediaOutcome()

    data class GoneOrNotFound(
        val status: Int,
        val code: String,
        val triggeredRefresh: Boolean
    ) : RichMediaOutcome()

    data class Expired(val message: String = "图片授权已过期") : RichMediaOutcome()

    data class Failed(
        val message: String,
        val status: Int = 0,
        val code: String = ""
    ) : RichMediaOutcome()
}

/**
 * HTTP transport delegating to [PocketHttp] so LAN (App Key), Direct mTLS (client.p12 + App Key),
 * and Cloud Relay (ECDSA signature + Bearer) channels authenticate automatically without duplication.
 */
internal class PocketHttpRichMediaTransport(
    private val context: Context,
    private val store: PocketStore
) : RichMediaTransport {

    override fun execute(request: RichMediaTransport.Request, isCancelled: () -> Boolean): RichMediaTransport.Response {
        val eps = PocketHttp.orderedCandidatesForRequest(context, store)
        if (eps.isEmpty()) throw IOException("尚未配置电脑网关地址")
        var lastErr: Exception? = null
        for (ep in eps) {
            if (isCancelled()) throw CancellationException("富媒体下载已取消")
            var conn: HttpURLConnection? = null
            var handedOff = false
            try {
                val readTimeout = when {
                    request.path.endsWith("/clip") -> 90_000
                    request.path.endsWith("/audio") -> 60_000
                    request.path.endsWith("/lossless") -> 45_000
                    request.path.endsWith("/full") -> 30_000
                    else -> 14_000
                }
                val headers = mutableMapOf("Accept" to when {
                    request.path.endsWith("/clip") -> "video/mp4"
                    request.path.endsWith("/audio") -> "audio/mpeg"
                    request.path.endsWith("/lossless") -> "image/png"
                    else -> "image/webp, image/png, image/jpeg, image/*"
                })
                headers["Accept-Encoding"] = "identity"
                val inm = request.ifNoneMatch?.trim().orEmpty()
                if (inm.isNotEmpty()) {
                    val quoted = if (inm.startsWith("\"") || inm.startsWith("W/\"")) inm else "\"$inm\""
                    headers["If-None-Match"] = quoted
                }
                if (request.rangeStart != null && request.rangeStart >= 0L) {
                    headers["Range"] = "bytes=${request.rangeStart}-${request.rangeEnd ?: ""}"
                    val ir = request.ifRange?.trim().orEmpty()
                    if (ir.isNotEmpty()) {
                        headers["If-Range"] = ir
                    }
                }
                conn = PocketHttp.open(context, store, ep, request.path, "GET", PocketHttp.connectTimeoutFor(ep, store), readTimeout, headers)
                val active = conn
                request.onConnect?.invoke(Closeable { active.disconnect() })
                if (isCancelled()) throw CancellationException("Media request closed")
                val code = MobileTransport.responseCode(conn, headers)
                if (code >= 500) {
                    if (code == 503) {
                        val errCode = readErrorCode(conn)
                        val hasRetryAfter = parseRetryAfterSeconds(conn.getHeaderField("Retry-After")) != null
                        if (errCode == "MEDIA_SOURCE_UNAVAILABLE" || hasRetryAfter) {
                            val resp = HttpUrlRichMediaResponse(conn, code, preReadErrorCode = errCode)
                            handedOff = true
                            return resp
                        }
                        lastErr = IOException("HTTP 503 $errCode".trim())
                        continue
                    }
                    val errCode = readErrorCode(conn)
                    lastErr = IOException("HTTP $code $errCode".trim())
                    continue
                }
                if (code in 200..299 || code == 304) {
                    PocketHttp.rememberSuccessfulRoute(store, eps[0], ep)
                }
                val resp = HttpUrlRichMediaResponse(conn, code)
                handedOff = true
                return resp
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastErr = e
            } finally {
                if (!handedOff && conn != null) {
                    runCatching { conn.disconnect() }
                }
            }
        }
        throw lastErr ?: IOException("无法加载图片")
    }

    private class HttpUrlRichMediaResponse(
        private val conn: HttpURLConnection,
        override val status: Int,
        preReadErrorCode: String? = null
    ) : RichMediaTransport.Response {
        override val contentLength: Long = conn.contentLengthLong
        override val etag: String = conn.getHeaderField("ETag")?.trim().orEmpty()
        override val contentType: String = conn.getHeaderField("Content-Type")?.trim().orEmpty()
        override val contentRange: String = conn.getHeaderField("Content-Range")?.trim().orEmpty()
        override val retryAfterSeconds: Long? = parseRetryAfterSeconds(conn.getHeaderField("Retry-After"))
        override val errorCode: String = preReadErrorCode ?: if (status >= 400) readErrorCode(conn) else ""

        override fun openStream(): InputStream? = if (status in 200..299) conn.inputStream else null

        override fun close() {
            runCatching { conn.disconnect() }
        }
    }

    companion object {
        internal fun parseRetryAfterSeconds(raw: String?): Long? {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty()) return null
            return t.toLongOrNull()?.coerceAtLeast(0L)
        }

        private fun readErrorCode(conn: HttpURLConnection): String {
            val headerCode = conn.getHeaderField("X-Pocket-Error-Code")?.trim().orEmpty()
            val errStream = conn.errorStream ?: return headerCode
            return runCatching {
                val buf = ByteArrayOutputStream()
                errStream.use { s ->
                    val chunk = ByteArray(1024)
                    var n: Int
                    while (s.read(chunk).also { n = it } != -1 && buf.size() < 8192) {
                        buf.write(chunk, 0, n)
                    }
                }
                val json = JSONObject(buf.toString("UTF-8"))
                json.optString("code", json.optString("error", headerCode)).trim().ifEmpty { headerCode }
            }.getOrDefault(headerCode)
        }
    }
}

/**
 * Conditional rich-media client with:
 * - Isolated disk LRU cache (`RichMediaCache`) and dedicated memory Bitmap LRU (`16 MiB`).
 * - Concurrent in-flight deduplication per cache key with waiter-aware cancellation.
 * - Strict concurrency cap of 2 for `thumb` fetches; high-priority unblocked path for user-tapped `full`.
 * - HTTP 304 Not Modified reuse (with automatic unconditional re-fetch once if local file was purged).
 * - HTTP 206 single-range resume for `full` using matching strong `ETag` + `If-Range`.
 * - HTTP 429 `Retry-After` cancellable backoff.
 * - HTTP 410 `MEDIA_GONE` / 404 `MEDIA_NOT_FOUND` single-shot source-message refresh without degrading to `full`.
 */
internal class RichMediaClient(
    val cache: RichMediaCache,
    private val transport: RichMediaTransport,
    private val scopeProvider: () -> String,
    private val authScopeProvider: () -> String = { "default" },
    private val onSourceMessageRefresh: (sessionId: String, refKey: String) -> Boolean = { _, _ -> false },
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleepFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val maxThumbConcurrency: Int = 2,
    private val workScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private data class InFlightEntry(
        val waiters: AtomicInteger,
        val cancelFlag: AtomicBoolean,
        val job: Job,
        val deferred: CompletableDeferred<RichMediaOutcome>
    )

    private val thumbSemaphore = Semaphore(maxThumbConcurrency.coerceAtLeast(1))
    private val inFlight = ConcurrentHashMap<String, InFlightEntry>()
    private val refreshedOnceKeys = java.util.Collections.synchronizedSet(HashSet<String>())

    // Separate from PocketAttachmentClient.BITMAP_CACHE (16 MiB cap)
    private val bitmapCache: LruCache<String, Bitmap>? = runCatching {
        object : LruCache<String, Bitmap>(16 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                maxOf(1, value.byteCount / 1024)
        }
    }.getOrNull()

    private fun resolveStrictBoardScope(sessionId: String): Pair<String, String>? {
        val gw = scopeProvider().trim()
        val auth = authScopeProvider().trim()
        if (extractBoardIdFromMediaScope(sessionId) != null) {
            if (gw.isEmpty() || gw == "default" || auth.isEmpty() || auth == "default") return null
            return gw to auth
        }
        return gw.ifBlank { "default" } to auth.ifBlank { "default" }
    }

    fun cacheKeyFor(sessionId: String, ref: PocketModels.RichMediaRef, variant: RichMediaVariant): RichMediaCacheKey {
        val gw = scopeProvider().trim()
        val auth = authScopeProvider().trim()
        val isBoard = extractBoardIdFromMediaScope(sessionId) != null
        return RichMediaCacheKey(
            gatewayScope = if (isBoard) gw else gw.ifBlank { "default" },
            authScope = if (isBoard) auth else auth.ifBlank { "default" },
            sessionId = sessionId,
            revision = ref.revision,
            variant = variant,
            encodingVersion = if (variant == RichMediaVariant.POSTER || variant == RichMediaVariant.LOSSLESS ||
                variant == RichMediaVariant.CLIP || variant == RichMediaVariant.AUDIO
            ) {
                "v2"
            } else {
                RichMediaCacheKey.DEFAULT_ENCODING_VERSION
            }
        )
    }

    fun openClip(sessionId: String, ref: PocketModels.RichMediaRef): ClipRangeReader {
        require(sessionId.isNotBlank() && ref.isPlayableClip)
        val (gateway, auth) = resolveStrictBoardScope(sessionId)
            ?: throw IllegalStateException("看板媒体作用域未就绪")
        return ClipRangeReader(transport, buildMediaPath(sessionId, ref.mediaId, RichMediaVariant.CLIP)) {
            !ref.isExpired(clock()) && auth == authScopeProvider().trim() && gateway == scopeProvider().trim()
        }
    }

    /**
     * Streams a playable MP4 clip into [RichMediaCache] in one continuous HTTP 200 download
     * (resuming via HTTP 206 + strong ETag if interrupted, with in-flight coalescing and 429/503 backoff).
     * Eliminates per-256KiB Python spawn/hash starvation and play-vs-save concurrency collisions.
     */
    suspend fun loadClipFile(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef
    ): RichMediaOutcome {
        if (!ref.supportsVariant(RichMediaVariant.CLIP)) {
            return RichMediaOutcome.Failed("Unavailable format")
        }
        return fetchVariant(sessionId, messageId, ref, RichMediaVariant.CLIP, forceRevalidate = false)
    }

    suspend fun loadAudioFile(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef
    ): RichMediaOutcome {
        if (!ref.supportsVariant(RichMediaVariant.AUDIO)) {
            return RichMediaOutcome.Failed("Unavailable format")
        }
        return fetchVariant(sessionId, messageId, ref, RichMediaVariant.AUDIO, forceRevalidate = false)
    }

    fun getCachedBitmap(sessionId: String, ref: PocketModels.RichMediaRef, variant: RichMediaVariant, maxDimPx: Int): Bitmap? {
        if (!ref.supportsVariant(variant)) return null
        val key = cacheKeyFor(sessionId, ref, variant)
        val memKey = "${key.hash}@$maxDimPx"
        val hit = getMemoryBitmap(memKey)
        if (hit != null) return hit
        val disk = cache.getCachedFile(key, sessionId, ref.expiresAtMs)?.first ?: return null
        return decodeAndCacheBitmap(disk, maxDimPx, memKey, cache.currentGeneration())
    }

    fun getCachedThumbBitmapMemoryOnly(sessionId: String, ref: PocketModels.RichMediaRef, maxDimPx: Int = 640): Bitmap? {
        if (!ref.supportsVariant(ref.thumbnailVariant)) return null
        val key = cacheKeyFor(sessionId, ref, ref.thumbnailVariant)
        return getMemoryBitmap("${key.hash}@$maxDimPx")
    }

    fun pin(sessionId: String, ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {
        if (!ref.supportsVariant(variant)) return
        cache.pin(cacheKeyFor(sessionId, ref, variant).hash)
    }

    fun unpin(sessionId: String, ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {
        if (!ref.supportsVariant(variant)) return
        cache.unpin(cacheKeyFor(sessionId, ref, variant).hash)
    }

    fun clearImageCache() {
        runCatching { bitmapCache?.evictAll() }
        refreshedOnceKeys.clear()
        cache.clearPool(RichMediaCachePool.IMAGE)
    }

    fun clearVideoCache() {
        refreshedOnceKeys.clear()
        cache.clearPool(RichMediaCachePool.VIDEO)
    }

    fun clearAll() {
        runCatching { bitmapCache?.evictAll() }
        refreshedOnceKeys.clear()
        inFlight.values.forEach {
            it.cancelFlag.set(true)
            it.job.cancel()
        }
        inFlight.clear()
        cache.clearAll()
    }

    fun clearScope(gatewayScope: String) {
        runCatching { bitmapCache?.evictAll() }
        refreshedOnceKeys.clear()
        cache.clearScope(gatewayScope)
    }

    fun trimMemory(evictAll: Boolean) {
        val cache = bitmapCache ?: return
        runCatching {
            if (evictAll) {
                cache.evictAll()
            } else {
                cache.trimToSize(cache.size() / 2)
            }
        }
    }

    suspend fun fetchThumb(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        forceRevalidate: Boolean = false
    ): RichMediaOutcome = fetchVariant(sessionId, messageId, ref, ref.thumbnailVariant, forceRevalidate)

    suspend fun fetchFull(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        forceRevalidate: Boolean = false
    ): RichMediaOutcome = fetchVariant(sessionId, messageId, ref, RichMediaVariant.FULL, forceRevalidate)

    suspend fun loadThumbBitmap(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        maxDimPx: Int = 640
    ): Pair<Bitmap?, RichMediaOutcome> {
        val key = cacheKeyFor(sessionId, ref, ref.thumbnailVariant)
        val memKey = "${key.hash}@$maxDimPx"
        val memHit = getMemoryBitmap(memKey)
        if (memHit != null) {
            val disk = cache.fileFor(key)
            if (disk.isFile && disk.length() > 0L) {
                return memHit to RichMediaOutcome.Success(disk, fromCache = true)
            }
        }
        val genBefore = cache.currentGeneration()
        val outcome = fetchThumb(sessionId, messageId, ref)
        if (outcome is RichMediaOutcome.Success) {
            val bmp = withContext(Dispatchers.IO) {
                decodeAndCacheBitmap(outcome.file, maxDimPx, memKey, genBefore)
            }
            return bmp to outcome
        }
        return null to outcome
    }

    suspend fun loadFullBitmap(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        maxDimPx: Int = 2560,
        variant: RichMediaVariant = RichMediaVariant.FULL
    ): Pair<Bitmap?, RichMediaOutcome> {
        if (!ref.supportsVariant(variant)) return null to RichMediaOutcome.Failed("Unavailable format")
        val key = cacheKeyFor(sessionId, ref, variant)
        val memKey = "${key.hash}@$maxDimPx"
        val memHit = getMemoryBitmap(memKey)
        if (memHit != null) {
            val disk = cache.fileFor(key)
            if (disk.isFile && disk.length() > 0L) {
                return memHit to RichMediaOutcome.Success(disk, fromCache = true)
            }
        }
        val genBefore = cache.currentGeneration()
        val outcome = fetchVariant(sessionId, messageId, ref, variant, forceRevalidate = false)
        if (outcome is RichMediaOutcome.Success) {
            val bmp = withContext(Dispatchers.IO) {
                decodeAndCacheBitmap(outcome.file, maxDimPx, memKey, genBefore)
            }
            return bmp to outcome
        }
        return null to outcome
    }

    private suspend fun fetchVariant(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        variant: RichMediaVariant,
        forceRevalidate: Boolean
    ): RichMediaOutcome {
        if (!ref.supportsVariant(variant) || sessionId.isBlank()) {
            return RichMediaOutcome.Failed("无效的图片引用")
        }
        if (resolveStrictBoardScope(sessionId) == null) {
            return RichMediaOutcome.Failed("看板媒体作用域未就绪")
        }
        val key = cacheKeyFor(sessionId, ref, variant)

        // Check local cache hit first (content-addressed disk entry survives download-grant expiry)
        if (!forceRevalidate) {
            val cached = cache.getCachedFile(key, sessionId, ref.expiresAtMs)
            if (cached != null) {
                return RichMediaOutcome.Success(file = cached.first, fromCache = true, etag = cached.second.etag)
            }
        }

        // If grant already expired locally, trigger single-shot source refresh and return Expired
        if (ref.isExpired(clock())) {
            triggerRefreshOnce(sessionId, messageId, ref)
            return RichMediaOutcome.Expired()
        }

        // Coalesce concurrent requests for the same cache key
        val entry = synchronized(inFlight) {
            val existing = inFlight[key.hash]
            if (existing != null && !existing.deferred.isCompleted && !existing.cancelFlag.get()) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                val deferred = CompletableDeferred<RichMediaOutcome>()
                val cancelFlag = AtomicBoolean(false)
                val job = workScope.launch {
                    val result = try {
                        if (variant.thumbnail) {
                            thumbSemaphore.withPermit {
                                downloadWithPolicy(sessionId, messageId, ref, key, cancelFlag)
                            }
                        } else {
                            downloadWithPolicy(sessionId, messageId, ref, key, cancelFlag)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        RichMediaOutcome.Failed(e.message ?: "图片加载失败")
                    } finally {
                        inFlight.remove(key.hash)
                    }
                    deferred.complete(result)
                }
                val created = InFlightEntry(AtomicInteger(1), cancelFlag, job, deferred)
                inFlight[key.hash] = created
                created
            }
        }

        return try {
            entry.deferred.await()
        } catch (ce: CancellationException) {
            if (entry.waiters.decrementAndGet() <= 0) {
                entry.cancelFlag.set(true)
                entry.job.cancel()
                inFlight.remove(key.hash, entry)
            }
            throw ce
        }
    }

    private suspend fun downloadWithPolicy(
        sessionId: String,
        messageId: String,
        ref: PocketModels.RichMediaRef,
        key: RichMediaCacheKey,
        cancelFlag: AtomicBoolean
    ): RichMediaOutcome {
        val genAtStart = cache.currentGeneration()
        val path = buildMediaPath(sessionId, ref.mediaId, key.variant)
        val existingMeta = cache.getEntryMetadata(key, sessionId)
        var sendIfNoneMatch: String? = existingMeta?.etag?.takeIf { it.isNotBlank() }
        var allowUnconditionalAfter304 = true
        var allowRangeRetryAfter416 = true
        var rateLimitAttempts = 0

        while (true) {
            coroutineContext.ensureActive()
            if (cancelFlag.get()) throw CancellationException("富媒体下载已取消")

            val resumeState = if (key.variant.resumableImage && sendIfNoneMatch == null) {
                cache.peekPartialResume(key)
            } else null

            val request = RichMediaTransport.Request(
                path = path,
                ifNoneMatch = sendIfNoneMatch,
                rangeStart = resumeState?.writtenBytes?.takeIf { it > 0L },
                ifRange = resumeState?.strongEtag?.takeIf { RichMediaCache.isStrongEtag(it) }
            )

            val response = try {
                transport.execute(request) { cancelFlag.get() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return RichMediaOutcome.Failed(e.message ?: "网络异常")
            }

            response.use { resp ->
                if (resp.status in 200..299 && key.variant in setOf(
                        RichMediaVariant.POSTER,
                        RichMediaVariant.LOSSLESS,
                        RichMediaVariant.CLIP,
                        RichMediaVariant.AUDIO,
                    )
                ) {
                    val expected = when (key.variant) {
                        RichMediaVariant.POSTER -> "image/webp"
                        RichMediaVariant.LOSSLESS -> "image/png"
                        RichMediaVariant.CLIP -> "video/mp4"
                        RichMediaVariant.AUDIO -> "audio/mpeg"
                        else -> ""
                    }
                    if (expected.isNotEmpty() && !resp.contentType.substringBefore(';').trim().equals(expected, true)) {
                        return RichMediaOutcome.Failed("Unexpected preview format", status = resp.status)
                    }
                }
                when (resp.status) {
                    304 -> {
                        val reused = cache.touchAfterNotModified(
                            key = key,
                            expectedSessionId = sessionId,
                            newEtag = resp.etag,
                            refExpiresAtMs = ref.expiresAtMs
                        )
                        if (reused != null) {
                            return RichMediaOutcome.Success(
                                file = reused,
                                fromCache = true,
                                notModifiedRevalidated = true,
                                etag = resp.etag.ifBlank { existingMeta?.etag.orEmpty() }
                            )
                        }
                        // Local file was missing on 304 -> automatically re-fetch unconditionally ONCE
                        if (allowUnconditionalAfter304) {
                            allowUnconditionalAfter304 = false
                            sendIfNoneMatch = null
                            return@use
                        }
                        return RichMediaOutcome.Failed("本地缓存缺失，请重试", status = 304)
                    }

                    410, 404 -> {
                        val triggered = triggerRefreshOnce(sessionId, messageId, ref)
                        val code = resp.errorCode.ifBlank {
                            if (resp.status == 410) "MEDIA_GONE" else "MEDIA_NOT_FOUND"
                        }
                        return RichMediaOutcome.GoneOrNotFound(resp.status, code, triggered)
                    }

                    429 -> {
                        if (rateLimitAttempts >= 2) {
                            return RichMediaOutcome.Failed("服务器繁忙，请稍后重试", status = 429, code = resp.errorCode.ifBlank { "MEDIA_BUSY" })
                        }
                        rateLimitAttempts++
                        val waitSec = (resp.retryAfterSeconds ?: 1L).coerceIn(1L, 15L)
                        sleepFn(waitSec * 1000L)
                        return@use
                    }

                    503 -> {
                        // Transient source verification failure: keep original mediaId intact (no source-message refresh),
                        // back off by Retry-After and retry the same mediaId while the grant remains valid.
                        val errCode = resp.errorCode.ifBlank { "MEDIA_SOURCE_UNAVAILABLE" }
                        if (rateLimitAttempts >= 2 || ref.isExpired(clock())) {
                            return RichMediaOutcome.Failed("源文件暂时不可用，请重试", status = 503, code = errCode)
                        }
                        rateLimitAttempts++
                        val waitSec = (resp.retryAfterSeconds ?: 1L).coerceIn(1L, 15L)
                        sleepFn(waitSec * 1000L)
                        if (ref.isExpired(clock())) {
                            return RichMediaOutcome.Expired()
                        }
                        return@use
                    }

                    416 -> {
                        cache.discardPartialResume(key)
                        if (allowRangeRetryAfter416) {
                            allowRangeRetryAfter416 = false
                            return@use
                        }
                        return RichMediaOutcome.Failed("分段续传范围无效", status = 416, code = resp.errorCode.ifBlank { "MEDIA_RANGE" })
                    }

                    206 -> {
                        if (!key.variant.resumableImage || resumeState == null) {
                            cache.discardPartialResume(key)
                            return RichMediaOutcome.Failed("收到非预期的分段响应", status = 206)
                        }
                        val parsedRange = parseContentRange(resp.contentRange)
                        val matchingEtag = RichMediaCache.isStrongEtag(resp.etag) && resp.etag == resumeState.strongEtag
                        if (parsedRange == null || !matchingEtag || parsedRange.start != resumeState.writtenBytes) {
                            cache.discardPartialResume(key)
                            if (allowRangeRetryAfter416) {
                                allowRangeRetryAfter416 = false
                                return@use
                            }
                            return RichMediaOutcome.Failed("续传校验失败", status = 206)
                        }
                        val totalLen = parsedRange.total
                        if (totalLen <= 0L || totalLen > key.variant.maxBytes || totalLen > cache.quotaBytes(key.variant)) {
                            cache.discardPartialResume(key)
                            return RichMediaOutcome.Failed("图片超出缓存上限", status = 206)
                        }
                        val reservation = cache.reserve(
                            key = key,
                            expectedBytes = totalLen,
                            expectedGeneration = genAtStart,
                            existingPartToReuse = resumeState.partFile
                        ) ?: return RichMediaOutcome.Failed("缓存空间不足")

                        return streamIntoReservation(
                            resp = resp,
                            reservation = reservation,
                            append = true,
                            expectedFinalBytes = totalLen,
                            refExpiresAtMs = ref.expiresAtMs,
                            cancelFlag = cancelFlag
                        )
                    }

                    200 -> {
                        if (resumeState != null) {
                            cache.discardPartialResume(key)
                        }
                        val expectedLen = resp.contentLength
                        if (expectedLen <= 0L || expectedLen > key.variant.maxBytes || expectedLen > cache.quotaBytes(key.variant)) {
                            return RichMediaOutcome.Failed(
                                if (expectedLen <= 0L) "未知图片大小，已中止下载" else "图片超出大小限制",
                                status = 200
                            )
                        }
                        val reservation = cache.reserve(
                            key = key,
                            expectedBytes = expectedLen,
                            expectedGeneration = genAtStart
                        ) ?: return RichMediaOutcome.Failed("缓存空间不足")

                        return streamIntoReservation(
                            resp = resp,
                            reservation = reservation,
                            append = false,
                            expectedFinalBytes = expectedLen,
                            refExpiresAtMs = ref.expiresAtMs,
                            cancelFlag = cancelFlag
                        )
                    }

                    else -> {
                        return RichMediaOutcome.Failed(
                            message = "图片加载失败 (HTTP ${resp.status})",
                            status = resp.status,
                            code = resp.errorCode
                        )
                    }
                }
            }
        }
    }

    private fun streamIntoReservation(
        resp: RichMediaTransport.Response,
        reservation: RichMediaReservation,
        append: Boolean,
        expectedFinalBytes: Long,
        refExpiresAtMs: Long,
        cancelFlag: AtomicBoolean
    ): RichMediaOutcome {
        val stream = resp.openStream()
        if (stream == null) {
            cache.release(reservation)
            return RichMediaOutcome.Failed("空响应体")
        }
        var committed = false
        var written = if (append && reservation.partFile.isFile) reservation.partFile.length() else 0L
        var keepForResume = false
        try {
            stream.use { input ->
                FileOutputStream(reservation.partFile, append).use { output ->
                    val buffer = ByteArray(
                        if (reservation.key.variant == RichMediaVariant.CLIP || reservation.key.variant == RichMediaVariant.AUDIO) {
                            64 * 1024
                        } else {
                            16 * 1024
                        }
                    )
                    while (true) {
                        if (cancelFlag.get()) {
                            keepForResume = reservation.key.variant.resumableImage &&
                                written > 0L && RichMediaCache.isStrongEtag(resp.etag)
                            throw CancellationException("富媒体下载已取消")
                        }
                        val n = input.read(buffer)
                        if (n == -1) break
                        written += n
                        if (written > expectedFinalBytes || written > reservation.key.variant.maxBytes) {
                            throw IOException("响应长度超出预期")
                        }
                        output.write(buffer, 0, n)
                    }
                    output.flush()
                }
            }
            if (written != expectedFinalBytes) {
                keepForResume = reservation.key.variant.resumableImage &&
                    written > 0L && RichMediaCache.isStrongEtag(resp.etag)
                return RichMediaOutcome.Failed("图片下载未完成")
            }
            val saved = cache.commit(
                reservation = reservation,
                actualBytes = written,
                etag = resp.etag,
                mime = resp.contentType,
                expiresAtMs = refExpiresAtMs
            )
            if (saved == null) {
                return RichMediaOutcome.Failed("缓存已重置或空间不足")
            }
            committed = true
            return RichMediaOutcome.Success(file = saved, fromCache = false, etag = resp.etag)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            keepForResume = keepForResume || (
                reservation.key.variant.resumableImage &&
                    written > 0L && written < expectedFinalBytes &&
                    RichMediaCache.isStrongEtag(resp.etag)
                )
            return RichMediaOutcome.Failed(e.message ?: "图片写入失败")
        } finally {
            if (!committed) {
                cache.release(
                    reservation = reservation,
                    keepForResume = keepForResume,
                    strongEtag = resp.etag,
                    totalBytes = expectedFinalBytes
                )
            }
        }
    }

    private fun triggerRefreshOnce(sessionId: String, messageId: String, ref: PocketModels.RichMediaRef): Boolean {
        if (extractBoardIdFromMediaScope(sessionId) != null) return false
        val guardKey = "$sessionId|$messageId|${ref.mediaId}|${ref.revision}"
        if (!refreshedOnceKeys.add(guardKey)) return false
        return onSourceMessageRefresh(sessionId, guardKey)
    }

    private fun getMemoryBitmap(memKey: String): Bitmap? =
        runCatching { bitmapCache?.get(memKey) }.getOrNull()?.takeIf { !it.isRecycled }

    private fun decodeAndCacheBitmap(file: File, maxDimPx: Int, memKey: String, expectedGen: Long): Bitmap? {
        if (cache.currentGeneration() != expectedGen) return null
        val bmp = decodeSampledBitmapFromFile(file, maxDimPx) ?: return null
        if (cache.currentGeneration() == expectedGen) {
            runCatching { bitmapCache?.put(memKey, bmp) }
        }
        return bmp
    }

    private fun decodeSampledBitmapFromFile(file: File, maxDimPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxDimPx > 0 && (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx)) {
            sample *= 2
        }
        // Full-resolution PNGs are kept on disk; bound decoded memory even for extreme aspect ratios.
        if (maxDimPx == 0 && bounds.outWidth.toLong() * bounds.outHeight > 16_000_000L) return@runCatching null
        while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 16_000_000L) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    companion object {
        internal data class ParsedContentRange(val start: Long, val end: Long, val total: Long)

        private val CONTENT_RANGE_REGEX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+)$""", RegexOption.IGNORE_CASE)

        internal fun parseContentRange(header: String?): ParsedContentRange? {
            val m = CONTENT_RANGE_REGEX.matchEntire(header?.trim().orEmpty()) ?: return null
            val start = m.groupValues[1].toLongOrNull() ?: return null
            val end = m.groupValues[2].toLongOrNull() ?: return null
            val total = m.groupValues[3].toLongOrNull() ?: return null
            if (start < 0L || end < start || total <= end) return null
            return ParsedContentRange(start, end, total)
        }

        /**
         * Exact JS `encodeURIComponent` implementation so session IDs like `codex:fixture`
         * match `codex%3Afixture` on gateway & Relay signatures identically.
         */
        internal fun encodeUriComponent(value: String): String {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val c = b.toInt() and 0xff
                val unescaped = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code ||
                    c == '!'.code || c == '~'.code || c == '*'.code ||
                    c == '\''.code || c == '('.code || c == ')'.code
                if (unescaped) {
                    sb.append(c.toChar())
                } else {
                    sb.append('%')
                    sb.append(Character.forDigit((c ushr 4) and 0x0f, 16).uppercaseChar())
                    sb.append(Character.forDigit(c and 0x0f, 16).uppercaseChar())
                }
            }
            return sb.toString()
        }

        internal fun buildMediaPath(sessionId: String, mediaId: String, variant: RichMediaVariant): String {
            require(sessionId.isNotBlank()) { "sessionId 不能为空" }
            require(PocketModels.RichMediaRef.isValidMediaId(mediaId)) { "mediaId 格式无效" }
            val boardId = extractBoardIdFromMediaScope(sessionId)
            if (boardId != null) {
                return "/api/workbench/boards/$boardId/media/$mediaId/${variant.wire}"
            }
            return "/api/agents/sessions/${encodeUriComponent(sessionId)}/media/$mediaId/${variant.wire}"
        }
    }
}
