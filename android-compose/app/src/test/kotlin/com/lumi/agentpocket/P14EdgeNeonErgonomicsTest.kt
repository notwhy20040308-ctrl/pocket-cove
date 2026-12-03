package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Comprehensive verification suite for P-1JF Orthogonal 3-Action P14 Edge Handle & Dual-Skin Settings Side Switch:
 * 1. Layered hit target: tight `36 x 76.dp` quick-tap core vs generous `64 x 132.dp` outer hold/drag band.
 * 2. Strictly orthogonal 0ms drag classification:
 *    - Vertical slide (`|dy| >= 12dp` and `|dy| > inwardDx`) -> same-side vertical height adjustment ONLY.
 *    - Inward horizontal pull (`inwardDx >= 14dp` and `inwardDx >= |dy|`) -> direct Pull-to-Hub (`进中枢`).
 * 3. Stationary hold (`115ms`) vertical escape (`|dy| >= 14dp && |dy| > inwardDx` while disarmed) + never hijacks armed pull.
 * 4. Flowing Neon Iridescence (calm `6800ms` Liquid Glass aurora drift, `LocalReduceMotion` static freeze,
 *    Paper 0 neon / 0 GlassProbe, ISS-229 pending-draft bead preserved, zero `LocalPaperJournal` coupling).
 * 5. Dual-skin Settings `侧边快捷把手` (`左侧` | `右侧`) persistence preserving vertical height + Paper 0 GlassProbe.
 */
class P14EdgeNeonErgonomicsTest {
    private val density = 3f

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText(Charsets.UTF_8)

    @Test
    fun layeredTapCoreStrictlySeparatesInnerQuickTapFromOuterHoldAndDragBand() {
        val hitW = EDGE_HANDLE_HIT_WIDTH_DP * density // 64dp
        val hitH = EDGE_HANDLE_HIT_HEIGHT_DP * density // 132dp
        val midY = hitH * 0.5f

        assertEquals(64f, EDGE_HANDLE_HIT_WIDTH_DP, 0.01f)
        assertEquals(132f, EDGE_HANDLE_HIT_HEIGHT_DP, 0.01f)
        assertEquals(36f, EDGE_HANDLE_TAP_CORE_WIDTH_DP, 0.01f)
        assertEquals(76f, EDGE_HANDLE_TAP_CORE_HEIGHT_DP, 0.01f)

        // Right edge: flush edge is x = hitW (64dp); tap core spans x in [28dp, 64dp], y in [midY - 38dp, midY + 38dp]
        assertTrue(isWithinEdgeHandleTapCore(touchX = hitW - 2f * density, touchY = midY, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH))
        assertTrue(isWithinEdgeHandleTapCore(touchX = hitW - 36f * density, touchY = midY - 38f * density, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH))
        assertTrue(isWithinEdgeHandleTapCore(touchX = hitW - 36f * density, touchY = midY + 38f * density, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH))

        // Grazing taps inside outer 64x132dp band but outside 36x76dp inner core must be silently ignored
        assertFalse(
            "Inward outer fringe (42dp from right edge) must NOT trigger quick tap",
            isWithinEdgeHandleTapCore(touchX = hitW - 42f * density, touchY = midY, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH),
        )
        assertFalse(
            "Upper outer fringe (44dp above center) must NOT trigger quick tap",
            isWithinEdgeHandleTapCore(touchX = hitW - 10f * density, touchY = midY - 44f * density, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH),
        )
        assertFalse(
            "Lower outer fringe (44dp below center) must NOT trigger quick tap",
            isWithinEdgeHandleTapCore(touchX = hitW - 10f * density, touchY = midY + 44f * density, leftSide = false, hitWidthPx = hitW, hitHeightPx = hitH),
        )

        // Left edge: mirror symmetry (flush edge is x = 0; tap core spans x in [0, 36dp])
        assertTrue(isWithinEdgeHandleTapCore(touchX = 4f * density, touchY = midY, leftSide = true, hitWidthPx = hitW, hitHeightPx = hitH))
        assertTrue(isWithinEdgeHandleTapCore(touchX = 36f * density, touchY = midY + 38f * density, leftSide = true, hitWidthPx = hitW, hitHeightPx = hitH))
        assertFalse(
            "Inward outer fringe (40dp from left edge) must NOT trigger quick tap",
            isWithinEdgeHandleTapCore(touchX = 40f * density, touchY = midY, leftSide = true, hitWidthPx = hitW, hitHeightPx = hitH),
        )
        assertFalse(isWithinEdgeHandleTapCore(touchX = -1f, touchY = midY, leftSide = true, hitWidthPx = hitW, hitHeightPx = hitH))
        assertFalse(isWithinEdgeHandleTapCore(0f, 0f, leftSide = true, hitWidthPx = 0f, hitHeightPx = hitH))
    }

    @Test
    fun orthogonalVerticalSlideAndInwardPullToHubAreStrictlyMutuallyExclusive() {
        assertEquals(115L, EDGE_ARC_LONG_PRESS_MS)
        assertEquals(0L, EDGE_ARC_PRESS_VISUAL_DELAY_MS)
        assertEquals(12f, EDGE_HANDLE_VERTICAL_SLIDE_THRESHOLD_DP, 0.01f)
        assertEquals(14f, EDGE_HANDLE_INWARD_PULL_THRESHOLD_DP, 0.01f)
        assertEquals(-10f, EDGE_HOLD_OUTWARD_CANCEL_DP, 0.01f)
        assertEquals(56f, EDGE_HOLD_VERTICAL_CANCEL_DP, 0.01f)
        assertEquals(24f, EDGE_HOLD_REARM_INWARD_DP, 0.01f)

        // Sub-threshold micro-jitter stays PENDING
        assertEquals(
            EdgeHandlePreMenuGesture.PENDING,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = -10f * density, deltaY = 8f * density, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.PENDING,
            classifyEdgeHandlePreMenuDrag(leftSide = true, deltaX = 11f * density, deltaY = -11f * density, density = density),
        )

        // 0ms Inward Horizontal Pull: inwardDx >= 14dp && inwardDx >= |dy|
        assertEquals(
            EdgeHandlePreMenuGesture.INWARD_PULL_HUB,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = -14f * density, deltaY = 0f, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.INWARD_PULL_HUB,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = -14f * density, deltaY = 14f * density, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.INWARD_PULL_HUB,
            classifyEdgeHandlePreMenuDrag(leftSide = true, deltaX = 18f * density, deltaY = -12f * density, density = density),
        )
        // Outward horizontal pull never triggers Pull-to-Hub
        assertFalse(isEdgeHandleInwardHubPull(leftSide = false, deltaX = 20f * density, deltaY = 0f, density = density))
        assertFalse(isEdgeHandleInwardHubPull(leftSide = true, deltaX = -20f * density, deltaY = 0f, density = density))

        // 0ms Same-Side Vertical Slide: |dy| >= 12dp && |dy| > inwardDx
        assertEquals(
            EdgeHandlePreMenuGesture.VERTICAL_SLIDE,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = 0f, deltaY = 12f * density, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.VERTICAL_SLIDE,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = -10f * density, deltaY = -12f * density, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.VERTICAL_SLIDE,
            classifyEdgeHandlePreMenuDrag(leftSide = false, deltaX = -14f * density, deltaY = 15f * density, density = density),
        )
        assertEquals(
            EdgeHandlePreMenuGesture.VERTICAL_SLIDE,
            classifyEdgeHandlePreMenuDrag(leftSide = true, deltaX = 6f * density, deltaY = -14f * density, density = density),
        )

        // Strict mutual exclusivity across a dense 2D displacement grid
        for (leftSide in listOf(true, false)) {
            for (dxDp in -40..40 step 2) {
                for (dyDp in -40..40 step 2) {
                    val pullHub = isEdgeHandleInwardHubPull(leftSide, dxDp * density, dyDp * density, density)
                    val vertSlide = isEdgeHandleVerticalHeightSlide(leftSide, dxDp * density, dyDp * density, density)
                    assertFalse("Inward pull and vertical slide must never overlap at dx=$dxDp dy=$dyDp", pullHub && vertSlide)
                }
            }
        }

        // P-1JK Single-Axis Lock & Armed-on-Hold: stationary hold stays armed on entry, cancels cleanly on outward <= -10dp or vertical >= 56dp, re-arms at >= 24dp inward
        val holdArmed = resolveEdgeHoldPullToHubState(inwardDxDp = 0f, absDyDp = 0f, previouslyArmed = true, startedFromHold = true)
        assertTrue(holdArmed.armed)
        assertEquals(1f, holdArmed.progress, 0.001f)

        val holdOutwardDisarm = resolveEdgeHoldPullToHubState(inwardDxDp = -10f, absDyDp = 0f, previouslyArmed = true, startedFromHold = true)
        assertFalse(holdOutwardDisarm.armed)

        val holdVerticalDisarm = resolveEdgeHoldPullToHubState(inwardDxDp = 0f, absDyDp = 56f, previouslyArmed = true, startedFromHold = true)
        assertFalse(holdVerticalDisarm.armed)

        val holdRearm = resolveEdgeHoldPullToHubState(inwardDxDp = 24f, absDyDp = 10f, previouslyArmed = false, startedFromHold = true)
        assertTrue(holdRearm.armed)
        assertEquals(1f, holdRearm.progress, 0.001f)

        // Stationary finger press stays alive when consumed below touchSlop
        assertFalse(shouldCancelPreLongPressOnConsumed(distancePx = 8f, touchSlopPx = 24f, isConsumed = true))
        assertTrue(shouldCancelPreLongPressOnConsumed(distancePx = 24f, touchSlopPx = 24f, isConsumed = true))
    }

    @Test
    fun flowingNeonIridescenceRespectsReduceMotionAndPaperZeroGlassGuards() {
        // 1. Calm 6.8s aurora cycle & reduceMotion static freeze
        assertEquals(6800, EDGE_NEON_FLOW_DURATION_MS)
        assertEquals(EDGE_NEON_STATIC_PHASE, resolveEdgeNeonFlowPhase(0.73f, reduceMotion = true), 0.0001f)
        assertEquals(EDGE_NEON_STATIC_PHASE, resolveEdgeNeonFlowPhase(0.05f, reduceMotion = true), 0.0001f)
        assertEquals(0.25f, resolveEdgeNeonFlowPhase(1.25f, reduceMotion = false), 0.0001f)
        assertEquals(0.75f, resolveEdgeNeonFlowPhase(-0.25f, reduceMotion = false), 0.0001f)

        // 2. Palette-harmonized Liquid Glass flowing glow (P-1JM: zero purple / zero magenta)
        val forbiddenPurpleMagenta = setOf(
            Color(0xFF818CF8),
            Color(0xFFA855F7),
            Color(0xFFA78BFA),
            Color(0xFFF472B6),
            Color(0xFFFF4FD8),
        )

        val skyDay = resolveEdgeNeonSpectrumSpec(night = false, paper = false, palette = "sky", phase = 0f, reduceMotion = false)
        assertTrue(skyDay.enabled)
        assertEquals(Color(0xFF38BDF8), skyDay.stops[0])
        assertEquals(Color(0xFF0EA5E9), skyDay.stops[2])
        assertEquals(Color(0xFF22D3EE), skyDay.stops[4])
        assertEquals(Color(0xFF7DD3FC), skyDay.stops[6])
        assertEquals("Seamless SweepGradient must close cleanly (first == last)", skyDay.stops.first(), skyDay.stops.last())

        val skyNight = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "sky", phase = 0f, reduceMotion = false)
        assertTrue(skyNight.enabled)
        assertEquals(Color(0xFF38BDF8), skyNight.stops[0])
        assertEquals(Color(0xFF60A5FA), skyNight.stops[2])
        assertEquals(Color(0xFF2DD4BF), skyNight.stops[4])
        assertEquals(Color(0xFF93C5FD), skyNight.stops[6])
        assertEquals(skyNight.stops.first(), skyNight.stops.last())

        val mintDay = resolveEdgeNeonSpectrumSpec(night = false, paper = false, palette = "mint", phase = 0f, reduceMotion = false)
        assertEquals(Color(0xFF34D399), mintDay.stops[0])
        assertEquals(Color(0xFF2DD4BF), mintDay.stops[2])
        assertEquals(Color(0xFF38BDF8), mintDay.stops[4])
        assertEquals(Color(0xFF6EE7B7), mintDay.stops[6])

        val mintNight = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "mint", phase = 0f, reduceMotion = false)
        assertEquals(Color(0xFF34D399), mintNight.stops[0])
        assertEquals(Color(0xFF2DD4BF), mintNight.stops[2])
        assertEquals(Color(0xFF22D3EE), mintNight.stops[4])
        assertEquals(Color(0xFFA7F3D0), mintNight.stops[6])

        val creamDay = resolveEdgeNeonSpectrumSpec(night = false, paper = false, palette = "cream", phase = 0f, reduceMotion = false)
        assertEquals(Color(0xFFF59E0B), creamDay.stops[0])
        assertEquals(Color(0xFFFB923C), creamDay.stops[2])
        assertEquals(Color(0xFFFBBF24), creamDay.stops[4])
        assertEquals(Color(0xFFFDE68A), creamDay.stops[6])

        val creamNight = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "cream", phase = 0f, reduceMotion = false)
        assertEquals(Color(0xFFFBBF24), creamNight.stops[0])
        assertEquals(Color(0xFFFB923C), creamNight.stops[2])
        assertEquals(Color(0xFFFCD34D), creamNight.stops[4])
        assertEquals(Color(0xFFFEF08A), creamNight.stops[6])

        val customDay = resolveEdgeNeonSpectrumSpec(night = false, paper = false, palette = "ocean", phase = 0f, reduceMotion = false)
        assertTrue(customDay.enabled)
        assertEquals(DreamColors.themeAccent("ocean", false), customDay.stops[0])
        assertEquals(customDay.stops.first(), customDay.stops.last())

        for (spec in listOf(skyDay, skyNight, mintDay, mintNight, creamDay, creamNight, customDay)) {
            for (stop in spec.stops) {
                assertFalse("P-1JM flowing glow must never contain purple/magenta stop $stop", stop in forbiddenPurpleMagenta)
            }
        }

        val skyNightQuarter = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "sky", phase = 0.25f, reduceMotion = false)
        assertNotEquals(skyNight.primaryColor, skyNightQuarter.primaryColor)
        assertEquals(Color(0xFF60A5FA), skyNightQuarter.primaryColor)

        val frozenA = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "mint", phase = 0.05f, reduceMotion = true)
        val frozenB = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "mint", phase = 0.85f, reduceMotion = true)
        assertEquals(frozenA.stops, frozenB.stops)

        // 4. Paper Journal: strictly disabled, zero glow, zero GlassProbe hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("sky", "mint", "cream")) {
                    val paperNeon = resolveEdgeNeonSpectrumSpec(night = night, paper = true, palette = palette, phase = 0.42f, reduceMotion = false)
                    assertFalse("Paper Journal must never enable neon glow", paperNeon.enabled)
                    assertTrue(paperNeon.stops.isEmpty())
                    assertEquals(0f, paperNeon.glowAlpha, 0.0001f)
                    assertEquals(0f, paperNeon.ringStrokeWidthDp, 0.0001f)
                }
            }
            assertTrue("Neon spec resolution must produce zero GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        // 5. Static contracts across SidebarHandle, EdgeArcDock, ProjectIdeasEdge
        val dockSrc = edgeArcSourcePaths.joinToString("\n", transform = ::readSource)
        val handleSrc = readSource("core/designsystem/sidebar/SidebarHandle.kt")
        val edgeSrc = readSource("feature/workbench/ideas/ProjectIdeasEdge.kt")
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"

        assertTrue(dockSrc.contains("rememberInfiniteTransition("))
        assertTrue(dockSrc.contains("Brush.sweepGradient("))
        assertTrue(dockSrc.contains("LocalReduceMotion.current"))
        assertFalse("EdgeArcDock must purge purple #818CF8", dockSrc.contains("0xFF818CF8"))
        assertFalse("EdgeArcDock must purge purple #A855F7", dockSrc.contains("0xFFA855F7"))
        assertFalse("EdgeArcDock must purge violet #A78BFA", dockSrc.contains("0xFFA78BFA"))
        assertFalse("EdgeArcDock must purge magenta #F472B6", dockSrc.contains("0xFFF472B6"))
        assertFalse("EdgeArcDock must purge magenta #FF4FD8", dockSrc.contains("0xFFFF4FD8"))
        assertFalse("EdgeArcDock must never use drawArc(", dockSrc.contains("drawArc("))
        assertFalse("EdgeArcDock must never use drawLine(", dockSrc.contains("drawLine("))
        assertTrue("EdgeArcHandle must wire layered tap core check", handleSrc.contains("isWithinEdgeHandleTapCore("))
        assertTrue("EdgeArcHandle must wire Hold/Pull-to-Hub resolver", handleSrc.contains("resolveEdgeHoldPullToHubState("))
        assertTrue("EdgeArcHandle must wire same-side vertical height drag", handleSrc.contains("runSameSideVerticalHeightDrag("))
        assertTrue("EdgeArcHandle must preserve ISS-229 pending-draft bead", handleSrc.contains("hasPendingDraft: Boolean = false"))
        assertTrue("ProjectIdeasEdge must keep systemGestureExclusion()", edgeSrc.contains("systemGestureExclusion()"))
        assertFalse("EdgeArcDock must have zero $forbiddenSkinToken", dockSrc.contains(forbiddenSkinToken))
        assertFalse("SidebarHandle must have zero $forbiddenSkinToken", handleSrc.contains(forbiddenSkinToken))
        assertFalse("ProjectIdeasEdge must have zero $forbiddenSkinToken", edgeSrc.contains(forbiddenSkinToken))
    }

    @Test
    fun dualSkinSettingsSideSwitchPersistsCleanlyPreservesHeightAndKeepsPaperZeroGlass() {
        // 1. Store key & encode/parse round-trip
        assertEquals("idea_panel_side", IDEA_PANEL_SIDE_KEY)
        assertEquals("idea_panel_height", IDEA_PANEL_HEIGHT_KEY)
        assertTrue(parseEdgeHandleLeft("left", defaultLeft = false))
        assertFalse(parseEdgeHandleLeft("right", defaultLeft = true))
        assertFalse(parseEdgeHandleLeft("", defaultLeft = false))
        assertTrue(parseEdgeHandleLeft(null, defaultLeft = true))
        assertEquals("left", encodeEdgeHandleSide(true))
        assertEquals("right", encodeEdgeHandleSide(false))

        // 2. IdeaPanelPreferences.setSide persists side while strictly preserving vertical height!
        val memStore = mutableMapOf<String, String>()
        val prefs = IdeaPanelPreferences(
            read = { k, d -> memStore[k] ?: d },
            write = { k, v -> memStore[k] = v },
        )
        prefs.place(left = false, height = 0.27f)
        assertFalse(prefs.left(false))
        assertEquals(0.27f, prefs.height(), 0.0001f)

        prefs.setSide(left = true)
        assertTrue("Toggling left must persist into idea_panel_side", prefs.left(false))
        assertEquals("left", memStore[IDEA_PANEL_SIDE_KEY])
        assertEquals("Toggling side must strictly preserve existing vertical height", 0.27f, prefs.height(), 0.0001f)

        prefs.setSide(left = false)
        assertFalse("Toggling right must persist into idea_panel_side", prefs.left(true))
        assertEquals("right", memStore[IDEA_PANEL_SIDE_KEY])
        assertEquals("Toggling side back must still preserve existing vertical height", 0.27f, prefs.height(), 0.0001f)

        // 3. AgentPocketUiState -> SettingsProjection & ChatProjection reactive projection
        val leftUiState = AgentPocketUiState(edgeHandleLeft = true)
        assertTrue(leftUiState.settingsProjection().edgeHandleLeft)
        assertTrue(leftUiState.chatProjection().edgeHandleLeft)

        val rightUiState = AgentPocketUiState(edgeHandleLeft = false)
        assertFalse(rightUiState.settingsProjection().edgeHandleLeft)
        assertFalse(rightUiState.chatProjection().edgeHandleLeft)

        // 4. Both Liquid Glass Settings & Paper Journal Settings expose the exact 2-option segmented toggle & caption,
        //    and Paper Journal Settings stays strictly 0 GlassProbe hits!
        val glassSettings = readSource("feature/workbench/PocketSettingsSheet.kt")
        val paperSettings = readSource("core/theme/sheet/PaperSettingsPage.kt")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"

        for ((name, src) in listOf("PocketSettingsSheet" to glassSettings, "PaperSettingsPage" to paperSettings)) {
            assertTrue(
                "$name must expose appearance section resource",
                src.contains("R.string.settings_section_appearance") || src.contains("外观与交互"),
            )
            assertTrue(
                "$name must expose edge handle title resource",
                src.contains("R.string.settings_edge_handle_title") || src.contains("侧边快捷把手"),
            )
            assertTrue(
                "$name must expose left side toggle option resource",
                src.contains("R.string.settings_side_left") || src.contains("左侧"),
            )
            assertTrue(
                "$name must expose right side toggle option resource",
                src.contains("R.string.settings_side_right") || src.contains("右侧"),
            )
            assertTrue(
                "$name must expose orthogonal helper caption resource",
                src.contains("R.string.settings_edge_handle_hint") ||
                    src.contains("轻点记灵感 · 上下滑调高度 · 向内横拉进中枢"),
            )
            assertTrue("$name must wire onSelectEdgeHandleSide", src.contains("onSelectEdgeHandleSide"))
            assertFalse("$name must not use surfaceVariant", src.contains("surfaceVariant"))
            assertFalse("$name must have zero $forbiddenSkinToken", src.contains(forbiddenSkinToken))
        }
        assertFalse(
            "PaperSettingsPage must stay strictly 0 GlassProbe hits",
            glassCall.containsMatchIn(paperSettings.replace(comments, "")),
        )

        // Verify Paper Settings styling path produces 0 runtime GlassProbe hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    JournalPaper.note(night)
                    JournalPaper.rule(night)
                    JournalPaper.stamp(palette, night)
                }
            }
            assertTrue("Paper Settings tokens must emit 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }
    }
}
