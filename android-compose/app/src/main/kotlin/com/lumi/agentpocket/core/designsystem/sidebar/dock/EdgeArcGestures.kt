@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal const val EDGE_HANDLE_VISUAL_WIDTH_DP = 7.5f
internal const val EDGE_HANDLE_VISUAL_HEIGHT_DP = 54f
internal const val EDGE_HANDLE_ACTIVE_VISUAL_WIDTH_DP = 11f
internal const val EDGE_HANDLE_ACTIVE_VISUAL_HEIGHT_DP = 62f
internal const val EDGE_HANDLE_CORE_WIDTH_DP = 2f
internal const val EDGE_HANDLE_CORE_HEIGHT_DP = 18f
internal const val EDGE_HANDLE_ACTIVE_CORE_HEIGHT_DP = 24f
internal const val EDGE_HANDLE_HIT_WIDTH_DP = 64f
internal const val EDGE_HANDLE_CAPTURE_OPEN_HIT_WIDTH_DP = 22f
internal const val EDGE_HANDLE_HIT_HEIGHT_DP = 132f
internal const val EDGE_HANDLE_TAP_CORE_WIDTH_DP = 36f
internal const val EDGE_HANDLE_TAP_CORE_HEIGHT_DP = 76f
internal const val EDGE_HANDLE_DRAFT_BEAD_SIZE_DP = 4.5f

// P-1JK Orthogonal Single-Axis Handle thresholds (far-from-thumb Hub pill + armed-on-hold)
internal const val EDGE_ARC_LONG_PRESS_MS = 115L
internal const val EDGE_ARC_PRESS_VISUAL_DELAY_MS = 0L
internal const val EDGE_HANDLE_VERTICAL_SLIDE_THRESHOLD_DP = 12f
internal const val EDGE_HANDLE_INWARD_PULL_THRESHOLD_DP = 14f
internal const val EDGE_INWARD_HUB_ARM_DP = 52f
internal const val EDGE_INWARD_HUB_DISARM_DP = 38f
internal const val EDGE_HOLD_OUTWARD_CANCEL_DP = -10f
internal const val EDGE_HOLD_VERTICAL_CANCEL_DP = 56f
internal const val EDGE_HOLD_DUAL_VERTICAL_CANCEL_DP = 96f
internal const val EDGE_HOLD_TRIPLE_VERTICAL_CANCEL_DP = 136f
internal const val EDGE_HOLD_QUAD_VERTICAL_CANCEL_DP = 176f
internal const val EDGE_HOLD_REARM_INWARD_DP = 24f
internal const val EDGE_INWARD_HUB_ARMED_SCALE = 1.08f
internal const val EDGE_INWARD_HUB_PILL_WIDTH_DP = 104f
internal const val EDGE_INWARD_HUB_PILL_HEIGHT_DP = 44f
internal const val EDGE_INWARD_HUB_REST_GAP_DP = 88f
internal const val EDGE_INWARD_HUB_GLIDE_TRAVEL_DP = 38f
internal const val EDGE_DUAL_PILL_VERTICAL_OFFSET_DP = 32f
internal const val EDGE_TRIPLE_PILL_VERTICAL_OFFSET_DP = 56f
internal const val EDGE_QUAD_PILL_VERTICAL_STEP_DP = 54f
internal const val EDGE_DUAL_HYSTERESIS_DP = 8f
internal const val EDGE_TRIPLE_OUTER_ENTER_DP = 24f
internal const val EDGE_TRIPLE_MIDDLE_ENTER_DP = 16f
internal const val EDGE_QUAD_OUTER_ENTER_DP = 50f
internal const val EDGE_QUAD_INNER_RETURN_DP = 38f
internal const val EDGE_QUAD_CENTER_HYSTERESIS_DP = 6f
internal const val EDGE_HANDLE_GOAL_FLOW_DURATION_MS = 4200
internal const val EDGE_HANDLE_GOAL_FLOW_STATIC_DEG = 45f

internal const val EDGE_HUB_PULL_LABEL = "进中枢"

internal enum class EdgeArcExitReason {
    NONE,
    CANCELLED,
    TRIGGERED,
    OPENED_PANEL,
}

internal enum class EdgeArcStage { RESTING, ENGAGED, PANEL_HANDOFF }

internal enum class EdgeArcDualTarget {
    NONE,
    VIEW_GOAL,
    VIEW_SCHEDULED_TASKS,
    VIEW_DOCS,
    OPEN_HUB,
}

/**
 * Pure ordered list of peer edge-arc pill slots from top to bottom:
 * - Non-chat (`dualEntriesAvailable = false`): `[OPEN_HUB]`
 * - 2-slot chat (`scheduled = false, docs = false`): `[VIEW_GOAL, OPEN_HUB]`
 * - 3-slot chat (`scheduled = false, docs = true`): `[VIEW_GOAL, VIEW_DOCS, OPEN_HUB]`
 * - 3-slot legacy scheduled chat (`scheduled = true, docs = false`): `[VIEW_GOAL, VIEW_SCHEDULED_TASKS, OPEN_HUB]`
 * - 4-slot chat (`scheduled = true, docs = true`): `[VIEW_GOAL, VIEW_SCHEDULED_TASKS, VIEW_DOCS, OPEN_HUB]`
 */
internal fun resolveEdgeArcSlots(
    dualEntriesAvailable: Boolean,
    scheduledTasksAvailable: Boolean = false,
    docsAvailable: Boolean = false,
): List<EdgeArcDualTarget> {
    if (!dualEntriesAvailable) return listOf(EdgeArcDualTarget.OPEN_HUB)
    return buildList(4) {
        add(EdgeArcDualTarget.VIEW_GOAL)
        if (scheduledTasksAvailable) add(EdgeArcDualTarget.VIEW_SCHEDULED_TASKS)
        if (docsAvailable) add(EdgeArcDualTarget.VIEW_DOCS)
        add(EdgeArcDualTarget.OPEN_HUB)
    }
}

internal fun resolveEdgeHoldVerticalCancelDp(slotCount: Int): Float = when {
    slotCount >= 4 -> EDGE_HOLD_QUAD_VERTICAL_CANCEL_DP
    slotCount == 3 -> EDGE_HOLD_TRIPLE_VERTICAL_CANCEL_DP
    slotCount == 2 -> EDGE_HOLD_DUAL_VERTICAL_CANCEL_DP
    else -> EDGE_HOLD_VERTICAL_CANCEL_DP
}

/**
 * Pure deterministic vertical arc target classifier for 1/2/3/4 ordered peer edge entries:
 * - 1-slot: preserves single-entry Hub behavior (`OPEN_HUB` when armed, `NONE` otherwise).
 * - 2-slot (`[VIEW_GOAL, OPEN_HUB]`): preserves exact 2-slot Goal/Hub behavior with `8dp` hysteresis.
 * - 3-slot (`[upper, middle, lower]`): upper `<= -24dp`, middle `-16..+16dp`, lower `>= +24dp`,
 *   with `(-24..-16)` and `(+16..+24)` hysteresis bands preserving outer selection.
 * - 4-slot (`[VIEW_GOAL, VIEW_SCHEDULED_TASKS, VIEW_DOCS, OPEN_HUB]`): outer thresholds at `±50dp`
 *   (return at `±38dp`) and center hysteresis `±6dp` between the two middle slots.
 */
internal fun classifyEdgeArcDualTarget(
    goalModeActive: Boolean,
    armed: Boolean,
    dyDp: Float,
    previouslySelected: EdgeArcDualTarget = EdgeArcDualTarget.NONE,
    dualEntriesAvailable: Boolean = true,
    scheduledTasksAvailable: Boolean = false,
    docsAvailable: Boolean = false,
): EdgeArcDualTarget {
    if (!armed) return EdgeArcDualTarget.NONE
    val slots = resolveEdgeArcSlots(
        dualEntriesAvailable = dualEntriesAvailable,
        scheduledTasksAvailable = scheduledTasksAvailable,
        docsAvailable = docsAvailable,
    )
    return when (slots.size) {
        1 -> slots[0]
        2 -> {
            val upper = slots[0]
            val lower = slots[1]
            val hysteresis = EDGE_DUAL_HYSTERESIS_DP
            when {
                dyDp <= -hysteresis -> upper
                dyDp >= hysteresis -> lower
                previouslySelected == upper || previouslySelected == lower -> previouslySelected
                goalModeActive -> if (dyDp <= 0f) upper else lower
                else -> if (dyDp < 0f) upper else lower
            }
        }
        3 -> {
            val upper = slots[0]
            val middle = slots[1]
            val lower = slots[2]
            when {
                dyDp <= -EDGE_TRIPLE_OUTER_ENTER_DP -> upper
                dyDp >= EDGE_TRIPLE_OUTER_ENTER_DP -> lower
                abs(dyDp) <= EDGE_TRIPLE_MIDDLE_ENTER_DP -> middle
                dyDp < 0f && previouslySelected == upper -> upper
                dyDp > 0f && previouslySelected == lower -> lower
                else -> middle
            }
        }
        else -> {
            val top = slots[0]
            val upperMid = slots[1]
            val lowerMid = slots[2]
            val bottom = slots[3]
            when {
                dyDp <= -EDGE_QUAD_OUTER_ENTER_DP -> top
                dyDp >= EDGE_QUAD_OUTER_ENTER_DP -> bottom
                dyDp < -EDGE_QUAD_INNER_RETURN_DP -> if (previouslySelected == top) top else upperMid
                dyDp > EDGE_QUAD_INNER_RETURN_DP -> if (previouslySelected == bottom) bottom else lowerMid
                dyDp <= -EDGE_QUAD_CENTER_HYSTERESIS_DP -> upperMid
                dyDp >= EDGE_QUAD_CENTER_HYSTERESIS_DP -> lowerMid
                previouslySelected == upperMid || previouslySelected == lowerMid -> previouslySelected
                goalModeActive -> if (dyDp <= 0f) upperMid else lowerMid
                else -> if (dyDp < 0f) upperMid else lowerMid
            }
        }
    }
}


internal enum class EdgeHandlePreMenuGesture {
    PENDING,
    INWARD_PULL_HUB,
    VERTICAL_SLIDE,
}

internal data class EdgeInwardPullToHubState(
    val armed: Boolean,
    val progress: Float,
)

/**
 * Pure JVM-testable Pull-to-Hub state resolver with 14dp anti-jitter hysteresis (P-1JF):
 * - Arms when inward horizontal displacement reaches [EDGE_INWARD_HUB_ARM_DP] (`52dp`).
 * - Stays armed down to [EDGE_INWARD_HUB_DISARM_DP] (`38dp`), disarming cleanly below `38dp`.
 * - Reports normalized glide progress in `0f..1f`.
 */
internal fun resolveEdgeInwardPullToHubState(
    inwardDxDp: Float,
    previouslyArmed: Boolean,
): EdgeInwardPullToHubState {
    val clampedDx = inwardDxDp.coerceAtLeast(0f)
    val armed = if (previouslyArmed) {
        clampedDx >= EDGE_INWARD_HUB_DISARM_DP
    } else {
        clampedDx >= EDGE_INWARD_HUB_ARM_DP
    }
    val progress = (clampedDx / EDGE_INWARD_HUB_ARM_DP).coerceIn(0f, 1f)
    return EdgeInwardPullToHubState(
        armed = armed,
        progress = progress,
    )
}

/**
 * Pure JVM-testable unified Pull-to-Hub / Stationary-Hold state resolver (P-1JK):
 * - When [startedFromHold] is `false` (0ms horizontal inward pull): preserves exact `52dp` arm /
 *   `38dp` disarm hysteresis via [resolveEdgeInwardPullToHubState].
 * - When [startedFromHold] is `true` (stationary long-press): starts immediately ARMED
 *   (`armed = true, progress = 1f`) so releasing straight after hold opens Hub immediately.
 *   Sliding outward toward the screen edge (`inwardDxDp <= -10dp`) OR sliding far away vertically
 *   (`absDyDp >= 56dp`) cleanly disarms (`armed = false`) to cancel before lifting; once disarmed,
 *   sliding back inward (`inwardDxDp >= 24dp` while `absDyDp < 56dp`) re-arms.
 */
internal fun resolveEdgeHoldPullToHubState(
    inwardDxDp: Float,
    absDyDp: Float,
    previouslyArmed: Boolean,
    startedFromHold: Boolean,
    verticalCancelDp: Float = EDGE_HOLD_VERTICAL_CANCEL_DP,
): EdgeInwardPullToHubState {
    if (!startedFromHold) {
        return resolveEdgeInwardPullToHubState(
            inwardDxDp = inwardDxDp,
            previouslyArmed = previouslyArmed,
        )
    }
    val outwardCancel = inwardDxDp <= EDGE_HOLD_OUTWARD_CANCEL_DP
    val verticalCancel = absDyDp >= verticalCancelDp
    val armed = when {
        outwardCancel || verticalCancel -> false
        previouslyArmed -> true
        else -> inwardDxDp >= EDGE_HOLD_REARM_INWARD_DP
    }
    val progress = when {
        armed -> 1f
        outwardCancel || verticalCancel -> 0f
        else -> (inwardDxDp / EDGE_HOLD_REARM_INWARD_DP).coerceIn(0f, 1f)
    }
    return EdgeInwardPullToHubState(
        armed = armed,
        progress = progress,
    )
}

/**
 * Pure pre-long-press cancellation guard (P-1JK):
 * A stationary finger press on the edge handle (`distancePx < touchSlopPx`) stays alive even if an
 * underlying sibling layer marks `isConsumed`; only cancel once the pointer actually drags past
 * `touchSlopPx` while consumed by an underlying scroll/gesture layer.
 */
internal fun shouldCancelPreLongPressOnConsumed(
    distancePx: Float,
    touchSlopPx: Float,
    isConsumed: Boolean,
): Boolean = isConsumed && distancePx >= touchSlopPx


internal data class EdgeArcOverlayState(
    val active: Boolean = false,
    val leftSide: Boolean = false,
    val anchorY: Float = 0f,
    val pullProgress: Float = 0f,
    val pullArmed: Boolean = false,
    val verticalSliding: Boolean = false,
    val pressing: Boolean = false,
    val pressStartedAtMs: Long = 0L,
    val exitReason: EdgeArcExitReason = EdgeArcExitReason.NONE,
    val transitionSeq: Long = 0L,
    val dualEntriesAvailable: Boolean = false,
    val goalModeActive: Boolean = false,
    val scheduledTaskSummary: ScheduleCountSummary = ScheduleCountSummary.EMPTY,
    val docsAvailable: Boolean = false,
    val selectedDualTarget: EdgeArcDualTarget = EdgeArcDualTarget.NONE,
) {
    val isEngaged: Boolean get() = pressing || active || verticalSliding
    val stage: EdgeArcStage get() = when {
        exitReason == EdgeArcExitReason.OPENED_PANEL -> EdgeArcStage.PANEL_HANDOFF
        active -> EdgeArcStage.ENGAGED
        else -> EdgeArcStage.RESTING
    }
}

/**
 * Pure normalized press-charge progress in `[0f, 1f]` between [EDGE_ARC_PRESS_VISUAL_DELAY_MS] (0ms)
 * and [EDGE_ARC_LONG_PRESS_MS] (115ms).
 */
internal fun resolveEdgePressChargeFraction(elapsedMs: Long): Float {
    if (elapsedMs <= EDGE_ARC_PRESS_VISUAL_DELAY_MS) return 0f
    val chargeSpanMs = (EDGE_ARC_LONG_PRESS_MS - EDGE_ARC_PRESS_VISUAL_DELAY_MS).coerceAtLeast(1L)
    return ((elapsedMs - EDGE_ARC_PRESS_VISUAL_DELAY_MS).toFloat() / chargeSpanMs.toFloat()).coerceIn(0f, 1f)
}


/**
 * Layered tap-core classifier for the P14 edge handle:
 * Outer hit band is a generous `64 x 132.dp` for forgiving hold, inward pull, and vertical slide,
 * while quick-tap ("记灵感") fires strictly inside the tight `36 x 76.dp` inner core flush against
 * the handle's screen edge and vertically centered on the ear tab.
 */
internal fun isWithinEdgeHandleTapCore(
    touchX: Float,
    touchY: Float,
    leftSide: Boolean,
    hitWidthPx: Float,
    hitHeightPx: Float,
    density: Float = hitWidthPx / EDGE_HANDLE_HIT_WIDTH_DP,
): Boolean {
    if (hitWidthPx <= 0f || hitHeightPx <= 0f || density <= 0f) return false
    val coreWidthPx = (EDGE_HANDLE_TAP_CORE_WIDTH_DP * density).coerceAtMost(hitWidthPx)
    val coreHalfHeightPx = ((EDGE_HANDLE_TAP_CORE_HEIGHT_DP * density) * 0.5f).coerceAtMost(hitHeightPx * 0.5f)
    val distFromEdge = if (leftSide) touchX else (hitWidthPx - touchX)
    val dyFromCenter = abs(touchY - hitHeightPx * 0.5f)
    return distFromEdge in 0f..coreWidthPx && dyFromCenter <= coreHalfHeightPx
}

/**
 * Pure inward horizontal pull classifier for `0ms` Pull-to-Hub (`进中枢`, P-1JF):
 * Fires when inward horizontal displacement reaches `>= 14.dp` and dominates or equals vertical travel
 * (`inwardDx >= abs(deltaY)`). Strictly orthogonal to [isEdgeHandleVerticalHeightSlide].
 */
internal fun isEdgeHandleInwardHubPull(
    leftSide: Boolean,
    deltaX: Float,
    deltaY: Float,
    density: Float,
): Boolean {
    val safeDensity = density.coerceAtLeast(0.5f)
    val inwardDx = if (leftSide) deltaX else -deltaX
    val thresholdPx = EDGE_HANDLE_INWARD_PULL_THRESHOLD_DP * safeDensity
    return inwardDx >= thresholdPx && inwardDx >= abs(deltaY)
}

/**
 * Pure vertical slide classifier for `0ms` same-side vertical height adjustment (P-1JF):
 * Fires when vertical displacement reaches `>= 12.dp` and strictly dominates inward horizontal travel
 * (`abs(deltaY) > inwardDx`). Strictly orthogonal to [isEdgeHandleInwardHubPull].
 */
internal fun isEdgeHandleVerticalHeightSlide(
    leftSide: Boolean,
    deltaX: Float,
    deltaY: Float,
    density: Float,
): Boolean {
    val safeDensity = density.coerceAtLeast(0.5f)
    val inwardDx = if (leftSide) deltaX else -deltaX
    val verticalThresholdPx = EDGE_HANDLE_VERTICAL_SLIDE_THRESHOLD_DP * safeDensity
    return abs(deltaY) >= verticalThresholdPx && abs(deltaY) > inwardDx
}

/**
 * Unified orthogonal pre-action drag classifier deciding between `0ms` inward Pull-to-Hub
 * and `0ms` same-side vertical height adjustment before the `115ms` stationary hold completes.
 */
internal fun classifyEdgeHandlePreMenuDrag(
    leftSide: Boolean,
    deltaX: Float,
    deltaY: Float,
    density: Float,
): EdgeHandlePreMenuGesture = when {
    isEdgeHandleInwardHubPull(leftSide, deltaX, deltaY, density) -> EdgeHandlePreMenuGesture.INWARD_PULL_HUB
    isEdgeHandleVerticalHeightSlide(leftSide, deltaX, deltaY, density) -> EdgeHandlePreMenuGesture.VERTICAL_SLIDE
    else -> EdgeHandlePreMenuGesture.PENDING
}
