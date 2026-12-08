package com.lumi.agentpocket

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/**
 * Behavioral regression tests for ISS-211:
 * R14/P14 same-edge top clearance and pure-reading / 2D-map suppression of P14.
 */
class OpusReviewPolishTest {

    @Test
    fun iss211_topTuckedEarClearsSameSideHandleAndLeavesOppositeSideUnchanged() {
        val statusBar = 32.dp
        val tuckedBaseTop = statusBar + 8.dp // 40.dp when top bar is tucked
        val expandedBaseTop = statusBar + 102.dp // 134.dp when top bar is visible
        val expectedMinClearance = statusBar + EdgeHandleTopEarClearance // 32 + 76 = 108.dp (> 32 + 68dp R14 bottom)

        // Same side (LEFT ear + LEFT handle) pushes top bound strictly below R14 ear (14..68dp below status bar)
        val sameLeft = resolveEdgeHandleTopClearance(
            baseTop = tuckedBaseTop,
            statusBarTop = statusBar,
            handleLeft = true,
            topTuckedSide = ChromeTuckSide.LEFT,
        )
        assertEquals(expectedMinClearance, sameLeft)
        assertTrue(sameLeft > statusBar + 68.dp)

        // Same side (RIGHT ear + RIGHT handle) pushes top bound equally
        val sameRight = resolveEdgeHandleTopClearance(
            baseTop = tuckedBaseTop,
            statusBarTop = statusBar,
            handleLeft = false,
            topTuckedSide = ChromeTuckSide.RIGHT,
        )
        assertEquals(expectedMinClearance, sameRight)

        // Verify top-pinned P14 handle (fraction = 0f) starts strictly below R14 top ear
        val pinnedPlacement = placeEdgeHandle(
            viewport = 840.dp,
            topInset = sameRight,
            bottomInset = 140.dp,
            fraction = 0f,
        )
        assertEquals(expectedMinClearance, pinnedPlacement.handleTop)
        assertTrue("Pinned P14 hit top must clear R14 bottom (68dp)", pinnedPlacement.handleTop >= statusBar + 76.dp)

        // Opposite side does NOT add unnecessary downward shift
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.LEFT,
            ),
        )
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = true,
                topTuckedSide = ChromeTuckSide.RIGHT,
            ),
        )

        // Untucked top bar keeps baseTop as-is
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.NONE,
            ),
        )

        // Already larger top inset (e.g. expanded top bar) is preserved without shrinking
        assertEquals(
            expandedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = expandedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.RIGHT,
            ),
        )
    }

    @Test
    fun iss211_projectIdeasEdgeHidesInPureReadingModeAndMapMode() {
        // Normal chat session with project choices -> visible
        assertTrue(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = false,
                useMapMode = false,
            ),
        )

        // Pure reading mode suppresses P14 handle
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = true,
                useMapMode = false,
            ),
        )

        // 2D map mode suppresses P14 handle
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = false,
                useMapMode = true,
            ),
        )

        // Both active or explicit suppressedByReadingMode flag -> suppressed
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                suppressedByReadingMode = true,
            ),
        )
    }
}
