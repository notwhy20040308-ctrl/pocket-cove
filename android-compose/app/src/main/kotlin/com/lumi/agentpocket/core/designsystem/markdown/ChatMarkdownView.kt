package com.lumi.agentpocket

import android.os.SystemClock
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.markdownPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val POCKET_LINK_BLUE_DAY = Color(0xFF0B63CE)
internal val POCKET_LINK_BLUE_NIGHT = Color(0xFF6EB5FF)

internal fun resolveMarkdownLinkColor(
    nightMode: Boolean,
    onAccentSurface: Boolean,
    ink: Color,
): Color = if (onAccentSurface) {
    ink
} else if (nightMode) {
    POCKET_LINK_BLUE_NIGHT
} else {
    POCKET_LINK_BLUE_DAY
}

/**
 * Paragraphs or table cells containing links embed the message-scoped [UriHandler] inside
 * `LinkAnnotation.Url.linkInteractionListener`, so they must never be shared across messages
 * via [MarkdownAnnotatedStringCache].
 */
internal fun isMarkdownAnnotatedCacheable(slice: String): Boolean =
    !slice.contains("](") && !slice.contains("://") && !slice.contains("www.", ignoreCase = true)

private val TRUNCATED_LINE_REGEX = Regex("""^\s*<truncated\s+(\d+)\s+bytes>\s*$""", RegexOption.IGNORE_CASE)
private val FENCE_OPEN_REGEX = Regex("""^\s{0,3}(`{3,}|~{3,})(.*)$""")

/**
 * Heals broken Markdown fences caused by upstream compact-log truncation (e.g. `<truncated 1428 bytes>`
 * swallowing a closing code fence so all trailing Markdown headings/lists get trapped inside a raw code box).
 */
internal fun sanitizeMarkdownForDisplay(
    raw: String,
    formatTruncatedNote: (String) -> String = { bytes -> "> *（原文此处被精简日志截断 $bytes 字节）*" }
): String {
    if (!raw.contains("```") && !raw.contains("~~~")) return raw
    if (!raw.contains("<truncated", ignoreCase = true)) return raw

    val lines = raw.split('\n')
    val out = ArrayList<String>(lines.size + 4)
    var openFenceChar: Char? = null
    var openFenceLen = 0

    for (idx in lines.indices) {
        val line = lines[idx]
        val trimmed = line.trimStart()
        val curChar = openFenceChar
        if (curChar == null) {
            val m = FENCE_OPEN_REGEX.matchEntire(line)
            if (m != null) {
                val fence = m.groupValues[1]
                val info = m.groupValues[2]
                // Backtick info strings cannot contain backticks per CommonMark
                if (fence[0] != '`' || !info.contains('`')) {
                    openFenceChar = fence[0]
                    openFenceLen = fence.length
                }
            }
            out.add(line)
        } else {
            // Check if this line is a normal closing fence
            val isClosing = trimmed.length >= openFenceLen &&
                trimmed.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                trimmed.takeWhile { it == curChar }.length >= openFenceLen
            if (isClosing) {
                openFenceChar = null
                openFenceLen = 0
                out.add(line)
                continue
            }

            // Check if upstream truncation cut inside this open fence
            val truncMatch = TRUNCATED_LINE_REGEX.matchEntire(line)
            if (truncMatch != null) {
                // Only auto-close if there is no matching closing fence before the next markdown section or EOF
                val hasClosingAhead = (idx + 1 until lines.size).any { j ->
                    val t = lines[j].trimStart()
                    t.length >= openFenceLen &&
                        t.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                        t.takeWhile { it == curChar }.length >= openFenceLen
                }
                if (!hasClosingAhead) {
                    val bytes = truncMatch.groupValues[1]
                    out.add(curChar.toString().repeat(openFenceLen))
                    out.add("")
                    out.add(formatTruncatedNote(bytes))
                    out.add("")
                    openFenceChar = null
                    openFenceLen = 0
                    continue
                }
            }
            out.add(line)
        }
    }
    return out.joinToString("\n")
}

internal const val MARKDOWN_AST_CACHE_MAX_ENTRIES = 640
internal const val MARKDOWN_AST_CACHE_MAX_BYTES = 8L * 1024L * 1024L
internal const val MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES = 1024
internal const val MARKDOWN_ANNOTATED_CACHE_MAX_BYTES = 6L * 1024L * 1024L

@OptIn(ExperimentalCoroutinesApi::class)
internal val MarkdownParseDispatcher = Dispatchers.Default.limitedParallelism(2)

/**
 * Process-wide byte- and entry-bounded LRU cache of pre-parsed GFM Markdown ASTs so fast-scrolling
 * 120Hz LazyColumn never re-parses Markdown on the main thread while preventing giant code blocks
 * from silently bloating heap memory.
 */
internal object MarkdownAstCache {
    private val cache = WeightedLruCache<String, State.Success>(
        maxEntries = MARKDOWN_AST_CACHE_MAX_ENTRIES,
        maxWeightBytes = MARKDOWN_AST_CACHE_MAX_BYTES,
        weightOf = { state -> estimateEntryBytes(state.content) },
    )

    internal fun estimateEntryBytes(content: String): Long =
        (content.length.toLong() * 8L + 256L).coerceAtLeast(256L)

    private fun keyOf(content: String): String =
        "${content.length}:${content.hashCode()}:${content.take(24)}:${content.takeLast(12)}"

    fun get(content: String): State.Success? {
        val hit = cache.get(keyOf(content))
        return if (hit != null && hit.content == content) hit else null
    }

    fun size(): Int = cache.size()

    fun weightBytes(): Long = cache.weightBytes()

    fun trimToHalf() {
        cache.trimToHalf()
    }

    fun clear() {
        cache.clear()
    }

    internal fun getOrParseSingle(content: String): State.Success {
        get(content)?.let { return it }
        val success = parseChatMarkdown(content)
        cache.put(keyOf(content), success)
        return success
    }
}

internal inline fun prewarmCompletedMarkdown(content: String, warm: (String) -> Unit) {
    if (content.length > MARKDOWN_BLOCK_SPLIT_THRESHOLD) {
        val blocks = splitMarkdownIntoRenderBlocks(content)
        if (blocks.size >= 2) {
            for (block in blocks) {
                if (blockNeedsMarkdownAst(block)) {
                    warm(block.markdown)
                }
            }
            // The completed-message renderer consumes only these blocks.
            return
        }
    }
    warm(content)
}

private data class CachedAnnotatedParagraph(
    val sourceSlice: String,
    val styleSignature: String,
    val annotated: AnnotatedString,
)

/**
 * Pure-JVM & Android thread-safe byte- and entry-bounded LRU cache for built Markdown [AnnotatedString]
 * slices (paragraphs and table cells), eliminating repeated main-thread `buildMarkdownAnnotatedString`
 * traversals when long replies recycle and re-enter a 120Hz LazyColumn viewport.
 */
internal object MarkdownAnnotatedStringCache {
    private val cache = WeightedLruCache<String, CachedAnnotatedParagraph>(
        maxEntries = MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES,
        maxWeightBytes = MARKDOWN_ANNOTATED_CACHE_MAX_BYTES,
        weightOf = { entry -> estimateEntryBytes(entry.sourceSlice, entry.styleSignature, entry.annotated) },
    )

    internal fun estimateEntryBytes(
        slice: String,
        styleSignature: String,
        annotated: AnnotatedString,
    ): Long {
        val charsBytes = (slice.length.toLong() + annotated.length.toLong() + styleSignature.length.toLong()) * 2L
        val spansBytes = (annotated.spanStyles.size.toLong() + annotated.paragraphStyles.size.toLong()) * 64L
        return (256L + charsBytes + spansBytes).coerceAtLeast(256L)
    }

    private fun keyOf(slice: String, styleSignature: String): String =
        "${slice.length}:${slice.hashCode()}:${slice.take(16)}:${slice.takeLast(12)}:$styleSignature"

    fun size(): Int = cache.size()

    fun weightBytes(): Long = cache.weightBytes()

    fun trimToHalf() {
        cache.trimToHalf()
    }

    fun clear() {
        cache.clear()
    }

    fun getOrBuild(
        slice: String,
        styleSignature: String,
        cacheEnabled: Boolean = true,
        build: () -> AnnotatedString,
    ): AnnotatedString {
        if (!cacheEnabled) return build()
        val key = keyOf(slice, styleSignature)
        val hit = cache.get(key)
        if (hit != null && hit.sourceSlice == slice && hit.styleSignature == styleSignature) {
            return hit.annotated
        }
        val built = build()
        cache.put(key, CachedAnnotatedParagraph(slice, styleSignature, built))
        return built
    }
}

private val LocalMarkdownBlockStartOffset = staticCompositionLocalOf { 0 }

private data class ParsedMarkdownBlockStates(
    val source: String,
    val states: Map<Int, State.Success>,
)

internal fun blockNeedsMarkdownAst(block: MarkdownRenderBlock): Boolean = when (block.kind) {
    MarkdownBlockKind.CODE_FENCE -> false
    MarkdownBlockKind.THEMATIC_BREAK -> false
    MarkdownBlockKind.HEADING -> {
        val parsed = extractAtxHeadingBlock(block.markdown)
        parsed == null || hasInlineMarkdownSyntax(parsed.second)
    }
    MarkdownBlockKind.PARAGRAPH_GROUP -> hasMarkdownSyntax(block.markdown, isStreaming = false) ||
        block.markdown.contains("https://", ignoreCase = true) ||
        block.markdown.contains("http://", ignoreCase = true) ||
        block.markdown.contains("pocket-doc://", ignoreCase = true)
    else -> true
}

private fun resolveCachedBlockStatesOrNull(
    source: String,
    blocks: List<MarkdownRenderBlock>,
): ParsedMarkdownBlockStates? {
    val map = HashMap<Int, State.Success>(blocks.size)
    for (block in blocks) {
        if (blockNeedsMarkdownAst(block)) {
            val hit = MarkdownAstCache.get(block.markdown) ?: return null
            map[block.index] = hit
        }
    }
    return ParsedMarkdownBlockStates(source = source, states = map)
}

private fun hasComplexInlineMarkdownNode(node: ASTNode): Boolean {
    if (node.type == MarkdownElementTypes.IMAGE || node.type.name.endsWith("REFERENCE_LINK")) {
        return true
    }
    val children = node.children
    for (idx in children.indices) {
        if (hasComplexInlineMarkdownNode(children[idx])) return true
    }
    return false
}

private fun splitPlainParagraphRanges(source: String): List<IntRange> {
    val len = source.length
    if (len == 0) return emptyList()
    val ranges = ArrayList<IntRange>(4)
    var paraStart = -1
    var paraEnd = -1
    var pos = 0
    while (pos < len) {
        val lineStart = pos
        val nl = source.indexOf('\n', pos)
        val rawEnd = if (nl >= 0) nl else len
        pos = if (nl >= 0) nl + 1 else len
        val lineEnd = if (rawEnd > lineStart && source[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd
        var nonWs = lineStart
        while (nonWs < lineEnd && (source[nonWs] == ' ' || source[nonWs] == '\t')) nonWs++
        if (nonWs >= lineEnd) {
            if (paraStart >= 0 && paraEnd > paraStart) {
                ranges.add(paraStart until paraEnd)
                paraStart = -1
                paraEnd = -1
            }
        } else {
            if (paraStart < 0) paraStart = lineStart
            paraEnd = lineEnd
        }
    }
    if (paraStart >= 0 && paraEnd > paraStart) {
        ranges.add(paraStart until paraEnd)
    }
    return ranges
}

private data class StreamingSplitAst(
    val closedSource: String,
    val closedState: State.Success,
    val tailSource: String,
    val tailState: State.Success,
)

/**
 * Splits an actively streaming Markdown document at the last safe completed paragraph boundary
 * (blank line outside any unclosed fenced code block, loose list, multi-paragraph blockquote,
 * or reference/footnote definition) so the closed prefix AST is parsed once and reused across
 * streaming ticks while only the small trailing open block is re-parsed.
 */
internal fun splitStreamingMarkdownBoundary(source: String): Pair<String, String> {
    val len = source.length
    if (len < 48 || !source.contains('\n')) return "" to source

    var pos = 0
    var openFenceChar: Char? = null
    var openFenceLen = 0
    var sawNonBlank = false
    var sawBlankSinceContent = false
    var prevNonBlankWasList = false
    var prevNonBlankWasQuote = false
    var lastSafeSplitOffset = -1

    while (pos < len) {
        val lineStart = pos
        val nl = source.indexOf('\n', pos)
        val rawEnd = if (nl >= 0) nl else len
        pos = if (nl >= 0) nl + 1 else len
        val lineEnd = if (rawEnd > lineStart && source[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd

        var leadSpaces = 0
        var idx = lineStart
        while (idx < lineEnd && source[idx] == ' ') {
            leadSpaces++
            idx++
        }
        val startsWithTab = idx < lineEnd && source[idx] == '\t'
        var firstNonWs = idx
        while (firstNonWs < lineEnd && (source[firstNonWs] == ' ' || source[firstNonWs] == '\t')) {
            firstNonWs++
        }
        val isBlank = firstNonWs >= lineEnd

        val curFence = openFenceChar
        if (curFence != null) {
            if (!isBlank && leadSpaces <= 3 && !startsWithTab && isClosingFenceRange(source, firstNonWs, lineEnd, curFence, openFenceLen)) {
                openFenceChar = null
                openFenceLen = 0
                prevNonBlankWasList = false
                prevNonBlankWasQuote = false
            }
            continue
        }

        if (isBlank) {
            if (sawNonBlank) sawBlankSinceContent = true
            continue
        }

        // Reference link definitions or footnotes anywhere in the document can affect earlier blocks.
        if (leadSpaces <= 3 && !startsWithTab && isReferenceDefLineRange(source, firstNonWs, lineEnd)) {
            return "" to source
        }

        val isQuoteLine = source[firstNonWs] == '>'
        val isListLine = isListItemRange(source, firstNonWs, lineEnd)
        val isTableLine = source[firstNonWs] == '|'
        val isSetextLine = leadSpaces <= 3 && !startsWithTab && isSetextUnderlineRange(source, firstNonWs, lineEnd)

        if (sawBlankSinceContent) {
            val unsafeContinuation = leadSpaces >= 2 ||
                startsWithTab ||
                (isQuoteLine && prevNonBlankWasQuote) ||
                (isListLine && prevNonBlankWasList) ||
                isTableLine ||
                isSetextLine
            if (!unsafeContinuation) {
                lastSafeSplitOffset = lineStart
            }
            sawBlankSinceContent = false
        }

        sawNonBlank = true

        if (leadSpaces <= 3 && !startsWithTab) {
            val openedFenceLen = openingFenceLengthRange(source, firstNonWs, lineEnd)
            if (openedFenceLen > 0) {
                openFenceChar = source[firstNonWs]
                openFenceLen = openedFenceLen
                prevNonBlankWasList = false
                prevNonBlankWasQuote = false
                continue
            }
        }

        prevNonBlankWasList = isListLine
        prevNonBlankWasQuote = isQuoteLine
    }

    if (lastSafeSplitOffset <= 0 || lastSafeSplitOffset >= len) return "" to source
    var closedEnd = lastSafeSplitOffset
    while (closedEnd > 0 && (source[closedEnd - 1] == '\n' || source[closedEnd - 1] == '\r')) {
        closedEnd--
    }
    if (closedEnd <= 0) return "" to source
    val closed = source.substring(0, closedEnd)
    val tail = source.substring(lastSafeSplitOffset)
    if (closed.isBlank() || tail.isBlank()) return "" to source
    return closed to tail
}

private fun openingFenceLengthRange(source: String, start: Int, end: Int): Int {
    if (start + 2 >= end) return 0
    val fenceChar = source[start]
    if (fenceChar != '`' && fenceChar != '~') return 0
    var i = start
    while (i < end && source[i] == fenceChar) i++
    val count = i - start
    if (count < 3) return 0
    if (fenceChar == '`') {
        for (j in i until end) {
            if (source[j] == '`') return 0
        }
    }
    return count
}

private fun isClosingFenceRange(source: String, start: Int, end: Int, fenceChar: Char, minLen: Int): Boolean {
    var i = start
    while (i < end && source[i] == fenceChar) i++
    if (i - start < minLen) return false
    while (i < end) {
        val c = source[i]
        if (c != ' ' && c != '\t') return false
        i++
    }
    return true
}

private fun isReferenceDefLineRange(source: String, start: Int, end: Int): Boolean {
    if (start >= end || source[start] != '[') return false
    var i = start + 1
    while (i < end && source[i] != ']' && source[i] != '[') i++
    return i > start + 1 && i + 1 < end && source[i] == ']' && source[i + 1] == ':'
}

private fun isListItemRange(source: String, start: Int, end: Int): Boolean {
    if (start >= end) return false
    val c = source[start]
    if ((c == '-' || c == '*' || c == '+') && start + 1 < end && (source[start + 1] == ' ' || source[start + 1] == '\t')) {
        return true
    }
    if (c in '0'..'9') {
        var i = start + 1
        while (i < end && i - start < 9 && source[i] in '0'..'9') i++
        if (i + 1 < end && (source[i] == '.' || source[i] == ')') && (source[i + 1] == ' ' || source[i + 1] == '\t')) {
            return true
        }
    }
    return false
}

private fun isSetextUnderlineRange(source: String, start: Int, end: Int): Boolean {
    if (start >= end) return false
    val c = source[start]
    if (c != '=' && c != '-') return false
    var i = start
    while (i < end && source[i] == c) i++
    while (i < end) {
        if (source[i] != ' ' && source[i] != '\t') return false
        i++
    }
    return true
}

/**
 * Fast single-pass heuristic to detect whether text uses Markdown formatting.
 * Plain text (most short user messages & casual replies) skips AST parsing & Markdown tree overhead completely.
 */
internal fun hasMarkdownSyntax(text: String, isStreaming: Boolean = false): Boolean {
    val len = text.length
    if (len == 0) return false
    var lineStart = true
    var sawPossibleItalicOpener = false
    var i = 0
    while (i < len) {
        val c = text[i]
        if (c == '\n') {
            lineStart = true
            i++
            continue
        }
        if (c == '`' || c == '|') return true
        if ((c == '*' || c == '_' || c == '~') && i + 1 < len && text[i + 1] == c) return true
        if (isStreaming && c == '~' && i == len - 1 && (i == 0 || text[i - 1] != '\\')) return true
        if (c == '*' && (i == 0 || text[i - 1] != '\\')) {
            if (isStreaming) return true
            if (sawPossibleItalicOpener && i > 0 && !text[i - 1].isWhitespace()) return true
            if (i + 1 < len && !text[i + 1].isWhitespace()) sawPossibleItalicOpener = true
        }
        if (c == ']' && i + 1 < len && text[i + 1] == '(') return true
        if (lineStart) {
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            if (c == '#' || c == '>') return true
            if ((c == '-' || c == '*' || c == '+') && i + 1 < len && text[i + 1] == ' ') return true
            if (c == '-' && i + 2 < len && text[i + 1] == '-' && text[i + 2] == '-') return true
            if (c in '0'..'9') {
                var j = i + 1
                while (j < len && j - i < 4 && text[j] in '0'..'9') j++
                if (j + 1 < len && text[j] == '.' && text[j + 1] == ' ') return true
            }
            lineStart = false
        }
        i++
    }
    return false
}

internal data class ExtractedCodeBlock(
    val language: String,
    val code: String
)

internal fun extractCodeBlockContent(content: String, node: ASTNode, isFence: Boolean): ExtractedCodeBlock {
    if (!isFence) {
        val raw = node.getTextInNode(content).toString()
        val dedented = raw.lines().joinToString("\n") { line ->
            when {
                line.startsWith("    ") -> line.drop(4)
                line.startsWith("\t") -> line.drop(1)
                else -> line
            }
        }.trimEnd('\n', '\r')
        return ExtractedCodeBlock(language = "", code = dedented)
    }

    var lang = ""
    val sb = StringBuilder()
    var sawStartFence = false
    for (child in node.children) {
        when (child.type) {
            MarkdownTokenTypes.CODE_FENCE_START -> sawStartFence = true
            MarkdownTokenTypes.FENCE_LANG -> lang = child.getTextInNode(content).toString().trim()
            MarkdownTokenTypes.CODE_FENCE_CONTENT -> sb.append(child.getTextInNode(content))
            MarkdownTokenTypes.EOL -> {
                if (sawStartFence && sb.isNotEmpty()) sb.append('\n')
            }
            MarkdownTokenTypes.CODE_FENCE_END -> break
        }
    }
    val cleaned = sb.toString().trimEnd('\n', '\r')
    return ExtractedCodeBlock(language = lang, code = cleaned)
}

internal fun extractCodeBlockFromFenceMarkdown(markdown: String): ExtractedCodeBlock {
    val firstNl = markdown.indexOf('\n')
    if (firstNl < 0) return ExtractedCodeBlock(language = "", code = "")
    val rawFirstLine = markdown.substring(0, firstNl).trimEnd('\r')
    var openingIndent = 0
    while (openingIndent < rawFirstLine.length && openingIndent < 3 && rawFirstLine[openingIndent] == ' ') {
        openingIndent++
    }
    val firstLine = rawFirstLine.substring(openingIndent)
    val fenceChar = firstLine.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: '`'
    var fenceLen = 0
    while (fenceLen < firstLine.length && firstLine[fenceLen] == fenceChar) fenceLen++
    val lang = firstLine.substring(fenceLen).trim()
    var bodyEnd = markdown.length
    while (bodyEnd > firstNl + 1 && (markdown[bodyEnd - 1] == '\n' || markdown[bodyEnd - 1] == '\r')) {
        bodyEnd--
    }
    val lastNl = markdown.lastIndexOf('\n', (bodyEnd - 1).coerceAtLeast(firstNl))
    val lastLineStart = if (lastNl >= firstNl) lastNl + 1 else firstNl + 1
    val lastLine = markdown.substring(lastLineStart, bodyEnd).trimEnd('\r').trimStart()
    val isClosingFence = lastLine.length >= fenceLen &&
        lastLine.takeWhile { it == fenceChar }.length >= fenceLen &&
        lastLine.all { it == fenceChar || it == ' ' || it == '\t' }
    val codeEnd = when {
        isClosingFence && lastLineStart > firstNl + 1 -> lastLineStart - 1
        isClosingFence -> firstNl + 1
        else -> bodyEnd
    }
    val rawCode = if (codeEnd > firstNl + 1) {
        markdown.substring(firstNl + 1, codeEnd).trimEnd('\n', '\r')
    } else {
        ""
    }
    val code = if (openingIndent > 0 && rawCode.isNotEmpty()) {
        rawCode.lines().joinToString("\n") { line ->
            var drop = 0
            while (drop < openingIndent && drop < line.length && line[drop] == ' ') drop++
            if (drop > 0) line.substring(drop) else line
        }
    } else {
        rawCode
    }
    return ExtractedCodeBlock(language = lang, code = code)
}

/**
 * Restrained per-level indentation step for mobile chat bubbles.
 * Because nested lists render directly inside the parent item's full-width Column (rather than
 * compounding inside the parent marker's Row), total cumulative indent stays strictly <= 18.dp:
 * - depth 0: 0.dp (flush with bubble content)
 * - depth 1: +10.dp (10.dp total)
 * - depth 2: +8.dp (18.dp total)
 * - depth 3+: +0.dp (capped at 18.dp so deeply nested AI outlines stay wide & legible)
 */
internal fun computeMarkdownListStepIndentDp(depth: Int): Int = when {
    depth <= 0 -> 0
    depth == 1 -> 10
    depth == 2 -> 8
    else -> 0
}

internal fun extractOrderedListMarker(content: String, listItemNode: ASTNode, fallbackNumber: Int): String {
    val raw = listItemNode.children
        .firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        .orEmpty()
    if (raw.isEmpty()) return "$fallbackNumber."
    return if (raw.endsWith('.') || raw.endsWith(')')) raw else "$raw."
}

internal fun extractTaskListChecked(content: String, listItemNode: ASTNode): Boolean? {
    val boxNode = listItemNode.children.firstOrNull { it.type == GFMTokenTypes.CHECK_BOX } ?: return null
    val raw = boxNode.getTextInNode(content).toString()
    return raw.contains('x', ignoreCase = true)
}

/**
 * Pure semantic-color budget resolver for Markdown body typography (ISS-239):
 * Reserves theme accent strictly for interactive elements (links, active controls, user bubbles),
 * while list markers, ordered numbers, inline code chips, and quote bars stay in calm ink hierarchy
 * across both Liquid Glass and Paper Journal.
 */
internal data class MarkdownBodyInkSpec(
    val inlineCodeInk: Color,
    val inlineCodeBg: Color,
    val orderedListNumberColor: Color,
    val depth0BulletColor: Color,
    val depth1BulletColor: Color,
    val depth2BulletColor: Color,
    val blockQuoteBarColor: Color,
)

internal fun resolveMarkdownBodyInkSpec(
    ink: Color,
    tokens: UiSkinTokens,
    onAccentSurface: Boolean,
): MarkdownBodyInkSpec = when {
    onAccentSurface -> MarkdownBodyInkSpec(
        inlineCodeInk = ink,
        inlineCodeBg = tokens.colors.scrimColor.copy(alpha = if (tokens.night) 0.18f else 0.08f),
        orderedListNumberColor = ink.copy(alpha = 0.86f),
        depth0BulletColor = ink.copy(alpha = 0.72f),
        depth1BulletColor = ink.copy(alpha = 0.56f),
        depth2BulletColor = ink.copy(alpha = 0.48f),
        blockQuoteBarColor = ink.copy(alpha = 0.60f),
    )
    else -> {
        val useOpaqueInset = tokens.colors.insetBg.alpha >= 0.9f
        val muted = tokens.colors.inkSecondary
        MarkdownBodyInkSpec(
            inlineCodeInk = if (useOpaqueInset) tokens.colors.inkPrimary else ink.copy(alpha = if (tokens.night) 0.94f else 0.92f),
            inlineCodeBg = if (useOpaqueInset) tokens.colors.insetBg else ink.copy(alpha = if (tokens.night) 0.13f else 0.075f),
            orderedListNumberColor = if (useOpaqueInset) muted else ink.copy(alpha = if (tokens.night) 0.68f else 0.62f),
            depth0BulletColor = if (useOpaqueInset) muted.copy(alpha = 0.86f) else ink.copy(alpha = if (tokens.night) 0.56f else 0.52f),
            depth1BulletColor = if (useOpaqueInset) muted.copy(alpha = 0.68f) else ink.copy(alpha = 0.46f),
            depth2BulletColor = if (useOpaqueInset) muted.copy(alpha = 0.56f) else ink.copy(alpha = 0.40f),
            blockQuoteBarColor = if (useOpaqueInset) tokens.colors.divider else ink.copy(alpha = if (tokens.night) 0.34f else 0.28f),
        )
    }
}

internal fun resolveMarkdownBodyInkSpec(
    ink: Color,
    nightMode: Boolean,
    paper: Boolean,
    onAccentSurface: Boolean,
): MarkdownBodyInkSpec {
    val useEditorialSkin = paper
    val provider = BuiltInSkinsBootstrap.resolveProvider(if (useEditorialSkin) "paper_journal" else "liquid_glass")
    return resolveMarkdownBodyInkSpec(
        ink = ink,
        tokens = provider.resolveTokens(night = nightMode, palette = "mint"),
        onAccentSurface = onAccentSurface,
    )
}

/**
 * Shared 120Hz-friendly chat Markdown renderer:
 * - Auto-heals code fences severed by upstream `<truncated N bytes>` logs
 * - Plain text fast path (zero AST/Markdown overhead)
 * - Off-thread Dispatchers.Default AST parsing + LRU cache (zero main-thread jank on fling)
 * - Compact mobile-first nested list layout (max 18dp cumulative indent, calm ink-hierarchy markers)
 * - Calm neutral ink-tinted inline code styling & crisp rounded blockquotes
 * - Code blocks default to soft-wrap (`自动换行`) with a 1-tap toggle back to horizontal scroll (`普通滚动`)
 * - Custom multi-line wrapping GFM table renderer without BoxWithConstraints / IntrinsicSize.Min
 */
@Composable
internal fun ChatMarkdown(
    content: String,
    modifier: Modifier = Modifier,
    nightMode: Boolean = false,
    accent: Color = Color.Unspecified,
    onAccentSurface: Boolean = false,
    stableKey: String = "",
    isStreaming: Boolean = false,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null
) {
    val ctx = LocalContext.current
    val openSessionReference = LocalOpenSessionReference.current
    val safeUriHandler = remember(ctx, onOpenExternalLink, openSessionReference) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val sessionTarget = parseConversationLinkSessionId(uri)
                if (sessionTarget != null) {
                    openSessionReference?.invoke(sessionTarget)
                    return
                }
                if (onOpenExternalLink != null) {
                    onOpenExternalLink(uri)
                } else {
                    SafeExternalLink.openExternalHttpsLink(ctx, uri)
                }
            }
        }
    }
    val sanitized = remember(content, ctx) {
        sanitizeMarkdownForDisplay(content) { bytes ->
            ctx.getString(R.string.chat_markdown_truncated_note, bytes)
        }
    }
    val baseBodyStyle = MaterialTheme.typography.bodyMedium
    val bodyStyle = remember(baseBodyStyle) {
        baseBodyStyle.copy(
            fontSize = 14.5.sp,
            lineHeight = 21.5.sp
        )
    }
    val skinTokens = LocalUiSkinTokens.current
    val ink = LocalContentColor.current
    val resolvedAccent = when {
        onAccentSurface -> ink
        accent != Color.Unspecified -> accent
        else -> skinTokens.colors.accent
    }
    val resolvedLinkColor = remember(nightMode, onAccentSurface, ink) {
        resolveMarkdownLinkColor(nightMode = nightMode, onAccentSurface = onAccentSurface, ink = ink)
    }
    val isMarkdown = remember(sanitized, isStreaming) { hasMarkdownSyntax(sanitized, isStreaming) }
    val markers = LocalParagraphMarkers.current
    val sessionLabels = rememberSessionLinkLabels()
    val titleRegistryVersion = SessionTitleRegistry.version
    val inlineSessionMentions = remember(sanitized, richRefs, openSessionReference) {
        if (openSessionReference == null) emptyList() else extractInlineSessionMentions(sanitized, richRefs)
    }
    if (!isMarkdown) {
        var layout by remember(stableKey) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
        val starts = remember(sanitized) { paragraphStarts(sanitized) }
        val hasAnyLinks = remember(sanitized, richRefs) {
            resolveSafeRichLinkRefs(richRefs).isNotEmpty() ||
                sanitized.contains("https://", ignoreCase = true) ||
                hasInlineSessionReferenceCue(sanitized)
        }
        val textBody: @Composable (Modifier) -> Unit = { bodyMod ->
            if (hasAnyLinks) {
                val annotated = remember(sanitized, richRefs, resolvedLinkColor, safeUriHandler, titleRegistryVersion, sessionLabels) {
                    buildPlainTextWithHttpsLinks(
                        text = sanitized,
                        richRefs = richRefs,
                        linkColor = resolvedLinkColor,
                        labels = sessionLabels,
                        onOpenHref = { href -> safeUriHandler.openUri(href) }
                    )
                }
                Text(
                    text = annotated,
                    style = bodyStyle,
                    color = ink,
                    onTextLayout = { if (markers != null) layout = it },
                    modifier = bodyMod.then(markers?.track(stableKey, starts, layout) ?: Modifier)
                )
            } else {
                Text(
                    text = sanitized,
                    style = bodyStyle,
                    color = ink,
                    onTextLayout = { if (markers != null) layout = it },
                    modifier = bodyMod.then(markers?.track(stableKey, starts, layout) ?: Modifier)
                )
            }
        }
        if (inlineSessionMentions.isNotEmpty() && openSessionReference != null) {
            Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                textBody(Modifier)
                SessionJumpChipsRow(
                    mentions = inlineSessionMentions,
                    nightMode = nightMode,
                    paper = !skinTokens.capabilities.floatingChrome,
                    onAccentSurface = onAccentSurface,
                    onOpenSession = openSessionReference
                )
            }
        } else {
            textBody(modifier)
        }
        return
    }

    val markdownSource = remember(sanitized, richRefs, titleRegistryVersion, sessionLabels) {
        if (richRefs.isEmpty() && !hasInlineSessionReferenceCue(sanitized)) {
            sanitized
        } else {
            rewriteMarkdownWithRichLinks(sanitized, richRefs, sessionLabels::title, sessionLabels)
        }
    }

    // Key by stable message ID when provided so streaming chunks NEVER tear down the rendered
    // Markdown tree or flash raw unstyled `**###` plain text while the next AST parses off-thread.
    val renderPolicy = LocalRenderPolicy.current
    val streamViewport = LocalStreamViewport.current
    val latestMinIntervalMs by rememberUpdatedState(renderPolicy.markdownMinIntervalMs)
    val stateKey = stableKey.ifEmpty { markdownSource }
    val renderBlocks = remember(markdownSource, isStreaming) {
        if (!isStreaming && markdownSource.length > MARKDOWN_BLOCK_SPLIT_THRESHOLD) {
            splitMarkdownIntoRenderBlocks(markdownSource)
        } else {
            emptyList()
        }
    }
    val useBlockChunkedRendering = !isStreaming && renderBlocks.size >= 2
    val cachedBlockStatesNow = remember(markdownSource, renderBlocks, useBlockChunkedRendering) {
        if (!useBlockChunkedRendering) null
        else resolveCachedBlockStatesOrNull(markdownSource, renderBlocks)
    }
    var parsedBlockStates by remember(stateKey) {
        mutableStateOf(cachedBlockStatesNow)
    }
    var parsed by remember(stateKey) {
        mutableStateOf(if (isStreaming || useBlockChunkedRendering) null else MarkdownAstCache.get(markdownSource))
    }
    var splitAst by remember(stateKey) { mutableStateOf<StreamingSplitAst?>(null) }
    var lastStreamingParseAtMs by remember(stateKey) { mutableLongStateOf(0L) }
    val cachedNow = if (isStreaming || useBlockChunkedRendering) null else MarkdownAstCache.get(markdownSource)
    val displayBlockStates = if (useBlockChunkedRendering) {
        cachedBlockStatesNow ?: parsedBlockStates?.takeIf { it.source == markdownSource }
    } else {
        null
    }
    val displayParsed = cachedNow ?: parsed

    LaunchedEffect(markdownSource, isStreaming, useBlockChunkedRendering) {
        if (!isStreaming) {
            if (useBlockChunkedRendering) {
                if (cachedBlockStatesNow != null) {
                    if (parsedBlockStates != cachedBlockStatesNow) parsedBlockStates = cachedBlockStatesNow
                    if (splitAst != null) splitAst = null
                    return@LaunchedEffect
                }
                if (streamViewport?.isScrollbarScrubbing == true) {
                    delay(75L)
                }
                val parsedBlocks = withContext(MarkdownParseDispatcher) {
                    val map = HashMap<Int, State.Success>(renderBlocks.size)
                    for (block in renderBlocks) {
                        if (blockNeedsMarkdownAst(block)) {
                            if (MarkdownAstCache.get(block.markdown) == null) {
                                yield()
                            }
                            map[block.index] = MarkdownAstCache.getOrParseSingle(block.markdown)
                        }
                    }
                    ParsedMarkdownBlockStates(source = markdownSource, states = map)
                }
                parsedBlockStates = parsedBlocks
                splitAst = null
                return@LaunchedEffect
            }
            if (cachedNow != null) {
                if (parsed !== cachedNow) parsed = cachedNow
                if (splitAst != null) splitAst = null
                return@LaunchedEffect
            }
            if (streamViewport?.isScrollbarScrubbing == true) {
                delay(75L)
            }
            val full = withContext(MarkdownParseDispatcher) {
                yield()
                MarkdownAstCache.getOrParseSingle(markdownSource)
            }
            parsed = full
            splitAst = null
            return@LaunchedEffect
        }

        val minInterval = latestMinIntervalMs
        val hasRenderedAny = splitAst != null || parsed != null
        if (hasRenderedAny && minInterval > 16L && lastStreamingParseAtMs != 0L) {
            val elapsed = SystemClock.uptimeMillis() - lastStreamingParseAtMs
            if (elapsed < minInterval) {
                delay((minInterval - elapsed).coerceAtLeast(1L))
            }
        }

        val existingSplit = splitAst
        val (closedPrefix, openTail) = splitStreamingMarkdownBoundary(markdownSource)
        if (closedPrefix.isEmpty()) {
            val next = withContext(MarkdownParseDispatcher) {
                parseChatMarkdown(markdownSource, isStreaming = true)
            }
            parsed = next
            splitAst = null
            lastStreamingParseAtMs = SystemClock.uptimeMillis()
        } else {
            val reusedClosed = existingSplit?.takeIf { it.closedSource == closedPrefix }?.closedState
            val nextSplit = withContext(MarkdownParseDispatcher) {
                val closedState = reusedClosed ?: MarkdownAstCache.getOrParseSingle(closedPrefix)
                val tailState = parseChatMarkdown(openTail, isStreaming = true)
                StreamingSplitAst(
                    closedSource = closedPrefix,
                    closedState = closedState,
                    tailSource = openTail,
                    tailState = tailState,
                )
            }
            splitAst = nextSplit
            lastStreamingParseAtMs = SystemClock.uptimeMillis()
        }
    }

    val activeSplit = if (isStreaming || (displayBlockStates == null && displayParsed == null)) splitAst else null
    if (displayBlockStates == null && activeSplit == null && displayParsed == null) {
        val fallback = remember(sanitized, isStreaming) {
            if (isStreaming) streamingMarkdownFallback(sanitized) else sanitized
        }
        Text(
            text = fallback,
            style = bodyStyle,
            color = ink,
            modifier = modifier
        )
        return
    }
    val bodyInkSpec = remember(ink, skinTokens, onAccentSurface) {
        resolveMarkdownBodyInkSpec(
            ink = ink,
            tokens = skinTokens,
            onAccentSurface = onAccentSurface
        )
    }
    val inlineCodeInk = bodyInkSpec.inlineCodeInk
    val inlineCodeBg = bodyInkSpec.inlineCodeBg

    val smallHeading = remember(bodyStyle) {
        bodyStyle.copy(fontSize = 14.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    }
    val quoteColor = if (onAccentSurface) ink.copy(alpha = 0.86f) else skinTokens.colors.inkPrimary.copy(alpha = 0.88f)
    val h1Style = remember(bodyStyle) { bodyStyle.copy(fontSize = 17.sp, lineHeight = 23.5.sp, fontWeight = FontWeight.Bold) }
    val h2Style = remember(bodyStyle) { bodyStyle.copy(fontSize = 15.8.sp, lineHeight = 22.5.sp, fontWeight = FontWeight.Bold) }
    val h3Style = remember(bodyStyle) { bodyStyle.copy(fontSize = 14.8.sp, lineHeight = 21.5.sp, fontWeight = FontWeight.SemiBold) }
    val inlineCodeStyle = remember(bodyStyle, inlineCodeInk) {
        bodyStyle.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 12.6.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            color = inlineCodeInk,
        )
    }
    val quoteStyle = remember(bodyStyle, quoteColor) {
        bodyStyle.copy(fontSize = 13.8.sp, lineHeight = 20.5.sp, color = quoteColor)
    }
    val tableStyle = remember(bodyStyle) { bodyStyle.copy(fontSize = 13.sp, lineHeight = 18.5.sp) }
    val linkStyles = remember(resolvedLinkColor) {
        TextLinkStyles(
            style = SpanStyle(
                color = resolvedLinkColor,
                fontWeight = FontWeight.Medium,
                textDecoration = TextDecoration.Underline,
            )
        )
    }
    val defaultTypography = markdownTypography(
        h1 = h1Style,
        h2 = h2Style,
        h3 = h3Style,
        h4 = smallHeading,
        h5 = smallHeading,
        h6 = smallHeading,
        text = bodyStyle,
        paragraph = bodyStyle,
        inlineCode = inlineCodeStyle,
        ordered = bodyStyle,
        bullet = bodyStyle,
        list = bodyStyle,
        quote = quoteStyle,
        table = tableStyle,
        textLink = linkStyles,
    )
    val typography = remember(
        bodyStyle,
        h1Style,
        h2Style,
        h3Style,
        smallHeading,
        inlineCodeStyle,
        quoteStyle,
        tableStyle,
        linkStyles,
    ) { defaultTypography }
    val rawColors = markdownColor(
        text = ink,
        codeBackground = skinTokens.colors.insetBg,
        inlineCodeBackground = inlineCodeBg,
        dividerColor = skinTokens.colors.divider,
        tableBackground = Color.Transparent,
    )
    val colors = remember(ink, skinTokens.colors.insetBg, inlineCodeBg, skinTokens.colors.divider) { rawColors }
    val rawPadding = markdownPadding(
        block = 5.dp,
        list = 3.dp,
        listItemTop = 2.dp,
        listItemBottom = 2.dp,
        listIndent = 0.dp,
    )
    val padding = remember { rawPadding }
    val rawAnimations = markdownAnimations(animateTextSize = { this })
    val animations = remember { rawAnimations }
    val markerSource = when {
        displayBlockStates != null -> markdownSource
        activeSplit != null -> activeSplit.closedState.content
        else -> displayParsed?.content.orEmpty()
    }
    val sourceParagraphs = remember(markerSource, markers) {
        if (markers == null) emptyMap() else paragraphStarts(markerSource).entries.associate { it.value to it.key }
    }
    val parentParagraph = LocalMarkdownComponents.current.paragraph
    val cacheParagraphAnnotated = !isStreaming
    val components = remember(
        nightMode, resolvedAccent, resolvedLinkColor, bodyInkSpec, markers, stableKey, parentParagraph,
        sourceParagraphs, cacheParagraphAnnotated
    ) {
        markdownComponents(
            paragraph = { model ->
                val node = model.node
                val blockStartOffset = LocalMarkdownBlockStartOffset.current
                val paraStart = node.startOffset.coerceIn(0, model.content.length)
                val paraEnd = node.endOffset.coerceIn(paraStart, model.content.length)
                val paraSlice = model.content.substring(paraStart, paraEnd)
                val imageSegments = remember(paraSlice) { splitMarkdownParagraphImages(paraSlice) }
                val hasComplexInline = remember(node) { hasComplexInlineMarkdownNode(node) }
                val paragraphBody: @Composable () -> Unit = {
                    if (imageSegments.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for ((segIndex, segment) in imageSegments.withIndex()) {
                                when (segment) {
                                    is MarkdownParagraphSegment.Image -> {
                                        PocketMarkdownImageCard(
                                            alt = segment.alt,
                                            target = segment.target,
                                            nightMode = nightMode,
                                        )
                                    }
                                    is MarkdownParagraphSegment.Text -> {
                                        ChatMarkdown(
                                            content = segment.markdown,
                                            modifier = Modifier.fillMaxWidth(),
                                            nightMode = nightMode,
                                            accent = resolvedAccent,
                                            onAccentSurface = onAccentSurface,
                                            stableKey = "$stableKey:imgseg:$segIndex:${segment.markdown.hashCode()}",
                                            isStreaming = false,
                                            onOpenExternalLink = onOpenExternalLink,
                                        )
                                    }
                                }
                            }
                        }
                    } else if (hasComplexInline) {
                        parentParagraph(model)
                    } else {
                        val currentInk = LocalContentColor.current
                        val settings = annotatorSettings()
                        val paragraphStyle = model.typography.paragraph
                        val styleSig = remember(
                            currentInk,
                            resolvedLinkColor,
                            bodyInkSpec.inlineCodeInk,
                            bodyInkSpec.inlineCodeBg,
                            paragraphStyle.fontSize,
                            paragraphStyle.lineHeight,
                            paragraphStyle.fontWeight,
                        ) {
                            "p:${currentInk.toArgb()}:${resolvedLinkColor.toArgb()}:${bodyInkSpec.inlineCodeInk.toArgb()}:${bodyInkSpec.inlineCodeBg.toArgb()}:${paragraphStyle.fontSize.value}:${paragraphStyle.lineHeight.value}:${paragraphStyle.fontWeight?.weight ?: 0}"
                        }
                        val annotated = remember(model.content, node.startOffset, node.endOffset, settings, styleSig, cacheParagraphAnnotated) {
                            val start = node.startOffset.coerceIn(0, model.content.length)
                            val end = node.endOffset.coerceIn(start, model.content.length)
                            val slice = model.content.substring(start, end)
                            MarkdownAnnotatedStringCache.getOrBuild(
                                slice = slice,
                                styleSignature = styleSig,
                                cacheEnabled = cacheParagraphAnnotated && isMarkdownAnnotatedCacheable(slice),
                            ) {
                                runCatching {
                                    model.content.buildMarkdownAnnotatedString(
                                        textNode = node,
                                        style = paragraphStyle,
                                        annotatorSettings = settings,
                                    )
                                }.getOrElse {
                                    AnnotatedString(slice)
                                }
                            }
                        }
                        Text(
                            text = annotated,
                            style = paragraphStyle,
                            color = currentInk,
                        )
                    }
                }
                if (markers == null) {
                    paragraphBody()
                } else {
                    val keys = remember(model.content, node, blockStartOffset) {
                        val start = node.startOffset.coerceIn(0, model.content.length)
                        val end = node.endOffset.coerceIn(start, model.content.length)
                        val globalStart = blockStartOffset + start
                        val text = model.content.substring(start, end).trim()
                        val key = sourceParagraphs[globalStart] ?: ParagraphKey(text, 0, globalStart)
                        mapOf(key to 0)
                    }
                    Box(markers.track(stableKey, keys)) { paragraphBody() }
                }
            },
            orderedList = { model ->
                PocketMarkdownList(
                    content = model.content,
                    node = model.node,
                    isOrdered = true,
                    depth = 0,
                    accent = resolvedAccent,
                    bodyInkSpec = bodyInkSpec
                )
            },
            unorderedList = { model ->
                PocketMarkdownList(
                    content = model.content,
                    node = model.node,
                    isOrdered = false,
                    depth = 0,
                    accent = resolvedAccent,
                    bodyInkSpec = bodyInkSpec
                )
            },
            blockQuote = { model ->
                PocketMarkdownBlockQuote(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    barColor = bodyInkSpec.blockQuoteBarColor,
                    accent = resolvedAccent,
                    onAccentSurface = onAccentSurface,
                    onOpenExternalLink = onOpenExternalLink,
                )
            },
            codeFence = { model ->
                PocketMarkdownCodeBlock(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    isFence = true,
                    isStreaming = isStreaming,
                    accent = resolvedAccent,
                    onAccentSurface = onAccentSurface,
                    onOpenExternalLink = onOpenExternalLink,
                )
            },
            codeBlock = { model ->
                PocketMarkdownCodeBlock(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    isFence = false,
                    isStreaming = isStreaming,
                    accent = resolvedAccent,
                    onAccentSurface = onAccentSurface,
                    onOpenExternalLink = onOpenExternalLink,
                )
            },
            table = { model ->
                PocketMarkdownTable(
                    content = model.content,
                    node = model.node,
                    typography = model.typography,
                    resolvedAccent = resolvedLinkColor,
                    bodyInkSpec = bodyInkSpec,
                    cacheEnabled = cacheParagraphAnnotated,
                )
            }
        )
    }
    CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
        val renderMarkdownBody: @Composable (Modifier) -> Unit = { bodyMod ->
            if (displayBlockStates != null) {
                Column(modifier = bodyMod, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    for (block in renderBlocks) {
                        key(block.index, block.sourceStartOffset, block.markdown.length) {
                            when (block.kind) {
                                MarkdownBlockKind.CODE_FENCE -> {
                                    val extracted = remember(block.markdown) {
                                        extractCodeBlockFromFenceMarkdown(block.markdown)
                                    }
                                    PocketMarkdownFenceOrCarouselCard(
                                        night = nightMode,
                                        accent = resolvedAccent,
                                        onAccentSurface = onAccentSurface,
                                        onOpenExternalLink = onOpenExternalLink,
                                        block = extracted,
                                        isStreaming = isStreaming,
                                    )
                                }
                                MarkdownBlockKind.THEMATIC_BREAK -> {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 4.dp),
                                        thickness = 1.dp,
                                        color = skinTokens.colors.divider,
                                    )
                                }
                                MarkdownBlockKind.HEADING -> {
                                    val atx = remember(block.markdown) { extractAtxHeadingBlock(block.markdown) }
                                    if (atx != null && !hasInlineMarkdownSyntax(atx.second)) {
                                        val headingStyle = when (atx.first) {
                                            1 -> typography.h1
                                            2 -> typography.h2
                                            3 -> typography.h3
                                            4 -> typography.h4
                                            5 -> typography.h5
                                            else -> typography.h6
                                        }
                                        Text(
                                            text = atx.second,
                                            style = headingStyle,
                                            color = ink,
                                        )
                                    } else {
                                        val blockState = displayBlockStates.states[block.index]
                                        if (blockState != null) {
                                            CompositionLocalProvider(LocalMarkdownBlockStartOffset provides block.sourceStartOffset) {
                                                Markdown(
                                                    state = blockState,
                                                    colors = colors,
                                                    typography = typography,
                                                    padding = padding,
                                                    animations = animations,
                                                    components = components,
                                                )
                                            }
                                        }
                                    }
                                }
                                MarkdownBlockKind.PARAGRAPH_GROUP -> {
                                    val blockState = displayBlockStates.states[block.index]
                                    if (blockState == null) {
                                        val paraRanges = remember(block.markdown) { splitPlainParagraphRanges(block.markdown) }
                                        for (range in paraRanges) {
                                            val pStart = range.first
                                            val pEnd = range.last + 1
                                            val paraText = block.markdown.substring(pStart, pEnd)
                                            if (markers == null) {
                                                Text(
                                                    text = paraText,
                                                    style = bodyStyle,
                                                    color = ink,
                                                )
                                            } else {
                                                val globalStart = block.sourceStartOffset + pStart
                                                val keys = remember(paraText, globalStart, sourceParagraphs) {
                                                    val key = sourceParagraphs[globalStart]
                                                        ?: ParagraphKey(paraText.trim(), 0, globalStart)
                                                    mapOf(key to 0)
                                                }
                                                Box(markers.track(stableKey, keys)) {
                                                    Text(
                                                        text = paraText,
                                                        style = bodyStyle,
                                                        color = ink,
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        CompositionLocalProvider(LocalMarkdownBlockStartOffset provides block.sourceStartOffset) {
                                            Markdown(
                                                state = blockState,
                                                colors = colors,
                                                typography = typography,
                                                padding = padding,
                                                animations = animations,
                                                components = components,
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    val blockState = displayBlockStates.states[block.index]
                                    if (blockState != null) {
                                        CompositionLocalProvider(LocalMarkdownBlockStartOffset provides block.sourceStartOffset) {
                                            Markdown(
                                                state = blockState,
                                                colors = colors,
                                                typography = typography,
                                                padding = padding,
                                                animations = animations,
                                                components = components,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (activeSplit != null) {
                Column(modifier = bodyMod, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Markdown(
                        state = activeSplit.closedState,
                        colors = colors,
                        typography = typography,
                        padding = padding,
                        animations = animations,
                        components = components
                    )
                    Markdown(
                        state = activeSplit.tailState,
                        colors = colors,
                        typography = typography,
                        padding = padding,
                        animations = animations,
                        components = components
                    )
                }
            } else {
                Markdown(
                    state = displayParsed!!,
                    modifier = bodyMod,
                    colors = colors,
                    typography = typography,
                    padding = padding,
                    animations = animations,
                    components = components
                )
            }
        }
        if (inlineSessionMentions.isNotEmpty() && openSessionReference != null) {
            Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                renderMarkdownBody(Modifier)
                SessionJumpChipsRow(
                    mentions = inlineSessionMentions,
                    nightMode = nightMode,
                    paper = !skinTokens.capabilities.floatingChrome,
                    onAccentSurface = onAccentSurface,
                    onOpenSession = openSessionReference
                )
            }
        } else {
            renderMarkdownBody(modifier)
        }
    }
}

@Composable
private fun PocketMarkdownList(
    content: String,
    node: ASTNode,
    isOrdered: Boolean,
    depth: Int,
    accent: Color,
    bodyInkSpec: MarkdownBodyInkSpec
) {
    val components = LocalMarkdownComponents.current
    val skinTokens = LocalUiSkinTokens.current
    val ink = LocalContentColor.current
    val stepIndent = computeMarkdownListStepIndentDp(depth).dp
    val listItems = remember(node) {
        node.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
    }
    if (listItems.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = stepIndent, top = if (depth == 0) 2.dp else 3.dp, bottom = if (depth == 0) 2.dp else 1.dp),
        verticalArrangement = Arrangement.spacedBy(if (depth == 0) 5.dp else 3.5.dp)
    ) {
        listItems.forEachIndexed { idx, itemNode ->
            val taskChecked = remember(content, itemNode) { extractTaskListChecked(content, itemNode) }
            val orderedMarker = remember(content, itemNode, idx, isOrdered) {
                if (isOrdered) extractOrderedListMarker(content, itemNode, idx + 1) else ""
            }
            val meaningfulChildren = remember(itemNode) {
                itemNode.children.filter { child ->
                    child.type != MarkdownTokenTypes.LIST_BULLET &&
                        child.type != MarkdownTokenTypes.LIST_NUMBER &&
                        child.type != MarkdownTokenTypes.EOL &&
                        child.type != MarkdownTokenTypes.WHITE_SPACE &&
                        child.type != GFMTokenTypes.CHECK_BOX
                }
            }
            val primaryChild = meaningfulChildren.firstOrNull { child ->
                child.type != MarkdownElementTypes.ORDERED_LIST &&
                    child.type != MarkdownElementTypes.UNORDERED_LIST
            }
            val remainingChildren = if (primaryChild != null) {
                meaningfulChildren.filter { it !== primaryChild }
            } else {
                meaningfulChildren
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (primaryChild != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        when {
                            taskChecked != null -> {
                                val boxShape = RoundedCornerShape(4.dp)
                                Box(
                                    modifier = Modifier
                                        .padding(top = 4.dp, end = 6.dp)
                                        .size(13.5.dp)
                                        .clip(boxShape)
                                        .background(if (taskChecked) accent.copy(alpha = 0.85f) else Color.Transparent)
                                        .border(1.1.dp, if (taskChecked) accent else skinTokens.colors.divider, boxShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (taskChecked) {
                                        Text(
                                            text = "✓",
                                            fontSize = 9.sp,
                                            lineHeight = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = skinTokens.colors.onAccent
                                        )
                                    }
                                }
                            }
                            isOrdered -> {
                                Text(
                                    text = orderedMarker,
                                    fontSize = 13.5.sp,
                                    lineHeight = 21.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = bodyInkSpec.orderedListNumberColor,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier
                                        .widthIn(min = 17.dp)
                                        .padding(end = 4.dp)
                                )
                            }
                            depth == 0 -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 8.5.dp, end = 7.dp)
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(bodyInkSpec.depth0BulletColor)
                                )
                            }
                            depth == 1 -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 8.5.dp, end = 7.dp)
                                        .size(4.5.dp)
                                        .border(1.15.dp, bodyInkSpec.depth1BulletColor, CircleShape)
                                )
                            }
                            else -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 9.dp, end = 6.dp)
                                        .size(3.5.dp)
                                        .clip(CircleShape)
                                        .background(bodyInkSpec.depth2BulletColor)
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            MarkdownElement(
                                node = primaryChild,
                                components = components,
                                content = content,
                                includeSpacer = false
                            )
                        }
                    }
                }

                remainingChildren.forEach { child ->
                    when (child.type) {
                        MarkdownElementTypes.ORDERED_LIST -> {
                            PocketMarkdownList(
                                content = content,
                                node = child,
                                isOrdered = true,
                                depth = depth + 1,
                                accent = accent,
                                bodyInkSpec = bodyInkSpec
                            )
                        }
                        MarkdownElementTypes.UNORDERED_LIST -> {
                            PocketMarkdownList(
                                content = content,
                                node = child,
                                isOrdered = false,
                                depth = depth + 1,
                                accent = accent,
                                bodyInkSpec = bodyInkSpec
                            )
                        }
                        else -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = if (depth == 0) 10.dp else 6.dp, top = 3.dp)
                            ) {
                                MarkdownElement(
                                    node = child,
                                    components = components,
                                    content = content,
                                    includeSpacer = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PocketMarkdownBlockQuote(
    night: Boolean,
    content: String,
    node: ASTNode,
    barColor: Color,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenExternalLink: ((String) -> Unit)?,
) {
    val start = node.startOffset.coerceIn(0, content.length)
    val end = node.endOffset.coerceIn(start, content.length)
    val rawQuote = remember(content, start, end) { content.substring(start, end) }
    val alertSpec = remember(rawQuote) { parseMarkdownAlertQuote(rawQuote) }
    if (alertSpec != null) {
        PocketMarkdownAlertCard(
            alert = alertSpec,
            nightMode = night,
            accent = accent,
            onAccentSurface = onAccentSurface,
            onOpenExternalLink = onOpenExternalLink,
        )
        return
    }

    val components = LocalMarkdownComponents.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val ink = LocalContentColor.current
    val quoteJump = LocalQuoteBlockJump.current
    val quoteChildren = remember(node) {
        node.children.filter { child ->
            child.type != MarkdownTokenTypes.BLOCK_QUOTE &&
                child.type != MarkdownTokenTypes.EOL &&
                child.type != MarkdownTokenTypes.WHITE_SPACE
        }
    }
    if (quoteChildren.isEmpty()) return

    val quoteSnippet = remember(rawQuote) {
        QuoteJumpResolver.extractQuoteSnippet(rawQuote)
    }
    val jumpDesc = if (quoteSnippet != null && quoteJump != null) stringResource(R.string.chat_quote_jump_desc) else null

    val surface = with(provider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.card)
    }.drawBehind {
        val barW = 3.dp.toPx()
        val vInset = 5.dp.toPx()
        val barH = (size.height - vInset * 2f).coerceAtLeast(8.dp.toPx())
        drawRoundRect(
            color = barColor,
            topLeft = Offset(4.dp.toPx(), (size.height - barH) * 0.5f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
        )
    }
    val clickableModifier = if (quoteSnippet != null && quoteJump != null) {
        Modifier.clickable(
            role = androidx.compose.ui.semantics.Role.Button,
            onClickLabel = jumpDesc,
            onClick = { quoteJump(quoteSnippet) }
        )
    } else Modifier
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .then(surface)
            .then(clickableModifier)
            .padding(start = 13.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        val quoteInk = if (ink == skinTokens.colors.inkPrimary) skinTokens.colors.inkPrimary.copy(alpha = 0.88f) else ink.copy(alpha = 0.86f)
        CompositionLocalProvider(LocalContentColor provides quoteInk) {
            quoteChildren.forEach { child ->
                MarkdownElement(
                    node = child,
                    components = components,
                    content = content,
                    includeSpacer = false
                )
            }
        }
    }
}

@Composable
private fun PocketMarkdownCodeBlock(
    night: Boolean,
    content: String,
    node: ASTNode,
    isFence: Boolean,
    isStreaming: Boolean = false,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenExternalLink: ((String) -> Unit)?,
) {
    val block = remember(content, node, isFence) { extractCodeBlockContent(content, node, isFence) }
    if (isFence) {
        PocketMarkdownFenceOrCarouselCard(
            night = night,
            accent = accent,
            onAccentSurface = onAccentSurface,
            onOpenExternalLink = onOpenExternalLink,
            block = block,
            isStreaming = isStreaming,
        )
    } else {
        PocketMarkdownCodeBlockCard(night = night, block = block)
    }
}

@Composable
private fun PocketMarkdownFenceOrCarouselCard(
    night: Boolean,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenExternalLink: ((String) -> Unit)?,
    block: ExtractedCodeBlock,
    isStreaming: Boolean = false,
) {
    val carouselSlides = remember(block.language, block.code) {
        if (block.language.equals("carousel", ignoreCase = true)) {
            splitMarkdownCarouselSlides(block.code)
        } else {
            emptyList()
        }
    }
    if (carouselSlides.isNotEmpty()) {
        PocketMarkdownCarouselCard(
            slides = carouselSlides,
            nightMode = night,
            accent = accent,
            onAccentSurface = onAccentSurface,
            onOpenExternalLink = onOpenExternalLink,
        )
    } else if (!isStreaming && isMermaidCodeFence(block.language, block.code)) {
        PocketMarkdownMermaidCard(
            night = night,
            block = block,
        )
    } else {
        PocketMarkdownCodeBlockCard(night = night, block = block)
    }
}

@Composable
private fun PocketMarkdownCodeBlockCard(
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    block: ExtractedCodeBlock,
) {
    val blockKey = remember(block.language, block.code) { "${block.language}:${block.code.length}:${block.code.hashCode()}" }
    // Default ON: soft-wrap long single-line text cleanly; user can tap toggle to switch to horizontal scroll mode
    var wrapLines by rememberSaveable(blockKey) { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val surface = with(provider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.card)
    }
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 18.5.sp,
        color = skinTokens.colors.inkPrimary
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .excludeMessageTuck()
            .then(surface)
    ) {
        // Compact header bar: language + Wrap/Scroll toggle + Copy
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(skinTokens.colors.insetBg)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = block.language.ifBlank { stringResource(R.string.chat_code_fallback_lang) },
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = skinTokens.colors.inkSecondary,
                modifier = Modifier.weight(1f)
            )
            // Toggle between Auto-Wrap (default) and Normal Horizontal Scroll mode
            Box(
                modifier = with(provider) {
                    Modifier.tintedBadgeSurface(
                        tokens = skinTokens,
                        tone = if (wrapLines) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                        selected = wrapLines,
                        shape = skinTokens.shapes.badge,
                    )
                }
                    .clickable { wrapLines = !wrapLines }
                    .padding(horizontal = 8.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = stringResource(if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (wrapLines) skinTokens.colors.accent else skinTokens.colors.inkSecondary
                )
            }
            Box(
                modifier = with(provider) {
                    Modifier.tintedBadgeSurface(
                        tokens = skinTokens,
                        tone = if (copied) skinTokens.colors.live else skinTokens.colors.inkSecondary,
                        selected = copied,
                        shape = skinTokens.shapes.badge,
                    )
                }
                    .clickable {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    }
                    .padding(horizontal = 8.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (copied) skinTokens.colors.live else skinTokens.colors.inkPrimary
                )
            }
        }

        HorizontalDivider(thickness = 0.6.dp, color = skinTokens.colors.divider)

        if (wrapLines) {
            Text(
                text = block.code,
                style = codeStyle,
                softWrap = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            )
        } else {
            val hScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Text(
                    text = block.code,
                    style = codeStyle,
                    softWrap = false
                )
            }
        }
    }
}

internal data class ParsedTableRow(
    val isHeader: Boolean,
    val cells: List<ASTNode>
)

internal fun trimAnnotatedString(value: AnnotatedString): AnnotatedString {
    var start = 0
    var end = value.length
    while (start < end && value[start].isWhitespace()) start++
    while (end > start && value[end - 1].isWhitespace()) end--
    return if (start == 0 && end == value.length) value else value.subSequence(start, end)
}

internal fun extractMarkdownTableRows(tableNode: ASTNode): List<ParsedTableRow> {
    val rows = mutableListOf<ParsedTableRow>()
    for (child in tableNode.children) {
        when (child.type) {
            GFMElementTypes.HEADER -> {
                val cells = child.children.filter { it.type == GFMTokenTypes.CELL }
                if (cells.isNotEmpty()) rows.add(ParsedTableRow(isHeader = true, cells = cells))
            }
            GFMElementTypes.ROW -> {
                val cells = child.children.filter { it.type == GFMTokenTypes.CELL }
                if (cells.isNotEmpty()) rows.add(ParsedTableRow(isHeader = false, cells = cells))
            }
        }
    }
    return rows
}

/**
 * Computes sensible per-column widths (in dp) based on visual character weight so short columns
 * stay compact while long-text columns expand and wrap cleanly across multiple lines.
 */
internal fun computeTableColumnWidthsDp(cellLengths: List<List<Int>>): List<Int> {
    val colCount = cellLengths.maxOfOrNull { it.size } ?: return emptyList()
    if (colCount <= 0) return emptyList()
    val maxWeight = IntArray(colCount)
    for (row in cellLengths) {
        for (c in 0 until minOf(colCount, row.size)) {
            if (row[c] > maxWeight[c]) maxWeight[c] = row[c]
        }
    }
    return List(colCount) { idx ->
        val w = maxWeight[idx]
        when {
            w <= 4 -> 64
            w <= 8 -> 86
            w <= 16 -> 124
            w <= 28 -> 162
            else -> 204
        }
    }
}

/**
 * Zero-subcomposition, zero-IntrinsicSize wrapping GFM table:
 * vertical column grid lines are drawn via `drawBehind` in a single pass for 120Hz scroll smoothness.
 */
@Composable
private fun PocketMarkdownTable(
    content: String,
    node: ASTNode,
    typography: MarkdownTypography,
    resolvedAccent: Color = Color.Unspecified,
    bodyInkSpec: MarkdownBodyInkSpec? = null,
    cacheEnabled: Boolean = true,
) {
    val rows = remember(content, node) { extractMarkdownTableRows(node) }
    if (rows.isEmpty()) return

    val colCount = remember(rows) { rows.maxOf { it.cells.size } }
    val colWidthsDp: List<Dp> = remember(content, rows) {
        val lengths = rows.map { row ->
            row.cells.map { cell ->
                val raw = cell.getTextInNode(content).toString().trim()
                var weight = 0
                for (ch in raw) weight += if (ch.code > 127) 2 else 1
                weight
            }
        }
        computeTableColumnWidthsDp(lengths).map { it.dp }
    }
    val totalWidthDp = remember(colWidthsDp) { colWidthsDp.fold(0.dp) { acc, w -> acc + w } }

    val skinTokens = LocalUiSkinTokens.current
    val ink = LocalContentColor.current
    val borderCol = skinTokens.colors.divider
    val headerBg = skinTokens.colors.insetBg
    val altRowBg = skinTokens.colors.insetBg.copy(alpha = 0.45f)
    // Use RoundedCornerShape (Outline.Rounded) instead of ContinuousRoundedRectangle (Outline.Generic)
    // so very tall tables never lose descendant touch hit-testing, and key ScrollState per AST span
    // so multiple tables in one message always hold independent horizontal scroll state (ISS-250).
    val tableShape = RoundedCornerShape(10.dp)
    val hScroll = rememberSaveable(node.startOffset, node.endOffset, saver = ScrollState.Saver) {
        ScrollState(initial = 0)
    }
    val settings = annotatorSettings()
    val cellStyle: TextStyle = typography.table.copy(color = ink)

    Column(modifier = Modifier.fillMaxWidth().excludeMessageTuck().padding(vertical = 4.dp)) {
        Box(
            modifier = Modifier
                .clip(tableShape)
                .border(0.8.dp, borderCol, tableShape)
                .horizontalScroll(hScroll)
        ) {
            Column(
                modifier = Modifier
                    .width(totalWidthDp)
                    .drawBehind {
                        var x = 0f
                        val strokePx = 0.7.dp.toPx()
                        for (c in 0 until colWidthsDp.size - 1) {
                            x += colWidthsDp[c].toPx()
                            drawLine(
                                color = borderCol,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = strokePx
                            )
                        }
                    }
            ) {
                rows.forEachIndexed { rIdx, row ->
                    if (rIdx > 0) {
                        HorizontalDivider(thickness = 0.7.dp, color = borderCol)
                    }
                    val rowBg = when {
                        row.isHeader -> headerBg
                        rIdx % 2 == 0 -> altRowBg
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(rowBg),
                        verticalAlignment = Alignment.Top
                    ) {
                        for (c in 0 until colCount) {
                            val cellNode = row.cells.getOrNull(c)
                            val w = colWidthsDp.getOrElse(c) { 120.dp }
                            Box(
                                modifier = Modifier
                                    .width(w)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                contentAlignment = Alignment.TopStart
                            ) {
                                if (cellNode != null) {
                                    val activeCellStyle = if (row.isHeader) cellStyle.copy(fontWeight = FontWeight.SemiBold) else cellStyle
                                    val cellStyleSig = remember(
                                        ink,
                                        resolvedAccent,
                                        bodyInkSpec?.inlineCodeInk,
                                        bodyInkSpec?.inlineCodeBg,
                                        activeCellStyle.fontSize,
                                        activeCellStyle.fontWeight,
                                    ) {
                                        "tc:${ink.toArgb()}:${resolvedAccent.toArgb()}:${bodyInkSpec?.inlineCodeInk?.toArgb() ?: 0}:${bodyInkSpec?.inlineCodeBg?.toArgb() ?: 0}:${activeCellStyle.fontSize.value}:${activeCellStyle.fontWeight?.weight ?: 0}"
                                    }
                                    val annotated: AnnotatedString = remember(content, cellNode, settings, activeCellStyle, cellStyleSig, cacheEnabled) {
                                        val start = cellNode.startOffset.coerceIn(0, content.length)
                                        val end = cellNode.endOffset.coerceIn(start, content.length)
                                        val slice = content.substring(start, end)
                                        MarkdownAnnotatedStringCache.getOrBuild(
                                            slice = slice,
                                            styleSignature = cellStyleSig,
                                            cacheEnabled = cacheEnabled && isMarkdownAnnotatedCacheable(slice),
                                        ) {
                                            runCatching {
                                                trimAnnotatedString(
                                                    content.buildMarkdownAnnotatedString(
                                                        textNode = cellNode,
                                                        style = activeCellStyle,
                                                        annotatorSettings = settings
                                                    )
                                                )
                                            }.getOrElse {
                                                AnnotatedString(slice.trim())
                                            }
                                        }
                                    }
                                    Text(
                                        text = annotated,
                                        style = activeCellStyle,
                                        softWrap = true,
                                        maxLines = Int.MAX_VALUE
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hScroll.maxValue > 0) {
            Text(
                text = stringResource(R.string.chat_table_scroll_hint),
                fontSize = 10.sp,
                color = skinTokens.colors.inkSecondary,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 3.dp, end = 2.dp)
            )
        }
    }
}
