package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

internal enum class ReaderUnavailableReason {
    NOT_FOUND_OR_UNSUPPORTED,
    UNAUTHORIZED,
    NETWORK_OR_SERVER
}

internal sealed interface DiffFetchResult {
    data class Success(val payload: FileDiffPayload) : DiffFetchResult
    data class Unavailable(val reason: ReaderUnavailableReason, val detail: String = "") : DiffFetchResult
}

internal sealed interface MarkdownDocFetchResult {
    data class Success(val payload: MarkdownDocPayload) : MarkdownDocFetchResult
    data class Unavailable(val reason: ReaderUnavailableReason, val detail: String = "") : MarkdownDocFetchResult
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
    val relayInviteHint = runCatching { store.get("relay_invite", "") }.getOrDefault("").take(12)
    val appKeyHash = runCatching { store.get("app_key", "") }.getOrDefault("").hashCode().toString(16)
    return "$gwId|$channel|$base|$relayInviteHint|$appKeyHash"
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
    val base = "/api/agents/sessions/$sid/messages?view=document&messageId=$mid&refIndex=${request.refIndex}"
    val rev = request.rev.trim()
    return if (rev.isNotEmpty()) {
        "$base&rev=${URLEncoder.encode(rev, "UTF-8")}"
    } else {
        base
    }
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
    val content = (docObj.opt("content") as? String) ?: return null
    val truncated = docObj.optBoolean("truncated", false)
    val revision = docObj.optString("revision").ifBlank { docObj.optString("rev") }
    val sourceKind = normalizeMarkdownSourceKind(docObj.optString("sourceKind"))
    return MarkdownDocPayload(
        fileName = fileName,
        content = content,
        truncated = truncated,
        revision = revision,
        sourceKind = sourceKind,
        displayPath = displayPath,
        title = title
    )
}

private fun classifyReaderException(error: Throwable): Pair<ReaderUnavailableReason, String> {
    if (error is PocketHttp.ApiError) {
        val reason = when {
            error.status == 401 || error.status == 403 -> ReaderUnavailableReason.UNAUTHORIZED
            error.status == 400 || error.status == 404 || error.status == 405 || error.status == 501 ->
                ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED
            else -> ReaderUnavailableReason.NETWORK_OR_SERVER
        }
        return reason to (error.message?.take(120).orEmpty())
    }
    return ReaderUnavailableReason.NETWORK_OR_SERVER to ""
}

/**
 * On-demand tool child diff loader with identity-scoped, byte-capped ETag cache (zero prefetch).
 * Serves rich zero-personal-leak demo diffs for `fixture:` offline demo sessions.
 */
internal suspend fun fetchToolChildDiff(
    context: Context,
    request: ReaderSheetRequest.ToolChildDiff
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
                var res = PocketHttp.requestWithEtag(
                    context,
                    store,
                    path,
                    cached?.etag?.takeIf { it.isNotBlank() }
                )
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
            val (reason, detail) = classifyReaderException(error)
            DiffFetchResult.Unavailable(reason, detail)
        }
    }
}

/**
 * On-demand Markdown document loader with identity-scoped, byte-capped ETag / `If-None-Match` 304 cache.
 * Serves a clean zero-personal-leak demo document for `fixture:` offline demo sessions.
 */
internal suspend fun fetchMessageMarkdownDoc(
    context: Context,
    request: ReaderSheetRequest.MessageMarkdownDoc
): MarkdownDocFetchResult {
    if (isReaderDemoSession(request.sessionId)) {
        return MarkdownDocFetchResult.Success(buildOfflineDemoMarkdownDoc(request, context))
    }
    return withContext(Dispatchers.IO) {
        try {
            val path = buildMarkdownDocPath(request)
            PocketStore(context).use { store ->
                val gatewayScope = resolveReaderGatewayScope(store)
                val cached = MarkdownDocEtagCache.getEntry(
                    gatewayScope = gatewayScope,
                    sessionId = request.sessionId,
                    messageId = request.messageId,
                    refIndex = request.refIndex,
                    rev = request.rev
                )
                var res = PocketHttp.requestWithEtag(
                    context,
                    store,
                    path,
                    cached?.etag?.takeIf { it.isNotBlank() }
                )
                if (res.notModified) {
                    if (cached != null) {
                        return@withContext MarkdownDocFetchResult.Success(cached.payload)
                    }
                    // 304 without cached payload -> re-issue one unconditional GET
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
                        rev = request.rev,
                        etag = effectiveEtag,
                        payload = payload
                    )
                }
                MarkdownDocFetchResult.Success(payload)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            val (reason, detail) = classifyReaderException(error)
            MarkdownDocFetchResult.Unavailable(reason, detail)
        }
    }
}

internal fun buildOfflineDemoFileDiff(
    request: ReaderSheetRequest.ToolChildDiff,
    context: Context? = null
): FileDiffPayload = OfflineDemoPackRepository.fileDiff(request, context = context)

internal fun buildOfflineDemoMarkdownDoc(
    request: ReaderSheetRequest.MessageMarkdownDoc,
    context: Context? = null
): MarkdownDocPayload = OfflineDemoPackRepository.markdownDoc(request, context = context)
