package com.lumi.agentpocket

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTableLayoutTest {

    @Test
    fun emptyTableReturnsEmptyColumnWidths() {
        assertEquals(emptyList<Int>(), computeTableColumnWidthsDp(emptyList()))
    }

    @Test
    fun columnWidthsAdaptToVisualWeightWithoutOverSquishing() {
        val widths = computeTableColumnWidthsDp(
            listOf(
                listOf(4, 12, 42),
                listOf(2, 16, 20)
            )
        )
        assertEquals(3, widths.size)
        assertEquals(64, widths[0])
        assertEquals(124, widths[1])
        assertEquals(204, widths[2])
        assertTrue(widths[2] > widths[1] && widths[1] > widths[0])
    }

    @Test
    fun hasMarkdownSyntaxFastPathDistinguishesPlainAndFormattedText() {
        assertFalse(hasMarkdownSyntax(""))
        assertFalse(hasMarkdownSyntax("好的，马上就去看看！"))
        assertFalse(hasMarkdownSyntax("快速滑动现在会出现卡顿。机型 红米k80 PRO"))
        assertFalse(hasMarkdownSyntax("1 回复留白太多\n2 长文本填入模式有缺陷"))

        assertTrue(hasMarkdownSyntax("## 标题"))
        assertTrue(hasMarkdownSyntax("这是 **粗体** 文字"))
        assertTrue(hasMarkdownSyntax("运行 `gradlew.bat` 构建"))
        assertTrue(hasMarkdownSyntax("- 第一项\n- 第二项"))
        assertTrue(hasMarkdownSyntax("1. 第一步\n2. 第二步"))
        assertTrue(hasMarkdownSyntax("> 引用一段话"))
        assertTrue(hasMarkdownSyntax("| 列A | 列B |\n|---|---|\n| 1 | 2 |"))
        assertTrue(hasMarkdownSyntax("查看 [文档](https://example.com)"))
    }

    @Test
    fun nestedMarkdownListIndentStaysCompactAndCapped() {
        assertEquals(0, computeMarkdownListStepIndentDp(0))
        assertEquals(10, computeMarkdownListStepIndentDp(1))
        assertEquals(8, computeMarkdownListStepIndentDp(2))
        assertEquals(0, computeMarkdownListStepIndentDp(3))
        assertEquals(0, computeMarkdownListStepIndentDp(5))
        val cumulativeMax = (0..5).sumOf { computeMarkdownListStepIndentDp(it) }
        assertEquals(18, cumulativeMax)
    }

    @Test
    fun orderedListMarkerAndTaskListCheckboxExtraction() {
        val md = """
            1. 首页排版重塑
               - 完整平台名不再截断
               - [x] 已完成校验
               - [ ] 待验证项目
            2. 第二步优化
        """.trimIndent()
        val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(md)
        val orderedList = tree.children.first { it.type == MarkdownElementTypes.ORDERED_LIST }
        val items = orderedList.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
        assertEquals(2, items.size)
        assertEquals("1.", extractOrderedListMarker(md, items[0], 1))
        assertEquals("2.", extractOrderedListMarker(md, items[1], 2))
        assertNull(extractTaskListChecked(md, items[0]))

        val nestedUnordered = items[0].children.first { it.type == MarkdownElementTypes.UNORDERED_LIST }
        val nestedItems = nestedUnordered.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
        assertEquals(3, nestedItems.size)
        assertNull(extractTaskListChecked(md, nestedItems[0]))
        assertEquals(true, extractTaskListChecked(md, nestedItems[1]))
        assertEquals(false, extractTaskListChecked(md, nestedItems[2]))
    }
}
