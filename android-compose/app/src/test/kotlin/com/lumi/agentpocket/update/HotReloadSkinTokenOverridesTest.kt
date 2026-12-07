package com.lumi.agentpocket.update

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.PocketSkinRegistry
import com.lumi.agentpocket.UiRemoteConfig
import com.lumi.agentpocket.UiSkinTokenColorOverrides
import com.lumi.agentpocket.applyHotReloadPocketSkinOverrides
import com.lumi.agentpocket.applyHotReloadUiSkinOverrides
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HotReloadSkinTokenOverridesTest {

    @Test
    fun skinTokenOverridesApplyAcrossGlassPaperAndBrushedMetalDayAndNightWithoutMutatingUnrelatedModes() {
        val cfg = UiRemoteConfig(
            revision = 42L,
            skinTokenOverrides = mapOf(
                "liquid_glass:night" to UiSkinTokenColorOverrides(accent = 0xFF336699L, inkPrimary = 0xFFEEEFF2L),
                "paper_journal:day" to UiSkinTokenColorOverrides(accent = 0xFF224466L),
                "brushed_metal:night" to UiSkinTokenColorOverrides(accent = 0xFFD4AF37L, divider = 0x33FFFFFFL),
            ),
        )

        val glassNightBase = PocketSkinRegistry.resolveTokens("liquid_glass", night = true, palette = "mint")
        val glassNightHot = applyHotReloadPocketSkinOverrides(glassNightBase, cfg)
        assertEquals(Color(0xFF336699L), glassNightHot.accent)
        assertEquals(Color(0xFFEEEFF2L), glassNightHot.inkPrimary)
        assertEquals(glassNightBase.inkSecondary, glassNightHot.inkSecondary)

        val glassDayBase = PocketSkinRegistry.resolveTokens("liquid_glass", night = false, palette = "mint")
        assertEquals(glassDayBase, applyHotReloadPocketSkinOverrides(glassDayBase, cfg))

        val paperDayBase = PocketSkinRegistry.resolveTokens("paper_journal", night = false, palette = "mint")
        val paperDayHot = applyHotReloadPocketSkinOverrides(paperDayBase, cfg)
        assertEquals(Color(0xFF224466L), paperDayHot.accent)
        assertNotEquals(paperDayBase.accent, paperDayHot.accent)

        val metalNightBase = UiSkinRegistry.resolveProvider("brushed_metal").resolveTokens(night = true, palette = "titanium")
        val metalNightHot = applyHotReloadUiSkinOverrides(metalNightBase, cfg)
        assertEquals(Color(0xFFD4AF37L), metalNightHot.colors.accent)
        assertEquals(Color(0x33FFFFFFL), metalNightHot.colors.divider)
        assertEquals(metalNightBase.colors.inkPrimary, metalNightHot.colors.inkPrimary)
    }
}
