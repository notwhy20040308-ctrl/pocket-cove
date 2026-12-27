package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.Locale

internal enum class ReaderUnavailableReason {
    NOT_FOUND_OR_UNSUPPORTED,
    UNAUTHORIZED,
    NETWORK_OR_SERVER
}

internal data class ReaderErrorClassification(
    val reason: ReaderUnavailableReason,
    val detail: String,
    val errorCode: String = ""
)

internal sealed interface DiffFetchResult {
    data class Success(val payload: FileDiffPayload) : DiffFetchResult
    data class Unavailable(
        val reason: ReaderUnavailableReason,
        val detail: String = "",
        val errorCode: String = ""
    ) : DiffFetchResult
}

internal sealed interface MarkdownDocFetchResult {
    data class Success(val payload: MarkdownDocPayload) : MarkdownDocFetchResult
    data class Unavailable(
        val reason: ReaderUnavailableReason,
        val detail: String = "",
        val errorCode: String = ""
    ) : MarkdownDocFetchResult
}

/**
 * Identity-scoped, UTF-8 byte-capped LRU cache returning `(etag, payload)` atomically
 * in a single synchronized lookup.
 */
internal class ReaderPayloadByteCache<T>(
    private val maxTotalBytes: Int = DEFAULT_MAX_BYTES
) {
    companion object {
        internal const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024
    }

    internal data class Entry<T>(
        val etag: String,
        val payload: T,
        val byteSize: Int
    )

    private val entries = LinkedHashMap<String, Entry<T>>(16, 0.75f, true)
    private var totalBytes: Int = 0

    internal fun buildKey(
        gatewayScope: String,
        sessionId: String,
        itemId: String,
        subKey: String,
        rev: String = ""
    ): String = "$gatewayScope|$sessionId|$itemId|$subKey|$rev"

    @Synchronized
    fun getEntry(key: String): Entry<T>? = entries[key]

    @Synchronized
    fun put(key: String, etag: String, payload: T, byteSize: Int) {
        val safeBytes = byteSize.coerceAtLeast(1)
        if (safeBytes > maxTotalBytes) {
            // Do not retain a single payload larger than the entire cache budget
            entries.remove(key)?.let { totalBytes -= it.byteSize }
            return
        }
        entries.remove(key)?.let { totalBytes -= it.byteSize }
        entries[key] = Entry(etag = etag, payload = payload, byteSize = safeBytes)
        totalBytes += safeBytes
        val iter = entries.entries.iterator()
        while (totalBytes > maxTotalBytes && iter.hasNext()) {
            val eldest = iter.next()
            totalBytes -= eldest.value.byteSize
            iter.remove()
        }
    }

    @Synchronized
    fun totalBytes(): Int = totalBytes

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        totalBytes = 0
    }
}

internal object MarkdownDocEtagCache {
    private val cache = ReaderPayloadByteCache<MarkdownDocPayload>(ReaderPayloadByteCache.DEFAULT_MAX_BYTES)

    internal fun cacheKey(
        gatewayScope: String,
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String = ""
    ): String = cache.buildKey(gatewayScope, sessionId, messageId, refIndex.toString(), rev)

    internal fun cacheKey(sessionId: String, messageId: String, refIndex: Int): String =
        cacheKey(gatewayScope = "", sessionId = sessionId, messageId = messageId, refIndex = refIndex, rev = "")

    fun getEntry(
        gatewayScope: String,
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String = ""
    ): ReaderPayloadByteCache.Entry<MarkdownDocPayload>? =
        cache.getEntry(cacheKey(gatewayScope, sessionId, messageId, refIndex, rev))

    fun getEtag(sessionId: String, messageId: String, refIndex: Int): String? =
        getEntry("", sessionId, messageId, refIndex, "")?.etag?.takeIf { it.isNotBlank() }

    fun getPayload(sessionId: String, messageId: String, refIndex: Int): MarkdownDocPayload? =
        getEntry("", sessionId, messageId, refIndex, "")?.payload

    fun put(
        gatewayScope: String,
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String,
        etag: String,
        payload: MarkdownDocPayload
    ) {
        val bytes = estimateMarkdownPayloadBytes(payload, etag)
        cache.put(cacheKey(gatewayScope, sessionId, messageId, refIndex, rev), etag, payload, bytes)
    }

    fun put(sessionId: String, messageId: String, refIndex: Int, etag: String, payload: MarkdownDocPayload) {
        put(
            gatewayScope = "",
            sessionId = sessionId,
            messageId = messageId,
            refIndex = refIndex,
            rev = "",
            etag = etag,
            payload = payload
        )
    }

    fun totalBytes(): Int = cache.totalBytes()

    fun size(): Int = cache.size()

    fun clear() = cache.clear()
}

internal object FileDiffEtagCache {
    private val cache = ReaderPayloadByteCache<FileDiffPayload>(ReaderPayloadByteCache.DEFAULT_MAX_BYTES)

    internal fun cacheKey(
        gatewayScope: String,
        sessionId: String,
        activityId: String,
        childId: String
    ): String = cache.buildKey(gatewayScope, sessionId, activityId, childId, "")

    fun getEntry(
        gatewayScope: String,
        sessionId: String,
        activityId: String,
        childId: String
    ): ReaderPayloadByteCache.Entry<FileDiffPayload>? =
        cache.getEntry(cacheKey(gatewayScope, sessionId, activityId, childId))

    fun put(
        gatewayScope: String,
        sessionId: String,
        activityId: String,
        childId: String,
        etag: String,
        payload: FileDiffPayload
    ) {
        val bytes = estimateDiffPayloadBytes(payload, etag)
        cache.put(cacheKey(gatewayScope, sessionId, activityId, childId), etag, payload, bytes)
    }

    fun totalBytes(): Int = cache.totalBytes()

    fun size(): Int = cache.size()

    fun clear() = cache.clear()
}

private fun estimateMarkdownPayloadBytes(payload: MarkdownDocPayload, etag: String): Int =
    payload.content.toByteArray(Charsets.UTF_8).size +
        payload.fileName.toByteArray(Charsets.UTF_8).size +
        payload.displayPath.toByteArray(Charsets.UTF_8).size +
        payload.title.toByteArray(Charsets.UTF_8).size +
        payload.embeddedAssets.values.sumOf { asset ->
            asset.content.toByteArray(Charsets.UTF_8).size + asset.target.length + asset.mime.length + 16
        } +
        etag.toByteArray(Charsets.UTF_8).size + 64

private fun estimateDiffPayloadBytes(payload: FileDiffPayload, etag: String): Int =
    (payload.byteLength?.takeIf { it > 0 } ?: payload.unifiedDiff.toByteArray(Charsets.UTF_8).size) +
        (payload.rawMarkdown?.toByteArray(Charsets.UTF_8)?.size ?: 0) +
        payload.fileName.toByteArray(Charsets.UTF_8).size +
        payload.displayPath.toByteArray(Charsets.UTF_8).size +
        etag.toByteArray(Charsets.UTF_8).size + 64

internal fun resolveReaderGatewayScope(store: PocketStore): String {
    val ep = runCatching { PocketHttp.activeEndpoint(store) }.getOrNull()
    val gwId = if (ep != null) runCatching { PocketHttp.knownGatewayId(store, ep) }.getOrDefault("") else ""
    val channel = ep?.channel.orEmpty()
    val base = ep?.baseUrl.orEmpty()
    val route = gwId.ifBlank { "$channel|$base" }
    return privateReaderHash(route, readerCredentialScope(store))
}

internal fun isReaderDemoSession(sessionId: String): Boolean =
    sessionId.startsWith("fixture:") || WorkbenchFixtures.isOfflineDemoSessionId(sessionId)

internal fun buildToolChildDiffPath(request: ReaderSheetRequest.ToolChildDiff): String {
    val sid = URLEncoder.encode(request.sessionId, "UTF-8")
    val aid = URLEncoder.encode(request.activityId, "UTF-8")
    val cid = request.childId.trim()
    return if (cid.isEmpty()) {
        "/api/agents/sessions/$sid/messages?view=activity&activityId=$aid&includeDiff=1"
    } else {
        "/api/agents/sessions/$sid/messages?view=activity&activityId=$aid&childId=${URLEncoder.encode(cid, "UTF-8")}"
    }
}

internal fun buildMarkdownDocPath(request: ReaderSheetRequest.MessageMarkdownDoc): String {
    val sid = URLEncoder.encode(request.sessionId, "UTF-8")
    val mid = URLEncoder.encode(request.messageId, "UTF-8")
    val sb = StringBuilder("/api/agents/sessions/$sid/messages?view=document&messageId=$mid&refIndex=${request.refIndex}")
    val rev = request.rev.trim()
    if (rev.isNotEmpty()) {
        sb.append("&rev=").append(URLEncoder.encode(rev, "UTF-8"))
    }
    val sub = request.subPath.trim()
    if (sub.isNotEmpty()) {
        sb.append("&subPath=").append(URLEncoder.encode(sub, "UTF-8"))
    }
    return sb.toString()
}

internal fun buildDocumentMediaPath(
    request: ReaderSheetRequest.MessageMarkdownDoc,
    relativeTarget: String,
): String {
    val sid = URLEncoder.encode(request.sessionId, "UTF-8")
    val mid = URLEncoder.encode(request.messageId, "UTF-8")
    val target = URLEncoder.encode(relativeTarget, "UTF-8")
    val sb = StringBuilder("/api/agents/sessions/$sid/messages?view=document-media&messageId=$mid&refIndex=${request.refIndex}&target=$target")
    val rev = request.rev.trim()
    if (rev.isNotEmpty()) {
        sb.append("&rev=").append(URLEncoder.encode(rev, "UTF-8"))
    }
    val sub = request.subPath.trim()
    if (sub.isNotEmpty()) {
        sb.append("&subPath=").append(URLEncoder.encode(sub, "UTF-8"))
    }
    return sb.toString()
}

/**
 * Parses Gateway's flat top-level diff JSON (`diff` String, `path`/`displayPath`, `op`,
 * `diffScope`, `added`, `removed`, `truncated`, `byteLength`) FIRST, while keeping fallback
 * support for legacy nested `{ activity: { diff: { content } } }` and `{ diff: { content } }` payloads.
 * Avoids calling [parseUnifiedDiff] whenever `added` and `removed` are already supplied by the server.
 */
internal fun parseFileDiffResponse(
    response: JSONObject,
    fallbackFileName: String,
    fallbackOp: String,
    fallbackAdded: Int? = null,
    fallbackRemoved: Int? = null
): FileDiffPayload? {
    val topFlatDiff = response.opt("diff") as? String
    val activityObj = response.optJSONObject("activity")
    val activityFlatDiff = if (topFlatDiff == null) activityObj?.opt("diff") as? String else null

    val sourceObj: JSONObject
    val content: String
    when {
        topFlatDiff != null -> {
            sourceObj = response
            content = topFlatDiff
        }
        activityFlatDiff != null && activityObj != null -> {
            sourceObj = activityObj
            content = activityFlatDiff
        }
        else -> {
            val nested = activityObj?.optJSONObject("diff")
                ?: response.optJSONObject("diff")
                ?: return null
            sourceObj = nested
            content = nested.optString("content")
                .ifBlank { nested.optString("unifiedDiff") }
                .ifBlank { nested.optString("patch") }
        }
    }

    val displayPath = sourceObj.optString("displayPath")
        .ifBlank { sourceObj.optString("path") }
        .ifBlank { sourceObj.optString("file") }
        .ifBlank { sourceObj.optString("fileName") }
    val fileName = displayPath.ifBlank { fallbackFileName }
    val op = sourceObj.optString("op").ifBlank { fallbackOp }

    val hasServerAdded = sourceObj.has("added") && !sourceObj.isNull("added")
    val hasServerRemoved = sourceObj.has("removed") && !sourceObj.isNull("removed")
    val needCountFallback = (!hasServerAdded && fallbackAdded == null) || (!hasServerRemoved && fallbackRemoved == null)
    val parsedForCounts = if (needCountFallback && content.isNotBlank()) parseUnifiedDiff(content) else emptyList()

    val added = when {
        hasServerAdded -> sourceObj.optInt("added")
        fallbackAdded != null -> fallbackAdded
        else -> parsedForCounts.count { it.kind == DiffLineKind.ADDED }
    }
    val removed = when {
        hasServerRemoved -> sourceObj.optInt("removed")
        fallbackRemoved != null -> fallbackRemoved
        else -> parsedForCounts.count { it.kind == DiffLineKind.REMOVED }
    }
    val truncated = sourceObj.optBoolean("truncated", false)
    val isMarkdown = if (sourceObj.has("isMarkdown")) {
        sourceObj.optBoolean("isMarkdown", false)
    } else {
        isMarkdownFileName(fileName)
    }
    val rawMarkdown = (sourceObj.opt("rawMarkdown") as? String)?.takeIf { it.isNotEmpty() }
    val diffScope = normalizeDiffScope(sourceObj.optString("diffScope"))
    val byteLength = if (sourceObj.has("byteLength") && !sourceObj.isNull("byteLength")) {
        sourceObj.optInt("byteLength").takeIf { it >= 0 }
    } else {
        null
    }

    return FileDiffPayload(
        review = ReaderVersion.from(response.optJSONObject("review")),
        fileName = fileName,
        op = op,
        added = added.coerceAtLeast(0),
        removed = removed.coerceAtLeast(0),
        unifiedDiff = content,
        truncated = truncated,
        isMarkdown = isMarkdown,
        rawMarkdown = rawMarkdown,
        diffScope = diffScope,
        displayPath = displayPath,
        byteLength = byteLength
    )
}

internal fun parseMarkdownDocResponse(
    response: JSONObject,
    fallbackFileName: String
): MarkdownDocPayload? {
    val docObj = response.optJSONObject("document")
        ?: response.takeIf { it.has("content") }
        ?: return null
    val title = docObj.optString("title").trim()
    val displayPath = docObj.optString("displayPath")
        .ifBlank { docObj.optString("path") }
        .ifBlank { docObj.optString("file") }
        .ifBlank { docObj.optString("fileName") }
        .trim()
    val fileName = docObj.optString("file")
        .ifBlank { docObj.optString("fileName") }
        .ifBlank { displayPath }
        .ifBlank { title }
        .ifBlank { fallbackFileName }
    val content = (docObj.opt("content") as? String)
        ?: (response.opt("content") as? String)
        ?: return null
    val truncated = docObj.optBoolean("truncated", false)
    val revision = docObj.optString("revision")
        .ifBlank { docObj.optString("rev") }
        .ifBlank { docObj.optString("contentRevision") }
        .ifBlank { response.optString("contentRevision") }
        .trim()
    val sourceKind = normalizeMarkdownSourceKind(docObj.optString("sourceKind"))
    val rawDocKind = docObj.optString("docKind").trim()
        .ifBlank { response.optString("docKind").trim() }
    val ext = docObj.optString("ext").trim()
        .ifBlank { response.optString("ext").trim() }
    val kindHintName = listOf(displayPath, fileName, fallbackFileName)
        .firstOrNull { isSupportedDocumentFileName(it) }
        ?: fileName
    val docKind = resolveDocumentKind(
        docKind = rawDocKind,
        ext = ext,
        fileName = kindHintName
    )
    val (embeddedMedia, embeddedMediaGallery) = parseEmbeddedDocumentMedia(
        docObj.optJSONArray("embeddedMedia") ?: response.optJSONArray("embeddedMedia")
    )
    val embeddedAssets = parseHtmlEmbeddedAssets(
        docObj.optJSONArray("embeddedAssets") ?: response.optJSONArray("embeddedAssets")
    )
    return MarkdownDocPayload(
        fileName = fileName,
        content = content,
        truncated = truncated,
        revision = revision,
        sourceKind = sourceKind,
        displayPath = displayPath,
        title = title,
        review = ReaderVersion.from(response.optJSONObject("review")),
        docKind = docKind,
        ext = ext,
        embeddedMedia = embeddedMedia,
        embeddedMediaGallery = embeddedMediaGallery,
        embeddedAssets = embeddedAssets,
    )
}

private val ALLOWED_HTML_EMBEDDED_ASSET_MIMES = setOf(
    "text/css",
    "text/javascript",
    "application/javascript",
    "image/svg+xml",
)

internal fun parseHtmlEmbeddedAssets(arr: JSONArray?): Map<String, HtmlEmbeddedAsset> {
    if (arr == null || arr.length() == 0) return emptyMap()
    val out = LinkedHashMap<String, HtmlEmbeddedAsset>(arr.length())
    for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val target = item.optString("target", "").trim()
        val mime = item.optString("mime", "").trim().lowercase(Locale.ROOT)
        val content = item.opt("content") as? String ?: continue
        if (target.isEmpty() || mime !in ALLOWED_HTML_EMBEDDED_ASSET_MIMES) continue
        val key = normalizeSandboxDocumentAssetKey(target) ?: continue
        out[key] = HtmlEmbeddedAsset(target = target, mime = mime, content = content)
    }
    return out
}

internal fun classifyReaderException(error: Throwable): ReaderErrorClassification {
    if (error is PocketHttp.ApiError) {
        val rawCode = error.code.orEmpty().trim()
            .ifBlank { error.detail.optString("code", "").trim() }
            .ifBlank { error.detail.optString("error", "").trim() }
            .takeUnless { it.equals("null", ignoreCase = true) }
            .orEmpty()
            .uppercase(Locale.ROOT)
        val serverMsg = error.detail.optString("message", "").trim()
            .takeUnless { it.equals("null", ignoreCase = true) }
            .orEmpty()
        val detail = serverMsg.ifBlank { error.message?.trim().orEmpty() }.take(280)
        val reason = when {
            rawCode == "DOCUMENT_OUTSIDE_ROOT" ||
                rawCode == "DOCUMENT_FILE_MISSING" ||
                rawCode == "DOCUMENT_NOT_FOUND" ||
                rawCode == "DOCUMENT_UNSUPPORTED_TYPE" -> ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
            rawCode == "DOCUMENT_FORBIDDEN" ||
                rawCode == "UNAUTHORIZED" ||
                error.status == 401 ||
                error.status == 403 -> ReaderUnavailableReason.UNAUTHORIZED
            error.status == 400 || error.status == 404 || error.status == 405 || error.status == 501 ->
                ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
            else -> ReaderUnavailableReason.NETWORK_OR_SERVER
        }
        return ReaderErrorClassification(
            reason = reason,
            detail = detail,
            errorCode = rawCode
        )
    }
    val timeout = error is SocketTimeoutException || error.cause is SocketTimeoutException
    val detail = error.message?.trim().orEmpty().take(280)
    return ReaderErrorClassification(
        reason = ReaderUnavailableReason.NETWORK_OR_SERVER,
        detail = detail,
        errorCode = if (timeout) "NETWORK_TIMEOUT" else ""
    )
}

/**
 * On-demand tool child diff loader with identity-scoped, byte-capped ETag cache (zero prefetch).
 * Serves rich zero-personal-leak demo diffs for `fixture:` offline demo sessions.
 */
internal suspend fun fetchToolChildDiff(
    context: Context,
    request: ReaderSheetRequest.ToolChildDiff,
    event: String? = null
): DiffFetchResult {
    if (isReaderDemoSession(request.sessionId)) {
        return DiffFetchResult.Success(buildOfflineDemoFileDiff(request, context))
    }
    return withContext(Dispatchers.IO) {
        try {
            val path = buildToolChildDiffPath(request)
            PocketStore(context).use { store ->
                val gatewayScope = resolveReaderGatewayScope(store)
                val cached = FileDiffEtagCache.getEntry(
                    gatewayScope = gatewayScope,
                    sessionId = request.sessionId,
                    activityId = request.activityId,
                    childId = request.childId
                )
                var res = readReviewedContent(context, store, path, "diff", event, cached?.etag)
                if (res.notModified) {
                    if (cached != null) {
                        return@withContext DiffFetchResult.Success(cached.payload)
                    }
                    // 304 without a local cached payload -> re-issue one unconditional GET
                    res = PocketHttp.requestWithEtag(context, store, path, null)
                }
                val response = res.body ?: return@withContext DiffFetchResult.Unavailable(
                    ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
                )
                val payload = parseFileDiffResponse(
                    response = response,
                    fallbackFileName = request.fileName,
                    fallbackOp = request.op,
                    fallbackAdded = request.added,
                    fallbackRemoved = request.removed
                ) ?: return@withContext DiffFetchResult.Unavailable(
                    ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
                )
                if (res.etag.isNotBlank()) {
                    FileDiffEtagCache.put(
                        gatewayScope = gatewayScope,
                        sessionId = request.sessionId,
                        activityId = request.activityId,
                        childId = request.childId,
                        etag = res.etag,
                        payload = payload
                    )
                }
                DiffFetchResult.Success(payload)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            val classified = classifyReaderException(error)
            DiffFetchResult.Unavailable(
                reason = classified.reason,
                detail = classified.detail,
                errorCode = classified.errorCode
            )
        }
    }
}

/**
 * On-demand Markdown document loader with identity-scoped, byte-capped ETag / `If-None-Match` 304 cache.
 * Serves a clean zero-personal-leak demo document for `fixture:` offline demo sessions.
 */
internal suspend fun fetchMessageMarkdownDoc(
    context: Context,
    request: ReaderSheetRequest.MessageMarkdownDoc,
    event: String? = null
): MarkdownDocFetchResult {
    if (isReaderDemoSession(request.sessionId)) {
        return MarkdownDocFetchResult.Success(buildOfflineDemoMarkdownDoc(request, context))
    }
    return withContext(Dispatchers.IO) {
        try {
            val path = buildMarkdownDocPath(request)
            val cacheRev = if (request.subPath.isBlank()) request.rev else "${request.rev}|sub:${request.subPath}"
            PocketStore(context).use { store ->
                val gatewayScope = resolveReaderGatewayScope(store)
                val cached = MarkdownDocEtagCache.getEntry(
                    gatewayScope = gatewayScope,
                    sessionId = request.sessionId,
                    messageId = request.messageId,
                    refIndex = request.refIndex,
                    rev = cacheRev,
                )
                val nowMs = System.currentTimeMillis()
                val cachedHasExpiredMedia = cached?.payload?.embeddedMediaGallery?.any { it.isExpired(nowMs) } == true
                val conditionalEtag = if (cachedHasExpiredMedia) null else cached?.etag
                var res = if (request.subPath.isNotBlank()) {
                    PocketHttp.requestWithEtag(context, store, path, conditionalEtag)
                } else {
                    readReviewedContent(context, store, path, "content", event, conditionalEtag)
                }
                if (res.notModified) {
                    if (cached != null && !cachedHasExpiredMedia) {
                        return@withContext MarkdownDocFetchResult.Success(cached.payload)
                    }
                    // 304 without fresh cached payload -> re-issue one unconditional GET
                    res = PocketHttp.requestWithEtag(context, store, path, null)
                }
                val body = res.body ?: return@withContext MarkdownDocFetchResult.Unavailable(
                    ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
                )
                val payload = parseMarkdownDocResponse(body, request.fileName)
                    ?: return@withContext MarkdownDocFetchResult.Unavailable(
                        ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
                    )
                val effectiveEtag = res.etag.ifBlank { payload.revision }
                if (effectiveEtag.isNotBlank()) {
                    MarkdownDocEtagCache.put(
                        gatewayScope = gatewayScope,
                        sessionId = request.sessionId,
                        messageId = request.messageId,
                        refIndex = request.refIndex,
                        rev = cacheRev,
                        etag = effectiveEtag,
                        payload = payload
                    )
                }
                MarkdownDocFetchResult.Success(payload)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            val classified = classifyReaderException(error)
            MarkdownDocFetchResult.Unavailable(
                reason = classified.reason,
                detail = classified.detail,
                errorCode = classified.errorCode
            )
        }
    }
}

internal data class MarkdownDiffBaseTarget(
    val eventId: String?,
    val contentId: String?,
    val expectedSha256: String?,
    val isReviewedBookmark: Boolean
)

internal fun resolveMarkdownDiffBaseTarget(
    currentVersion: ReaderVersion?,
    bookmarkedEventId: String?
): MarkdownDiffBaseTarget? {
    val version = currentVersion ?: return null
    val mark = bookmarkedEventId?.takeIf { it.isNotBlank() && it != version.event }
    if (mark != null) {
        return MarkdownDiffBaseTarget(
            eventId = mark,
            contentId = null,
            expectedSha256 = null,
            isReviewedBookmark = true
        )
    }
    val prevEvent = version.previousEvent?.takeIf { it != version.event }
    val prevContent = version.previousContent?.takeIf { it != version.content }
    if (prevEvent == null && prevContent == null) return null
    return MarkdownDiffBaseTarget(
        eventId = prevEvent,
        contentId = prevContent,
        expectedSha256 = version.previousSha256,
        isReviewedBookmark = false
    )
}

/**
 * Loads the base Markdown text for the local `变更` diff tab, preferring 0-network-byte lookup
 * from `reviewed-text-v1.sqlite` whenever [baseTarget.contentId] is already cached locally.
 */
internal suspend fun fetchMarkdownDiffBaseText(
    context: Context,
    request: ReaderSheetRequest.MessageMarkdownDoc,
    currentVersion: ReaderVersion,
    baseTarget: MarkdownDiffBaseTarget
): String? {
    if (!baseTarget.isReviewedBookmark && baseTarget.contentId != null) {
        val localCached = readCachedReviewBody(
            context = context,
            version = currentVersion,
            field = "content",
            contentId = baseTarget.contentId,
            expectedSha256 = baseTarget.expectedSha256
        )
        if (localCached != null) return localCached
    }
    val targetEvent = baseTarget.eventId ?: return null
    return when (val res = fetchMessageMarkdownDoc(context, request, event = targetEvent)) {
        is MarkdownDocFetchResult.Success -> res.payload.content
        is MarkdownDocFetchResult.Unavailable -> null
    }
}

internal fun buildOfflineDemoFileDiff(
    request: ReaderSheetRequest.ToolChildDiff,
    context: Context? = null
): FileDiffPayload = OfflineDemoPackRepository.fileDiff(request, context = context)

internal suspend fun refreshMarkdownDocEmbeddedMedia(
    context: Context,
    request: ReaderSheetRequest.MessageMarkdownDoc,
    event: String? = null
): Pair<Map<String, PocketModels.RichMediaRef>, List<PocketModels.RichMediaRef>>? {
    if (isReaderDemoSession(request.sessionId)) return null
    return withContext(Dispatchers.IO) {
        try {
            val basePath = buildMarkdownDocPath(request)
            val selector = event?.takeIf { it.isNotBlank() }?.let { "&event=$it" }.orEmpty()
            PocketStore(context).use { store ->
                val refreshUrl = if (request.subPath.isNotBlank()) basePath else "$basePath&review=meta$selector"
                val res = PocketHttp.requestWithEtag(context, store, refreshUrl, null)
                val body = res.body ?: return@withContext null
                parseEmbeddedDocumentMedia(
                    body.optJSONArray("embeddedMedia")
                        ?: body.optJSONObject("document")?.optJSONArray("embeddedMedia")
                )
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }
}

internal suspend fun fetchDocumentMediaRef(
    context: Context,
    request: ReaderSheetRequest.MessageMarkdownDoc,
    relativeTarget: String,
): PocketModels.RichMediaRef? {
    if (isReaderDemoSession(request.sessionId)) return null
    val trimmed = relativeTarget.trim()
    if (trimmed.isEmpty() || trimmed.length > 512) return null
    return withContext(Dispatchers.IO) {
        try {
            val path = buildDocumentMediaPath(request, trimmed)
            PocketStore(context).use { store ->
                val body = PocketHttp.request(context, store, "GET", path, null)
                parseSingleEmbeddedMediaRef(body.optJSONObject("media"))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }
}

internal fun buildOfflineDemoMarkdownDoc(
    request: ReaderSheetRequest.MessageMarkdownDoc,
    context: Context? = null
): MarkdownDocPayload = OfflineDemoPackRepository.markdownDoc(request, context = context)
