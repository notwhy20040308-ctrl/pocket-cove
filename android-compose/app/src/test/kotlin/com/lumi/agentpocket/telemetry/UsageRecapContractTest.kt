package com.lumi.agentpocket

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageRecapContractTest {
    @Test
    fun estimatePreservesPartialCoverageAndLongAmountsAcrossBothViews() {
        val quote = mapOf("usd" to 123456789.12, "cny" to 812345678.12, "fxDate" to "2026-12-11",
            "priced" to 3, "total" to 4)
        val cost = SessionTelemetryModels.parseCostMap(mapOf("apiEstimate" to quote))!!
        assertNull(cost.sessionUsd)
        assertEquals("123,456,789.12", ApiTokenEstimate.amount(cost.apiEstimate!!.usd!!))
        assertEquals("0.000001", ApiTokenEstimate.amount(0.000001))
        val summary = JSONObject().put("apiEstimate", JSONObject(quote))
        val snap = UsageRecapModels.parse(JSONObject().put("period", "month").put("summary", summary))!!
        val saved = UsageRecapModels.parse(UsageRecapModels.toJson(snap))!!
        assertEquals(cost.apiEstimate, saved.overall.summary.apiEstimate)
        assertNull(ApiTokenEstimate.parse(JSONObject().put("priced", 0).put("total", 4).put("usd", 0))!!.usd)
    }

    @Test
    fun usageRecapParsesRoundTripsAndSlicesByPlatform() {
        val raw = JSONObject(
            """
            {
              "ok": true,
              "schemaVersion": 1,
              "period": "day",
              "key": "2026-11-25",
              "label": "2026-11-25 · 周三",
              "from": "2026-11-25",
              "to": "2026-11-25",
              "timeZone": "Asia/Shanghai",
              "status": "archived",
              "generatedAt": "2026-11-25T15:59:00.000Z",
              "availableKeys": {
                "day": ["2026-11-25", "2026-11-24"],
                "week": ["2026-W48"],
                "month": ["2026-11"]
              },
              "summary": {
                "title": "火力全开日",
                "badge": "晨光早鸟",
                "oneLiner": "最偏爱 GPT 6.2 Sol，高峰落在 7:00。",
                "totalRequests": 200,
                "activeSessions": 5,
                "activeDays": 1,
                "totalDays": 1,
                "peakHour": 7,
                "peakHourRequests": 42,
                "cacheHitRate": 0.94,
                "deltaRequestsPct": 25.0
              },
              "platforms": [
                {
                  "agent": "codex",
                  "requests": 140,
                  "share": 0.7,
                  "inputTokens": 1000000,
                  "cachedInputTokens": 920000,
                  "outputTokens": 25000,
                  "thinkingTokens": 8000,
                  "cacheHitRate": 0.92,
                  "activeSessions": 3,
                  "inputBasis": "includes_cache_read"
                }
              ],
              "topModels": [
                {
                  "model": "gpt-6.2-sol",
                  "displayName": "GPT 6.2 Sol",
                  "requests": 140,
                  "share": 0.7,
                  "outputTokens": 25000,
                  "agents": ["codex"]
                }
              ],
              "thinkingEfforts": [
                {
                  "effort": "high",
                  "label": "High",
                  "requests": 140,
                  "share": 1.0,
                  "agents": ["codex"]
                }
              ],
              "thinkingCoverage": { "reportedRequests": 140, "totalRequests": 200 },
              "hourly": [0,0,0,0,0,0,0,42,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],
              "dailySeries": [{ "date": "2026-11-25", "requests": 200 }],
              "topSessions": [
                {
                  "sessionId": "codex:abc",
                  "agent": "codex",
                  "title": "查找大肥鱼的AI流窜",
                  "requests": 110,
                  "outputTokens": 20000,
                  "lastActiveAt": "2026-11-25T05:00:00Z",
                  "topModel": "GPT 6.2 Sol",
                  "topEffort": "High",
                  "projectHint": "b"
                }
              ],
              "byPlatform": {
                "codex": {
                  "summary": {
                    "title": "深度攻坚日",
                    "badge": "重装深思派",
                    "oneLiner": "Codex 专场。",
                    "totalRequests": 140,
                    "activeSessions": 3,
                    "activeDays": 1,
                    "totalDays": 1,
                    "peakHour": 7,
                    "peakHourRequests": 30,
                    "cacheHitRate": 0.92,
                    "deltaRequestsPct": 10.0
                  },
                  "platforms": [],
                  "topModels": [],
                  "thinkingEfforts": [],
                  "thinkingCoverage": { "reportedRequests": 140, "totalRequests": 140 },
                  "hourly": [0,0,0,0,0,0,0,30,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],
                  "dailySeries": [{ "date": "2026-11-25", "requests": 140 }],
                  "topSessions": []
                }
              }
            }
            """.trimIndent()
        )

        val parsed = UsageRecapModels.parse(raw)
        assertNotNull(parsed)
        assertEquals("火力全开日", parsed!!.overall.summary.title)
        assertEquals(200L, parsed.overall.summary.totalRequests)
        assertEquals("深度攻坚日", parsed.sliceFor("codex").summary.title)
        assertEquals(140L, parsed.sliceFor("codex").summary.totalRequests)
        assertEquals(listOf("2026-11-25", "2026-11-24"), parsed.availableKeys.keysFor("day"))

        val roundTripped = UsageRecapModels.parse(UsageRecapModels.toJson(parsed))
        assertNotNull(roundTripped)
        assertEquals(parsed.overall.summary.title, roundTripped!!.overall.summary.title)
        assertEquals(parsed.sliceFor("codex").summary.totalRequests, roundTripped.sliceFor("codex").summary.totalRequests)

        // Reject old-gateway fallback payload (`projects[]`)
        val oldFallback = JSONObject("""{"ok": true, "projects": []}""")
        assertNull(UsageRecapModels.parse(oldFallback))
    }

    @Test
    fun sanitizeMarkdownHealsTruncatedUnclosedCodeFenceAndPreservesTrailingMarkdown() {
        val broken = """
            ```text
            | 142 次调度 · 高峰 22:00
            | 平台占比 [██████]
            <truncated 1428 bytes>
            动第一）。
            2. **各平台分布条**：1 条多色圆角堆叠条
            ### 三、网关定时汇总与传输
            - **汇总机制**：每天 23:59
        """.trimIndent()

        val healed = sanitizeMarkdownForDisplay(broken)
        // Must close the fence before the truncated note so trailing Markdown is NOT trapped inside the code fence
        assertTrue(healed.contains("```\n\n> *（原文此处被精简日志截断 1428 字节）*"))
        val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(healed)
        val topTypes = tree.children.map { it.type }
        assertTrue(topTypes.contains(MarkdownElementTypes.CODE_FENCE))
        assertTrue(topTypes.contains(MarkdownElementTypes.ATX_3))
        assertTrue(topTypes.contains(MarkdownElementTypes.BLOCK_QUOTE))
    }

    @Test
    fun extractCodeBlockContentReadsLanguageAndBodyCleanly() {
        val md = """
            ```kotlin
            val longLine = "this is a very long single line inside a fenced code block that wraps cleanly by default"
            println(longLine)
            ```
        """.trimIndent()
        val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(md)
        fun findFence(node: ASTNode): ASTNode? {
            if (node.type == MarkdownElementTypes.CODE_FENCE) return node
            for (c in node.children) findFence(c)?.let { return it }
            return null
        }
        val fence = findFence(tree)
        assertNotNull(fence)
        val extracted = extractCodeBlockContent(md, fence!!, isFence = true)
        assertEquals("kotlin", extracted.language)
        assertTrue(extracted.code.contains("val longLine ="))
        assertTrue(extracted.code.contains("println(longLine)"))
        assertFalse(extracted.code.contains("```"))
    }

    @Test
    fun modelSettingsParsesProfileControlsLastExecutionAndRelayBlockDetection() {
        val agyJson = JSONObject(
            """
            {
              "schemaVersion": 1,
              "ok": true,
              "sessionId": "antigravity:7242ac81",
              "scope": "session",
              "effective": "native",
              "provider": "Antigravity IDE",
              "current": { "modelId": null, "thinking": null },
              "options": [
                { "id": "gemini-4-neon-high", "label": "Gemini 4 Neon (High)", "thinking": [] },
                { "id": "gemini-4-neon-low", "label": "Gemini 4 Neon (Low)", "thinking": [] },
                { "id": "claude-opus-5-5-high", "label": "Claude Opus 5.5 (High)", "thinking": [] }
              ],
              "availability": "read_only",
              "writable": false,
              "controls": { "model": "read_only", "thinking": "profile" },
              "lastExecution": { "modelId": "gemini-4-neon", "thinking": "high", "observedAt": "2026-11-25T06:10:23Z" }
            }
            """.trimIndent()
        )
        val parsed = SessionCapabilities.parseModelSettings(agyJson)
        assertNotNull(parsed)
        assertEquals("read_only", parsed!!.availability)
        assertEquals("profile", parsed.controls.thinking)
        assertEquals("gemini-4-neon-high", SessionCapabilities.resolveActiveProfileOptionId(parsed))
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatModelSettingsBadge(parsed))

        val emptyUnsupported = SessionCapabilities.parseModelSettings(
            JSONObject("""{"current":{"modelId":null,"thinking":null},"options":[],"writable":false}""")
        )!!
        assertEquals("", SessionCapabilities.formatModelSettingsBadge(emptyUnsupported))

        val grouped = SessionCapabilities.groupProfileOptions(parsed.options)
        assertEquals(2, grouped.size)
        assertEquals("Gemini 4 Neon", grouped[0].familyLabel)
        assertEquals(listOf("low", "high"), grouped[0].variants.map { it.effortKey })
        assertEquals(listOf("低", "高"), grouped[0].variants.map { it.effortLabel })

        assertTrue(SessionCapabilities.isRelayRouteBlocked("此入口用于查看会话和发文字消息"))
        assertFalse(SessionCapabilities.isRelayRouteBlocked("网络超时"))
    }

    @Test
    fun taskNotificationTrackerDetectsRunningAndUserSentCompletionsWithoutDuplicates() {
        val t0 = 1_000_000L
        // 1. Observe running Codex session
        val r1 = TaskNotificationTracker.evaluateTransitions(
            trackedJson = "",
            sessions = listOf(
                TaskNotificationTracker.SessionSnapshot("codex:1", "codex", "修复中继压缩", "running", "", t0)
            ),
            nowMs = t0
        )
        assertTrue(r1.completed.isEmpty())

        // 2. Session finishes -> idle -> triggers 1 completion alert
        val r2 = TaskNotificationTracker.evaluateTransitions(
            trackedJson = r1.updatedTrackedJson,
            sessions = listOf(
                TaskNotificationTracker.SessionSnapshot("codex:1", "codex", "修复中继压缩", "idle", "已上线 gzip", t0 + 12_000L)
            ),
            nowMs = t0 + 12_000L
        )
        assertEquals(1, r2.completed.size)
        assertEquals("codex:1", r2.completed[0].sessionId)
        assertEquals("已上线 gzip", r2.completed[0].detail)
        assertFalse(r2.completed[0].isError)

        // 3. Subsequent poll while still idle does NOT duplicate
        val r3 = TaskNotificationTracker.evaluateTransitions(
            trackedJson = r2.updatedTrackedJson,
            sessions = listOf(
                TaskNotificationTracker.SessionSnapshot("codex:1", "codex", "修复中继压缩", "idle", "已上线 gzip", t0 + 12_000L)
            ),
            nowMs = t0 + 24_000L
        )
        assertTrue(r3.completed.isEmpty())

        // 4. User sends message -> tracked immediately -> finishes after 6s -> alerts once
        val sentJson = TaskNotificationTracker.recordUserSent(r3.updatedTrackedJson, "antigravity:2", "antigravity", "首页改版", t0 + 30_000L)
        val r4 = TaskNotificationTracker.evaluateTransitions(
            trackedJson = sentJson,
            sessions = listOf(
                TaskNotificationTracker.SessionSnapshot("antigravity:2", "antigravity", "首页改版", "idle", "已改完首页", t0 + 36_000L)
            ),
            nowMs = t0 + 36_000L
        )
        assertEquals(1, r4.completed.size)
        assertEquals("antigravity:2", r4.completed[0].sessionId)
    }

    @Test
    fun tokenBreakdownReconcilesIncludesCacheReadAndAsReportedWithoutDoubleCountingThinking() {
        val codex = RecapPlatformItem(
            agent = "codex",
            requests = 140L,
            share = 0.7,
            inputTokens = 1_000_000L,
            cachedInputTokens = 920_000L,
            outputTokens = 25_000L,
            thinkingTokens = 8_000L,
            cacheHitRate = 0.92,
            activeSessions = 3,
            inputBasis = "includes_cache_read"
        )
        val agy = RecapPlatformItem(
            agent = "antigravity",
            requests = 60L,
            share = 0.3,
            inputTokens = 100_000L,
            cachedInputTokens = 400_000L,
            outputTokens = 30_000L,
            thinkingTokens = 12_000L,
            cacheHitRate = 0.80,
            activeSessions = 2,
            inputBasis = "as_reported"
        )

        val codexBreakdown = codex.tokenBreakdown()
        assertEquals(80_000L, codexBreakdown.freshInputTokens)
        assertEquals(920_000L, codexBreakdown.cachedInputTokens)
        assertEquals(1_000_000L, codexBreakdown.totalInputTokens)
        assertEquals(25_000L, codexBreakdown.outputTokens)
        assertEquals(8_000L, codexBreakdown.thinkingTokens)
        assertEquals(1_025_000L, codexBreakdown.totalTokens)
        assertEquals(0.92, codexBreakdown.cacheHitRate!!, 1e-6)

        val agyBreakdown = agy.tokenBreakdown()
        assertEquals(100_000L, agyBreakdown.freshInputTokens)
        assertEquals(400_000L, agyBreakdown.cachedInputTokens)
        assertEquals(500_000L, agyBreakdown.totalInputTokens)
        assertEquals(30_000L, agyBreakdown.outputTokens)
        assertEquals(12_000L, agyBreakdown.thinkingTokens)
        assertEquals(530_000L, agyBreakdown.totalTokens)
        assertEquals(0.80, agyBreakdown.cacheHitRate!!, 1e-6)

        val agg = UsageRecapModels.aggregateTokenBreakdown(listOf(codex, agy))
        assertEquals(180_000L, agg.freshInputTokens)
        assertEquals(1_320_000L, agg.cachedInputTokens)
        assertEquals(1_500_000L, agg.totalInputTokens)
        assertEquals(55_000L, agg.outputTokens)
        assertEquals(20_000L, agg.thinkingTokens)
        assertEquals(1_555_000L, agg.totalTokens)
        assertEquals(0.88, agg.cacheHitRate!!, 1e-6)

        val byTotal = UsageRecapModels.computePlatformShares(listOf(agy, codex), RecapPlatformMetric.TOTAL_TOKENS)
        assertEquals(listOf("codex", "antigravity"), byTotal.map { it.item.agent })
        assertEquals(1_025_000.0 / 1_555_000.0, byTotal[0].share, 1e-6)

        val byOutput = UsageRecapModels.computePlatformShares(listOf(codex, agy), RecapPlatformMetric.OUTPUT_TOKENS)
        assertEquals(listOf("antigravity", "codex"), byOutput.map { it.item.agent })
        assertEquals(30_000.0 / 55_000.0, byOutput[0].share, 1e-6)

        val byRequests = UsageRecapModels.computePlatformShares(listOf(agy, codex), RecapPlatformMetric.REQUESTS)
        assertEquals(listOf("codex", "antigravity"), byRequests.map { it.item.agent })
        assertEquals(0.7, byRequests[0].share, 1e-6)

        assertEquals(
            "2026-11-28 · 北京时间",
            UsageRecapModels.formatRangeLabel("2026-11-28", "2026-11-28", "Asia/Shanghai")
        )
        assertEquals(
            "2026-11-01 ~ 2026-11-28 · 北京时间",
            UsageRecapModels.formatRangeLabel("2026-11-01", "2026-11-28", "Asia/Shanghai")
        )
        assertEquals(
            "2026-11-28 · UTC",
            UsageRecapModels.formatRangeLabel("2026-11-28", "2026-11-28", "UTC")
        )
    }
}
