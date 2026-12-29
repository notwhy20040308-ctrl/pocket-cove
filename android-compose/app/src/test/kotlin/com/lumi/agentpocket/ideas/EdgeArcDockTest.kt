package com.lumi.agentpocket

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/**
 * Behavioral contract tests for P14 Orthogonal 3-Action Edge Handle:
 * placement clamping, press-charge clamping, stage state transitions,
 * arm/disarm hysteresis, same-side vertical glide, and IME avoidance.
 */
class EdgeArcDockTest {
    private val density = 3f
    private val viewportW = 390f * density
    private val safeTop = 104f * density
    private val safeBottom = 690f * density

    @Test
    fun edgeHandlePlacementClampsAndDistinguishesLeftRightEarShapes() {
        val leftEar = edgeHandleEarShape(left = true, cornerRadius = EDGE_HANDLE_VISUAL_WIDTH_DP.dp)
        val rightEar = edgeHandleEarShape(left = false, cornerRadius = EDGE_HANDLE_VISUAL_WIDTH_DP.dp)
        assertNotEquals(leftEar, rightEar)

        val topPlacement = placeEdgeHandle(800.dp, 96.dp, 120.dp, 0f)
        val midPlacement = placeEdgeHandle(800.dp, 96.dp, 120.dp, 0.5f)
        val botPlacement = placeEdgeHandle(800.dp, 96.dp, 120.dp, 1f)
        assertEquals(584.dp, topPlacement.height)
        assertEquals(452.dp, topPlacement.handleTravel)
        assertEquals(96.dp, topPlacement.handleTop)
        assertEquals(322.dp, midPlacement.handleTop)
        assertEquals(548.dp, botPlacement.handleTop)
        assertEquals(SidebarPlacement(0.dp, 0.dp, 0.dp, 0.dp), placeEdgeHandle(0.dp, 96.dp, 120.dp, 0.5f))
    }

    @Test
    fun pressChargeFractionClampsAndRestingStageDisablesBlur() {
        assertEquals(0f, resolveEdgePressChargeFraction(-10L), 0.0001f)
        assertEquals(0f, resolveEdgePressChargeFraction(0L), 0.0001f)
        assertEquals(0.5f, resolveEdgePressChargeFraction(EDGE_ARC_LONG_PRESS_MS / 2L), 0.02f)
        assertEquals(1f, resolveEdgePressChargeFraction(EDGE_ARC_LONG_PRESS_MS), 0.0001f)
        assertEquals(1f, resolveEdgePressChargeFraction(300L), 0.0001f)

        val restingStage = resolveEdgeArcStageVisualSpec(night = false, paper = false, progress = 0f)
        assertEquals(1f, restingStage.contentScale, 0.0001f)
        assertEquals(0f, restingStage.contentBlurDp, 0.0001f)
        assertFalse("Resting stage must not mount blur modifier", restingStage.shouldMountBlur)

        val activeStage = resolveEdgeArcStageVisualSpec(night = false, paper = false, progress = 1f)
        assertTrue(activeStage.shouldMountBlur)
        assertTrue("Near touched edge must stay lighter than far side", activeStage.nearScrimAlpha < activeStage.farScrimAlpha)
    }

    @Test
    fun destinationTakesTheReleaseFrameOnlyWhenOpeningAPanel() {
        assertTrue(EdgeArcOverlayState(pressing = true).isEngaged)
        assertTrue(EdgeArcOverlayState(active = true).isEngaged)
        assertTrue(EdgeArcOverlayState(verticalSliding = true).isEngaged)
        assertFalse(EdgeArcOverlayState(exitReason = EdgeArcExitReason.OPENED_PANEL).isEngaged)
        assertEquals(EdgeArcStage.ENGAGED, EdgeArcOverlayState(active = true).stage)
        assertEquals(EdgeArcStage.PANEL_HANDOFF, EdgeArcOverlayState(exitReason = EdgeArcExitReason.OPENED_PANEL).stage)
        for (reason in listOf(EdgeArcExitReason.NONE, EdgeArcExitReason.CANCELLED, EdgeArcExitReason.TRIGGERED)) {
            assertEquals(EdgeArcStage.RESTING, EdgeArcOverlayState(exitReason = reason).stage)
        }
    }

    @Test
    fun inwardPullToHubResolvesArmDisarmHysteresisAndClampsSinglePillLayout() {
        // 1. Disarmed below 52dp, linear normalized progress 0..1
        val start = resolveEdgeInwardPullToHubState(inwardDxDp = 0f, previouslyArmed = false)
        assertFalse(start.armed)
        assertEquals(0f, start.progress, 0.0001f)

        val negativeOutward = resolveEdgeInwardPullToHubState(inwardDxDp = -18f, previouslyArmed = false)
        assertFalse(negativeOutward.armed)
        assertEquals(0f, negativeOutward.progress, 0.0001f)

        val halfway = resolveEdgeInwardPullToHubState(inwardDxDp = 26f, previouslyArmed = false)
        assertFalse(halfway.armed)
        assertEquals(0.5f, halfway.progress, 0.001f)

        val justBelowArm = resolveEdgeInwardPullToHubState(inwardDxDp = 51.5f, previouslyArmed = false)
        assertFalse("51.5dp must stay disarmed before 52dp threshold", justBelowArm.armed)
        assertTrue(justBelowArm.progress > 0.98f && justBelowArm.progress < 1f)

        // 2. Arms crisply at >= 52dp
        val armedAt52 = resolveEdgeInwardPullToHubState(inwardDxDp = 52f, previouslyArmed = false)
        assertTrue("52dp must arm Pull-to-Hub", armedAt52.armed)
        assertEquals(1f, armedAt52.progress, 0.0001f)

        val farInward = resolveEdgeInwardPullToHubState(inwardDxDp = 110f, previouslyArmed = true)
        assertTrue(farInward.armed)
        assertEquals(1f, farInward.progress, 0.0001f)

        // 3. 14dp anti-jitter hysteresis: stays armed down to 38dp, disarms cleanly below 38dp
        val hysteresisMid = resolveEdgeInwardPullToHubState(inwardDxDp = 45f, previouslyArmed = true)
        assertTrue("45dp must remain armed inside 38..52dp hysteresis band", hysteresisMid.armed)
        assertEquals(45f / 52f, hysteresisMid.progress, 0.001f)

        val hysteresisFloor = resolveEdgeInwardPullToHubState(inwardDxDp = 38f, previouslyArmed = true)
        assertTrue("38dp boundary must still stay armed", hysteresisFloor.armed)

        val disarmedPullBack = resolveEdgeInwardPullToHubState(inwardDxDp = 37.5f, previouslyArmed = true)
        assertFalse("Pulling back below 38dp must disarm cleanly (cancel on release)", disarmedPullBack.armed)

        // Once disarmed, moving back up to 46dp does NOT re-arm until reaching 52dp again
        val reapproach = resolveEdgeInwardPullToHubState(inwardDxDp = 46f, previouslyArmed = false)
        assertFalse("After disarming, 46dp must not re-arm before 52dp", reapproach.armed)

        // 4. Far-from-thumb 「进中枢」 pill layout (88dp resting -> 126dp armed) glides inward smoothly and strictly clamps inside safe bounds
        val standardRightCue = resolveEdgeHubPullPillLayout(
            leftSide = false, anchorY = (safeTop + safeBottom) / 2f, pullProgress = 0f,
            viewportWidth = viewportW, safeTop = safeTop, safeBottom = safeBottom, density = density,
        )
        val standardRightArmed = resolveEdgeHubPullPillLayout(
            leftSide = false, anchorY = (safeTop + safeBottom) / 2f, pullProgress = 1f,
            viewportWidth = viewportW, safeTop = safeTop, safeBottom = safeBottom, density = density,
        )
        assertEquals(88f * density, viewportW - standardRightCue.right, 0.5f)
        assertEquals(126f * density, viewportW - standardRightArmed.right, 0.5f)

        val standardLeftCue = resolveEdgeHubPullPillLayout(
            leftSide = true, anchorY = (safeTop + safeBottom) / 2f, pullProgress = 0f,
            viewportWidth = viewportW, safeTop = safeTop, safeBottom = safeBottom, density = density,
        )
        val standardLeftArmed = resolveEdgeHubPullPillLayout(
            leftSide = true, anchorY = (safeTop + safeBottom) / 2f, pullProgress = 1f,
            viewportWidth = viewportW, safeTop = safeTop, safeBottom = safeBottom, density = density,
        )
        assertEquals(88f * density, standardLeftCue.left, 0.5f)
        assertEquals(126f * density, standardLeftArmed.left, 0.5f)

        for (screenWidthDp in listOf(320f, 390f)) {
            val testViewportW = screenWidthDp * density
            for (leftSide in listOf(true, false)) {
                for (anchorY in listOf(safeTop - 40f, safeTop + 10f, (safeTop + safeBottom) / 2f, safeBottom - 10f, safeBottom + 40f)) {
                    val cueLayout = resolveEdgeHubPullPillLayout(
                        leftSide = leftSide,
                        anchorY = anchorY,
                        pullProgress = 0f,
                        viewportWidth = testViewportW,
                        safeTop = safeTop,
                        safeBottom = safeBottom,
                        density = density,
                    )
                    val armedLayout = resolveEdgeHubPullPillLayout(
                        leftSide = leftSide,
                        anchorY = anchorY,
                        pullProgress = 1f,
                        viewportWidth = testViewportW,
                        safeTop = safeTop,
                        safeBottom = safeBottom,
                        density = density,
                    )
                    for (pill in listOf(cueLayout, armedLayout)) {
                        assertTrue("left=${pill.left} must stay >= 0", pill.left >= 0f)
                        assertTrue("right=${pill.right} must stay <= viewportW", pill.right <= testViewportW)
                        assertTrue("top=${pill.top} must stay >= safeTop", pill.top >= safeTop - 0.5f)
                        assertTrue("bottom=${pill.bottom} must stay <= safeBottom", pill.bottom <= safeBottom + 0.5f)
                    }
                    if (leftSide) {
                        assertTrue("Left-edge pill must glide rightward as pullProgress increases", armedLayout.centerX > cueLayout.centerX)
                    } else {
                        assertTrue("Right-edge pill must glide leftward as pullProgress increases", armedLayout.centerX < cueLayout.centerX)
                    }
                }
            }
        }

        // 5. Stationary long-press armed-on-hold, outward/vertical cancel, inward re-arm, and pre-hold consumed guard (P-1JK)
        val holdEntry = resolveEdgeHoldPullToHubState(inwardDxDp = 0f, absDyDp = 0f, previouslyArmed = true, startedFromHold = true)
        assertTrue("Stationary hold must start immediately armed", holdEntry.armed)
        assertEquals(1f, holdEntry.progress, 0.0001f)

        val holdSlightWobble = resolveEdgeHoldPullToHubState(inwardDxDp = -6f, absDyDp = 24f, previouslyArmed = true, startedFromHold = true)
        assertTrue("Small stationary finger wobble must stay armed", holdSlightWobble.armed)
        assertEquals(1f, holdSlightWobble.progress, 0.0001f)

        val holdOutwardCancel = resolveEdgeHoldPullToHubState(inwardDxDp = -10f, absDyDp = 4f, previouslyArmed = true, startedFromHold = true)
        assertFalse("Sliding outward <= -10dp must disarm cleanly", holdOutwardCancel.armed)
        assertEquals(0f, holdOutwardCancel.progress, 0.0001f)

        val holdVerticalCancel = resolveEdgeHoldPullToHubState(inwardDxDp = 4f, absDyDp = 56f, previouslyArmed = true, startedFromHold = true)
        assertFalse("Sliding vertically >= 56dp must disarm cleanly", holdVerticalCancel.armed)
        assertEquals(0f, holdVerticalCancel.progress, 0.0001f)

        val holdAfterCancelNotYetRearmed = resolveEdgeHoldPullToHubState(inwardDxDp = 18f, absDyDp = 8f, previouslyArmed = false, startedFromHold = true)
        assertFalse("After cancelling, 18dp inward must stay disarmed before 24dp", holdAfterCancelNotYetRearmed.armed)
        assertEquals(18f / 24f, holdAfterCancelNotYetRearmed.progress, 0.001f)

        val holdRearmed = resolveEdgeHoldPullToHubState(inwardDxDp = 24f, absDyDp = 8f, previouslyArmed = false, startedFromHold = true)
        assertTrue("Sliding back inward >= 24dp must re-arm cleanly", holdRearmed.armed)
        assertEquals(1f, holdRearmed.progress, 0.0001f)

        // Horizontal inward pull (startedFromHold = false) strictly preserves 52dp / 38dp hysteresis
        assertFalse(resolveEdgeHoldPullToHubState(inwardDxDp = 51f, absDyDp = 0f, previouslyArmed = false, startedFromHold = false).armed)
        assertTrue(resolveEdgeHoldPullToHubState(inwardDxDp = 52f, absDyDp = 0f, previouslyArmed = false, startedFromHold = false).armed)
        assertTrue(resolveEdgeHoldPullToHubState(inwardDxDp = 38f, absDyDp = 0f, previouslyArmed = true, startedFromHold = false).armed)
        assertFalse(resolveEdgeHoldPullToHubState(inwardDxDp = 37f, absDyDp = 0f, previouslyArmed = true, startedFromHold = false).armed)

        // Stationary finger press must NOT cancel prematurely when underlying layer marks isConsumed
        assertFalse(shouldCancelPreLongPressOnConsumed(distancePx = 0f, touchSlopPx = 24f, isConsumed = true))
        assertFalse(shouldCancelPreLongPressOnConsumed(distancePx = 12f, touchSlopPx = 24f, isConsumed = true))
        assertTrue(shouldCancelPreLongPressOnConsumed(distancePx = 24f, touchSlopPx = 24f, isConsumed = true))
        assertFalse(shouldCancelPreLongPressOnConsumed(distancePx = 36f, touchSlopPx = 24f, isConsumed = false))
    }

    @Test
    fun sameSideVerticalGlideNeverFlipsSideRegardlessOfHorizontalDrift() {
        val trackTop = 100f * density
        val trackTravel = 500f * density
        val hitH = EDGE_HANDLE_HIT_HEIGHT_DP * density

        for (startLeft in listOf(true, false)) {
            val topPos = resolveSameSideVerticalHandlePosition(
                startLeft = startLeft,
                pointerY = trackTop - 80f,
                trackTop = trackTop,
                trackTravel = trackTravel,
                handleHitHeight = hitH,
            )
            assertEquals("Vertical slide top must stay locked to startLeft=$startLeft", startLeft, topPos.left)
            assertEquals(0f, topPos.height, 0.001f)

            val quarterPos = resolveSameSideVerticalHandlePosition(
                startLeft = startLeft,
                pointerY = trackTop + hitH / 2f + trackTravel * 0.25f,
                trackTop = trackTop,
                trackTravel = trackTravel,
                handleHitHeight = hitH,
            )
            assertEquals(startLeft, quarterPos.left)
            assertEquals(0.25f, quarterPos.height, 0.01f)

            val botPos = resolveSameSideVerticalHandlePosition(
                startLeft = startLeft,
                pointerY = trackTop + hitH / 2f + trackTravel + 120f,
                trackTop = trackTop,
                trackTravel = trackTravel,
                handleHitHeight = hitH,
            )
            assertEquals("Vertical slide bottom must stay locked to startLeft=$startLeft", startLeft, botPos.left)
            assertEquals(1f, botPos.height, 0.001f)
        }

    }

    @Test
    fun quickCaptureFloatingCardClearsKeyboardAndTuckedBottomBar() {
        val viewportH = 840f * density
        val chatBottom = 124f * density
        val cardH = 144f * density
        val resting = resolveQuickNoteAnchoredGeometry(
            leftSide = false,
            handleCenterYPx = 640f * density,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            chatBottomPx = chatBottom,
            imeBottomPx = 0f,
            cardHeightPx = cardH,
            density = density,
        )
        assertFalse(resting.imeAvoidanceActive)
        assertTrue(resting.topPx >= safeTop + 10f * density - 0.5f)
        assertTrue(resting.topPx + cardH <= minOf(safeBottom, viewportH - chatBottom - 12f * density) + 0.5f)

        val imeLift = resolveQuickNoteAnchoredGeometry(
            leftSide = false,
            handleCenterYPx = 640f * density,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            chatBottomPx = chatBottom,
            imeBottomPx = 300f * density,
            cardHeightPx = cardH,
            density = density,
        )
        assertTrue(imeLift.imeAvoidanceActive)
        assertTrue(imeLift.topPx + cardH <= viewportH - 300f * density - 10f * density + 0.5f)
        assertTrue(imeLift.topPx >= safeTop + 10f * density - 0.5f)
    }

    @Test
    fun edgeArcSlotsClassifyThreeSlotGoalDocsHubAndFourSlotWithScheduledTasks() {
        // 1. Ordered slot composition and vertical cancel budgets
        assertEquals(listOf(EdgeArcDualTarget.OPEN_HUB), resolveEdgeArcSlots(dualEntriesAvailable = false, docsAvailable = true))
        assertEquals(
            listOf(EdgeArcDualTarget.VIEW_GOAL, EdgeArcDualTarget.OPEN_HUB),
            resolveEdgeArcSlots(dualEntriesAvailable = true, scheduledTasksAvailable = false, docsAvailable = false),
        )
        assertEquals(
            listOf(EdgeArcDualTarget.VIEW_GOAL, EdgeArcDualTarget.VIEW_DOCS, EdgeArcDualTarget.OPEN_HUB),
            resolveEdgeArcSlots(dualEntriesAvailable = true, scheduledTasksAvailable = false, docsAvailable = true),
        )
        assertEquals(
            listOf(
                EdgeArcDualTarget.VIEW_GOAL,
                EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
                EdgeArcDualTarget.VIEW_DOCS,
                EdgeArcDualTarget.OPEN_HUB,
            ),
            resolveEdgeArcSlots(dualEntriesAvailable = true, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(EDGE_HOLD_VERTICAL_CANCEL_DP, resolveEdgeHoldVerticalCancelDp(1), 0.001f)
        assertEquals(EDGE_HOLD_DUAL_VERTICAL_CANCEL_DP, resolveEdgeHoldVerticalCancelDp(2), 0.001f)
        assertEquals(EDGE_HOLD_TRIPLE_VERTICAL_CANCEL_DP, resolveEdgeHoldVerticalCancelDp(3), 0.001f)
        assertEquals(EDGE_HOLD_QUAD_VERTICAL_CANCEL_DP, resolveEdgeHoldVerticalCancelDp(4), 0.001f)

        // 2. 3-slot standard chat [VIEW_GOAL, VIEW_DOCS, OPEN_HUB]
        assertEquals(
            EdgeArcDualTarget.NONE,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = false, dyDp = 0f, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = 0f, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -30f, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 30f, docsAvailable = true),
        )
        // Hysteresis bands preserve outer selection in 3-slot mode
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = -20f,
                previouslySelected = EdgeArcDualTarget.VIEW_GOAL,
                docsAvailable = true,
            ),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = -20f,
                previouslySelected = EdgeArcDualTarget.VIEW_DOCS,
                docsAvailable = true,
            ),
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = 20f,
                previouslySelected = EdgeArcDualTarget.OPEN_HUB,
                docsAvailable = true,
            ),
        )

        // 3. 4-slot chat with scheduled tasks [VIEW_GOAL, VIEW_SCHEDULED_TASKS, VIEW_DOCS, OPEN_HUB]
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -55f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -20f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = 0f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 0f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 20f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 55f, scheduledTasksAvailable = true, docsAvailable = true),
        )
        // 4-slot outer and center hysteresis bands
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = -44f,
                previouslySelected = EdgeArcDualTarget.VIEW_GOAL,
                scheduledTasksAvailable = true,
                docsAvailable = true,
            ),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = -44f,
                previouslySelected = EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
                scheduledTasksAvailable = true,
                docsAvailable = true,
            ),
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = 44f,
                previouslySelected = EdgeArcDualTarget.OPEN_HUB,
                scheduledTasksAvailable = true,
                docsAvailable = true,
            ),
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(
                goalModeActive = true,
                armed = true,
                dyDp = -2f,
                previouslySelected = EdgeArcDualTarget.VIEW_DOCS,
                scheduledTasksAvailable = true,
                docsAvailable = true,
            ),
        )
        // Jumping straight from outer slot to center does not stick to outer slot
        assertEquals(
            EdgeArcDualTarget.VIEW_DOCS,
            classifyEdgeArcDualTarget(
                goalModeActive = false,
                armed = true,
                dyDp = 0f,
                previouslySelected = EdgeArcDualTarget.VIEW_GOAL,
                scheduledTasksAvailable = true,
                docsAvailable = true,
            ),
        )
    }

    @Test
    fun orderedPillLayoutsClampNonOverlappingAcrossThreeAndFourSlotsAndDocsVisualSpecIsClean() {
        for (count in listOf(1, 2, 3, 4)) {
            for (leftSide in listOf(true, false)) {
                for (anchorY in listOf(safeTop, (safeTop + safeBottom) / 2f, safeBottom)) {
                    val layouts = resolveEdgeOrderedPillLayouts(
                        count = count,
                        leftSide = leftSide,
                        anchorY = anchorY,
                        pullProgress = 1f,
                        viewportWidth = viewportW,
                        safeTop = safeTop,
                        safeBottom = safeBottom,
                        density = density,
                    )
                    assertEquals(count, layouts.size)
                    for (pill in layouts) {
                        assertTrue("pill left=${pill.left} must stay >= 0", pill.left >= 0f)
                        assertTrue("pill right=${pill.right} must stay <= viewportW", pill.right <= viewportW)
                        assertTrue("pill top=${pill.top} must stay >= safeTop", pill.top >= safeTop - 0.5f)
                        assertTrue("pill bottom=${pill.bottom} must stay <= safeBottom", pill.bottom <= safeBottom + 0.5f)
                    }
                    for (i in 0 until layouts.lastIndex) {
                        assertTrue(
                            "count=$count slot $i bottom=${layouts[i].bottom} must sit strictly above slot ${i + 1} top=${layouts[i + 1].top}",
                            layouts[i].bottom < layouts[i + 1].top,
                        )
                    }
                }
            }
        }

        // Paper docs visual spec must stay strictly zero-halo; Glass docs spec must have distinct armed halo
        for (night in listOf(false, true)) {
            val paperArmed = resolveEdgeArcDocsPillVisualSpec(paper = true, night = night, palette = "mint", armed = true)
            assertTrue(paperArmed.paper)
            assertEquals(0f, paperArmed.haloPrimaryColor.alpha, 0.0001f)
            assertEquals(0f, paperArmed.haloSecondaryColor.alpha, 0.0001f)

            val glassArmed = resolveEdgeArcDocsPillVisualSpec(paper = false, night = night, palette = "mint", armed = true)
            assertFalse(glassArmed.paper)
            assertTrue(glassArmed.haloPrimaryColor.alpha > 0f)
            assertNotEquals(
                resolveEdgeArcGoalPillVisualSpec(paper = false, night = night, palette = "mint", goalModeActive = true, armed = true).surfaceFill,
                glassArmed.surfaceFill,
            )
        }

        // Overflow menu fallback action dismisses the popup menu immediately
        assertTrue(ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.OPEN_SESSION_DOCS))
    }

    @Test
    fun orderedPillLayoutsNeverOverlapOnShortLandscapeViewportsEvenWhenArmed() {
        for (testDensity in listOf(1f, 3f)) {
            for (safeHeightDp in listOf(120f, 140f, 190f, 220f)) {
                val topPx = 16f * testDensity
                val bottomPx = topPx + safeHeightDp * testDensity
                for (count in listOf(2, 3, 4)) {
                    for (anchorY in listOf(topPx, (topPx + bottomPx) / 2f, bottomPx)) {
                        val layouts = resolveEdgeOrderedPillLayouts(
                            count = count,
                            leftSide = true,
                            anchorY = anchorY,
                            pullProgress = 1f,
                            viewportWidth = 640f * testDensity,
                            safeTop = topPx,
                            safeBottom = bottomPx,
                            density = testDensity,
                        )
                        assertEquals(count, layouts.size)
                        for (pill in layouts) {
                            val armedHalfH = pill.height * 0.5f * EDGE_INWARD_HUB_ARMED_SCALE
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity top=${pill.top} < safeTop=$topPx",
                                pill.top >= topPx - 0.5f,
                            )
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity bottom=${pill.bottom} > safeBottom=$bottomPx",
                                pill.bottom <= bottomPx + 0.5f,
                            )
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity armedTop=${pill.centerY - armedHalfH} < safeTop=$topPx",
                                pill.centerY - armedHalfH >= topPx - 0.5f,
                            )
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity armedBottom=${pill.centerY + armedHalfH} > safeBottom=$bottomPx",
                                pill.centerY + armedHalfH <= bottomPx + 0.5f,
                            )
                        }
                        for (i in 0 until layouts.lastIndex) {
                            val a = layouts[i]
                            val b = layouts[i + 1]
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity raw overlap between $i (${a.bottom}) and ${i + 1} (${b.top})",
                                a.bottom < b.top,
                            )
                            val aArmedBottom = a.centerY + a.height * 0.5f * EDGE_INWARD_HUB_ARMED_SCALE
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity armed($i)=$aArmedBottom overlaps next(${i + 1})=${b.top}",
                                aArmedBottom < b.top,
                            )
                            val bArmedTop = b.centerY - b.height * 0.5f * EDGE_INWARD_HUB_ARMED_SCALE
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity prev($i)=${a.bottom} overlaps armed(${i + 1})=$bArmedTop",
                                a.bottom < bArmedTop,
                            )
                            // Integer-pixel IntOffset rounding check (matching EdgeArcDock rendering)
                            val aTopInt = kotlin.math.round(a.centerY - a.height / 2f)
                            val bTopInt = kotlin.math.round(b.centerY - b.height / 2f)
                            val hInt = kotlin.math.round(a.height)
                            val armedExtra = hInt * (EDGE_INWARD_HUB_ARMED_SCALE - 1f) * 0.5f
                            assertTrue(
                                "count=$count h=$safeHeightDp d=$testDensity rounded armed bottom ${aTopInt + hInt + armedExtra} overlaps next $bTopInt",
                                aTopInt + hInt + armedExtra < bTopInt,
                            )
                        }
                    }
                }
            }
        }

        // Exact R2 boundary #1: 60dp 3-slot at density=1 must stay non-overlapping even after integer rounding + 1.08x armed scale
        val tight60 = resolveEdgeOrderedPillLayouts(
            count = 3,
            leftSide = true,
            anchorY = 40f,
            pullProgress = 1f,
            viewportWidth = 400f,
            safeTop = 10f,
            safeBottom = 70f,
            density = 1f,
        )
        assertEquals(3, tight60.size)
        for (i in 0 until tight60.lastIndex) {
            val aTop = kotlin.math.round(tight60[i].centerY - tight60[i].height / 2f)
            val bTop = kotlin.math.round(tight60[i + 1].centerY - tight60[i + 1].height / 2f)
            val h = kotlin.math.round(tight60[i].height)
            val armedExtra = h * (EDGE_INWARD_HUB_ARMED_SCALE - 1f) * 0.5f
            assertTrue("60dp 3-slot rounded armed overlap at $i", aTop + h + armedExtra < bTop)
        }

        // Exact R2 boundary #2 + R3 degraded single-target sync & single-pill height clamp:
        // ultra-crushed 4px safe band (16..20px) degrades BOTH layout and gesture slots to OPEN_HUB,
        // and the fallback single Hub pill stays strictly within [16, 20] even when armed (1.08x).
        val crushed = resolveEdgeOrderedPillLayouts(
            count = 4,
            leftSide = true,
            anchorY = 18f,
            pullProgress = 1f,
            viewportWidth = 400f,
            safeTop = 16f,
            safeBottom = 20f,
            density = 1f,
        )
        assertTrue("Ultra-crushed viewport must degrade cleanly to emptyList()", crushed.isEmpty())

        val crushedEffectiveSlots = resolveEffectiveEdgeArcSlots(
            dualEntriesAvailable = true,
            scheduledTasksAvailable = true,
            docsAvailable = true,
            leftSide = true,
            anchorY = 18f,
            viewportWidth = 400f,
            safeTop = 16f,
            safeBottom = 20f,
            density = 1f,
        )
        assertEquals(listOf(EdgeArcDualTarget.OPEN_HUB), crushedEffectiveSlots)
        val degradedTarget = classifyEdgeArcDualTarget(
            goalModeActive = true,
            armed = true,
            dyDp = 0f,
            dualEntriesAvailable = crushedEffectiveSlots.size >= 2,
            scheduledTasksAvailable = EdgeArcDualTarget.VIEW_SCHEDULED_TASKS in crushedEffectiveSlots,
            docsAvailable = EdgeArcDualTarget.VIEW_DOCS in crushedEffectiveSlots,
        )
        assertEquals(EdgeArcDualTarget.OPEN_HUB, degradedTarget)

        val crushedSinglePill = resolveEdgeHubPullPillLayout(
            leftSide = true,
            anchorY = 18f,
            pullProgress = 1f,
            viewportWidth = 400f,
            safeTop = 16f,
            safeBottom = 20f,
            density = 1f,
        )
        assertTrue("Degraded single pill top=${crushedSinglePill.top} must stay >= 16", crushedSinglePill.top >= 16f)
        assertTrue("Degraded single pill bottom=${crushedSinglePill.bottom} must stay <= 20", crushedSinglePill.bottom <= 20f)
        val armedSingleHalfH = crushedSinglePill.height * 0.5f * EDGE_INWARD_HUB_ARMED_SCALE
        assertTrue(crushedSinglePill.centerY - armedSingleHalfH >= 16f)
        assertTrue(crushedSinglePill.centerY + armedSingleHalfH <= 20f)
    }
}
