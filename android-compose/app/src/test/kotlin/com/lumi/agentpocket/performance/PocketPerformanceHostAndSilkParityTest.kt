package com.lumi.agentpocket

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketPerformanceHostAndSilkParityTest {

    @Test
    fun unifiedHostControlsPrewarmAndDownsampledBackdropAcrossTiers() {
        // Default API 31 tablet profile uses real-pixel downsampled hardware RenderEffect blur
        // (0.20x capped at 480px long edge, 10dp blur matching Phone Path A, throttled scroll refresh).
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
        assertTrue(tabletDefault.backdropCapture.useGlassRendererV2)
        assertTrue(tabletDefault.renderPolicy.allowDownsampledOpticalBackdrop)
        assertEquals(0.20f, tabletDefault.backdropCapture.scale, 0.001f)
        assertEquals(10f, tabletDefault.backdropCapture.blurRadiusDp, 0.01f)
        assertTrue(tabletDefault.backdropCapture.idleRecordIntervalMs in 20L..60L)
        assertTrue(tabletDefault.backdropCapture.scrollRecordIntervalMs in 8L..24L)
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

        // Turning off tablet downsampled backdrop disables capture and renderPolicy flag together.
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
    fun balancedTabletThrottlesRealPixelBackdropDuringScrollAndRefreshesOnSettle() {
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
        val cap = tabletBalanced.backdropCapture
        assertTrue(cap.enabled)
        assertTrue(cap.useGlassRendererV2)
        assertFalse(cap.pauseDuringScroll)

        // During active scroll, BALANCED skips intermediate frames within scrollRecordIntervalMs (16ms = 60Hz)
        // without being clamped up by idleRecordIntervalMs (50ms).
        assertFalse(
            DownsampledBackdropMath.shouldRecordFrame(
                hasRecordedFrame = true,
                nowMs = 1_010L,
                lastRecordMs = 1_000L,
                sizeChanged = false,
                minIntervalMs = cap.idleRecordIntervalMs,
                isScrolling = true,
                justSettled = false,
                scrollIntervalMs = cap.scrollRecordIntervalMs,
                pauseDuringScroll = cap.pauseDuringScroll,
            )
        )
        // Once the 16ms scroll interval elapses, allows immediate 60Hz real-pixel refresh so blur locks to finger.
        assertTrue(
            DownsampledBackdropMath.shouldRecordFrame(
                hasRecordedFrame = true,
                nowMs = 1_018L,
                lastRecordMs = 1_000L,
                sizeChanged = false,
                minIntervalMs = cap.idleRecordIntervalMs,
                isScrolling = true,
                justSettled = false,
                scrollIntervalMs = cap.scrollRecordIntervalMs,
                pauseDuringScroll = cap.pauseDuringScroll,
            )
        )
        // Immediately refreshes when scroll settles regardless of interval.
        assertTrue(
            DownsampledBackdropMath.shouldRecordFrame(
                hasRecordedFrame = true,
                nowMs = 10_016L,
                lastRecordMs = 10_000L,
                sizeChanged = false,
                minIntervalMs = cap.idleRecordIntervalMs,
                isScrolling = false,
                justSettled = true,
                scrollIntervalMs = cap.scrollRecordIntervalMs,
                pauseDuringScroll = cap.pauseDuringScroll,
            )
        )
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
