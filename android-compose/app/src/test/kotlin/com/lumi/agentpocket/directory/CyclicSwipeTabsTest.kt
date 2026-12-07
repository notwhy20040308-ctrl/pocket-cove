package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Test

class CyclicSwipeTabsTest {
    @Test
    fun indicatorFollowsMotionAndSplitsAcrossTheWrap() {
        val bounds = mapOf(0 to (0f to 30f), 1 to (30f to 30f), 2 to (60f to 30f))
        assertEquals(15f to 30f, cyclicTabIndicatorBounds(bounds, page = 0, offset = 0.5f, tabCount = 3))
        assertEquals(75f to 30f, cyclicTabIndicatorBounds(bounds, page = 2, offset = 0.5f, tabCount = 3))
        assertEquals(-15f to 30f, cyclicTabIndicatorBounds(bounds, page = 3, offset = -0.5f, tabCount = 3, copy = 1))
        assertEquals(0f to 30f, cyclicTabIndicatorBounds(bounds, page = 3, offset = 0f, tabCount = 3))
        assertEquals(null, cyclicTabIndicatorBounds(bounds, page = 3, offset = 0f, tabCount = 3, copy = 1))
    }

    @Test
    fun logicalIndicesRepeatInBothDirections() {
        val start = initialCyclicTabPage(tabIndex = 0, tabCount = 3)

        assertEquals(listOf(0, 1, 2, 0, 1, 2, 0), (-3..3).map { cyclicTabIndex(start + it, 3) })
        assertEquals(2, cyclicTabIndex(-1, 3))
    }

    @Test
    fun clickingEitherEndUsesTheAdjacentPageAcrossTheWrap() {
        val first = initialCyclicTabPage(tabIndex = 0, tabCount = 3)
        val last = first + 2

        assertEquals(first - 1, nearestCyclicTabPage(first, tabIndex = 2, tabCount = 3))
        assertEquals(last + 1, nearestCyclicTabPage(last, tabIndex = 0, tabCount = 3))
        assertEquals(last, nearestCyclicTabPage(last, tabIndex = 2, tabCount = 3))
    }

    @Test
    fun twoTabsPreserveSelectionAndFollowTabOrderForTiedJumps() {
        val calls = initialCyclicTabPage(tabIndex = 1, tabCount = 2)

        assertEquals(1, cyclicTabIndex(calls, 2))
        assertEquals(0, cyclicTabIndex(calls - 1, 2))
        assertEquals(0, cyclicTabIndex(calls + 1, 2))
        assertEquals(calls - 1, nearestCyclicTabPage(calls, tabIndex = 0, tabCount = 2))
        assertEquals(calls, nearestCyclicTabPage(calls - 1, tabIndex = 1, tabCount = 2))
    }

    @Test
    fun closestAvailableOccurrenceStaysInsidePagerBounds() {
        val lastPage = Int.MAX_VALUE - 1

        assertEquals(2, nearestCyclicTabPage(0, tabIndex = 2, tabCount = 3))
        assertEquals(lastPage - 2, nearestCyclicTabPage(lastPage, tabIndex = 1, tabCount = 3))
    }
}
