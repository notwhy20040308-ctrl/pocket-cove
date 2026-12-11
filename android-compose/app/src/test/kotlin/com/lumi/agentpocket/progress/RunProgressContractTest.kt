package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Composable
import com.lumi.agentpocket.ui.contract.extension.RunProgressExtension
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.json.JSONObject

class RunProgressContractTest {

    private val fakePipelineExtension = object : RunProgressExtension {
        override val extensionKey: String = "custom_ext"

        override fun hasContent(payload: Map<String, Any?>): Boolean =
            !(payload["pipeline"] as? List<*>).isNullOrEmpty() || !(payload["upcomingTimers"] as? List<*>).isNullOrEmpty()

        @Suppress("UNCHECKED_CAST")
        override fun resolveCompactHeadline(payload: Map<String, Any?>): String? =
            (payload["pipeline"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                ?.firstOrNull { it["status"] == "in_progress" }
                ?.get("label")
                ?.toString()

        @Suppress("UNCHECKED_CAST")
        override fun formatArchivedTrace(payload: Map<String, Any?>, context: Context?): String? {
            val steps = (payload["pipeline"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()
            if (steps.isEmpty()) return null
            return steps.joinToString("\n", prefix = "Turn pipeline\n") { step ->
                val status = if (step["status"] == "done") "Done" else "Running"
                val dur = (step["durationMs"] as? Number)?.toLong()?.let(RunProgressModels::formatDurationCompact).orEmpty()
                listOf(step["label"].toString(), status, dur).filter { it.isNotEmpty() }.joinToString(" · ")
            }
        }

        override fun needsLiveCountdownTicker(payload: Map<String, Any?>, nowMs: Long): Boolean =
            !(payload["upcomingTimers"] as? List<*>).isNullOrEmpty()

        @Composable
        override fun InlineBlock(payload: Map<String, Any?>, nowMs: Long, onClick: () -> Unit) = Unit

        @Composable
        override fun DetailBlock(payload: Map<String, Any?>, nowMs: Long) = Unit
    }

    @Before
    fun setUp() {
        PocketExtensionRegistry.clearForTest()
    }

    @After
    fun tearDown() {
        PocketExtensionRegistry.clearForTest()
    }

    @Test
    fun reopenedExtensionReplyUsesItsOwnArchivedPipeline() {
        PocketExtensionRegistry.registerRunProgressPlugin(fakePipelineExtension)
        val session = "custom_ext:main"
        val live = JSONObject("""{"platform":"custom_ext","turnId":"run-a","custom_ext":{"pipeline":[
            {"id":"tool","phase":"tool","label":"cmd","status":"in_progress"}]}}""")
        val parsedLive = RunProgressModels.parseProgressJson(live)
        assertTrue(parsedLive.extensions.containsKey("custom_ext"))
        assertTrue(parsedLive.hasRichContent)
        assertEquals("cmd", RunProgressModels.resolveCompactHeadline(parsedLive, "running"))

        val history = JSONObject("""{"turns":[{"id":"ext-pr:a","role":"assistant","status":"final","text":"完成"}]}""")
        val reply = PocketModels.buildMapFromServer(session, history).turns.single()
        assertTrue(reply.canViewProcess())
        val trace = JSONObject("""{"sessionId":"custom_ext:main","messageId":"ext-pr:a","availability":"recorded",
            "tools":[],"custom_ext":{"pipeline":[
            {"id":"save","phase":"persist","label":"保存","status":"done","durationMs":0},
            {"id":"tool","phase":"tool","label":"cmd","status":"done","durationMs":4300}]}}""")
        assertEquals("Turn pipeline\n保存 · Done · 0ms\ncmd · Done · 4.3s", turnProcessDetail(session, reply.id, trace).text)
        assertEquals("Turn process trace unavailable", turnProcessDetail(session, "ext-pr:b", trace).text)
    }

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
                    mapOf("path" to "docs/designs/run-progress-contract-20261125.md", "title" to "跨平台运行进度契约 v1.1")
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
    fun parsesExtensionPipelineTimersRoundTripsJsonAndFormatsElapsedWaitAndCountdowns() {
        PocketExtensionRegistry.registerRunProgressPlugin(fakePipelineExtension)
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "custom_ext:main",
            "platform" to "custom_ext",
            "status" to "running",
            "turnStartedAt" to "2026-11-25T02:00:00.000Z",
            "lastEventAt" to "2026-11-25T02:01:00.000Z",
            "custom_ext" to mapOf(
                "pipeline" to listOf(
                    mapOf("id" to "input", "phase" to "input", "label" to "接收消息", "status" to "done", "durationMs" to 0L),
                    mapOf("id" to "compile", "phase" to "compile", "label" to "编译上下文", "status" to "done", "durationMs" to 2735L),
                    mapOf("id" to "model", "phase" to "model", "label" to "模型推理", "status" to "in_progress")
                ),
                "upcomingTimers" to listOf(
                    mapOf("id" to "t-1", "title" to "07:20 天气提醒", "dueAt" to "2026-11-25T04:30:00.000Z")
                )
            )
        )
        val parsed = RunProgressModels.parseProgressMap(raw, "custom_ext")
        assertNotNull(parsed.extensions["custom_ext"])
        assertEquals("模型推理", RunProgressModels.resolveCompactHeadline(parsed, "running"))
        assertTrue(parsed.hasRichContent)
        val blocks = PocketExtensionRegistry.matchingRunProgressBlocks(parsed.platform, parsed.extensions)
        assertEquals(1, blocks.size)
        assertTrue(blocks.single().first.needsLiveCountdownTicker(blocks.single().second, 0L))

        val roundTripped = RunProgressModels.parseProgressJson(RunProgressModels.toJson(parsed))
        assertNotNull(roundTripped.extensions["custom_ext"])
        assertEquals("模型推理", RunProgressModels.resolveCompactHeadline(roundTripped, "running"))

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

    @Test
    fun crossing48PreservesAllLiveActivitiesObservedCountAndOrdinals() {
        fun frame(range: IntRange, observed: Int): Map<String, Any?> = mapOf(
            "schemaVersion" to 2,
            "sessionId" to "codex:long-turn",
            "platform" to "codex",
            "turnId" to "turn-long",
            "status" to "running",
            "turnStartedAt" to "2026-12-07T08:00:00.000Z",
            "observedActivityCount" to observed,
            "activities" to range.map { ord ->
                mapOf(
                    "id" to "call-$ord",
                    "activityOrdinal" to ord,
                    "title" to "Step $ord",
                    "state" to if (ord == observed) "running" else "returned",
                    "toolKind" to "read",
                    "target" to "File$ord.kt"
                )
            }
        )

        val first40 = RunProgressModels.parseProgressMap(frame(1..40, 40), "codex")
        assertEquals(40, first40.activities.size)
        assertEquals(40, first40.observedActivityCount)
        assertTrue(RunProgressModels.isCompleteTurnActivities(first40.activities, first40.observedActivityCount))

        // Compact sliding window #21..#60 crosses 48 without truncating #1..#20
        val reached60 = RunProgressModels.parseProgressMap(frame(21..60, 60), "codex", existing = first40)
        assertEquals(60, reached60.activities.size)
        assertEquals(60, reached60.observedActivityCount)
        assertEquals(1, reached60.activities.first().activityOrdinal)
        assertEquals(60, reached60.activities.last().activityOrdinal)
        assertTrue(RunProgressModels.isCompleteTurnActivities(reached60.activities, reached60.observedActivityCount))

        val completeMeta = resolveActivityWindowMeta(reached60.activities, reached60.observedActivityCount, hasCompleteTurnSource = false)
        assertEquals(ActivityCountAuthority.COMPLETE_TURN, completeMeta.authority)
        assertEquals(60, completeMeta.knownTotalCount)
        assertTrue(completeMeta.hasAbsoluteOrdinals)

        // Gap on reconnect (#136..#175): observed total is 175, local set is incomplete -> triggers full-turn fetch
        val afterGap = RunProgressModels.parseProgressMap(frame(136..175, 175), "codex", existing = reached60)
        assertEquals(100, afterGap.activities.size)
        assertEquals(175, afterGap.observedActivityCount)
        assertFalse(RunProgressModels.isCompleteTurnActivities(afterGap.activities, afterGap.observedActivityCount))

        val gapMeta = resolveActivityWindowMeta(afterGap.activities, afterGap.observedActivityCount, hasCompleteTurnSource = false)
        assertEquals(ActivityCountAuthority.OBSERVED_WINDOW, gapMeta.authority)
        assertEquals(175, gapMeta.knownTotalCount)
        assertTrue(gapMeta.hasAbsoluteOrdinals)

        val preview = resolveLiveToolPreviewWindow(
            effectiveTools = afterGap.activities,
            maxVisible = 3,
            observedActivityCount = afterGap.observedActivityCount,
            allowImplicitOrdinals = false
        )
        assertEquals(175, preview.knownTotalSteps)
        assertEquals(173, preview.startStep)
        assertEquals(175, preview.endStep)
        assertEquals(listOf(173, 174, 175), preview.steps.map { it.absoluteOrdinal })
    }

    @Test
    fun unanchoredWindowDoesNotClaimTotalCountOrFabricateOrdinals() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "codex:mid-join",
            "platform" to "codex",
            "turnId" to "turn-mid",
            "status" to "running",
            "activities" to (1..40).map { i ->
                mapOf(
                    "id" to "tail-$i",
                    "title" to "Read file $i",
                    "state" to "returned",
                    "toolKind" to "read",
                    "target" to "Tail$i.kt"
                )
            }
        )
        val parsed = RunProgressModels.parseProgressMap(raw, "codex")
        assertNull(parsed.observedActivityCount)
        assertEquals(40, parsed.activities.size)
        assertTrue(parsed.activities.all { it.activityOrdinal == null })

        val meta = resolveActivityWindowMeta(parsed.activities, parsed.observedActivityCount, hasCompleteTurnSource = false)
        assertEquals(ActivityCountAuthority.RECENT_WINDOW_ONLY, meta.authority)
        assertNull(meta.knownTotalCount)
        assertFalse(meta.hasAbsoluteOrdinals)

        val preview = resolveLiveToolPreviewWindow(
            effectiveTools = parsed.activities,
            maxVisible = 3,
            observedActivityCount = parsed.observedActivityCount,
            allowImplicitOrdinals = false
        )
        assertNull(preview.knownTotalSteps)
        assertFalse(preview.hasAbsoluteOrdinals)
        assertEquals(40, preview.windowCount)
        assertTrue(preview.steps.all { it.absoluteOrdinal == null })

        val groups = buildChronologicalActivityGroups(parsed.activities, allowImplicitOrdinals = false)
        assertEquals(1, groups.size)
        assertFalse(groups.single().hasAbsoluteOrdinals)
    }

    @Test
    fun reconnectPreservesNativeIdsAndOrdinalsAndTurnSwitchResetsCleanly() {
        val initial = RunProgressModels.parseProgressMap(
            mapOf(
                "schemaVersion" to 2,
                "sessionId" to "antigravity:s1",
                "platform" to "antigravity",
                "turnId" to "ag-100",
                "status" to "running",
                "observedActivityCount" to 52,
                "activities" to (13..52).map { ord ->
                    mapOf(
                        "id" to "ag-call-$ord",
                        "activityOrdinal" to ord,
                        "title" to "Tool $ord",
                        "state" to "returned",
                        "durationMs" to 250L
                    )
                }
            ),
            "antigravity"
        )

        // Sparse reconnect + stale replay trying to regress returned -> running must keep state, ordinal, count
        val replayed = RunProgressModels.parseProgressMap(
            mapOf(
                "schemaVersion" to 2,
                "sessionId" to "antigravity:s1",
                "platform" to "antigravity",
                "turnId" to "ag-100",
                "status" to "running",
                "activities" to listOf(
                    mapOf("id" to "ag-call-52", "title" to "Tool 52", "state" to "running")
                )
            ),
            "antigravity",
            existing = initial
        )
        assertEquals(52, replayed.observedActivityCount)
        val act52 = replayed.activities.last()
        assertEquals("ag-call-52", act52.id)
        assertEquals("returned", act52.state)
        assertEquals(52, act52.activityOrdinal)
        assertEquals(250L, act52.durationMs)

        // JSON persistence round-trip preserves observedActivityCount and activityOrdinal
        val roundTripped = RunProgressModels.parseProgressJson(RunProgressModels.toJson(replayed))
        assertEquals(52, roundTripped.observedActivityCount)
        assertEquals(13, roundTripped.activities.first().activityOrdinal)
        assertEquals(52, roundTripped.activities.last().activityOrdinal)

        // Switching to a new turn wipes prior turn's count and activities
        val nextTurn = RunProgressModels.parseProgressMap(
            mapOf(
                "schemaVersion" to 2,
                "sessionId" to "antigravity:s1",
                "platform" to "antigravity",
                "turnId" to "ag-200",
                "status" to "running",
                "activities" to listOf(
                    mapOf("id" to "ag-next-1", "activityOrdinal" to 1, "title" to "Fresh", "state" to "running")
                ),
                "observedActivityCount" to 1
            ),
            "antigravity",
            existing = roundTripped
        )
        assertEquals(1, nextTurn.observedActivityCount)
        assertEquals(listOf("ag-next-1"), nextTurn.activities.map { it.id })
        assertEquals(listOf(1), nextTurn.activities.map { it.activityOrdinal })
    }

    @Test
    fun fullTurnToolsParseAlignByNativeIdRespectPartialAndResolveAnchor() {
        val toolsArray = org.json.JSONArray()
        for (i in 1..175) {
            toolsArray.put(
                JSONObject()
                    .put("id", "native-$i")
                    .put("title", "Read $i")
                    .put("status", "returned")
                    .put("toolKind", "read")
                    .put("target", "Src$i.kt")
                    .put("durationMs", 50L)
            )
        }
        val recordedJson = JSONObject()
            .put("sessionId", "codex:s-full")
            .put("messageId", "msg-user-1")
            .put("availability", "recorded")
            .put("complete", false)
            .put("tools", toolsArray)
        val recordedDetail = turnProcessDetail("codex:s-full", "msg-user-1", recordedJson)
        assertEquals(175, recordedDetail.tools.size)
        assertEquals(1, recordedDetail.tools.first().activityOrdinal)
        assertEquals(175, recordedDetail.tools.last().activityOrdinal)
        assertEquals("read", recordedDetail.tools.first().toolKind)

        // Align fetched 175 tools with live tail (#136..#175 + newly arrived #176) by stable native ID
        val liveTail = (136..176).map { i ->
            LiveToolActivity(
                id = "native-$i",
                name = "Read $i",
                state = if (i == 176) "running" else "returned",
                activityOrdinal = i
            )
        }
        val aligned = RunProgressModels.mergeFullTurnWithLiveActivities(recordedDetail, liveTail, active = true)
        assertNotNull(aligned)
        assertEquals(176, aligned!!.size)
        assertEquals((1..176).toList(), aligned.map { it.activityOrdinal })
        assertEquals("running", aligned.last().state)

        // Partial view=tools response must NOT fabricate #1..#N ordinals
        val partialJson = JSONObject()
            .put("sessionId", "antigravity:s-part")
            .put("messageId", "ag-50")
            .put("availability", "partial")
            .put("complete", false)
            .put("tools", org.json.JSONArray().put(JSONObject().put("id", "p-1").put("title", "Run").put("status", "returned")))
        val partialDetail = turnProcessDetail("antigravity:s-part", "ag-50", partialJson)
        assertEquals(TurnToolAvailability.Partial, partialDetail.availability)
        assertNull(partialDetail.tools.single().activityOrdinal)

        // Cross-turn guard rejects stale completed previous turn when active live IDs do not overlap
        val staleCompleted = TurnProcessDetail(
            text = "",
            tools = listOf(LiveToolActivity("old-turn-1", "Old", "returned", activityOrdinal = 1)),
            complete = true,
            availability = TurnToolAvailability.Recorded
        )
        assertNull(
            RunProgressModels.mergeFullTurnWithLiveActivities(
                fetched = staleCompleted,
                live = listOf(LiveToolActivity("new-turn-1", "New", "running", activityOrdinal = 1)),
                active = true
            )
        )

        // Anchor resolution: AG active turn uses turnId; Codex uses formal user/assistant id and skips local optimistic
        val agSnap = RunProgressModels.RunProgressSnapshot(platform = "antigravity", turnId = "ag-320")
        assertEquals("ag-320", RunProgressModels.resolveRunProgressTraceMessageId(emptyList(), agSnap, active = true))

        val codexTurns = PocketModels.buildMapFromServer(
            "codex:s-full",
            JSONObject(
                """{"turns":[
                    {"id":"u-1","role":"user","status":"final","text":"old"},
                    {"id":"a-1","role":"assistant","status":"final","text":"done"},
                    {"id":"u-2","role":"user","status":"final","text":"running now"}
                ]}"""
            )
        ).turns
        val codexSnap = RunProgressModels.RunProgressSnapshot(platform = "codex", turnId = "turn-uuid-2")
        assertEquals("u-2", RunProgressModels.resolveRunProgressTraceMessageId(codexTurns, codexSnap, active = true))

        val optimisticTurns = PocketModels.buildMapFromServer(
            "codex:s-full",
            JSONObject(
                """{"turns":[
                    {"id":"u-1","role":"user","status":"final","text":"old"},
                    {"id":"a-1","role":"assistant","status":"final","text":"done"},
                    {"id":"u-2","role":"user","status":"final","text":"running now"},
                    {"id":"local-op-3","role":"user","status":"sending","text":"sending"}
                ]}"""
            )
        ).turns
        assertNull(RunProgressModels.resolveRunProgressTraceMessageId(optimisticTurns, codexSnap, active = true))
    }
}
