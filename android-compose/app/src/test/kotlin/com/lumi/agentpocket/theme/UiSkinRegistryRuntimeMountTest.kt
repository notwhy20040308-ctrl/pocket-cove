package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
    fun thirdPartyPluginMountsAcrossRegistrySettingsEngineAndAdapters() {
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
                uiConfig = UiRemoteConfig(),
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

            // 3. PocketSkinRegistry resolves a cached adapter backed by the custom plugin (NOT GlassSurfaceProvider)
            assertTrue(PocketSkinRegistry.isRegistered(skinId))
            assertTrue(skinId in PocketSkinRegistry.registeredIds())
            assertFalse(PocketSkinRegistry.hasNativeDescriptor(skinId))

            val resolvedPocketProvider = PocketSkinRegistry.resolve(skinId)
            assertNotSame(GlassSurfaceProvider, resolvedPocketProvider)
            assertTrue(resolvedPocketProvider is UiSurfaceToPocketAdapter)
            assertSame(resolvedPocketProvider, PocketSkinRegistry.resolve(skinId))
            assertEquals(skinId, resolvedPocketProvider.skinId)
            assertFalse(resolvedPocketProvider.supportsLiveBackdrop)

            val dayTokens = resolvedPocketProvider.resolveTokens(night = false, palette = "mint")
            assertEquals(skinId, dayTokens.skinId)
            assertEquals(dayAccent, dayTokens.accent)
            assertEquals(dayCanvas, dayTokens.canvasBg)
            assertEquals(dayCard, dayTokens.cardBg)

            val nightTokens = resolvedPocketProvider.resolveTokens(night = true, palette = "sky")
            assertEquals(skinId, nightTokens.skinId)
            assertEquals(nightAccent, nightTokens.accent)
            assertEquals(nightCanvas, nightTokens.canvasBg)
            assertEquals(nightCard, nightTokens.cardBg)

            // 4. Token round-trip preserves skinId, night flag, and custom palette colors
            val roundTrippedUi = dayTokens.toUiSkinTokens()
            assertEquals(skinId, roundTrippedUi.skinId)
            assertEquals(dayAccent, roundTrippedUi.colors.accent)
            assertEquals(dayCanvas, roundTrippedUi.colors.canvasBg)
            assertEquals(dayCard, roundTrippedUi.colors.cardBg)

            val roundTrippedPocket = roundTrippedUi.toPocketSkinTokens()
            assertEquals(skinId, roundTrippedPocket.skinId)
            assertEquals(dayAccent, roundTrippedPocket.accent)
            assertEquals(dayCanvas, roundTrippedPocket.canvasBg)
            assertEquals(dayCard, roundTrippedPocket.cardBg)

            // 5. Verify PocketSurfaceProvider & UiSurfaceProvider both expose 5-arg / 4-arg shape-aware cardSurface
            val uiCardShapeMethod = UiSurfaceProvider::class.java.methods.firstOrNull {
                it.name.startsWith("cardSurface") && it.parameterTypes.any { p -> p == Shape::class.java }
            }
            val pocketCardShapeMethod = PocketSurfaceProvider::class.java.methods.firstOrNull {
                it.name.startsWith("cardSurface") && it.parameterTypes.any { p -> p == Shape::class.java }
            }
            assertTrue("UiSurfaceProvider must expose shape-aware cardSurface overload", uiCardShapeMethod != null)
            assertTrue("PocketSurfaceProvider must expose shape-aware cardSurface overload", pocketCardShapeMethod != null)
        } finally {
            UiSkinRegistry.unregister(skinId)
        }

        // Clean unregister restores registry, engine, and fallback resolution
        assertFalse(UiSkinRegistry.isRegistered(skinId))
        assertFalse(PocketSkinRegistry.isRegistered(skinId))
        assertFalse(skinId in PocketSkinRegistry.registeredIds())
        assertFalse(engine.hasSkin(skinId))
        assertFalse(builtInSkinMetas.any { it.id == skinId })
        assertSame(GlassSurfaceProvider, PocketSkinRegistry.resolve(skinId))
    }

}
