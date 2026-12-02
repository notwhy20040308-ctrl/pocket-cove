package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryRepairContractTest {

    @Test
    fun `detects tilde repair tokens opaquely and ignores legacy tokens`() {
        assertFalse(HistoryWalk.needsHistoryRepair(null))
        assertFalse(HistoryWalk.needsHistoryRepair(""))
        assertFalse(HistoryWalk.needsHistoryRepair("42"))
        assertFalse(HistoryWalk.needsHistoryRepair("seq-1024"))
        assertTrue(HistoryWalk.needsHistoryRepair("120~0,18"))
        assertTrue(HistoryWalk.needsHistoryRepair("opaque~token"))
    }

    @Test
    fun `merges repairFrom tokens with deduplication and cap of 8`() {
        val initial = HistoryWalk.mergeRepairFromTokens(
            emptyList(),
            listOf("legacy-1", "10~1", "20~2", "10~1")
        )
        assertEquals(listOf("20~2", "10~1"), initial)

        val overflow = HistoryWalk.mergeRepairFromTokens(
            initial,
            (1..10).map { "t$it~$it" }
        )
        assertEquals(8, overflow.size)
        assertEquals(listOf("t3~3", "t4~4", "t5~5", "t6~6", "t7~7", "t8~8", "t9~9", "t10~10"), overflow)
    }

    @Test
    fun `builds SSE stream URL omitting after when repairFrom is present to stay under 3000-char relay limit`() {
        // Legacy / normal stream without repairFrom keeps ?after=... for backward compatibility
        assertEquals(
            "/api/agents/sessions/antigravity%3As1/stream?after=99",
            PocketStreamClient.buildStreamPath("antigravity%3As1", "99", emptyList())
        )
        assertEquals(
            "/api/agents/sessions/antigravity%3As1/stream?after=99",
            PocketStreamClient.buildStreamPath("antigravity%3As1", "99", listOf("legacy-no-tilde"))
        )
        // With valid repairFrom tokens, live cursor rides in Last-Event-ID header only (no ?after= in URL)
        assertEquals(
            "/api/agents/sessions/antigravity%3As1/stream?repairFrom=10%7E0%2C4&repairFrom=20%7E1",
            PocketStreamClient.buildStreamPath(
                "antigravity%3As1",
                "99~5",
                listOf("legacy-no-tilde", "10~0,4", "20~1")
            )
        )
        // Worst-case 8 sparse history tokens + long live cursor must stay well below relay's 3000-char ceiling
        val longLiveCursor = "999999~" + (1..60).joinToString(",") { (it * 1000).toString() }
        val eightLongRepairTokens = (1..10).map { p ->
            "${p * 10000}~" + (1..25).joinToString(",") { "${p * 1000 + it}" }
        }
        val built = PocketStreamClient.buildStreamPath("antigravity%3Aaaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", longLiveCursor, eightLongRepairTokens)
        assertEquals(8, built.split("repairFrom=").size - 1)
        assertFalse(built.contains("after="))
        assertTrue("Expected URL < 3000 chars, got ${built.length}", built.length < 3000)
    }

    @Test
    fun `walkUntilVisible records olderPageEventIds only for before-cursor pages`() {
        val result = HistoryWalk.walkUntilVisible(
            startCursor = "c1",
            preserveAnchor = "live-99",
            fetchPage = { cursor ->
                when (cursor) {
                    "c1" -> HistoryWalk.PageData(emptyList(), "c2", "50~0")
                    "c2" -> HistoryWalk.PageData(listOf("ag-1"), null, "40~1,2")
                    else -> HistoryWalk.PageData(emptyList(), null, "")
                }
            }
        )
        assertEquals("live-99", result.anchorLatestEventId)
        assertEquals(listOf("50~0", "40~1,2"), result.olderPageEventIds)
    }

    @Test
    fun `messageCorrection replaces existing message in-place and skips unknown IDs`() {
        val msgs = mutableListOf(
            "ag-1" to "short summary",
            "ag-2" to "normal reply"
        )
        val updated = HistoryWalk.applyMessageCorrectionInPlace(msgs, "ag-1" to "full 5006 chars") { it.first }
        assertTrue(updated)
        assertEquals(2, msgs.size)
        assertEquals("ag-1" to "full 5006 chars", msgs[0])
        assertEquals("ag-2" to "normal reply", msgs[1])

        // Unknown ID must be skipped, never appended to the tail
        val unknown = HistoryWalk.applyMessageCorrectionInPlace(msgs, "ag-999" to "stray old message") { it.first }
        assertFalse(unknown)
        assertEquals(2, msgs.size)
        assertEquals("ag-2" to "normal reply", msgs.last())
    }

    @Test
    fun `retains recent queued and accepted pending operations across session re-entry while expiring stale ones`() {
        val now = 1_800_000_000_000L
        assertTrue(MessageReconcile.shouldRetainPendingAfterServerSync("waiting", "queued", now - 60_000L, now))
        assertTrue(MessageReconcile.shouldRetainPendingAfterServerSync("accepted", "accepted", now - 5 * 60_000L, now))
        assertFalse(MessageReconcile.shouldRetainPendingAfterServerSync("waiting", "queued", now - 45 * 60_000L, now))
        assertFalse(MessageReconcile.shouldRetainPendingAfterServerSync("waiting", "queued", 0L, now))
        assertTrue(MessageReconcile.shouldRetainPendingAfterServerSync("sending", "sending", 0L, now))
        assertTrue(MessageReconcile.shouldRetainPendingAfterServerSync("uncertain", "uncertain", 0L, now))
        assertFalse(MessageReconcile.shouldRetainPendingAfterServerSync("completed", "completed", now - 1_000L, now))
    }
}
