package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.surface.FallbackUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketSkinAndShellRegistryTest {

    @Test
    fun uiSkinRegistrySupportsCustomSkinRegistrationAndCleanUnregister() {
        BuiltInSkinsBootstrap.ensureRegistered()
        val defaultGlass = UiSkinRegistry.resolveProvider("liquid_glass")
        val defaultPaper = UiSkinRegistry.resolveProvider("paper_journal")
        assertSame(GlassUiSurfaceProvider, defaultGlass)
        assertSame(PaperUiSurfaceProvider, defaultPaper)
        assertSame(defaultGlass, UiSkinRegistry.resolveProvider("unknown_skin"))
        assertTrue("liquid_glass" in UiSkinRegistry.registeredIds())
        assertTrue("paper_journal" in UiSkinRegistry.registeredIds())

        val fakeEInkProvider = object : UiSurfaceProvider by FallbackUiSurfaceProvider {
            override val skinId: String = "e_ink"
            override val supportsLiveBackdrop: Boolean = false
            override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
                resolvePaperUiSkinTokens(night = night, palette = palette).copy(skinId = "e_ink")
        }
        val fakeEInkPlugin = object : UiSkinPlugin {
            override val meta: UiSkinMeta = UiSkinMeta(
                id = "e_ink",
                title = "E-Ink",
                subtitle = "Monochrome paper",
                supportsLiveBackdrop = false,
            )
            override val surfaceProvider: UiSurfaceProvider = fakeEInkProvider
        }

        try {
            UiSkinRegistry.register(fakeEInkPlugin)
            assertSame(fakeEInkProvider, UiSkinRegistry.resolveProvider("e_ink"))
            assertTrue("e_ink" in UiSkinRegistry.registeredIds())
            assertEquals("e_ink", UiSkinRegistry.resolveProvider("e_ink").resolveTokens(false, "mint").skinId)
        } finally {
            UiSkinRegistry.unregister("e_ink")
        }

        assertFalse("e_ink" in UiSkinRegistry.registeredIds())
        assertSame(defaultGlass, UiSkinRegistry.resolveProvider("e_ink"))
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
