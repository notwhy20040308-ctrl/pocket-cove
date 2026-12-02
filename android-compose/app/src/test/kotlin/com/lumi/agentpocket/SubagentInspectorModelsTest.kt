package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubagentInspectorModelsTest {

    @Test
    fun `strips environment_context and permissions XML blocks from subagent task brief`() {
        val raw = """
            <environment_context>
              <cwd>C:\projects\demo\workspace\b</cwd>
              <shell>powershell</shell>
            </environment_context>

            <permissions instructions>allow all</permissions instructions>

            请独立复审 BATCH-001 的分页与 SSE 补正逻辑。
        """.trimIndent()
        val cleaned = SubagentInspectorModels.stripSystemInjection(raw)
        assertFalse(cleaned.contains("<environment_context>"))
        assertFalse(cleaned.contains("powershell"))
        assertEquals("请独立复审 BATCH-001 的分页与 SSE 补正逻辑。", cleaned)
    }

    @Test
    fun `promotes last assistant reply as final conclusion and isolates middle process steps`() {
        val messages = listOf(
            JSONObject().put("id", "m1").put("role", "user").put("text", "<environment_context><cwd>x</cwd></environment_context>"),
            JSONObject().put("id", "m2").put("role", "user").put("text", "核查网关 97 项测试与中继 3000 字符上限"),
            JSONObject().put("id", "m3").put("role", "assistant").put("text", "正在运行 pagination-sse.mjs 探针…"),
            JSONObject().put("id", "m4").put("role", "assistant").put("text", "verdict: pass · 100/100 通过，中继 1993 字符安全。")
        )
        val view = SubagentInspectorModels.extractDetailView(messages)
        assertEquals("核查网关 97 项测试与中继 3000 字符上限", view.taskBrief)
        assertEquals("verdict: pass · 100/100 通过，中继 1993 字符安全。", view.finalConclusion)
        assertEquals(1, view.processSteps.size)
        assertEquals("m3", view.processSteps[0].id)
        assertEquals(3, view.totalMessages)
    }

    @Test
    fun `handles subagent with no assistant reply yet gracefully`() {
        val messages = listOf(
            JSONObject().put("id", "m1").put("role", "user").put("text", "运行隔离复现脚本")
        )
        val view = SubagentInspectorModels.extractDetailView(messages)
        assertEquals("运行隔离复现脚本", view.taskBrief)
        assertEquals("", view.finalConclusion)
        assertTrue(view.processSteps.isEmpty())
    }

    @Test
    fun `formats compact brief char count and cleans raw markdown noise for collapsed preview`() {
        assertEquals("", SubagentInspectorModels.formatCompactCharCount("   "))
        assertEquals("约 42 字", SubagentInspectorModels.formatCompactCharCount("字".repeat(42)))
        assertEquals("约 1.2k 字", SubagentInspectorModels.formatCompactCharCount("字".repeat(1200)))
        assertEquals(260, SubagentInspectorModels.BRIEF_EXPANDED_MAX_HEIGHT_DP)

        val rawBrief = """
            ### 任务目标
            核查 `SubagentInspectorSheet.kt` 与 **Paper** 皮肤，参考 [设计文档](https://example.com/spec)。
            ```kotlin
            val ok = true
            ```
            > 严禁触碰正式目录
        """.trimIndent()
        val cleaned = SubagentInspectorModels.cleanBriefSummary(rawBrief)
        assertFalse(cleaned.contains("###"))
        assertFalse(cleaned.contains("`"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("https://example.com"))
        assertTrue(cleaned.contains("任务目标"))
        assertTrue(cleaned.contains("SubagentInspectorSheet.kt"))
        assertTrue(cleaned.contains("设计文档"))
        assertTrue(cleaned.contains("严禁触碰正式目录"))
    }

    @Test
    fun `bottom bar spec enforces crisp single-line CTA across Glass and Paper with zero Paper GlassProbe hits`() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val paperSpec = resolveSubagentInspectorBottomBarSpec(paper = true, night = night, palette = palette)
                    assertEquals("只读审阅态", paperSpec.readOnlyLabel)
                    assertEquals("进入对话", paperSpec.ctaLabel)
                    assertEquals(JournalPaper.stamp(palette, night), paperSpec.ctaBgStart)
                    assertEquals(JournalPaper.onSeal(night), paperSpec.ctaInk)

                    val glassSpec = resolveSubagentInspectorBottomBarSpec(paper = false, night = night, palette = palette)
                    assertEquals("只读审阅态", glassSpec.readOnlyLabel)
                    assertEquals("进入对话", glassSpec.ctaLabel)
                    assertEquals(Color.White, glassSpec.ctaInk)
                    assertTrue(glassSpec.ctaBgStart.alpha >= 0.85f)
                }
            }
            assertEquals("Paper bottom bar spec must incur 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val src = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/SubagentInspectorSheet.kt").readText()
        assertFalse("Verbose read-only footer text must be shortened", src.contains("只读审阅态 · 避免误发消息"))
        assertFalse("Verbose wrapping CTA label must be replaced", src.contains("以完整对话查看 / 追问"))
        assertFalse("Redundant 内部助手 wording must be removed from header subtitle", src.contains("内部助手"))
        assertFalse("LazyColumn cards must avoid IntrinsicSize.Min double-measure", src.contains("IntrinsicSize.Min"))
        assertTrue("Expanded task brief must cap height with scrollable Markdown", src.contains("BRIEF_EXPANDED_MAX_HEIGHT_DP"))
        assertTrue("Expanded task brief must render via ChatMarkdown", src.contains("stableKey = \"sub-brief-"))
        assertTrue("LazyColumn items must declare stable contentType", src.contains("contentType ="))
        assertTrue("Sheet must wire SubagentInspectorCache for frame-0 hydration", src.contains("SubagentInspectorCache.get("))
        assertTrue("Sheet must wire 120ms preload readiness gate", src.contains("PRELOAD_GATE_TIMEOUT_MS"))
    }

    @Test
    fun `formats crisp single-line header subtitle without orphan wrap and bounds list previews`() {
        val activeSubtitle = SubagentInspectorModels.formatHeaderSubtitle(activeCount = 1, totalCount = 50)
        assertEquals("1 个运行中 · 共 50 个 · 点卡片看结论", activeSubtitle)
        assertFalse(activeSubtitle.contains("内部助手"))

        val idleSubtitle = SubagentInspectorModels.formatHeaderSubtitle(activeCount = 0, totalCount = 50)
        assertEquals("共 50 个 · 点卡片看结论", idleSubtitle)
        assertFalse(idleSubtitle.contains("内部助手"))

        assertTrue(SubagentInspectorModels.isRunningStatus("running"))
        assertTrue(SubagentInspectorModels.isRunningStatus("streaming"))
        assertTrue(SubagentInspectorModels.isRunningStatus("waiting"))
        assertFalse(SubagentInspectorModels.isRunningStatus("idle"))

        val noisyLongPreview = "<environment_context><cwd>x</cwd></environment_context>\n\n" + "测试摘要内容".repeat(60)
        val prepared = SubagentInspectorModels.prepareListPreview(noisyLongPreview, maxChars = 80)
        assertFalse(prepared.contains("environment_context"))
        assertTrue("Preview should be bounded cleanly", prepared.length <= 82)
        assertTrue(prepared.endsWith("…"))
    }

    @Test
    fun `subagent inspector cache hits updates and evicts least-recently-used beyond 16 sessions`() {
        SubagentInspectorCache.clear()
        try {
            assertEquals(16, SubagentInspectorCache.MAX_SESSIONS)
            assertEquals(120L, SubagentInspectorCache.PRELOAD_GATE_TIMEOUT_MS)
            assertEquals(null, SubagentInspectorCache.get("session-missing"))

            fun makeSub(subId: String, subStatus: String = "idle") = PocketModels.SessionItem().apply {
                id = subId
                displayTitle = "Sub $subId"
                agent = "codex"
                status = subStatus
                preview = "summary $subId"
                updatedAt = "2026-11-30T10:00:00Z"
                timestampMs = 1700000000000L
            }

            // Populate 16 sessions
            for (i in 1..16) {
                SubagentInspectorCache.put("parent-$i", listOf(makeSub("child-$i")), nowMs = 1000L + i)
            }
            assertEquals(16, SubagentInspectorCache.size())

            // Touch parent-1 so it becomes MRU; parent-2 becomes LRU
            val touched = SubagentInspectorCache.get("parent-1")
            assertTrue(touched != null && touched.items.single().id == "child-1")
            assertEquals(1001L, touched!!.updatedAtMs)

            // Update existing session in place without growing size
            SubagentInspectorCache.put("parent-3", listOf(makeSub("child-3-v2", "running")), nowMs = 2000L)
            assertEquals(16, SubagentInspectorCache.size())
            assertEquals("child-3-v2", SubagentInspectorCache.get("parent-3")?.items?.single()?.id)

            // Insert 17th session -> evicts LRU ("parent-2"), retains touched "parent-1"
            SubagentInspectorCache.put("parent-17", listOf(makeSub("child-17")), nowMs = 3000L)
            assertEquals(16, SubagentInspectorCache.size())
            assertEquals(null, SubagentInspectorCache.get("parent-2"))
            assertTrue(SubagentInspectorCache.get("parent-1") != null)
            assertTrue(SubagentInspectorCache.get("parent-17") != null)

            // Detail cache stores and retrieves cleanly
            val detail = SubagentInspectorModels.SubagentDetailView(
                taskBrief = "brief",
                finalConclusion = "done",
                finalConclusionTime = "10:00",
                processSteps = emptyList(),
                totalMessages = 2,
            )
            SubagentInspectorCache.putDetail("child-1", detail, nowMs = 4000L)
            assertEquals("done", SubagentInspectorCache.getDetail("child-1")?.detail?.finalConclusion)
        } finally {
            SubagentInspectorCache.clear()
        }
    }
}
