package com.lumi.agentpocket

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmersiveChromeTuckTest {

    @Test
    fun isInCenterTuckZone_rejectsOuter16PercentEdgesAndAcceptsCenterBand() {
        val barWidth = 1000f

        // Left outer 16% edge-back / back-button guard zone
        assertFalse(isInCenterTuckZone(touchX = 0f, barWidthPx = barWidth))
        assertFalse(isInCenterTuckZone(touchX = 80f, barWidthPx = barWidth))
        assertFalse(isInCenterTuckZone(touchX = 159.9f, barWidthPx = barWidth))

        // Right outer 16% edge-back / menu-button guard zone
        assertFalse(isInCenterTuckZone(touchX = 840.1f, barWidthPx = barWidth))
        assertFalse(isInCenterTuckZone(touchX = 950f, barWidthPx = barWidth))
        assertFalse(isInCenterTuckZone(touchX = 1000f, barWidthPx = barWidth))

        // Center band [16%..84%] inclusive
        assertTrue(isInCenterTuckZone(touchX = 160f, barWidthPx = barWidth))
        assertTrue(isInCenterTuckZone(touchX = 500f, barWidthPx = barWidth))
        assertTrue(isInCenterTuckZone(touchX = 840f, barWidthPx = barWidth))

        // Invalid / zero widths reject safely
        assertFalse(isInCenterTuckZone(touchX = 50f, barWidthPx = 0f))
        assertFalse(isInCenterTuckZone(touchX = 50f, barWidthPx = -200f))
        assertFalse(isInCenterTuckZone(touchX = Float.NaN, barWidthPx = barWidth))
    }

    @Test
    fun resolveChromeTuckTarget_distanceThresholdFromNone() {
        val threshold = 180f
        val velocityThreshold = 1200f

        // Dragging left past distance threshold -> LEFT
        assertEquals(
            ChromeTuckSide.LEFT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = -181f,
                velocityPxPerSec = 0f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // Dragging right past distance threshold -> RIGHT
        assertEquals(
            ChromeTuckSide.RIGHT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = 181f,
                velocityPxPerSec = 0f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // Below threshold with slow release -> snaps back to NONE
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = -179f,
                velocityPxPerSec = -400f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = 140f,
                velocityPxPerSec = 500f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
    }

    @Test
    fun resolveChromeTuckTarget_fastFlingVelocityTriggersEvenWithShortTravel() {
        val threshold = 180f
        val velocityThreshold = 1200f

        // Crisp left flick with short drag distance -> LEFT
        assertEquals(
            ChromeTuckSide.LEFT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = -40f,
                velocityPxPerSec = -1350f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // Crisp right flick with short drag distance -> RIGHT
        assertEquals(
            ChromeTuckSide.RIGHT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.NONE,
                dragOffsetPx = 35f,
                velocityPxPerSec = 1450f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
    }

    @Test
    fun resolveChromeTuckTarget_gentleOppositeRestoreFromLeftAndRight() {
        val threshold = 200f // restore distance threshold = 130f
        val velocityThreshold = 1000f // restore velocity threshold = 700f

        // From LEFT: dragging right past 65% threshold -> restores to NONE
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.LEFT,
                dragOffsetPx = 131f,
                velocityPxPerSec = 0f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // From LEFT: fast rightward pull past 70% velocity threshold -> restores to NONE
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.LEFT,
                dragOffsetPx = 40f,
                velocityPxPerSec = 720f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // From LEFT: small hesitant pull -> stays LEFT
        assertEquals(
            ChromeTuckSide.LEFT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.LEFT,
                dragOffsetPx = 90f,
                velocityPxPerSec = 300f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // From RIGHT: dragging left past 65% threshold -> restores to NONE
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.RIGHT,
                dragOffsetPx = -131f,
                velocityPxPerSec = 0f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // From RIGHT: fast leftward pull past 70% velocity threshold -> restores to NONE
        assertEquals(
            ChromeTuckSide.NONE,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.RIGHT,
                dragOffsetPx = -30f,
                velocityPxPerSec = -750f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // From RIGHT: insufficient leftward pull -> stays RIGHT
        assertEquals(
            ChromeTuckSide.RIGHT,
            resolveChromeTuckTarget(
                current = ChromeTuckSide.RIGHT,
                dragOffsetPx = -80f,
                velocityPxPerSec = -250f,
                thresholdPx = threshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
    }

    @Test
    fun immersiveChromeState_independentTopAndBottomTransitionsWithImeLockGuard() {
        val initial = ImmersiveChromeState()
        assertFalse(initial.isTopTucked)
        assertFalse(initial.isBottomTucked)
        assertFalse(initial.isAnyTucked)

        // Tuck top to LEFT, bottom stays NONE
        val topLeft = initial.withTop(ChromeTuckSide.LEFT)
        assertEquals(ChromeTuckSide.LEFT, topLeft.topSide)
        assertEquals(ChromeTuckSide.NONE, topLeft.bottomSide)
        assertTrue(topLeft.isTopTucked)
        assertFalse(topLeft.isBottomTucked)

        // Tuck bottom to RIGHT independently while top stays LEFT
        val bothTucked = topLeft.withBottom(ChromeTuckSide.RIGHT, bottomLocked = false)
        assertEquals(ChromeTuckSide.LEFT, bothTucked.topSide)
        assertEquals(ChromeTuckSide.RIGHT, bothTucked.bottomSide)
        assertTrue(bothTucked.isTopTucked)
        assertTrue(bothTucked.isBottomTucked)

        // Restore top only -> bottom remains tucked RIGHT
        val bottomOnly = bothTucked.untuckTop()
        assertEquals(ChromeTuckSide.NONE, bottomOnly.topSide)
        assertEquals(ChromeTuckSide.RIGHT, bottomOnly.bottomSide)

        // Restore bottom -> both back to NONE
        val restored = bottomOnly.untuckBottom()
        assertEquals(ChromeTuckSide.NONE, restored.topSide)
        assertEquals(ChromeTuckSide.NONE, restored.bottomSide)

        // IME / focus / edit-banner lock prevents tucking bottom while allowing top tuck
        assertTrue(isBottomChromeTuckLocked(imeVisible = true, composerFocused = false, hasActiveEditBanner = false))
        assertTrue(isBottomChromeTuckLocked(imeVisible = false, composerFocused = true, hasActiveEditBanner = false))
        assertTrue(isBottomChromeTuckLocked(imeVisible = false, composerFocused = false, hasActiveEditBanner = true))
        assertFalse(isBottomChromeTuckLocked(imeVisible = false, composerFocused = false, hasActiveEditBanner = false))

        val blockedBottom = restored.withBottom(ChromeTuckSide.LEFT, bottomLocked = true)
        assertEquals(ChromeTuckSide.NONE, blockedBottom.bottomSide)

        // Top tuck still works freely even if bottom is locked
        val topStillWorks = blockedBottom.withTop(ChromeTuckSide.RIGHT)
        assertEquals(ChromeTuckSide.RIGHT, topStillWorks.topSide)
        assertEquals(ChromeTuckSide.NONE, topStillWorks.bottomSide)

        // Untucking an already-tucked bottom when lock engages is always allowed
        val untuckedOnIme = bothTucked.withBottom(ChromeTuckSide.NONE, bottomLocked = true)
        assertEquals(ChromeTuckSide.LEFT, untuckedOnIme.topSide)
        assertEquals(ChromeTuckSide.NONE, untuckedOnIme.bottomSide)
    }

    @Test
    fun computeChromeTuckVisuals_andBottomEarMarginAvoidJumpPillOverlap() {
        val rest = computeChromeTuckVisuals(offsetPx = 0f, barWidthPx = 1000f)
        assertEquals(0f, rest.translationX, 0.001f)
        assertEquals(1f, rest.alpha, 0.001f)
        assertEquals(1f, rest.scaleY, 0.001f)

        val halfway = computeChromeTuckVisuals(offsetPx = -500f, barWidthPx = 1000f)
        assertEquals(-500f, halfway.translationX, 0.001f)
        assertEquals(0.75f, halfway.alpha, 0.001f)
        assertEquals(0.98f, halfway.scaleY, 0.001f)

        val fullyTucked = computeChromeTuckVisuals(offsetPx = 1000f, barWidthPx = 1000f)
        assertEquals(1000f, fullyTucked.translationX, 0.001f)
        assertEquals(0f, fullyTucked.alpha, 0.001f)
        assertEquals(0.96f, fullyTucked.scaleY, 0.001f)

        // Right-docked bottom ear elevates cleanly above BottomEnd floating jump pill
        assertEquals(16.dp, resolveBottomEarBottomMarginDp(ChromeTuckSide.LEFT))
        assertEquals(56.dp, resolveBottomEarBottomMarginDp(ChromeTuckSide.RIGHT))
    }

    @Test
    fun earTabAttachesSystemGestureExclusion() {
        val src = File("src/main/kotlin/com/lumi/agentpocket/feature/chat/ImmersiveChromeTuck.kt").readText()
        val earBody = src
            .substringAfter("internal fun BoxScope.ImmersiveChromeEarTab(")
            .substringBefore("internal fun resolveEarTabGlassMaterialTier()")
        assertTrue(earBody.contains(".systemGestureExclusion()"))
    }
}
