package com.lumi.agentpocket.glass

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.RenderPerformanceTier
import com.lumi.agentpocket.UnifiedGlassLevel
import com.lumi.agentpocket.ViewportContentKind
import com.lumi.agentpocket.ViewportContentRegion
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassOpticalBackend
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassOpticalBackendInput
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassOpticalBackendResolver
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassProxyPaletteResolver
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassRegisteredIsland
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassSceneProxyMath
import com.lumi.agentpocket.core.designsystem.glass.v2.PaneViewportRegions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassOpticalBackendAndProxyTest {

    @Test
    fun backendResolver_routesMatePadApi31BalancedToGles30Atlas_andSupportsRollback() {
        val dbyW09V2 = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 31,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BALANCED,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
            ),
        )
        assertEquals(GlassOpticalBackend.GLES30_ATLAS, dbyW09V2)

        val dbyW09LegacyRollback = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 31,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BALANCED,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = false,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
            ),
        )
        assertEquals(GlassOpticalBackend.LEGACY_DOWNSAMPLED, dbyW09LegacyRollback)

        val glFailureFallback = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 31,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BALANCED,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
                engineDegraded = true,
            ),
        )
        assertEquals(GlassOpticalBackend.CANVAS_FROST, glFailureFallback)
    }

    @Test
    fun backendResolver_routesApi35HighToKyantAgsl_andApi28OrStaticSafeToCanvasFrost() {
        val api35Phone = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 35,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.QUALITY_FIRST,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = false,
                supportsFullOptical = true,
            ),
        )
        assertEquals(GlassOpticalBackend.KYANT_AGSL, api35Phone)

        val api31BatterySaver = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 31,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BATTERY_SAVER,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
            ),
        )
        assertEquals(GlassOpticalBackend.CANVAS_FROST, api31BatterySaver)

        val api28Device = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 28,
                isPaperSkin = false,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BALANCED,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
            ),
        )
        assertEquals(GlassOpticalBackend.CANVAS_FROST, api28Device)

        val paper = GlassOpticalBackendResolver.resolve(
            GlassOpticalBackendInput(
                sdkInt = 31,
                isPaperSkin = true,
                glassRenderingEnabled = true,
                renderTier = RenderPerformanceTier.BALANCED,
                supportsLiveBackdrop = true,
                useGlassRendererV2 = true,
                allowDownsampledOpticalBackdrop = true,
                supportsFullOptical = false,
            ),
        )
        assertEquals(GlassOpticalBackend.PAPER, paper)
    }

    @Test
    fun proxyMath_cullsMidScreenRegionsOutsideBlurMarginAndDecomposesProseClouds() {
        val density = 2.0f
        val style = GlassProxyPaletteResolver.resolveIslandStyle(
            level = UnifiedGlassLevel.CHROME,
            night = true,
            palette = "sky",
            accent = Color(0xFF4C7BFF),
        )
        // Night glass must stay translucent rather than opaque 0.84 gray plastic
        val nightAlpha = ((style.bodyTopArgb ushr 24) and 0xFF) / 255f
        assertTrue("Expected translucent night glaze, got $nightAlpha", nightAlpha in 0.18f..0.55f)

        val topBar = GlassRegisteredIsland(
            id = "top_bar",
            level = UnifiedGlassLevel.CHROME,
            rootLeftPx = 680f,
            rootTopPx = 24f,
            rootWidthPx = 1840f,
            rootHeightPx = 96f,
            cornerRadiusPx = 48f,
            cornerExponent = 2.0f,
            style = style,
            night = true,
        )
        val paletteColors = GlassProxyPaletteResolver.resolveProxyPalette(
            night = true,
            palette = "sky",
            accent = Color(0xFF4C7BFF),
        )

        val regions = listOf(
            // Behind topBar -> MUST be kept (USER_BUBBLE -> 1 rect)
            ViewportContentRegion(0.35f, 0.94f, 40f, 160f, ViewportContentKind.USER_BUBBLE, accentMix = 1f),
            // Within 44dp (88px) below topBar -> MUST be kept (ASSISTANT_PROSE 2 lines -> 2 soft bands)
            ViewportContentRegion(0.06f, 0.88f, 170f, 360f, ViewportContentKind.ASSISTANT_PROSE, lineCountHint = 2),
            // Strictly mid-screen far away from topBar & outside left-pane X -> MUST be culled
            ViewportContentRegion(0.06f, 0.88f, 520f, 920f, ViewportContentKind.ASSISTANT_PROSE, lineCountHint = 3),
        )

        val rects = GlassSceneProxyMath.buildCulledProxyRects(
            islands = listOf(topBar),
            panesRegions = listOf(
                PaneViewportRegions(viewportLeftPx = 640f, viewportWidthPx = 1920f, regions = regions),
            ),
            density = density,
            paletteColors = paletteColors,
        )

        // 1 user bubble + 2 soft prose bands = 3 kept rects; mid-screen item was culled
        assertEquals(3, rects.size)
        // Verify pane offset translation (640 + 1920 * 0.35 = 1312)
        assertTrue(rects[0].leftPx > 1300f)
        // Prose bands keep soft low contrast alpha so Dual-Kawase prevents white text ghosting
        val bandAlpha = ((rects[1].colorArgb ushr 24) and 0xFF) / 255f
        assertTrue("Expected soft low-alpha prose band, got $bandAlpha", bandAlpha <= 0.36f)
    }

    @Test
    fun proxyMath_selectsCorrectOrientationResolution() {
        assertEquals(384 to 240, GlassSceneProxyMath.proxyResolution(2560f, 1600f))
        assertEquals(240 to 384, GlassSceneProxyMath.proxyResolution(1600f, 2560f))
        assertEquals(512 to 320, GlassSceneProxyMath.liveCaptureResolution(2560f, 1600f))
        assertEquals(320 to 512, GlassSceneProxyMath.liveCaptureResolution(1600f, 2560f))
    }

    @Test
    fun proxyMath_computesDisjointTopBottomChromeClipBandsAndSkipsMidScreenIdleUpdates() {
        val density = 2.0f
        val style = GlassProxyPaletteResolver.resolveIslandStyle(
            level = UnifiedGlassLevel.CHROME,
            night = false,
            palette = "sky",
            accent = Color(0xFF4C7BFF),
        )
        val topIsland = GlassRegisteredIsland(
            id = "top",
            level = UnifiedGlassLevel.CHROME,
            rootLeftPx = 40f,
            rootTopPx = 16f,
            rootWidthPx = 2480f,
            rootHeightPx = 96f,
            cornerRadiusPx = 48f,
            cornerExponent = 2.0f,
            style = style,
            night = false,
        )
        val bottomIsland = GlassRegisteredIsland(
            id = "bottom",
            level = UnifiedGlassLevel.CHROME,
            rootLeftPx = 240f,
            rootTopPx = 1440f,
            rootWidthPx = 2080f,
            rootHeightPx = 112f,
            cornerRadiusPx = 56f,
            cornerExponent = 2.0f,
            style = style,
            night = false,
        )
        val islands = listOf(topIsland, bottomIsland)
        val bands = GlassSceneProxyMath.computeLiveCaptureClipBands(
            islands = islands,
            captureLeftPx = 0f,
            captureTopPx = 0f,
            captureWidthPx = 2560f,
            captureHeightPx = 1600f,
            bufWidth = 512,
            bufHeight = 320,
            density = density,
        )
        assertEquals(2, bands.size)
        assertEquals(0, bands[0].top)
        assertTrue("Top band should stay in upper quarter, got ${bands[0].bottom}", bands[0].bottom < 90)
        assertTrue("Bottom band should stay in lower quarter, got ${bands[1].top}", bands[1].top > 240)
        assertEquals(320, bands[1].bottom)

        // Mid-screen streaming card far from top/bottom bars must not trigger idle captures
        val midOnly = listOf(
            ViewportContentRegion(0.1f, 0.9f, 540f, 920f, ViewportContentKind.ASSISTANT_PROSE, lineCountHint = 2),
        )
        assertEquals(
            false,
            GlassSceneProxyMath.anyRegionIntersectsChromeIslands(
                islands = islands,
                paneLeftPx = 0f,
                paneWidthPx = 2560f,
                regions = midOnly,
                density = density,
            ),
        )
        // Region near bottom composer bar must trigger capture
        val nearBottom = listOf(
            ViewportContentRegion(0.1f, 0.9f, 1380f, 1520f, ViewportContentKind.USER_BUBBLE, accentMix = 1f),
        )
        assertEquals(
            true,
            GlassSceneProxyMath.anyRegionIntersectsChromeIslands(
                islands = islands,
                paneLeftPx = 0f,
                paneWidthPx = 2560f,
                regions = nearBottom,
                density = density,
            ),
        )
    }
}
