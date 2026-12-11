package com.lumi.agentpocket

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.core.theme.AppDisplayPrefsState
import com.lumi.agentpocket.core.theme.AppDisplayPrefsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens

/**
 * Pure JVM unit & invariant tests for M6 (3-tier [PocketGlassRenderMode] + GPU gating + Haze defaults).
 */
class PocketGlassRenderModeAndPackTaxTest {

    @Test
    fun resolvePocketGlassRenderModeClassifiesMatePadFlagshipAndPaperDeterministically() {
        // MatePad 2560x1600 API 31/32 (Android 12 / HarmonyOS) -> LIGHTWEIGHT_FROST (zero ineffective FBO tax)
        assertEquals(
            PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 31,
                screenWidthPx = 2560,
                screenHeightPx = 1600,
                smallestScreenWidthDp = 800
            )
        )
        assertEquals(
            PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 32,
                screenWidthPx = 2560,
                screenHeightPx = 1600,
                smallestScreenWidthDp = 800
            )
        )

        // Android 13+ tablets (API >= 33) AUTO -> FULL_OPTICAL so Liquid Glass stays globally consistent
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 34,
                screenWidthPx = 2560,
                screenHeightPx = 1600,
                smallestScreenWidthDp = 800
            )
        )
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 34,
                screenWidthPx = 2560,
                screenHeightPx = 1600,
                smallestScreenWidthDp = 0
            )
        )

        // Tablet sw >= 600dp on API 35 AUTO -> FULL_OPTICAL
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 35,
                screenWidthPx = 1280,
                screenHeightPx = 800,
                smallestScreenWidthDp = 600
            )
        )

        // Flagship Phone 1080x2400 API 35 AUTO -> FULL_OPTICAL
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 35,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                smallestScreenWidthDp = 392
            )
        )

        // Flagship 1.5K & 2K Phones (sw < 600dp, > 2.8M px) API 33+ AUTO -> MUST stay FULL_OPTICAL
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 35,
                screenWidthPx = 1260,
                screenHeightPx = 2800,
                smallestScreenWidthDp = 412
            )
        )
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 35,
                screenWidthPx = 1440,
                screenHeightPx = 3200,
                smallestScreenWidthDp = 412
            )
        )

        // Older Phone API 30 AUTO -> LIGHTWEIGHT_FROST
        assertEquals(
            PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.AUTO,
                sdkInt = 30,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                smallestScreenWidthDp = 392
            )
        )

        // Flagship Phone SMOOTH -> LIGHTWEIGHT_FROST
        assertEquals(
            PocketGlassRenderMode.LIGHTWEIGHT_FROST,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.SMOOTH,
                sdkInt = 35,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                smallestScreenWidthDp = 392
            )
        )

        // Tablet FULL override -> FULL_OPTICAL
        assertEquals(
            PocketGlassRenderMode.FULL_OPTICAL,
            resolvePocketGlassRenderMode(
                supportsLiveBackdrop = true,
                preference = GlassQualityPreference.FULL,
                sdkInt = 31,
                screenWidthPx = 2560,
                screenHeightPx = 1600,
                smallestScreenWidthDp = 800
            )
        )

        // Paper ALWAYS resolves to ZERO_GLASS regardless of preference, SDK, or screen dimensions
        for (pref in GlassQualityPreference.entries) {
            for (sdk in listOf(30, 31, 33, 35)) {
                assertEquals(
                    "Paper must ALWAYS resolve to ZERO_GLASS for $pref on API $sdk",
                    PocketGlassRenderMode.ZERO_GLASS,
                    resolvePocketGlassRenderMode(
                        supportsLiveBackdrop = false,
                        preference = pref,
                        sdkInt = sdk,
                        screenWidthPx = 1080,
                        screenHeightPx = 2400,
                        smallestScreenWidthDp = 392
                    )
                )
            }
        }
    }

    @Test
    fun glassQualityPreferenceWireValuesAndDisplayPrefsStoreDefaultsRoundTrip() {
        assertEquals("auto", GlassQualityPreference.AUTO.wireValue)
        assertEquals("full", GlassQualityPreference.FULL.wireValue)
        assertEquals("smooth", GlassQualityPreference.SMOOTH.wireValue)

        assertEquals(GlassQualityPreference.AUTO, GlassQualityPreference.fromWire("auto"))
        assertEquals(GlassQualityPreference.FULL, GlassQualityPreference.fromWire("full"))
        assertEquals(GlassQualityPreference.SMOOTH, GlassQualityPreference.fromWire("smooth"))
        assertEquals(GlassQualityPreference.FULL, GlassQualityPreference.fromWire(" FULL "))
        assertEquals(GlassQualityPreference.SMOOTH, GlassQualityPreference.fromWire("Smooth"))
        assertEquals(GlassQualityPreference.AUTO, GlassQualityPreference.fromWire(null))
        assertEquals(GlassQualityPreference.AUTO, GlassQualityPreference.fromWire(""))
        assertEquals(GlassQualityPreference.AUTO, GlassQualityPreference.fromWire("ultra_unknown"))

        val defaultState = AppDisplayPrefsState()
        assertEquals(GlassQualityPreference.AUTO, defaultState.glassQuality)
        assertEquals("glass_quality_pref", AppDisplayPrefsStore.KEY_GLASS_QUALITY)
    }

    @Test
    fun resolvePocketRenderPolicyCoversAllFourTiersOnApi33PlusPhone() {
        val smooth = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.SMOOTH_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
            reduceMotion = false
        )
        assertEquals(RenderPerformanceTier.SMOOTH_FIRST, smooth.tier)
        assertEquals(PocketGlassRenderMode.LIGHTWEIGHT_FROST, smooth.glassRenderMode)
        assertFalse(smooth.allowWindowBlur)
        assertFalse(smooth.allowFullScreenBackdropCapture)
        assertFalse(smooth.allowLargeShadow)
        assertEquals(30, smooth.markdownMaxUpdatesPerSec)
        assertEquals(33L, smooth.markdownMinIntervalMs)
        assertFalse(smooth.allowDecorativeAnimations)
        assertFalse(smooth.prefer60Hz)
        assertFalse(smooth.highDetailStaticTexture)

        val balanced = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
            reduceMotion = false
        )
        assertEquals(PocketGlassRenderMode.FULL_OPTICAL, balanced.glassRenderMode)
        assertTrue(balanced.allowWindowBlur)
        assertTrue(balanced.allowFullScreenBackdropCapture)
        assertFalse(balanced.allowLargeShadow)
        assertEquals(60, balanced.markdownMaxUpdatesPerSec)
        assertEquals(16L, balanced.markdownMinIntervalMs)
        assertTrue(balanced.allowDecorativeAnimations)
        assertFalse(balanced.prefer60Hz)
        assertFalse(balanced.highDetailStaticTexture)

        val quality = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
            reduceMotion = false
        )
        assertEquals(PocketGlassRenderMode.FULL_OPTICAL, quality.glassRenderMode)
        assertTrue(quality.allowWindowBlur)
        assertTrue(quality.allowFullScreenBackdropCapture)
        assertFalse(quality.allowLargeShadow)
        assertEquals(60, quality.markdownMaxUpdatesPerSec)
        assertEquals(16L, quality.markdownMinIntervalMs)
        assertTrue(quality.allowDecorativeAnimations)
        assertFalse(quality.prefer60Hz)
        assertTrue(quality.highDetailStaticTexture)

        val battery = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BATTERY_SAVER,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
            reduceMotion = false
        )
        assertEquals(PocketGlassRenderMode.LIGHTWEIGHT_FROST, battery.glassRenderMode)
        assertFalse(battery.allowWindowBlur)
        assertFalse(battery.allowFullScreenBackdropCapture)
        assertFalse(battery.allowLargeShadow)
        assertEquals(15, battery.markdownMaxUpdatesPerSec)
        assertEquals(66L, battery.markdownMinIntervalMs)
        assertFalse(battery.allowDecorativeAnimations)
        assertTrue(battery.prefer60Hz)
        assertFalse(battery.highDetailStaticTexture)

        val balancedReduceMotion = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
            reduceMotion = true
        )
        assertFalse(balancedReduceMotion.allowDecorativeAnimations)
    }

    @Test
    fun resolvePocketRenderPolicyUsesHighDetailLightweightFrostByDefaultOnApi33PlusTablets() {
        val balancedPad = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 2880,
            screenHeightPx = 1800,
            smallestScreenWidthDp = 800,
            reduceMotion = false
        )
        assertEquals(PocketGlassRenderMode.LIGHTWEIGHT_FROST, balancedPad.glassRenderMode)
        assertFalse(balancedPad.allowFullScreenBackdropCapture)
        assertFalse(balancedPad.tabletDownscaleOptical)
        assertFalse(balancedPad.allowWindowBlur)
        assertTrue(balancedPad.highDetailStaticTexture)
        assertEquals(60, balancedPad.markdownMaxUpdatesPerSec)

        // Explicit QUALITY_FIRST opt-in on API 33+ tablet preserves FULL_OPTICAL without downscale
        val qualityPad = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 2880,
            screenHeightPx = 1800,
            smallestScreenWidthDp = 800,
            reduceMotion = false
        )
        assertEquals(PocketGlassRenderMode.FULL_OPTICAL, qualityPad.glassRenderMode)
        assertTrue(qualityPad.allowFullScreenBackdropCapture)
        assertFalse(qualityPad.tabletDownscaleOptical)
        assertTrue(qualityPad.allowWindowBlur)
    }

    @Test
    fun resolvePocketRenderPolicyDisablesBackdropCaptureAndWindowBlurOnApi31And32Pads() {
        for (sdk in listOf(31, 32)) {
            for (tier in RenderPerformanceTier.entries) {
                val policy = resolvePocketRenderPolicy(
                    tier = tier,
                    supportsLiveBackdrop = true,
                    sdkInt = sdk,
                    screenWidthPx = 2560,
                    screenHeightPx = 1600,
                    smallestScreenWidthDp = 800,
                    reduceMotion = false
                )
                assertEquals("API $sdk Pad must use LIGHTWEIGHT_FROST for $tier", PocketGlassRenderMode.LIGHTWEIGHT_FROST, policy.glassRenderMode)
                assertFalse("API $sdk Pad must disable window blur for $tier", policy.allowWindowBlur)
                assertFalse("API $sdk Pad must disable backdrop capture for $tier", policy.allowFullScreenBackdropCapture)
                assertFalse("API $sdk Pad must disable large shadows for $tier", policy.allowLargeShadow)
                val expectHighDetail = tier == RenderPerformanceTier.BALANCED || tier == RenderPerformanceTier.QUALITY_FIRST
                assertEquals("API $sdk Pad highDetailStaticTexture mismatch for $tier", expectHighDetail, policy.highDetailStaticTexture)
                assertEquals("API $sdk Pad allowDownsampledOpticalBackdrop mismatch for $tier", expectHighDetail, policy.allowDownsampledOpticalBackdrop)
                assertEquals(tier == RenderPerformanceTier.BATTERY_SAVER, policy.prefer60Hz)
            }
        }
    }

    @Test
    fun downsampledOpticalBackdropPolicyAndMathBehaveDeterministically() {
        // API 33+ phones stay on FULL_OPTICAL (never downsampled)
        val phoneBalanced = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            smallestScreenWidthDp = 392,
        )
        assertFalse(phoneBalanced.allowDownsampledOpticalBackdrop)

        // API 33+ tablet in BALANCED uses downsampled optical instead of static white frost
        val padBalanced35 = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            screenWidthPx = 2880,
            screenHeightPx = 1800,
            smallestScreenWidthDp = 800,
        )
        assertTrue(padBalanced35.allowDownsampledOpticalBackdrop)

        // API 30 (pre-RenderEffect) and Paper skin NEVER enable downsampled optical
        val api30 = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 30,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 800,
        )
        assertFalse(api30.allowDownsampledOpticalBackdrop)
        val paper31 = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = false,
            sdkInt = 31,
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            smallestScreenWidthDp = 800,
        )
        assertFalse(paper31.allowDownsampledOpticalBackdrop)

        // Unified Haze style clamps blur radius safely and disables extra noise pass for 120Hz fluidity.
        val hazeStyle = PocketHazeDefaults.resolveStyle(
            night = false,
            backgroundColor = Color.White,
            tintColor = Color.White.copy(alpha = 0.22f),
            blurRadiusDp = 16.dp,
        )
        assertEquals(16.dp, hazeStyle.blurRadius)
        assertEquals(0f, hazeStyle.noiseFactor, 0.0001f)
        val clampedStyle = PocketHazeDefaults.resolveStyle(
            night = true,
            backgroundColor = Color.Black,
            tintColor = Color.Black.copy(alpha = 0.30f),
            blurRadiusDp = 99.dp,
        )
        assertEquals(32.dp, clampedStyle.blurRadius)

        // API < 33 hardware analytic shape fast-path eliminates ContinuousRoundedRectangle Path tessellation
        assertTrue(resolveFastGlassShape(ContinuousRoundedRectangle(24.dp), 24.dp, sdkInt = 31) is RoundedCornerShape)
        assertEquals(CircleShape, resolveFastGlassShape(ContinuousCapsule, 24.dp, sdkInt = 31))
        assertTrue(resolveFastGlassShape(ContinuousRoundedRectangle(24.dp), 24.dp, sdkInt = 33) is ContinuousRoundedRectangle)

        val api31Tokens = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 31)
        assertTrue(api31Tokens.shapes.island is RoundedCornerShape)
        assertEquals(CircleShape, api31Tokens.shapes.chip)
        val api34Tokens = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 34)
        assertTrue(api34Tokens.shapes.island is ContinuousRoundedRectangle)
        assertEquals(ContinuousCapsule, api34Tokens.shapes.chip)
    }

    @Test
    fun resolvePocketRenderPolicyForcesZeroGlassOnPaperSkinAcrossAllTiersAndSdks() {
        for (sdk in listOf(30, 31, 32, 33, 35)) {
            for (tier in RenderPerformanceTier.entries) {
                val policy = resolvePocketRenderPolicy(
                    tier = tier,
                    supportsLiveBackdrop = false,
                    sdkInt = sdk,
                    screenWidthPx = 1080,
                    screenHeightPx = 2400,
                    smallestScreenWidthDp = 392,
                    reduceMotion = false
                )
                assertEquals(PocketGlassRenderMode.ZERO_GLASS, policy.glassRenderMode)
                assertFalse(policy.allowWindowBlur)
                assertFalse(policy.allowFullScreenBackdropCapture)
                assertFalse(policy.allowLargeShadow)
                assertEquals(tier == RenderPerformanceTier.BATTERY_SAVER, policy.prefer60Hz)
                assertEquals(tier == RenderPerformanceTier.QUALITY_FIRST, policy.highDetailStaticTexture)
                assertEquals(tier != RenderPerformanceTier.BATTERY_SAVER, policy.allowDecorativeAnimations)
                val expectedUpdates = when (tier) {
                    RenderPerformanceTier.QUALITY_FIRST -> 60
                    RenderPerformanceTier.BATTERY_SAVER -> 15
                    RenderPerformanceTier.BALANCED -> if (sdk >= 33) 60 else 30
                    RenderPerformanceTier.SMOOTH_FIRST -> 30
                }
                assertEquals(expectedUpdates, policy.markdownMaxUpdatesPerSec)
            }
        }
    }

    @Test
    fun renderPerformanceTierWireRoundTripAndLegacyGlassQualityMigration() {
        assertEquals(RenderPerformanceTier.BALANCED, RenderPerformanceTier.DEFAULT)
        assertEquals("smooth_first", RenderPerformanceTier.SMOOTH_FIRST.wireValue)
        assertEquals("balanced", RenderPerformanceTier.BALANCED.wireValue)
        assertEquals("quality_first", RenderPerformanceTier.QUALITY_FIRST.wireValue)
        assertEquals("battery_saver", RenderPerformanceTier.BATTERY_SAVER.wireValue)

        for (tier in RenderPerformanceTier.entries) {
            assertEquals(tier, RenderPerformanceTier.fromWire(tier.wireValue))
        }
        assertEquals(RenderPerformanceTier.SMOOTH_FIRST, RenderPerformanceTier.fromWire("smooth"))
        assertEquals(RenderPerformanceTier.BALANCED, RenderPerformanceTier.fromWire("auto"))
        assertEquals(RenderPerformanceTier.QUALITY_FIRST, RenderPerformanceTier.fromWire("FULL"))
        assertEquals(RenderPerformanceTier.BATTERY_SAVER, RenderPerformanceTier.fromWire("power_save"))
        assertEquals(RenderPerformanceTier.BALANCED, RenderPerformanceTier.fromWire(null))
        assertEquals(RenderPerformanceTier.BALANCED, RenderPerformanceTier.fromWire("unknown_value"))

        assertEquals(RenderPerformanceTier.SMOOTH_FIRST, RenderPerformanceTier.fromLegacyGlassQuality(GlassQualityPreference.SMOOTH))
        assertEquals(RenderPerformanceTier.BALANCED, RenderPerformanceTier.fromLegacyGlassQuality(GlassQualityPreference.AUTO))
        assertEquals(RenderPerformanceTier.QUALITY_FIRST, RenderPerformanceTier.fromLegacyGlassQuality(GlassQualityPreference.FULL))

        assertEquals(GlassQualityPreference.SMOOTH, RenderPerformanceTier.SMOOTH_FIRST.toLegacyGlassQuality())
        assertEquals(GlassQualityPreference.AUTO, RenderPerformanceTier.BALANCED.toLegacyGlassQuality())
        assertEquals(GlassQualityPreference.FULL, RenderPerformanceTier.QUALITY_FIRST.toLegacyGlassQuality())
        assertEquals(GlassQualityPreference.SMOOTH, RenderPerformanceTier.BATTERY_SAVER.toLegacyGlassQuality())

        // Seamless migration when KEY_RENDER_TIER is absent
        assertEquals(
            RenderPerformanceTier.SMOOTH_FIRST to GlassQualityPreference.SMOOTH,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(false, null, "smooth")
        )
        assertEquals(
            RenderPerformanceTier.QUALITY_FIRST to GlassQualityPreference.FULL,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(false, null, "full")
        )
        assertEquals(
            RenderPerformanceTier.BALANCED to GlassQualityPreference.AUTO,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(false, null, "auto")
        )
        assertEquals(
            RenderPerformanceTier.BALANCED to GlassQualityPreference.AUTO,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(false, null, null)
        )

        // Explicit KEY_RENDER_TIER takes precedence and keeps legacy glassQuality synchronized
        assertEquals(
            RenderPerformanceTier.BATTERY_SAVER to GlassQualityPreference.SMOOTH,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(true, "battery_saver", "full")
        )
        assertEquals(
            RenderPerformanceTier.QUALITY_FIRST to GlassQualityPreference.FULL,
            AppDisplayPrefsStore.resolveLoadedRenderPrefs(true, "quality_first", "smooth")
        )

        val defaultState = AppDisplayPrefsState()
        assertEquals(RenderPerformanceTier.BALANCED, defaultState.renderTier)
        assertEquals(GlassQualityPreference.AUTO, defaultState.glassQuality)
        assertEquals("render_performance_tier", AppDisplayPrefsStore.KEY_RENDER_TIER)
    }
}
