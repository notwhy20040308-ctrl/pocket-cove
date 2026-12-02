package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CollapsibleUserMessageTest {
    @Test fun shortTextAndExactly240CharactersStayExpanded() {
        assertNull(collapsibleUserMessageCount("请看这段代码"))
        assertNull(collapsibleUserMessageCount("文".repeat(240)))
    }

    @Test fun moreThan240CharactersFoldAndCountEmojiOnce() {
        assertNull(collapsibleUserMessageCount("🌙".repeat(240)))
        assertEquals(241, collapsibleUserMessageCount("🌙".repeat(240) + "好"))
    }

    @Test fun seventhLogicalLineTriggersFolding() {
        for (separator in listOf("\n", "\r\n", "\r")) {
            val six = List(6) { "行" }.joinToString(separator)
            assertNull(collapsibleUserMessageCount(six))
            val seven = six + separator + "末"
            assertEquals(seven.length, collapsibleUserMessageCount(seven))
        }
    }

    @Test fun emptyLinesCountWithinAMessageAndWhitespaceAloneHasNoToggle() {
        assertNull(collapsibleUserMessageCount(""))
        assertNull(collapsibleUserMessageCount(" \t\n".repeat(100)))
        assertEquals(8, collapsibleUserMessageCount("首" + "\n".repeat(6) + "尾"))
    }

    @Test fun toggleLabelsProvideMinimalAccessibilitySemantics() {
        assertEquals("展开全文", userMessageToggleLabel(false, 241))
        assertEquals("收起", userMessageToggleLabel(true, 241))
        assertEquals("展开全文", userMessageToggleLabel(false))
        assertEquals("收起", userMessageToggleLabel(true))
    }

    @Test fun topCollapseBarTriggersAbove320CharsOrSevenLinesWithContextualHeaderLabel() {
        assertFalse(shouldShowUserMessageTopCollapseBar("文".repeat(320)))
        assertTrue(shouldShowUserMessageTopCollapseBar("文".repeat(321)))
        assertFalse(shouldShowUserMessageTopCollapseBar(List(6) { "行" }.joinToString("\n")))
        assertTrue(shouldShowUserMessageTopCollapseBar(List(7) { "行" }.joinToString("\n")))

        assertEquals("派工长文 · 约 1.2k 字", resolveUserMessageTopHeaderLabel(1200, isSecondarySession = true))
        assertEquals("长消息 · 约 480 字", resolveUserMessageTopHeaderLabel(480, isSecondarySession = false))
    }

    @Test fun collapsedPreviewStripsRawBackticksHeadingsAndPreservesReadableContrast() {
        val dispatch = """
            ### 核查目标
            请阅读 (`art-docs-review-20261130.md`) 与 **关键指标**，以及截断的 (`art-docs-review-20261130.
            [验收标准](https://example.com/a)
        """.trimIndent()
        val onGlass = formatCollapsedUserMessagePreview(dispatch, ink = Color.White, onAccentSurface = true)
        assertFalse("Collapsed preview must not leak raw backticks", onGlass.text.contains("`"))
        assertFalse("Collapsed preview must not leak raw heading hashes", onGlass.text.contains("###"))
        assertFalse("Collapsed preview must not leak raw bold markers", onGlass.text.contains("**"))
        assertTrue(onGlass.text.contains("核查目标"))
        assertTrue(onGlass.text.contains("art-docs-review-20261130.md"))
        assertTrue(onGlass.text.contains("验收标准"))
        assertTrue("Inline code span must keep white ink on blue Glass bubble", onGlass.spanStyles.any { it.item.color == Color.White })

        val onPaper = formatCollapsedUserMessagePreview(dispatch, ink = JournalPaper.ink(false), onAccentSurface = false)
        assertFalse(onPaper.text.contains("`"))
        assertTrue(onPaper.spanStyles.any { it.item.color == JournalPaper.ink(false) })

        // Static audit: CollapsibleUserMessage stays strictly glass-free (0 GlassProbe hits in Paper mode)
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val src = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/CollapsibleUserMessage.kt")
            .readText()
            .replace(comments, "")
        assertFalse("CollapsibleUserMessage.kt must stay free of LiquidGlass / GlassProbe calls", glassCall.containsMatchIn(src))
    }
}
