package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class TelemetryTimingContractTest {
    private fun snapshot(vararg entries: JSONObject) = SessionTelemetryModels.parseSessionTelemetry(
        JSONObject().put("stepsPage", JSONObject().put("items", JSONArray(entries.toList())))
    ).stepsPage!!.items

    @Test fun endToEndRateWinsAndGenerationFallbackHasItsOwnLabel() {
        val rows = snapshot(
            JSONObject("""{"stepId":"a","speedBasis":"generation","tokPerSec":80,"totalTokPerSec":50,"durationMs":8000,"ttftMs":3000,"generationMs":5000}"""),
            JSONObject("""{"stepId":"b","speedBasis":"request_total","totalTokPerSec":0,"durationMs":500}"""),
            JSONObject("""{"stepId":"c","tokPerSec":24,"speedBasis":"turn_single_call","ttftMs":0}"""),
            JSONObject("""{"stepId":"d","tokPerSec":-1,"totalTokPerSec":-1,"ttftMs":-1}"""),
            JSONObject("""{"stepId":"e","speedBasis":"generation","tokPerSec":72,"durationMs":8000,"ttftMs":3000,"generationMs":5000}""")
        )
        val rates = rows.map { SessionTelemetryModels.displayRate(it.tokPerSec, it.totalTokPerSec, it.speedBasis) }
        assertEquals(listOf(50.0, 0.0, 24.0, null, 72.0), rates.map { it?.value })
        assertEquals(listOf("全程均速", "全程均速", "速率", null, "生成速率"), rates.map { it?.label })
        assertEquals(3000L, rows[0].ttftMs)
        assertEquals(5000L, rows[0].generationMs)
        assertEquals(0L, rows[2].ttftMs)
        assertNull(rows[3].ttftMs)
    }

    @Test fun repeatedTurnTimesDoNotIncreaseCallTotalsOrSupplyMissingCallTtft() {
        val rows = snapshot(
            JSONObject("""{"stepId":"1","turnDurationMs":12000,"turnTtftMs":4000}"""),
            JSONObject("""{"stepId":"2","turnDurationMs":12000,"turnTtftMs":4000}"""),
            JSONObject("""{"stepId":"3","durationMs":2800,"ttftMs":800,"generationMs":2000}""")
        )
        assertEquals(12000L, rows.first().turnDurationMs)
        assertEquals(4000L, rows.first().turnTtftMs)
        assertNull(rows.first().ttftMs)
        assertEquals(2800L, summarizeCalls(groupCallDays(rows, ZoneOffset.UTC)).durationMs)
    }

    @Test fun overviewKeepsSessionGenerationAverageAndLatestFullSpeedIndependent() {
        val overview = WorkbenchModelParsers.parseSessionContext(JSONObject("""
            {"performance":{"speedBasis":"generation","avgTokPerSec":90,"totalTokPerSec":31,
            "ttftMs":1200,"durationMs":9000,"generationMs":7800}}
        """)).performance!!
        assertEquals(90.0, overview.avgTokPerSec!!, 0.0)
        assertNull(overview.tokPerSec)
        assertEquals(SessionTelemetryModels.DisplayRate(31.0, "全程均速"),
            SessionTelemetryModels.displayRate(overview.tokPerSec, overview.totalTokPerSec, overview.speedBasis))
        assertEquals(1200L, overview.ttfbMs)
        assertEquals(9000L, overview.turnDurationMs)
        assertEquals(7800L, overview.generationMs)
        assertEquals(31.0, SessionTelemetryModels.parsePerformanceMap(mapOf("totalTokPerSec" to 31))!!.totalTokPerSec!!, 0.0)
        assertEquals(600L, SessionTelemetryModels.parsePerformanceMap(mapOf("latestTtftMs" to 600))!!.ttfbMs)
    }
}
