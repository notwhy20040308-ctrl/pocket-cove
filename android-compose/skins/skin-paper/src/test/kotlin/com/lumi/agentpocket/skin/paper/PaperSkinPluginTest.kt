package com.lumi.agentpocket.skin.paper

import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperSkinPluginTest {
    @Test
    fun enforcesZeroLiveBackdropAndEditorialLedgerCapabilities() {
        for (night in listOf(false, true)) {
            val tokens = resolvePaperUiSkinTokens(night = night, palette = "mint")
            assertEquals("paper_journal", tokens.skinId)
            assertFalse(tokens.capabilities.floatingChrome)
            assertFalse(tokens.capabilities.supportsLiveBackdrop)
            assertTrue(tokens.capabilities.alignTucksByRole)
            assertTrue(tokens.capabilities.unboxedAssistantMessages)
            assertTrue(tokens.capabilities.userMetadataInsideCard)
            assertTrue(tokens.capabilities.showEditorialDateDividers)
            assertTrue(tokens.capabilities.showEditorialDoubleRules)
            assertEquals(QuotaLayoutMode.EDITORIAL_LEDGER, tokens.capabilities.quotaLayout)
        }
    }

    @Test
    fun registersIntoUiSkinRegistryAndResolvesPaperJournalPlugin() {
        PaperSkinManifest.register()
        assertTrue(UiSkinRegistry.isRegistered(PaperSkinManifest.SKIN_ID))
        assertSame(PaperSkinPlugin, UiSkinRegistry.resolve("paper_journal"))
        assertSame(PaperUiSurfaceProvider, UiSkinRegistry.resolveProvider("paper_journal"))
        assertFalse(PaperUiSurfaceProvider.supportsLiveBackdrop)
        assertEquals("paper_journal", PaperUiSurfaceProvider.resolveTokens(night = true, palette = "sky").skinId)
    }

    @Test
    fun paperSkinManifestDeclaresIndependentDayAndNightPalettes() {
        val meta = PaperSkinManifest.meta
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
