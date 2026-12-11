package com.lumi.agentpocket

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-391 behavioral regression suite:
 * Verifies strict left/right mutual exclusion between the edge fast drag scroller and
 * `EdgeArcHandle`, including alignment/bubble-direction flips, gutter padding flips,
 * and non-overlapping viewport drag bounds on phone and tablet widths.
 */
class FastScrollerSideExclusionTest {

    @Test
    fun resolveFastScrollerSideStrictlyOpposesEdgeArcHandleAcrossStateAndPrefs() {
        // Side handle on LEFT -> fast scroller strictly on RIGHT
        assertEquals(FastScrollerSide.RIGHT, resolveFastScrollerSide(edgeHandleLeft = true))
        // Side handle on RIGHT -> fast scroller strictly on LEFT
        assertEquals(FastScrollerSide.LEFT, resolveFastScrollerSide(edgeHandleLeft = false))

        // Default UI state places EdgeArcHandle on RIGHT (edgeHandleLeft = false), so scroller starts on LEFT
        val defaultState = AgentPocketUiState()
        assertFalse(defaultState.edgeHandleLeft)
        assertEquals(FastScrollerSide.LEFT, resolveFastScrollerSide(defaultState.edgeHandleLeft))
        assertEquals(FastScrollerSide.LEFT, resolveFastScrollerSide(defaultState.chatProjection().edgeHandleLeft))
        assertEquals(FastScrollerSide.LEFT, resolveFastScrollerSide(defaultState.toChromeSettingsSlice().edgeHandleLeft))

        // Persisted IDEA_PANEL_SIDE_KEY values round-trip cleanly into opposite scroller edges
        val persistedLeft = parseEdgeHandleLeft(encodeEdgeHandleSide(left = true), defaultLeft = false)
        val persistedRight = parseEdgeHandleLeft(encodeEdgeHandleSide(left = false), defaultLeft = true)
        assertTrue(persistedLeft)
        assertFalse(persistedRight)
        assertEquals(FastScrollerSide.RIGHT, resolveFastScrollerSide(persistedLeft))
        assertEquals(FastScrollerSide.LEFT, resolveFastScrollerSide(persistedRight))

        // Toggling side always flips the scroller to the opposite edge
        for (edgeLeft in listOf(false, true)) {
            assertNotEquals(
                resolveFastScrollerSide(edgeLeft),
                resolveFastScrollerSide(!edgeLeft),
            )
        }
    }

    @Test
    fun placementFlipsRailThumbBubbleAlignmentOffsetAndGutterPaddingSymmetrically() {
        // edgeHandleLeft == true -> scroller on RIGHT, preview bubble pops LEFT of thumb
        val rightPlacement = resolveFastScrollerPlacementForEdgeHandle(edgeHandleLeft = true)
        assertEquals(FastScrollerSide.RIGHT, rightPlacement.side)
        assertTrue(rightPlacement.isRight)
        assertFalse(rightPlacement.isLeft)
        assertEquals(Alignment.CenterEnd, rightPlacement.railBoxAlignment)
        assertEquals(Alignment.CenterEnd, rightPlacement.railLineAlignment)
        assertEquals(Alignment.TopEnd, rightPlacement.thumbAlignment)
        assertEquals(Alignment.TopEnd, rightPlacement.bubbleAlignment)
        assertEquals(-1, rightPlacement.bubbleOffsetSign)
        assertEquals(1f, rightPlacement.bubbleScalePivotX, 1e-5f)
        assertEquals(-90f, rightPlacement.bubbleOffsetXPx(hitWidthPx = 78f, gapPx = 12f), 1e-4f)
        assertEquals(0.dp, rightPlacement.startEdgePadding(12.dp))
        assertEquals(12.dp, rightPlacement.endEdgePadding(12.dp))

        // edgeHandleLeft == false -> scroller on LEFT, preview bubble pops RIGHT of thumb
        val leftPlacement = resolveFastScrollerPlacementForEdgeHandle(edgeHandleLeft = false)
        assertEquals(FastScrollerSide.LEFT, leftPlacement.side)
        assertTrue(leftPlacement.isLeft)
        assertFalse(leftPlacement.isRight)
        assertEquals(Alignment.CenterStart, leftPlacement.railBoxAlignment)
        assertEquals(Alignment.CenterStart, leftPlacement.railLineAlignment)
        assertEquals(Alignment.TopStart, leftPlacement.thumbAlignment)
        assertEquals(Alignment.TopStart, leftPlacement.bubbleAlignment)
        assertEquals(1, leftPlacement.bubbleOffsetSign)
        assertEquals(0f, leftPlacement.bubbleScalePivotX, 1e-5f)
        assertEquals(90f, leftPlacement.bubbleOffsetXPx(hitWidthPx = 78f, gapPx = 12f), 1e-4f)
        assertEquals(12.dp, leftPlacement.startEdgePadding(12.dp))
        assertEquals(0.dp, leftPlacement.endEdgePadding(12.dp))

        // Negative or non-finite inputs degrade safely without NaN propagation
        assertEquals(0.dp, leftPlacement.startEdgePadding((-8).dp))
        assertEquals(0.dp, rightPlacement.endEdgePadding((-8).dp))
        assertEquals(0f, leftPlacement.bubbleOffsetXPx(Float.NaN, Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(0f, rightPlacement.bubbleOffsetXPx(-12f, -4f), 1e-5f)
    }

    @Test
    fun gutterDragBoundsRemainStrictlyDisjointFromEdgeArcHandleOnPhoneAndTablet() {
        val scenarios = listOf(
            // (viewportWidthDp, density, isLandscapePad)
            Triple(390f, 3f, false),
            Triple(360f, 2.75f, false),
            Triple(1280f, 2f, true),
        )

        for ((viewportDp, density, isLandscapePad) in scenarios) {
            val viewportPx = viewportDp * density
            val scrollerHitDp = resolveChatFastScrollerHitWidth(isLandscapePad)
            assertTrue(
                "Chat fast scroller hit width must comfortably cover the 18dp drag halo",
                scrollerHitDp >= 22.dp,
            )
            val scrollerHitPx = scrollerHitDp.value * density
            val handleHitPx = EDGE_HANDLE_HIT_WIDTH_DP * density

            for (edgeHandleLeft in listOf(false, true)) {
                val placement = resolveFastScrollerPlacementForEdgeHandle(edgeHandleLeft)
                val scrollerBounds = placement.gutterDragBounds(viewportPx, scrollerHitPx)
                val handleBounds = if (edgeHandleLeft) {
                    FastScrollerGutterBounds(leftPx = 0f, rightPx = handleHitPx)
                } else {
                    FastScrollerGutterBounds(leftPx = viewportPx - handleHitPx, rightPx = viewportPx)
                }

                assertEquals(scrollerHitPx, scrollerBounds.widthPx, 1e-3f)
                assertFalse(
                    "Fast scroller gutter $scrollerBounds must never overlap EdgeArcHandle $handleBounds (edgeHandleLeft=$edgeHandleLeft)",
                    scrollerBounds.overlaps(handleBounds),
                )

                if (edgeHandleLeft) {
                    assertEquals(viewportPx - scrollerHitPx, scrollerBounds.leftPx, 1e-3f)
                    assertEquals(viewportPx, scrollerBounds.rightPx, 1e-3f)
                    assertTrue(scrollerBounds.containsX(viewportPx - 1f))
                    assertFalse(scrollerBounds.containsX(handleHitPx / 2f))
                } else {
                    assertEquals(0f, scrollerBounds.leftPx, 1e-3f)
                    assertEquals(scrollerHitPx, scrollerBounds.rightPx, 1e-3f)
                    assertTrue(scrollerBounds.containsX(1f))
                    assertFalse(scrollerBounds.containsX(viewportPx - handleHitPx / 2f))
                }
            }
        }
    }

    @Test
    fun gutterDragBoundsClampSafelyForEdgeAndDegenerateInputs() {
        val left = resolveFastScrollerPlacement(FastScrollerSide.LEFT)
        val right = resolveFastScrollerPlacement(FastScrollerSide.RIGHT)

        val oversizedLeft = left.gutterDragBounds(viewportWidthPx = 50f, hitWidthPx = 120f)
        assertEquals(0f, oversizedLeft.leftPx, 1e-5f)
        assertEquals(50f, oversizedLeft.rightPx, 1e-5f)
        assertTrue(oversizedLeft.containsX(0f))
        assertTrue(oversizedLeft.containsX(50f))
        assertFalse(oversizedLeft.containsX(-0.1f))
        assertFalse(oversizedLeft.containsX(50.1f))
        assertFalse(oversizedLeft.containsX(Float.NaN))

        val oversizedRight = right.gutterDragBounds(viewportWidthPx = 50f, hitWidthPx = 120f)
        assertEquals(0f, oversizedRight.leftPx, 1e-5f)
        assertEquals(50f, oversizedRight.rightPx, 1e-5f)

        val emptyViewport = right.gutterDragBounds(viewportWidthPx = 0f, hitWidthPx = 40f)
        assertEquals(0f, emptyViewport.widthPx, 1e-5f)
        assertFalse(emptyViewport.containsX(0f))

        val nanViewport = left.gutterDragBounds(viewportWidthPx = Float.NaN, hitWidthPx = Float.NaN)
        assertEquals(0f, nanViewport.widthPx, 1e-5f)
        assertFalse(nanViewport.containsX(0f))
    }

    @Test
    fun chatFastScrollerHitWidthDifferentiatesPhoneAndLandscapeTablet() {
        assertEquals(FastScrollHitWidth, resolveChatFastScrollerHitWidth(isLandscapePad = true))
        assertEquals(22.dp, resolveChatFastScrollerHitWidth(isLandscapePad = false))
    }
}
