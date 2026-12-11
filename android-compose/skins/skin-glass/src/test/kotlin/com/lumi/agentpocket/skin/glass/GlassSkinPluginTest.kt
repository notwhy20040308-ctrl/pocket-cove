package com.lumi.agentpocket.skin.glass

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeSnowProfile
import com.lumi.agentpocket.skin.glass.surface.GlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.UnifiedGlassLevel
import com.lumi.agentpocket.skin.glass.surface.chatBubbleGlass
import com.lumi.agentpocket.skin.glass.surface.resolveBlurredDialogVeilStops
import com.lumi.agentpocket.skin.glass.surface.resolveGlassChromeOpticalPreset
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.resolveUnblurredDialogVeilStops
import com.lumi.agentpocket.skin.glass.surface.unblurredModalVeilAlpha
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSkinPluginTest {
    @Test
    fun api31UsesAnalyticRoundedAndCircleShapesWhileApi33UsesContinuousSquircle() {
        val api31 = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 31)
        assertTrue(api31.shapes.island is RoundedCornerShape)
        assertTrue(api31.shapes.card is RoundedCornerShape)
        assertTrue(api31.shapes.dialog is RoundedCornerShape)
        assertTrue(api31.shapes.input is RoundedCornerShape)
        assertEquals(CircleShape, api31.shapes.control)
        assertEquals(CircleShape, api31.shapes.chip)
        assertEquals(CircleShape, api31.shapes.badge)

        val api33 = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 33)
        assertTrue(api33.shapes.island is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.card is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.dialog is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.input is ContinuousRoundedRectangle)
        assertEquals(CircleShape, api33.shapes.control)
        assertEquals(ContinuousCapsule, api33.shapes.chip)
        assertEquals(ContinuousCapsule, api33.shapes.badge)
    }

    @Test
    fun registersIntoUiSkinRegistryAndResolvesLiquidGlassPlugin() {
        GlassSkinManifest.register()
        assertTrue(UiSkinRegistry.isRegistered(GlassSkinManifest.SKIN_ID))
        assertSame(GlassSkinPlugin, UiSkinRegistry.resolve("liquid_glass"))
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertTrue(GlassUiSurfaceProvider.supportsLiveBackdrop)
        val tokens = GlassUiSurfaceProvider.resolveTokens(night = false, palette = "mint")
        assertEquals("liquid_glass", tokens.skinId)
        assertTrue(tokens.capabilities.floatingChrome)
        assertTrue(tokens.capabilities.supportsLiveBackdrop)
        assertFalse(tokens.capabilities.showEditorialDateDividers)
        assertEquals(QuotaLayoutMode.BENTO_RINGS, tokens.capabilities.quotaLayout)
    }

    @Test
    fun glassSkinManifestDeclaresIndependentDayAndNightPalettes() {
        val meta = GlassSkinManifest.meta
        assertTrue(meta.supportsDayMode)
        assertTrue(meta.supportsNightMode)
        assertTrue(meta.supportsMode(night = false))
        assertTrue(meta.supportsMode(night = true))
        assertTrue(meta.supportsPaletteSwitching(night = false))
        assertTrue(meta.supportsPaletteSwitching(night = true))
        assertEquals(meta.dayPalettes, meta.palettesFor(night = false))
        assertEquals(meta.nightPalettes, meta.palettesFor(night = true))
        assertTrue(meta.dayPalettes.size >= 3)
        assertTrue(meta.nightPalettes.size >= 3)
    }

    @Test
    fun glassModuleOwnsRealSheetOpticsChromePresetsSnowglobeAndDiagnosticsHook() {
        val dayTokens = GlassUiSurfaceProvider.resolveTokens(night = false, palette = "mint")
        val nightTokens = GlassUiSurfaceProvider.resolveTokens(night = true, palette = "mint")

        val lightAction = GlassUiSurfaceProvider.resolveSheetChromeSpec(
            dayTokens,
            UiBottomSheetSpec(preset = UiSheetPreset.LIGHT_ACTION),
        )
        assertEquals(0.18f, lightAction.maxScrimAlpha, 0.001f)
        assertTrue(lightAction.preferOverlayPortal)
        assertTrue(lightAction.supportsPadFloatingCard)
        assertEquals(28.dp, lightAction.defaultTopCorner)

        val denseNight = GlassUiSurfaceProvider.resolveSheetChromeSpec(
            nightTokens,
            UiBottomSheetSpec(preset = UiSheetPreset.DENSE_READER),
        )
        assertEquals(
            resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = true, palette = "mint").scrimMaxAlpha,
            denseNight.maxScrimAlpha,
            0.001f,
        )

        val chromePreset = resolveGlassChromeOpticalPreset(
            level = UnifiedGlassLevel.CHROME,
            night = false,
            overTextOverlay = true,
        )
        assertTrue(chromePreset.chromaticAberration)
        assertTrue(chromePreset.blurDp >= 14f)

        val snowNight = resolveSnowglobeSnowProfile(nightMode = true)
        assertTrue(snowNight.flakeCount > 0)
        assertTrue(snowNight.fairyLightCount > 0)

        val hits = mutableListOf<String>()
        val prevHook = UiSkinDiagnostics.hook
        try {
            UiSkinDiagnostics.hook = UiSkinDiagnosticHook { hits.add(it) }
            Modifier.chatBubbleGlass(CircleShape, night = false, isUser = false, accent = Color.Blue)
            assertEquals(listOf("chatBubbleGlass"), hits)
        } finally {
            UiSkinDiagnostics.hook = prevHook
        }
    }

    @Test
    fun dialogGlassSheetVeilStopsPreserveActivePaletteTintAndUnblurredDensityGuard() {
        val mintSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "mint")
        val skySpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "sky")
        val creamSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "cream")

        val mintBlurred = resolveBlurredDialogVeilStops(spec = mintSpec)
        val skyBlurred = resolveBlurredDialogVeilStops(spec = skySpec)
        val creamBlurred = resolveBlurredDialogVeilStops(spec = creamSpec)

        // Must carry active palette tint (never hardcoded pure Color.White).
        assertFalse(mintBlurred.first.copy(alpha = 1f) == Color.White)
        assertFalse(mintBlurred.first.copy(alpha = 1f) == skyBlurred.first.copy(alpha = 1f))
        assertFalse(skyBlurred.first.copy(alpha = 1f) == creamBlurred.first.copy(alpha = 1f))
        assertEquals(mintSpec.veilTopAlpha, mintBlurred.first.alpha, 0.005f)
        assertEquals(mintSpec.veilMidAlpha, mintBlurred.second.alpha, 0.005f)
        assertEquals(mintSpec.veilBottomAlpha, mintBlurred.third.alpha, 0.005f)

        // Unblurred fallback keeps active palette tint while strictly preserving anti-bleed density.
        val mintUnblurred = resolveUnblurredDialogVeilStops(night = false, spec = mintSpec)
        val expectedDayUnblurred = unblurredModalVeilAlpha(night = false)
        assertEquals(mintSpec.veilTop.copy(alpha = 1f), mintUnblurred.first.copy(alpha = 1f))
        assertEquals(expectedDayUnblurred.first, mintUnblurred.first.alpha, 0.005f)
        assertEquals(expectedDayUnblurred.second, mintUnblurred.second.alpha, 0.005f)
        assertEquals(expectedDayUnblurred.third, mintUnblurred.third.alpha, 0.005f)

        val nightSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = true, palette = "snowglobe")
        val nightUnblurred = resolveUnblurredDialogVeilStops(night = true, spec = nightSpec)
        val expectedNightUnblurred = unblurredModalVeilAlpha(night = true)
        assertEquals(nightSpec.veilTop.copy(alpha = 1f), nightUnblurred.first.copy(alpha = 1f))
        assertEquals(expectedNightUnblurred.first, nightUnblurred.first.alpha, 0.005f)
    }

    @Test
    fun modalLiveThemeOverridesUpdateSheetOpticsWhileKeepingUnblurredDensityGuard() {
        try {
            val customTop = Color(0xFF1A2B3C)
            val customMid = Color(0xFF223344)
            val customBot = Color(0xFF102030)
            GlassLiveOverrides.update(
                GlassLiveThemeBundle(
                    revision = "test-modal-live",
                    palettes = mapOf(
                        "mint" to GlassLivePaletteOverride(
                            id = "mint",
                            day = GlassLiveModeOverride(
                                sheetTop = customTop,
                                sheetMid = customMid,
                                sheetBottom = customBot,
                                modalAlphaTop = 0.61f,
                                modalAlphaMid = 0.53f,
                                modalAlphaBot = 0.59f,
                                modalBlurDp = 19f,
                                sheetTopSheenAlpha = 0.34f,
                                sheetRimHighlightAlpha = 0.82f,
                            ),
                        ),
                    ),
                ),
            )
            val spec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "mint")
            assertEquals(19f, spec.blurRadiusDp, 0.01f)
            assertEquals(19f, spec.dialogBlurBehindDp, 0.01f)
            assertEquals(0.61f, spec.veilTopAlpha, 0.005f)
            assertEquals(0.53f, spec.veilMidAlpha, 0.005f)
            assertEquals(0.59f, spec.veilBottomAlpha, 0.005f)
            assertEquals(customTop.copy(alpha = 1f), spec.veilTop.copy(alpha = 1f))
            assertEquals(customMid.copy(alpha = 1f), spec.veilMid.copy(alpha = 1f))
            assertEquals(customBot.copy(alpha = 1f), spec.veilBottom.copy(alpha = 1f))
            assertEquals(0.34f, spec.topSheenAlpha, 0.005f)
            assertEquals(0.82f, spec.rimHighlightAlpha, 0.005f)

            // Unblurred fallback MUST still honor the ISS-390 opaque-legibility floor.
            val unblurred = resolveUnblurredDialogVeilStops(night = false, spec = spec)
            val floor = unblurredModalVeilAlpha(night = false)
            assertEquals(floor.first, unblurred.first.alpha, 0.005f)
            assertEquals(floor.second, unblurred.second.alpha, 0.005f)
            assertEquals(floor.third, unblurred.third.alpha, 0.005f)
        } finally {
            GlassLiveOverrides.reset()
        }
    }
}
