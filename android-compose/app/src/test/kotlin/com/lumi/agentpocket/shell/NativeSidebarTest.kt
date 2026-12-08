package com.lumi.agentpocket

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
}
