package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketSkinAndShellRegistryTest {

    @Test
    fun paperSurfaceProviderAndTokensTriggerZeroGlassProbeHitsAndContainNoGlassSymbols() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            assertEquals("paper_journal", PaperSurfaceProvider.skinId)
            assertTrue(PaperSurfaceProvider.isPaper)

            for (night in listOf(false, true)) {
                val direct = resolvePaperSkinTokens(night = night)
                assertTrue(direct.isPaper)
                assertEquals("paper_journal", direct.skinId)
                assertFalse(direct.floatingChrome)
                assertTrue(direct.showEditorialDateDividers)
                assertTrue(direct.showEditorialDoubleRules)
                assertEquals(QuotaPresentation.EDITORIAL_LEDGER, direct.quotaLayout)

                for (palette in listOf("mint", "sky", "cream")) {
                    val resolved = PaperSurfaceProvider.resolveTokens(night = night, palette = palette)
                    assertTrue(resolved.isPaper)
                    assertEquals(JournalPaper.ink(night), resolved.inkPrimary)
                    assertEquals(JournalPaper.inkMuted(night), resolved.inkSecondary)
                    assertEquals(JournalPaper.stamp(palette, night), resolved.accent)
                    assertEquals(JournalPaper.vermilion(night), resolved.sealAccent)
                    assertEquals(JournalPaper.rule(night), resolved.divider)
                    assertEquals(JournalPaper.card(night), resolved.cardBg)
                    assertEquals(JournalPaper.inset(night), resolved.insetBg)
                }
            }

            with(PaperSurfaceProvider) {
                val masked = Modifier.statusFadeMask(statusTopDp = 24.dp, enabled = true)
                val unmasked = Modifier.statusFadeMask(statusTopDp = 24.dp, enabled = false)
                assertSame(Modifier, masked)
                assertSame(Modifier, unmasked)
            }

            assertTrue("PaperSurfaceProvider must trigger 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }

    }

    @Test
    fun glassSkinTokensPreserveFloatingLiquidGlassDefaults() {
        assertEquals("liquid_glass", GlassSurfaceProvider.skinId)
        assertFalse(GlassSurfaceProvider.isPaper)

        for (night in listOf(false, true)) {
            for (palette in listOf("mint", "sky", "cream")) {
                val tokens = GlassSurfaceProvider.resolveTokens(night = night, palette = palette)
                assertEquals("liquid_glass", tokens.skinId)
                assertFalse(tokens.isPaper)
                assertTrue(tokens.floatingChrome)
                assertFalse(tokens.showEditorialDateDividers)
                assertFalse(tokens.showEditorialDoubleRules)
                assertEquals(QuotaPresentation.BENTO_RINGS, tokens.quotaLayout)
                assertEquals(DreamColors.inkPrimary(night, palette), tokens.inkPrimary)
                assertEquals(DreamColors.themeAccent(palette, night), tokens.accent)
            }
        }
    }

    @Test
    fun pocketSkinRegistrySupportsCustomSkinRegistrationAndCleanUnregister() {
        assertSame(GlassSurfaceProvider, PocketSkinRegistry.resolve("liquid_glass"))
        assertSame(PaperSurfaceProvider, PocketSkinRegistry.resolve("paper_journal"))
        assertSame(GlassSurfaceProvider, PocketSkinRegistry.resolve("unknown_skin"))
        assertTrue("liquid_glass" in PocketSkinRegistry.registeredIds())
        assertTrue("paper_journal" in PocketSkinRegistry.registeredIds())

        val fakeEInkProvider = object : PocketSurfaceProvider {
            override val skinId: String = "e_ink"
            override val isPaper: Boolean = true
            override fun resolveTokens(night: Boolean, palette: String): PocketSkinTokens =
                resolvePaperSkinTokens(night = night, palette = palette).copy(skinId = "e_ink")
            @Composable
            override fun ScreenBackdrop(
                night: Boolean,
                palette: String,
                captureContent: Boolean,
                content: @Composable () -> Unit,
            ) = content()
            @Composable
            override fun TopScrollEdge(
                statusTopDp: Dp,
                compact: Boolean,
                night: Boolean,
                palette: String,
                applyStatusFadeMask: Boolean,
            ) = Unit
            @Composable
            override fun BottomScrollEdge(
                baseHeightDp: Dp,
                compact: Boolean,
                night: Boolean,
                palette: String,
            ) = Unit
            override fun Modifier.statusFadeMask(statusTopDp: Dp, enabled: Boolean): Modifier = this
            @Composable
            override fun Modifier.topChromeSurface(tokens: PocketSkinTokens, edgeLevel: () -> Int): Modifier = this
            @Composable
            override fun Modifier.composerChromeSurface(
                tokens: PocketSkinTokens,
                focused: Boolean,
                edgeLevel: () -> Int,
            ): Modifier = this
            @Composable
            override fun Modifier.composerInputSurface(tokens: PocketSkinTokens, focused: Boolean): Modifier = this
            @Composable
            override fun ChromeDivider(tokens: PocketSkinTokens) = Unit
            @Composable
            override fun Modifier.toolbarIconSurface(
                tokens: PocketSkinTokens,
                active: Boolean,
                danger: Boolean,
            ): Modifier = this
            @Composable
            override fun Modifier.cardSurface(
                tokens: PocketSkinTokens,
                note: Boolean,
                accentEdge: Color?,
                stackedShadow: Boolean,
            ): Modifier = this
            @Composable
            override fun Modifier.chipSurface(tokens: PocketSkinTokens, tint: Color, selected: Boolean): Modifier = this
            @Composable
            override fun Modifier.messageSurface(
                tokens: PocketSkinTokens,
                shape: Shape,
                isUser: Boolean,
                highlighted: Boolean,
                bubbleStyle: ChatPackBubbleStyle?,
                packInk: Color?,
            ): Modifier = this
            @Composable
            override fun Modifier.floatingOverlaySurface(tokens: PocketSkinTokens, tint: Color): Modifier = this
            @Composable
            override fun BottomSheet(
                onDismiss: () -> Unit,
                tokens: PocketSkinTokens,
                preset: GlassSheetPreset,
                fullBleedTop: Boolean,
                content: @Composable ColumnScope.() -> Unit,
            ) = Unit
        }

        try {
            PocketSkinRegistry.register(PocketSkinDescriptor(id = "e_ink", provider = fakeEInkProvider))
            assertSame(fakeEInkProvider, PocketSkinRegistry.resolve("e_ink"))
            assertTrue("e_ink" in PocketSkinRegistry.registeredIds())
            assertEquals("e_ink", PocketSkinRegistry.resolve("e_ink").resolveTokens(false, "mint").skinId)
        } finally {
            PocketSkinRegistry.unregister("e_ink")
        }

        assertFalse("e_ink" in PocketSkinRegistry.registeredIds())
        assertSame(GlassSurfaceProvider, PocketSkinRegistry.resolve("e_ink"))
    }

    @Test
    fun resolvePadPaneBudgetEnforcesStrictCenterMinimumAcrossBreakpoints() {
        val compactBudget = resolvePadPaneBudget(
            windowWidthDp = 412f,
            leftRequested = PadRailMode.EXPANDED,
            rightOpen = true,
        )
        assertEquals(0, compactBudget.leftRailWidthDp)
        assertEquals(0, compactBudget.rightDockWidthDp)
        assertEquals(412, compactBudget.centerMinWidthDp)
        assertFalse(compactBudget.leftIsOverlay)
        assertFalse(compactBudget.rightIsOverlay)
        assertFalse(compactBudget.allowSideBySideBoth)

        val tabletWidths = listOf(600f, 720f, 840f, 960f, 1080f, 1280f)
        for (width in tabletWidths) {
            for (leftMode in PadRailMode.entries) {
                for (rightOpen in listOf(false, true)) {
                    val budget = resolvePadPaneBudget(
                        windowWidthDp = width,
                        leftRequested = leftMode,
                        rightOpen = rightOpen,
                    )
                    assertTrue(
                        "Center width squeezed below 420dp at width=$width left=$leftMode right=$rightOpen -> $budget",
                        budget.centerMinWidthDp >= PAD_CENTER_MIN_WIDTH_DP,
                    )
                    val inlineLeft = if (budget.leftIsOverlay) 0 else budget.leftRailWidthDp
                    val inlineRight = if (budget.rightIsOverlay) 0 else budget.rightDockWidthDp
                    assertEquals(
                        "Inline pane widths + center must equal window width at width=$width left=$leftMode right=$rightOpen",
                        width.toInt(),
                        inlineLeft + inlineRight + budget.centerMinWidthDp,
                    )
                }
            }
        }

        // Medium (600dp): never expand both side-by-side (never 268 + 380 = 648dp inline!)
        val mediumBoth = resolvePadPaneBudget(600f, PadRailMode.EXPANDED, rightOpen = true)
        assertTrue(mediumBoth.leftIsOverlay)
        assertTrue(mediumBoth.rightIsOverlay)
        assertFalse(mediumBoth.allowSideBySideBoth)
        assertEquals(600, mediumBoth.centerMinWidthDp)

        val mediumCompactRail = resolvePadPaneBudget(600f, PadRailMode.COMPACT, rightOpen = true)
        assertEquals(64, mediumCompactRail.leftRailWidthDp)
        assertFalse(mediumCompactRail.leftIsOverlay)
        assertTrue(mediumCompactRail.rightIsOverlay)
        assertEquals(536, mediumCompactRail.centerMinWidthDp)

        // Expanded (840dp): mutually exclusive left/right; rightOpen collapses left to 64dp and clamps right so center >= 420dp
        val expanded840Both = resolvePadPaneBudget(840f, PadRailMode.EXPANDED, rightOpen = true)
        assertEquals(64, expanded840Both.leftRailWidthDp)
        assertEquals(356, expanded840Both.rightDockWidthDp)
        assertEquals(420, expanded840Both.centerMinWidthDp)
        assertFalse(expanded840Both.allowSideBySideBoth)

        val expanded960Both = resolvePadPaneBudget(960f, PadRailMode.EXPANDED, rightOpen = true)
        assertEquals(64, expanded960Both.leftRailWidthDp)
        assertEquals(360, expanded960Both.rightDockWidthDp)
        assertEquals(536, expanded960Both.centerMinWidthDp)
        assertFalse(expanded960Both.allowSideBySideBoth)

        // Wide Expanded (1080dp / 1280dp): left 268dp + right 380dp side-by-side comfortably
        val wide1080 = resolvePadPaneBudget(1080f, PadRailMode.EXPANDED, rightOpen = true)
        assertTrue(wide1080.allowSideBySideBoth)
        assertEquals(268, wide1080.leftRailWidthDp)
        assertEquals(380, wide1080.rightDockWidthDp)
        assertEquals(432, wide1080.centerMinWidthDp)

        val wide1280 = resolvePadPaneBudget(1280f, PadRailMode.EXPANDED, rightOpen = true)
        assertTrue(wide1280.allowSideBySideBoth)
        assertEquals(268, wide1280.leftRailWidthDp)
        assertEquals(380, wide1280.rightDockWidthDp)
        assertEquals(632, wide1280.centerMinWidthDp)
    }

    @Test
    fun workbenchShellAndExtensionRegistriesResolveByPriorityAndOrder() {
        val basePlugin = object : WorkbenchShellPlugin {
            override val id: String = "test_base_pad_shell"
            override val priority: Int = 10
            override fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean =
                layout == WindowLayoutClass.Expanded
            @Composable
            override fun Render(content: @Composable () -> Unit) = content()
        }
        val overridePlugin = object : WorkbenchShellPlugin {
            override val id: String = "test_override_wide_shell"
            override val priority: Int = 50
            override fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean =
                layout == WindowLayoutClass.Expanded && widthDp >= 1080f
            @Composable
            override fun Render(content: @Composable () -> Unit) = content()
        }

        try {
            WorkbenchShellRegistry.register(basePlugin)
            WorkbenchShellRegistry.register(overridePlugin)

            assertSame(
                overridePlugin,
                WorkbenchShellRegistry.resolve(WindowLayoutClass.Expanded, 1280f, 800f),
            )
            assertSame(
                basePlugin,
                WorkbenchShellRegistry.resolve(WindowLayoutClass.Expanded, 900f, 700f),
            )
            assertNull(
                WorkbenchShellRegistry.resolve(WindowLayoutClass.Compact, 412f, 915f),
            )

            WorkbenchShellRegistry.unregister(overridePlugin.id)
            assertSame(
                basePlugin,
                WorkbenchShellRegistry.resolve(WindowLayoutClass.Expanded, 1280f, 800f),
            )
        } finally {
            WorkbenchShellRegistry.unregister(basePlugin.id)
            WorkbenchShellRegistry.unregister(overridePlugin.id)
        }

        val tabLate = PadInspectorTabDescriptor(id = "test_outline", order = 20, content = {})
        val tabEarly = PadInspectorTabDescriptor(id = "test_goal", order = 5, content = {})
        try {
            PadInspectorRegistry.register(tabLate)
            PadInspectorRegistry.register(tabEarly)
            val orderedIds = PadInspectorRegistry.registeredTabs().map { it.id }
            assertTrue(orderedIds.indexOf("test_goal") < orderedIds.indexOf("test_outline"))
            assertSame(tabEarly, PadInspectorRegistry.resolve("test_goal"))
        } finally {
            PadInspectorRegistry.unregister(tabLate.id)
            PadInspectorRegistry.unregister(tabEarly.id)
        }

        val widgetSecond = HomeBentoWidgetDescriptor(id = "test_quota", columnSpan = 2, order = 20, content = {})
        val widgetFirst = HomeBentoWidgetDescriptor(id = "test_presence", columnSpan = 1, order = 10, content = {})
        try {
            HomeBentoRegistry.register(widgetSecond)
            HomeBentoRegistry.register(widgetFirst)
            val orderedIds = HomeBentoRegistry.registeredWidgets().map { it.id }
            assertTrue(orderedIds.indexOf("test_presence") < orderedIds.indexOf("test_quota"))
            assertEquals(2, HomeBentoRegistry.resolve("test_quota")?.columnSpan)
        } finally {
            HomeBentoRegistry.unregister(widgetSecond.id)
            HomeBentoRegistry.unregister(widgetFirst.id)
        }
    }
}
