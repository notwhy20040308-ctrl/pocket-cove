package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryWalkTest {
    @Test
    fun walksPastSparseEmptyPageAndPreservesNewestAnchor() {
        val calls = mutableListOf<String?>()
        val result = HistoryWalk.walkUntilVisible(
            startCursor = null,
            fetchPage = { cursor ->
                calls.add(cursor)
                when (cursor) {
                    null -> HistoryWalk.PageData(
                        messages = emptyList(),
                        nextBefore = "cursor-page-2",
                        latestEventId = "ev-anchor-latest-999",
                        status = "idle"
                    )
                    "cursor-page-2" -> HistoryWalk.PageData(
                        messages = listOf("m1", "m2"),
                        nextBefore = "cursor-page-3",
                        latestEventId = "ev-older-100",
                        status = "idle"
                    )
                    else -> error("unexpected cursor $cursor")
                }
            }
        )

        assertEquals(listOf(null, "cursor-page-2"), calls)
        assertEquals(listOf("m1", "m2"), result.messages)
        assertEquals("ev-anchor-latest-999", result.anchorLatestEventId)
        assertEquals("cursor-page-3", result.nextBefore)
        assertEquals(2, result.pagesFetched)
    }

    @Test
    fun loadOlderSkipsSparsePageDeduplicatesAndKeepsAnchor() {
        val res = HistoryWalk.walkUntilVisible(
            startCursor = "cursor-page-3",
            preserveAnchor = "ev-anchor-latest-999",
            fetchPage = { cursor ->
                when (cursor) {
                    "cursor-page-3" -> HistoryWalk.PageData(
                        messages = emptyList(),
                        nextBefore = "cursor-page-4",
                        latestEventId = "ev-old-50"
                    )
                    "cursor-page-4" -> HistoryWalk.PageData(
                        messages = listOf("m0", "m1"),
                        nextBefore = null,
                        latestEventId = "ev-old-10"
                    )
                    else -> error("unexpected cursor $cursor")
                }
            }
        )
        val merged = HistoryWalk.mergeOlder(res.messages, listOf("m1", "m2")) { it }
        assertEquals(listOf("m0", "m1", "m2"), merged)
        assertEquals("ev-anchor-latest-999", res.anchorLatestEventId)
        assertNull(res.nextBefore)
    }

    @Test
    fun stopsSafelyOnRepeatedCursorOrMaxPages() {
        val cycleRes = HistoryWalk.walkUntilVisible<String>(
            startCursor = null,
            fetchPage = {
                HistoryWalk.PageData(emptyList(), nextBefore = "loop-c", latestEventId = "ev-1")
            }
        )
        assertEquals(2, cycleRes.pagesFetched)
        assertNull(cycleRes.nextBefore)

        var idx = 0
        val capRes = HistoryWalk.walkUntilVisible<String>(
            startCursor = null,
            maxPages = 3,
            fetchPage = {
                idx++
                HistoryWalk.PageData(emptyList(), nextBefore = "c-$idx", latestEventId = "ev-$idx")
            }
        )
        assertEquals(3, capRes.pagesFetched)
        assertEquals("ev-1", capRes.anchorLatestEventId)
        assertEquals("c-3", capRes.nextBefore)
    }
}
