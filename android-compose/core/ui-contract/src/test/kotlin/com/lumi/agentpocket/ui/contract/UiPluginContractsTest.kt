package com.lumi.agentpocket.ui.contract

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelMeta
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelPlugin
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelRegistry
import com.lumi.agentpocket.ui.contract.plugin.UiPanelHostContext
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement
import com.lumi.agentpocket.ui.contract.plugin.UiWidgetSlotOverrides
import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiPlatformColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPluginContractsTest {

    private fun testPanel(
        id: String,
        title: String = id,
        placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
        priority: Int = 100,
        available: (UiPanelHostContext) -> Boolean = { true },
    ): UiFeaturePanelPlugin = object : UiFeaturePanelPlugin {
        override val meta: UiFeaturePanelMeta = UiFeaturePanelMeta(
            id = id,
            title = title,
            placement = placement,
            priority = priority,
        )

        override fun isAvailable(context: UiPanelHostContext): Boolean = available(context)

        @Composable
        override fun Content(context: UiPanelHostContext) {
            check(id.isNotEmpty())
        }
    }

    private fun tokenSlot(tag: String): @Composable (UiSkinTokens) -> Unit = { _ ->
        check(tag.isNotEmpty())
    }

    private fun badgeSlot(tag: String): @Composable (String, Color, UiSkinTokens) -> Unit = { _, _, _ ->
        check(tag.isNotEmpty())
    }

    private fun codeHeaderSlot(tag: String): @Composable (String, UiSkinTokens) -> Unit = { _, _ ->
        check(tag.isNotEmpty())
    }

    @Test
    fun featurePanelRegistrySupportsRegisterReplaceUnregisterPriorityAndPlacementFiltering() {
        UiFeaturePanelRegistry.clearForTest()
        try {
            val diffV1 = testPanel(
                id = "diff_review",
                title = "Diff Review v1",
                placement = UiPluginPlacement.CHAT_TOOLBAR,
                priority = 20,
                available = { it.activeSessionKey != null },
            )
            val diffV2 = testPanel(
                id = "diff_review",
                title = "Diff Review v2",
                placement = UiPluginPlacement.CHAT_TOOLBAR,
                priority = 20,
                available = { it.activeSessionKey != null },
            )
            val repoExplorer = testPanel(
                id = "repo_explorer",
                title = "Repo Explorer",
                placement = UiPluginPlacement.CHAT_TOOLBAR,
                priority = 10,
                available = { it.activeProjectKey != null },
            )
            val diagnostics = testPanel(
                id = "diagnostics",
                title = "Diagnostics",
                placement = UiPluginPlacement.WORKBENCH_TAB,
                priority = 20,
            )
            val alphaTie = testPanel(
                id = "alpha_panel",
                title = "Alpha",
                placement = UiPluginPlacement.WORKBENCH_TAB,
                priority = 20,
            )

            UiFeaturePanelRegistry.register(diffV1)
            assertTrue(UiFeaturePanelRegistry.isRegistered("diff_review"))
            assertEquals("Diff Review v1", UiFeaturePanelRegistry.resolve("diff_review")?.meta?.title)

            // Re-registering with the same id replaces the prior plugin without duplicating it.
            UiFeaturePanelRegistry.register(diffV2)
            assertEquals(1, UiFeaturePanelRegistry.all().size)
            assertSame(diffV2, UiFeaturePanelRegistry.resolve("diff_review"))
            assertEquals("Diff Review v2", UiFeaturePanelRegistry.resolve("diff_review")?.meta?.title)

            UiFeaturePanelRegistry.register(diagnostics)
            UiFeaturePanelRegistry.register(repoExplorer)
            UiFeaturePanelRegistry.register(alphaTie)

            // Sorted ascending by priority, breaking ties lexicographically by id.
            assertEquals(
                listOf("repo_explorer", "alpha_panel", "diagnostics", "diff_review"),
                UiFeaturePanelRegistry.all().map { it.id },
            )

            // Placement filtering without context includes all matching placement entries.
            assertEquals(
                listOf("repo_explorer", "diff_review"),
                UiFeaturePanelRegistry.byPlacement(UiPluginPlacement.CHAT_TOOLBAR).map { it.id },
            )
            assertEquals(
                listOf("alpha_panel", "diagnostics"),
                UiFeaturePanelRegistry.byPlacement(UiPluginPlacement.WORKBENCH_TAB).map { it.id },
            )

            // Placement filtering with host context enforces isAvailable(context).
            val sessionOnlyContext = UiPanelHostContext(activeSessionKey = "sess-1", activeProjectKey = null)
            assertEquals(
                listOf("diff_review"),
                UiFeaturePanelRegistry.byPlacement(UiPluginPlacement.CHAT_TOOLBAR, sessionOnlyContext).map { it.id },
            )

            val projectOnlyContext = UiPanelHostContext(activeSessionKey = null, activeProjectKey = "proj-1")
            assertEquals(
                listOf("repo_explorer"),
                UiFeaturePanelRegistry.byPlacement(UiPluginPlacement.CHAT_TOOLBAR, projectOnlyContext).map { it.id },
            )

            val emptyContext = UiPanelHostContext()
            assertTrue(
                UiFeaturePanelRegistry.byPlacement(UiPluginPlacement.CHAT_TOOLBAR, emptyContext).isEmpty(),
            )

            assertTrue(UiFeaturePanelRegistry.unregister("diff_review"))
            assertFalse(UiFeaturePanelRegistry.unregister("diff_review"))
            assertFalse(UiFeaturePanelRegistry.isRegistered("diff_review"))
            assertNull(UiFeaturePanelRegistry.resolve("diff_review"))
        } finally {
            UiFeaturePanelRegistry.clearForTest()
        }
        assertTrue(UiFeaturePanelRegistry.all().isEmpty())
    }

    @Test
    fun widgetSlotOverridesMergeWithPreservesFallbackAndAppliesNonNullOverrides() {
        assertNull(UiWidgetSlotOverrides.Empty.cardHeaderAccessory)
        assertNull(UiWidgetSlotOverrides.Empty.dialogHeaderAccessory)
        assertNull(UiWidgetSlotOverrides.Empty.emptyStateIllustration)
        assertNull(UiWidgetSlotOverrides.Empty.statusBadgeDecorator)
        assertNull(UiWidgetSlotOverrides.Empty.codeBlockHeaderAccessory)

        val baseCard = tokenSlot("base-card")
        val baseDialog = tokenSlot("base-dialog")
        val baseBadge = badgeSlot("base-badge")
        val baseCode = codeHeaderSlot("base-code")

        val overrideCard = tokenSlot("override-card")
        val overrideEmpty = tokenSlot("override-empty")
        val overrideBadge = badgeSlot("override-badge")

        val base = UiWidgetSlotOverrides(
            cardHeaderAccessory = baseCard,
            dialogHeaderAccessory = baseDialog,
            emptyStateIllustration = null,
            statusBadgeDecorator = baseBadge,
            codeBlockHeaderAccessory = baseCode,
        )
        val overlay = UiWidgetSlotOverrides(
            cardHeaderAccessory = overrideCard,
            dialogHeaderAccessory = null,
            emptyStateIllustration = overrideEmpty,
            statusBadgeDecorator = overrideBadge,
            codeBlockHeaderAccessory = null,
        )

        val merged = base.mergeWith(overlay)
        assertSame(overrideCard, merged.cardHeaderAccessory)
        assertSame(baseDialog, merged.dialogHeaderAccessory)
        assertSame(overrideEmpty, merged.emptyStateIllustration)
        assertSame(overrideBadge, merged.statusBadgeDecorator)
        assertSame(baseCode, merged.codeBlockHeaderAccessory)

        val unchanged = base.mergeWith(UiWidgetSlotOverrides.Empty)
        assertSame(baseCard, unchanged.cardHeaderAccessory)
        assertSame(baseDialog, unchanged.dialogHeaderAccessory)
        assertNull(unchanged.emptyStateIllustration)
        assertSame(baseBadge, unchanged.statusBadgeDecorator)
        assertSame(baseCode, unchanged.codeBlockHeaderAccessory)
    }

    @Test
    fun platformColorTokensResolveAllKnownPlatformsCaseInsensitivelyAndFallbackToCodex() {
        val platforms = UiPlatformColorTokens(
            codex = Color(0xFF111111),
            antigravity = Color(0xFF222222),
            lumi = Color(0xFF333333),
            aistudio = Color(0xFF444444),
            apm = Color(0xFF555555),
        )

        assertEquals(platforms.antigravity, platforms.forPlatform("antigravity"))
        assertEquals(platforms.antigravity, platforms.forPlatform("ANTIGRAVITY"))

        assertEquals(platforms.lumi, platforms.forPlatform("lumi"))
        assertEquals(platforms.lumi, platforms.forPlatform("cyberlife"))
        assertEquals(platforms.lumi, platforms.forPlatform("CyberLife"))

        assertEquals(platforms.aistudio, platforms.forPlatform("aistudio"))
        assertEquals(platforms.aistudio, platforms.forPlatform("ai_studio"))
        assertEquals(platforms.aistudio, platforms.forPlatform("gemini"))
        assertEquals(platforms.aistudio, platforms.forPlatform("GEMINI"))

        assertEquals(platforms.apm, platforms.forPlatform("apm"))
        assertEquals(platforms.apm, platforms.forPlatform("APM"))

        assertEquals(platforms.codex, platforms.forPlatform("codex"))
        assertEquals(platforms.codex, platforms.forPlatform("unknown_agent"))
        assertEquals(platforms.codex, platforms.forPlatform(""))

        val colors = FallbackUiSkinTokens.colors.copy(platforms = platforms)
        assertEquals(platforms.lumi, colors.platformAccent("cyberlife"))
        assertEquals(platforms.aistudio, colors.platformAccent("gemini"))
        assertEquals(platforms.codex, colors.platformAccent("fallback"))
    }

    @Test
    fun skinMetaAppearanceModeAndPaletteCapabilitiesSupportDualAndSingleModeSkins() {
        val defaultMeta = UiSkinMeta(
            id = "default_skin",
            title = "Default",
            subtitle = "Default",
        )
        assertTrue(defaultMeta.supportsDayMode)
        assertTrue(defaultMeta.supportsNightMode)
        assertTrue(defaultMeta.supportsMode(night = false))
        assertTrue(defaultMeta.supportsMode(night = true))
        assertTrue(defaultMeta.dayPalettes.isEmpty())
        assertTrue(defaultMeta.nightPalettes.isEmpty())
        assertFalse(defaultMeta.supportsPaletteSwitching(night = false))
        assertFalse(defaultMeta.supportsPaletteSwitching(night = true))

        val dayOnlySkin = UiSkinMeta(
            id = "eink_day",
            title = "E-Ink",
            subtitle = "Daylight only",
            supportsDayMode = true,
            supportsNightMode = false,
            dayPalettes = listOf(
                UiPaletteOption("sepia", "Sepia", Color(0xFF8B6F4E)),
                UiPaletteOption("ivory", "Ivory", Color(0xFFD8C9AE)),
            ),
            nightPalettes = emptyList(),
        )
        assertTrue(dayOnlySkin.supportsMode(night = false))
        assertFalse(dayOnlySkin.supportsMode(night = true))
        assertEquals(listOf("sepia", "ivory"), dayOnlySkin.palettesFor(night = false).map { it.id })
        assertTrue(dayOnlySkin.palettesFor(night = true).isEmpty())
        assertTrue(dayOnlySkin.supportsPaletteSwitching(night = false))
        assertFalse(dayOnlySkin.supportsPaletteSwitching(night = true))

        val nightOnlySkin = UiSkinMeta(
            id = "oled_stealth",
            title = "OLED Stealth",
            subtitle = "Night only",
            supportsDayMode = false,
            supportsNightMode = true,
            dayPalettes = listOf(UiPaletteOption("single", "Single", Color(0xFF123456))),
            nightPalettes = listOf(
                UiPaletteOption("obsidian", "Obsidian", Color(0xFF1E8F6E)),
                UiPaletteOption("cobalt", "Cobalt", Color(0xFF3B82F6)),
            ),
        )
        assertFalse(nightOnlySkin.supportsMode(night = false))
        assertTrue(nightOnlySkin.supportsMode(night = true))
        assertFalse(nightOnlySkin.supportsPaletteSwitching(night = false))
        assertTrue(nightOnlySkin.supportsPaletteSwitching(night = true))
        assertEquals(Color(0xFF3B82F6), nightOnlySkin.palettesFor(night = true)[1].swatchColor)
        assertEquals("Cobalt", nightOnlySkin.palettesFor(night = true)[1].label)
    }
}
