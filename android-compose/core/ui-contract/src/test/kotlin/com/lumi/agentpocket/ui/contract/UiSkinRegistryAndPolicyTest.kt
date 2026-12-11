package com.lumi.agentpocket.ui.contract

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider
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
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSkinRegistryAndPolicyTest {
    @Test
    fun thirdPartySkinPlugsIntoRegistryWithoutContractOrFeatureChanges() {
        val nordicId = "nordic_slate_test"
        val customAccent = Color(0xFF2B4C7E)
        val provider = object : UiSurfaceProvider by FallbackUiSurfaceProvider {
            override val skinId: String = nordicId
            override val supportsLiveBackdrop: Boolean = false
            override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
                FallbackUiSkinTokens.copy(
                    skinId = nordicId,
                    night = night,
                    palette = palette,
                    colors = FallbackUiSkinTokens.colors.copy(accent = customAccent),
                )
        }
        val plugin = object : UiSkinPlugin {
            override val meta: UiSkinMeta = UiSkinMeta(
                id = nordicId,
                title = "Nordic Slate",
                subtitle = "Matte stone surface",
                supportsLiveBackdrop = false,
            )
            override val surfaceProvider: UiSurfaceProvider = provider
        }

        try {
            UiSkinRegistry.register(plugin)
            assertTrue(UiSkinRegistry.isRegistered(nordicId))
            val resolved = UiSkinRegistry.resolveProvider(nordicId)
            assertEquals(nordicId, resolved.skinId)
            assertEquals(customAccent, resolved.resolveTokens(night = false, palette = "mint").colors.accent)

            val policy = resolveUiRenderPolicy(
                tier = UiRenderTier.BALANCED,
                supportsLiveBackdrop = resolved.supportsLiveBackdrop,
                sdkInt = 35,
                smallestScreenWidthDp = 411,
            )
            assertEquals(UiBackdropMode.NONE, policy.backdropMode)
            assertFalse(policy.allowFullScreenBackdropCapture)
        } finally {
            UiSkinRegistry.unregister(nordicId)
        }
        assertFalse(UiSkinRegistry.isRegistered(nordicId))
    }

    @Test
    fun opticalCapableSkinEnablesFullOpticalOnHighApiPhoneAndLightweightFrostOnTablet() {
        val phoneBalanced = resolveUiRenderPolicy(
            tier = UiRenderTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            smallestScreenWidthDp = 411,
        )
        assertEquals(UiBackdropMode.FULL_OPTICAL, phoneBalanced.backdropMode)
        assertTrue(phoneBalanced.allowFullScreenBackdropCapture)

        val tabletBalanced = resolveUiRenderPolicy(
            tier = UiRenderTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 35,
            smallestScreenWidthDp = 800,
        )
        assertEquals(UiBackdropMode.LIGHTWEIGHT_FROST, tabletBalanced.backdropMode)
        assertFalse(tabletBalanced.allowFullScreenBackdropCapture)
        assertTrue(tabletBalanced.allowDownsampledOpticalBackdrop)
    }

    @Test
    fun api31TabletEnablesDownsampledBackdropOnlyInBalancedAndQualityForOpticalSkins() {
        val balanced = resolveUiRenderPolicy(
            tier = UiRenderTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 31,
            smallestScreenWidthDp = 800,
        )
        assertEquals(UiBackdropMode.LIGHTWEIGHT_FROST, balanced.backdropMode)
        assertFalse(balanced.allowFullScreenBackdropCapture)
        assertTrue(balanced.allowDownsampledOpticalBackdrop)

        val quality = resolveUiRenderPolicy(
            tier = UiRenderTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 31,
            smallestScreenWidthDp = 800,
        )
        assertTrue(quality.allowDownsampledOpticalBackdrop)

        val smooth = resolveUiRenderPolicy(
            tier = UiRenderTier.SMOOTH_FIRST,
            supportsLiveBackdrop = true,
            sdkInt = 31,
            smallestScreenWidthDp = 800,
        )
        assertFalse(smooth.allowDownsampledOpticalBackdrop)

        val paper = resolveUiRenderPolicy(
            tier = UiRenderTier.QUALITY_FIRST,
            supportsLiveBackdrop = false,
            sdkInt = 31,
            smallestScreenWidthDp = 800,
        )
        assertEquals(UiBackdropMode.NONE, paper.backdropMode)
        assertFalse(paper.allowDownsampledOpticalBackdrop)
    }

    @Test
    fun spiProviderDefaultsToPriority100AndEmptyClassLoaderDiscoveryIsSafe() {
        val provider = object : UiSkinPluginProvider {
            override fun createPlugin(): UiSkinPlugin = object : UiSkinPlugin {
                override val meta: UiSkinMeta = UiSkinMeta(
                    id = "spi_default_test",
                    title = "SPI Default",
                    subtitle = "Synthetic provider",
                )
                override val surfaceProvider: UiSurfaceProvider = FallbackUiSurfaceProvider
            }
        }
        assertEquals(100, provider.priority)
        assertEquals("spi_default_test", provider.createPlugin().id)

        val emptyLoader = object : ClassLoader(null) {}
        assertTrue(UiSkinRegistry.discoverProviders(emptyLoader).isEmpty())
        assertTrue(UiSkinRegistry.registerDiscovered(emptyLoader).isEmpty())
    }
}
