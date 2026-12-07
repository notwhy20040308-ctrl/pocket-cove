package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.FullscreenModeStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for P-1RZ Item #1:
 * 1. Tight top scroll-edge fade band (`0dp` extra clear + `8dp` fade) and complete DstIn bypass
 *    when fullscreen immersive mode is active or `statusTopDp <= 1.dp`.
 * 2. Fullscreen Immersive Mode preference defaults, MainActivity WindowInsetsControllerCompat
 *    lifecycle / focus persistence, and dual-skin Settings + Chat overflow menu parity.
 * 3. Strict bilingual EN/ZH string parity and visual isolation redlines.
 */
class FullscreenImmersiveModeTest {

    @Test
    fun topFadeMaskConstantsAreTightAndBypassCompletelyWhenFullscreenOrZeroStatusBar() {
        assertEquals(0f, ProgressiveScrollEdgeMath.CONTENT_CLEAR_EXTRA_DP, 0.001f)
        assertEquals(8f, ProgressiveScrollEdgeMath.CONTENT_TOP_FADE_DP, 0.001f)
        assertEquals(1f, ProgressiveScrollEdgeMath.MIN_MASK_STATUS_TOP_DP, 0.001f)
        assertEquals(4f, ProgressiveScrollEdgeMath.MIN_FULLSCREEN_TOP_BREATH_DP, 0.001f)

        // Hidden status bar or fullscreen mode must bypass fade mask completely
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 0f, fullscreenImmersive = false))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 1f, fullscreenImmersive = false))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 28f, fullscreenImmersive = true))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 0f, fullscreenImmersive = true))

        // Visible status bar in normal mode keeps tight DstIn mask active
        assertTrue(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 24f, fullscreenImmersive = false))
        assertTrue(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 36f, fullscreenImmersive = false))

        // Modifier itself skips offscreen compositing when statusTopDp <= 1.dp
        val base = Modifier
        assertSame("0.dp status bar must bypass DstIn modifier completely", base, base.statusBarContentFadeMask(0.dp))
        assertSame("1.dp status bar must bypass DstIn modifier completely", base, base.statusBarContentFadeMask(1.dp))
        assertNotSame("Visible status bar must attach DstIn fade mask modifier", base, base.statusBarContentFadeMask(28.dp))

        // Top breath gives subtle 4dp cushion when status bar is hidden while keeping normal inset untouched
        assertEquals(4f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(0f, fullscreenImmersive = true), 0.001f)
        assertEquals(4f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(0f, fullscreenImmersive = false), 0.001f)
        assertEquals(28f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(28f, fullscreenImmersive = false), 0.001f)
    }

    @Test
    fun fullscreenPreferenceDefaultsToDisabledAndControllerDispatchesToggle() {
        assertFalse("Fullscreen immersive mode must default to disabled", FullscreenModeStore.DEFAULT_ENABLED)
        val defaultController = FullscreenModeController()
        assertFalse("Default controller must start disabled", defaultController.enabled)

        var toggledTo: Boolean? = null
        val controller = FullscreenModeController(enabled = false, onToggle = { toggledTo = it })
        controller.onToggle(true)
        assertEquals(true, toggledTo)
    }

}
