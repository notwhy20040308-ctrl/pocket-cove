package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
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

    @Test
    fun paperModuleOwnsRealStationeryModifiersLockedSheetChromeAndZeroDiagnosticHits() {
        assertTrue(PAPER_FIBER_SHADER.contains("half4 main("))
        val edge = journalEdgeLevels(
            ready = true,
            forward = true,
            backward = true,
            historyDistancePx = 24,
            latestDistancePx = 0,
            rampPx = 48f,
        )
        assertTrue(edge.top > 0)
        assertEquals(0, edge.bottom)

        val hits = mutableListOf<String>()
        val prevHook = UiSkinDiagnostics.hook
        try {
            UiSkinDiagnostics.hook = UiSkinDiagnosticHook { hits.add(it) }
            val dayTokens = PaperUiSurfaceProvider.resolveTokens(night = false, palette = "mint")
            val chrome = PaperUiSurfaceProvider.resolveSheetChromeSpec(dayTokens, UiBottomSheetSpec())
            assertEquals(Color(0xFF14110E), chrome.scrimColor)
            assertEquals(14.dp, chrome.defaultTopCorner)
            assertFalse(chrome.supportsPadFloatingCard)
            assertFalse(chrome.preferOverlayPortal)
            assertEquals(
                RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                PaperUiSurfaceProvider.resolveSheetShape(dayTokens, UiBottomSheetSpec(cornerRadius = 28.dp), 28.dp, true),
            )

            Modifier.journalEntry(night = false, user = true, highlighted = true)
            Modifier.journalCard(night = false, note = true, accentEdge = Color.Red)
            Modifier.journalStickyNote(night = true, accent = Color.Red, highlighted = true)
            Modifier.journalFolio(night = false, topBar = true, level = { 8 })
            Modifier.journalStamp(night = false, tint = Color.Blue, selected = true)
            Modifier.journalIconButton(night = true)
            Modifier.journalPaperGrain(night = false)
            assertTrue("Paper stationery rendering must record 0 diagnostic hits: $hits", hits.isEmpty())
        } finally {
            UiSkinDiagnostics.hook = prevHook
        }
    }
}
