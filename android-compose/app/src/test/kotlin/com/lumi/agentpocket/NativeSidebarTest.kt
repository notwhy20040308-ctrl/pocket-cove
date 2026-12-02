package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class NativeSidebarTest {
    @Test fun fractionalInsetsThatInvertedTheOldBoundsLeaveThePanelAtTheInset() {
        val top = 167.06667.dp
        val viewport = 523.63635.dp
        val usable = viewport - top - 80.dp
        val oldUpper = top + usable - usable
        assertEquals(167.06665.dp, oldUpper)
        assertThrows(IllegalArgumentException::class.java) { top.coerceIn(top, oldUpper) }
        for (fraction in listOf(0f, .55f, 1f)) {
            val position = placeSidebar(viewport, top, 80.dp, fraction)
            assertEquals(usable, position.height)
            assertEquals(top, position.panelTop)
        }
    }

    @Test fun keyboardAndCollapsedViewportsCanLeaveLessThanOneHandleOfSpace() {
        val top = 167.06667.dp
        for (bottom in listOf(132.93333.dp, 240.dp)) {
            assertEquals(SidebarPlacement(0.dp, top, top, 0.dp), placeSidebar(300.dp, top, bottom, 1f))
        }
        assertEquals(SidebarPlacement(0.dp, 0.dp, 0.dp, 0.dp), placeSidebar(0.dp, top, 80.dp, .55f))
        assertEquals(SidebarPlacement(20.dp, 100.dp, 100.dp, 0.dp), placeSidebar(300.dp, 100.dp, 180.dp, 1f))
    }

    @Test fun tallDrawerStaysDockedWhileTheHandleMoves() {
        val top = 96.dp
        fun position(fraction: Float) = placeSidebar(1000.dp, top, 104.dp, fraction)
        assertEquals(SidebarPlacement(800.dp, top, top, 744.dp), position(0f))
        assertEquals(SidebarPlacement(800.dp, top, 468.dp, 744.dp), position(.5f))
        assertEquals(SidebarPlacement(800.dp, top, 840.dp, 744.dp), position(1f))
    }

    @Test fun drawerDistanceAndFlingMirrorForOpeningAndClosing() {
        assertFalse(settleSidebar(false,.3f,30f))
        assertTrue(settleSidebar(false,.4f,30f))
        assertTrue(settleSidebar(false,.1f,651f))
        assertFalse(settleSidebar(true,.9f,-651f))
        assertTrue(settleSidebar(true,.7f,0f))
        assertFalse(settleSidebar(true,.6f,0f))
    }

    @Test fun drawerTracksHorizontalDragInBothDirectionsAndClampsToItsTravel() {
        assertEquals(.25f, sidebarDragProgress(0f, 80f, 320f, left = true), .001f)
        assertEquals(.25f, sidebarDragProgress(0f, -80f, 320f, left = false), .001f)
        assertEquals(.75f, sidebarDragProgress(1f, 80f, 320f, left = false), .001f)
        assertEquals(.75f, sidebarDragProgress(1f, -80f, 320f, left = true), .001f)
        assertEquals(0f, sidebarDragProgress(.75f, 330f, 320f, left = false), .001f)
        assertEquals(1f, sidebarDragProgress(.25f, -500f, 320f, left = false), .001f)
    }

    @Test fun drawerBottomClearsChatJumpCapsuleAndItsShadowAtBothEnds() {
        val viewport = 800.dp
        val bottom = 154.dp
        val capsuleTop = viewport - bottom + 2.dp - 42.dp
        for (fraction in listOf(0f, .55f, 1f)) {
            val drawer = placeSidebar(viewport, 140.dp, sidebarDrawerBottomInset(bottom, 24.dp), fraction)
            assertTrue(drawer.panelTop + drawer.height + 8.dp <= capsuleTop)
        }
    }

    @Test fun tuckedComposerRetains116DpWhileExpandedComposerKeepsItsCapsuleClearance() {
        for (chatBottom in listOf(0.dp, 48.dp, 60.dp)) {
            val bottom = sidebarDrawerBottomInset(chatBottom, 0.dp)
            assertEquals(116.dp, bottom)
            val drawer = placeSidebar(800.dp, 24.dp, bottom, .55f)
            assertEquals(684.dp, drawer.panelTop + drawer.height)
        }
        for (navigation in listOf(24.dp, 48.dp)) {
            val bottom = sidebarDrawerBottomInset(navigation + 12.dp, navigation)
            assertTrue(bottom > navigation + 56.dp + 54.dp)
        }
        assertEquals(210.dp, sidebarDrawerBottomInset(154.dp, 24.dp))
        assertEquals(0.dp, placeSidebar(100.dp, 24.dp, sidebarDrawerBottomInset(0.dp, 0.dp), .55f).height)
    }

    @Test fun glassLetsBlurredColorInWhilePaperKeepsOpaqueStockAndBothKeepReadableInk() {
        assertTrue(SidebarBackdropBlur >= 28.dp)
        for (paper in listOf(false, true)) for (night in listOf(false, true)) for (palette in listOf("mint", "sky", "cream")) {
            val ink = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette)
            val muted = if (paper) JournalPaper.inkMuted(night) else DreamColors.inkSecondary(night, palette)
            val accent = if (paper) JournalPaper.stamp(palette, night) else DreamColors.themeAccent(palette, night)
            val card = if (paper) JournalPaper.card(night) else DreamColors.glassCard(night)
            val skin = AdaptiveSheetTokens(paper, ink, muted, accent, muted, card, card, card)
            val overrides = ThemePaletteOverrides(card.copy(alpha = .35f).toArgb(), card.toArgb(), card.toArgb(), card.toArgb(), null)
            val tokens = ThemeTokens(overrides, overrides, null, null, null, null, null, null, null, null, null)
            for (candidate in listOf(null, tokens)) {
                val surface = resolveSidebarSurface(night, palette, skin, candidate)
                val alpha = surface.backgroundArgb ushr 24
                if (paper) assertEquals(255, alpha) else assertTrue(alpha in 191..229)
                val background = sidebarContrastSurface(Color(surface.backgroundArgb), night).toArgb()
                assertTrue(ContrastGuard.contrastRatio(surface.inkArgb, background) >= 7.0)
                assertTrue(ContrastGuard.contrastRatio(surface.mutedInkArgb, background) >= 4.5)
                assertTrue(ContrastGuard.contrastRatio(surface.accentArgb, background) >= 4.5)
                val onAccent = sidebarReadableColor(Color.White, Color(surface.accentArgb))
                assertTrue(ContrastGuard.contrastRatio(onAccent.toArgb(), surface.accentArgb) >= 4.5)
            }
        }
    }

    @Test fun edgeHandleEarVisualSpecsStayConsistentAcrossGlassAndPaperSkins() {
        assertEquals(64f, EDGE_HANDLE_HIT_WIDTH_DP, 0.01f)
        assertEquals(132f, EDGE_HANDLE_HIT_HEIGHT_DP, 0.01f)
        assertEquals(7.5f, EDGE_HANDLE_VISUAL_WIDTH_DP, 0.01f)
        assertEquals(54f, EDGE_HANDLE_VISUAL_HEIGHT_DP, 0.01f)
        assertEquals(11f, EDGE_HANDLE_ACTIVE_VISUAL_WIDTH_DP, 0.01f)
        assertEquals(62f, EDGE_HANDLE_ACTIVE_VISUAL_HEIGHT_DP, 0.01f)

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) for (palette in listOf("mint", "sky", "cream")) {
                val paperSpec = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = true)
                assertNull(paperSpec.glassTier)
                assertEquals(0f, paperSpec.elevationDp, 0.001f)
                assertEquals(JournalPaper.note(night), paperSpec.surfaceCore)

                val paperActiveSpec = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = true, active = true)
                assertNull(paperActiveSpec.glassTier)
                assertEquals(JournalPaper.stamp(palette, night), paperActiveSpec.borderColor)

                val glassSpec = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = false)
                assertEquals(GlassMaterialTier.FLOATING_GEM, glassSpec.glassTier)
                assertTrue(glassSpec.elevationDp > 0f)
                assertTrue(glassSpec.coreBarColor.alpha > 0.7f)

                val paperCaustic = resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = true)
                assertEquals(105f, paperCaustic.washVerticalRadiusDp, 0.01f)
                val paperStage = resolveEdgeArcStageVisualSpec(night = night, paper = true, progress = 1f)
                assertEquals(0.972f, paperStage.contentScale, 0.001f)
                val paperTrack = resolveEdgeRepositionTrackVisualSpec(night = night, palette = palette, paper = true)
                assertEquals(EDGE_REPOSITION_TRACK_WIDTH_DP, paperTrack.trackWidthDp, 0.001f)
                val paperReducedStage = resolveEdgeArcStageVisualSpec(night = night, paper = true, progress = 1f, reduceMotion = true)
                assertEquals(1f, paperReducedStage.contentScale, 0.001f)
                assertFalse(paperReducedStage.shouldMountBlur)
            }
            assertTrue("Expected zero GlassProbe hits from visual spec resolution, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }
    }
}
