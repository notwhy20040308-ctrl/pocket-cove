package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollGpuContractTest {
    @Test
    fun statusMaskRetainsOriginalPixelStopsWhileDrawingOnlyTheTopBand() {
        val height = 1600f
        val fade = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 60f, 20f))

        assertEquals(60f, fade.clearFraction * height, 0.001f)
        assertEquals(69f, fade.rampFraction * height, 0.001f)
        assertEquals(80f, fade.opaqueFraction * height, 0.001f)
        assertEquals(80f, fade.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskRoundsTheCoverageOutwardAfterTheOriginalStops() {
        val height = 1000f
        val fade = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 50.4f, 10.3f))

        assertEquals(50.4f, fade.clearFraction * height, 0.001f)
        assertEquals(60.7f, fade.opaqueFraction * height, 0.001f)
        assertEquals(61f, fade.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskKeepsTheClampsForTinyViewportsAndThinRamps() {
        assertNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(1f, 60f, 20f))
        val short = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(8f, 60f, 20f))
        assertEquals(0.985f, short.clearFraction, 0f)
        assertEquals(0.992f, short.rampFraction, 0f)
        assertEquals(1f, short.opaqueFraction, 0f)
        assertEquals(8f, short.drawHeightPx, 0f)

        val height = 2400f
        val tall = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 24f, 0f))
        assertEquals(0.010f, tall.clearFraction, 0.00001f)
        assertEquals(0.011f, tall.rampFraction, 0.00001f)
        assertEquals(0.012f, tall.opaqueFraction, 0.00001f)
        assertEquals(ceil(tall.opaqueFraction * height), tall.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskModifierKeepsItsCacheAcrossEquivalentRecompositions() {
        val original = Modifier.statusBarContentFadeMask(28.dp)
        assertEquals(original, Modifier.statusBarContentFadeMask(28.dp))
        assertNotEquals(original, Modifier.statusBarContentFadeMask(32.dp))
        assertNotEquals(original, Modifier.statusBarContentFadeMask(28.dp, 12.dp))
    }

    @Test
    fun captureCoversEntryVisibleExitAndInterruptedEntryUntilIdle() {
        assertFalse(shouldCaptureJumpPillBackdrop(false, false, false))
        assertTrue(shouldCaptureJumpPillBackdrop(false, true, false))
        assertTrue(shouldCaptureJumpPillBackdrop(false, true, true))
        assertTrue(shouldCaptureJumpPillBackdrop(true, true, false))
        assertTrue(shouldCaptureJumpPillBackdrop(true, false, false))
        assertTrue(shouldCaptureJumpPillBackdrop(true, false, true))
        assertTrue(shouldCaptureJumpPillBackdrop(false, false, true))
        assertFalse(shouldCaptureJumpPillBackdrop(false, false, false))
    }
}
