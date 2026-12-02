package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class RunProgressContractTest {

    @Test
    fun parsesCodexV11ProgressWithTimingApprovalChangesAndSubagents() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "codex:01a17806",
            "platform" to "codex",
            "turnId" to "turn-99",
            "status" to "running",
            "turnStartedAt" to "2026-11-25T02:05:10.000Z",
            "activeStepStartedAt" to "2026-11-25T02:08:40.000Z",
            "lastEventAt" to "2026-11-25T02:10:15.200Z",
            "updatedAt" to "2026-11-25T02:10:15.200Z",
            "waitReason" to "tool",
            "waitDetail" to "执行回归测试",
            "phase" to "verification",
            "goal" to mapOf(
                "title" to "完成会话遥测网关采集与中继 304 透传",
                "detail" to "保持四平台统一口径并验证真机回读",
                "status" to "active",
                "mode" to "long_goal"
            ),
            "focus" to "正在复核分桶守恒与索引计数",
            "pendingApproval" to mapOf(
                "kind" to "user_input",
                "title" to "等待确认下一步方案",
                "summary" to "是否立即合并分支并重启正式网关？",
                "at" to "2026-11-25T02:10:12.000Z"
            ),
            "steps" to listOf(
                mapOf("id" to "s1", "title" to "完成三平台采集器", "status" to "done"),
                mapOf("id" to "s2", "title" to "验证中继 ETag 304", "status" to "in_progress", "note" to "零字节正文")
            ),
            "subagents" to listOf(
                mapOf(
                    "id" to "sub-1",
                    "label" to "独立审查员",
                    "status" to "running",
                    "summary" to "核对缓存失效",
                    "startedAt" to "2026-11-25T02:09:00.000Z"
                )
            ),
            "activities" to listOf(
                mapOf(
                    "id" to "act-1",
                    "title" to "复跑最终候选并独立对账真实 Codex 源文件计数",
                    "state" to "returned",
                    "summary" to "39/39 通过",
                    "durationMs" to 4820L
                )
            ),
            "changes" to mapOf(
                "files" to listOf(
                    mapOf("path" to "gateway/application/session-telemetry.mjs", "basename" to "session-telemetry.mjs", "op" to "edit", "count" to 3)
                ),
                "commits" to listOf(
                    mapOf("sha" to "e359d88", "summary" to "接入三平台会话遥测与条件缓存")
                ),
                "docs" to listOf(
                    mapOf("path" to "docs/designs/run-progress-contract.md", "title" to "跨平台运行进度契约 v1.1")
                )
            )
        )

        val parsed = RunProgressModels.parseProgressMap(raw, "codex")
        assertEquals(2, parsed.schemaVersion)
        assertEquals("codex", parsed.platform)
        assertEquals("2026-11-25T02:05:10.000Z", parsed.turnStartedAt)
        assertEquals("2026-11-25T02:10:15.200Z", parsed.lastEventAt)
        assertEquals("tool", parsed.waitReason)
        assertEquals("执行回归测试", parsed.waitDetail)
        assertEquals("验证", RunProgressModels.phaseLabel(parsed.phase))
        val goal = parsed.goal
        assertNotNull(goal)
        assertEquals("完成会话遥测网关采集与中继 304 透传", goal?.title)
        assertEquals("进行中", RunProgressModels.goalStatusLabel(goal?.status))
        assertNotNull(parsed.pendingApproval)
        assertEquals("等待确认下一步方案", parsed.pendingApproval?.title)
        // pendingApproval takes highest headline priority
        assertEquals("等待确认下一步方案", RunProgressModels.resolveCompactHeadline(parsed, "running"))
        assertEquals(2, parsed.steps.size)
        assertEquals(1, parsed.doneStepsCount)
        assertEquals("s2", parsed.activeStep?.id)
        assertEquals(1, parsed.subagents.size)
        assertEquals("2026-11-25T02:09:00.000Z", parsed.subagents[0].startedAt)
        assertEquals(1, parsed.activities.size)
        assertEquals(4820L, parsed.activities[0].durationMs)
        val changes = parsed.changes
        assertNotNull(changes)
        assertEquals("改动 1 文件 · 1 提交 · 1 文档", changes?.summaryChipLabel())

        // Subsequent full snapshot omitting pendingApproval clears it cleanly
        val cleared = RunProgressModels.parseProgressMap(
            mapOf(
                "schemaVersion" to 2,
                "sessionId" to "codex:01a17806",
                "platform" to "codex",
                "status" to "running",
                "focus" to "已确认，继续执行"
            ),
            "codex",
            parsed
        )
        assertNull(cleared.pendingApproval)
        assertEquals("已确认，继续执行", RunProgressModels.resolveCompactHeadline(cleared, "running"))
    }

    @Test
    fun formatsElapsedWaitAndCountdowns() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "codex:main",
            "platform" to "codex",
            "status" to "running",
            "turnStartedAt" to "2026-11-25T02:00:00.000Z",
            "lastEventAt" to "2026-11-25T02:01:00.000Z",
            "focus" to "模型推理"
        )
        val parsed = RunProgressModels.parseProgressMap(raw, "codex")
        assertEquals("模型推理", RunProgressModels.resolveCompactHeadline(parsed, "running"))

        val nowMs = PocketModels.parseIsoMs("2026-11-25T02:02:18.000Z")
        assertEquals("02:18", RunProgressModels.formatElapsedMmSs(parsed.turnStartedAt, nowMs))
        assertEquals("2m18s", RunProgressModels.formatElapsedCompact(parsed.turnStartedAt, nowMs))
        assertTrue(RunProgressModels.isStaleWait(parsed.lastEventAt, nowMs))
        assertEquals(78L, RunProgressModels.staleWaitSeconds(parsed.lastEventAt, nowMs))
        assertFalse(RunProgressModels.isStaleWait("2026-11-25T02:02:00.000Z", nowMs))
        assertEquals("2小时27分后", RunProgressModels.formatCountdown("2026-11-25T04:30:00.000Z", nowMs))
    }

    @Test
    fun mergesLegacyActivityAndPlanAndResolvesHeadlinePriority() {
        val afterTools = RunProgressModels.mergeLegacyActivities(
            existing = null,
            platform = "antigravity",
            activities = listOf(
                LiveToolActivity("t1", "读取文件 WorkbenchChatChrome.kt", "returned", "502 行", 90L),
                LiveToolActivity("t2", "运行 Android 构建或测试", "running", ":app:testDebugUnitTest", null)
            )
        )
        assertNull(afterTools.goal)
        assertEquals(2, afterTools.activities.size)
        assertEquals("运行 Android 构建或测试", RunProgressModels.resolveCompactHeadline(afterTools, "running"))

        val afterPlan = RunProgressModels.mergeLegacyPlan(
            existing = afterTools,
            platform = "antigravity",
            steps = listOf(
                WorkbenchModels.PlanStepItem("p1", "梳理信息层级", "completed"),
                WorkbenchModels.PlanStepItem("p2", "实现三态进度抽屉", "in_progress")
            )
        )
        assertEquals(1, afterPlan.doneStepsCount)
        assertEquals(2, afterPlan.activities.size)
        assertEquals("实现三态进度抽屉", RunProgressModels.resolveCompactHeadline(afterPlan, "running"))
        assertTrue(afterPlan.hasRichContent)
    }

    @Test
    fun fixturesCoverCodexAndAntigravityV11() {
        val codex = RunProgressModels.fixtureProgress("codex")
        assertNotNull(codex.goal)
        assertNotNull(codex.changes)
        assertTrue(codex.subagents.isNotEmpty())
        assertTrue(codex.activities.size >= 4)

        val ag = RunProgressModels.fixtureProgress("antigravity")
        assertNull(ag.goal)
        assertNotNull(ag.focus)
        assertNotNull(ag.changes)
        assertEquals(2, ag.doneStepsCount)
    }

    @Test
    fun sameTurnSparseSnapshotPreservesGoalStepsToolsAndRoundTripsJson() {
        val full = RunProgressModels.parseProgressJson(
            org.json.JSONObject(
                """
                {
                  "schemaVersion": 2,
                  "sessionId": "antigravity:test-1",
                  "platform": "antigravity",
                  "turnId": "turn-a",
                  "status": "running",
                  "turnStartedAt": "2026-11-25T08:40:00.000Z",
                  "headline": "\"Diagnosing run-progress loss",
                  "focus": "\"Diagnosing run-progress loss on chat switch\"",
                  "goal": { "title": "保持运行态不丢失", "status": "active" },
                  "steps": [
                    { "id": "s1", "title": "定位根因", "status": "done" },
                    { "id": "s2", "title": "本地缓存合并", "status": "in_progress" }
                  ],
                  "activities": [
                    { "id": "a1", "title": "读取文件", "state": "returned", "durationMs": 1200 }
                  ]
                }
                """.trimIndent()
            )
        )
        assertEquals("Diagnosing run-progress loss", full.headline)
        assertEquals("Diagnosing run-progress loss on chat switch", full.focus)
        assertEquals(2, full.steps.size)
        assertEquals(1, full.activities.size)

        // Sparse reconnect full snapshot on SAME turn must NOT wipe goal / focus / steps / activities
        val sparseReconnect = RunProgressModels.parseProgressJson(
            org.json.JSONObject(
                """
                {
                  "schemaVersion": 2,
                  "sessionId": "antigravity:test-1",
                  "platform": "antigravity",
                  "turnId": "turn-a",
                  "status": "running",
                  "turnStartedAt": "2026-11-25T08:40:00.000Z",
                  "steps": [],
                  "activities": []
                }
                """.trimIndent()
            ),
            fallbackPlatform = "antigravity",
            existing = full
        )
        assertEquals("保持运行态不丢失", sparseReconnect.goal?.title)
        assertEquals("Diagnosing run-progress loss on chat switch", sparseReconnect.focus)
        assertEquals(2, sparseReconnect.steps.size)
        assertEquals(1, sparseReconnect.activities.size)

        // Round-trip through toJson for PocketStore persistence
        val rt = RunProgressModels.parseProgressJson(RunProgressModels.toJson(sparseReconnect))
        assertEquals("保持运行态不丢失", rt.goal?.title)
        assertEquals(2, rt.steps.size)
        assertEquals(1, rt.activities.size)

        // Distinct NEW turn cleanly resets prior turn's steps & activities
        val nextTurn = RunProgressModels.parseProgressJson(
            org.json.JSONObject(
                """
                {
                  "schemaVersion": 2,
                  "sessionId": "antigravity:test-1",
                  "platform": "antigravity",
                  "turnId": "turn-b",
                  "status": "running",
                  "turnStartedAt": "2026-11-25T08:50:00.000Z",
                  "steps": [],
                  "activities": []
                }
                """.trimIndent()
            ),
            fallbackPlatform = "antigravity",
            existing = rt
        )
        assertNull(nextTurn.goal)
        assertTrue(nextTurn.steps.isEmpty())
        assertTrue(nextTurn.activities.isEmpty())
    }
}
