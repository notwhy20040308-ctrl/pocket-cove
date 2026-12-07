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

        // Day CHROME (Top Bar, Bottom Composer): crisp crystal clarity without gray fog, razor-sharp bar text.
        assertEquals(13.5f, dayBar.blurDp, 0.001f)
        assertEquals(13f, dayBar.lensHeightDp, 0.001f)
        assertEquals(21f, dayBar.lensAmountDp, 0.001f)
        assertEquals(0.055f, dayBar.brightness, 0.001f)
        assertEquals(0.82f, dayBar.contrast, 0.001f)
        assertEquals(1.32f, dayBar.saturation, 0.001f)
        assertEquals(0.115f, dayBar.dayCoreAlpha, 0.001f)
        assertEquals(0.22f, dayBar.dayMaxVeilAlpha, 0.001f)
        assertEquals(0.24f, dayBar.dayCoreBackdropMix, 0.001f)
        assertFalse(dayBar.chromaticAberration)
        assertFalse(dayBar.depthEffect)

        // Day overTextOverlay CHROME (Floating Jump Pill, Slash Strip, Goal Strip): dissolves black prose + jewel prism edge.
        assertEquals(15.5f, dayOverlay.blurDp, 0.001f)
        assertEquals(12f, dayOverlay.lensHeightDp, 0.001f)
        assertEquals(20f, dayOverlay.lensAmountDp, 0.001f)
        assertEquals(0.075f, dayOverlay.brightness, 0.001f)
        assertEquals(0.76f, dayOverlay.contrast, 0.001f)
        assertEquals(1.30f, dayOverlay.saturation, 0.001f)
        assertEquals(0.145f, dayOverlay.dayCoreAlpha, 0.001f)
        assertEquals(0.26f, dayOverlay.dayMaxVeilAlpha, 0.001f)
        assertEquals(0.26f, dayOverlay.dayCoreBackdropMix, 0.001f)
        assertTrue(dayOverlay.chromaticAberration)
        assertFalse(dayOverlay.depthEffect)

        // Night CHROME & overTextOverlay: deeper crystal clarity with crisp cool-crystal specular rim.
        assertEquals(13f, nightBar.blurDp, 0.001f)
        assertEquals(0.015f, nightBar.brightness, 0.001f)
        assertEquals(0.88f, nightBar.contrast, 0.001f)
        assertEquals(1.34f, nightBar.saturation, 0.001f)
        assertEquals(0.34f, nightBar.nightTopAlpha, 0.001f)
        assertEquals(0.22f, nightBar.nightMidAlpha, 0.001f)
        assertEquals(0.30f, nightBar.nightBotAlpha, 0.001f)
        assertFalse(nightBar.chromaticAberration)
        assertFalse(nightBar.depthEffect)

        assertEquals(15f, nightOverlay.blurDp, 0.001f)
        assertEquals(0.015f, nightOverlay.brightness, 0.001f)
        assertEquals(0.84f, nightOverlay.contrast, 0.001f)
        assertEquals(1.34f, nightOverlay.saturation, 0.001f)
        assertTrue(nightOverlay.chromaticAberration)
        assertFalse(nightOverlay.depthEffect)

        // Hot-reload overrides via UiRemoteConfig reshape full glass optics live with zero APK rebuild.
        val hotConfig = UiRemoteConfig(
            dayBlurDp = 10.5f,
            dayBrightness = 0.03f,
            dayContrast = 0.92f,
            daySaturation = 1.20f,
            dayCoreAlpha = 0.09f,
            dayLensAmountDp = 22f,
            dayLensHeightDp = 15f,
            overlayBlurDp = 16.5f,
            overlayBrightness = 0.08f,
            overlayContrast = 0.72f,
            overlayCoreAlpha = 0.16f,
            overlayLensHeightDp = 11f,
            nightBlurDp = 11f,
            nightContrast = 0.94f,
            nightSaturation = 1.24f,
            nightCoreAlpha = 0.18f,
            chromaticAberration = true,
            depthEffect = true,
            rimPeakAlpha = 0.78f,
            sheenAlpha = 0.32f,
        )
        val hotDayBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = false, uiConfig = hotConfig)
        val hotDayOverlay = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = true, uiConfig = hotConfig)
        val hotNightBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = true, overTextOverlay = false, uiConfig = hotConfig)

        assertEquals(10.5f, hotDayBar.blurDp, 0.001f)
        assertEquals(0.03f, hotDayBar.brightness, 0.001f)
        assertEquals(0.92f, hotDayBar.contrast, 0.001f)
        assertEquals(1.20f, hotDayBar.saturation, 0.001f)
        assertEquals(0.09f, hotDayBar.dayCoreAlpha, 0.001f)
        assertEquals(22f, hotDayBar.lensAmountDp, 0.001f)
        assertEquals(15f, hotDayBar.lensHeightDp, 0.001f)
        assertTrue(hotDayBar.chromaticAberration)
        assertTrue(hotDayBar.depthEffect)
        assertEquals(0.78f, hotDayBar.rimPeakAlpha, 0.001f)
        assertEquals(0.32f, hotDayBar.sheenAlpha, 0.001f)

        assertEquals(16.5f, hotDayOverlay.blurDp, 0.001f)
        assertEquals(0.08f, hotDayOverlay.brightness, 0.001f)
        assertEquals(0.72f, hotDayOverlay.contrast, 0.001f)
        assertEquals(0.16f, hotDayOverlay.dayCoreAlpha, 0.001f)
        assertEquals(11f, hotDayOverlay.lensHeightDp, 0.001f)
        assertEquals(0.78f, hotDayOverlay.rimPeakAlpha, 0.001f)
        assertEquals(0.32f, hotDayOverlay.sheenAlpha, 0.001f)

        assertEquals(11f, hotNightBar.blurDp, 0.001f)
        assertEquals(0.94f, hotNightBar.contrast, 0.001f)
        assertEquals(0.18f, hotNightBar.nightMidAlpha, 0.001f)
        assertTrue(hotNightBar.chromaticAberration)
        assertTrue(hotNightBar.depthEffect)

        // Explicit chromaticAberration=false overrides overlay default true; extreme values clamp safely.
        val clampedConfig = UiRemoteConfig(
            dayBlurDp = 99f,
            dayLensHeightDp = 99f,
            overlayLensHeightDp = -4f,
            dayContrast = 0.05f,
            nightContrast = 0.10f,
            nightCoreAlpha = 0.99f,
            chromaticAberration = false,
            depthEffect = false,
            rimPeakAlpha = 2.5f,
            sheenAlpha = -0.3f,
        )
        val clampedDayBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = false, uiConfig = clampedConfig)
        val clampedDayOverlay = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = true, uiConfig = clampedConfig)
        val clampedNightBar = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = true, overTextOverlay = false, uiConfig = clampedConfig)

        assertEquals(24f, clampedDayBar.blurDp, 0.001f)
        assertEquals(28f, clampedDayBar.lensHeightDp, 0.001f)
        assertEquals(0.40f, clampedDayBar.contrast, 0.001f)
        assertEquals(1.0f, clampedDayBar.rimPeakAlpha, 0.001f)
        assertEquals(0.0f, clampedDayBar.sheenAlpha, 0.001f)
        assertEquals(2f, clampedDayOverlay.lensHeightDp, 0.001f)
        assertFalse(clampedDayOverlay.chromaticAberration)
        assertEquals(0.50f, clampedNightBar.contrast, 0.001f)
        assertEquals(0.65f, clampedNightBar.nightMidAlpha, 0.001f)
    }

    @Test
    fun uiConfigStoreParsesAndClampsNewGlassOpticalHotReloadFieldsFromSignedJson() {
        fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        fun genKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        fun signObj(pair: KeyPair, obj: JSONObject): JSONObject {
            val payloadBytes = obj.toString().toByteArray(Charsets.UTF_8)
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(pair.private)
                update(payloadBytes)
            }.sign()
            return JSONObject().put("payload", b64(payloadBytes)).put("signature", b64(sig))
        }

        val root = genKeyPair()
        val leaf = genKeyPair()
        val grant = signObj(
            root,
            JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", "dev")
                .put("publicKey", b64(leaf.public.encoded))
                .put("firstVersion", 1)
                .put("lastVersion", 999999)
                .put("expiresAt", "2099-01-01T00:00:00Z"),
        )
        val glass = JSONObject()
            .put("dayLensHeightDp", 14.5)
            .put("overlayLensHeightDp", 1.0)
            .put("chromaticAberration", true)
            .put("depthEffect", false)
            .put("rimPeakAlpha", 1.8)
            .put("sheenAlpha", -0.2)
        val descriptor = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "dev")
            .put("revision", 7L)
            .put("publishedAt", "2026-12-07T12:00:00Z")
            .put("strings", JSONObject())
            .put("glass", glass)
            .put("flags", JSONObject())
        val envelope = JSONObject()
            .put("schema", 1)
            .put("revision", 7L)
            .put("publishedAt", "2026-12-07T12:00:00Z")
            .put("grant", grant)
            .put("config", signObj(leaf, descriptor))

        val verified = UiConfigStore.verifyEnvelope(
            rootPublicKey = b64(root.public.encoded),
            envelope = envelope,
            expectedChannel = "dev",
        ) as UiConfigVerificationResult.Verified

        assertEquals(14.5f, verified.config.dayLensHeightDp!!, 0.001f)
        assertEquals(2f, verified.config.overlayLensHeightDp!!, 0.001f)
        assertEquals(true, verified.config.chromaticAberration)
        assertEquals(false, verified.config.depthEffect)
        assertEquals(1.0f, verified.config.rimPeakAlpha!!, 0.001f)
        assertEquals(0.0f, verified.config.sheenAlpha!!, 0.001f)
    }
}
