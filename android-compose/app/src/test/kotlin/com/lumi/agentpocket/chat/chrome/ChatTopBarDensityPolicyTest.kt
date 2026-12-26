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

    @Test
    fun supportsPerSessionMemoryGlobalSyncAndOneTapGlobalOverrideWithLegacyCompatibility() {
        val kv = linkedMapOf<String, String>()
        val get: (String) -> String? = { kv[it] }
        val put: (String, String) -> Unit = { k, v -> kv[k] = v }

        // Legacy un-prefixed per-session values from v1.0.447..449 remain valid at epoch 0
        kv["chat_topbar_tier:s1"] = "l2"
        kv["run_progress_tier:s1"] = "l3"
        val legacyS1 = ChatChromeDensityPolicy.readSnapshot(get, "s1")
        assertEquals(ChatChromeDensityScope.PER_SESSION, legacyS1.scope)
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, legacyS1.topTier)
        assertEquals(RunProgressDensityTier.INLINE_EXPANDED, legacyS1.bottomTier)

        // Unrelated session stays on default L1/L1
        val freshS2 = ChatChromeDensityPolicy.readSnapshot(get, "s2")
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, freshS2.topTier)
        assertEquals(RunProgressDensityTier.MICRO_PILL, freshS2.bottomTier)

        // One-tap global override in PER_SESSION mode updates baseline for ALL sessions & invalidates stale s1
        ChatChromeDensityPolicy.applyGlobalOverride(
            get = get,
            put = put,
            topTier = ChatTopBarDensityTier.COMPACT_SINGLE,
            bottomTier = RunProgressDensityTier.SUMMARY_BAR,
        )
        val afterOverrideS1 = ChatChromeDensityPolicy.readSnapshot(get, "s1")
        val afterOverrideS2 = ChatChromeDensityPolicy.readSnapshot(get, "s2")
        assertEquals(ChatChromeDensityScope.PER_SESSION, afterOverrideS1.scope)
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, afterOverrideS1.topTier)
        assertEquals(RunProgressDensityTier.SUMMARY_BAR, afterOverrideS1.bottomTier)
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, afterOverrideS2.topTier)
        assertEquals(RunProgressDensityTier.SUMMARY_BAR, afterOverrideS2.bottomTier)

        // Still in PER_SESSION: customizing s1 does NOT affect s2
        ChatChromeDensityPolicy.writeTopTier(get, put, "s1", ChatTopBarDensityTier.FULL_EXPANDED)
        ChatChromeDensityPolicy.writeBottomTier(get, put, "s1", RunProgressDensityTier.MICRO_PILL)
        assertEquals(ChatTopBarDensityTier.FULL_EXPANDED, ChatChromeDensityPolicy.readSnapshot(get, "s1").topTier)
        assertEquals(RunProgressDensityTier.MICRO_PILL, ChatChromeDensityPolicy.readSnapshot(get, "s1").bottomTier)
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, ChatChromeDensityPolicy.readSnapshot(get, "s2").topTier)
        assertEquals(RunProgressDensityTier.SUMMARY_BAR, ChatChromeDensityPolicy.readSnapshot(get, "s2").bottomTier)

        // Switching into GLOBAL_SYNC adopts active s1 visual state without jolting and applies to s2 immediately
        ChatChromeDensityPolicy.setScope(
            get = get,
            put = put,
            sessionId = "s1",
            newScope = ChatChromeDensityScope.GLOBAL_SYNC,
            activeTopTier = ChatTopBarDensityTier.FULL_EXPANDED,
            activeBottomTier = RunProgressDensityTier.MICRO_PILL,
        )
        assertEquals(ChatChromeDensityScope.GLOBAL_SYNC, ChatChromeDensityPolicy.readSnapshot(get, "s2").scope)
        assertEquals(ChatTopBarDensityTier.FULL_EXPANDED, ChatChromeDensityPolicy.readSnapshot(get, "s2").topTier)
        assertEquals(RunProgressDensityTier.MICRO_PILL, ChatChromeDensityPolicy.readSnapshot(get, "s2").bottomTier)

        // In GLOBAL_SYNC: writing from s2 propagates straight to s1
        ChatChromeDensityPolicy.writeTopTier(get, put, "s2", ChatTopBarDensityTier.MINIMAL_NUMERIC)
        ChatChromeDensityPolicy.writeBottomTier(get, put, "s2", RunProgressDensityTier.INLINE_EXPANDED)
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatChromeDensityPolicy.readSnapshot(get, "s1").topTier)
        assertEquals(RunProgressDensityTier.INLINE_EXPANDED, ChatChromeDensityPolicy.readSnapshot(get, "s1").bottomTier)

        // Switching back to PER_SESSION keeps current global baseline, then allows independent divergence again
        ChatChromeDensityPolicy.setScope(get, put, "s1", ChatChromeDensityScope.PER_SESSION)
        ChatChromeDensityPolicy.writeTopTier(get, put, "s1", ChatTopBarDensityTier.COMPACT_SINGLE)
        assertEquals(ChatTopBarDensityTier.COMPACT_SINGLE, ChatChromeDensityPolicy.readSnapshot(get, "s1").topTier)
        assertEquals(ChatTopBarDensityTier.MINIMAL_NUMERIC, ChatChromeDensityPolicy.readSnapshot(get, "s2").topTier)
    }
}
