package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SubagentCountsTest {
    private fun parseCounts(total: Int, active: Int? = null): PocketModels.SessionItem {
        val json = JSONObject().put("subagentCount", total)
        if (active != null) json.put("activeSubagentCount", active)
        return PocketModels.SessionItem().also { PocketModels.parseSubagentCounts(json, it) }
    }

    @Test fun parsedCountsSurviveStatusCopyAndProjection() {
        val session = parseCounts(20, 3).withStatus("idle").forTheme()
        assertEquals(3, session.activeSubagentCount)
        assertEquals(20, session.subagentCount)
    }

    @Test fun missingAndOutOfRangeCountsAreClamped() {
        assertEquals(0, parseCounts(20).activeSubagentCount)
        assertEquals(0, parseCounts(20, -1).activeSubagentCount)
        assertEquals(20, parseCounts(20, 22).activeSubagentCount)
        val empty = parseCounts(-1, 3)
        assertEquals(0, empty.subagentCount)
        assertEquals(0, empty.activeSubagentCount)
    }

    @Test fun currentProgressCanRaiseActiveCountUpToSessionTotal() {
        val progress = RunProgressModels.RunProgressSnapshot(
            subagents = listOf("running", "streaming", "waiting", "done", "failed").mapIndexed { i, status ->
                RunProgressModels.RunSubagentItem("sub-$i", "子代理 $i", status)
            }
        )
        assertEquals(SubagentCounts(0, 20), parseCounts(20).forTheme().subagentCounts(null))
        assertEquals(SubagentCounts(3, 20), parseCounts(20).forTheme().subagentCounts(progress))
        assertEquals(SubagentCounts(4, 20), parseCounts(20, 4).forTheme().subagentCounts(progress))
        assertEquals(SubagentCounts(2, 2), parseCounts(2).forTheme().subagentCounts(progress))
    }

    @Test fun labelHighlightsActiveCountOverHistoricalTotalInHeaderAndMenu() {
        val headerActive = subagentRatioLabel(SubagentCounts(12, 20), inMenu = false, night = false, paper = false)
        assertEquals("12/20", headerActive.text)
        val activeSpan = headerActive.spanStyles.first()
        assertEquals("12", headerActive.text.substring(activeSpan.start, activeSpan.end))
        assertEquals(androidx.compose.ui.graphics.Color(0xFF0A1F1A), activeSpan.item.color)

        val headerIdle = subagentRatioLabel(SubagentCounts(0, 20), inMenu = false, night = false, paper = false)
        assertEquals("20", headerIdle.text)

        val menuActive = subagentRatioLabel(SubagentCounts(12, 20), inMenu = true, night = false, paper = false)
        assertEquals("内部子代理 · 12 活跃 / 共 20", menuActive.text)

        val menuIdle = subagentRatioLabel(SubagentCounts(0, 20), inMenu = true, night = false, paper = false)
        assertEquals("内部子代理 · 空闲 · 共 20", menuIdle.text)
    }
}
