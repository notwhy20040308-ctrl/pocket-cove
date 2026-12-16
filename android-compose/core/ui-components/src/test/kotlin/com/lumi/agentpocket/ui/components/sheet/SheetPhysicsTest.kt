package com.lumi.agentpocket.ui.components.sheet

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

public class SheetPhysicsTest {
    @Test
    public fun peekOffsetClampsFractionAndHandlesEdgeHeights() {
        assertEquals(0f, SheetPhysics.resolvePeekOffsetPx(sheetHeightPx = 1000f, peekFraction = null), 0.001f)
        assertEquals(0f, SheetPhysics.resolvePeekOffsetPx(sheetHeightPx = 0f, peekFraction = 0.6f), 0.001f)
        assertEquals(400f, SheetPhysics.resolvePeekOffsetPx(sheetHeightPx = 1000f, peekFraction = 0.6f), 0.001f)
        // Lower bound clamps to 0.35 -> offset 650px
        assertEquals(650f, SheetPhysics.resolvePeekOffsetPx(sheetHeightPx = 1000f, peekFraction = 0.10f), 0.001f)
        // Upper bound clamps to 0.92 -> offset 80px
        assertEquals(80f, SheetPhysics.resolvePeekOffsetPx(sheetHeightPx = 1000f, peekFraction = 0.99f), 0.001f)
    }

    @Test
    public fun settleActionResolvesVelocityAndPositionThresholdsWithoutPeek() {
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 50f,
                sheetHeightPx = 1000f,
                velocityY = 2300f,
                peekFraction = null,
            ),
        )
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 100f,
                sheetHeightPx = 1000f,
                velocityY = 1200f,
                peekFraction = null,
            ),
        )
        assertEquals(
            SheetSettleAction.Expand,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 600f,
                sheetHeightPx = 1000f,
                velocityY = -950f,
                peekFraction = null,
            ),
        )
        assertEquals(
            SheetSettleAction.Expand,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 280f,
                sheetHeightPx = 1000f,
                velocityY = 0f,
                peekFraction = null,
            ),
        )
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 281f,
                sheetHeightPx = 1000f,
                velocityY = 0f,
                peekFraction = null,
            ),
        )
    }

    @Test
    public fun settleActionResolvesThreeAnchorPeekThresholds() {
        // sheetHeight = 1000, peekFraction = 0.6 -> peekOff = 400
        // expandThreshold = 400 * 0.52 = 208; dismissThreshold = 400 + 600 * 0.34 = 604
        val mediumFlick = SheetPhysics.resolveSettleAction(
            currentOffsetPx = 120f,
            sheetHeightPx = 1000f,
            velocityY = 1300f,
            peekFraction = 0.6f,
        )
        assertTrue(mediumFlick is SheetSettleAction.Peek)
        assertEquals(400f, (mediumFlick as SheetSettleAction.Peek).targetOffsetPx, 0.01f)
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 390f,
                sheetHeightPx = 1000f,
                velocityY = 1300f,
                peekFraction = 0.6f,
            ),
        )
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 120f,
                sheetHeightPx = 1000f,
                velocityY = 2300f,
                peekFraction = 0.6f,
            ),
        )
        assertEquals(
            SheetSettleAction.Expand,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 200f,
                sheetHeightPx = 1000f,
                velocityY = 0f,
                peekFraction = 0.6f,
            ),
        )
        val slowMid = SheetPhysics.resolveSettleAction(
            currentOffsetPx = 350f,
            sheetHeightPx = 1000f,
            velocityY = 0f,
            peekFraction = 0.6f,
        )
        assertTrue(slowMid is SheetSettleAction.Peek)
        assertEquals(400f, (slowMid as SheetSettleAction.Peek).targetOffsetPx, 0.01f)
        assertEquals(
            SheetSettleAction.Dismiss,
            SheetPhysics.resolveSettleAction(
                currentOffsetPx = 610f,
                sheetHeightPx = 1000f,
                velocityY = 0f,
                peekFraction = 0.6f,
            ),
        )
    }

    @Test
    public fun padFloatingCardGatingRespectsWidthFullBleedAndSkinSupport() {
        assertFalse(SheetPhysics.isPadFloatingCard(fullBleedTop = false, screenWidthDp = 839))
        assertTrue(SheetPhysics.isPadFloatingCard(fullBleedTop = false, screenWidthDp = 840))
        assertFalse(SheetPhysics.isPadFloatingCard(fullBleedTop = true, screenWidthDp = 1280))
        assertFalse(
            SheetPhysics.isPadFloatingCard(
                fullBleedTop = false,
                screenWidthDp = 1280,
                supportsPadFloatingCard = false,
            ),
        )
        assertEquals(24.dp, SheetPhysics.resolveEffectiveCornerRadius(28.dp, 26.dp, isPadFloatingCard = true))
        assertEquals(28.dp, SheetPhysics.resolveEffectiveCornerRadius(28.dp, 26.dp, isPadFloatingCard = false))
        assertEquals(26.dp, SheetPhysics.resolveEffectiveCornerRadius(Dp.Unspecified, 26.dp, isPadFloatingCard = false))
        assertEquals(840.dp, SheetPhysics.resolvePadMaxHeightDp(screenHeightDp = 1000))
        assertEquals(360.dp, SheetPhysics.resolvePadMaxHeightDp(screenHeightDp = 300))
    }

    @Test
    public fun entranceOffsetAndScrimAlphaFollowUnifiedCurves() {
        assertEquals(1000f, SheetPhysics.resolveEntranceStartOffsetPx(1000f, 0f, null), 0.001f)
        assertEquals(120f, SheetPhysics.resolveEntranceStartOffsetPx(1000f, 0f, 120f), 0.001f)
        // Travel capped at 25% of remaining travel (1000 - 400) * 0.25 = 150 -> 400 + 150 = 550
        assertEquals(550f, SheetPhysics.resolveEntranceStartOffsetPx(1000f, 400f, 300f), 0.001f)

        assertEquals(0.35f, SheetPhysics.resolveEnteringPanelTint(0f), 0.001f)
        assertEquals(1.0f, SheetPhysics.resolveEnteringPanelTint(1f), 0.001f)
        assertEquals(0.72f, SheetPhysics.resolveEnteringPanelContentAlpha(0f), 0.001f)
        assertEquals(1.0f, SheetPhysics.resolveEnteringPanelContentAlpha(1f), 0.001f)

        assertEquals(
            0f,
            SheetPhysics.resolveScrimAlpha(
                maxScrimAlpha = 0.6f,
                sheetHeightPx = 0f,
                offsetPx = Float.NaN,
                animateEntranceOnMount = true,
                entryTint = 1f,
            ),
            0.001f,
        )
        assertEquals(
            0.3f,
            SheetPhysics.resolveScrimAlpha(
                maxScrimAlpha = 0.6f,
                sheetHeightPx = 1000f,
                offsetPx = 500f,
                animateEntranceOnMount = true,
                entryTint = 1f,
            ),
            0.001f,
        )
    }

    @Test
    public fun motionGovernorTokenLeasesReleaseCleanlyAcrossRepeatedSheetResizeCycles() {
        val governor = com.lumi.agentpocket.ui.contract.render.UiSurfaceMotionGovernor
        governor.resetForTest()
        try {
            assertFalse(governor.isAnySurfaceResizing)
            repeat(5) {
                val sheetToken = Any()
                governor.acquireResize(sheetToken)
                assertTrue("Governor must pause backdrop while active sheet resizes", governor.isAnySurfaceResizing)
                assertEquals(1, governor.activeResizeCount)
                governor.releaseResize(sheetToken)
                assertFalse("Governor must immediately resume backdrop after resize settles", governor.isAnySurfaceResizing)
                assertEquals(0, governor.activeResizeCount)
            }
            val outerSheet = Any()
            val nestedSheet = Any()
            governor.acquireResize(outerSheet)
            governor.acquireResize(nestedSheet)
            assertEquals(2, governor.activeResizeCount)
            governor.releaseResize(outerSheet)
            assertTrue("Nested sheet resize must keep governor paused until its own token releases", governor.isAnySurfaceResizing)
            governor.releaseResize(nestedSheet)
            assertFalse("Releasing all tokens must unconditionally resume snowfall", governor.isAnySurfaceResizing)
        } finally {
            governor.resetForTest()
        }
    }
}
