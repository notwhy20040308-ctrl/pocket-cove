package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTopBarDensityPolicyTest {

    @Test
    fun defaultsToL1MinimalNumericAndStepsCleanly() {
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatTopBarDensityTier.DEFAULT)
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatTopBarDensityTier.fromStored(null))
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatTopBarDensityTier.fromStored("unknown"))
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, ChatTopBarDensityTier.fromStored("L2"))
        assertEquals(ChatTopBarDensityTier.FULL_EXPANDED, ChatTopBarDensityTier.fromStored("l3"))

        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, ChatTopBarDensityTier.MINIMAL_NUMERIC.stepExpand())
        assertEquals(ChatTopBarDensityTier.FULL_EXPANDED, ChatTopBarDensityTier.COMPACT_SINGLE.stepExpand())
        assertEquals(ChatTopBarDensityTier.FULL_EXPANDED, ChatTopBarDensityTier.FULL_EXPANDED.stepExpand())

        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, ChatTopBarDensityTier.FULL_EXPANDED.stepCollapse())
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatTopBarDensityTier.COMPACT_SINGLE.stepCollapse())
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatTopBarDensityTier.MINIMAL_NUMERIC.stepCollapse())
    }

    @Test
    fun resolvesDynamicIslandVerticalDragThresholds() {
        val threshold = 48f
        assertEquals(
            ChatTopBarDensityTier.MINIMAL_NUMERIC,
            ChatTopBarDensityTier.resolveVerticalDragTarget(ChatTopBarDensityTier.MINIMAL_NUMERIC, 20f, threshold),
        )
        assertEquals(
            ChatTopBarDensityTier.COMPACT_SINGLE,
            ChatTopBarDensityTier.resolveVerticalDragTarget(ChatTopBarDensityTier.MINIMAL_NUMERIC, 54f, threshold),
        )
        assertEquals(
            ChatTopBarDensityTier.FULL_EXPANDED,
            ChatTopBarDensityTier.resolveVerticalDragTarget(ChatTopBarDensityTier.COMPACT_SINGLE, 60f, threshold),
        )
        assertEquals(
            ChatTopBarDensityTier.COMPACT_SINGLE,
            ChatTopBarDensityTier.resolveVerticalDragTarget(ChatTopBarDensityTier.FULL_EXPANDED, -52f, threshold),
        )
        assertEquals(
            ChatTopBarDensityTier.MINIMAL_NUMERIC,
            ChatTopBarDensityTier.resolveVerticalDragTarget(ChatTopBarDensityTier.COMPACT_SINGLE, -50f, threshold),
        )
    }
}
