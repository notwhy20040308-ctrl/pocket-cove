package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import java.net.URLDecoder
import java.util.Locale

internal const val READER_MAX_SEGMENT_CHARS = 240
internal const val READER_MIN_SCROLL_VIEWPORT_DP = 240f
internal const val READER_MAX_SCROLL_VIEWPORT_DP = 1200f

internal enum class DocumentViewMode {
    RENDERED,
    RAW,
    DIFF
}

internal enum class DiffLineKind {
    HUNK_HEADER,
    CONTEXT,
    ADDED,
    REMOVED,
    META
}

internal data class ParsedDiffLine(
    val kind: DiffLineKind,
    val oldLine: Int?,
    val newLine: Int?,
    val text: String
)

@Immutable
internal data class PreparedDiffLine(
    val kind: DiffLineKind,
    val oldLine: Int?,
    val newLine: Int?,
    val text: String,
    val isContinuation: Boolean = false
)

@Immutable
internal data class PreparedDiffDocument(
    val lines: List<PreparedDiffLine>,
    val maxLineNumber: Int,
    val maxVisualWidthChars: Int,
    val boundedScrollWidthDp: Float,
    val hasLongSegmentedLines: Boolean,
    val isSnapshot: Boolean = false,
    val copyableText: String
)

@Immutable
internal data class PreparedSourceLine(
    val lineNumber: Int?,
    val text: String,
    val isContinuation: Boolean = false
)

@Immutable
internal data class PreparedSourceDocument(
    val lines: List<PreparedSourceLine>,
    val maxLineNumber: Int,
    val maxVisualWidthChars: Int,
    val boundedScrollWidthDp: Float,
    val hasLongSegmentedLines: Boolean,
    val copyableText: String
)

internal data class FileDiffPayload(
    val fileName: String,
    val op: String,
    val added: Int,
    val removed: Int,
    val unifiedDiff: String,
    val truncated: Boolean = false,
    val isMarkdown: Boolean = false,
    val rawMarkdown: String? = null,
    val diffScope: String = "unified",
    val displayPath: String = "",
    val byteLength: Int? = null,
    val review: ReaderVersion? = null
)

internal enum class ReaderDocumentKind {
    MARKDOWN,
    HTML
}

@Immutable
internal data class HtmlEmbeddedAsset(
    val target: String,
    val mime: String,
    val content: String,
)

internal data class MarkdownDocPayload(
    val fileName: String,
    val content: String,
    val truncated: Boolean = false,
    val revision: String = "",
    val sourceKind: String = "current_file",
    val displayPath: String = "",
    val title: String = "",
    val review: ReaderVersion? = null,
    val docKind: ReaderDocumentKind = ReaderDocumentKind.MARKDOWN,
    val ext: String = "",
    val embeddedMedia: Map<String, PocketModels.RichMediaRef> = emptyMap(),
    val embeddedMediaGallery: List<PocketModels.RichMediaRef> = emptyList(),
    val embeddedAssets: Map<String, HtmlEmbeddedAsset> = emptyMap(),
) {
    val isHtml: Boolean get() = docKind == ReaderDocumentKind.HTML
}

internal fun normalizeDiffScope(raw: String?): String = when (raw?.trim()?.lowercase(Locale.ROOT)) {
    "snippet" -> "snippet"
    "snapshot" -> "snapshot"
    else -> "unified"
}

internal fun normalizeMarkdownSourceKind(raw: String?): String =
    raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "current_file"

/**
 * Extracts neutral source lines for `diffScope == "snapshot"` write snapshots, supporting
 * both plain file content and unified `+`-prefixed write payloads without green diff tints.
 */
internal fun extractSnapshotLines(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    val rawLines = normalized.split('\n').let { list ->
        if (list.isNotEmpty() && list.last().isEmpty()) list.dropLast(1) else list
    }
    if (rawLines.isEmpty()) return emptyList()
    val hasUnifiedMarkers = rawLines.any { HUNK_HEADER_REGEX.matches(it) } ||
        (rawLines.any { it.startsWith("--- ") } && rawLines.any { it.startsWith("+++ ") })
    if (hasUnifiedMarkers) {
        return parseUnifiedDiff(normalized)
            .filter { it.kind != DiffLineKind.META && it.kind != DiffLineKind.HUNK_HEADER }
            .map { it.text }
    }
    return rawLines
}

internal data class MarkdownFileRef(
    val index: Int,
    val label: String,
    val rawHref: String,
    val fileName: String,
    val normalizedPath: String
)

internal sealed interface ReaderSheetRequest {
    val sessionId: String
    val fileName: String

    data class ToolChildDiff(
        override val sessionId: String,
        val activityId: String,
        val childId: String,
        override val fileName: String,
        val op: String,
        val added: Int?,
        val removed: Int?
    ) : ReaderSheetRequest

    data class MessageMarkdownDoc(
        override val sessionId: String,
        val messageId: String,
        val refIndex: Int,
        override val fileName: String,
        val fallbackPath: String = "",
        val rev: String = "",
        val subPath: String = "",
    ) : ReaderSheetRequest

    data class ProjectBoard(
        val boardId: String,
        val projectId: String,
        val boardTitle: String,
        val sourceSessionId: String,
        val feedbackSessionId: String,
        override val fileName: String,
        val displayPath: String = "",
        val subPath: String = "",
    ) : ReaderSheetRequest {
        override val sessionId: String get() = boardMediaScopeId(boardId)
    }
}

private val HUNK_HEADER_REGEX = Regex("""^@@\s+-(\d+)(?:,(\d+))?\s+\+(\d+)(?:,(\d+))?\s+@@.*$""")

private val META_PREFIXES = listOf(
    "diff --git ",
    "diff -u ",
    "index ",
    "--- ",
    "+++ ",
    "new file mode ",
    "deleted file mode ",
    "old mode ",
    "new mode ",
    "rename from ",
    "rename to ",
    "copy from ",
    "copy to ",
    "similarity index ",
    "dissimilarity index ",
    "Binary files ",
    "GIT binary patch"
)

/**
 * Splits overly long single lines into bounded display segments without breaking UTF-16 surrogate pairs.
 * Keeps normal lines allocation-free while preventing Compose Constraints overflow on 64 KiB+ single lines.
 */
internal fun segmentLongLine(
    text: String,
    maxChars: Int = READER_MAX_SEGMENT_CHARS
): List<String> {
    val limit = maxChars.coerceAtLeast(32)
    if (text.length <= limit) return listOf(text)
    val out = ArrayList<String>((text.length + limit - 1) / limit)
    var start = 0
    while (start < text.length) {
        var end = (start + limit).coerceAtMost(text.length)
        if (end < text.length && end > start + 1 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        out.add(text.substring(start, end))
        start = end
    }
    return out
}

internal fun computeBoundedScrollWidthDp(maxVisualWidthChars: Int): Float =
    (maxVisualWidthChars * 7.45f + 24f)
        .coerceIn(READER_MIN_SCROLL_VIEWPORT_DP, READER_MAX_SCROLL_VIEWPORT_DP)

/**
 * Pre-parses and segments a [FileDiffPayload] into immutable display lines off the main thread.
 * Always preserves the full un-chunked text in [PreparedDiffDocument.copyableText] (or clean snapshot text).
 */
internal fun prepareDiffDocument(
    payload: FileDiffPayload,
    maxSegmentChars: Int = READER_MAX_SEGMENT_CHARS
): PreparedDiffDocument {
    val scope = normalizeDiffScope(payload.diffScope)
    if (scope == "snapshot") {
        val snapshotLines = extractSnapshotLines(payload.unifiedDiff)
        if (snapshotLines.isEmpty()) {
            return PreparedDiffDocument(
                lines = emptyList(),
                maxLineNumber = 1,
                maxVisualWidthChars = 0,
                boundedScrollWidthDp = READER_MIN_SCROLL_VIEWPORT_DP,
                hasLongSegmentedLines = false,
                isSnapshot = true,
                copyableText = ""
            )
        }
        val out = ArrayList<PreparedDiffLine>(snapshotLines.size)
        var maxWidth = 0
        var hasSegmented = false
        for (i in snapshotLines.indices) {
            val segments = segmentLongLine(snapshotLines[i], maxSegmentChars)
            if (segments.size > 1) hasSegmented = true
            for (segIdx in segments.indices) {
                val seg = segments[segIdx]
                val w = computeDiffLineVisualWidth(seg)
                if (w > maxWidth) maxWidth = w
                out.add(
                    PreparedDiffLine(
                        kind = DiffLineKind.CONTEXT,
                        oldLine = null,
                        newLine = if (segIdx == 0) i + 1 else null,
                        text = seg,
                        isContinuation = segIdx > 0
                    )
                )
            }
        }
        return PreparedDiffDocument(
            lines = out,
            maxLineNumber = maxOf(1, snapshotLines.size),
            maxVisualWidthChars = maxWidth,
            boundedScrollWidthDp = computeBoundedScrollWidthDp(maxWidth),
            hasLongSegmentedLines = hasSegmented,
            isSnapshot = true,
            copyableText = snapshotLines.joinToString("\n")
        )
    }

    val parsed = parseUnifiedDiff(payload.unifiedDiff)
    if (parsed.isEmpty()) {
        return PreparedDiffDocument(
            lines = emptyList(),
            maxLineNumber = 1,
            maxVisualWidthChars = 0,
            boundedScrollWidthDp = READER_MIN_SCROLL_VIEWPORT_DP,
            hasLongSegmentedLines = false,
            isSnapshot = false,
            copyableText = payload.unifiedDiff
        )
    }
    val out = ArrayList<PreparedDiffLine>(parsed.size)
    var maxLineNo = 1
    var maxWidth = 0
    var hasSegmented = false
    for (line in parsed) {
        val hi = maxOf(line.oldLine ?: 0, line.newLine ?: 0)
        if (hi > maxLineNo) maxLineNo = hi
        if (line.kind == DiffLineKind.HUNK_HEADER || line.kind == DiffLineKind.META) {
            out.add(
                PreparedDiffLine(
                    kind = line.kind,
                    oldLine = null,
                    newLine = null,
                    text = line.text,
                    isContinuation = false
                )
            )
            continue
        }
        val segments = segmentLongLine(line.text, maxSegmentChars)
        if (segments.size > 1) hasSegmented = true
        for (segIdx in segments.indices) {
            val seg = segments[segIdx]
            val w = computeDiffLineVisualWidth(seg)
            if (w > maxWidth) maxWidth = w
            out.add(
                PreparedDiffLine(
                    kind = line.kind,
                    oldLine = if (segIdx == 0) line.oldLine else null,
                    newLine = if (segIdx == 0) line.newLine else null,
                    text = seg,
                    isContinuation = segIdx > 0
                )
            )
        }
    }
    return PreparedDiffDocument(
        lines = out,
        maxLineNumber = maxLineNo,
        maxVisualWidthChars = maxWidth,
        boundedScrollWidthDp = computeBoundedScrollWidthDp(maxWidth),
        hasLongSegmentedLines = hasSegmented,
        isSnapshot = false,
        copyableText = payload.unifiedDiff
    )
}

/**
 * Pre-splits and segments raw file content into immutable display lines off the main thread.
 * Preserves the full un-chunked original text in [PreparedSourceDocument.copyableText].
 */
internal fun prepareSourceDocument(
    content: String,
    maxSegmentChars: Int = READER_MAX_SEGMENT_CHARS
): PreparedSourceDocument {
    if (content.isEmpty()) {
        return PreparedSourceDocument(
            lines = emptyList(),
            maxLineNumber = 1,
            maxVisualWidthChars = 0,
            boundedScrollWidthDp = READER_MIN_SCROLL_VIEWPORT_DP,
            hasLongSegmentedLines = false,
            copyableText = content
        )
    }
    val rawLines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val out = ArrayList<PreparedSourceLine>(rawLines.size)
    var maxWidth = 0
    var hasSegmented = false
    for (i in rawLines.indices) {
        val segments = segmentLongLine(rawLines[i], maxSegmentChars)
        if (segments.size > 1) hasSegmented = true
        for (segIdx in segments.indices) {
            val seg = segments[segIdx]
            val w = computeDiffLineVisualWidth(seg)
            if (w > maxWidth) maxWidth = w
            out.add(
                PreparedSourceLine(
                    lineNumber = if (segIdx == 0) i + 1 else null,
                    text = seg,
                    isContinuation = segIdx > 0
                )
            )
        }
    }
    return PreparedSourceDocument(
        lines = out,
        maxLineNumber = maxOf(1, rawLines.size),
        maxVisualWidthChars = maxWidth,
        boundedScrollWidthDp = computeBoundedScrollWidthDp(maxWidth),
        hasLongSegmentedLines = hasSegmented,
        copyableText = content
    )
}

/**
 * Splits large Markdown documents into fence-safe chunks for lazy rendering inside a LazyColumn.
 */
internal fun splitMarkdownIntoRenderChunks(
    content: String,
    chunkThresholdChars: Int = 6_000,
    targetChunkChars: Int = 3_200
): List<String> {
    if (content.length <= chunkThresholdChars) return listOf(content)
    val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val chunks = ArrayList<String>()
    val buf = StringBuilder(targetChunkChars + 256)
    var activeFence: Char? = null
    var activeFenceLen = 0

    for (line in lines) {
        val trimmed = line.trimStart()
        val fenceChar = trimmed.firstOrNull()?.takeIf { it == '`' || it == '~' }
        if (fenceChar != null) {
            var count = 0
            while (count < trimmed.length && trimmed[count] == fenceChar) count++
            if (count >= 3) {
                if (activeFence == null) {
                    val info = trimmed.substring(count)
                    if (fenceChar != '`' || !info.contains('`')) {
                        activeFence = fenceChar
                        activeFenceLen = count
                    }
                } else if (activeFence == fenceChar && count >= activeFenceLen && trimmed.substring(count).isBlank()) {
                    activeFence = null
                    activeFenceLen = 0
                }
            }
        }
        val canSplitBeforeHeading = activeFence == null && buf.length >= targetChunkChars / 2 && trimmed.startsWith("#")
        val canSplitOnBlank = activeFence == null && buf.length >= targetChunkChars && trimmed.isEmpty()
        if (canSplitBeforeHeading) {
            val built = buf.toString().trimEnd()
            if (built.isNotEmpty()) chunks.add(built)
            buf.setLength(0)
        }
        if (buf.isNotEmpty()) buf.append('\n')
        buf.append(line)
        if (canSplitOnBlank) {
            val built = buf.toString().trimEnd()
            if (built.isNotEmpty()) chunks.add(built)
            buf.setLength(0)
        }
    }
    val tail = buf.toString().trimEnd()
    if (tail.isNotEmpty()) chunks.add(tail)
    return if (chunks.isEmpty()) listOf(content) else chunks
}

/**
 * Pure unified-diff parser tracking `@@ -a,b +c,d @@` old/new line numbers across
 * multi-hunk patches, add-only files, delete-only files, and bare diff snippets.
 */
internal fun parseUnifiedDiff(raw: String): List<ParsedDiffLine> {
    if (raw.isBlank()) return emptyList()
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    val rawLines = normalized.split('\n').let { list ->
        if (list.isNotEmpty() && list.last().isEmpty()) list.dropLast(1) else list
    }
    if (rawLines.isEmpty()) return emptyList()

    val out = ArrayList<ParsedDiffLine>(rawLines.size)
    var inHunk = false
    var oldCursor = 1
    var newCursor = 1
    var oldRemaining = 0
    var newRemaining = 0
    var sawAnyHunk = false

    for (line in rawLines) {
        val hunkMatch = HUNK_HEADER_REGEX.matchEntire(line)
        if (hunkMatch != null) {
            sawAnyHunk = true
            inHunk = true
            oldCursor = hunkMatch.groupValues[1].toIntOrNull() ?: 1
            oldRemaining = hunkMatch.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
            newCursor = hunkMatch.groupValues[3].toIntOrNull() ?: 1
            newRemaining = hunkMatch.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
            out.add(ParsedDiffLine(DiffLineKind.HUNK_HEADER, oldLine = null, newLine = null, text = line))
            continue
        }

        if (line.startsWith("\\")) {
            out.add(ParsedDiffLine(DiffLineKind.META, oldLine = null, newLine = null, text = line))
            continue
        }

        if (inHunk) {
            when {
                line.startsWith("+") && (newRemaining > 0 || !isHeaderMetaLine(line)) -> {
                    out.add(ParsedDiffLine(DiffLineKind.ADDED, oldLine = null, newLine = newCursor, text = line.substring(1)))
                    newCursor++
                    if (newRemaining > 0) newRemaining--
                    if (oldRemaining <= 0 && newRemaining <= 0) inHunk = false
                }
                line.startsWith("-") && (oldRemaining > 0 || !isHeaderMetaLine(line)) -> {
                    out.add(ParsedDiffLine(DiffLineKind.REMOVED, oldLine = oldCursor, newLine = null, text = line.substring(1)))
                    oldCursor++
                    if (oldRemaining > 0) oldRemaining--
                    if (oldRemaining <= 0 && newRemaining <= 0) inHunk = false
                }
                line.startsWith(" ") -> {
                    out.add(ParsedDiffLine(DiffLineKind.CONTEXT, oldLine = oldCursor, newLine = newCursor, text = line.substring(1)))
                    oldCursor++
                    newCursor++
                    if (oldRemaining > 0) oldRemaining--
                    if (newRemaining > 0) newRemaining--
                    if (oldRemaining <= 0 && newRemaining <= 0) inHunk = false
                }
                line.isEmpty() && oldRemaining > 0 && newRemaining > 0 -> {
                    out.add(ParsedDiffLine(DiffLineKind.CONTEXT, oldLine = oldCursor, newLine = newCursor, text = ""))
                    oldCursor++
                    newCursor++
                    oldRemaining--
                    newRemaining--
                    if (oldRemaining <= 0 && newRemaining <= 0) inHunk = false
                }
                isHeaderMetaLine(line) -> {
                    inHunk = false
                    out.add(ParsedDiffLine(DiffLineKind.META, oldLine = null, newLine = null, text = line))
                }
                else -> {
                    out.add(ParsedDiffLine(DiffLineKind.CONTEXT, oldLine = oldCursor, newLine = newCursor, text = line))
                    oldCursor++
                    newCursor++
                    if (oldRemaining > 0) oldRemaining--
                    if (newRemaining > 0) newRemaining--
                }
            }
        } else {
            when {
                isHeaderMetaLine(line) -> {
                    out.add(ParsedDiffLine(DiffLineKind.META, oldLine = null, newLine = null, text = line))
                }
                !sawAnyHunk && line.startsWith("+") -> {
                    out.add(ParsedDiffLine(DiffLineKind.ADDED, oldLine = null, newLine = newCursor++, text = line.substring(1)))
                }
                !sawAnyHunk && line.startsWith("-") -> {
                    out.add(ParsedDiffLine(DiffLineKind.REMOVED, oldLine = oldCursor++, newLine = null, text = line.substring(1)))
                }
                !sawAnyHunk && line.startsWith(" ") -> {
                    out.add(ParsedDiffLine(DiffLineKind.CONTEXT, oldLine = oldCursor++, newLine = newCursor++, text = line.substring(1)))
                }
                line.isNotEmpty() -> {
                    out.add(ParsedDiffLine(DiffLineKind.META, oldLine = null, newLine = null, text = line))
                }
            }
        }
    }
    return out
}

private fun isHeaderMetaLine(line: String): Boolean =
    META_PREFIXES.any { prefix -> line.startsWith(prefix) }

internal fun isMarkdownFileName(name: String): Boolean {
    val clean = stripUriQueryAndFragment(name).trim().lowercase(Locale.ROOT)
    return clean.endsWith(".md") || clean.endsWith(".markdown")
}

internal fun isHtmlFileName(name: String): Boolean {
    val clean = stripUriQueryAndFragment(name).trim().lowercase(Locale.ROOT)
    return clean.endsWith(".html") || clean.endsWith(".htm")
}

internal fun isSupportedDocumentFileName(name: String): Boolean =
    isMarkdownFileName(name) || isHtmlFileName(name)

internal fun resolveDocumentKind(
    docKind: String? = null,
    ext: String? = null,
    fileName: String? = null
): ReaderDocumentKind {
    when (docKind?.trim()?.lowercase(Locale.ROOT)) {
        "html", "htm" -> return ReaderDocumentKind.HTML
        "markdown", "md" -> return ReaderDocumentKind.MARKDOWN
    }
    val normalizedExt = ext?.trim()?.trimStart('.')?.lowercase(Locale.ROOT).orEmpty()
    if (normalizedExt == "html" || normalizedExt == "htm") return ReaderDocumentKind.HTML
    if (normalizedExt == "md" || normalizedExt == "markdown") return ReaderDocumentKind.MARKDOWN
    if (!fileName.isNullOrBlank() && isHtmlFileName(fileName)) return ReaderDocumentKind.HTML
    return ReaderDocumentKind.MARKDOWN
}

internal fun stripUriQueryAndFragment(raw: String): String {
    val trimmed = raw.trim()
    val hashIdx = trimmed.indexOf('#')
    val withoutFragment = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
    val queryIdx = withoutFragment.indexOf('?')
    return if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
}

internal fun normalizeLocalMarkdownPath(rawHref: String): String {
    var path = stripUriQueryAndFragment(rawHref).trim()
    if (path.startsWith("<") && path.endsWith(">") && path.length >= 2) {
        path = path.substring(1, path.length - 1).trim()
    }
    if (path.startsWith("file:///", ignoreCase = true)) {
        path = path.substring(8)
        if (path.length >= 2 && path[1] != ':') {
            path = "/$path"
        }
    } else if (path.startsWith("file://", ignoreCase = true)) {
        path = path.substring(7)
    }
    path = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
    return path.replace('\\', '/')
}

internal fun extractFileBasename(pathOrHref: String): String {
    val normalized = normalizeLocalMarkdownPath(pathOrHref).trimEnd('/')
    if (normalized.isEmpty()) return pathOrHref.trim()
    val slash = normalized.lastIndexOf('/')
    return if (slash >= 0 && slash < normalized.lastIndex) {
        normalized.substring(slash + 1)
    } else {
        normalized
    }
}

/**
 * Extracts a concise parent directory subtitle (e.g. `src/feature/reader`) when a path contains
 * a directory prefix, or returns empty string for bare basenames.
 */
internal fun extractParentDirPath(pathOrHref: String): String {
    val normalized = normalizeLocalMarkdownPath(pathOrHref).trimEnd('/')
    val slash = normalized.lastIndexOf('/')
    if (slash <= 0) return ""
    val dir = normalized.substring(0, slash).trim('/')
    if (dir.isEmpty()) return ""
    // Keep at most the last 3 path segments so absolute host prefixes never clutter the header
    val segments = dir.split('/').filter { it.isNotEmpty() && !it.endsWith(':') }
    if (segments.isEmpty()) return ""
    return if (segments.size <= 3) {
        segments.joinToString("/")
    } else {
        "…/" + segments.takeLast(3).joinToString("/")
    }
}

private val EXTERNAL_OR_NON_FILE_SCHEME_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")
private val OTHER_SCHEME_REGEX = Regex("""^(?:mailto|javascript|data|tel|intent|content):""", RegexOption.IGNORE_CASE)
private val POCKET_DOC_REF_REGEX = Regex("""^pocket-doc://ref/(\d+)$""", RegexOption.IGNORE_CASE)

/**
 * Parses a gateway-rewritten virtual Markdown reference link (`pocket-doc://ref/<refIndex>`)
 * into its non-negative integer `refIndex`, or returns `null` for any other URI.
 */
internal fun parsePocketDocRefIndex(rawHref: String?): Int? {
    val trimmed = rawHref?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val unwrapped = if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length >= 2) {
        trimmed.substring(1, trimmed.length - 1).trim()
    } else {
        trimmed
    }
    val match = POCKET_DOC_REF_REGEX.matchEntire(unwrapped) ?: return null
    return match.groupValues[1].toIntOrNull()?.takeIf { it >= 0 }
}

internal fun isPocketDocScheme(rawHref: String?): Boolean {
    val trimmed = rawHref?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val unwrapped = if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length >= 2) {
        trimmed.substring(1, trimmed.length - 1).trim()
    } else {
        trimmed
    }
    return unwrapped.startsWith("pocket-doc://", ignoreCase = true)
}

/**
 * Returns true if the link targets either a local Markdown document or the virtual `pocket-doc://`
 * scheme so callers never forward unmatched local/virtual doc URIs to the external HTTPS browser.
 */
internal fun isInAppMarkdownHref(rawHref: String?): Boolean =
    isPocketDocScheme(rawHref) || isLocalMarkdownHref(rawHref)

internal fun buildMarkdownDocRequestFromRef(
    sessionId: String,
    messageId: String,
    ref: PocketModels.DocumentRef
): ReaderSheetRequest.MessageMarkdownDoc {
    val rawLabel = ref.label.trim()
    val fallbackExt = if (resolveDocumentKind(ref.docKind, ref.ext, rawLabel) == ReaderDocumentKind.HTML) "html" else "md"
    val fileName = extractFileBasename(rawLabel).ifBlank {
        rawLabel.ifBlank { "document-${ref.refIndex}.$fallbackExt" }
    }
    return ReaderSheetRequest.MessageMarkdownDoc(
        sessionId = sessionId,
        messageId = messageId,
        refIndex = ref.refIndex,
        fileName = fileName,
        fallbackPath = rawLabel,
        rev = ref.rev
    )
}

/**
 * Returns true strictly for local supported document links (`file:///.../doc.md`, `docs/plan.md`,
 * `report.html`, `summary.htm`, etc.) and false for external web URLs (`https://`, `http://`),
 * non-file schemes, and unsupported file types.
 */
internal fun isLocalMarkdownHref(rawHref: String?): Boolean {
    val trimmed = rawHref?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val unwrapped = if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length >= 2) {
        trimmed.substring(1, trimmed.length - 1).trim()
    } else {
        trimmed
    }
    if (OTHER_SCHEME_REGEX.containsMatchIn(unwrapped)) return false
    val schemeMatch = EXTERNAL_OR_NON_FILE_SCHEME_REGEX.find(unwrapped)
    if (schemeMatch != null) {
        if (!unwrapped.startsWith("file://", ignoreCase = true)) return false
    }
    return isSupportedDocumentFileName(unwrapped)
}

private val MARKDOWN_LINK_REGEX = Regex("""(?<!!)\[([^\]]+)]\(([^)\r\n]+)\)""")

/**
 * Extracts deduplicated local `.md` / `.markdown` references from a chat message in document order,
 * ignoring images (`![...](...)`), external `http(s)://` URLs, and non-markdown links.
 */
internal fun extractMarkdownFileRefs(text: String): List<MarkdownFileRef> {
    if (text.isEmpty() || !text.contains("](")) return emptyList()
    val results = mutableListOf<MarkdownFileRef>()
    val seen = HashSet<String>()
    var idx = 0
    for (match in MARKDOWN_LINK_REGEX.findAll(text)) {
        val label = match.groupValues[1].trim()
        val rawTarget = match.groupValues[2].trim()
        // Strip optional Markdown link title: [label](path "title")
        val href = extractLinkDestination(rawTarget)
        if (!isLocalMarkdownHref(href)) continue
        val normalizedPath = normalizeLocalMarkdownPath(href)
        val dedupKey = normalizedPath.lowercase(Locale.ROOT)
        if (!seen.add(dedupKey)) continue
        val fileName = extractFileBasename(normalizedPath).ifBlank { label }
        results.add(
            MarkdownFileRef(
                index = idx++,
                label = label,
                rawHref = href,
                fileName = fileName,
                normalizedPath = normalizedPath
            )
        )
    }
    return results
}

private fun extractLinkDestination(rawTarget: String): String {
    val trimmed = rawTarget.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("<")) {
        val close = trimmed.indexOf('>')
        if (close > 1) return trimmed.substring(1, close).trim()
    }
    val quoteIdx = trimmed.indexOf(" \"")
    val singleQuoteIdx = trimmed.indexOf(" '")
    val cut = listOf(quoteIdx, singleQuoteIdx).filter { it > 0 }.minOrNull()
    return if (cut != null) trimmed.substring(0, cut).trim() else trimmed
}

/**
 * Resolves a tapped link URI inside a chat message to an in-app [ReaderSheetRequest.MessageMarkdownDoc]
 * when it targets a local `.md` / `.markdown` file, or returns `null` so external `https://` links
 * continue to open in the external browser untouched.
 *
 * In live (non-demo) sessions:
 * - Binds directly to server-projected [documentRefs] (`refIndex` + `rev`) when present.
 * - NEVER silently falls back to `refIndex = 0` on mismatch — returns `null` when unbindable so
 *   the wrong file is never opened.
 */
internal fun resolveMarkdownDocRequest(
    sessionId: String,
    messageId: String,
    messageText: String,
    tappedHref: String,
    documentRefs: List<PocketModels.DocumentRef> = emptyList(),
    hasServerDocumentRefs: Boolean = false
): ReaderSheetRequest.MessageMarkdownDoc? {
    // 1. Gateway-rewritten virtual document reference link: pocket-doc://ref/<refIndex>
    if (isPocketDocScheme(tappedHref)) {
        val refIndex = parsePocketDocRefIndex(tappedHref) ?: return null
        val matchedServer = documentRefs.firstOrNull { it.refIndex == refIndex }
        if (matchedServer != null) {
            return buildMarkdownDocRequestFromRef(sessionId, messageId, matchedServer)
        }
        if (isReaderDemoSession(sessionId)) {
            val demoLocal = extractMarkdownFileRefs(messageText).firstOrNull { it.index == refIndex }
            return ReaderSheetRequest.MessageMarkdownDoc(
                sessionId = sessionId,
                messageId = messageId,
                refIndex = refIndex,
                fileName = demoLocal?.fileName ?: "document-$refIndex.md",
                fallbackPath = demoLocal?.normalizedPath.orEmpty(),
                rev = ""
            )
        }
        return null
    }

    if (!isLocalMarkdownHref(tappedHref)) return null
    val tappedNorm = normalizeLocalMarkdownPath(tappedHref)
    val tappedBasename = extractFileBasename(tappedNorm)
    val localRefs = extractMarkdownFileRefs(messageText)
    val matchedLocal = localRefs.firstOrNull { ref ->
        ref.rawHref == tappedHref ||
            ref.normalizedPath.equals(tappedNorm, ignoreCase = true)
    }

    // Offline demo fixtures continue to open seamlessly without server-projected documentRefs
    if (isReaderDemoSession(sessionId)) {
        return ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = sessionId,
            messageId = messageId,
            refIndex = matchedLocal?.index ?: 0,
            fileName = matchedLocal?.fileName ?: tappedBasename,
            fallbackPath = matchedLocal?.normalizedPath ?: tappedNorm,
            rev = ""
        )
    }

    // Live sessions with server-projected documentRefs bind strictly to the matching server entry
    if (documentRefs.isNotEmpty()) {
        val matchedServer = matchServerDocumentRef(
            documentRefs = documentRefs,
            tappedHref = tappedHref,
            tappedNorm = tappedNorm,
            tappedBasename = tappedBasename,
            matchedLocal = matchedLocal
        ) ?: return null
        val displayName = matchedServer.label.ifBlank { tappedBasename }
        return ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = sessionId,
            messageId = messageId,
            refIndex = matchedServer.refIndex,
            fileName = extractFileBasename(displayName).ifBlank { tappedBasename },
            fallbackPath = if (matchedServer.label.contains('/')) matchedServer.label else tappedNorm,
            rev = matchedServer.rev
        )
    }

    // Server explicitly projected an empty documentRefs list -> unbindable
    if (hasServerDocumentRefs) return null

    // Legacy fallback when server did not send documentRefs field: require exact match in messageText
    if (matchedLocal == null) return null
    return ReaderSheetRequest.MessageMarkdownDoc(
        sessionId = sessionId,
        messageId = messageId,
        refIndex = matchedLocal.index,
        fileName = matchedLocal.fileName,
        fallbackPath = matchedLocal.normalizedPath,
        rev = ""
    )
}

private fun matchServerDocumentRef(
    documentRefs: List<PocketModels.DocumentRef>,
    tappedHref: String,
    tappedNorm: String,
    tappedBasename: String,
    matchedLocal: MarkdownFileRef?
): PocketModels.DocumentRef? {
    // 1. Exact normalized path or raw href match against server label
    documentRefs.firstOrNull { ref ->
        val normLabel = normalizeLocalMarkdownPath(ref.label)
        normLabel.equals(tappedNorm, ignoreCase = true) ||
            ref.label.equals(tappedHref, ignoreCase = true)
    }?.let { return it }

    // 2. Suffix path match (e.g. tapped `D:/repo/docs/plan.md`, server label `docs/plan.md`)
    val suffixMatches = documentRefs.filter { ref ->
        val normLabel = normalizeLocalMarkdownPath(ref.label).trimStart('/')
        normLabel.contains('/') &&
            (tappedNorm.endsWith("/$normLabel", ignoreCase = true) ||
                tappedNorm.equals(normLabel, ignoreCase = true))
    }
    if (suffixMatches.size == 1) return suffixMatches[0]

    // 3. Exact link caption match when link is found in messageText
    if (matchedLocal != null) {
        val captionMatches = documentRefs.filter { ref ->
            ref.label.equals(matchedLocal.label, ignoreCase = true)
        }
        if (captionMatches.size == 1) return captionMatches[0]
    }

    // 4. Deduplicated index + matching basename (disambiguates multiple files with same basename)
    if (matchedLocal != null) {
        documentRefs.firstOrNull { ref ->
            ref.refIndex == matchedLocal.index &&
                (extractFileBasename(ref.label).equals(tappedBasename, ignoreCase = true) ||
                    ref.label.equals(matchedLocal.label, ignoreCase = true))
        }?.let { return it }
    }

    // 5. Unique basename match across server documentRefs
    val basenameMatches = documentRefs.filter { ref ->
        extractFileBasename(ref.label).equals(tappedBasename, ignoreCase = true)
    }
    if (basenameMatches.size == 1) return basenameMatches[0]

    return null
}

internal fun computeDiffLineVisualWidth(text: String): Int {
    var width = 0
    for (ch in text) {
        width += when {
            ch == '\t' -> 4
            ch.code > 127 -> 2
            else -> 1
        }
    }
    return width
}
