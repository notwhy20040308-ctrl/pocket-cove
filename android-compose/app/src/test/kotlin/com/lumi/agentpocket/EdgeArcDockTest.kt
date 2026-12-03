package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

/**
 * Unit & contract verification suite for P14 Orthogonal 3-Action Edge Handle (P-1JF):
 * - Tap inside 36x76dp tap core -> anchored Quick Capture note (vc213 preserved).
 * - Vertical slide (|dy| >= 12dp & |dy| > inwardDx) -> 0ms same-side vertical height adjustment ONLY (never flips side).
 * - Inward horizontal pull (inwardDx >= 14dp & inwardDx >= |dy|) -> 0ms direct Pull-to-Hub (「进中枢」) single-pill
 *   preview with 52dp arm / 38dp disarm hysteresis & pull-back-to-cancel.
 * - Stationary press/hold (>= 115ms) -> disarmed 「进中枢」 cue beside handle, supporting inward pull to arm
 *   or vertical slide >= 14dp (while disarmed) into same-side vertical height adjustment.
 * - Liquid Glass FLOATING_GEM neutral gem + Paper Journal strictly 0 GlassProbe hits.
 */
class EdgeArcDockTest {
    private val density = 3f
    private val viewportW = 390f * density
    private val safeTop = 104f * density
    private val safeBottom = 690f * density

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText(Charsets.UTF_8)

    @Test
    fun handleUsesRefinedEarTabInsideEnlargedOneHandInvisibleTouchTarget() {
        assertEquals(7.5f, EDGE_HANDLE_VISUAL_WIDTH_DP, 0.01f)
        assertEquals(54f, EDGE_HANDLE_VISUAL_HEIGHT_DP, 0.01f)
        assertEquals(11f, EDGE_HANDLE_ACTIVE_VISUAL_WIDTH_DP, 0.01f)
        assertEquals(62f, EDGE_HANDLE_ACTIVE_VISUAL_HEIGHT_DP, 0.01f)
        assertEquals(2f, EDGE_HANDLE_CORE_WIDTH_DP, 0.01f)
        assertEquals(18f, EDGE_HANDLE_CORE_HEIGHT_DP, 0.01f)
        assertEquals(64f, EDGE_HANDLE_HIT_WIDTH_DP, 0.01f)
        assertEquals(22f, EDGE_HANDLE_CAPTURE_OPEN_HIT_WIDTH_DP, 0.01f)
        assertEquals(132f, EDGE_HANDLE_HIT_HEIGHT_DP, 0.01f)
        assertEquals(36f, EDGE_HANDLE_TAP_CORE_WIDTH_DP, 0.01f)
        assertEquals(76f, EDGE_HANDLE_TAP_CORE_HEIGHT_DP, 0.01f)
        assertEquals(115L, EDGE_ARC_LONG_PRESS_MS)
        assertEquals(0L, EDGE_ARC_PRESS_VISUAL_DELAY_MS)
        assertEquals(12f, EDGE_HANDLE_VERTICAL_SLIDE_THRESHOLD_DP, 0.01f)
        assertEquals(14f, EDGE_HANDLE_INWARD_PULL_THRESHOLD_DP, 0.01f)
        assertEquals(52f, EDGE_INWARD_HUB_ARM_DP, 0.01f)
        assertEquals(38f, EDGE_INWARD_HUB_DISARM_DP, 0.01f)
        assertEquals(-10f, EDGE_HOLD_OUTWARD_CANCEL_DP, 0.01f)
        assertEquals(56f, EDGE_HOLD_VERTICAL_CANCEL_DP, 0.01f)
        assertEquals(24f, EDGE_HOLD_REARM_INWARD_DP, 0.01f)
        assertEquals(88f, EDGE_INWARD_HUB_REST_GAP_DP, 0.01f)
        assertEquals(38f, EDGE_INWARD_HUB_GLIDE_TRAVEL_DP, 0.01f)
        assertEquals(1.08f, EDGE_INWARD_HUB_ARMED_SCALE, 0.001f)
        assertEquals("进中枢", EDGE_HUB_PULL_LABEL)
        assertTrue(QuickCaptureConfirmButtonSize >= 40.dp)

        // Flush-edge half-capsule geometry: flat on physical screen edge, rounded inward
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

        // Static contract: flush-edge mount with systemGestureExclusion and reactive side sync from Settings
        val edgeSrc = readSource("feature/workbench/ideas/ProjectIdeasEdge.kt")
        assertTrue(edgeSrc.contains("systemGestureExclusion()"))
        assertTrue(edgeSrc.contains("EDGE_HANDLE_HIT_WIDTH_DP"))
        assertTrue(edgeSrc.contains("EDGE_HANDLE_HIT_HEIGHT_DP"))
        assertTrue(edgeSrc.contains("LaunchedEffect(state.edgeHandleLeft)"))
        assertTrue(edgeSrc.contains("continuity.edgeArcActive.value = next.isEngaged"))
        assertTrue(edgeSrc.contains("pressing = overlayState.pressing"))
        assertFalse("P-1JK must keep handle visible beside open sticky note", edgeSrc.contains("showHandle && !captureOpen"))
        assertTrue(
            "P-1JK must render EdgeArcHandle after QuickIdeaCaptureOverlay",
            edgeSrc.indexOf("QuickIdeaCaptureOverlay(") < edgeSrc.indexOf("EdgeArcHandle("),
        )
        assertTrue("P-1JK must forward live currentHandleCenterY into QuickIdeaCaptureOverlay", edgeSrc.contains("handleCenterYPx = currentHandleCenterY"))
        assertTrue("P-1JK must forward externalDragging into QuickIdeaCaptureOverlay", edgeSrc.contains("externalDragging = overlayState.verticalSliding"))
    }

    @Test
    fun stageTakeoverContinuousOpticsAndSinglePillPullToHubContractsHold() {
        // Pure charge fraction across 0..115ms rapid press-charge sweep
        assertEquals(0f, resolveEdgePressChargeFraction(-10L), 0.0001f)
        assertEquals(0f, resolveEdgePressChargeFraction(0L), 0.0001f)
        assertEquals(0.5f, resolveEdgePressChargeFraction(57L), 0.02f)
        assertEquals(1f, resolveEdgePressChargeFraction(115L), 0.0001f)
        assertEquals(1f, resolveEdgePressChargeFraction(300L), 0.0001f)

        // Spatial stage takeover constants & pure visual resolver
        assertEquals(0.972f, EDGE_ARC_STAGE_SCALE_MIN, 0.0001f)
        assertEquals(5.5f, EDGE_ARC_STAGE_BLUR_MAX_DP, 0.01f)
        assertEquals(0.24f, EDGE_ARC_STAGE_SCRIM_DAY_ALPHA, 0.001f)
        assertEquals(0.48f, EDGE_ARC_STAGE_SCRIM_NIGHT_ALPHA, 0.001f)
        assertEquals(160, EDGE_ARC_EXIT_DURATION_MS)
        assertEquals(1.18f, EDGE_ARC_TRIGGER_FLASH_SCALE, 0.001f)

        val restingStage = resolveEdgeArcStageVisualSpec(night = false, paper = false, progress = 0f)
        assertEquals(1f, restingStage.contentScale, 0.0001f)
        assertEquals(0f, restingStage.contentBlurDp, 0.0001f)
        assertFalse("Resting stage must not mount blur modifier", restingStage.shouldMountBlur)
        assertEquals(0f, restingStage.farScrimAlpha, 0.0001f)

        val dayActiveStage = resolveEdgeArcStageVisualSpec(night = false, paper = false, progress = 1f)
        assertEquals(0.972f, dayActiveStage.contentScale, 0.0001f)
        assertEquals(5.5f, dayActiveStage.contentBlurDp, 0.01f)
        assertTrue(dayActiveStage.shouldMountBlur)
        assertEquals(0.24f, dayActiveStage.farScrimAlpha, 0.001f)
        assertTrue("Near touched edge must stay lighter than far side", dayActiveStage.nearScrimAlpha < dayActiveStage.farScrimAlpha)
        assertEquals(160, dayActiveStage.exitDurationMs)

        val nightActiveStage = resolveEdgeArcStageVisualSpec(night = true, paper = true, progress = 1f)
        assertEquals(0.972f, nightActiveStage.contentScale, 0.0001f)
        assertEquals(0.48f, nightActiveStage.farScrimAlpha, 0.001f)
        assertTrue(nightActiveStage.nearScrimAlpha < nightActiveStage.farScrimAlpha)

        // Edge Caustic Bar + Elliptical Soft Wash geometry
        assertEquals(64f, EDGE_CAUSTIC_BAR_MIN_HEIGHT_DP, 0.01f)
        assertEquals(116f, EDGE_CAUSTIC_BAR_MAX_HEIGHT_DP, 0.01f)
        assertEquals(3f, EDGE_CAUSTIC_BAR_MIN_WIDTH_DP, 0.01f)
        assertEquals(5f, EDGE_CAUSTIC_BAR_MAX_WIDTH_DP, 0.01f)
        assertEquals(105f, EDGE_CAUSTIC_WASH_VERTICAL_RADIUS_DP, 0.01f)
        assertEquals(72f, EDGE_CAUSTIC_WASH_HORIZONTAL_RADIUS_DP, 0.01f)
        assertEquals(2f, EDGE_REPOSITION_TRACK_WIDTH_DP, 0.01f)
        assertEquals(0.22f, EDGE_REPOSITION_TRACK_ALPHA, 0.001f)

        // Static contract: zero drawArc / drawLine / legacy multi-slot arc menu / cross-side drag
        val dockSrc = edgeArcSourcePaths.joinToString("\n", transform = ::readSource)
        assertFalse("EdgeArcDock must purge cheap drawArc progress spinner", dockSrc.contains("drawArc("))
        assertFalse("EdgeArcDock must purge cheap drawLine tether sticks", dockSrc.contains("drawLine("))
        assertFalse("EdgeArcDock must not instantly vanish on release", dockSrc.contains("if (!state.active) return"))
        assertFalse("EdgeArcDock must purge legacy multi-slot arc layout", dockSrc.contains("resolveEdgeArcLayout("))
        assertFalse("EdgeArcDock must purge legacy Voronoi sector guessing", dockSrc.contains("resolveEdgeArcMagnetHit("))
        assertFalse("EdgeArcDock must purge cross-side drag flipping", dockSrc.contains("resolveOneHandSideSwitch("))
        assertTrue(dockSrc.contains("EDGE_ARC_EXIT_DURATION_MS"))
        assertTrue(dockSrc.contains("resolveEdgeInwardPullToHubState("))
        assertTrue(dockSrc.contains("resolveSameSideVerticalHandlePosition("))

        val archipelagoSrc = readSource("feature/map/ArchipelagoChatScreen.kt")
        val journalSrc = readSource("feature/journal/JournalChatScreen.kt")
        assertTrue(archipelagoSrc.contains("continuity.edgeArcStage"))
        assertTrue(archipelagoSrc.contains(".edgeArcStageBackdrop("))
        assertTrue(journalSrc.contains("continuity.edgeArcStage"))
        assertTrue(journalSrc.contains(".edgeArcStageBackdrop("))

        val handleSrc = readSource("core/designsystem/sidebar/SidebarHandle.kt")
        assertTrue(handleSrc.contains("override fun sharePointerInputWithSiblings(): Boolean = true"))
        val edgeHandleBody = handleSrc.substringAfter("internal fun EdgeArcHandle(").substringBefore("private enum class PreLongPressOutcome")
        assertFalse("EdgeArcHandle must not call down.consume() prematurely", edgeHandleBody.contains("down.consume()"))
        assertTrue(edgeHandleBody.contains("val earActive = pressing || overlayActive"))
        assertTrue(edgeHandleBody.contains("resolveEdgeHoldPullToHubState("))
        assertTrue(edgeHandleBody.contains("shouldCancelPreLongPressOnConsumed("))
        assertTrue(edgeHandleBody.contains("HapticFeedbackType.LongPress"))
        assertFalse("P-1JK single-axis lock removes mid-hold vertical escape", edgeHandleBody.contains("shouldTransitionHoldCueToVerticalSlide("))
        assertTrue(edgeHandleBody.contains("runSameSideVerticalHeightDrag("))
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

        // Static check: runSameSideVerticalHeightDrag never mutates side and always persists startPos.left
        val handleSrc = readSource("core/designsystem/sidebar/SidebarHandle.kt")
        val dragBody = handleSrc
            .substringAfter("private suspend fun AwaitPointerEventScope.runSameSideVerticalHeightDrag(")
            .substringBefore("private data class EdgeArcViewportBounds(")
        assertTrue(dragBody.contains("resolveSameSideVerticalHandlePosition("))
        assertTrue(dragBody.contains("SidebarPosition(left = startPos.left, height = livePos.height)"))
        assertFalse(dragBody.contains("!startPos.left"))
        assertFalse(dragBody.contains("resolveOneHandSideSwitch"))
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
    fun liquidGlassUsesNeutralFloatingGemAndPaperMaintainsZeroGlassProbeHits() {
        fun linearize(c: Float): Double =
            if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        fun luminance(c: Color): Double =
            0.2126 * linearize(c.red) + 0.7152 * linearize(c.green) + 0.0722 * linearize(c.blue)
        fun contrast(fg: Color, bg: Color): Double {
            val eff = if (fg.alpha < 0.999f) fg.compositeOver(bg) else fg
            val l1 = luminance(eff)
            val l2 = luminance(bg)
            return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
        }
        fun saturation(c: Color): Float {
            val hi = max(c.red, max(c.green, c.blue))
            val lo = min(c.red, min(c.green, c.blue))
            return if (hi <= 0.0001f) 0f else (hi - lo) / hi
        }

        assertEquals(GlassMaterialTier.FLOATING_GEM, resolveEdgeArcGlassTier())

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val spec = resolveEdgeArcGlassSpec(night = night, palette = palette)
                    assertEquals(GlassMaterialTier.FLOATING_GEM, spec.tier)
                    assertTrue(spec.activeBorderWidthDp in 0.5f..1.0f)
                    if (!night) {
                        assertTrue(spec.activeBorderColor.alpha <= 0.65f)
                        assertTrue(saturation(spec.surfaceCore) <= 0.05f && spec.surfaceCore.alpha in 0.72f..0.84f)
                    } else {
                        assertTrue(spec.activeBorderColor.alpha <= 0.50f)
                        assertTrue(spec.surfaceCore.red < 0.08f && spec.surfaceCore.green < 0.10f && spec.surfaceCore.alpha in 0.76f..0.88f)
                    }
                    val activeBg = sidebarContrastSurface(spec.activeFill, night).toArgb()
                    assertTrue(ContrastGuard.contrastRatio(spec.activeInk.toArgb(), activeBg) >= 4.5)
                    val inkMain = DreamColors.inkPrimary(night, palette)
                    for (bg in DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()) {
                        val resolved = spec.surfaceCore.compositeOver(bg)
                        assertTrue(contrast(inkMain.copy(alpha = 0.92f), resolved) >= 7.0)
                    }

                    val glassEar = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = false)
                    assertEquals(GlassMaterialTier.FLOATING_GEM, glassEar.glassTier)
                    assertEquals(resolveEdgeArcGlassCore(night = night, palette = palette), glassEar.surfaceCore)

                    val paperEar = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = true)
                    assertNull("Paper bookmark ear must not bind any GlassMaterialTier", paperEar.glassTier)
                    assertEquals(JournalPaper.note(night), paperEar.surfaceCore)
                    assertEquals(JournalPaper.noteEdge(night), paperEar.borderColor)

                    val glassCaustic = resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = false)
                    assertEquals(64f, glassCaustic.causticMinHeightDp, 0.01f)
                    assertEquals(116f, glassCaustic.causticMaxHeightDp, 0.01f)

                    val paperCaustic = resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = true)
                    assertEquals(JournalPaper.stamp(palette, night).red, paperCaustic.causticTopColor.red, 0.01f)
                    assertEquals(JournalPaper.stamp(palette, night).green, paperCaustic.causticTopColor.green, 0.01f)
                    assertEquals(JournalPaper.stamp(palette, night).blue, paperCaustic.causticTopColor.blue, 0.01f)
                }
            }
            assertTrue("Expected zero GlassProbe hits on pure spec & Paper paths, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        val dockSrc = edgeArcSourcePaths.joinToString("\n", transform = ::readSource)
        val handleSrc = readSource("core/designsystem/sidebar/SidebarHandle.kt")
        val captureSrc = readSource("feature/workbench/ideas/QuickIdeaCaptureCard.kt")
        val edgeSrc = readSource("feature/workbench/ideas/ProjectIdeasEdge.kt")
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")

        val paperPillBody = readSource("core/designsystem/sidebar/EdgeArcPaperPill.kt")
        assertFalse("PaperEdgeArcPill must stay glass-free", glassCall.containsMatchIn(paperPillBody))

        assertFalse("EdgeArcDock must not contain $forbiddenSkinToken", dockSrc.contains(forbiddenSkinToken))
        assertFalse("SidebarHandle must not contain $forbiddenSkinToken", handleSrc.contains(forbiddenSkinToken))
        assertFalse("ProjectIdeasEdge must not contain $forbiddenSkinToken", edgeSrc.contains(forbiddenSkinToken))
        assertFalse("QuickIdeaCaptureCard must not wrap in modal Dialog", captureSrc.contains("Dialog("))
        assertTrue("EdgeArcHandle must support pending draft bead", handleSrc.contains("hasPendingDraft: Boolean = false"))
        assertFalse("ProjectIdeasEdge must not mount IdeaDrawerContent", edgeSrc.contains("IdeaDrawerContent("))
        assertFalse("ProjectIdeasEdge must not mount NativeSidebar", edgeSrc.contains("NativeSidebar("))
        assertTrue("ProjectIdeasEdge must wire onOpenHub to ProjectHubSheet", edgeSrc.contains("onOpenHub("))
        assertFalse("QuickIdeaCaptureCard must not truncate scrim height mid-screen", captureSrc.contains("scrimHeight"))
        assertFalse("EdgeArcDock must not truncate scrim height mid-screen", dockSrc.contains("scrimHeight"))
    }
}
