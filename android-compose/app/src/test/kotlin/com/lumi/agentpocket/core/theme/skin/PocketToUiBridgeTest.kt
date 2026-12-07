package com.lumi.agentpocket

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.GlassSkinPlugin
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.PaperSkinPlugin
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import com.lumi.agentpocket.ui.contract.render.resolveUiRenderPolicy
import com.lumi.agentpocket.ui.contract.surface.FallbackUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketToUiBridgeTest {
    @Test
    fun glassAndPaperTokensPreserveConnectedAccentAndCapabilitiesAcrossBridge() {
        val glass = resolveGlassSkinTokens(night = true, palette = "mint", sdkInt = 31)
        val uiGlass = glass.toUiSkinTokens()
        assertEquals("liquid_glass", uiGlass.skinId)
        assertEquals(glass.connectedAccent, uiGlass.colors.connectedAccent)
        assertTrue(uiGlass.capabilities.supportsLiveBackdrop)
        assertEquals(glass.connectedAccent, uiGlass.toPocketSkinTokens().connectedAccent)

        val paper = resolvePaperSkinTokens(night = false, palette = "mint")
        val uiPaper = paper.toUiSkinTokens()
        assertEquals("paper_journal", uiPaper.skinId)
        assertEquals(paper.connectedAccent, uiPaper.colors.connectedAccent)
        assertFalse(uiPaper.capabilities.supportsLiveBackdrop)
        assertTrue(uiPaper.toPocketSkinTokens().isPaper)
    }

    @Test
    fun pocketSkinRegistryInitAutoRegistersBuiltInSkinsIntoUiSkinRegistry() {
        val appIds = PocketSkinRegistry.registeredIds()
        assertTrue("liquid_glass" in appIds)
        assertTrue("paper_journal" in appIds)

        assertTrue(UiSkinRegistry.isRegistered("liquid_glass"))
        assertTrue(UiSkinRegistry.isRegistered("paper_journal"))
        assertSame(GlassSkinPlugin, UiSkinRegistry.resolve("liquid_glass"))
        assertSame(PaperSkinPlugin, UiSkinRegistry.resolve("paper_journal"))
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertSame(PaperUiSurfaceProvider, UiSkinRegistry.resolveProvider("paper_journal"))
    }

    @Test
    fun appTokenResolversMatchSkinPluginsFieldByFieldAcrossPalettesAndSdkLevels() {
        val palettes = listOf("mint", "sky", "cream")
        val nights = listOf(false, true)
        val sdks = listOf(31, 33)

        for (night in nights) {
            for (palette in palettes) {
                for (sdkInt in sdks) {
                    val pluginGlass = resolveGlassUiSkinTokens(night = night, palette = palette, sdkInt = sdkInt)
                    val appGlass = resolveGlassSkinTokens(night = night, palette = palette, sdkInt = sdkInt)
                    assertEquals(pluginGlass, appGlass.toUiSkinTokens())
                    assertEquals(DreamColors.inkPrimary(night, palette), appGlass.inkPrimary)
                    assertEquals(DreamColors.inkSecondary(night, palette), appGlass.inkSecondary)
                    assertEquals(DreamColors.themeAccent(palette, night), appGlass.accent)
                    assertEquals(DreamColors.runningAccent(palette, night), appGlass.runningAccent)
                    assertEquals(pluginGlass.colors.connectedAccent, appGlass.connectedAccent)
                    if (sdkInt < 33) {
                        assertTrue(appGlass.islandShape is RoundedCornerShape)
                        assertEquals(CircleShape, appGlass.chipShape)
                    } else {
                        assertTrue(appGlass.islandShape is ContinuousRoundedRectangle)
                        assertEquals(ContinuousCapsule, appGlass.chipShape)
                    }
                }

                val pluginPaper = resolvePaperUiSkinTokens(night = night, palette = palette)
                val appPaper = resolvePaperSkinTokens(night = night, palette = palette)
                assertEquals(pluginPaper, appPaper.toUiSkinTokens())
                assertEquals(JournalPaper.ink(night), appPaper.inkPrimary)
                assertEquals(JournalPaper.inkMuted(night), appPaper.inkSecondary)
                assertEquals(JournalPaper.stamp(palette, night), appPaper.accent)
                assertEquals(JournalPaper.vermilion(night), appPaper.sealAccent)
                assertEquals(JournalPaper.warn(night), appPaper.warn)
                assertEquals(JournalPaper.pine(night), appPaper.live)
                assertEquals(JournalPaper.vermilion(night), appPaper.danger)
                assertEquals(DreamColors.runningAccent(palette, night), appPaper.runningAccent)
                assertEquals(JournalPaper.rule(night), appPaper.divider)
                assertEquals(JournalPaper.card(night), appPaper.cardBg)
                assertEquals(JournalPaper.inset(night), appPaper.insetBg)
                assertEquals(JournalPaper.folio(night), appPaper.badgeBacking)
                assertEquals(JournalPaper.card(night), appPaper.pillIdleBg)
                assertEquals(JournalPaper.page(night), appPaper.canvasBg)
                assertEquals(JournalPaper.card(night), appPaper.modalBg)
                assertEquals(JournalPaper.onSeal(night), appPaper.onAccent)
                assertEquals(pluginPaper.colors.connectedAccent, appPaper.connectedAccent)
            }
        }
    }

    @Test
    fun dynamicThirdSkinPluginResolvesThroughUiSkinRegistryAndUnregistersCleanly() {
        val customId = "obsidian_slate_custom_test"
        val customAccent = Color(0xFF4F46E5)
        val customConnected = Color(0xFF14B8A6)
        val customProvider = object : UiSurfaceProvider by FallbackUiSurfaceProvider {
            override val skinId: String = customId
            override val supportsLiveBackdrop: Boolean = false
            override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
                FallbackUiSkinTokens.copy(
                    skinId = customId,
                    night = night,
                    palette = palette,
                    colors = FallbackUiSkinTokens.colors.copy(
                        accent = customAccent,
                        connectedAccent = customConnected,
                    ),
                )
        }
        val customPlugin = object : UiSkinPlugin {
            override val meta: UiSkinMeta = UiSkinMeta(
                id = customId,
                title = "Obsidian Slate",
                subtitle = "Third-party test skin",
                supportsLiveBackdrop = false,
            )
            override val surfaceProvider: UiSurfaceProvider = customProvider
        }

        try {
            UiSkinRegistry.register(customPlugin)
            assertTrue(UiSkinRegistry.isRegistered(customId))
            assertSame(customPlugin, UiSkinRegistry.resolve(customId))
            assertSame(customProvider, UiSkinRegistry.resolveProvider(customId))
            val resolvedTokens = UiSkinRegistry.resolveProvider(customId)
                .resolveTokens(night = true, palette = "mint")
            assertEquals(customId, resolvedTokens.skinId)
            assertEquals(customAccent, resolvedTokens.colors.accent)
            assertEquals(customConnected, resolvedTokens.colors.connectedAccent)
            assertEquals(customConnected, resolvedTokens.toPocketSkinTokens().connectedAccent)
        } finally {
            UiSkinRegistry.unregister(customId)
        }
        assertFalse(UiSkinRegistry.isRegistered(customId))
    }

    @Test
    fun appRenderPolicyMatchesContractRenderPolicyOnApi31TabletAndApi35Phone() {
        val cases = listOf(
            Triple(RenderPerformanceTier.BALANCED, false, 31) to 800,
            Triple(RenderPerformanceTier.QUALITY_FIRST, false, 31) to 800,
            Triple(RenderPerformanceTier.SMOOTH_FIRST, false, 31) to 800,
            Triple(RenderPerformanceTier.BALANCED, false, 35) to 411,
            Triple(RenderPerformanceTier.QUALITY_FIRST, true, 31) to 800,
        )
        for ((triple, swDp) in cases) {
            val (tier, isPaper, sdk) = triple
            val appPolicy = resolvePocketRenderPolicy(
                tier = tier,
                isPaper = isPaper,
                sdkInt = sdk,
                smallestScreenWidthDp = swDp,
            ).toUiRenderPolicy()
            val contractTier = when (tier) {
                RenderPerformanceTier.SMOOTH_FIRST -> UiRenderTier.SMOOTH_FIRST
                RenderPerformanceTier.BALANCED -> UiRenderTier.BALANCED
                RenderPerformanceTier.QUALITY_FIRST -> UiRenderTier.QUALITY_FIRST
                RenderPerformanceTier.BATTERY_SAVER -> UiRenderTier.BATTERY_SAVER
            }
            val contractPolicy = resolveUiRenderPolicy(
                tier = contractTier,
                supportsLiveBackdrop = !isPaper,
                sdkInt = sdk,
                smallestScreenWidthDp = swDp,
            )
            assertEquals("Mismatch for $triple sw=$swDp", contractPolicy, appPolicy)
        }
        assertEquals(
            UiBackdropMode.LIGHTWEIGHT_FROST,
            resolvePocketRenderPolicy(RenderPerformanceTier.BALANCED, isPaper = false, sdkInt = 31, smallestScreenWidthDp = 800)
                .toUiRenderPolicy().backdropMode,
        )
    }

    @Test
    fun surfaceProviderAdapterPreservesActiveSkinIdentity() {
        val glassAdapter = PocketSurfaceToUiAdapter(GlassSurfaceProvider)
        val paperAdapter = PocketSurfaceToUiAdapter(PaperSurfaceProvider)
        assertEquals("liquid_glass", glassAdapter.skinId)
        assertTrue(glassAdapter.supportsLiveBackdrop)
        assertEquals("paper_journal", paperAdapter.skinId)
        assertFalse(paperAdapter.supportsLiveBackdrop)
    }
}
