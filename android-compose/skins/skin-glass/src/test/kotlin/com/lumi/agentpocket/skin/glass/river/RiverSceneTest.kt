package com.lumi.agentpocket.skin.glass.river

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import com.lumi.agentpocket.ui.contract.render.resolveUiRenderPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RiverSceneTest {
    private class Sample : RiverCurrent.Ink {
        val points = mutableListOf<Pair<Float, Float>>()
        var strokes = 0
        override fun dot(x: Float, y: Float, radius: Float, color: Int) {
            assertTrue(x.isFinite() && y.isFinite() && radius > 0f)
            points += x to y
        }
        override fun stroke(x: Float, y: Float, x2: Float, y2: Float, width: Float, color: Int) {
            assertTrue(x.isFinite() && y.isFinite() && x2.isFinite() && y2.isFinite() && width > 0f)
            strokes++
        }
    }

    private fun RiverCurrent.sample(reading: Boolean = false, still: Boolean = false) =
        Sample().also { draw(it, 410f, 820f, reading, still) }

    @Test fun ripplesReachTheTouchPointAndExpireWithoutMovingTheUnderlyingCurrent() {
        val touched = RiverCurrent(true)
        val normal = RiverCurrent(true)
        touched.ripple(120f, 380f, true, 1f)
        assertTrue(touched.rippling())
        assertTrue(touched.sample().points.takeLast(80).all {
            kotlin.math.abs(it.first - 120f) < 12 && kotlin.math.abs(it.second - 380f) < 12
        })
        assertEquals(normal.sample(still = true).points, touched.sample(still = true).points)
        val before = normal.sample()
        repeat(5) { touched.advance(.05f, false); normal.advance(.05f, false) }
        assertNotEquals(before.points, normal.sample().points)
        assertTrue(touched.sample().strokes > normal.sample().strokes)
        repeat(28) { touched.advance(.05f, false); normal.advance(.05f, false) }
        assertFalse(touched.rippling())
        assertEquals(normal.sample().points, touched.sample().points)
    }

    @Test fun longDragHasBoundedCostAndReadingSuppressesBrightTracers() {
        val water = RiverCurrent(false)
        val home = water.sample()
        assertTrue(water.sample(reading = true).points.size < home.points.size)
        repeat(900) {
            water.advance(.03f, false)
            water.ripple((it % 400).toFloat(), 200f, true, 1f)
        }
        assertTrue(water.sample().strokes <= home.strokes + 4 * 128)
        water.clearRipples()
        assertFalse(water.rippling())
    }

    @Test fun backgroundIsDeterministicAndBoundedOnLargeTablets() {
        assertArrayEquals(RiverLight.bake(160, 300, true), RiverLight.bake(160, 300, true))
        val wide = riverTextureSize(2800, 1600)
        val portrait = riverTextureSize(1600, 2800)
        assertEquals(wide.width, portrait.height)
        assertEquals(wide.height, portrait.width)
        assertTrue(wide.width * wide.height <= 384 * 1024)
        assertTrue(riverTextureSize(4096, 320).width <= 1024)
        assertFalse(RiverLight.bake(160, 300, true).contentEquals(RiverLight.bake(160, 300, false)))
    }

    @Test fun reducedMotionAndPreviewsNeverStartTheClock() {
        val base = resolveUiRenderPolicy(UiRenderTier.BALANCED, true, 31, 700)
        assertTrue(riverAnimated(base, false, true))
        assertFalse(riverAnimated(base, true, true))
        assertFalse(riverAnimated(base.copy(reduceMotion = true), false, true))
        assertFalse(riverAnimated(base, false, false))
        for (tier in listOf(UiRenderTier.BATTERY_SAVER, UiRenderTier.SMOOTH_FIRST)) {
            assertFalse(riverAnimated(resolveUiRenderPolicy(tier, true, 34), false, true))
        }
    }

    @Test fun dayAndNightPaletteRetainReadingContrastEvenOnExtremePixels() {
        for (night in listOf(false, true)) {
            val key = GlassSkinManifest.RIVER
            assertNotNull(GlassSkinManifest.resolvedMeta().palette(key, night))
            val canvas = readingVeil(night).compositeOver(if (night) Color.White else Color.Black)
            val tokens = resolveGlassUiSkinTokens(night, key, sdkInt = 31).colors
            fun contrast(text: Color): Float {
                val a = text.compositeOver(canvas).luminance() + .05f
                val b = canvas.luminance() + .05f
                return maxOf(a, b) / minOf(a, b)
            }
            assertTrue(contrast(tokens.inkPrimary) >= 7f)
            assertTrue(contrast(tokens.inkSecondary) >= 4.5f)
        }
    }
}
