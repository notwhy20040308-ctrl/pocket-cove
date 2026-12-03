package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnHierarchyDuplicateGuardTest {
    private fun node(turnIdx: Int, id: String, role: String, text: String, at: String): PocketModels.TurnNode =
        PocketModels.TurnNode().apply {
            this.turnIndex = turnIdx
            this.id = id
            this.role = role
            this.fullText = text
            this.createdAt = at
            this.status = "final"
        }

    @Test
    fun turnStreamProjectionDeduplicatesRepeatedIdsKeepingLatestOccurrence() {
        val turns = listOf(
            node(1, "ag-26394", "assistant", "kept", "2026-12-03T09:33:16Z"),
            node(2, "ag-26395", "user", "rolled-back", "2026-12-03T09:38:45Z"),
            node(2, "ag-26395", "user", "latest-after-rollback", "2026-12-03T09:39:18Z"),
        )
        val projection = TurnStreamProjection(turns, tailActive = false)
        val visible = projection.visibleTurns(emptySet())
        assertEquals(2, visible.size)
        assertEquals("ag-26394", visible[0].id)
        assertEquals("ag-26395", visible[1].id)
        assertEquals("latest-after-rollback", visible[1].fullText)
    }
}
