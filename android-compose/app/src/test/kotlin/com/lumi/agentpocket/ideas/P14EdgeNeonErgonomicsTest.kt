package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

/**
 * Behavioral contract tests for P14 Edge Handle ergonomics:
 * layered tap-core geometry, orthogonal 0ms drag classification, reduceMotion phase freeze,
 * and side-switch preference persistence.
 */
class P14EdgeNeonErgonomicsTest {
    private val density = 3f

    @Test
    fun layeredTapCoreStrictlySeparatesInnerQuickTapFromOuterHoldAndDragBand() {
        val hitW = EDGE_HANDLE_HIT_WIDTH_DP * density // 64dp
        val hitH = EDGE_HANDLE_HIT_HEIGHT_DP * density // 132dp
        val midY = hitH * 0.5f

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
    fun edgeNeonFlowPhaseWrapsAndRespectsReduceMotionAndPaperDisable() {
        assertEquals(EDGE_NEON_STATIC_PHASE, resolveEdgeNeonFlowPhase(0.73f, reduceMotion = true), 0.0001f)
        assertEquals(EDGE_NEON_STATIC_PHASE, resolveEdgeNeonFlowPhase(0.05f, reduceMotion = true), 0.0001f)
        assertEquals(0.25f, resolveEdgeNeonFlowPhase(1.25f, reduceMotion = false), 0.0001f)
        assertEquals(0.75f, resolveEdgeNeonFlowPhase(-0.25f, reduceMotion = false), 0.0001f)

        val frozenA = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "mint", phase = 0.05f, reduceMotion = true)
        val frozenB = resolveEdgeNeonSpectrumSpec(night = true, paper = false, palette = "mint", phase = 0.85f, reduceMotion = true)
        assertEquals(frozenA.stops, frozenB.stops)
        assertEquals("Seamless SweepGradient must close cleanly (first == last)", frozenA.stops.first(), frozenA.stops.last())

        val paperNeon = resolveEdgeNeonSpectrumSpec(night = false, paper = true, palette = "mint", phase = 0.42f, reduceMotion = false)
        assertFalse("Paper Journal must never enable neon glow", paperNeon.enabled)
        assertTrue(paperNeon.stops.isEmpty())
    }

    @Test
    fun edgeNeonInfiniteFlowStrictlyGatesOffWhenIdleHiddenPaperReducedOrBackgrounded() {
        // Idle in chat (active = false) MUST NEVER tick the infinite neon transition
        assertFalse(
            shouldRunEdgeNeonFlow(
                active = false,
                visible = true,
                glassEnabled = true,
                reduceMotion = false,
                foregroundDecorativeMotionAllowed = true,
            ),
        )
        // Hidden / zero-size / exited overlay must not tick even if active
        assertFalse(
            shouldRunEdgeNeonFlow(
                active = true,
                visible = false,
                glassEnabled = true,
                reduceMotion = false,
                foregroundDecorativeMotionAllowed = true,
            ),
        )
        // Paper skin (glassEnabled = false) must never tick
        assertFalse(
            shouldRunEdgeNeonFlow(
                active = true,
                visible = true,
                glassEnabled = false,
                reduceMotion = false,
                foregroundDecorativeMotionAllowed = true,
            ),
        )
        // Reduce motion or background/unfocused window must never tick
        assertFalse(
            shouldRunEdgeNeonFlow(
                active = true,
                visible = true,
                glassEnabled = true,
                reduceMotion = true,
                foregroundDecorativeMotionAllowed = true,
            ),
        )
        assertFalse(
            shouldRunEdgeNeonFlow(
                active = true,
                visible = true,
                glassEnabled = true,
                reduceMotion = false,
                foregroundDecorativeMotionAllowed = false,
            ),
        )
        // Ticks ONLY when actively engaged, visible, on Liquid Glass, without reduceMotion, in foreground
        assertTrue(
            shouldRunEdgeNeonFlow(
                active = true,
                visible = true,
                glassEnabled = true,
                reduceMotion = false,
                foregroundDecorativeMotionAllowed = true,
            ),
        )
    }

    @Test
    fun dualSkinSettingsSideSwitchPersistsCleanlyAndPreservesHeight() {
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
    }
}
