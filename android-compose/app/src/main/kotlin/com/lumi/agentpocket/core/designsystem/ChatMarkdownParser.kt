package com.lumi.agentpocket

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

private fun closesAtCjkBoundary(text: CharSequence, start: Int, end: Int, range: IntRange): Boolean =
    start > range.first && end <= range.last &&
        isCjkLetter(Character.codePointAt(text, end)) &&
        (text[start - 1] in "\"'`—–：:，、。！？；" || Character.getType(text[start - 1]) in closingPunctuation)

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
    val parser = MarkdownParser(chatMarkdownFlavour)
    val root = parser.buildMarkdownTreeFromString(content)
    val (tree, source) = if (isStreaming) healPartialMarkdownForStreaming(content, root, parser) else root to content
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
