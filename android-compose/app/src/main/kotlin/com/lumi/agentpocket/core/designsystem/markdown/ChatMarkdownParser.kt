package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.ASTNodeBuilder
import org.intellij.markdown.ast.LeafASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.html.isPunctuation
import org.intellij.markdown.html.isWhitespace
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.parser.sequentialparsers.DelimiterParser
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.TokensCache
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser

private val chatMarkdownFlavour = object : GFMFlavourDescriptor() {
    // Keep GFM's priority for code, links and images. Replace only its final emphasis pass.
    private val parsers = super.sequentialParserManager.getParserSequence().dropLast(1) +
        EmphasisLikeParser(
            CjkDelimiterParser(EmphStrongDelimiterParser()),
            CjkDelimiterParser(StrikeThroughDelimiterParser())
        )

    override val sequentialParserManager = object : SequentialParserManager() {
        override fun getParserSequence(): List<SequentialParser> = parsers
    }
}

private class CjkDelimiterParser(private val delegate: DelimiterParser) : DelimiterParser() {
    override fun scan(tokens: TokensCache, iterator: TokensCache.Iterator, delimiters: MutableList<Info>): Int {
        val steps = delegate.scan(tokens, iterator, delimiters)
        if (steps == 0 || iterator.firstChar == '_') return steps

        val last = tokens.Iterator(iterator.index + steps - 1)
        val text = tokens.originalText
        val range = tokens.originalTextRange
        val opens = opensAtCjkBoundary(text, iterator.start, last.end, range)
        val closes = closesAtCjkBoundary(text, iterator.start, last.end, range)
        if (opens || closes) {
            for (index in delimiters.size - steps until delimiters.size) {
                if (opens) delimiters[index].canOpen = true
                if (closes) delimiters[index].canClose = true
            }
        }
        return steps
    }

    override fun process(
        tokens: TokensCache,
        iterator: TokensCache.Iterator,
        delimiters: MutableList<Info>,
        result: SequentialParser.ParsingResultBuilder
    ) = delegate.process(tokens, iterator, delimiters, result)
}

private fun opensAtCjkBoundary(text: CharSequence, start: Int, end: Int, range: IntRange): Boolean =
    start > range.first && end <= range.last &&
        isCjkLetter(Character.codePointBefore(text, start)) &&
        (text[end] in "\"'`—–" || Character.getType(text[end]) in openingPunctuation)

private fun closesAtCjkBoundary(text: CharSequence, start: Int, end: Int, range: IntRange): Boolean {
    if (start <= range.first || end > range.last) return false
    val punctuation = text[start - 1]
    if (punctuation !in "\"'`—–：:，、。！？；" && Character.getType(punctuation) !in closingPunctuation) return false

    val next = Character.codePointAt(text, end)
    if (isCjkLetter(next)) return true
    if (!Character.isLetterOrDigit(next)) return false

    // A Chinese label may end in punctuation immediately before a number or product name.
    return punctuation in "：，、。！？；" ||
        (start - 1 > range.first && isCjkLetter(Character.codePointBefore(text, start - 1)))
}

private val openingPunctuation = setOf(Character.START_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt())
private val closingPunctuation = setOf(Character.END_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt())

private fun isCjkLetter(codePoint: Int): Boolean {
    if (codePoint < 128 || !Character.isLetter(codePoint)) return false
    return when (Character.UnicodeScript.of(codePoint)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO -> true
        else -> false
    }
}

internal fun parseChatMarkdown(content: String, isStreaming: Boolean = false): State.Success {
    val (tree, source) = PerformanceDiagnosticsRecorder.measureWork("markdown.parse") {
        val parser = MarkdownParser(chatMarkdownFlavour)
        val root = parser.buildMarkdownTreeFromString(content)
        if (isStreaming) healPartialMarkdownForStreaming(content, root, parser) else root to content
    }
    return State.Success(
        node = tree,
        content = source,
        linksLookedUp = true,
        referenceLinkHandler = ReferenceLinkHandlerImpl()
    )
}

internal fun streamingMarkdownFallback(source: String): String {
    for (index in source.indices) {
        val marker = source[index]
        if (index > 0 && source[index - 1] == '\\') continue
        if (marker == '*' || marker == '`' ||
            (marker == '~' && index == source.lastIndex) ||
            ((marker == '_' || marker == '~') && source.getOrNull(index + 1) == marker)
        ) return source.substring(0, index)
    }
    return source
}

/**
 * Fenced code already extends to EOF in GFM. Only the last active inline container can receive
 * provisional closing markers. Keep earlier blocks and their source offsets from the first parse.
 */
private fun healPartialMarkdownForStreaming(
    source: String,
    root: ASTNode,
    parser: MarkdownParser
): Pair<ASTNode, String> {
    var textEnd = source.length
    while (textEnd > 0 && source[textEnd - 1].isWhitespace()) textEnd--
    val ancestors = mutableListOf<Pair<ASTNode, Int>>()
    var tail = root
    while (tail.type !in inlineContainers && !isPendingStarBlock(source, tail)) {
        val index = tail.children.indexOfLast {
            it.type != MarkdownTokenTypes.EOL && it.type != MarkdownTokenTypes.WHITE_SPACE
        }
        if (index < 0) return root to source
        val last = tail.children[index]
        if (last.endOffset < textEnd) return root to source
        ancestors.add(tail to index)
        tail = last
    }
    val healed = if (tail.type in inlineContainers) {
        completeStreamingInline(source, tail, textEnd) ?: return root to source
    } else {
        source.substring(0, tail.startOffset)
    }

    val builder = ASTNodeBuilder(healed)
    val delta = healed.length - source.length
    val inlineEnd = tail.endOffset + delta
    var updated = if (inlineEnd == tail.startOffset) {
        builder.createCompositeNode(
            MarkdownElementTypes.PARAGRAPH,
            listOf(LeafASTNode(MarkdownTokenTypes.TEXT, tail.startOffset, tail.startOffset))
        )
    } else {
        parser.parseInline(tail.type, healed, tail.startOffset, inlineEnd)
    }
    for ((parent, index) in ancestors.asReversed()) {
        val trailingWhitespace = parent.children.drop(index + 1).map {
            LeafASTNode(it.type, it.startOffset + delta, it.endOffset + delta)
        }
        updated = builder.createCompositeNode(parent.type, parent.children.take(index) + updated + trailingWhitespace)
    }
    return updated to healed
}

private val inlineContainers = setOf(MarkdownElementTypes.PARAGRAPH, MarkdownTokenTypes.ATX_CONTENT, GFMTokenTypes.CELL)

// A bare * or *** at EOF can still become inline emphasis in the next chunk.
private fun isPendingStarBlock(source: String, node: ASTNode): Boolean =
    (node.type == MarkdownElementTypes.UNORDERED_LIST || node.type == MarkdownTokenTypes.HORIZONTAL_RULE) &&
        node.endOffset == source.length &&
        (node.startOffset until node.endOffset).all { source[it] == '*' }

private fun completeStreamingInline(source: String, tail: ASTNode, textEnd: Int): String? {
    val openers = ArrayDeque<String>()
    val children = tail.children
    var index = 0
    var insertion = textEnd
    while (index < children.size) {
        val child = children[index++]
        if (child.type != MarkdownTokenTypes.EMPH &&
            child.type != GFMTokenTypes.TILDE && child.type != MarkdownTokenTypes.BACKTICK
        ) continue

        val start = child.startOffset
        val marker = source[start]
        var end = child.endOffset
        while (index < children.size && children[index].type == child.type &&
            children[index].startOffset == end && source[end] == marker
        ) {
            end = children[index++].endOffset
        }
        if (end == textEnd) {
            // A newly arrived delimiter has no payload yet. An earlier unmatched opener can
            // still use it as a closer once the rest of the delimiter run arrives.
            insertion = start
            while (insertion > tail.startOffset && source[insertion - 1].isWhitespace()) insertion--
            break
        }
        if (marker == '`') {
            openers.addFirst(source.substring(start, end))
            break
        }
        if (marker == '~' && end - start != 2) continue
        val previous = if (start > tail.startOffset) source[start - 1] else '\u0000'
        val next = source[end]
        val leftFlanking = !isWhitespace(next) &&
            (!isPunctuation(next) || isWhitespace(previous) || isPunctuation(previous))
        val canOpen = if (marker == '_') {
            leftFlanking && (!previous.isLetterOrDigit() || isPunctuation(previous))
        } else {
            leftFlanking || opensAtCjkBoundary(source, start, end, tail.startOffset until textEnd)
        }
        if (canOpen) openers.addFirst(source.substring(start, end))
    }
    if (openers.isEmpty() && insertion == textEnd) return null
    return buildString {
        append(source, 0, insertion)
        for (opener in openers) append(opener)
        append(source, textEnd, source.length)
    }
}

internal const val MARKDOWN_BLOCK_SPLIT_THRESHOLD = 650
private const val MARKDOWN_BLOCK_TARGET_MERGE_CHARS = 350
private const val MARKDOWN_BLOCK_MAX_MERGE_CHARS = 650

internal enum class MarkdownBlockKind {
    PARAGRAPH_GROUP,
    HEADING,
    CODE_FENCE,
    TABLE,
    LIST,
    BLOCK_QUOTE,
    THEMATIC_BREAK,
    MIXED,
}

@Immutable
internal data class MarkdownRenderBlock(
    val index: Int,
    val kind: MarkdownBlockKind,
    val markdown: String,
    val sourceStartOffset: Int,
    val sourceEndOffset: Int,
)

private data class CachedMarkdownBlockSplit(
    val source: String,
    val blocks: List<MarkdownRenderBlock>,
)

internal const val MARKDOWN_BLOCK_SPLIT_CACHE_MAX_ENTRIES = 160
internal const val MARKDOWN_BLOCK_SPLIT_CACHE_MAX_BYTES = 4L * 1024L * 1024L

/**
 * Pure-JVM & Android thread-safe dual-bounded LRU cache enforcing BOTH max entry count
 * and estimated heap byte weight so a few giant code blocks cannot silently bloat memory.
 */
internal class WeightedLruCache<K : Any, V : Any>(
    private val maxEntries: Int,
    private val maxWeightBytes: Long,
    private val weightOf: (V) -> Long,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1" }
        require(maxWeightBytes >= 1L) { "maxWeightBytes must be >= 1" }
    }

    private data class WeightedEntry<V>(
        val value: V,
        val weightBytes: Long,
    )

    private val map = LinkedHashMap<K, WeightedEntry<V>>(minOf(maxEntries, 64), 0.75f, true)
    private var totalWeightBytes: Long = 0L

    @Synchronized
    fun get(key: K): V? = map[key]?.value

    @Synchronized
    fun put(key: K, value: V): Boolean {
        val weight = weightOf(value).coerceAtLeast(1L)
        val previous = map.remove(key)
        if (previous != null) {
            totalWeightBytes = (totalWeightBytes - previous.weightBytes).coerceAtLeast(0L)
        }
        if (weight > maxWeightBytes) {
            // Single entry exceeds entire byte budget: skip caching instead of thrashing existing entries.
            return false
        }
        map[key] = WeightedEntry(value, weight)
        totalWeightBytes += weight
        evictToLimits(maxEntries, maxWeightBytes)
        return true
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun weightBytes(): Long = totalWeightBytes

    @Synchronized
    fun trimToHalf() {
        evictToLimits(targetMaxEntries = map.size / 2, targetMaxBytes = totalWeightBytes / 2L)
    }

    @Synchronized
    fun clear() {
        map.clear()
        totalWeightBytes = 0L
    }

    private fun evictToLimits(targetMaxEntries: Int, targetMaxBytes: Long) {
        val iter = map.entries.iterator()
        while (iter.hasNext() && (map.size > targetMaxEntries || totalWeightBytes > targetMaxBytes)) {
            val eldest = iter.next()
            iter.remove()
            totalWeightBytes = (totalWeightBytes - eldest.value.weightBytes).coerceAtLeast(0L)
        }
        if (map.isEmpty()) totalWeightBytes = 0L
    }
}

/**
 * Pure-JVM & Android thread-safe byte/entry-bounded LRU cache for [splitMarkdownIntoRenderBlocks]
 * so scrolling long completed replies never re-scans or re-splits Markdown blocks on the main thread.
 */
internal object MarkdownBlockSplitCache {
    private val cache = WeightedLruCache<String, CachedMarkdownBlockSplit>(
        maxEntries = MARKDOWN_BLOCK_SPLIT_CACHE_MAX_ENTRIES,
        maxWeightBytes = MARKDOWN_BLOCK_SPLIT_CACHE_MAX_BYTES,
        weightOf = { entry -> estimateEntryBytes(entry.source, entry.blocks) },
    )

    internal fun estimateEntryBytes(source: String, blocks: List<MarkdownRenderBlock>): Long {
        var blockChars = 0L
        for (block in blocks) {
            blockChars += block.markdown.length.toLong()
        }
        return 256L + (source.length.toLong() + blockChars) * 2L + blocks.size.toLong() * 64L
    }

    private fun keyOf(markdown: String): String =
        "${markdown.length}:${markdown.hashCode()}:${markdown.take(24)}:${markdown.takeLast(16)}"

    fun get(markdown: String): List<MarkdownRenderBlock>? {
        val hit = cache.get(keyOf(markdown))
        return if (hit != null && hit.source == markdown) hit.blocks else null
    }

    fun put(markdown: String, blocks: List<MarkdownRenderBlock>) {
        cache.put(keyOf(markdown), CachedMarkdownBlockSplit(markdown, blocks))
    }

    fun size(): Int = cache.size()

    fun weightBytes(): Long = cache.weightBytes()

    fun trimToHalf() {
        cache.trimToHalf()
    }

    fun clear() {
        cache.clear()
    }
}

private data class MarkdownLineSpan(
    val start: Int,
    val end: Int,
    val firstNonWs: Int,
    val leadSpaces: Int,
    val startsWithTab: Boolean,
    val isBlank: Boolean,
)

private data class RawMarkdownBlock(
    val kind: MarkdownBlockKind,
    val start: Int,
    val end: Int,
    val isPlainProse: Boolean = false,
    val isPlainAtxHeading: Boolean = false,
)

/**
 * Deterministically splits long completed Markdown (> [MARKDOWN_BLOCK_SPLIT_THRESHOLD] chars) into
 * logical top-level render blocks (code fences, headings, tables, lists, blockquotes, and merged
 * ~350–650 char paragraph chunks) while keeping exact [MarkdownRenderBlock.sourceStartOffset] values
 * for reading-position markers and safely preserving documents with reference link definitions.
 */
internal fun splitMarkdownIntoRenderBlocks(markdown: String): List<MarkdownRenderBlock> {
    if (markdown.length <= MARKDOWN_BLOCK_SPLIT_THRESHOLD || !markdown.contains('\n')) {
        return listOf(
            MarkdownRenderBlock(
                index = 0,
                kind = MarkdownBlockKind.MIXED,
                markdown = markdown,
                sourceStartOffset = 0,
                sourceEndOffset = markdown.length,
            )
        )
    }
    MarkdownBlockSplitCache.get(markdown)?.let { return it }

    val lines = scanMarkdownLineSpans(markdown)
    if (lines.isEmpty()) {
        val single = listOf(MarkdownRenderBlock(0, MarkdownBlockKind.MIXED, markdown, 0, markdown.length))
        MarkdownBlockSplitCache.put(markdown, single)
        return single
    }

    val rawBlocks = ArrayList<RawMarkdownBlock>(16)
    var i = 0
    val lineCount = lines.size
    while (i < lineCount) {
        val line = lines[i]
        if (line.isBlank) {
            i++
            continue
        }

        // Any top-level reference definition can be referenced from any block; keep document intact.
        if (line.leadSpaces <= 3 && !line.startsWithTab && isBlockReferenceDef(markdown, line)) {
            val single = listOf(MarkdownRenderBlock(0, MarkdownBlockKind.MIXED, markdown, 0, markdown.length))
            MarkdownBlockSplitCache.put(markdown, single)
            return single
        }

        // 1. Fenced code block
        if (line.leadSpaces <= 3 && !line.startsWithTab) {
            val fenceLen = blockOpeningFenceLength(markdown, line)
            if (fenceLen >= 3) {
                val fenceChar = markdown[line.firstNonWs]
                val blockStart = line.start
                var blockEnd = line.end
                i++
                while (i < lineCount) {
                    val cur = lines[i]
                    blockEnd = cur.end
                    i++
                    if (!cur.isBlank && cur.leadSpaces <= 3 && !cur.startsWithTab &&
                        isBlockClosingFence(markdown, cur, fenceChar, fenceLen)
                    ) {
                        break
                    }
                }
                rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.CODE_FENCE, blockStart, blockEnd))
                continue
            }
        }

        // 2. ATX heading
        if (line.leadSpaces <= 3 && !line.startsWithTab && isBlockAtxHeading(markdown, line)) {
            val slice = markdown.substring(line.start, line.end)
            val heading = extractAtxHeadingBlock(slice)
            val isPlainHeading = heading != null && !hasInlineMarkdownSyntax(heading.second)
            rawBlocks.add(
                RawMarkdownBlock(
                    kind = MarkdownBlockKind.HEADING,
                    start = line.start,
                    end = line.end,
                    isPlainAtxHeading = isPlainHeading,
                )
            )
            i++
            continue
        }

        // 3. Thematic break
        if (line.leadSpaces <= 3 && !line.startsWithTab && isBlockThematicBreak(markdown, line)) {
            rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.THEMATIC_BREAK, line.start, line.end))
            i++
            continue
        }

        // 4. GFM table
        if (line.leadSpaces <= 3 && !line.startsWithTab &&
            lineHasPipe(markdown, line) &&
            i + 1 < lineCount &&
            isBlockTableDelimiterRow(markdown, lines[i + 1])
        ) {
            val blockStart = line.start
            var blockEnd = lines[i + 1].end
            i += 2
            while (i < lineCount) {
                val cur = lines[i]
                if (cur.isBlank) break
                if (cur.leadSpaces <= 3 && !cur.startsWithTab && (
                        blockOpeningFenceLength(markdown, cur) >= 3 ||
                            isBlockAtxHeading(markdown, cur) ||
                            markdown[cur.firstNonWs] == '>' ||
                            isBlockThematicBreak(markdown, cur) ||
                            blockListItemKind(markdown, cur) != 0
                        )
                ) {
                    break
                }
                if (!lineHasPipe(markdown, cur)) break
                blockEnd = cur.end
                i++
            }
            rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.TABLE, blockStart, blockEnd))
            continue
        }

        // 5. Block quote
        if (line.leadSpaces <= 3 && !line.startsWithTab && markdown[line.firstNonWs] == '>') {
            val blockStart = line.start
            var blockEnd = line.end
            i++
            while (i < lineCount) {
                val cur = lines[i]
                if (cur.isBlank) break
                if (cur.leadSpaces <= 3 && !cur.startsWithTab && markdown[cur.firstNonWs] != '>' && (
                        blockOpeningFenceLength(markdown, cur) >= 3 ||
                            isBlockAtxHeading(markdown, cur) ||
                            isBlockThematicBreak(markdown, cur) ||
                            blockListItemKind(markdown, cur) != 0
                        )
                ) {
                    break
                }
                blockEnd = cur.end
                i++
            }
            rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.BLOCK_QUOTE, blockStart, blockEnd))
            continue
        }

        // 6. List (ordered / unordered, preserving loose lists & nested indented fences)
        val startListKind = if (line.leadSpaces <= 3 && !line.startsWithTab) blockListItemKind(markdown, line) else 0
        if (startListKind != 0) {
            val blockStart = line.start
            var blockEnd = line.end
            var nestedFenceChar: Char? = null
            var nestedFenceLen = 0
            i++
            while (i < lineCount) {
                val cur = lines[i]
                val openNested = nestedFenceChar
                if (openNested != null) {
                    blockEnd = cur.end
                    i++
                    if (!cur.isBlank && isBlockClosingFence(markdown, cur, openNested, nestedFenceLen)) {
                        nestedFenceChar = null
                        nestedFenceLen = 0
                    }
                    continue
                }
                if (cur.isBlank) {
                    var look = i + 1
                    while (look < lineCount && lines[look].isBlank) look++
                    if (look >= lineCount) break
                    val next = lines[look]
                    val continuesList = next.leadSpaces >= 2 ||
                        next.startsWithTab ||
                        (next.leadSpaces <= 3 && blockListItemKind(markdown, next) == startListKind)
                    if (!continuesList) break
                    i = look
                    continue
                }
                if (cur.leadSpaces <= 3 && !cur.startsWithTab) {
                    val curKind = blockListItemKind(markdown, cur)
                    if (curKind != 0 && curKind != startListKind && cur.leadSpaces == 0) break
                    if (blockOpeningFenceLength(markdown, cur) >= 3 && cur.leadSpaces < 2) break
                    if (isBlockAtxHeading(markdown, cur) || isBlockThematicBreak(markdown, cur) || markdown[cur.firstNonWs] == '>') {
                        break
                    }
                }
                val indentedFenceLen = if (cur.leadSpaces >= 2 || cur.startsWithTab) blockOpeningFenceLength(markdown, cur) else 0
                if (indentedFenceLen >= 3) {
                    nestedFenceChar = markdown[cur.firstNonWs]
                    nestedFenceLen = indentedFenceLen
                }
                blockEnd = cur.end
                i++
            }
            rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.LIST, blockStart, blockEnd))
            continue
        }

        // 7. Indented code block
        if (line.leadSpaces >= 4 || line.startsWithTab) {
            val blockStart = line.start
            var blockEnd = line.end
            i++
            while (i < lineCount) {
                val cur = lines[i]
                if (cur.isBlank) {
                    var look = i + 1
                    while (look < lineCount && lines[look].isBlank) look++
                    if (look < lineCount && (lines[look].leadSpaces >= 4 || lines[look].startsWithTab)) {
                        i = look
                        continue
                    }
                    break
                }
                if (cur.leadSpaces < 4 && !cur.startsWithTab) break
                blockEnd = cur.end
                i++
            }
            rawBlocks.add(RawMarkdownBlock(MarkdownBlockKind.MIXED, blockStart, blockEnd))
            continue
        }

        // 8. Paragraph (or Setext heading)
        val blockStart = line.start
        var blockEnd = line.end
        var kind = MarkdownBlockKind.PARAGRAPH_GROUP
        i++
        while (i < lineCount) {
            val cur = lines[i]
            if (cur.isBlank) break
            if (cur.leadSpaces <= 3 && !cur.startsWithTab) {
                if (isBlockSetextUnderline(markdown, cur)) {
                    blockEnd = cur.end
                    kind = MarkdownBlockKind.MIXED
                    i++
                    break
                }
                if (isBlockReferenceDef(markdown, cur)) {
                    val single = listOf(MarkdownRenderBlock(0, MarkdownBlockKind.MIXED, markdown, 0, markdown.length))
                    MarkdownBlockSplitCache.put(markdown, single)
                    return single
                }
                if (blockOpeningFenceLength(markdown, cur) >= 3 ||
                    isBlockAtxHeading(markdown, cur) ||
                    markdown[cur.firstNonWs] == '>' ||
                    isBlockThematicBreak(markdown, cur) ||
                    blockListItemKind(markdown, cur) != 0 ||
                    (lineHasPipe(markdown, cur) && i + 1 < lineCount && isBlockTableDelimiterRow(markdown, lines[i + 1]))
                ) {
                    break
                }
            }
            blockEnd = cur.end
            i++
        }
        val isPlain = kind == MarkdownBlockKind.PARAGRAPH_GROUP &&
            !hasMarkdownSyntax(markdown.substring(blockStart, blockEnd), isStreaming = false)
        rawBlocks.add(RawMarkdownBlock(kind, blockStart, blockEnd, isPlainProse = isPlain))
    }

    if (rawBlocks.size <= 1) {
        val single = listOf(MarkdownRenderBlock(0, MarkdownBlockKind.MIXED, markdown, 0, markdown.length))
        MarkdownBlockSplitCache.put(markdown, single)
        return single
    }

    val merged = mergeSmallRenderBlocks(markdown, rawBlocks)
    MarkdownBlockSplitCache.put(markdown, merged)
    return merged
}

private fun mergeSmallRenderBlocks(
    markdown: String,
    rawBlocks: List<RawMarkdownBlock>,
): List<MarkdownRenderBlock> {
    val result = ArrayList<MarkdownRenderBlock>(rawBlocks.size)
    var cur = rawBlocks[0]

    fun isStandaloneFastOrHeavy(block: RawMarkdownBlock): Boolean = when (block.kind) {
        MarkdownBlockKind.CODE_FENCE,
        MarkdownBlockKind.TABLE,
        MarkdownBlockKind.THEMATIC_BREAK,
        MarkdownBlockKind.LIST -> true
        MarkdownBlockKind.HEADING -> block.isPlainAtxHeading
        else -> false
    }

    for (idx in 1 until rawBlocks.size) {
        val next = rawBlocks[idx]
        val combinedLen = next.end - cur.start
        val curLen = cur.end - cur.start
        val nextLen = next.end - next.start

        val canMergeSameParagraphType = cur.kind == MarkdownBlockKind.PARAGRAPH_GROUP &&
            next.kind == MarkdownBlockKind.PARAGRAPH_GROUP &&
            cur.isPlainProse == next.isPlainProse &&
            combinedLen <= MARKDOWN_BLOCK_MAX_MERGE_CHARS

        val canMergeSmallRichBlocks = !isStandaloneFastOrHeavy(cur) &&
            !isStandaloneFastOrHeavy(next) &&
            !cur.isPlainProse &&
            !next.isPlainProse &&
            combinedLen <= MARKDOWN_BLOCK_MAX_MERGE_CHARS &&
            (curLen < MARKDOWN_BLOCK_TARGET_MERGE_CHARS || nextLen < 220) &&
            !(next.kind == MarkdownBlockKind.HEADING && curLen >= 220)

        if (canMergeSameParagraphType) {
            cur = cur.copy(end = next.end)
        } else if (canMergeSmallRichBlocks) {
            cur = RawMarkdownBlock(
                kind = MarkdownBlockKind.MIXED,
                start = cur.start,
                end = next.end,
                isPlainProse = false,
                isPlainAtxHeading = false,
            )
        } else {
            result.add(
                MarkdownRenderBlock(
                    index = result.size,
                    kind = cur.kind,
                    markdown = markdown.substring(cur.start, cur.end),
                    sourceStartOffset = cur.start,
                    sourceEndOffset = cur.end,
                )
            )
            cur = next
        }
    }
    result.add(
        MarkdownRenderBlock(
            index = result.size,
            kind = cur.kind,
            markdown = markdown.substring(cur.start, cur.end),
            sourceStartOffset = cur.start,
            sourceEndOffset = cur.end,
        )
    )
    return result
}

internal fun extractAtxHeadingBlock(markdown: String): Pair<Int, String>? {
    if (markdown.contains('\n')) return null
    val len = markdown.length
    var i = 0
    var spaces = 0
    while (i < len && markdown[i] == ' ' && spaces < 3) {
        i++
        spaces++
    }
    var level = 0
    while (i < len && markdown[i] == '#' && level < 6) {
        i++
        level++
    }
    if (level == 0) return null
    if (i < len && markdown[i] != ' ' && markdown[i] != '\t') return null
    while (i < len && (markdown[i] == ' ' || markdown[i] == '\t')) i++
    var end = len
    while (end > i && (markdown[end - 1] == ' ' || markdown[end - 1] == '\t' || markdown[end - 1] == '\r')) end--
    var hashEnd = end
    while (hashEnd > i && markdown[hashEnd - 1] == '#') hashEnd--
    if (hashEnd < end && (hashEnd == i || markdown[hashEnd - 1] == ' ' || markdown[hashEnd - 1] == '\t')) {
        end = hashEnd
        while (end > i && (markdown[end - 1] == ' ' || markdown[end - 1] == '\t')) end--
    }
    val title = markdown.substring(i, end)
    return if (title.isEmpty()) null else (level to title)
}

internal fun hasInlineMarkdownSyntax(text: String): Boolean {
    val len = text.length
    var i = 0
    while (i < len) {
        when (val c = text[i]) {
            '`', '*', '_', '~', '[', ']', '\\', '<' -> return true
            'h', 'H' -> {
                if (text.regionMatches(i, "http://", 0, 7, ignoreCase = true) ||
                    text.regionMatches(i, "https://", 0, 8, ignoreCase = true)
                ) return true
            }
        }
        i++
    }
    return false
}

private fun scanMarkdownLineSpans(source: String): List<MarkdownLineSpan> {
    val len = source.length
    val spans = ArrayList<MarkdownLineSpan>((len / 48).coerceIn(8, 256))
    var pos = 0
    while (pos < len) {
        val start = pos
        val nl = source.indexOf('\n', pos)
        val rawEnd = if (nl >= 0) nl else len
        pos = if (nl >= 0) nl + 1 else len
        val end = if (rawEnd > start && source[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd
        var leadSpaces = 0
        var idx = start
        while (idx < end && source[idx] == ' ') {
            leadSpaces++
            idx++
        }
        val startsWithTab = idx < end && source[idx] == '\t'
        var firstNonWs = idx
        while (firstNonWs < end && (source[firstNonWs] == ' ' || source[firstNonWs] == '\t')) {
            firstNonWs++
        }
        spans.add(
            MarkdownLineSpan(
                start = start,
                end = end,
                firstNonWs = firstNonWs,
                leadSpaces = leadSpaces,
                startsWithTab = startsWithTab,
                isBlank = firstNonWs >= end,
            )
        )
    }
    return spans
}

private fun blockOpeningFenceLength(source: String, line: MarkdownLineSpan): Int {
    val start = line.firstNonWs
    val end = line.end
    if (start + 2 >= end) return 0
    val fenceChar = source[start]
    if (fenceChar != '`' && fenceChar != '~') return 0
    var i = start
    while (i < end && source[i] == fenceChar) i++
    val count = i - start
    if (count < 3) return 0
    if (fenceChar == '`') {
        for (j in i until end) if (source[j] == '`') return 0
    }
    return count
}

private fun isBlockClosingFence(source: String, line: MarkdownLineSpan, fenceChar: Char, minLen: Int): Boolean {
    var i = line.firstNonWs
    val end = line.end
    while (i < end && source[i] == fenceChar) i++
    if (i - line.firstNonWs < minLen) return false
    while (i < end) {
        val c = source[i]
        if (c != ' ' && c != '\t') return false
        i++
    }
    return true
}

private fun isBlockReferenceDef(source: String, line: MarkdownLineSpan): Boolean {
    val start = line.firstNonWs
    val end = line.end
    if (start >= end || source[start] != '[') return false
    var i = start + 1
    while (i < end && source[i] != ']' && source[i] != '[') i++
    return i > start + 1 && i + 1 < end && source[i] == ']' && source[i + 1] == ':'
}

private fun isBlockAtxHeading(source: String, line: MarkdownLineSpan): Boolean {
    var i = line.firstNonWs
    val end = line.end
    if (i >= end || source[i] != '#') return false
    var hashes = 0
    while (i < end && source[i] == '#' && hashes <= 6) {
        i++
        hashes++
    }
    if (hashes !in 1..6) return false
    return i >= end || source[i] == ' ' || source[i] == '\t'
}

private fun isBlockThematicBreak(source: String, line: MarkdownLineSpan): Boolean {
    val start = line.firstNonWs
    val end = line.end
    if (start >= end) return false
    val marker = source[start]
    if (marker != '-' && marker != '*' && marker != '_') return false
    var count = 0
    for (i in start until end) {
        val c = source[i]
        when {
            c == marker -> count++
            c == ' ' || c == '\t' -> Unit
            else -> return false
        }
    }
    return count >= 3
}

private fun isBlockSetextUnderline(source: String, line: MarkdownLineSpan): Boolean {
    val start = line.firstNonWs
    val end = line.end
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

private fun lineHasPipe(source: String, line: MarkdownLineSpan): Boolean {
    for (i in line.firstNonWs until line.end) {
        if (source[i] == '|') return true
    }
    return false
}

private fun isBlockTableDelimiterRow(source: String, line: MarkdownLineSpan): Boolean {
    if (line.isBlank || line.leadSpaces > 3 || line.startsWithTab) return false
    var sawDash = false
    var sawPipe = false
    for (i in line.firstNonWs until line.end) {
        when (source[i]) {
            '-' -> sawDash = true
            '|' -> sawPipe = true
            ':', ' ', '\t' -> Unit
            else -> return false
        }
    }
    return sawDash && sawPipe
}

/** Returns 0 = not a list item, 1 = unordered, 2 = ordered. */
private fun blockListItemKind(source: String, line: MarkdownLineSpan): Int {
    val start = line.firstNonWs
    val end = line.end
    if (start >= end) return 0
    val c = source[start]
    if ((c == '-' || c == '*' || c == '+') && start + 1 < end && (source[start + 1] == ' ' || source[start + 1] == '\t')) {
        return 1
    }
    if (c in '0'..'9') {
        var i = start + 1
        while (i < end && i - start < 9 && source[i] in '0'..'9') i++
        if (i + 1 < end && (source[i] == '.' || source[i] == ')') && (source[i + 1] == ' ' || source[i + 1] == '\t')) {
            return 2
        }
    }
    return 0
}
