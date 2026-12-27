package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import java.io.File
import java.net.URLDecoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Immutable
internal data class MarkdownRichMediaHost(
    val sessionId: String,
    val documentKey: String,
    val mediaByTarget: Map<String, PocketModels.RichMediaRef>,
    val gallery: List<PocketModels.RichMediaRef>,
    val resources: ChatResources,
    val onOpenLightbox: (OpenedRichMediaImage) -> Unit,
    val resolveDynamicTarget: (suspend (relativeTarget: String, forceRefresh: Boolean) -> PocketModels.RichMediaRef?)? = null,
    val dynamicGalleryProvider: (() -> List<PocketModels.RichMediaRef>)? = null,
) {
    fun resolve(rawTarget: String): PocketModels.RichMediaRef? {
        if (mediaByTarget.isEmpty()) return null
        val trimmed = parseMarkdownImageDestination(rawTarget)
        if (trimmed.isEmpty()) return null
        mediaByTarget[trimmed]?.let { return it }
        val normalized = normalizeMarkdownMediaTargetKey(trimmed)
        if (normalized.isNotEmpty()) {
            mediaByTarget[normalized]?.let { return it }
        }
        return null
    }

    fun effectiveGallery(fallback: PocketModels.RichMediaRef? = null): List<PocketModels.RichMediaRef> {
        val combined = ArrayList<PocketModels.RichMediaRef>(gallery.size + 8)
        val seen = LinkedHashSet<String>()
        fun addUnique(ref: PocketModels.RichMediaRef) {
            val id = ref.revision.ifBlank { ref.mediaId }
            if (seen.add(id)) combined.add(ref)
        }
        gallery.forEach(::addUnique)
        dynamicGalleryProvider?.invoke()?.forEach(::addUnique)
        if (fallback != null) addUnique(fallback)
        return combined
    }

    fun galleryIndexFor(ref: PocketModels.RichMediaRef, list: List<PocketModels.RichMediaRef> = gallery): Int {
        val idx = list.indexOfFirst {
            (ref.revision.isNotEmpty() && it.revision == ref.revision) ||
                (ref.mediaId.isNotEmpty() && it.mediaId == ref.mediaId)
        }
        return if (idx >= 0) idx else 0
    }
}

internal val LocalMarkdownRichMedia = compositionLocalOf<MarkdownRichMediaHost?> { null }

internal sealed interface MarkdownParagraphSegment {
    data class Text(val markdown: String) : MarkdownParagraphSegment
    data class Image(val alt: String, val target: String) : MarkdownParagraphSegment
}

internal enum class MarkdownAlertKind {
    NOTE,
    TIP,
    IMPORTANT,
    WARNING,
    CAUTION,
}

internal data class MarkdownAlertSpec(
    val kind: MarkdownAlertKind,
    val bodyMarkdown: String,
)

private val CAROUSEL_SLIDE_DIVIDER_REGEX = Regex("""^\s*<!--\s*slide\s*-->\s*$""", RegexOption.IGNORE_CASE)
private val ALERT_HEADER_REGEX = Regex("""^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*(.*)$""", RegexOption.IGNORE_CASE)
private val DEST_TITLE_SUFFIX_REGEX = Regex("""\s+(?:"[^"]*"|'[^']*')\s*$""")

internal const val OFFLINE_DEMO_ASSET_URI_PREFIX = "file:///android_asset/offline-demo/"
private const val ANDROID_ASSET_URI_PREFIX = "file:///android_asset/"
private const val OFFLINE_DEMO_ASSET_ROOT = "offline-demo/"
private val OFFLINE_DEMO_ASSET_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
private val OFFLINE_DEMO_IMAGE_EXTENSIONS = setOf(".png", ".webp", ".jpg", ".jpeg")

internal data class OfflineDemoAssetMediaEntry(
    val assetPath: String,
    val ref: PocketModels.RichMediaRef,
)

/**
 * Strictly resolves bundled APK offline-demo image URIs (`file:///android_asset/offline-demo/...`)
 * to their relative Android asset path (`offline-demo/...`). Rejects arbitrary local paths,
 * path traversal segments, percent-encoding, and non-image extensions.
 */
internal fun resolveOfflineDemoAssetPath(rawTarget: String): String? {
    val dest = parseMarkdownImageDestination(rawTarget)
    if (dest.isEmpty() || dest.contains('\\') || dest.contains('\u0000') || dest.contains('%')) {
        return null
    }
    if (!dest.startsWith(ANDROID_ASSET_URI_PREFIX, ignoreCase = true)) return null
    val afterAssetRoot = dest.substring(ANDROID_ASSET_URI_PREFIX.length)
    if (!afterAssetRoot.startsWith(OFFLINE_DEMO_ASSET_ROOT)) return null
    val stripped = afterAssetRoot.substringBefore('#').substringBefore('?')
    val relativeAfterDemo = stripped.removePrefix(OFFLINE_DEMO_ASSET_ROOT)
    if (relativeAfterDemo.isEmpty() || relativeAfterDemo.endsWith('/')) return null
    val segments = relativeAfterDemo.split('/')
    if (segments.any { seg ->
            seg.isEmpty() || seg == "." || seg == ".." || !OFFLINE_DEMO_ASSET_SEGMENT_REGEX.matches(seg)
        }
    ) {
        return null
    }
    val lower = stripped.lowercase(Locale.ROOT)
    if (OFFLINE_DEMO_IMAGE_EXTENSIONS.none { lower.endsWith(it) }) return null
    return stripped
}

internal fun buildOfflineDemoAssetMediaRef(
    assetPath: String,
    label: String,
    aspectRatio: Float = 16f / 9f,
): PocketModels.RichMediaRef {
    val slug = assetPath.replace(Regex("[^A-Za-z0-9_-]"), "_").takeLast(80)
    val mediaId = "demo_asset_$slug".padEnd(20, '0')
    val revision = "offline-demo-asset-v1:$assetPath"
    val resolvedLabel = label.trim().ifBlank { assetPath.substringAfterLast('/') }
    return PocketModels.RichMediaRef(
        0,
        1,
        "image",
        resolvedLabel,
        mediaId,
        revision,
        "2099-01-01T00:00:00Z",
        0L,
        aspectRatio,
        assetPath,
        true,
    )
}

internal fun extractOfflineDemoCarouselAssets(slides: List<String>): List<OfflineDemoAssetMediaEntry> {
    val entries = ArrayList<OfflineDemoAssetMediaEntry>()
    val seenPaths = LinkedHashSet<String>()
    for (slide in slides) {
        for (segment in splitMarkdownParagraphImages(slide)) {
            val img = segment as? MarkdownParagraphSegment.Image ?: continue
            val assetPath = resolveOfflineDemoAssetPath(img.target) ?: continue
            if (seenPaths.add(assetPath)) {
                entries.add(
                    OfflineDemoAssetMediaEntry(
                        assetPath = assetPath,
                        ref = buildOfflineDemoAssetMediaRef(assetPath = assetPath, label = img.alt),
                    )
                )
            }
        }
    }
    return entries
}

internal object OfflineDemoAssetBitmapCache {
    private val cache = LruCache<String, Bitmap>(12)

    fun get(assetPath: String): Bitmap? = cache.get(assetPath)

    fun put(assetPath: String, bitmap: Bitmap) {
        cache.put(assetPath, bitmap)
    }

    fun clear() {
        cache.evictAll()
    }
}

internal fun decodeOfflineDemoAssetBitmap(context: Context, assetPath: String): Bitmap? {
    OfflineDemoAssetBitmapCache.get(assetPath)?.let { return it }
    val decoded = runCatching {
        context.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream)
        }
    }.getOrNull() ?: return null
    OfflineDemoAssetBitmapCache.put(assetPath, decoded)
    return decoded
}

internal class OfflineDemoAssetChatResources(
    context: Context,
    private val assetPathsByMediaId: Map<String, String>,
) : ChatResources {
    private val appContext = context.applicationContext

    override fun initialMode(canSteer: Boolean): WorkbenchModels.SendActionKind =
        WorkbenchModels.SendActionKind.QUEUE

    override fun camera(): String = ""

    override fun saveCamera(value: String) = Unit

    override fun thumbnail(url: String): Bitmap? = null

    override fun attachment(url: String): File =
        throw UnsupportedOperationException("Offline demo assets do not expose remote attachments")

    override fun children(): List<PocketModels.SessionItem> = emptyList()

    override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView =
        throw UnsupportedOperationException("Offline demo asset resources do not serve subagents")

    override fun cachedRichMediaThumb(ref: PocketModels.RichMediaRef): Bitmap? {
        val path = resolveAssetPath(ref) ?: return null
        return OfflineDemoAssetBitmapCache.get(path)
    }

    override suspend fun richMediaThumb(
        messageId: String,
        ref: PocketModels.RichMediaRef,
    ): Pair<Bitmap?, RichMediaOutcome> = loadAsset(ref)

    override suspend fun richMediaFull(
        messageId: String,
        ref: PocketModels.RichMediaRef,
    ): Pair<Bitmap?, RichMediaOutcome> = loadAsset(ref)

    override suspend fun richMediaFullFile(
        messageId: String,
        ref: PocketModels.RichMediaRef,
    ): RichMediaOutcome = withContext(Dispatchers.IO) {
        val path = resolveAssetPath(ref)
            ?: return@withContext RichMediaOutcome.Failed("Asset unavailable")
        val cachedFile = materializeCacheFile(path)
            ?: return@withContext RichMediaOutcome.Failed("Cache unavailable")
        RichMediaOutcome.Success(file = cachedFile, fromCache = true)
    }

    override suspend fun richMediaLossless(
        messageId: String,
        ref: PocketModels.RichMediaRef,
    ): Pair<Bitmap?, RichMediaOutcome> = loadAsset(ref)

    private fun resolveAssetPath(ref: PocketModels.RichMediaRef): String? {
        assetPathsByMediaId[ref.mediaId]?.let { return it }
        val href = ref.href.trim()
        if (href.isEmpty()) return null
        return resolveOfflineDemoAssetPath(ANDROID_ASSET_URI_PREFIX + href)
    }

    private suspend fun loadAsset(ref: PocketModels.RichMediaRef): Pair<Bitmap?, RichMediaOutcome> =
        withContext(Dispatchers.IO) {
            val path = resolveAssetPath(ref)
                ?: return@withContext null to RichMediaOutcome.Failed("Asset unavailable")
            val bmp = decodeOfflineDemoAssetBitmap(appContext, path)
                ?: return@withContext null to RichMediaOutcome.Failed("Asset decode failed")
            val cachedFile = materializeCacheFile(path)
            if (cachedFile != null) {
                bmp to RichMediaOutcome.Success(file = cachedFile, fromCache = true)
            } else {
                bmp to RichMediaOutcome.Failed("Cache unavailable")
            }
        }

    private fun materializeCacheFile(assetPath: String): File? = runCatching {
        val dir = File(appContext.cacheDir, "offline-demo-media")
        if (!dir.exists()) dir.mkdirs()
        val safeName = assetPath.substringAfterLast('/')
        val target = File(dir, safeName)
        if (!target.isFile || target.length() == 0L) {
            appContext.assets.open(assetPath).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        target
    }.getOrNull()
}

internal fun parseMarkdownImageDestination(raw: String): String {
    var s = raw.trim()
    if (s.isEmpty()) return ""
    if (s.startsWith("<")) {
        val close = s.indexOf('>')
        return if (close > 1) s.substring(1, close).trim() else ""
    }
    s = DEST_TITLE_SUFFIX_REGEX.replace(s, "").trim()
    return s
}

internal fun normalizeMarkdownMediaTargetKey(raw: String): String {
    val dest = parseMarkdownImageDestination(raw)
    if (dest.isEmpty()) return ""
    val unescaped = dest.replace("\\(", "(").replace("\\)", ")")
    val decoded = runCatching {
        if ('%' in unescaped) URLDecoder.decode(unescaped.replace("+", "%2B"), "UTF-8") else unescaped
    }.getOrDefault(unescaped).trim()
    var path = decoded.replace('\\', '/')
    if (path.startsWith("file:///", ignoreCase = true)) {
        val after = path.substring(8)
        path = if (after.length >= 2 && after[1] == ':') after else "/$after"
    }
    while (path.startsWith("./")) {
        path = path.substring(2)
    }
    return path.lowercase(Locale.ROOT)
}

internal fun parseSingleEmbeddedMediaRef(rawObj: JSONObject?): PocketModels.RichMediaRef? {
    if (rawObj == null) return null
    val synthetic = JSONObject(rawObj.toString()).apply {
        put("start", 0)
        put("end", 1)
        if (optString("kind", "").isBlank()) put("kind", "image")
    }
    val parsed = PocketModels.parseRichRefs(JSONArray().put(synthetic), "x").firstOrNull() ?: return null
    return parsed.takeIf { it.isFetchableImage() || it.isPlayableClip() || it.isPlayableAudio() }
}

internal fun parseEmbeddedDocumentMedia(
    arr: JSONArray?,
): Pair<Map<String, PocketModels.RichMediaRef>, List<PocketModels.RichMediaRef>> {
    if (arr == null || arr.length() == 0) return emptyMap<String, PocketModels.RichMediaRef>() to emptyList()
    val byTarget = LinkedHashMap<String, PocketModels.RichMediaRef>()
    val gallery = ArrayList<PocketModels.RichMediaRef>(arr.length())
    val seenIdentity = LinkedHashSet<String>()
    for (i in 0 until arr.length()) {
        val rawObj = arr.optJSONObject(i) ?: continue
        val target = parseMarkdownImageDestination(rawObj.optString("target", ""))
        if (target.isEmpty()) continue
        val parsed = parseSingleEmbeddedMediaRef(rawObj) ?: continue
        byTarget[target] = parsed
        val normKey = normalizeMarkdownMediaTargetKey(target)
        if (normKey.isNotEmpty() && normKey !in byTarget) {
            byTarget[normKey] = parsed
        }
        val identity = parsed.revision.ifBlank { parsed.mediaId }
        if (parsed.isFetchableImage() && seenIdentity.add(identity)) {
            gallery.add(parsed)
        }
    }
    return byTarget to gallery
}

/**
 * Splits a Markdown paragraph containing `![alt](target)` image markers into ordered text and
 * image segments while respecting escaped `\![`, balanced brackets/parentheses, and inline code spans.
 * Returns an empty list if the paragraph contains no valid image syntax.
 */
internal fun splitMarkdownParagraphImages(paragraphMarkdown: String): List<MarkdownParagraphSegment> {
    if (!paragraphMarkdown.contains("![")) return emptyList()
    val segments = ArrayList<MarkdownParagraphSegment>()
    val len = paragraphMarkdown.length
    var cursor = 0
    var i = 0
    var inBacktickLen = 0
    var sawImage = false

    while (i < len) {
        val ch = paragraphMarkdown[i]
        if (ch == '`') {
            var count = 0
            while (i + count < len && paragraphMarkdown[i + count] == '`') count++
            inBacktickLen = when {
                inBacktickLen == 0 -> count
                inBacktickLen == count -> 0
                else -> inBacktickLen
            }
            i += count
            continue
        }
        if (inBacktickLen > 0 || ch != '!' || i + 1 >= len || paragraphMarkdown[i + 1] != '[') {
            i++
            continue
        }
        // Check escaped \![
        var slashes = 0
        var back = i - 1
        while (back >= 0 && paragraphMarkdown[back] == '\\') {
            slashes++
            back--
        }
        if (slashes % 2 == 1) {
            i += 2
            continue
        }
        // Scan [alt]
        var altEnd = -1
        var bracketDepth = 0
        var j = i + 2
        while (j < len) {
            val c = paragraphMarkdown[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (c == '[') {
                bracketDepth++
            } else if (c == ']') {
                if (bracketDepth == 0) {
                    altEnd = j
                    break
                }
                bracketDepth--
            }
            j++
        }
        if (altEnd < 0 || altEnd + 1 >= len || paragraphMarkdown[altEnd + 1] != '(') {
            i += 2
            continue
        }
        // Scan (target)
        var destEnd = -1
        var parenDepth = 0
        var inAngle = false
        j = altEnd + 2
        while (j < len) {
            val c = paragraphMarkdown[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (j == altEnd + 2 && c == '<') {
                inAngle = true
                j++
                continue
            }
            if (inAngle) {
                if (c == '>') inAngle = false
                j++
                continue
            }
            if (c == '(') {
                parenDepth++
            } else if (c == ')') {
                if (parenDepth == 0) {
                    destEnd = j
                    break
                }
                parenDepth--
            }
            j++
        }
        if (destEnd < 0) {
            i += 2
            continue
        }
        val alt = paragraphMarkdown.substring(i + 2, altEnd).replace("\\]", "]").replace("\\[", "[").trim()
        val rawDest = paragraphMarkdown.substring(altEnd + 2, destEnd)
        val target = parseMarkdownImageDestination(rawDest)
        if (target.isEmpty()) {
            i = destEnd + 1
            continue
        }
        val before = paragraphMarkdown.substring(cursor, i).trim()
        if (before.isNotEmpty()) {
            segments.add(MarkdownParagraphSegment.Text(before))
        }
        segments.add(MarkdownParagraphSegment.Image(alt = alt, target = target))
        sawImage = true
        cursor = destEnd + 1
        i = destEnd + 1
    }

    if (!sawImage) return emptyList()
    val tail = paragraphMarkdown.substring(cursor).trim()
    if (tail.isNotEmpty()) {
        segments.add(MarkdownParagraphSegment.Text(tail))
    }
    return segments
}

/**
 * Splits a fenced `carousel` block body by `<!-- slide -->` separators while respecting
 * inner fenced code blocks (so a literal `<!-- slide -->` inside code is preserved).
 */
internal fun splitMarkdownCarouselSlides(carouselBody: String): List<String> {
    if (carouselBody.isBlank()) return emptyList()
    val lines = carouselBody.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val slides = ArrayList<String>()
    val current = StringBuilder()
    var fenceChar: Char? = null
    var fenceLen = 0

    for (line in lines) {
        val trimmed = line.trimStart()
        val first = trimmed.firstOrNull()
        if (first == '`' || first == '~') {
            var count = 0
            while (count < trimmed.length && trimmed[count] == first) count++
            if (count >= 3) {
                val rest = trimmed.substring(count)
                if (fenceChar == null) {
                    if (first != '`' || !rest.contains('`')) {
                        fenceChar = first
                        fenceLen = count
                    }
                } else if (fenceChar == first && count >= fenceLen && rest.isBlank()) {
                    fenceChar = null
                    fenceLen = 0
                }
            }
        }

        if (fenceChar == null && CAROUSEL_SLIDE_DIVIDER_REGEX.matches(line)) {
            val built = current.toString().trim()
            if (built.isNotEmpty()) slides.add(built)
            current.setLength(0)
            continue
        }

        if (current.isNotEmpty()) current.append('\n')
        current.append(line)
    }

    val last = current.toString().trim()
    if (last.isNotEmpty()) slides.add(last)
    return slides
}

/**
 * Detects GitHub Flavored Markdown Alert blockquotes (`> [!NOTE]`, `[!TIP]`, `[!IMPORTANT]`,
 * `[!WARNING]`, `[!CAUTION]`) and returns the alert kind plus unquoted inner Markdown body.
 */
internal fun parseMarkdownAlertQuote(rawQuoteSlice: String): MarkdownAlertSpec? {
    if (!rawQuoteSlice.contains("[!")) return null
    val rawLines = rawQuoteSlice.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val stripped = rawLines.map { line ->
        val t = line.trimStart()
        if (t.startsWith(">")) {
            val after = t.substring(1)
            if (after.startsWith(" ")) after.substring(1) else after
        } else {
            line
        }
    }
    val firstNonBlankIdx = stripped.indexOfFirst { it.isNotBlank() }
    if (firstNonBlankIdx < 0) return null
    val firstLine = stripped[firstNonBlankIdx].trim()
    val match = ALERT_HEADER_REGEX.matchEntire(firstLine) ?: return null
    val kind = when (match.groupValues[1].uppercase(Locale.ROOT)) {
        "NOTE" -> MarkdownAlertKind.NOTE
        "TIP" -> MarkdownAlertKind.TIP
        "IMPORTANT" -> MarkdownAlertKind.IMPORTANT
        "WARNING" -> MarkdownAlertKind.WARNING
        "CAUTION" -> MarkdownAlertKind.CAUTION
        else -> return null
    }
    val remainderOnFirstLine = match.groupValues[2].trim()
    val bodyLines = buildList {
        if (remainderOnFirstLine.isNotEmpty()) add(remainderOnFirstLine)
        for (idx in (firstNonBlankIdx + 1) until stripped.size) {
            add(stripped[idx])
        }
    }
    val body = bodyLines.joinToString("\n").trim()
    return MarkdownAlertSpec(kind = kind, bodyMarkdown = body)
}

internal class DocumentImageResources(
    private val delegate: ChatResources,
    private val reload: suspend () -> List<PocketModels.RichMediaRef>,
) : ChatResources by delegate {
    override suspend fun richMediaThumb(messageId: String, ref: PocketModels.RichMediaRef) =
        loadWithRenewal(messageId, ref, delegate::richMediaThumb)

    override suspend fun richMediaFull(messageId: String, ref: PocketModels.RichMediaRef) =
        loadWithRenewal(messageId, ref, delegate::richMediaFull)

    override suspend fun richMediaFullFile(messageId: String, ref: PocketModels.RichMediaRef) =
        loadFileWithRenewal(messageId, ref, delegate::richMediaFullFile)

    override suspend fun richMediaClipFile(messageId: String, ref: PocketModels.RichMediaRef) =
        loadFileWithRenewal(messageId, ref) { id, item ->
            delegate.richMediaClipFile(id, item) ?: RichMediaOutcome.Failed("未配置富媒体通道")
        }

    override suspend fun richMediaLossless(messageId: String, ref: PocketModels.RichMediaRef) =
        loadWithRenewal(messageId, ref, delegate::richMediaLossless)

    private suspend fun loadFileWithRenewal(
        docKey: String,
        ref: PocketModels.RichMediaRef,
        load: suspend (String, PocketModels.RichMediaRef) -> RichMediaOutcome,
    ): RichMediaOutcome {
        val result = load(docKey, ref)
        if (result !is RichMediaOutcome.Expired && result !is RichMediaOutcome.GoneOrNotFound) {
            return result
        }
        val renewed = try {
            reload().firstOrNull { it.revision == ref.revision && it.mediaId != ref.mediaId }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        return if (renewed == null) result else load(docKey, renewed)
    }

    private suspend fun loadWithRenewal(
        docKey: String,
        ref: PocketModels.RichMediaRef,
        load: suspend (String, PocketModels.RichMediaRef) -> Pair<Bitmap?, RichMediaOutcome>,
    ): Pair<Bitmap?, RichMediaOutcome> {
        val result = load(docKey, ref)
        if (result.second !is RichMediaOutcome.Expired && result.second !is RichMediaOutcome.GoneOrNotFound) {
            return result
        }
        val renewed = try {
            reload().firstOrNull { it.revision == ref.revision && it.mediaId != ref.mediaId }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        return if (renewed == null) result else load(docKey, renewed)
    }
}
