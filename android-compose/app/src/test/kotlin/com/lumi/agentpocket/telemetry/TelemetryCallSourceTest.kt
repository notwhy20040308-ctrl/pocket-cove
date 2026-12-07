package com.lumi.agentpocket

import java.time.LocalDate
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TelemetryCallSourceTest {
    private fun step(id: String, vararg fields: Pair<String, Any>) = JSONObject().apply {
        put("stepId", id)
        put("createdAt", "2026-11-28T10:00:00Z")
        fields.forEach { (key, value) -> put(key, value) }
    }

    private fun snapshot(vararg rows: JSONObject) = SessionTelemetryModels.parseSessionTelemetry(
        JSONObject().put("source", "subagent").put("stepsPage",
            JSONObject().put("items", JSONArray(rows.toList())))
    )

    @Test fun readsOptionalWireFieldsAndPrefersTheExplicitFlag() {
        val rows = snapshot(
            step("a", "isSubagent" to true, "subagentRole" to "  校对  "),
            step("b", "isSubagent" to true, "subagentRole" to JSONObject.NULL),
            step("c", "isSubagent" to false, "agentKind" to "subagent", "subagentRole" to "校对"),
            step("d", "source" to "rollout", "actorRole" to "assistant"),
            step("e")
        ).stepsPage!!.items
        assertEquals(listOf("子代理 · 校对", "子代理", null, null, null), rows.map { it.subagentBadge })
        assertNull(rows[2].subagentRole)
        assertEquals("main", rows[2].agentKind)
    }

    @Test fun readsLegacyMarkersOnlyOnTheCall() {
        val rows = snapshot(
            step("a", "agentKind" to "subagent", "agentLabel" to "子代理 #2"),
            step("b", "agentKind" to "swarm_worker"),
            step("c", "actorRole" to "subagent"),
            step("d", "source" to "subagent"),
            step("e", "subagent" to true),
            step("f", "subagent" to JSONObject().put("role", "索引")),
            step("g", "source" to JSONObject().put("subagent", JSONObject().put("thread_spawn",
                JSONObject().put("agent_role", "审查")))),
            step("h", "agentKind" to "side_question", "subagent" to false),
            step("i", "isSubagent" to true, "actorRole" to "评审"),
            step("j", "isSubagent" to true, "actorRole" to "assistant"),
            step("k", "source" to """{"subagent":{"thread_spawn":{"agent_role":"整理"}}}""")
        ).stepsPage!!.items
        assertEquals(listOf("子代理", "子代理", "子代理", "子代理", "子代理", "子代理 · 索引", "子代理 · 审查", null,
            "子代理 · 评审", "子代理", "子代理 · 整理"),
            rows.map { it.subagentBadge })
    }

    @Test fun mixedOriginsAcrossPagesFilterRowsCountsAndTotalsTogether() {
        val first = snapshot(step("a", "cacheHitPct" to 10, "durationMs" to 1000))
        val next = snapshot(
            step("b", "isSubagent" to true, "agentId" to "worker-a", "agentLabel" to "甲",
                "cacheHitPct" to 70, "durationMs" to 3500),
            step("c", "agentKind" to "subagent", "agentId" to "worker-b", "agentLabel" to "乙",
                "createdAt" to "2026-11-27T10:00:00Z")
        ).stepsPage!!
        val merged = SessionTelemetryModels.mergeOlderSteps(first, next)!!.stepsPage!!
        val days = groupCallDays(merged.items, ZoneOffset.UTC)
        val choices = callSourceChoices(days)
        assertEquals(listOf("全部", "主会话", "子代理", "甲", "乙"), choices.map { it.label })
        assertEquals(CallSummary(3, 40.0, 4500), summarizeCalls(days.fromSource(choices[0])))
        assertEquals(CallSummary(1, 10.0, 1000), summarizeCalls(days.fromSource(choices[1])))
        assertEquals(CallSummary(2, 70.0, 3500), summarizeCalls(days.fromSource(choices[2])))
        assertEquals(listOf("c"), days.fromSource(choices.last()).single().steps.map { it.stepId })
        val today = days.inRange(TelemetryCallRange.TODAY, LocalDate.of(2026, 11, 28))
        assertEquals(listOf("全部", "主会话", "子代理"), callSourceChoices(today).map { it.label })
        assertEquals(1, summarizeCalls(today.fromSource(choices[2])).count)
        assertTrue(callSourceChoices(days.fromSource(choices[1])).isEmpty())
        assertTrue(callSourceChoices(days.fromSource(choices.last())).isEmpty())
    }
}
