package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.surface.FallbackUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSkinRegistryRuntimeMountTest {

    @Test
    fun thirdPartyPluginMountsAcrossRegistrySettingsAndEngineDirectly() {
        val skinId = "test_brushed_metal"
        val dayAccent = Color(0xFF8C96A4)
        val dayCanvas = Color(0xFFE7EBEF)
        val dayCard = Color(0xFFF3F6F9)
        val nightAccent = Color(0xFFB8C4D4)
        val nightCanvas = Color(0xFF171C22)
        val nightCard = Color(0xFF222933)

        val metalProvider = object : UiSurfaceProvider {
            override val skinId: String = skinId
            override val supportsLiveBackdrop: Boolean = false

            override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
                FallbackUiSkinTokens.copy(
                    skinId = skinId,
                    night = night,
                    palette = palette,
                    colors = FallbackUiSkinTokens.colors.copy(
                        accent = if (night) nightAccent else dayAccent,
                        canvasBg = if (night) nightCanvas else dayCanvas,
                        cardBg = if (night) nightCard else dayCard,
                    ),
                )

            @Composable
            override fun Modifier.floatingBarSurface(tokens: UiSkinTokens, focused: Boolean): Modifier =
                with(FallbackUiSurfaceProvider) { floatingBarSurface(tokens = tokens, focused = focused) }

            @Composable
            override fun Modifier.floatingOverlaySurface(tokens: UiSkinTokens, tint: Color, shape: Shape): Modifier =
                with(FallbackUiSurfaceProvider) { floatingOverlaySurface(tokens = tokens, tint = tint, shape = shape) }

            @Composable
            override fun Modifier.cardSurface(
                tokens: UiSkinTokens,
                elevated: Boolean,
                accentEdge: Color?,
            ): Modifier = with(FallbackUiSurfaceProvider) {
                cardSurface(tokens = tokens, elevated = elevated, accentEdge = accentEdge)
            }

            @Composable
            override fun Modifier.chipSurface(tokens: UiSkinTokens, tint: Color, selected: Boolean): Modifier =
                with(FallbackUiSurfaceProvider) { chipSurface(tokens = tokens, tint = tint, selected = selected) }

            @Composable
            override fun Modifier.toolbarButtonSurface(tokens: UiSkinTokens, active: Boolean, danger: Boolean): Modifier =
                with(FallbackUiSurfaceProvider) { toolbarButtonSurface(tokens = tokens, active = active, danger = danger) }

            @Composable
            override fun SheetContainer(
                onDismiss: () -> Unit,
                tokens: UiSkinTokens,
                content: @Composable ColumnScope.() -> Unit,
            ) = FallbackUiSurfaceProvider.SheetContainer(onDismiss = onDismiss, tokens = tokens, content = content)
        }

        val metalPlugin = object : UiSkinPlugin {
            override val meta: UiSkinMeta = UiSkinMeta(
                id = skinId,
                title = "Brushed Metal",
                subtitle = "Machined titanium test skin",
                tagline = "3rd-party",
                badge = "金属",
                supportsLiveBackdrop = false,
            )
            override val surfaceProvider: UiSurfaceProvider = metalProvider
        }

        val engine = NativeThemeEngine()
        try {
            UiSkinRegistry.register(metalPlugin)

            // 1. Appears in UiSkinRegistry.allMetas(), SettingsProjection, and NativeThemeEngine
            assertTrue(UiSkinRegistry.allMetas().any { it.id == skinId && it.title == "Brushed Metal" })
            assertTrue(builtInSkinMetas.any { it.id == skinId })

            val defaultSettings = SettingsProjection(
                appUpdate = AppUpdater.AppUpdateUiState(),
                connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
                demoTools = false,
                developerArchitecture = false,
                fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
                nightMode = false,
                paperJournal = false,
                rttMs = 12L,
                streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                themePalette = "mint",
            )
            assertTrue(defaultSettings.availableSkins.any { it.id == skinId && it.title == "Brushed Metal" })

            val projectedSettings = AgentPocketUiState(activeSkinId = skinId).settingsProjection()
            assertTrue(projectedSettings.availableSkins.any { it.id == skinId })
            assertEquals(skinId, projectedSettings.activeSkinId)

            assertTrue(engine.availableMetas.any { it.id == skinId })
            assertTrue(engine.hasSkin(skinId))
            assertTrue(engine.select(skinId).isEmpty())
            assertEquals(skinId, engine.active.id)

            // 2. UiSkinRegistry.resolveProvider returns the exact plugin UiSurfaceProvider
            assertSame(metalProvider, UiSkinRegistry.resolveProvider(skinId))
            assertSame(metalProvider, BuiltInSkinsBootstrap.resolveProvider(skinId))
            assertNotSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider(skinId))

            val dayTokens = metalProvider.resolveTokens(night = false, palette = "mint")
            assertEquals(skinId, dayTokens.skinId)
            assertEquals(dayAccent, dayTokens.colors.accent)
            assertEquals(dayCanvas, dayTokens.colors.canvasBg)
            assertEquals(dayCard, dayTokens.colors.cardBg)

            val nightTokens = metalProvider.resolveTokens(night = true, palette = "sky")
            assertEquals(skinId, nightTokens.skinId)
            assertEquals(nightAccent, nightTokens.colors.accent)
            assertEquals(nightCanvas, nightTokens.colors.canvasBg)
            assertEquals(nightCard, nightTokens.colors.cardBg)

            // 3. Verify UiSurfaceProvider exposes 4-arg shape-aware cardSurface overload
            val uiCardShapeMethod = UiSurfaceProvider::class.java.methods.firstOrNull {
                it.name.startsWith("cardSurface") && it.parameterTypes.any { p -> p == Shape::class.java }
            }
            assertTrue("UiSurfaceProvider must expose shape-aware cardSurface overload", uiCardShapeMethod != null)
        } finally {
            UiSkinRegistry.unregister(skinId)
        }

        // Clean unregister restores registry, engine, and fallback resolution
        assertFalse(UiSkinRegistry.isRegistered(skinId))
        assertFalse(engine.hasSkin(skinId))
        assertFalse(builtInSkinMetas.any { it.id == skinId })
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider(skinId))
    }

    @Test
    fun builtInBrushedMetalSkinModuleMountsExclusivelyViaUiSkinRegistry() {
        val skinId = "brushed_metal"

        BuiltInSkinsBootstrap.ensureRegistered()
        if (!UiSkinRegistry.isRegistered(skinId)) return
        assertTrue(skinId in UiSkinRegistry.registeredIds())

        val pluginMeta = UiSkinRegistry.allMetas().firstOrNull { it.id == skinId }
        assertTrue("brushed_metal meta must be registered in UiSkinRegistry", pluginMeta != null)
        assertFalse(pluginMeta!!.supportsLiveBackdrop)
        assertTrue(builtInSkinMetas.any { it.id == skinId })

        val defaultSettings = SettingsProjection(
            appUpdate = AppUpdater.AppUpdateUiState(),
            connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
            demoTools = false,
            developerArchitecture = false,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            nightMode = false,
            paperJournal = false,
            rttMs = 12L,
            streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
            themePalette = "mint",
        )
        assertTrue(defaultSettings.availableSkins.any { it.id == skinId })

        val projectedSettings = AgentPocketUiState(activeSkinId = skinId).settingsProjection()
        assertTrue(projectedSettings.availableSkins.any { it.id == skinId })
        assertEquals(skinId, projectedSettings.activeSkinId)

        val engine = NativeThemeEngine()
        assertTrue(engine.availableMetas.any { it.id == skinId })
        assertTrue(engine.hasSkin(skinId))
        assertTrue(engine.select(skinId).isEmpty())
        assertEquals(skinId, engine.active.id)

        val uiProvider = UiSkinRegistry.resolveProvider(skinId)
        assertEquals(skinId, uiProvider.skinId)
        assertFalse(uiProvider.supportsLiveBackdrop)
        assertNotSame(GlassUiSurfaceProvider, uiProvider)
        assertNotSame(PaperUiSurfaceProvider, uiProvider)
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertSame(PaperUiSurfaceProvider, UiSkinRegistry.resolveProvider("paper_journal"))

        val palettes = listOf("mint", "sky", "cream")
        val dayTokensByPalette = palettes.associateWith { palette ->
            uiProvider.resolveTokens(night = false, palette = palette)
        }
        val nightTokensByPalette = palettes.associateWith { palette ->
            uiProvider.resolveTokens(night = true, palette = palette)
        }

        for (palette in palettes) {
            val day = dayTokensByPalette.getValue(palette)
            val night = nightTokensByPalette.getValue(palette)
            assertEquals(skinId, day.skinId)
            assertEquals(skinId, night.skinId)
            assertFalse(day.night)
            assertTrue(night.night)
            assertEquals(palette, day.palette)
            assertEquals(palette, night.palette)
            assertFalse(day.capabilities.supportsLiveBackdrop)
            assertFalse(night.capabilities.supportsLiveBackdrop)
            assertNotEquals("Day and night canvasBg must differ for $palette", day.colors.canvasBg, night.colors.canvasBg)
            assertNotEquals("Day and night inkPrimary must differ for $palette", day.colors.inkPrimary, night.colors.inkPrimary)
        }

        assertEquals(
            "Day palettes (mint/sky/cream) must resolve distinct accents",
            palettes.size,
            dayTokensByPalette.values.map { it.colors.accent }.toSet().size,
        )
        assertEquals(
            "Night palettes (mint/sky/cream) must resolve distinct accents",
            palettes.size,
            nightTokensByPalette.values.map { it.colors.accent }.toSet().size,
        )
    }

    @Test
    fun serviceLoaderDiscoversSkinProvidersInPriorityOrder() {
        val providers = UiSkinRegistry.discoverProviders(BuiltInSkinsBootstrap::class.java.classLoader)
        val discoveredIds = providers.map { it.createPlugin().id }
        val discoveredPriorities = providers.map { it.priority }

        assertEquals(
            "Discovered SPI providers must be sorted by ascending priority",
            discoveredPriorities.sorted(),
            discoveredPriorities,
        )
        val glassIdx = discoveredIds.indexOf("liquid_glass")
        val paperIdx = discoveredIds.indexOf("paper_journal")
        assertTrue("liquid_glass must be discovered via ServiceLoader SPI", glassIdx >= 0)
        assertTrue("paper_journal must be discovered via ServiceLoader SPI", paperIdx > glassIdx)

        val metalIdx = discoveredIds.indexOf("brushed_metal")
        if (metalIdx >= 0) {
            assertTrue(
                "brushed_metal must be discovered after paper_journal when present on classpath",
                metalIdx > paperIdx,
            )
        }

        // Verify idempotent re-registration preserves deterministic priority ordering
        discoveredIds.forEach { UiSkinRegistry.unregister(it) }
        BuiltInSkinsBootstrap.ensureRegistered()
        val registeredIds = UiSkinRegistry.registeredIds()
        assertTrue(registeredIds.indexOf("liquid_glass") < registeredIds.indexOf("paper_journal"))
        if (metalIdx >= 0) {
            assertTrue(registeredIds.indexOf("paper_journal") < registeredIds.indexOf("brushed_metal"))
        }
    }
}
