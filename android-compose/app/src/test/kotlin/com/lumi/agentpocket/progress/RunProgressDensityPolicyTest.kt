package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Test

class RunProgressDensityPolicyTest {

    @Test
    fun defaultsToMicroPillAndRoundTripsStoredValues() {
        assertEquals(RunProgressDensityTier.MICRO_PILL, RunProgressDensityTier.DEFAULT)
        assertEquals(RunProgressDensityTier.MICRO_PILL, RunProgressDensityTier.fromStored(null))
        assertEquals(RunProgressDensityTier.MICRO_PILL, RunProgressDensityTier.fromStored(""))
        assertEquals(RunProgressDensityTier.MICRO_PILL, RunProgressDensityTier.fromStored("unknown"))
        assertEquals(RunProgressDensityTier.MICRO_PILL, RunProgressDensityTier.fromStored("l1"))
        assertEquals(RunProgressDensityTier.SUMMARY_BAR, RunProgressDensityTier.fromStored("L2"))
        assertEquals(RunProgressDensityTier.INLINE_EXPANDED, RunProgressDensityTier.fromStored("l3"))
    }

    @Test
    fun verticalSwipeUpExpandsAndDownCollapsesMirroringTopBar() {
        val threshold = 48f
        // Swipe UP (negative delta) expands L1 -> L2 -> L3
        assertEquals(
            RunProgressDensityTier.SUMMARY_BAR,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.MICRO_PILL,
                totalDragDeltaPx = -52f,
                thresholdPx = threshold,
            ),
        )
        assertEquals(
            RunProgressDensityTier.INLINE_EXPANDED,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.SUMMARY_BAR,
                totalDragDeltaPx = -52f,
                thresholdPx = threshold,
            ),
        )
        assertEquals(
            RunProgressDensityTier.INLINE_EXPANDED,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.INLINE_EXPANDED,
                totalDragDeltaPx = -64f,
                thresholdPx = threshold,
            ),
        )
        // Swipe DOWN (positive delta) collapses L3 -> L2 -> L1
        assertEquals(
            RunProgressDensityTier.SUMMARY_BAR,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.INLINE_EXPANDED,
                totalDragDeltaPx = 56f,
                thresholdPx = threshold,
            ),
        )
        assertEquals(
            RunProgressDensityTier.MICRO_PILL,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.SUMMARY_BAR,
                totalDragDeltaPx = 56f,
                thresholdPx = threshold,
            ),
        )
        assertEquals(
            RunProgressDensityTier.MICRO_PILL,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.MICRO_PILL,
                totalDragDeltaPx = 56f,
                thresholdPx = threshold,
            ),
        )
        // Small jitter below threshold keeps current tier
        assertEquals(
            RunProgressDensityTier.SUMMARY_BAR,
            RunProgressDensityTier.resolveVerticalDragTarget(
                current = RunProgressDensityTier.SUMMARY_BAR,
                totalDragDeltaPx = -18f,
                thresholdPx = threshold,
            ),
        )
    }

    @Test
    fun attentionElevatesMicroPillAndNonExpandableClampsInline() {
        assertEquals(
            RunProgressDensityTier.SUMMARY_BAR,
            RunProgressDensityTier.resolveEffectiveTier(
                preferred = RunProgressDensityTier.MICRO_PILL,
                needsAttention = true,
                hasExpandableContent = true,
            ),
        )
        assertEquals(
            RunProgressDensityTier.INLINE_EXPANDED,
            RunProgressDensityTier.resolveEffectiveTier(
                preferred = RunProgressDensityTier.INLINE_EXPANDED,
                needsAttention = true,
                hasExpandableContent = true,
            ),
        )
        assertEquals(
            RunProgressDensityTier.SUMMARY_BAR,
            RunProgressDensityTier.resolveEffectiveTier(
                preferred = RunProgressDensityTier.INLINE_EXPANDED,
                needsAttention = false,
                hasExpandableContent = false,
            ),
        )
        assertEquals(
            RunProgressDensityTier.MICRO_PILL,
            RunProgressDensityTier.resolveEffectiveTier(
                preferred = RunProgressDensityTier.MICRO_PILL,
                needsAttention = false,
                hasExpandableContent = false,
            ),
        )
    }

    @Test
    fun formatsCompactElapsedForSecondsHoursAndMultiDayDaemons() {
        assertEquals("00:33", RunProgressDensityTier.formatCompactRunElapsedSeconds(33L))
        assertEquals("14:08", RunProgressDensityTier.formatCompactRunElapsedSeconds(14L * 60L + 8L))
        assertEquals("2h05m", RunProgressDensityTier.formatCompactRunElapsedSeconds(2L * 3600L + 5L * 60L + 19L))
        assertEquals("2d 10h", RunProgressDensityTier.formatCompactRunElapsedSeconds(58L * 3600L + 31L * 60L + 15L))
        assertEquals("3d", RunProgressDensityTier.formatCompactRunElapsedSeconds(72L * 3600L))
        assertEquals("", RunProgressDensityTier.formatCompactRunElapsedSeconds(-5L))
    }
}
