package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-203: Unified golden 42% four-pointed starburst Bézier geometry and app-wide adoption audit.
 */
class StarburstGlyphTest {

    @Test
    fun goldenStarburstConstantsProduceFortyTwoPercentDiagonalWaist() {
        assertEquals(0.43f, STARBURST_SHOULDER_RATIO, 0.0001f)
        assertEquals(0.035f, STARBURST_WING_FULLNESS, 0.0001f)

        val waist = starburstDiagonalWaistRatio()
        assertTrue(
            "45-degree diagonal waist ratio ($waist) must land in the golden 0.40..0.44 interval",
            waist in 0.40f..0.44f
        )
        assertEquals(0.4234f, waist, 0.001f)

        // Verify curve formula distinguishes golden 42% from overly thin 34% and bloated 55% curves
        val skinnyWaist = starburstDiagonalWaistRatio(shoulderRatio = 0.28f, wingFullness = 0.02f)
        val plumpWaist = starburstDiagonalWaistRatio(shoulderRatio = 0.65f, wingFullness = 0.05f)
        assertTrue("Golden waist ($waist) must be fuller than skinny ($skinnyWaist)", waist > skinnyWaist)
        assertTrue("Golden waist ($waist) must be crisper than bloated ($plumpWaist)", waist < plumpWaist)
    }

    @Test
    fun starburstGlyphRemainsStrictlyZeroGlassProbeForPaperSkin() {

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val ratio = starburstDiagonalWaistRatio()
            assertTrue(ratio in 0.40f..0.44f)
            assertEquals(emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

}
