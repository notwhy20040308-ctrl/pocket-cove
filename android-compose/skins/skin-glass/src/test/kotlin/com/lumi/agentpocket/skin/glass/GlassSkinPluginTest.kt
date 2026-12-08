package com.lumi.agentpocket.skin.glass

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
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
}
