package com.lumi.agentpocket

import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class OutlineIndexTest {
    private fun node(id: String, role: String, body: String = "", status: String = "final") =
        PocketModels.TurnNode().apply {
            this.id = id
            this.role = role
            this.fullText = body
            this.status = status
            createdAt = ""
        }

    @Test fun turnBasedOutlineRollsAttachmentsAndRealErrorsOntoOwningQuestion() {
        val q = node("u", "user", "## 看 **构建**")
        val answer = node("a", "assistant", "已更新 `app_config`", "error").apply { tools.errorCount = 2 }
        val failure = node("f", "assistant", status = "rejected")
        val img = node("img", "assistant").apply { hasAttachment = true }
        val remote = OutlineIndex.readRemote(JSONArray("""[
            {"id":"u","role":"user","isError":true},
            {"id":"a","role":"assistant","isError":true,"status":"error"},
            {"id":"r","role":"assistant","isError":true,"status":"final","snippet":"已完成"}
        ]"""))
        val index = OutlineIndex.build(listOf(q, answer, failure, img), remote)
        // Pure turn-based index: 1 row per user question turn, never spawning extra child rows
        assertEquals(listOf("u"), index.entries.map { it.messageId })
        val row = index.filter("APP_config").single()
        assertEquals("看 构建", row.snippet)
        assertEquals("已更新 app_config", row.reply)
        assertTrue("Child attachment must roll up onto owning user turn", row.hasAttachment)
        assertTrue("Child real empty failure must roll up onto owning user turn", row.isError)
        assertEquals("u", index.currentId("a"))
        assertEquals("u", index.currentId("img"))
        assertEquals("u", index.currentId("f"))
        assertNull(index.currentId("unknown"))
    }

    @Test fun toolErrorsWithNormalReplyDoNotFlagOwningTurnAsError() {
        val q = node("u", "user", "检查编译")
        val answer = node("a", "assistant", "编译通过，已修完", "error").apply { tools.errorCount = 2 }
        val index = OutlineIndex.build(listOf(q, answer), null)
        val row = index.entries.single()
        assertFalse(row.isError)
        assertEquals("编译通过，已修完", row.reply)
    }

    @Test fun remoteOnlyKeepsPureUserTurnsAndRollsUpRemoteReplyAndError() {
        val rows = OutlineIndex.readRemote(JSONArray("""[
            {"id":"q","role":"user","snippet":"[文档](file:///draft.md)"},
            {"id":"a","role":"assistant","isError":true,"snippet":"恢复后已完成"},
            {"id":"b","role":"assistant","status":"error","snippet":"正常最终正文"},
            {"id":"m","role":"assistant","milestone":"发布","snippet":"完成发布"},
            {"id":"f","role":"assistant","status":"rejected"},
            {"id":"z","role":"user","snippet":"历史提问"}
        ]"""))
        val index = OutlineIndex.build(listOf(node("new", "user", "最新")), rows)
        assertEquals(listOf("q", "z", "new"), index.entries.map { it.messageId })
        assertEquals("文档", index.entries.first().snippet)
        assertTrue("Remote empty failure under q rolls up onto q", index.entries.first().isError)
        assertFalse(index.entries[1].isError)
        assertEquals(3, index.entries.last().userTurnNumber)
    }

    @Test fun windowStartingWithAnAnswerFindsItsRemoteQuestionWithoutSplittingMilestones() {
        val remote = OutlineIndex.readRemote(JSONArray("""[
            {"id":"u","role":"user","snippet":"上页提问"},
            {"id":"m","role":"assistant","milestone":"已交付"},
            {"id":"v","role":"user","snippet":"本页提问"}
        ]"""))
        val turns = listOf(node("a", "assistant", "上页答复"), node("m", "assistant", "已交付"), node("v", "user", "本页提问"))
        val index = OutlineIndex.build(turns, remote)
        assertEquals("u", index.currentId("a"))
        assertEquals("u", index.currentId("m"))
        assertEquals(listOf("u", "v"), index.entries.map { it.messageId })
    }

    @Test fun emptyOrphanFailureGetsAReadableTitle() {
        val failed = node("f", "assistant", status = "error").apply { shortLabel = "空消息" }
        val row = SessionCapabilities.buildLocalOutline(listOf(failed)).single()
        assertTrue(row.isError)
        assertEquals("消息失败", row.snippet)
    }

    @Test fun openingCapturesTheLiveReplyAndPositionsItsQuestionBesideThePreviousRow() {
        val turns = (1..20).flatMap { listOf(node("q$it", "user", "提问 $it"), node("a$it", "assistant", "答复 $it")) }
        val index = OutlineIndex.build(turns, null)
        val continuity = ChatContinuity().apply {
            reading = ReadingAnchor("q1", emptyList(), null, 0, 0, false)
            captureReading = { ReadingAnchor("a14", emptyList(), null, 0, 0, false) }
        }
        val anchor = index.currentId(continuity.captureOutlinePosition())
        assertEquals("q14", anchor)
        assertEquals(12, OutlineIndex.openingIndex(index.entries, anchor, false))
        assertEquals(13, OutlineIndex.openingIndex(index.entries, anchor, true))
        assertEquals(0, OutlineIndex.openingIndex(index.entries, null, true))
    }

    @Test fun titleDistillerStripsMachinePrefixesAndPromotesRealQuestion() {
        val combined = distillOutlineTitle("[来自手机 AgentPocket · P-Q7] 【P-Q7 · ISS-142】 重做会话目录毛玻璃质感并加上快速滑块")
        assertEquals("P-Q7 · ISS-142", combined.badge)
        assertEquals("重做会话目录毛玻璃质感并加上快速滑块", combined.title)

        val mobileOnly = distillOutlineTitle("[来自手机 AgentPocket] 帮我看看为什么首页卡片外缘发糊")
        assertNull(mobileOnly.badge)
        assertEquals("帮我看看为什么首页卡片外缘发糊", mobileOnly.title)

        val issueBracket = distillOutlineTitle("【P-R1】 修复液态玻璃光学引擎")
        assertEquals("P-R1", issueBracket.badge)
        assertEquals("修复液态玻璃光学引擎", issueBracket.title)

        val tagOnlyFallback = distillOutlineTitle("【P-Q7】")
        assertNull(tagOnlyFallback.badge)
        assertEquals("【P-Q7】", tagOnlyFallback.title)

        val plainQuestion = distillOutlineTitle("## 为什么切换夜间模式会卡顿？")
        assertNull(plainQuestion.badge)
        assertEquals("为什么切换夜间模式会卡顿？", plainQuestion.title)

        assertEquals("已经把毛玻璃目录和右侧滑块一起重构完成", distillOutlineReply("好的，已经把毛玻璃目录和右侧滑块一起重构完成"))
    }

    @Test fun fastScrollMathMapsFractionsAndVisibilityDeterministically() {
        assertFalse(FastScrollMath.shouldShow(totalItems = 4, overflows = true))
        assertFalse(FastScrollMath.shouldShow(totalItems = 8, overflows = false))
        assertTrue(FastScrollMath.shouldShow(totalItems = 18, overflows = true))

        assertEquals(0f, FastScrollMath.fractionForScroll(0, 8, 20), 0.0001f)
        assertEquals(0.5f, FastScrollMath.fractionForScroll(6, 8, 20), 0.0001f)
        assertEquals(1f, FastScrollMath.fractionForScroll(12, 8, 20), 0.0001f)

        assertEquals(0, FastScrollMath.targetRowIndexForFraction(0f, 20))
        assertEquals(10, FastScrollMath.targetRowIndexForFraction(0.5f, 20))
        assertEquals(19, FastScrollMath.targetRowIndexForFraction(1f, 20))
        assertEquals(0, FastScrollMath.targetRowIndexForFraction(-0.2f, 20))
        assertEquals(19, FastScrollMath.targetRowIndexForFraction(1.4f, 20))

        assertEquals(5, FastScrollMath.lazyListIndexForRow(5, hasHeaderRow = false))
        assertEquals(6, FastScrollMath.lazyListIndexForRow(5, hasHeaderRow = true))
        assertEquals(0f, FastScrollMath.thumbOffsetPx(0f, 400f, 40f), 0.001f)
        assertEquals(180f, FastScrollMath.thumbOffsetPx(0.5f, 400f, 40f), 0.001f)
        assertEquals(360f, FastScrollMath.thumbOffsetPx(1f, 400f, 40f), 0.001f)
    }

    @Test fun outlineContentsAndJournalOutlineNeverInvokeGlassProbeOrLiquidGlass() {
        val base = File("src/main/kotlin/com/lumi/agentpocket/feature")
        val outlineContents = base.resolve("workbench/OutlineContents.kt").readText()
        val journalOutline = base.resolve("journal/chat/JournalOutlineSheet.kt").readText()
        val forbidden = Regex("""\b(GlassProbe\.hit|liquidGlass\w*|drawBackdrop|glassInlay)\s*\(""")
        assertFalse("OutlineContents must stay GlassProbe-free for Paper Journal isolation", forbidden.containsMatchIn(outlineContents))
        assertFalse("JournalOutlineSheet must stay GlassProbe-free", forbidden.containsMatchIn(journalOutline))
    }
}
