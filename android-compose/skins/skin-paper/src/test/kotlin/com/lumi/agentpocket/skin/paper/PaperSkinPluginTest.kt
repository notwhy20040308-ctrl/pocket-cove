package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperSkinPluginTest {
    @Test
    fun enforcesZeroLiveBackdropEditorialTypographyAndLedgerCapabilities() {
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

            assertEquals(FontFamily.Serif, tokens.typography.titleFont)
            assertEquals(FontFamily.Monospace, tokens.typography.metaFont)
            assertEquals(FontFamily.Default, tokens.typography.bodyFont)
            assertEquals(17f, tokens.typography.topBarTitleSp)

            assertEquals(RoundedCornerShape(0.dp), tokens.shapes.island)
            assertEquals(RoundedCornerShape(6.dp), tokens.shapes.card)
            assertEquals(RoundedCornerShape(14.dp), tokens.shapes.dialog)
            assertEquals(14.dp, tokens.shapes.sheetTopCorner)
            assertEquals(RoundedCornerShape(6.dp), tokens.shapes.control)
            assertEquals(RoundedCornerShape(5.dp), tokens.shapes.chip)
            assertEquals(RoundedCornerShape(4.dp), tokens.shapes.badge)
            assertEquals(RoundedCornerShape(6.dp), tokens.shapes.input)
        }
    }

    @Test
    fun resolvesExactDayAndNightPaperPalettesAndConnectedAccent() {
        val dayMint = resolvePaperUiSkinTokens(night = false, palette = "mint")
        assertEquals(Color(0xFF231E19), dayMint.colors.inkPrimary)
        assertEquals(Color(0xFF62574B), dayMint.colors.inkSecondary)
        assertEquals(Color(0xFF1B5E42), dayMint.colors.accent)
        assertEquals(Color(0xFF903A2A), dayMint.colors.sealAccent)
        assertEquals(Color(0xFF77440F), dayMint.colors.warn)
        assertEquals(Color(0xFF1B5E42), dayMint.colors.live)
        assertEquals(Color(0xFF903A2A), dayMint.colors.danger)
        assertEquals(Color(0xFF253E78), dayMint.colors.runningAccent)
        assertEquals(Color(0xFF604077), dayMint.colors.connectedAccent)
        assertEquals(Color(0xFFD5C8B3), dayMint.colors.divider)
        assertEquals(Color(0xFFFBF8F1), dayMint.colors.cardBg)
        assertEquals(Color(0xFFEBE2CE), dayMint.colors.insetBg)
        assertEquals(Color(0xFFEFE9DD), dayMint.colors.badgeBacking)
        assertEquals(Color(0xFFFBF8F1), dayMint.colors.pillIdleBg)
        assertEquals(Color(0xFFF6F1E5), dayMint.colors.canvasBg)
        assertEquals(Color(0xFFFBF8F1), dayMint.colors.modalBg)
        assertEquals(Color(0xFFFFFCF3), dayMint.colors.onAccent)

        val nightMint = resolvePaperUiSkinTokens(night = true, palette = "mint")
        assertEquals(Color(0xFFEFE7DA), nightMint.colors.inkPrimary)
        assertEquals(Color(0xFFB6A998), nightMint.colors.inkSecondary)
        assertEquals(Color(0xFF7BC49F), nightMint.colors.accent)
        assertEquals(Color(0xFFEDA28B), nightMint.colors.sealAccent)
        assertEquals(Color(0xFFE5BA83), nightMint.colors.warn)
        assertEquals(Color(0xFF7BC49F), nightMint.colors.live)
        assertEquals(Color(0xFFFFCF93), nightMint.colors.runningAccent)
        assertEquals(Color(0xFFD8BDF3), nightMint.colors.connectedAccent)
        assertEquals(Color(0xFF1A1714), nightMint.colors.canvasBg)
        assertEquals(Color(0xFF231F1B), nightMint.colors.modalBg)
        assertEquals(Color(0xFF231E19), nightMint.colors.onAccent)

        val daySky = resolvePaperUiSkinTokens(night = false, palette = "sky")
        assertEquals(Color(0xFF27537A), daySky.colors.accent)
        assertEquals(Color(0xFF12563C), daySky.colors.runningAccent)
        assertEquals(daySky.colors.live, daySky.colors.connectedAccent)

        val nightCream = resolvePaperUiSkinTokens(night = true, palette = "cream")
        assertEquals(Color(0xFFEDA28B), nightCream.colors.accent)
        assertEquals(Color(0xFF8EE6C4), nightCream.colors.runningAccent)
        assertEquals(nightCream.colors.live, nightCream.colors.connectedAccent)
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
    fun resolvePaperUiSkinTokensMatchesPaperMaterialSourceDayAndNight() {
        for (night in listOf(false, true)) {
            val recipe = PaperMaterialSource.resolve(night)
            for (palette in listOf("mint", "sky", "cream")) {
                val tokens = resolvePaperUiSkinTokens(night = night, palette = palette)
                assertEquals(recipe.ink, tokens.colors.inkPrimary)
                assertEquals(recipe.inkMuted, tokens.colors.inkSecondary)
                assertEquals(recipe.stamp(palette), tokens.colors.accent)
                assertEquals(recipe.vermilion, tokens.colors.sealAccent)
                assertEquals(recipe.warn, tokens.colors.warn)
                assertEquals(recipe.pine, tokens.colors.live)
                assertEquals(recipe.vermilion, tokens.colors.danger)
                assertEquals(recipe.rule, tokens.colors.divider)
                assertEquals(recipe.card, tokens.colors.cardBg)
                assertEquals(recipe.inset, tokens.colors.insetBg)
                assertEquals(recipe.folio, tokens.colors.badgeBacking)
                assertEquals(recipe.card, tokens.colors.pillIdleBg)
                assertEquals(recipe.page, tokens.colors.canvasBg)
                assertEquals(recipe.card, tokens.colors.modalBg)
                assertEquals(recipe.onSeal, tokens.colors.onAccent)
                assertEquals(recipe.platforms, tokens.colors.platforms)
                assertEquals(recipe.platforms.codex, tokens.colors.platformAccent("codex"))
                assertEquals(recipe.platforms.antigravity, tokens.colors.platformAccent("antigravity"))
                assertEquals(recipe.platforms.lumi, tokens.colors.platformAccent("lumi"))
                assertEquals(recipe.platforms.aistudio, tokens.colors.platformAccent("aistudio"))
                assertEquals(recipe.platforms.apm, tokens.colors.platformAccent("apm"))
            }
        }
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
        assertEquals(
            listOf("mint" to "松烟青", "sky" to "靛蓝墨", "cream" to "朱砂印"),
            meta.dayPalettes.map { it.id to it.label },
        )
        assertEquals(
            listOf("mint" to "夜松烟", "sky" to "夜靛蓝", "cream" to "夜朱砂"),
            meta.nightPalettes.map { it.id to it.label },
        )
        for (option in meta.dayPalettes) {
            assertEquals(PaperMaterialSource.resolve(night = false).stamp(option.id), option.swatchColor)
        }
        for (option in meta.nightPalettes) {
            assertEquals(PaperMaterialSource.resolve(night = true).stamp(option.id), option.swatchColor)
        }
    }
}
