package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewMarkdownFormatterTest {
    private fun preview(raw: String) = formatPreviewMarkdown(raw, Color.Red, Color.Blue, Color.Gray)

    @Test fun versionPreviewCombinesBoldAndCodeOnlyInsideTheirRanges() {
        val version = "v1.0.142 (vc 161)"
        val commit = "main@14804c2"
        val result = preview("**`$version`** (`$commit`...")
        assertEquals("$version ($commit...", result.text)
        fun styleAt(i: Int) = result.spanStyles.filter { i in it.start until it.end }
            .fold(SpanStyle()) { style, range -> style.merge(range.item) }
        for (i in version.indices) {
            val style = styleAt(i)
            assertEquals(FontWeight.Bold, style.fontWeight)
            assertEquals(FontFamily.Monospace, style.fontFamily)
            assertEquals(Color.Blue, style.color)
            assertEquals(Color.Gray, style.background)
        }
        assertEquals(SpanStyle(), styleAt(version.length))
        assertEquals(FontFamily.Monospace, styleAt(result.text.indexOf(commit)).fontFamily)
        assertEquals(SpanStyle(), styleAt(result.lastIndex))
    }

    @Test fun linksShowOnlyFormattedLabels() {
        assertEquals("file.kt", preview("[file.kt](file:///D:/a/b.kt)").text)
        val result = preview("见 [**文档**](https://example.com/a(b))。")
        assertEquals("见 文档。", result.text)
        assertEquals(Color.Red, result.spanStyles.single().item.color)
        assertEquals("文档…", preview("[文档](https://exam…").text)
    }

    @Test fun blockPrefixesAreRemovedBeforeJoiningLines() {
        assertEquals("标题 列表项 二 三 四", preview("### 标题\r\n - 列表项\n> * 二\n+ 三\n###### 四").text)
    }

    @Test fun sessionSnippetKeepsInlineMarkupThroughModelTruncation() {
        val raw = "### 发布\n- **版本** 和 `构建号`"
        val snippet = PocketModels.cleanPreviewSnippet(raw, 13)
        assertEquals("发布 **版本** 和 `…", snippet)
        assertEquals("发布 版本 和 …", preview(snippet).text)
    }

    @Test fun truncatedMarkersKeepTheContent() {
        for ((raw, expected) in listOf("**abc" to "abc", "`foo" to "foo", "尾**" to "尾",
                "尾`" to "尾", "**尾*" to "尾", "尾**…" to "尾…")) {
            assertEquals(raw, expected, preview(raw).text)
        }
    }

    @Test fun nestedEmphasisAndStrikeCoverTheirOwnText() {
        val result = preview("*a **b*** __加粗__ ~~撤销~~")
        assertEquals("a b 加粗 撤销", result.text)
        for ((word, style) in listOf(
            "a b" to SpanStyle(fontStyle = FontStyle.Italic),
            "b" to SpanStyle(color = Color.Red, fontWeight = FontWeight.Bold),
            "加粗" to SpanStyle(color = Color.Red, fontWeight = FontWeight.Bold),
            "撤销" to SpanStyle(textDecoration = TextDecoration.LineThrough)
        )) {
            assertTrue(result.spanStyles.any { it.item == style && result.text.substring(it.start, it.end) == word })
        }
    }

    @Test fun preservesPlainTextAndLiteralCodeContents() {
        for (raw in listOf("正在准备版本 142", "Keep session 42 open.", "a__b + 2*3 = 6", "issue #12 [待确认]")) {
            val result = preview(raw)
            assertEquals(raw, result.text)
            assertTrue(result.spanStyles.isEmpty())
        }
        assertEquals("**literal** [x](y)", preview("`**literal** [x](y)`").text)
    }
}
