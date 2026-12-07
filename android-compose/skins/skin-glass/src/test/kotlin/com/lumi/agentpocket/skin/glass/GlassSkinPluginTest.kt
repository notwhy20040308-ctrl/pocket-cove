package com.lumi.agentpocket.skin.glass

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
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
    fun resolvesExactDayAndNightPalettesAndConnectedAccentSemantics() {
        val dayMint = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 33)
        assertEquals("liquid_glass", dayMint.skinId)
        assertEquals(Color(0xFF0A1F1A), dayMint.colors.inkPrimary)
        assertEquals(Color(0xFF188668), dayMint.colors.accent)
        assertEquals(Color(0xFF188668), dayMint.colors.sealAccent)
        assertEquals(Color(0xFF253E78), dayMint.colors.runningAccent)
        assertEquals(Color(0xFF604077), dayMint.colors.connectedAccent)
        assertEquals(Color(0xFF1E9B72), dayMint.colors.live)
        assertEquals(Color(0xFFD9822B), dayMint.colors.warn)
        assertEquals(Color(0xFFD94A54), dayMint.colors.danger)
        assertEquals(Color.Transparent, dayMint.colors.canvasBg)
        assertEquals(Color.White, dayMint.colors.onAccent)
        assertEquals(FontFamily.Default, dayMint.typography.titleFont)
        assertEquals(13.5f, dayMint.typography.topBarTitleSp)
        assertEquals(28.dp, dayMint.shapes.sheetTopCorner)
        assertTrue(dayMint.capabilities.floatingChrome)
        assertTrue(dayMint.capabilities.supportsLiveBackdrop)
        assertFalse(dayMint.capabilities.showEditorialDateDividers)
        assertEquals(QuotaLayoutMode.BENTO_RINGS, dayMint.capabilities.quotaLayout)

        val nightMint = resolveGlassUiSkinTokens(night = true, palette = "mint", sdkInt = 31)
        assertEquals(Color(0xFFF5F8FC), nightMint.colors.inkPrimary)
        assertEquals(GlassMaterialSource.resolve(night = true, palette = "mint").accent, nightMint.colors.accent)
        assertEquals(Color(0xFFFFCF93), nightMint.colors.runningAccent)
        assertEquals(Color(0xFFD8BDF3), nightMint.colors.connectedAccent)

        val daySky = resolveGlassUiSkinTokens(night = false, palette = "sky", sdkInt = 33)
        assertEquals(Color(0xFF0B1522), daySky.colors.inkPrimary)
        assertEquals(Color(0xFF1A6CF0), daySky.colors.accent)
        assertEquals(Color(0xFF12563C), daySky.colors.runningAccent)
        assertEquals(daySky.colors.live, daySky.colors.connectedAccent)

        val dayCream = resolveGlassUiSkinTokens(night = false, palette = "cream", sdkInt = 33)
        assertEquals(Color(0xFF1E130B), dayCream.colors.inkPrimary)
        assertEquals(Color(0xFFC86442), dayCream.colors.accent)
        assertEquals(Color(0xFF12563C), dayCream.colors.runningAccent)
        assertEquals(dayCream.colors.live, dayCream.colors.connectedAccent)

        val nightSky = resolveGlassUiSkinTokens(night = true, palette = "sky", sdkInt = 33)
        assertEquals(Color(0xFF8EE6C4), nightSky.colors.runningAccent)
        assertEquals(nightSky.colors.live, nightSky.colors.connectedAccent)
    }

    @Test
    fun registersIntoUiSkinRegistryAndResolvesLiquidGlassPlugin() {
        GlassSkinManifest.register()
        assertTrue(UiSkinRegistry.isRegistered(GlassSkinManifest.SKIN_ID))
        assertSame(GlassSkinPlugin, UiSkinRegistry.resolve("liquid_glass"))
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertTrue(GlassUiSurfaceProvider.supportsLiveBackdrop)
        assertEquals("liquid_glass", GlassUiSurfaceProvider.resolveTokens(night = false, palette = "mint").skinId)
    }

    @Test
    fun glassSkinTokensReadDirectlyFromSingleGlassMaterialSource() {
        val nightRecipe = GlassMaterialSource.resolve(night = true, palette = "mint")
        val nightTokens = resolveGlassUiSkinTokens(night = true, palette = "mint", sdkInt = 31)
        assertEquals(nightRecipe.cardBg, nightTokens.colors.cardBg)
        assertEquals(nightRecipe.insetBg, nightTokens.colors.insetBg)
        assertEquals(nightRecipe.pillIdleBg, nightTokens.colors.pillIdleBg)
        assertEquals(nightRecipe.borderColor, nightTokens.colors.divider)

        val dayRecipe = GlassMaterialSource.resolve(night = false, palette = "sky")
        val dayTokens = resolveGlassUiSkinTokens(night = false, palette = "sky", sdkInt = 33)
        assertEquals(dayRecipe.cardBg, dayTokens.colors.cardBg)
        assertEquals(dayRecipe.insetBg, dayTokens.colors.insetBg)
        assertEquals(dayRecipe.pillIdleBg, dayTokens.colors.pillIdleBg)
        assertEquals(dayRecipe.borderColor, dayTokens.colors.divider)
        assertTrue(nightRecipe.accent != dayRecipe.accent)
        assertTrue(nightRecipe.userBubbleAccent != dayRecipe.userBubbleAccent)
        assertTrue(
            GlassMaterialSource.resolve(night = true, palette = "mint").accent !=
                GlassMaterialSource.resolve(night = true, palette = "cream").accent,
        )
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
        assertEquals(
            listOf("mint" to "薄荷琉璃", "sky" to "晴空琉璃", "cream" to "暖阳琥珀"),
            meta.dayPalettes.map { it.id to it.label },
        )
        assertEquals(
            listOf("mint" to "极光翡翠", "sky" to "极夜星蓝", "cream" to "暮光玫金"),
            meta.nightPalettes.map { it.id to it.label },
        )
        for (option in meta.dayPalettes) {
            assertEquals(GlassMaterialSource.resolve(night = false, palette = option.id).accent, option.swatchColor)
        }
        for (option in meta.nightPalettes) {
            assertEquals(GlassMaterialSource.resolve(night = true, palette = option.id).accent, option.swatchColor)
        }
    }
}
