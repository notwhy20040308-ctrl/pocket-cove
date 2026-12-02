package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & architectural craft tests for ISS-236 (P-1JA):
 * 1) Structured `meta.questionAnswer` parsing across single, multi + supplement, write-in, skipped, cancelled, malformed.
 * 2) `PocketModels.buildMapFromMessages`, `isFormalHistoryRow`, `HistoryWalk`, and `ChatEditBannerCoordinator.startQuote`
 *    never drop or blank out `question_answer` turns even when `text` is empty.
 * 3) Dual-skin WCAG-AA readability across mint/sky/cream Day & Night for both Liquid Glass and Paper Journal.
 * 4) Strict Paper Journal 0 `GlassProbe` hits, 0 `surfaceVariant`, 0 emoji, and 0 implicit skin ambient reads.
 */
class QuestionAnswerHistoryCardTest {

    private val emojiRegex = Regex("""[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF]""")
    private val glassCallRegex = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")

    @Test
    fun parseSingleSelectRecordWithSupplementNote() {
        val meta = JSONObject().put(
            "questionAnswer",
            JSONObject()
                .put("version", 1)
                .put("cancelled", false)
                .put(
                    "items",
                    JSONArray().put(
                        JSONObject()
                            .put("prompt", "「挪位置」不再占弧形菜单单独入口后，你最倾向哪种进入方式？")
                            .put("mode", "single")
                            .put(
                                "selectedLabels",
                                JSONArray().put("(Recommended) 直接贴边上下滑/跨屏拖就能挪位，彻底删掉弧形菜单里的「挪位置」项")
                            )
                            .put("writeInText", "方向1是好的，可这样又怎么调整到另一边呢？")
                            .put("skipped", false)
                    )
                )
        )

        val parsed = parseQuestionAnswerRecord(meta = meta, kind = "question_answer")
        assertNotNull(parsed)
        requireNotNull(parsed)
        assertEquals(1, parsed.version)
        assertFalse(parsed.cancelled)
        assertEquals("已回复选择题", parsed.title)
        assertEquals("1 题", parsed.countLabel)
        assertEquals(1, parsed.items.size)

        val q1 = parsed.items[0]
        assertEquals(QuestionAnswerMode.SINGLE, q1.mode)
        assertEquals(1, q1.selectedLabels.size)
        assertTrue(q1.selectedLabels[0].contains("直接贴边上下滑"))
        assertEquals("方向1是好的，可这样又怎么调整到另一边呢？", q1.writeInText)
        assertFalse(q1.isEffectivelySkipped)
    }

    @Test
    fun parseThreeQuestionP1J9MultiSelectAndSupplementStructure() {
        val qaMeta = JSONObject().put(
            "questionAnswer",
            JSONObject()
                .put("version", 1)
                .put("cancelled", false)
                .put(
                    "items",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("prompt", "「挪位置」不再占弧形菜单单独入口后，你最倾向哪种进入方式？")
                                .put("mode", "single")
                                .put(
                                    "selectedLabels",
                                    JSONArray().put("(Recommended) 直接贴边上下滑/跨屏拖就能挪位，彻底删掉弧形菜单里的「挪位置」项")
                                )
                                .put("writeInText", "方向1是好的，可横拖到另一边怎么更顺手？")
                                .put("skipped", false)
                        )
                        .put(
                            JSONObject()
                                .put("prompt", "弧形菜单里你希望优先保留哪些高频入口？")
                                .put("mode", "multi")
                                .put(
                                    "selectedLabels",
                                    JSONArray()
                                        .put("快速便签")
                                        .put("切换皮肤")
                                        .put("返回目录")
                                )
                                .put("writeInText", "顺便把呼吸灯速度放慢一点")
                                .put("skipped", false)
                        )
                        .put(
                            JSONObject()
                                .put("prompt", "流光边缘动画节拍希望调整到多少秒一圈？")
                                .put("mode", "text")
                                .put("selectedLabels", JSONArray())
                                .put("writeInText", "放慢到 6.8 秒左右比较耐看")
                                .put("skipped", false)
                        )
                )
        )

        val turn = PocketModels.TurnNode().apply {
            id = "ag-17307"
            role = "user"
            kind = "question_answer"
            status = "final"
            fullText = ""
            meta = qaMeta
        }

        val parsed = parseQuestionAnswerRecord(turn)
        assertNotNull(parsed)
        requireNotNull(parsed)
        assertEquals("3 题", parsed.countLabel)
        assertEquals(3, parsed.items.size)

        assertEquals(QuestionAnswerMode.SINGLE, parsed.items[0].mode)
        assertEquals(1, parsed.items[0].selectedLabels.size)
        assertTrue(parsed.items[0].hasWriteIn)

        assertEquals(QuestionAnswerMode.MULTI, parsed.items[1].mode)
        assertEquals(listOf("快速便签", "切换皮肤", "返回目录"), parsed.items[1].selectedLabels)
        assertEquals("顺便把呼吸灯速度放慢一点", parsed.items[1].writeInText)

        assertEquals(QuestionAnswerMode.TEXT, parsed.items[2].mode)
        assertTrue(parsed.items[2].selectedLabels.isEmpty())
        assertEquals("放慢到 6.8 秒左右比较耐看", parsed.items[2].writeInText)
        assertFalse(parsed.items[2].isEffectivelySkipped)

        val copyText = formatQuestionAnswerCopyText(parsed, fallbackText = "")
        assertTrue(copyText.contains("已回复选择题（3 题）"))
        assertTrue(copyText.contains("Q1. "))
        assertTrue(copyText.contains("已选：快速便签"))
        assertTrue(copyText.contains("补充：顺便把呼吸灯速度放慢一点"))
        assertTrue(copyText.contains("Q3. "))
        assertTrue(copyText.contains("补充：放慢到 6.8 秒左右比较耐看"))
        assertFalse("Copy text must stay free of emoji", emojiRegex.containsMatchIn(copyText))
    }

    @Test
    fun parseSkippedCancelledAndMalformedMetaCases() {
        // Skipped question
        val skippedMeta = JSONObject().put(
            "questionAnswer",
            JSONObject()
                .put("version", 1)
                .put("cancelled", false)
                .put(
                    "items",
                    JSONArray().put(
                        JSONObject()
                            .put("prompt", "是否需要补充额外备注？")
                            .put("mode", "single")
                            .put("selectedLabels", JSONArray())
                            .put("writeInText", "")
                            .put("skipped", true)
                    )
                )
        )
        val skipped = parseQuestionAnswerRecord(skippedMeta, "question_answer")
        assertNotNull(skipped)
        assertTrue(skipped!!.items[0].isEffectivelySkipped)
        assertTrue(formatQuestionAnswerCopyText(skipped).contains("已跳过"))

        // Cancelled with empty items
        val cancelledMeta = JSONObject().put(
            "questionAnswer",
            JSONObject()
                .put("version", 1)
                .put("cancelled", true)
                .put("items", JSONArray())
        )
        val cancelled = parseQuestionAnswerRecord(cancelledMeta, "question_answer")
        assertNotNull(cancelled)
        assertTrue(cancelled!!.cancelled)
        assertEquals("已取消选择题", cancelled.title)
        assertEquals("0 题", cancelled.countLabel)
        assertEquals("已取消选择题", formatQuestionAnswerCopyText(cancelled, ""))
        assertEquals("自定义取消文案", formatQuestionAnswerCopyText(cancelled, "自定义取消文案"))

        // Missing or malformed meta
        assertNull(parseQuestionAnswerRecord(meta = null, kind = "question_answer"))
        assertNull(parseQuestionAnswerRecord(meta = JSONObject(), kind = "question_answer"))
        assertNull(
            parseQuestionAnswerRecord(
                meta = JSONObject().put("questionAnswer", "not-an-object"),
                kind = "question_answer"
            )
        )
        assertNull(
            parseQuestionAnswerRecord(
                meta = JSONObject().put(
                    "questionAnswer",
                    JSONObject().put("version", 1).put("cancelled", false).put("items", JSONArray())
                ),
                kind = "question_answer"
            )
        )
    }

    @Test
    fun pocketModelsPreservesBlankTextQuestionAnswerTurnAndFormalHistory() {
        val qaMessage = JSONObject()
            .put("id", "ag-17307")
            .put("role", "user")
            .put("kind", "question_answer")
            .put("status", "final")
            .put("createdAt", "2026-12-01T02:40:38.925Z")
            .put("text", "   ")
            .put(
                "meta",
                JSONObject().put(
                    "questionAnswer",
                    JSONObject()
                        .put("version", 1)
                        .put("cancelled", false)
                        .put(
                            "items",
                            JSONArray().put(
                                JSONObject()
                                    .put("prompt", "确认采用新方案？")
                                    .put("mode", "single")
                                    .put("selectedLabels", JSONArray().put("采用方案 A"))
                                    .put("writeInText", "保留双皮肤隔离")
                                    .put("skipped", false)
                            )
                        )
                )
            )

        assertTrue("question_answer must count as a formal history row", isFormalHistoryRow(qaMessage))

        val walk = HistoryWalk.walkUntilVisible<JSONObject>(startCursor = null) {
            HistoryWalk.PageData(
                messages = listOf(qaMessage),
                nextBefore = null,
                latestEventId = "ev-17307"
            )
        }
        assertEquals(1, walk.messages.size)
        assertEquals("ag-17307", walk.messages[0].optString("id"))

        val map = PocketModels.buildMapFromMessages("ag:session-qa", listOf(qaMessage))
        assertEquals("Blank-text question_answer turn must never be dropped", 1, map.turns.size)
        val turn = map.turns[0]
        assertEquals("ag-17307", turn.id)
        assertEquals("question_answer", turn.kind)
        assertEquals("已回复选择题", turn.shortLabel)

        val parsed = parseQuestionAnswerRecord(turn)
        assertNotNull(parsed)
        assertEquals(listOf("采用方案 A"), parsed!!.items[0].selectedLabels)
        assertEquals("保留双皮肤隔离", parsed.items[0].writeInText)

        // Quoting a blank-text question_answer turn must still produce readable formatted text
        val quote = ChatEditBannerCoordinator.startQuote("ag:session-qa", turn)
        assertTrue(quote.banner.originalText.contains("采用方案 A"))
        assertTrue(quote.banner.originalText.contains("补充：保留双皮肤隔离"))
        assertTrue(quote.banner.previewText.isNotBlank())
    }

    @Test
    fun dualSkinSurfaceSpecsMeetWcagAaAcrossAllThemesAndModes() {
        val palettes = listOf("mint", "sky", "cream")
        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                for (palette in palettes) {
                    val spec = resolveQuestionAnswerSurfaceSpec(paper = paper, night = night, palette = palette)
                    val label = "paper=$paper night=$night palette=$palette"
                    if (paper) {
                        assertEquals(QuestionAnswerSurfaceKind.PAPER_STATIONERY, spec.surfaceKind)
                        assertNull("Paper spec must never declare a GlassMaterialTier", spec.cardGlassTier)
                    } else {
                        assertEquals(QuestionAnswerSurfaceKind.LIQUID_GLASS, spec.surfaceKind)
                        assertEquals(GlassMaterialTier.CONTENT_CARD, spec.cardGlassTier)
                    }

                    val primaryRatio = ContrastGuard.contrastRatio(
                        spec.inkPrimary.toArgb(),
                        spec.cardEffectiveBackground.toArgb()
                    )
                    assertTrue(
                        "$label inkPrimary contrast must be >= 4.5 (actual=$primaryRatio)",
                        primaryRatio >= ContrastGuard.MIN_BODY_RATIO
                    )

                    val secondaryRatio = ContrastGuard.contrastRatio(
                        spec.inkSecondary.toArgb(),
                        spec.cardEffectiveBackground.toArgb()
                    )
                    assertTrue(
                        "$label inkSecondary contrast must be >= 4.5 (actual=$secondaryRatio)",
                        secondaryRatio >= ContrastGuard.MIN_BODY_RATIO
                    )

                    val selectedChipRatio = ContrastGuard.contrastRatio(
                        spec.selectedChipInk.toArgb(),
                        spec.selectedChipEffectiveBg.toArgb()
                    )
                    assertTrue(
                        "$label selectedChipInk contrast must be >= 4.5 (actual=$selectedChipRatio)",
                        selectedChipRatio >= ContrastGuard.MIN_BODY_RATIO
                    )

                    val supplementTextRatio = ContrastGuard.contrastRatio(
                        spec.supplementTextInk.toArgb(),
                        spec.supplementEffectiveBg.toArgb()
                    )
                    assertTrue(
                        "$label supplementTextInk contrast must be >= 4.5 (actual=$supplementTextRatio)",
                        supplementTextRatio >= ContrastGuard.MIN_BODY_RATIO
                    )

                    val supplementTagRatio = ContrastGuard.contrastRatio(
                        spec.supplementTagInk.toArgb(),
                        spec.supplementEffectiveBg.toArgb()
                    )
                    assertTrue(
                        "$label supplementTagInk contrast must be >= 4.5 (actual=$supplementTagRatio)",
                        supplementTagRatio >= ContrastGuard.MIN_BODY_RATIO
                    )
                }
            }
        }
    }

    @Test
    fun paperPathTriggersZeroGlassProbeHitsAtRuntime() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val spec = resolveQuestionAnswerSurfaceSpec(paper = true, night = night, palette = palette)
                    Modifier.journalCard(
                        night = night,
                        cornerRadius = 5.dp,
                        note = true,
                        accentEdge = spec.accent
                    )
                    Modifier.journalPaperGrain(night, 0.36f)
                    Modifier.journalImpression(night)
                }
            }
            assertEquals("Paper QuestionAnswerHistoryCard path must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun sourceRedlinesStayCleanOfSurfaceVariantEmojiAndImplicitSkinReads() {
        val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
        val newFiles = listOf(
            "feature/chat/QuestionAnswerHistoryModels.kt",
            "feature/chat/QuestionAnswerHistoryPaperSurface.kt",
            "feature/chat/QuestionAnswerHistoryCard.kt"
        )
        val forbiddenSkinRead = "LocalPaperJournal" + ".current"
        val forbiddenMaterialSurface = "surface" + "Variant"

        for (rel in newFiles) {
            val file = File(kotlinRoot, rel)
            assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
            val src = file.readText(Charsets.UTF_8)
            assertFalse("$rel must never reference $forbiddenSkinRead", src.contains(forbiddenSkinRead))
            assertFalse("$rel must never reference $forbiddenMaterialSurface", src.contains(forbiddenMaterialSurface))
            assertFalse("$rel must never contain emoji characters", emojiRegex.containsMatchIn(src))
        }

        val paperOnlyFiles = listOf(
            "feature/chat/QuestionAnswerHistoryModels.kt",
            "feature/chat/QuestionAnswerHistoryPaperSurface.kt"
        )
        for (rel in paperOnlyFiles) {
            val src = File(kotlinRoot, rel).readText(Charsets.UTF_8)
            assertFalse("$rel must stay free of LiquidGlass / drawBackdrop / GlassProbe calls", glassCallRegex.containsMatchIn(src))
        }
    }
}
