package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTagParserTest {

    @Test
    fun parsesStandardThinkingTagAndSurroundingProse() {
        val raw = """
            <thinking>
            先确认约束条件，再拆分步骤。
            </thinking>

            这是正式答复内容。
        """.trimIndent()

        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(2, segments.size)

        val block = segments[0] as RichSegment.TaggedBlock
        assertEquals("thinking", block.tagName)
        assertEquals("思维/规划", block.label)
        assertEquals("先确认约束条件，再拆分步骤。", block.content)
        assertEquals(TagDisplayMode.COLLAPSE, block.mode)
        assertTrue(block.closed)

        val prose = segments[1] as RichSegment.Prose
        assertEquals("这是正式答复内容。", prose.text)
    }

    @Test
    fun matchesWildcardTagWithTildeAndUnderscore() {
        val raw = "<konatan_planning~>\n1. 打开工程\n2. 跑单测\n</konatan_planning~>\n完成！"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(2, segments.size)

        val block = segments[0] as RichSegment.TaggedBlock
        assertEquals("konatan_planning~", block.tagName)
        assertEquals("思维/规划", block.label)
        assertEquals("1. 打开工程\n2. 跑单测", block.content)
        assertEquals(TagDisplayMode.COLLAPSE, block.mode)
        assertTrue(block.closed)

        val prose = segments[1] as RichSegment.Prose
        assertEquals("完成！", prose.text)
    }

    @Test
    fun parsesTucaoAndStatusCalloutTags() {
        val raw = "正文先写完。\n<tucao>顺手吐槽一句</tucao>\n<status>HP: 100 / MP: 80</status>"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(3, segments.size)

        assertEquals(RichSegment.Prose("正文先写完。"), segments[0])

        val tucao = segments[1] as RichSegment.TaggedBlock
        assertEquals("tucao", tucao.tagName)
        assertEquals("附注/吐槽", tucao.label)
        assertEquals("顺手吐槽一句", tucao.content)
        assertEquals(TagDisplayMode.CALLOUT, tucao.mode)
        assertTrue(tucao.closed)

        val status = segments[2] as RichSegment.TaggedBlock
        assertEquals("status", status.tagName)
        assertEquals("状态栏", status.label)
        assertEquals("HP: 100 / MP: 80", status.content)
        assertEquals(TagDisplayMode.CALLOUT, status.mode)
        assertTrue(status.closed)
    }

    @Test
    fun streamingUnclosedTagEmitsOpenTaggedBlockWithoutFlashingRawXml() {
        val raw = "<thinking>正在推演"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(1, segments.size)

        val block = segments[0] as RichSegment.TaggedBlock
        assertEquals("thinking", block.tagName)
        assertEquals("思维/规划", block.label)
        assertEquals("正在推演", block.content)
        assertEquals(TagDisplayMode.COLLAPSE, block.mode)
        assertFalse(block.closed)

        // Trailing partial closing tag prefix is stripped cleanly during streaming
        val partialClose = RichTagParser.parse("<thinking>正在推演</thi", RichTagParser.DEFAULT_RULES)
        val partialBlock = partialClose[0] as RichSegment.TaggedBlock
        assertEquals("正在推演", partialBlock.content)
        assertFalse(partialBlock.closed)
    }

    @Test
    fun ignoresXmlTagsInsideFencedCodeBlocksAndInlineCode() {
        val raw = "```xml\n<thinking>x</thinking>\n```"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(1, segments.size)
        assertEquals(RichSegment.Prose(raw), segments[0])

        val inlineRaw = "在说明里提到 `<thinking>x</thinking>` 也不应该被吞掉。"
        val inlineSegments = RichTagParser.parse(inlineRaw, RichTagParser.DEFAULT_RULES)
        assertEquals(1, inlineSegments.size)
        assertEquals(RichSegment.Prose(inlineRaw), inlineSegments[0])

        val mixed = "<thinking>真实思路</thinking>\n\n```xml\n<thinking>示例标签</thinking>\n```"
        val mixedSegments = RichTagParser.parse(mixed, RichTagParser.DEFAULT_RULES)
        assertEquals(2, mixedSegments.size)
        assertEquals("真实思路", (mixedSegments[0] as RichSegment.TaggedBlock).content)
        assertEquals("```xml\n<thinking>示例标签</thinking>\n```", (mixedSegments[1] as RichSegment.Prose).text)
    }

    @Test
    fun leavesStandardHtmlComparisonsAndUnclosedUnknownTagsIntactInProse() {
        val raw = "保留 <div class=\"card\">HTML</div>、<b>粗体</b>、<unclosed_tag>未闭合 以及 a < b 和 List<String>。"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(1, segments.size)
        assertEquals(RichSegment.Prose(raw), segments[0])

        val optOutRaw = "保留 <unknown_tag>内容</unknown_tag>"
        val optOutSegments = RichTagParser.parse(optOutRaw, RichTagParser.DEFAULT_RULES, collapseUnmatchedXml = false)
        assertEquals(1, optOutSegments.size)
        assertEquals(RichSegment.Prose(optOutRaw), optOutSegments[0])
    }

    @Test
    fun collapsesArbitraryBalancedXmlPairsWithAttributesDetailsAndNesting() {
        val raw = """
            前文说明
            <scene title="雨夜初见">
                第一段内容
                <dialogue_cue>她似乎认识我</dialogue_cue>
                <inner_thought>先确认身份</inner_thought>
                第二段内容
            </scene>
            <details>
                <summary>完整背景设定</summary>
                这里是折叠正文。
            </details>
            <custom_note>单行自定义标签</custom_note>
            尾注
        """.trimIndent()

        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(5, segments.size)

        assertEquals(RichSegment.Prose("前文说明"), segments[0])

        val scene = segments[1] as RichSegment.TaggedBlock
        assertEquals("scene", scene.tagName)
        assertEquals("雨夜初见", scene.label)
        assertEquals(TagDisplayMode.COLLAPSE, scene.mode)
        assertTrue(scene.closed)
        assertEquals("第一段内容\n<dialogue_cue>她似乎认识我</dialogue_cue>\n<inner_thought>先确认身份</inner_thought>\n第二段内容", scene.content)

        // Recursive parse of inner content extracts both generic nested XML and explicit rule matches
        val innerSegments = RichTagParser.parse(scene.content, RichTagParser.DEFAULT_RULES)
        assertEquals(4, innerSegments.size)
        assertEquals(RichSegment.Prose("第一段内容"), innerSegments[0])
        val cue = innerSegments[1] as RichSegment.TaggedBlock
        assertEquals("dialogue_cue", cue.tagName)
        assertEquals("dialogue_cue", cue.label)
        assertEquals("她似乎认识我", cue.content)
        assertEquals(TagDisplayMode.COLLAPSE, cue.mode)
        val innerThought = innerSegments[2] as RichSegment.TaggedBlock
        assertEquals("inner_thought", innerThought.tagName)
        assertEquals("思维/规划", innerThought.label)
        assertEquals("先确认身份", innerThought.content)
        assertEquals(TagDisplayMode.COLLAPSE, innerThought.mode)
        assertEquals(RichSegment.Prose("第二段内容"), innerSegments[3])

        val details = segments[2] as RichSegment.TaggedBlock
        assertEquals("details", details.tagName)
        assertEquals("完整背景设定", details.label)
        assertEquals("这里是折叠正文。", details.content)
        assertEquals(TagDisplayMode.COLLAPSE, details.mode)
        assertTrue(details.closed)

        val custom = segments[3] as RichSegment.TaggedBlock
        assertEquals("custom_note", custom.tagName)
        assertEquals("custom_note", custom.label)
        assertEquals("单行自定义标签", custom.content)
        assertEquals(TagDisplayMode.COLLAPSE, custom.mode)

        assertEquals(RichSegment.Prose("尾注"), segments[4])
    }

    @Test
    fun ignoresInlineBacktickClosingTagInsideXmlPair() {
        val raw = "<analysis>文中提到 `</analysis>` 不应提前截断</analysis>"
        val segments = RichTagParser.parse(raw, RichTagParser.DEFAULT_RULES)
        assertEquals(1, segments.size)
        val block = segments[0] as RichSegment.TaggedBlock
        assertEquals("analysis", block.tagName)
        assertEquals("文中提到 `</analysis>` 不应提前截断", block.content)
        assertTrue(block.closed)
    }

    @Test
    fun hideModeOmitsFromVisibleOutputAndSupportsIncludeHiddenInspection() {
        val rules = listOf(
            XmlTagRule(id = "r_hide", pattern = "secret", label = "隐藏块", mode = TagDisplayMode.HIDE)
        )
        val raw = "可见前文\n<secret>系统指令不要展示</secret>\n可见后文"

        val visible = RichTagParser.parse(raw, rules)
        assertEquals(1, visible.size)
        val prose = visible[0] as RichSegment.Prose
        assertTrue(prose.text.contains("可见前文"))
        assertTrue(prose.text.contains("可见后文"))
        assertFalse(prose.text.contains("系统指令不要展示"))

        val withHidden = RichTagParser.parse(raw, rules, includeHidden = true)
        assertEquals(3, withHidden.size)
        val hiddenBlock = withHidden[1] as RichSegment.TaggedBlock
        assertEquals("secret", hiddenBlock.tagName)
        assertEquals("系统指令不要展示", hiddenBlock.content)
        assertEquals(TagDisplayMode.HIDE, hiddenBlock.mode)
        assertTrue(hiddenBlock.closed)
    }

    @Test
    fun disabledRulesDoNotExtractTags() {
        val rules = listOf(
            XmlTagRule(
                id = "default_thinking",
                pattern = "thinking",
                label = "思维/规划",
                mode = TagDisplayMode.COLLAPSE,
                enabled = false
            )
        )
        val raw = "<thinking>保持原文</thinking>"
        val segments = RichTagParser.parse(raw, rules)
        assertEquals(1, segments.size)
        assertEquals(RichSegment.Prose(raw), segments[0])
    }

    @Test
    fun regexRulesMatchCaseInsensitivelyAndSurviveInvalidRegex() {
        val rules = listOf(
            XmlTagRule(id = "bad_rx", pattern = "[unclosed", label = "坏正则", mode = TagDisplayMode.CALLOUT, isRegex = true),
            XmlTagRule(id = "step_rx", pattern = "^step_\\d+$", label = "阶段", mode = TagDisplayMode.CALLOUT, isRegex = true)
        )
        val raw = "<STEP_02>执行验证</step_02>"
        val segments = RichTagParser.parse(raw, rules)
        assertEquals(1, segments.size)
        val block = segments[0] as RichSegment.TaggedBlock
        assertEquals("STEP_02", block.tagName)
        assertEquals("阶段", block.label)
        assertEquals("执行验证", block.content)
        assertEquals(TagDisplayMode.CALLOUT, block.mode)
        assertTrue(block.closed)
    }

    @Test
    fun jsonSerializeAndParseRoundTripWithSafeFallback() {
        val custom = listOf(
            XmlTagRule("default_thinking", "thinking", "思维/规划", TagDisplayMode.COLLAPSE, enabled = true, isRegex = false),
            XmlTagRule("custom_1", "*roleplay*", "演绎状态", TagDisplayMode.CALLOUT, enabled = false, isRegex = false),
            XmlTagRule("custom_2", "^meta_.*$", "元数据", TagDisplayMode.HIDE, enabled = true, isRegex = true)
        )

        val serialized = RichTagParser.serializeRules(custom)
        val parsed = RichTagParser.parseRules(serialized)
        assertEquals(custom, parsed)

        // Safe fallback to DEFAULT_RULES on blank or malformed JSON
        assertEquals(RichTagParser.DEFAULT_RULES, RichTagParser.parseRules(null))
        assertEquals(RichTagParser.DEFAULT_RULES, RichTagParser.parseRules(""))
        assertEquals(RichTagParser.DEFAULT_RULES, RichTagParser.parseRules("{corrupt"))

        // Explicitly empty array preserves empty user list
        assertEquals(emptyList<XmlTagRule>(), RichTagParser.parseRules("[]"))
    }
}
