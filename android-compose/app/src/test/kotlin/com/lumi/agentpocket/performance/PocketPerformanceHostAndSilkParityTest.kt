package com.lumi.agentpocket

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketPerformanceHostAndSilkParityTest {

    @Test
    fun unifiedHostControlsPrewarmAndHazeBackdropAcrossTiers() {
        // Unified Haze real-time synchronous blur applies across BOTH API 31 tablets and API 33+ phones.
        val tabletDefault = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            isPaper = false,
            sdkInt = Build.VERSION_CODES.S,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 640,
        )
        assertTrue(tabletDefault.isTablet)
        assertTrue(tabletDefault.supportsDownsampledBackdropToggle)
        assertTrue(tabletDefault.backdropCapture.enabled)
        assertEquals(18f, tabletDefault.backdropCapture.blurRadiusDp, 0.01f)
        assertTrue(tabletDefault.streamPrewarm.enabled)
        assertTrue(tabletDefault.streamPrewarm.scrollDebounceMs <= 20L)
        assertTrue(tabletDefault.sessionPrewarm.enabled)

        // Turning off master prewarm disables BOTH viewport and session prewarm cleanly.
        val prewarmOff = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            isPaper = false,
            prewarmEnabled = false,
            downsampledBackdropEnabled = true,
            sdkInt = Build.VERSION_CODES.S,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 640,
        )
        assertFalse(prewarmOff.streamPrewarm.enabled)
        assertFalse(prewarmOff.sessionPrewarm.enabled)
        assertEquals(0, prewarmOff.sessionPrewarm.maxCandidates)

        // Turning off backdrop blur toggle disables Haze backdrop cleanly.
        val backdropOff = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.BALANCED,
            isPaper = false,
            prewarmEnabled = true,
            downsampledBackdropEnabled = false,
            sdkInt = Build.VERSION_CODES.S,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 640,
        )
        assertFalse(backdropOff.backdropCapture.enabled)
        assertFalse(backdropOff.renderPolicy.allowDownsampledOpticalBackdrop)
    }

    @Test
    fun balancedTabletAndPhoneShareUnifiedHazeBudgetWithoutAsyncThrottle() {
        val tabletBalanced = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.BALANCED,
            isPaper = false,
            prewarmEnabled = true,
            downsampledBackdropEnabled = true,
            sdkInt = Build.VERSION_CODES.S,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 640,
        )
        val phoneBalanced = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.BALANCED,
            isPaper = false,
            prewarmEnabled = true,
            downsampledBackdropEnabled = true,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 390,
        )
        assertTrue(tabletBalanced.backdropCapture.enabled)
        assertTrue(phoneBalanced.backdropCapture.enabled)
        assertEquals(tabletBalanced.backdropCapture.blurRadiusDp, phoneBalanced.backdropCapture.blurRadiusDp, 0.01f)
    }

    @Test
    fun cpuSilkMeshNightBackdropMatchesCalmDeepObsidianParityWithPhoneAgsl() {
        val nightSpec = buildDreamAgslSpec(palette = "sky", nightMode = true, nightGlowScale = 1.0f)
        var maxBlue = 0
        var minLuma = 1.0
        var maxLuma = 0.0
        var sumLuma = 0.0
        var count = 0
        val w = 360f
        val h = 225f
        for (y in 8 until 225 step 16) {
            for (x in 8 until 360 step 18) {
                val argb = SilkMeshBackdropShader.evalPixelArgb(x.toFloat(), y.toFloat(), w, h, nightSpec)
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                if (b > maxBlue) maxBlue = b
                val luma = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
                if (luma < minLuma) minLuma = luma
                if (luma > maxLuma) maxLuma = luma
                sumLuma += luma
                count++
            }
        }
        val avgLuma = sumLuma / count
        // Deep nocturnal aurora silk (calm dark mode with unmistakable flowing silk folds, never flat black)
        assertTrue("Expected calm nocturnal silk average luminance (< 0.16), got $avgLuma", avgLuma < 0.16)
        assertTrue("Expected luminous night sapphire blue range (< 145), got $maxBlue", maxBlue < 145)
        // Rich organic silk-fold tonal depth so floating Liquid Glass lenses visibly refract light
        assertTrue("Expected rich organic silk fold tonal contrast (> 0.04), got ${maxLuma - minLuma}", (maxLuma - minLuma) > 0.04)
    }

    @Test
    fun compactAsyncSilkBackdropAndExpandedMarkdownCachesMatchBudgets() {
        assertEquals(200 to 125, SilkBackdropBitmapCache.dimensionsFor(landscape = true))
        assertEquals(125 to 200, SilkBackdropBitmapCache.dimensionsFor(landscape = false))
        assertEquals(640, MARKDOWN_AST_CACHE_MAX_ENTRIES)
        assertEquals(1024, MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES)

        val profile = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            isPaper = false,
            sdkInt = Build.VERSION_CODES.S,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 640,
        )
        assertEquals(640, profile.markdownCache.astMaxEntries)
        assertEquals(1024, profile.markdownCache.annotatedMaxEntries)
    }
}
