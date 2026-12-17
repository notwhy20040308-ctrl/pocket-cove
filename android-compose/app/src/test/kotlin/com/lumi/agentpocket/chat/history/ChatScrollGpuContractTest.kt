package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.math.ceil
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollGpuContractTest {
    @Test
    fun statusMaskRetainsOriginalPixelStopsWhileDrawingOnlyTheTopBand() {
        val height = 1600f
        val fade = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 60f, 20f))

        assertEquals(60f, fade.clearFraction * height, 0.001f)
        assertEquals(69f, fade.rampFraction * height, 0.001f)
        assertEquals(80f, fade.opaqueFraction * height, 0.001f)
        assertEquals(80f, fade.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskRoundsTheCoverageOutwardAfterTheOriginalStops() {
        val height = 1000f
        val fade = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 50.4f, 10.3f))

        assertEquals(50.4f, fade.clearFraction * height, 0.001f)
        assertEquals(60.7f, fade.opaqueFraction * height, 0.001f)
        assertEquals(61f, fade.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskKeepsTheClampsForTinyViewportsAndThinRamps() {
        assertNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(1f, 60f, 20f))
        val short = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(8f, 60f, 20f))
        assertEquals(0.985f, short.clearFraction, 0f)
        assertEquals(0.992f, short.rampFraction, 0f)
        assertEquals(1f, short.opaqueFraction, 0f)
        assertEquals(8f, short.drawHeightPx, 0f)

        val height = 2400f
        val tall = requireNotNull(ProgressiveScrollEdgeMath.resolveStatusBarContentFade(height, 24f, 0f))
        assertEquals(0.010f, tall.clearFraction, 0.00001f)
        assertEquals(0.011f, tall.rampFraction, 0.00001f)
        assertEquals(0.012f, tall.opaqueFraction, 0.00001f)
        assertEquals(ceil(tall.opaqueFraction * height), tall.drawHeightPx, 0f)
    }

    @Test
    fun statusMaskModifierKeepsItsCacheAcrossEquivalentRecompositions() {
        val original = Modifier.statusBarContentFadeMask(28.dp)
        assertEquals(original, Modifier.statusBarContentFadeMask(28.dp))
        assertNotEquals(original, Modifier.statusBarContentFadeMask(32.dp))
        assertNotEquals(original, Modifier.statusBarContentFadeMask(28.dp, 12.dp))
    }

    @Test
    fun captureCoversEntryVisibleExitAndInterruptedEntryUntilIdle() {
        assertFalse(shouldCaptureJumpPillBackdrop(false, false, false))
        assertTrue(shouldCaptureJumpPillBackdrop(false, true, false))
        assertTrue(shouldCaptureJumpPillBackdrop(false, true, true))
        assertTrue(shouldCaptureJumpPillBackdrop(true, true, false))
        assertTrue(shouldCaptureJumpPillBackdrop(true, false, false))
        assertTrue(shouldCaptureJumpPillBackdrop(true, false, true))
        assertTrue(shouldCaptureJumpPillBackdrop(false, false, true))
        assertFalse(shouldCaptureJumpPillBackdrop(false, false, false))
    }

    @Test
    fun dualEdgeChromeDissolveClearsOnlyOuterGapsSoCardsStillRefractBehindGlassBars() {
        val height = 2400f
        val topExpanded = requireNotNull(
            ProgressiveScrollEdgeMath.resolveTopChromeContentFade(
                heightPx = height,
                statusTopPx = 100f,
                topChromeBottomPx = 360f,
                topGapExtraPx = 12f,
                topGapFeatherPx = 18f,
                statusOnlyFadePx = 24f,
            ),
        )
        // Clears strictly status bar + narrow top air gap, finishing well inside top rim so cards
        // remain 100% opaque behind the Top Bar and visible reading prose below is never faded.
        assertEquals(112f, topExpanded.clearEndPx, 0.01f)
        assertEquals(130f, topExpanded.opaqueEndPx, 0.01f)
        assertTrue(topExpanded.opaqueEndPx < 360f * 0.55f)
        assertEquals(130f, topExpanded.drawHeightPx, 0.01f)

        // Tucked top bar falls back to tight status-bar dissolve; fullscreen + tucked bypasses completely.
        val topTucked = requireNotNull(
            ProgressiveScrollEdgeMath.resolveTopChromeContentFade(
                heightPx = height,
                statusTopPx = 100f,
                topChromeBottomPx = 0f,
                topGapExtraPx = 12f,
                topGapFeatherPx = 18f,
                statusOnlyFadePx = 24f,
            ),
        )
        assertEquals(100f, topTucked.clearEndPx, 0.01f)
        assertEquals(124f, topTucked.opaqueEndPx, 0.01f)
        assertNull(
            ProgressiveScrollEdgeMath.resolveTopChromeContentFade(
                heightPx = height,
                statusTopPx = 0f,
                topChromeBottomPx = 0f,
                topGapExtraPx = 12f,
                topGapFeatherPx = 18f,
                statusOnlyFadePx = 24f,
            ),
        )

        // Bottom composer clears strictly the narrow gesture gap beneath the composer pill,
        // keeping cards 100% opaque behind the composer and prose above it razor-sharp.
        val botExpanded = requireNotNull(
            ProgressiveScrollEdgeMath.resolveBottomChromeContentFade(
                heightPx = height,
                navBottomPx = 60f,
                bottomChromeHeightPx = 380f,
                bottomGapExtraPx = 18f,
                bottomGapFeatherPx = 24f,
                navOnlyFadePx = 24f,
            ),
        )
        assertEquals(78f, botExpanded.clearEndPx, 0.01f)
        assertEquals(102f, botExpanded.opaqueEndPx, 0.01f)
        assertTrue(botExpanded.opaqueEndPx < 380f * 0.55f)
        assertEquals(102f, botExpanded.drawHeightPx, 0.01f)

        // Both disabled bypasses offscreen compositing completely; stable readers preserve modifier equality.
        val base = Modifier
        assertSame(
            base,
            base.chromeEdgeContentFadeMask(statusTopDp = 28.dp, topEnabled = false, bottomEnabled = false),
        )
        val topReader = { 360 }
        val botReader = { 380 }
        val m1 = base.chromeEdgeContentFadeMask(
            statusTopDp = 28.dp,
            topEnabled = true,
            navBottomDp = 20.dp,
            bottomEnabled = true,
            topChromeHeightPx = topReader,
            bottomChromeHeightPx = botReader,
        )
        val m2 = base.chromeEdgeContentFadeMask(
            statusTopDp = 28.dp,
            topEnabled = true,
            navBottomDp = 20.dp,
            bottomEnabled = true,
            topChromeHeightPx = topReader,
            bottomChromeHeightPx = botReader,
        )
        assertEquals(m1, m2)
    }

    @Test
    fun crystalGlassPresetsDissolveHighFrequencyInkWhilePreservingRefractionAndNaturalHue() {
        val dayBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = false)
        val dayOverlay = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = true)
        val nightBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = true, overTextOverlay = false)
        val nightOverlay = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = true, overTextOverlay = true)

        // Day CHROME (Top Bar, Bottom Composer): crisp 4.8dp crystal blur + wide 24dp/44dp 3D lens
        // with depthEffect & corner chromaticAberration so scrolling text visibly bends behind bars (P-46I).
        assertEquals(4.8f, dayBar.blurDp, 0.001f)
        assertEquals(24f, dayBar.lensHeightDp, 0.001f)
        assertEquals(44f, dayBar.lensAmountDp, 0.001f)
        assertEquals(0.035f, dayBar.brightness, 0.001f)
        assertEquals(0.88f, dayBar.contrast, 0.001f)
        assertEquals(1.36f, dayBar.saturation, 0.001f)
        assertEquals(0.045f, dayBar.dayCoreAlpha, 0.001f)
        assertEquals(0.12f, dayBar.dayMaxVeilAlpha, 0.001f)
        assertEquals(0.06f, dayBar.dayCoreBackdropMix, 0.001f)
        assertTrue(dayBar.chromaticAberration)
        assertTrue(dayBar.depthEffect)

        // Day overTextOverlay CHROME (Bottom Dock, Top Orbs, Jump Pill, Progress Pill): crisp light blur + real 3D droplet lens.
        assertEquals(4.5f, dayOverlay.blurDp, 0.001f)
        assertEquals(18f, dayOverlay.lensHeightDp, 0.001f)
        assertEquals(38f, dayOverlay.lensAmountDp, 0.001f)
        assertEquals(0.03f, dayOverlay.brightness, 0.001f)
        assertEquals(0.90f, dayOverlay.contrast, 0.001f)
        assertEquals(1.40f, dayOverlay.saturation, 0.001f)
        assertEquals(0.045f, dayOverlay.dayCoreAlpha, 0.001f)
        assertEquals(0.12f, dayOverlay.dayMaxVeilAlpha, 0.001f)
        assertEquals(0.06f, dayOverlay.dayCoreBackdropMix, 0.001f)
        assertTrue(dayOverlay.chromaticAberration)
        assertTrue(dayOverlay.depthEffect)

        // Night CHROME & overTextOverlay: clear smoked obsidian crystal with full 3D convex lens refraction.
        assertEquals(4.2f, nightBar.blurDp, 0.001f)
        assertEquals(24f, nightBar.lensHeightDp, 0.001f)
        assertEquals(44f, nightBar.lensAmountDp, 0.001f)
        assertEquals(0.02f, nightBar.brightness, 0.001f)
        assertEquals(0.90f, nightBar.contrast, 0.001f)
        assertEquals(1.34f, nightBar.saturation, 0.001f)
        assertEquals(0.28f, nightBar.nightTopAlpha, 0.001f)
        assertEquals(0.16f, nightBar.nightMidAlpha, 0.001f)
        assertEquals(0.24f, nightBar.nightBotAlpha, 0.001f)
        assertTrue(nightBar.chromaticAberration)
        assertTrue(nightBar.depthEffect)

        assertEquals(4.2f, nightOverlay.blurDp, 0.001f)
        assertEquals(18f, nightOverlay.lensHeightDp, 0.001f)
        assertEquals(38f, nightOverlay.lensAmountDp, 0.001f)
        assertEquals(0.02f, nightOverlay.brightness, 0.001f)
        assertEquals(0.92f, nightOverlay.contrast, 0.001f)
        assertEquals(1.36f, nightOverlay.saturation, 0.001f)
        assertTrue(nightOverlay.chromaticAberration)
        assertTrue(nightOverlay.depthEffect)
    }
}
