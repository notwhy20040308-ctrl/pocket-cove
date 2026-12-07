package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuoteJumpResolverTest {
    private fun turn(id: String, role: String, text: String, index: Int): PocketModels.TurnNode =
        PocketModels.TurnNode().apply {
            this.id = id
            this.role = role
            this.fullText = text
            this.turnIndex = index
        }

    @Test fun extractsChineseAndEnglishMessageQuotesOnly() {
        assertEquals(
            "两条真机反馈都已查清根因",
            QuoteJumpResolver.extractQuoteSnippet("> 引用：两条真机反馈都已查清根因...")
        )
        assertEquals(
            "Fixed the reconnect delay",
            QuoteJumpResolver.extractQuoteSnippet("> Quote: Fixed the reconnect delay…")
        )
        assertNull(QuoteJumpResolver.extractQuoteSnippet("> 普通 Markdown 引用块，不应误触发跳转"))
        assertNull(QuoteJumpResolver.extractQuoteSnippet("   "))
    }

    @Test fun resolvesClosestEarlierMatchingTurnAndHandlesMarkdownHeadings() {
        val turns = listOf(
            turn("m1", "assistant", "两条真机反馈都已查清根因，其中后台切回卡死已修完正随新版打包，Antigravity 撤销/编辑重发也已核实清楚：\n\n### 1. 关于 P-1US", 0),
            turn("m2", "assistant", "已收到 P-1UU 全部 20 张双皮肤实屏交付。", 1),
            turn("m3", "user", "> 引用：两条真机反馈都已查清根因，其中后台切回卡死已修完正随新版打包，Antigravity 撤销/编辑重发也已核实清楚： #...\n\n我已点头，你直接干", 2),
        )
        val snippet = QuoteJumpResolver.extractQuoteSnippet(
            "> 引用：两条真机反馈都已查清根因，其中后台切回卡死已修完正随新版打包，Antigravity 撤销/编辑重发也已核实清楚： #..."
        )!!
        assertEquals("m1", QuoteJumpResolver.resolveQuotedTurnId(turns, "m3", snippet))
    }

    @Test fun neverMatchesSelfOrLaterTurns() {
        val turns = listOf(
            turn("m1", "user", "> 引用：后面的内容\n\n测试", 0),
            turn("m2", "assistant", "后面的内容在这里", 1),
        )
        assertNull(QuoteJumpResolver.resolveQuotedTurnId(turns, "m1", "后面的内容"))
    }
}
