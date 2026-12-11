package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.material.engine.V3MaterialTheme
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
    fun glassAndPaperUiTokensPreserveConnectedAccentScrimAndCapabilities() {
        val uiGlass = resolveGlassUiSkinTokens(night = true, palette = "mint", sdkInt = 31)
        assertEquals("liquid_glass", uiGlass.skinId)
        assertTrue(uiGlass.capabilities.floatingChrome)
        assertTrue(uiGlass.capabilities.supportsLiveBackdrop)
        assertEquals(Color.Black, uiGlass.colors.scrimColor)
        assertEquals(0.18f, uiGlass.colors.softTint(uiGlass.colors.accent).alpha, 0.001f)
        assertEquals(0.24f, uiGlass.colors.softTint(uiGlass.colors.accent, strong = true).alpha, 0.001f)

        val uiPaper = resolvePaperUiSkinTokens(night = false, palette = "mint")
        assertEquals("paper_journal", uiPaper.skinId)
        assertFalse(uiPaper.capabilities.floatingChrome)
        assertFalse(uiPaper.capabilities.supportsLiveBackdrop)
        assertEquals(Color(0xFF14110E), uiPaper.colors.scrimColor)
    }

    @Test
    fun builtInSkinsBootstrapRegistersBuiltInSkinsIntoUiSkinRegistry() {
        BuiltInSkinsBootstrap.ensureRegistered()
        val registeredIds = UiSkinRegistry.registeredIds()
        assertTrue("liquid_glass" in registeredIds)
        assertTrue("paper_journal" in registeredIds)

        assertTrue(UiSkinRegistry.isRegistered("liquid_glass"))
        assertTrue(UiSkinRegistry.isRegistered("paper_journal"))
        assertSame(GlassSkinPlugin, UiSkinRegistry.resolve("liquid_glass"))
        assertSame(PaperSkinPlugin, UiSkinRegistry.resolve("paper_journal"))
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertSame(PaperUiSurfaceProvider, UiSkinRegistry.resolveProvider("paper_journal"))
        if (UiSkinRegistry.isRegistered("brushed_metal")) {
            assertEquals("brushed_metal", UiSkinRegistry.resolve("brushed_metal")?.meta?.id)
            assertEquals("brushed_metal", UiSkinRegistry.resolveProvider("brushed_metal").skinId)
        }
    }

    @Test
    fun bootstrapTokenResolutionMatchesSkinPluginsAcrossPalettes() {
        BuiltInSkinsBootstrap.ensureRegistered()
        for (night in listOf(false, true)) {
            for (palette in listOf("mint", "sky", "cream")) {
                assertEquals(
                    resolveGlassUiSkinTokens(night = night, palette = palette),
                    BuiltInSkinsBootstrap.resolveTokens("liquid_glass", night = night, palette = palette),
                )
                assertEquals(
                    resolvePaperUiSkinTokens(night = night, palette = palette),
                    BuiltInSkinsBootstrap.resolveTokens("paper_journal", night = night, palette = palette),
                )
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
        } finally {
            UiSkinRegistry.unregister(customId)
        }
        assertFalse(UiSkinRegistry.isRegistered(customId))
    }

    @Test
    fun appRenderPolicyMatchesContractRenderPolicyOnApi31TabletAndApi35Phone() {
        val cases = listOf(
            Triple(RenderPerformanceTier.BALANCED, true, 31) to 800,
            Triple(RenderPerformanceTier.QUALITY_FIRST, true, 31) to 800,
            Triple(RenderPerformanceTier.SMOOTH_FIRST, true, 31) to 800,
            Triple(RenderPerformanceTier.BALANCED, true, 35) to 411,
            Triple(RenderPerformanceTier.QUALITY_FIRST, false, 31) to 800,
        )
        for ((triple, swDp) in cases) {
            val (tier, supportsLiveBackdrop, sdk) = triple
            val appPolicy = resolvePocketRenderPolicy(
                tier = tier,
                supportsLiveBackdrop = supportsLiveBackdrop,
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
                supportsLiveBackdrop = supportsLiveBackdrop,
                sdkInt = sdk,
                smallestScreenWidthDp = swDp,
            )
            assertEquals("Mismatch for $triple sw=$swDp", contractPolicy, appPolicy)
        }
        assertEquals(
            UiBackdropMode.LIGHTWEIGHT_FROST,
            resolvePocketRenderPolicy(RenderPerformanceTier.BALANCED, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
                .toUiRenderPolicy().backdropMode,
        )
    }

    @Test
    fun uiSkinRegistryIsSingleAuthoritativeSourceAcrossAllFourSkinFamilies() {
        BuiltInSkinsBootstrap.ensureRegistered()
        val v3SkinId = "v3:slice3-test"
        val v3Plugin = V3DynamicSkinPlugin(skinId = v3SkinId, theme = V3MaterialTheme.BUILTIN_DEFAULT)
        try {
            UiSkinRegistry.register(v3Plugin)

            assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
            assertSame(PaperUiSurfaceProvider, UiSkinRegistry.resolveProvider("paper_journal"))
            assertSame(v3Plugin.surfaceProvider, UiSkinRegistry.resolveProvider(v3SkinId))

            val families = buildList {
                add(Triple("liquid_glass", GlassUiSurfaceProvider, true))
                add(Triple("paper_journal", PaperUiSurfaceProvider, false))
                if (UiSkinRegistry.isRegistered("brushed_metal")) {
                    add(Triple("brushed_metal", UiSkinRegistry.resolveProvider("brushed_metal"), false))
                }
                add(Triple(v3SkinId, v3Plugin.surfaceProvider, false))
            }
            for ((skinId, expectedUiProvider, expectedBackdrop) in families) {
                val resolved = BuiltInSkinsBootstrap.resolveProvider(skinId)
                assertSame(expectedUiProvider, resolved)
                assertEquals(skinId, resolved.skinId)
                assertEquals(expectedBackdrop, resolved.supportsLiveBackdrop)
            }

            // Paper resolution records strictly 0 GlassProbe hits
            val hits = mutableListOf<String>()
            val prev = GlassProbe.testTrace
            try {
                GlassProbe.testTrace = GlassTrace { hits.add(it) }
                val paperProvider = UiSkinRegistry.resolveProvider("paper_journal")
                assertSame(PaperUiSurfaceProvider, paperProvider)
                paperProvider.resolveTokens(night = false, palette = "mint")
                paperProvider.resolveTokens(night = true, palette = "sky")
                assertTrue("Paper provider must emit 0 GlassProbe hits, got $hits", hits.isEmpty())
            } finally {
                GlassProbe.testTrace = prev
            }
        } finally {
            UiSkinRegistry.unregister(v3SkinId)
        }
    }

    @Test
    fun performanceProfileBridgesBackdropCaptureBudgetIntoUiRenderPolicy() {
        val enabledProfile = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
            downsampledBackdropEnabled = true,
            sdkInt = 34,
        )
        val enabledUi = enabledProfile.toUiRenderPolicy(reduceMotion = false)
        assertTrue(enabledUi.supportsLiveBackdrop)
        assertTrue(enabledUi.backdropCaptureEnabled)
        assertEquals(18f, enabledUi.backdropBlurRadiusDp, 0.001f)
        assertFalse(enabledUi.reduceMotion)

        val disabledCaptureProfile = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            downsampledBackdropEnabled = false,
            sdkInt = 34,
        )
        val disabledUi = disabledCaptureProfile.toUiRenderPolicy(reduceMotion = true)
        assertTrue(disabledUi.supportsLiveBackdrop)
        assertFalse(disabledUi.backdropCaptureEnabled)
        assertTrue(disabledUi.reduceMotion)

        val paperProfile = PocketPerformanceHost.resolveProfile(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = false,
            downsampledBackdropEnabled = true,
            sdkInt = 34,
        )
        val paperUi = paperProfile.toUiRenderPolicy()
        assertFalse(paperUi.supportsLiveBackdrop)
        assertFalse(paperUi.backdropCaptureEnabled)
        assertEquals(UiBackdropMode.NONE, paperUi.backdropMode)
    }
}
