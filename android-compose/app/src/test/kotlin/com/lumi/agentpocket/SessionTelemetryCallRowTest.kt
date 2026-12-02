package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

class SessionTelemetryCallRowTest {
    @get:Rule val folder = TemporaryFolder()

    private fun parseRealCodexSamples(): SessionTelemetryModels.SessionTelemetrySnapshot {
        val rawItems = JSONArray(
            listOf(
                JSONObject(
                    """{
                        "stepIndex": 1641,
                        "stepId": "resp_0e8b2910ee122dc4016b0d3312385487d08ab086eeccf73629",
                        "createdAt": "2026-11-30T08:26:13.435Z",
                        "outputTokens": 301,
                        "durationMs": null,
                        "turnDurationMs": 616933,
                        "speedReason": "multi_call_or_tool_turn",
                        "ttftMs": null
                    }"""
                ),
                JSONObject(
                    """{
                        "stepIndex": 1640,
                        "stepId": "resp_0e8b2910ee122dc4016b0d32fc4b4487d0ba0420d1e5dcebca",
                        "createdAt": "2026-11-30T08:25:47.757Z",
                        "outputTokens": 356,
                        "durationMs": null,
                        "turnDurationMs": 616933,
                        "speedReason": "multi_call_or_tool_turn",
                        "ttftMs": null
                    }"""
                ),
                JSONObject(
                    """{
                        "stepIndex": 1639,
                        "stepId": "resp_0e8b2910ee122dc4016b0d32e2c9f887d08290732ce0cc3d66",
                        "createdAt": "2026-11-30T08:25:26.151Z",
                        "outputTokens": 245,
                        "durationMs": null,
                        "turnDurationMs": 616933,
                        "speedReason": "multi_call_or_tool_turn",
                        "ttftMs": null
                    }"""
                ),
                JSONObject(
                    """{
                        "stepIndex": 1638,
                        "stepId": "resp_0e8b2910ee122dc4016b0d32c1e99487d0b6b364468e1e5604",
                        "createdAt": "2026-11-30T08:25:01.359Z",
                        "outputTokens": 688,
                        "durationMs": null,
                        "turnDurationMs": 616933,
                        "speedReason": "multi_call_or_tool_turn",
                        "ttftMs": null
                    }"""
                ),
                JSONObject(
                    """{
                        "stepIndex": 1637,
                        "stepId": "resp_0e8b2910ee122dc4016b0d32a0c24087d084476ca503cadd89",
                        "createdAt": "2026-11-30T08:24:26.300Z",
                        "outputTokens": 954,
                        "durationMs": null,
                        "turnDurationMs": 616933,
                        "speedReason": "multi_call_or_tool_turn",
                        "ttftMs": null
                    }"""
                )
            )
        )
        return SessionTelemetryModels.parseSessionTelemetry(
            JSONObject()
                .put("sessionId", "codex:01a22b86")
                .put("platform", "codex")
                .put("agentScope", "all")
                .put("status", "available")
                .put("stepsPage", JSONObject().put("status", "available").put("items", rawItems))
        )
    }

    @Test
    fun realCodexMultiCallSamplesShowDashCollapsedAndWholeTurnDurationExpanded() {
        val snapshot = parseRealCodexSamples()
        val rows = snapshot.stepsPage!!.items
        assertEquals(listOf(1641, 1640, 1639, 1638, 1637), rows.map { it.stepIndex })

        for (step in rows) {
            assertNull("Step #${step.stepIndex} must keep durationMs null", step.durationMs)
            assertEquals(616_933L, step.turnDurationMs)

            val display = resolveCallRowDurationDisplay(step.durationMs, step.turnDurationMs)
            assertEquals("耗时", display.collapsedLabel)
            assertEquals("—", display.collapsedValue)
            assertFalse(display.hasCollapsedDuration)
            assertEquals("整轮耗时", display.expandedTurnDurationLabel)
            assertEquals("10m16s", display.expandedTurnDurationValue)
        }

        // Range summary must not treat turnDurationMs as per-call durationMs
        val summary = summarizeCalls(groupCallDays(rows, ZoneOffset.UTC))
        assertEquals(5, summary.count)
        assertNull(summary.durationMs)

        // Disk cache round-trip preserves null durationMs and non-null turnDurationMs identically
        val disk = SessionTelemetryDiskCache(folder.root)
        val key = "${snapshot.sessionId}::${snapshot.agentScope}"
        disk.write(key, snapshot)
        val restored = disk.read(key)!!
        val restoredSteps = restored.stepsPage!!.items
        assertEquals(rows, restoredSteps)
        for (step in restoredSteps) {
            val display = resolveCallRowDurationDisplay(step.durationMs, step.turnDurationMs)
            assertEquals("—", display.collapsedValue)
            assertEquals("整轮耗时", display.expandedTurnDurationLabel)
            assertEquals("10m16s", display.expandedTurnDurationValue)
        }
    }

    @Test
    fun positiveSingleCallDurationAndDistinctWholeTurnDurationDisplayIndependently() {
        val display = resolveCallRowDurationDisplay(durationMs = 1_234L, turnDurationMs = 616_933L)
        assertEquals("耗时", display.collapsedLabel)
        assertEquals("1.23s", display.collapsedValue)
        assertTrue(display.hasCollapsedDuration)
        assertEquals("整轮耗时", display.expandedTurnDurationLabel)
        assertEquals("10m16s", display.expandedTurnDurationValue)
    }

    @Test
    fun equalStepAndTurnDurationDeduplicatesExpandedWholeTurnEntry() {
        val display = resolveCallRowDurationDisplay(durationMs = 4_500L, turnDurationMs = 4_500L)
        assertEquals("耗时", display.collapsedLabel)
        assertEquals("4.50s", display.collapsedValue)
        assertTrue(display.hasCollapsedDuration)
        assertNull(display.expandedTurnDurationLabel)
        assertNull(display.expandedTurnDurationValue)
    }

    @Test
    fun missingBothDurationsDisplaysDashAndOmitsExpandedWholeTurnEntry() {
        val display = resolveCallRowDurationDisplay(durationMs = null, turnDurationMs = null)
        assertEquals("耗时", display.collapsedLabel)
        assertEquals("—", display.collapsedValue)
        assertFalse(display.hasCollapsedDuration)
        assertNull(display.expandedTurnDurationLabel)
        assertNull(display.expandedTurnDurationValue)
    }

    @Test
    fun negativeAndSubMinuteEdgeCasesFollowOriginalFormattingRules() {
        val negativeStepWithTurn = resolveCallRowDurationDisplay(durationMs = -1L, turnDurationMs = 12_500L)
        assertEquals("—", negativeStepWithTurn.collapsedValue)
        assertFalse(negativeStepWithTurn.hasCollapsedDuration)
        assertEquals("整轮耗时", negativeStepWithTurn.expandedTurnDurationLabel)
        assertEquals("12.5s", negativeStepWithTurn.expandedTurnDurationValue)

        val stepOnly = resolveCallRowDurationDisplay(durationMs = 800L, turnDurationMs = null)
        assertEquals("800ms", stepOnly.collapsedValue)
        assertTrue(stepOnly.hasCollapsedDuration)
        assertNull(stepOnly.expandedTurnDurationLabel)
        assertNull(stepOnly.expandedTurnDurationValue)

        val zeroDedup = resolveCallRowDurationDisplay(durationMs = 0L, turnDurationMs = 0L)
        assertEquals("0ms", zeroDedup.collapsedValue)
        assertTrue(zeroDedup.hasCollapsedDuration)
        assertNull(zeroDedup.expandedTurnDurationLabel)
        assertNull(zeroDedup.expandedTurnDurationValue)

        val negativeBoth = resolveCallRowDurationDisplay(durationMs = -5L, turnDurationMs = -10L)
        assertEquals("—", negativeBoth.collapsedValue)
        assertFalse(negativeBoth.hasCollapsedDuration)
        assertNull(negativeBoth.expandedTurnDurationLabel)
        assertNull(negativeBoth.expandedTurnDurationValue)
    }
}
