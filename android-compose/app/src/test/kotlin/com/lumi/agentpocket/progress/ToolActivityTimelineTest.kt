package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class ToolActivityTimelineTest {
    private fun read(i: Int) = LiveToolActivity("r$i", "读取文件", "returned",
        detailSummary = "读取 · $i.kt", toolKind = "read", target = "$i.kt", detailAvailable = true)

    @Test fun groupsOnlyAdjacentCompletedReadsAndSearches() {
        val rows = (1..48).map(::read).toMutableList()
        rows[4] = rows[4].copy(state = "failed", exitCode = 1)
        rows[7] = rows[7].copy(toolKind = "command")
        val groups = groupToolActivities(rows.asReversed())
        assertEquals(listOf(40, 1, 1, 1, 1, 4), groups.map { it.rows.size })
        assertEquals("read", groups.first().rows.first().toolKind)
        assertEquals(40, groups.first().rows.map { it.target }.distinct().size)
        assertEquals(rows.asReversed(), groups.flatMap { it.rows })
        val searchGroup = groupToolActivities(rows.take(3).map { it.copy(toolKind = "search") }).single()
        assertEquals("search", searchGroup.rows.first().toolKind)
        assertEquals(3, searchGroup.rows.size)
    }

    @Test fun sourcesSurviveReplayAndKeepFoldedGroupsSeparate() {
        val parent = (1..3).map(::read)
        val child = (4..6).map { read(it).copy(isSubagent = true, subagentRole = "审查") }
        val other = read(7).copy(isSubagent = true)
        val mixed = parent + child + other
        assertEquals(listOf(3, 3, 1), groupToolActivities(mixed).map { it.rows.size })
        val snapshot = RunProgressModels.RunProgressSnapshot(activities = mixed)
        val restored = RunProgressModels.parseProgressJson(RunProgressModels.toJson(snapshot))
        assertEquals(mixed, restored.activities)
        val replay = RunProgressModels.parseProgressMap(mapOf("activities" to listOf(
            mapOf("id" to "r4", "state" to "returned"))), existing = restored)
        assertEquals("审查", replay.activities.first { it.id == "r4" }.subagentRole)
        assertNull(RunProgressModels.shortRole("review-7242ac81-ec9a-4667-b45c-dbb728f34b88"))
    }

    @Test fun cacheRoundTripAndReplayPreserveDetailsAndAcceptLegacyActivities() {
        val row = read(1).copy(state = "failed", exitCode = 1)
        val snapshot = RunProgressModels.RunProgressSnapshot(sessionId = "codex:test", turnId = "turn", activities = listOf(row))
        val restored = RunProgressModels.parseProgressJson(RunProgressModels.toJson(snapshot))
        assertEquals(snapshot.sessionId, restored.sessionId)
        assertEquals(row, restored.activities.single())
        val patch = mapOf("activities" to listOf(mapOf("id" to row.id, "state" to "running")))
        val replay = RunProgressModels.parseProgressMap(patch, existing = restored)
        assertEquals("failed", replay.activities.single().state)
        assertEquals(row.detailSummary, replay.activities.single().detailSummary)
        assertEquals(1, replay.activities.single().exitCode)
        assertFalse(RunProgressModels.parseProgressMap(patch).activities.single().detailAvailable)
    }
}
