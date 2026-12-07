package com.lumi.agentpocket

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnnotator
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownParserTest {
    private val annotator = DefaultAnnotatorSettings(TextLinkStyles(), SpanStyle(), markdownAnnotator())

    @Test
    fun chineseLabelEndingInPunctuationRendersBoldBeforeResultsWithoutSpaces() {
        for (tail in listOf("42 项 Android 定向测试、3 项查询工具测试全部通过。", "OK", "４２ 项")) {
            for (streaming in listOf(false, true)) {
                val source = "**验证结果：**$tail"
                val parsed = parseChatMarkdown(source, isStreaming = streaming)
                val result = annotate(parsed)
                assertEquals(source, parsed.content)
                assertEquals("验证结果：$tail", result.text)
                val bold = result.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
                assertEquals("验证结果：", result.text.substring(bold.start, bold.end))
            }
        }
        val asciiColon = annotate(parseChatMarkdown("**验证结果:**OK"))
        assertEquals("验证结果:OK", asciiColon.text)
        val label = asciiColon.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("验证结果:", asciiColon.text.substring(label.start, label.end))
        assertEquals("**key:**value", annotate(parseChatMarkdown("**key:**value")).text)
        assertEquals(" **验证结果：**42 ", annotate(parseChatMarkdown("`**验证结果：**42`")).text)
    }

    @Test
    fun screenshotSentenceRendersTheWholePhraseInBold() {
        val phrase = "“聊天中随时抓灵感”和“右缘的跳上一条 / 目录 / 跳到底部”放到同一个抽象层面去看，一下就摸到移动端涌现式交互"
        val before = "你这个洞察太准了——把"
        val after = "的真正钥匙了。"
        val result = annotate(parseChatMarkdown("$before**$phrase**$after"))

        assertEquals(before + phrase + after, result.text)
        val bold = result.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals(phrase, result.text.substring(bold.start, bold.end))
    }

    @Test
    fun cjkPunctuationKeepsAllThreeEmphasisStylesAndVerbatimText() {
        val cases = listOf(
            Triple("把", "“原话”", "的意思"),
            Triple("在", "「这里」", "里"),
            Triple("对", "（这一项）", "做检查"),
            Triple("把", "《这本书》", "读完"),
            Triple("写", "——这里有提示——", "接下去"),
            Triple("是 ", "容器（Layout）与控件（Component）", "，每"),
            Triple("中", "文", "——后文"),
            Triple("𠮷", "『旁白』", "字")
        )
        for ((before, phrase, after) in cases) {
            for (marker in listOf("**", "*", "~~")) {
                val source = "$before$marker$phrase$marker$after"
                assertTrue(source, hasMarkdownSyntax(source))
                val result = annotate(parseChatMarkdown(source))
                assertEquals(source, before + phrase + after, result.text)
                val spans = result.spanStyles.filter {
                    when (marker) {
                        "**" -> it.item.fontWeight == FontWeight.Bold
                        "*" -> it.item.fontStyle == FontStyle.Italic
                        else -> it.item.textDecoration == TextDecoration.LineThrough
                    }
                }
                assertEquals(source, listOf(phrase), spans.map { result.text.substring(it.start, it.end) })
            }
        }
    }

    @Test
    fun nestedInlineFormatsRetainCopyableTextAndClickableLinkDestination() {
        val source = "**粗体含`行内代码`和*斜体*与[链接](https://a.b)** / ***粗斜体*** / **冒号：斜杠 / 符号＋**"
        val parsed = parseChatMarkdown(source)
        val result = annotate(parsed)

        assertEquals(source, parsed.content)
        assertEquals("粗体含 行内代码 和斜体与链接 / 粗斜体 / 冒号：斜杠 / 符号＋", result.text)
        assertEquals(1, descendants(parsed.node, MarkdownElementTypes.CODE_SPAN).size)
        val italics = result.spanStyles.filter { it.item.fontStyle == FontStyle.Italic }
        assertEquals(listOf("斜体", "粗斜体"), italics.map { result.text.substring(it.start, it.end) })
        val bold = result.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
        assertEquals(
            listOf("粗体含 行内代码 和斜体与链接", "粗斜体", "冒号：斜杠 / 符号＋"),
            bold.map { result.text.substring(it.start, it.end) }
        )
        val link = result.getLinkAnnotations(0, result.length).single()
        assertEquals("https://a.b", (link.item as LinkAnnotation.Url).url)
        assertEquals("链接", result.text.substring(link.start, link.end))
    }

    @Test
    fun nestedListsAndQuotesUseTheSameParserAsTopLevelText() {
        val source = "- 外层\n  1. 把**《内层》**读完\n\n> - 引用列表\n>   1. 在**「引用」**里用`代码`"
        val parsed = parseChatMarkdown(source)
        val list = parsed.node.children.first { it.type == MarkdownElementTypes.UNORDERED_LIST }
        val item = list.children.single { it.type == MarkdownElementTypes.LIST_ITEM }
        val nested = item.children.single { it.type == MarkdownElementTypes.ORDERED_LIST }
        assertEquals("把《内层》读完", annotate(parsed, nested).text)
        assertEquals(1, descendants(nested, MarkdownElementTypes.STRONG).size)

        val quote = parsed.node.children.single { it.type == MarkdownElementTypes.BLOCK_QUOTE }
        val quoteList = descendants(quote, MarkdownElementTypes.UNORDERED_LIST).single()
        val quoteNested = descendants(quoteList, MarkdownElementTypes.ORDERED_LIST).single()
        assertEquals("在「引用」里用 代码 ", annotate(parsed, quoteNested).text)
        assertEquals(1, descendants(quoteNested, MarkdownElementTypes.STRONG).size)
        assertEquals(1, descendants(quoteNested, MarkdownElementTypes.CODE_SPAN).size)
    }

    @Test
    fun codeAndEscapesKeepLiteralMarkers() {
        val code = "val raw = \"把**《字面量》**读完\""
        for (fence in listOf("```", "~~~")) {
            val source = "$fence" + "kotlin\n$code\n$fence\n\n把**《正文》**读完"
            val parsed = parseChatMarkdown(source)
            val block = descendants(parsed.node, MarkdownElementTypes.CODE_FENCE).single()
            assertEquals(ExtractedCodeBlock("kotlin", code), extractCodeBlockContent(parsed.content, block, true))
            assertEquals(1, descendants(parsed.node, MarkdownElementTypes.STRONG).size)
        }
        val source = "把\\*\\*《转义》\\*\\*保留，`把**《代码》**保留`"
        val parsed = parseChatMarkdown(source)
        assertEquals("把**《转义》**保留， 把**《代码》**保留 ", annotate(parsed).text)
        assertTrue(descendants(parsed.node, MarkdownElementTypes.STRONG).isEmpty())
        val ascii = "word**\"literal\"**suffix"
        assertEquals(ascii, annotate(parseChatMarkdown(ascii)).text)
    }

    @Test
    fun everyStreamingPrefixOfChineseBoldKeepsTextMonotonicAndMarkersHidden() {
        val source = "把**《流式正文》**读完"
        val visible = "把《流式正文》读完"
        var previous = ""
        for (end in 1..source.length) {
            val prefix = source.substring(0, end)
            val annotated = annotate(parseChatMarkdown(prefix, isStreaming = true))
            assertTrue(prefix, annotated.text.startsWith(previous))
            assertTrue(prefix, visible.startsWith(annotated.text))
            if (annotated.length > 1) {
                val bold = annotated.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
                assertEquals(prefix, annotated.text.substring(1, annotated.length.coerceAtMost(7)),
                    annotated.text.substring(bold.start, bold.end))
            }
            previous = annotated.text
        }
        assertEquals(visible, previous)
        assertEquals("把", streamingMarkdownFallback(source))
        assertEquals("先看 x86_64 构建", streamingMarkdownFallback("先看 x86_64 构建**配置"))
        assertEquals("", annotate(parseChatMarkdown("**", isStreaming = true)).text)
        assertEquals("把**《流式", annotate(parseChatMarkdown("把**《流式")).text)
    }

    @Test
    fun streamedTripleStarsAndStrikeRemainStyledAcrossSplitDelimiterRuns() {
        for ((source, visible) in listOf("***粗斜体***" to "粗斜体", "在~~《旧版》~~里" to "在《旧版》里")) {
            val tripleStars = source.startsWith('*')
            val plainPrefixLength = if (tripleStars) 0 else 1
            var previous = ""
            for (end in 1..source.length) {
                val prefix = source.substring(0, end)
                val parsed = parseChatMarkdown(prefix, isStreaming = true)
                val result = annotate(parsed)
                assertTrue(prefix, result.text.startsWith(previous))
                assertTrue(prefix, visible.startsWith(result.text))
                if (result.text.length > plainPrefixLength) {
                    if (tripleStars) {
                        assertTrue(prefix, result.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
                        assertTrue(prefix, result.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
                    } else {
                        assertTrue(prefix, result.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
                    }
                }
                previous = result.text
            }
            assertEquals(visible, previous)
        }
        assertTrue(hasMarkdownSyntax("在~", isStreaming = true))
        assertEquals(1, descendants(parseChatMarkdown("***").node, MarkdownTokenTypes.HORIZONTAL_RULE).size)
    }

    @Test
    fun streamingTailPreservesEmphasisAndEarlierBlocksAtLineBreaks() {
        val source = "上一段已结束。\n\n> - 把**《草稿》\n"
        val parsed = parseChatMarkdown(source, isStreaming = true)
        val paragraphs = descendants(parsed.node, MarkdownElementTypes.PARAGRAPH)
        assertEquals("上一段已结束。", annotate(parsed, paragraphs.first()).text)
        val tail = annotate(parsed, paragraphs.last())
        assertEquals("把《草稿》", tail.text)
        assertEquals("《草稿》", tail.spanStyles.single { it.item.fontWeight == FontWeight.Bold }.let {
            tail.text.substring(it.start, it.end)
        })
        assertTrue(parsed.content.endsWith("**\n"))
    }

    @Test
    fun pacedNestedInlineFramesProtectCodeAndDoNotShowProvisionalStars() {
        val source = "> - **粗体含`**代码`和*斜体*与[链接](https://a.b)**"
        var cursor = 0
        while (cursor < source.length) {
            cursor = StreamingRenderPacer.advanceSafeIndex(source, cursor, 1)
            val prefix = source.substring(0, cursor)
            val parsed = parseChatMarkdown(prefix, isStreaming = true)
            for (paragraph in descendants(parsed.node, MarkdownElementTypes.PARAGRAPH)) {
                val formatted = annotate(parsed, paragraph).text
                val withoutCode = formatted.replace(Regex(" \\*{2}(?:代(?:码)?)? "), "")
                assertFalse(prefix, withoutCode.contains("**"))
            }
        }
        val parsed = parseChatMarkdown(source, isStreaming = true)
        assertEquals(source, parsed.content)
        assertEquals(1, descendants(parsed.node, MarkdownElementTypes.STRONG).size)
    }

    @Test
    fun streamingOpenFencesKeepCodeLiteralInTopLevelAndQuotedBlocks() {
        val code = "把**《字面量》**保留"
        for (prefix in listOf("", "> ", "  ")) {
            val leading = if (prefix == "  ") "- 清单\n" else ""
            val open = leading + prefix + "```txt\n" + prefix + code
            val closed = open + "\n" + prefix + "```\n\n" + "把**《正文》**读完"
            for (source in listOf(open, closed)) {
                val parsed = parseChatMarkdown(source, isStreaming = true)
                val block = descendants(parsed.node, MarkdownElementTypes.CODE_FENCE).single()
                assertEquals(source, parsed.content)
                assertEquals(ExtractedCodeBlock("txt", code), extractCodeBlockContent(parsed.content, block, true))
                assertTrue(descendants(block, MarkdownElementTypes.STRONG).isEmpty())
            }
        }
    }

    private fun annotate(
        parsed: State.Success,
        block: ASTNode = parsed.node
    ): AnnotatedString {
        val paragraph = if (block.type == MarkdownElementTypes.PARAGRAPH) block
        else descendants(block, MarkdownElementTypes.PARAGRAPH).single()
        return parsed.content.buildMarkdownAnnotatedString(
            textNode = paragraph, style = TextStyle.Default, annotatorSettings = annotator
        )
    }

    private fun descendants(node: ASTNode, type: IElementType): List<ASTNode> =
        node.children.flatMap { (if (it.type == type) listOf(it) else emptyList()) + descendants(it, type) }
}
