package com.lumi.agentpocket

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.material.engine.V3MaterialTheme
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.glass.surface.toGlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.toUiSheetPreset
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.host.LocalUiOverlayPortal
import com.lumi.agentpocket.ui.contract.host.UiOverlayAnchorMath
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import com.lumi.agentpocket.ui.contract.render.resolveUiRenderPolicy
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetHostContractTest {
    @Test
    fun uiBottomSheetSpecPreservesAllOptionsLosslessly() {
        var backHandled = false
        val onBack = { backHandled = true }
        val customContent = Color(0xFF123456)
        val customContainer = Color(0xFF654321)

        val spec = UiBottomSheetSpec(
            cornerRadius = 30.dp,
            contentColor = customContent,
            peekFraction = 0.62f,
            fullBleedTop = true,
            interceptBackPress = true,
            onBackPress = onBack,
            animateEntrance = false,
            preset = GlassSheetPreset.LIGHT_ACTION.toUiSheetPreset(),
            containerColor = customContainer,
            entranceTravel = 84.dp,
            windowBlur = false,
            padMaxWidthDp = 940.dp,
        )

        assertEquals(30.dp, spec.cornerRadius)
        assertEquals(customContent, spec.contentColor)
        assertEquals(0.62f, spec.peekFraction)
        assertTrue(spec.fullBleedTop)
        assertTrue(spec.interceptBackPress)
        assertSame(onBack, spec.onBackPress)
        spec.onBackPress?.invoke()
        assertTrue(backHandled)
        assertFalse(spec.animateEntrance)
        assertEquals(UiSheetPreset.LIGHT_ACTION, spec.preset)
        assertEquals(customContainer, spec.containerColor)
        assertEquals(84.dp, spec.entranceTravel)
        assertFalse(spec.windowBlur)
        assertEquals(940.dp, spec.padMaxWidthDp)

        assertEquals(UiSheetPreset.DENSE_READER, GlassSheetPreset.DENSE_READER.toUiSheetPreset())
        assertEquals(GlassSheetPreset.LIGHT_ACTION, UiSheetPreset.LIGHT_ACTION.toGlassSheetPreset())
    }

    @Test
    fun glassPaperMetalAndV3ResolveAuthoritativeSheetChromeSpecs() {
        BuiltInSkinsBootstrap.ensureRegistered()
        val glassProvider = UiSkinRegistry.resolveProvider("liquid_glass")
        assertSame(GlassUiSurfaceProvider, glassProvider)
        val glassDay = glassProvider.resolveTokens(night = false, palette = "mint")
        val glassNight = glassProvider.resolveTokens(night = true, palette = "mint")

        val glassDayLight = glassProvider.resolveSheetChromeSpec(
            glassDay,
            UiBottomSheetSpec(preset = UiSheetPreset.LIGHT_ACTION),
        )
        assertEquals(Color.Black, glassDayLight.scrimColor)
        assertEquals(0.18f, glassDayLight.maxScrimAlpha, 0.001f)
        assertEquals(28.dp, glassDayLight.defaultTopCorner)
        assertTrue(glassDayLight.supportsPadFloatingCard)
        assertTrue(glassDayLight.preferOverlayPortal)

        val glassNightDense = glassProvider.resolveSheetChromeSpec(
            glassNight,
            UiBottomSheetSpec(preset = UiSheetPreset.DENSE_READER),
        )
        assertEquals(0.64f, glassNightDense.maxScrimAlpha, 0.001f)

        val hits = mutableListOf<String>()
        val previousTrace = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val paperProvider = UiSkinRegistry.resolveProvider("paper_journal")
            assertSame(PaperUiSurfaceProvider, paperProvider)
            val paperDay = paperProvider.resolveTokens(night = false, palette = "mint")
            val paperNight = paperProvider.resolveTokens(night = true, palette = "mint")
            val paperDaySpec = paperProvider.resolveSheetChromeSpec(paperDay, UiBottomSheetSpec())
            val paperNightSpec = paperProvider.resolveSheetChromeSpec(paperNight, UiBottomSheetSpec())

            assertEquals(Color(0xFF14110E), paperDaySpec.scrimColor)
            assertEquals(0.34f, paperDaySpec.maxScrimAlpha, 0.001f)
            assertEquals(0.62f, paperNightSpec.maxScrimAlpha, 0.001f)
            assertEquals(14.dp, paperDaySpec.defaultTopCorner)
            assertEquals(14.dp, paperDaySpec.topInsetPadding)
            assertFalse(paperDaySpec.supportsPadFloatingCard)
            assertFalse(paperDaySpec.preferOverlayPortal)
            assertEquals(
                RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                paperProvider.resolveSheetShape(paperDay, UiBottomSheetSpec(cornerRadius = 28.dp), 28.dp, false),
            )
            assertTrue("Paper sheet chrome resolution must record 0 GlassProbe hits: $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previousTrace
        }

        if (UiSkinRegistry.isRegistered("brushed_metal")) {
            val metalProvider = UiSkinRegistry.resolveProvider("brushed_metal")
            assertEquals("brushed_metal", metalProvider.skinId)
            val metalTokens = metalProvider.resolveTokens(night = true, palette = "mint")
            val metalChrome = metalProvider.resolveSheetChromeSpec(metalTokens, UiBottomSheetSpec())
            assertEquals(Color.Black, metalChrome.scrimColor)
            assertEquals(0.60f, metalChrome.maxScrimAlpha, 0.001f)
            assertEquals(26.dp, metalChrome.defaultTopCorner)
            assertTrue(metalChrome.supportsPadFloatingCard)
            assertFalse(metalChrome.preferOverlayPortal)
            assertEquals(
                RoundedCornerShape(24.dp),
                metalProvider.resolveSheetShape(metalTokens, UiBottomSheetSpec(), 24.dp, true),
            )
        }

        val v3Provider = V3DynamicSurfaceProvider("v3:builtin-titanium", V3MaterialTheme.BUILTIN_DEFAULT)
        val v3Tokens = v3Provider.resolveTokens(night = false, palette = "mint")
        val v3Chrome = v3Provider.resolveSheetChromeSpec(v3Tokens, UiBottomSheetSpec())
        assertEquals(0.30f, v3Chrome.maxScrimAlpha, 0.001f)
        assertEquals(v3Tokens.shapes.sheetTopCorner, v3Chrome.defaultTopCorner)
        assertTrue(v3Chrome.supportsPadFloatingCard)
        assertFalse(v3Chrome.preferOverlayPortal)
        assertEquals(
            RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            v3Provider.resolveSheetShape(v3Tokens, UiBottomSheetSpec(cornerRadius = 22.dp), 22.dp, false),
        )
    }

    @Test
    fun reduceMotionAndOverlayPortalBridgeIntoUiContract() {
        val contractPolicy = resolveUiRenderPolicy(
            tier = UiRenderTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 34,
            reduceMotion = true,
        )
        assertTrue(contractPolicy.reduceMotion)

        val bridged = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 34,
            reduceMotion = true,
        ).toUiRenderPolicy(reduceMotion = true)
        assertTrue(bridged.reduceMotion)

        assertSame(UiOverlayAnchorMath, PocketOverlayAnchorMath)
        assertSame(LocalUiOverlayPortal, LocalPocketOverlayPortal)
    }
}
