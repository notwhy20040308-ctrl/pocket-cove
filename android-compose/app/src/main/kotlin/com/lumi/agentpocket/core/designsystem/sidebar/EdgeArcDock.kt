package com.lumi.agentpocket

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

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
internal const val EDGE_HOLD_REARM_INWARD_DP = 24f
internal const val EDGE_INWARD_HUB_ARMED_SCALE = 1.08f
internal const val EDGE_INWARD_HUB_PILL_WIDTH_DP = 104f
internal const val EDGE_INWARD_HUB_PILL_HEIGHT_DP = 44f
internal const val EDGE_INWARD_HUB_REST_GAP_DP = 88f
internal const val EDGE_INWARD_HUB_GLIDE_TRAVEL_DP = 38f
internal const val EDGE_DUAL_PILL_VERTICAL_OFFSET_DP = 32f
internal const val EDGE_DUAL_HYSTERESIS_DP = 8f
internal const val EDGE_HANDLE_GOAL_FLOW_DURATION_MS = 4200
internal const val EDGE_HANDLE_GOAL_FLOW_STATIC_DEG = 45f

// Calm 6.8s Liquid Glass aurora drift (Paper stays strictly 0 neon & 0 GlassProbe)
internal const val EDGE_NEON_FLOW_DURATION_MS = 6800
internal const val EDGE_NEON_STATIC_PHASE = 0.18f

// Spatial Stage Takeover & Continuous Optics constants
internal const val EDGE_ARC_STAGE_SCALE_MIN = 0.972f
internal const val EDGE_ARC_STAGE_BLUR_MAX_DP = 5.5f
internal const val EDGE_ARC_STAGE_BLUR_MIN_PROGRESS = 0.01f
internal const val EDGE_ARC_STAGE_SCRIM_DAY_ALPHA = 0.24f
internal const val EDGE_ARC_STAGE_SCRIM_NIGHT_ALPHA = 0.48f
internal const val EDGE_ARC_STAGE_NEAR_EDGE_DAY_ALPHA = 0.04f
internal const val EDGE_ARC_STAGE_NEAR_EDGE_NIGHT_ALPHA = 0.10f
internal const val EDGE_ARC_EXIT_DURATION_MS = 160
internal const val EDGE_ARC_TRIGGER_FLASH_SCALE = 1.18f
internal const val EDGE_ARC_SAFE_MARGIN_DP = 10f

internal const val EDGE_CAUSTIC_BAR_MIN_HEIGHT_DP = 64f
internal const val EDGE_CAUSTIC_BAR_MAX_HEIGHT_DP = 116f
internal const val EDGE_CAUSTIC_BAR_MIN_WIDTH_DP = 3f
internal const val EDGE_CAUSTIC_BAR_MAX_WIDTH_DP = 5f
internal const val EDGE_CAUSTIC_WASH_VERTICAL_RADIUS_DP = 105f
internal const val EDGE_CAUSTIC_WASH_HORIZONTAL_RADIUS_DP = 72f
internal const val EDGE_REPOSITION_TRACK_WIDTH_DP = 2f
internal const val EDGE_REPOSITION_TRACK_ALPHA = 0.22f

internal const val EDGE_ARC_ACTIVE_RIM_WIDTH_DP = 0.85f
internal const val EDGE_ARC_ACTIVE_RIM_DAY_ALPHA = 0.56f
internal const val EDGE_ARC_ACTIVE_RIM_NIGHT_ALPHA = 0.44f

internal const val EDGE_HUB_PULL_LABEL = "进中枢"

internal enum class EdgeArcExitReason {
    NONE,
    CANCELLED,
    TRIGGERED,
}

internal enum class EdgeArcDualTarget {
    NONE,
    VIEW_GOAL,
    OPEN_HUB,
}

/**
 * Pure deterministic upper/lower arc target classifier for the peer Goal/Hub edge entries (P-1Q1 / P-1QC):
 * - When [dualEntriesAvailable] is false, preserves single-entry Hub behavior (OPEN_HUB when armed, NONE otherwise).
 * - When [dualEntriesAvailable] is true (always on in chat sessions regardless of [goalModeActive]):
 *   - Upper slot (`dyDp <= -8dp`): [EdgeArcDualTarget.VIEW_GOAL]
 *   - Lower slot (`dyDp >= +8dp`): [EdgeArcDualTarget.OPEN_HUB]
 *   - Hysteresis deadband (`±8dp`) prevents jitter when sliding thumb between the two peer slots.
 *   - Neutral resting hold (`dyDp == 0dp`): defaults to [EdgeArcDualTarget.VIEW_GOAL] when [goalModeActive] is true,
 *     and [EdgeArcDualTarget.OPEN_HUB] when [goalModeActive] is false to preserve quick hold-to-Hub muscle memory.
 */
internal fun classifyEdgeArcDualTarget(
    goalModeActive: Boolean,
    armed: Boolean,
    dyDp: Float,
    previouslySelected: EdgeArcDualTarget = EdgeArcDualTarget.NONE,
    dualEntriesAvailable: Boolean = true,
): EdgeArcDualTarget {
    if (!armed) return EdgeArcDualTarget.NONE
    if (!dualEntriesAvailable) return EdgeArcDualTarget.OPEN_HUB
    val hysteresis = EDGE_DUAL_HYSTERESIS_DP
    return when {
        dyDp <= -hysteresis -> EdgeArcDualTarget.VIEW_GOAL
        dyDp >= hysteresis -> EdgeArcDualTarget.OPEN_HUB
        previouslySelected == EdgeArcDualTarget.VIEW_GOAL || previouslySelected == EdgeArcDualTarget.OPEN_HUB -> previouslySelected
        goalModeActive -> if (dyDp <= 0f) EdgeArcDualTarget.VIEW_GOAL else EdgeArcDualTarget.OPEN_HUB
        else -> if (dyDp < 0f) EdgeArcDualTarget.VIEW_GOAL else EdgeArcDualTarget.OPEN_HUB
    }
}

internal data class EdgeArcGoalPillVisualSpec(
    val paper: Boolean,
    val goalModeActive: Boolean,
    val armed: Boolean,
    val useActiveGoalAccent: Boolean,
    val surfaceFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float,
    val iconColor: Color,
    val labelColor: Color,
    val haloPrimaryColor: Color,
    val haloSecondaryColor: Color,
)

/**
 * Pure dual-skin visual token resolver for the peer "View Goal" arc pill (P-1QC):
 * - When [goalModeActive] is true: highlights with warm amber (Archipelago) / vermilion seal (Paper).
 * - When [goalModeActive] is false: restrained neutral glass (Archipelago) / warm ink-on-paper border (Paper),
 *   equal in tier with Hub while clearly distinct from the active Goal treatment.
 * - Strictly 0 [GlassProbe] hits in Paper Journal mode.
 */
internal fun resolveEdgeArcGoalPillVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    goalModeActive: Boolean,
    armed: Boolean,
    neonSpec: EdgeNeonSpectrumSpec = resolveEdgeNeonSpectrumSpec(night = night, paper = paper, palette = palette),
): EdgeArcGoalPillVisualSpec {
    if (paper) {
        val ink = JournalPaper.ink(night)
        val inkMuted = JournalPaper.inkMuted(night)
        val onSeal = JournalPaper.onSeal(night)
        val noteBg = JournalPaper.note(night)
        val activeTone = if (goalModeActive) JournalPaper.margin(night) else JournalPaper.stamp(palette, night)
        return if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = goalModeActive,
                armed = true,
                useActiveGoalAccent = goalModeActive,
                surfaceFill = activeTone,
                borderColor = lerp(activeTone, onSeal, 0.36f).copy(alpha = 0.84f),
                borderWidthDp = 1.1f,
                iconColor = onSeal,
                labelColor = onSeal,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = goalModeActive,
                armed = false,
                useActiveGoalAccent = goalModeActive,
                surfaceFill = noteBg,
                borderColor = if (goalModeActive) {
                    JournalPaper.margin(night).copy(alpha = if (night) 0.66f else 0.58f)
                } else {
                    JournalPaper.noteEdge(night)
                },
                borderWidthDp = 1.0f,
                iconColor = if (goalModeActive) JournalPaper.margin(night) else inkMuted,
                labelColor = ink,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    }
    val spec = resolveEdgeArcGlassSpec(night = night, palette = palette)
    val inkMain = DreamColors.inkPrimary(night, palette)
    val goalAmber = if (night) Color(0xFFFFC46B) else Color(0xFFD97B1E)
    val amberInk = if (night) Color(0xFF1A1205) else Color.White
    return if (goalModeActive) {
        if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = true,
                armed = true,
                useActiveGoalAccent = true,
                surfaceFill = goalAmber.copy(alpha = if (night) 0.90f else 0.92f),
                borderColor = spec.activeBorderColor,
                borderWidthDp = spec.activeBorderWidthDp,
                iconColor = amberInk,
                labelColor = amberInk,
                haloPrimaryColor = goalAmber,
                haloSecondaryColor = goalAmber.copy(alpha = 0.7f),
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = true,
                armed = false,
                useActiveGoalAccent = true,
                surfaceFill = spec.surfaceCore,
                borderColor = goalAmber.copy(alpha = if (night) 0.50f else 0.42f),
                borderWidthDp = 0.9f,
                iconColor = goalAmber,
                labelColor = inkMain.copy(alpha = 0.94f),
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    } else {
        if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = false,
                armed = true,
                useActiveGoalAccent = false,
                surfaceFill = spec.activeFill,
                borderColor = spec.activeBorderColor,
                borderWidthDp = spec.activeBorderWidthDp,
                iconColor = spec.activeInk,
                labelColor = spec.activeInk,
                haloPrimaryColor = neonSpec.primaryColor,
                haloSecondaryColor = neonSpec.secondaryColor,
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = false,
                armed = false,
                useActiveGoalAccent = false,
                surfaceFill = spec.surfaceCore,
                borderColor = if (night) Color.White.copy(alpha = 0.18f) else inkMain.copy(alpha = 0.14f),
                borderWidthDp = 0.75f,
                iconColor = inkMain.copy(alpha = if (night) 0.78f else 0.70f),
                labelColor = inkMain.copy(alpha = 0.88f),
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    }
}

internal data class EdgeHandleGoalPerimeterSpec(
    val paper: Boolean,
    val sweepColors: List<Color>,
    val staticBorderColor: Color,
    val outerAmbientGlowColor: Color,
    val strokeWidthDp: Float,
)

/**
 * Pure dual-skin token resolver for the P-1Q1 flowing peripheral Goal rim on the edge handle:
 * - Liquid Glass: rotating warm amber-gold sweep gradient + subtle peripheral ambient aura (zero center dot).
 * - Paper Journal: flowing vermilion [JournalPaper.margin] ink perimeter stroke, strictly 0 neon halo / 0 GlassProbe.
 */
internal fun resolveEdgeHandleGoalPerimeterSpec(
    paper: Boolean,
    night: Boolean,
): EdgeHandleGoalPerimeterSpec {
    if (paper) {
        val seal = JournalPaper.margin(night)
        return EdgeHandleGoalPerimeterSpec(
            paper = true,
            sweepColors = listOf(
                seal.copy(alpha = 0.20f),
                seal.copy(alpha = 0.56f),
                seal.copy(alpha = 0.96f),
                seal.copy(alpha = 0.44f),
                seal.copy(alpha = 0.20f),
            ),
            staticBorderColor = seal.copy(alpha = if (night) 0.78f else 0.72f),
            outerAmbientGlowColor = Color.Transparent,
            strokeWidthDp = 1.4f,
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val crest = if (night) Color(0xFFFFF1D6) else Color(0xFFFFE0A3)
    return EdgeHandleGoalPerimeterSpec(
        paper = false,
        sweepColors = listOf(
            amber.copy(alpha = 0.12f),
            amber.copy(alpha = 0.42f),
            crest.copy(alpha = 0.96f),
            amber.copy(alpha = 0.88f),
            amber.copy(alpha = 0.24f),
            amber.copy(alpha = 0.12f),
        ),
        staticBorderColor = amber.copy(alpha = if (night) 0.62f else 0.50f),
        outerAmbientGlowColor = amber.copy(alpha = if (night) 0.24f else 0.16f),
        strokeWidthDp = 1.5f,
    )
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

internal data class EdgeHubPullPillLayout(
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
) {
    val left: Float get() = centerX - width / 2f
    val top: Float get() = centerY - height / 2f
    val right: Float get() = centerX + width / 2f
    val bottom: Float get() = centerY + height / 2f
}

/**
 * Pure deterministic layout for the single focused 「进中枢」 capsule pill gliding smoothly inward
 * beside the P14 handle (P-1JF). Strictly clamps inside horizontal and vertical safe bounds.
 */
internal fun resolveEdgeHubPullPillLayout(
    leftSide: Boolean,
    anchorY: Float,
    pullProgress: Float,
    viewportWidth: Float,
    safeTop: Float,
    safeBottom: Float,
    density: Float,
): EdgeHubPullPillLayout {
    val safeDensity = density.coerceAtLeast(0.5f)
    val margin = EDGE_ARC_SAFE_MARGIN_DP * safeDensity
    val pillW = (EDGE_INWARD_HUB_PILL_WIDTH_DP * safeDensity)
        .coerceAtMost((viewportWidth - margin * 2f).coerceAtLeast(1f))
    val pillH = EDGE_INWARD_HUB_PILL_HEIGHT_DP * safeDensity
    val clampedProgress = pullProgress.coerceIn(0f, 1f)
    val edgeGapPx = (EDGE_INWARD_HUB_REST_GAP_DP + EDGE_INWARD_HUB_GLIDE_TRAVEL_DP * clampedProgress) * safeDensity

    val rawCenterX = if (leftSide) {
        edgeGapPx + pillW / 2f
    } else {
        viewportWidth - edgeGapPx - pillW / 2f
    }
    val minCenterX = margin + pillW / 2f
    val maxCenterX = (viewportWidth - margin - pillW / 2f).coerceAtLeast(minCenterX)
    val centerX = rawCenterX.coerceIn(minCenterX, maxCenterX)

    val minCenterY = safeTop + margin + pillH / 2f
    val maxCenterY = (safeBottom - margin - pillH / 2f).coerceAtLeast(minCenterY)
    val centerY = anchorY.coerceIn(minCenterY, maxCenterY)

    return EdgeHubPullPillLayout(
        centerX = centerX,
        centerY = centerY,
        width = pillW,
        height = pillH,
    )
}

/**
 * Pure deterministic layout for the two peer Goal/Hub edge-arc pills when [goalModeActive] is true (P-1Q1):
 * returns `(upperViewGoalPill, lowerOpenHubPill)` clamped cleanly inside safe viewport bounds with zero overlap.
 */
internal fun resolveEdgeDualPillLayouts(
    leftSide: Boolean,
    anchorY: Float,
    pullProgress: Float,
    viewportWidth: Float,
    safeTop: Float,
    safeBottom: Float,
    density: Float,
): Pair<EdgeHubPullPillLayout, EdgeHubPullPillLayout> {
    val safeDensity = density.coerceAtLeast(0.5f)
    val base = resolveEdgeHubPullPillLayout(
        leftSide = leftSide,
        anchorY = anchorY,
        pullProgress = pullProgress,
        viewportWidth = viewportWidth,
        safeTop = safeTop,
        safeBottom = safeBottom,
        density = safeDensity,
    )
    val margin = EDGE_ARC_SAFE_MARGIN_DP * safeDensity
    val offsetPx = EDGE_DUAL_PILL_VERTICAL_OFFSET_DP * safeDensity
    val minSeparationPx = base.height + 10f * safeDensity
    val minCenterY = safeTop + margin + base.height / 2f
    val maxCenterY = (safeBottom - margin - base.height / 2f).coerceAtLeast(minCenterY)
    val clampedCenter = anchorY.coerceIn(
        (minCenterY + offsetPx).coerceAtMost(maxCenterY),
        (maxCenterY - offsetPx).coerceAtLeast(minCenterY)
    )
    val upperY = (clampedCenter - offsetPx).coerceIn(minCenterY, maxCenterY)
    val lowerY = maxOf(clampedCenter + offsetPx, upperY + minSeparationPx).coerceIn(minCenterY, maxCenterY)
    val adjustedUpperY = if (lowerY - upperY < minSeparationPx) {
        (lowerY - minSeparationPx).coerceAtLeast(minCenterY)
    } else {
        upperY
    }
    return base.copy(centerY = adjustedUpperY) to base.copy(centerY = lowerY)
}

/**
 * Pure same-side vertical height resolver for P14 vertical handle sliding (P-1JF).
 * Structurally locks `left = startLeft` so vertical/edge sliding can NEVER flip the handle
 * to the opposite edge regardless of horizontal drift.
 */
internal fun resolveSameSideVerticalHandlePosition(
    startLeft: Boolean,
    pointerY: Float,
    trackTop: Float,
    trackTravel: Float,
    handleHitHeight: Float,
): SidebarPosition {
    val centerOffset = pointerY - trackTop - handleHitHeight / 2f
    val fraction = if (trackTravel > 0.5f) (centerOffset / trackTravel).coerceIn(0f, 1f) else 0.5f
    return SidebarPosition(left = startLeft, height = fraction)
}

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
    val selectedDualTarget: EdgeArcDualTarget = EdgeArcDualTarget.NONE,
) {
    val isEngaged: Boolean get() = pressing || active || verticalSliding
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

internal data class EdgeNeonSpectrumSpec(
    val enabled: Boolean,
    val stops: List<Color>,
    val primaryColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val glowAlpha: Float,
    val ringStrokeWidthDp: Float,
    val cycleDurationMs: Int = EDGE_NEON_FLOW_DURATION_MS,
)

/**
 * Pure cyclic phase helper in `[0f, 1f)` for the Liquid Glass flowing neon iridescence.
 * Freezes cleanly at [EDGE_NEON_STATIC_PHASE] when [reduceMotion] is enabled.
 */
internal fun resolveEdgeNeonFlowPhase(
    rawPhase: Float,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return EDGE_NEON_STATIC_PHASE
    val wrapped = rawPhase % 1f
    return if (wrapped < 0f) wrapped + 1f else wrapped
}

/**
 * Pure cyclic spectrum sampler along the 4-stop neon aurora loop (`[0f, 1f)` seamless wrap).
 */
internal fun sampleEdgeNeonSpectrumColor(
    stops: List<Color>,
    phase: Float,
): Color {
    if (stops.isEmpty()) return Color.Transparent
    if (stops.size == 1) return stops[0]
    val p = resolveEdgeNeonFlowPhase(phase, reduceMotion = false)
    val scaled = p * stops.size
    val idx = scaled.toInt() % stops.size
    val nextIdx = (idx + 1) % stops.size
    val frac = scaled - scaled.toInt()
    return lerp(stops[idx], stops[nextIdx], frac)
}

/**
 * Pure Palette-Harmonized Flowing Glow resolver for P14 Liquid Glass surfaces (P-1JM):
 * Harmonizes directly with the active theme background palette (zero harsh purple/magenta):
 * - `mint`: Day `[#34D399, #2DD4BF, #38BDF8, #6EE7B7]` / Night `[#34D399, #2DD4BF, #22D3EE, #A7F3D0]`.
 * - `cream` / `warm`: Day `[#F59E0B, #FB923C, #FBBF24, #FDE68A]` / Night `[#FBBF24, #FB923C, #FCD34D, #FEF08A]`.
 * - `sky` / default: Day `[#38BDF8, #0EA5E9, #22D3EE, #7DD3FC]` / Night `[#38BDF8, #60A5FA, #2DD4BF, #93C5FD]`.
 * - Custom palettes: derived smoothly from `DreamColors.themeAccent(palette, night)` blended with
 *   luminous pearl/sky highlights.
 * - Paper Journal (`paper = true`): strictly disabled (`enabled = false`, zero neon glow, zero [GlassProbe] hits).
 */
internal fun resolveEdgeNeonSpectrumSpec(
    night: Boolean,
    paper: Boolean,
    palette: String = "sky",
    phase: Float = EDGE_NEON_STATIC_PHASE,
    reduceMotion: Boolean = false,
): EdgeNeonSpectrumSpec {
    if (paper) {
        return EdgeNeonSpectrumSpec(
            enabled = false,
            stops = emptyList(),
            primaryColor = Color.Transparent,
            secondaryColor = Color.Transparent,
            tertiaryColor = Color.Transparent,
            glowAlpha = 0f,
            ringStrokeWidthDp = 0f,
        )
    }
    val normalized = palette.trim().lowercase()
    val baseStops = when (normalized) {
        "mint" -> if (night) {
            listOf(
                Color(0xFF34D399),
                Color(0xFF2DD4BF),
                Color(0xFF22D3EE),
                Color(0xFFA7F3D0),
            )
        } else {
            listOf(
                Color(0xFF34D399),
                Color(0xFF2DD4BF),
                Color(0xFF38BDF8),
                Color(0xFF6EE7B7),
            )
        }
        "cream", "warm" -> if (night) {
            listOf(
                Color(0xFFFBBF24),
                Color(0xFFFB923C),
                Color(0xFFFCD34D),
                Color(0xFFFEF08A),
            )
        } else {
            listOf(
                Color(0xFFF59E0B),
                Color(0xFFFB923C),
                Color(0xFFFBBF24),
                Color(0xFFFDE68A),
            )
        }
        "", "sky", "frost" -> if (night) {
            listOf(
                Color(0xFF38BDF8),
                Color(0xFF60A5FA),
                Color(0xFF2DD4BF),
                Color(0xFF93C5FD),
            )
        } else {
            listOf(
                Color(0xFF38BDF8),
                Color(0xFF0EA5E9),
                Color(0xFF22D3EE),
                Color(0xFF7DD3FC),
            )
        }
        else -> {
            val accent = DreamColors.themeAccent(palette, night)
            val aqua = if (night) Color(0xFF38BDF8) else Color(0xFF22D3EE)
            val pearl = if (night) Color(0xFFE0F2FE) else Color(0xFFF0F9FF)
            listOf(
                accent,
                lerp(accent, aqua, 0.34f),
                lerp(accent, Color.White, if (night) 0.32f else 0.24f),
                lerp(accent, pearl, 0.48f),
            )
        }
    }
    val effectivePhase = resolveEdgeNeonFlowPhase(phase, reduceMotion)
    val seamlessStops = List(9) { step ->
        sampleEdgeNeonSpectrumColor(baseStops, effectivePhase + step * 0.125f)
    }
    return EdgeNeonSpectrumSpec(
        enabled = true,
        stops = seamlessStops,
        primaryColor = seamlessStops[0],
        secondaryColor = seamlessStops[2],
        tertiaryColor = seamlessStops[4],
        glowAlpha = if (night) 0.54f else 0.38f,
        ringStrokeWidthDp = if (night) 1.35f else 1.25f,
    )
}

@Composable
internal fun rememberEdgeNeonFlowPhase(enabled: Boolean): Float {
    val reduceMotion = LocalReduceMotion.current
    if (!enabled || reduceMotion) return EDGE_NEON_STATIC_PHASE
    val transition = rememberInfiniteTransition(label = "edgeNeonIridescence")
    val raw by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = EDGE_NEON_FLOW_DURATION_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "edgeNeonFlowPhase",
    )
    return resolveEdgeNeonFlowPhase(raw, reduceMotion = false)
}

internal data class EdgeArcStageVisualSpec(
    val contentScale: Float,
    val contentBlurDp: Float,
    val shouldMountBlur: Boolean,
    val scrimBaseColor: Color,
    val farScrimAlpha: Float,
    val nearScrimAlpha: Float,
    val exitDurationMs: Int = EDGE_ARC_EXIT_DURATION_MS,
)

/**
 * Pure spatial stage-takeover visual resolver:
 * - Smoothly recedes chat content to `0.972f` depth scale and `0..5.5dp` progressive blur (mounted only
 *   when `progress > 0.01f` on Android 12+ so resting state has zero GPU overhead).
 * - Asymmetric edge spotlight scrim dims far-side bubbles to `0.24f` (day) / `0.48f` (night) while
 *   keeping the touched edge airy and luminous (`0.04f` day / `0.10f` night).
 * - Strictly zero [GlassProbe] hits in both Liquid Glass and Paper Journal paths.
 */
internal fun resolveEdgeArcStageVisualSpec(
    night: Boolean,
    paper: Boolean,
    progress: Float,
    reduceMotion: Boolean = false,
): EdgeArcStageVisualSpec {
    val p = progress.coerceIn(0f, 1f)
    val farMax = if (night) EDGE_ARC_STAGE_SCRIM_NIGHT_ALPHA else EDGE_ARC_STAGE_SCRIM_DAY_ALPHA
    val nearMax = if (night) EDGE_ARC_STAGE_NEAR_EDGE_NIGHT_ALPHA else EDGE_ARC_STAGE_NEAR_EDGE_DAY_ALPHA
    val scrimColor = if (paper) Color(0xFF14110E) else Color(0xFF050812)
    return EdgeArcStageVisualSpec(
        contentScale = if (reduceMotion) 1f else 1f - (1f - EDGE_ARC_STAGE_SCALE_MIN) * p,
        contentBlurDp = if (reduceMotion) 0f else EDGE_ARC_STAGE_BLUR_MAX_DP * p,
        shouldMountBlur = !reduceMotion && p > EDGE_ARC_STAGE_BLUR_MIN_PROGRESS,
        scrimBaseColor = scrimColor,
        farScrimAlpha = farMax * p,
        nearScrimAlpha = nearMax * p,
        exitDurationMs = if (reduceMotion) 80 else EDGE_ARC_EXIT_DURATION_MS,
    )
}

/**
 * Applies smooth depth recession (`1.0f -> 0.972f`) and Android 12+ progressive backdrop defocus (`0 -> 5.5dp`)
 * to the underlying chat content layer during P14 Pull-to-Hub engagement.
 * Attaches zero blur/layer overhead while resting (`stageProgress <= 0.001f`).
 */
internal fun Modifier.edgeArcStageBackdrop(
    stageProgress: Float,
    reduceMotion: Boolean = false,
): Modifier {
    if (reduceMotion) return this
    val p = stageProgress.coerceIn(0f, 1f)
    if (p <= 0.001f) return this
    val scale = 1f - (1f - EDGE_ARC_STAGE_SCALE_MIN) * p
    val blurred = if (Build.VERSION.SDK_INT >= 31 && p > EDGE_ARC_STAGE_BLUR_MIN_PROGRESS) {
        this.blur(
            radius = (EDGE_ARC_STAGE_BLUR_MAX_DP * p).dp,
            edgeTreatment = BlurredEdgeTreatment.Unbounded,
        )
    } else {
        this
    }
    return blurred.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

internal data class EdgeCausticStageVisualSpec(
    val causticTopColor: Color,
    val causticMidColor: Color,
    val causticBottomColor: Color,
    val causticCoreColor: Color,
    val washInnerColor: Color,
    val washMidColor: Color,
    val washOuterColor: Color,
    val bounceGlowInnerColor: Color,
    val bounceGlowOuterColor: Color,
    val causticMinHeightDp: Float = EDGE_CAUSTIC_BAR_MIN_HEIGHT_DP,
    val causticMaxHeightDp: Float = EDGE_CAUSTIC_BAR_MAX_HEIGHT_DP,
    val causticMinWidthDp: Float = EDGE_CAUSTIC_BAR_MIN_WIDTH_DP,
    val causticMaxWidthDp: Float = EDGE_CAUSTIC_BAR_MAX_WIDTH_DP,
    val washVerticalRadiusDp: Float = EDGE_CAUSTIC_WASH_VERTICAL_RADIUS_DP,
    val washHorizontalRadiusDp: Float = EDGE_CAUSTIC_WASH_HORIZONTAL_RADIUS_DP,
)

/**
 * Pure optical token resolver for the continuous Edge Caustic Bar + Elliptical Soft Wash:
 * - Liquid Glass: prismatic dispersion vertical caustic bar casting a `105dp x 72dp` soft diffusion wash.
 * - Paper Journal: warm xuan-paper & seal-pigment vertical ink wash with strictly zero [GlassProbe] hits.
 */
internal fun resolveEdgeCausticStageVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeCausticStageVisualSpec {
    if (paper) {
        val stamp = JournalPaper.stamp(palette, night)
        val note = JournalPaper.note(night)
        val onSeal = JournalPaper.onSeal(night)
        val warmInk = lerp(stamp, note, 0.34f)
        return EdgeCausticStageVisualSpec(
            causticTopColor = stamp.copy(alpha = if (night) 0.78f else 0.72f),
            causticMidColor = lerp(stamp, onSeal, 0.28f).copy(alpha = if (night) 0.92f else 0.86f),
            causticBottomColor = warmInk.copy(alpha = if (night) 0.72f else 0.66f),
            causticCoreColor = onSeal.copy(alpha = if (night) 0.56f else 0.48f),
            washInnerColor = lerp(note, stamp, 0.26f).copy(alpha = if (night) 0.34f else 0.36f),
            washMidColor = stamp.copy(alpha = if (night) 0.18f else 0.14f),
            washOuterColor = stamp.copy(alpha = if (night) 0.06f else 0.04f),
            bounceGlowInnerColor = stamp.copy(alpha = if (night) 0.32f else 0.26f),
            bounceGlowOuterColor = stamp.copy(alpha = if (night) 0.08f else 0.06f),
        )
    }
    val accent = DreamColors.themeAccent(palette, night)
    val harmonicShift = when (palette) {
        "mint" -> Color(0xFF6DD5FA)
        "sky" -> Color(0xFF22D3EE)
        "cream" -> Color(0xFFF6C48B)
        else -> lerp(accent, Color(0xFF7DD3FC), 0.45f)
    }
    return EdgeCausticStageVisualSpec(
        causticTopColor = lerp(accent, Color.White, if (night) 0.22f else 0.14f).copy(alpha = if (night) 0.94f else 0.90f),
        causticMidColor = if (night) {
            lerp(Color.White, accent, 0.18f).copy(alpha = 0.96f)
        } else {
            Color.White.copy(alpha = 0.98f)
        },
        causticBottomColor = lerp(harmonicShift, accent, 0.35f).copy(alpha = if (night) 0.88f else 0.84f),
        causticCoreColor = Color.White.copy(alpha = if (night) 0.92f else 0.96f),
        washInnerColor = if (night) {
            lerp(Color.White, accent, 0.28f).copy(alpha = 0.34f)
        } else {
            lerp(Color.White, accent, 0.14f).copy(alpha = 0.46f)
        },
        washMidColor = if (night) {
            lerp(accent, harmonicShift, 0.30f).copy(alpha = 0.22f)
        } else {
            accent.copy(alpha = 0.18f)
        },
        washOuterColor = harmonicShift.copy(alpha = if (night) 0.07f else 0.05f),
        bounceGlowInnerColor = accent.copy(alpha = if (night) 0.42f else 0.34f),
        bounceGlowOuterColor = harmonicShift.copy(alpha = if (night) 0.12f else 0.09f),
    )
}

internal data class EdgeRepositionTrackVisualSpec(
    val trackColor: Color,
    val endpointDotColor: Color,
    val dropGlowColor: Color,
    val activeSegmentColor: Color,
    val trackWidthDp: Float = EDGE_REPOSITION_TRACK_WIDTH_DP,
)

/**
 * Pure visual token resolver for the flush-edge vertical height-slide track filament & drop glow.
 * Strictly zero [GlassProbe] hits in both Liquid Glass and Paper Journal paths.
 */
internal fun resolveEdgeRepositionTrackVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeRepositionTrackVisualSpec {
    if (paper) {
        val stamp = JournalPaper.stamp(palette, night)
        return EdgeRepositionTrackVisualSpec(
            trackColor = stamp.copy(alpha = EDGE_REPOSITION_TRACK_ALPHA),
            endpointDotColor = stamp.copy(alpha = 0.32f),
            dropGlowColor = stamp.copy(alpha = if (night) 0.28f else 0.22f),
            activeSegmentColor = stamp.copy(alpha = if (night) 0.74f else 0.68f),
        )
    }
    val accent = DreamColors.themeAccent(palette, night)
    val railTint = if (night) lerp(accent, Color.White, 0.24f) else accent
    return EdgeRepositionTrackVisualSpec(
        trackColor = railTint.copy(alpha = EDGE_REPOSITION_TRACK_ALPHA),
        endpointDotColor = railTint.copy(alpha = 0.34f),
        dropGlowColor = accent.copy(alpha = if (night) 0.34f else 0.26f),
        activeSegmentColor = if (night) {
            lerp(accent, Color.White, 0.30f).copy(alpha = 0.80f)
        } else {
            accent.copy(alpha = 0.76f)
        },
    )
}

internal data class EdgeArcGlassSpec(
    val tier: GlassMaterialTier,
    val surfaceCore: Color,
    val elevationDp: Float,
    val activeFill: Color,
    val activeInk: Color,
    val activeBorderWidthDp: Float = EDGE_ARC_ACTIVE_RIM_WIDTH_DP,
    val activeBorderColor: Color = Color.White.copy(alpha = EDGE_ARC_ACTIVE_RIM_DAY_ALPHA),
)

/**
 * Authoritative neutral Liquid Glass material binding for the P14 Pull-to-Hub pill and quick capture card.
 * Shares [GlassMaterialTier.FLOATING_GEM] neutral pearlescent day / smoked obsidian night core glaze.
 * Pure function (zero [GlassProbe] hits).
 */
internal fun resolveEdgeArcGlassTier(): GlassMaterialTier = GlassMaterialTier.FLOATING_GEM

internal fun resolveEdgeArcGlassCore(night: Boolean, palette: String): Color =
    if (night) {
        Color(0xFF070C17).copy(alpha = 0.82f)
    } else {
        Color.White.copy(alpha = 0.78f)
    }

internal fun resolveEdgeArcGlassSpec(night: Boolean, palette: String): EdgeArcGlassSpec {
    val accent = DreamColors.themeAccent(palette, night)
    val activeFill = accent.copy(alpha = if (night) 0.90f else 0.92f)
    val activeInk = sidebarReadableColor(Color.White, sidebarContrastSurface(activeFill, night))
    return EdgeArcGlassSpec(
        tier = resolveEdgeArcGlassTier(),
        surfaceCore = resolveEdgeArcGlassCore(night = night, palette = palette),
        elevationDp = if (night) 6f else 5f,
        activeFill = activeFill,
        activeInk = activeInk,
        activeBorderWidthDp = EDGE_ARC_ACTIVE_RIM_WIDTH_DP,
        activeBorderColor = Color.White.copy(
            alpha = if (night) EDGE_ARC_ACTIVE_RIM_NIGHT_ALPHA else EDGE_ARC_ACTIVE_RIM_DAY_ALPHA,
        ),
    )
}

internal const val EDGE_HANDLE_GOAL_BEACON_SIZE_DP = 5.5f
internal const val EDGE_HANDLE_GOAL_BEACON_TOP_OFFSET_DP = 6.5f
internal const val EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP = 7.0f

internal data class EdgeHandleVisualSpec(
    val glassTier: GlassMaterialTier?,
    val surfaceCore: Color,
    val borderColor: Color,
    val borderHighlightColor: Color,
    val coreBarColor: Color,
    val cornerRadiusDp: Float,
    val elevationDp: Float,
    val goalModeActive: Boolean = false,
    val goalBeaconColor: Color = Color.Transparent,
    val goalBeaconRingColor: Color = Color.Transparent,
    val goalBeaconHaloColor: Color? = null,
)

internal fun edgeHandleEarShape(
    left: Boolean,
    cornerRadius: Dp = EDGE_HANDLE_VISUAL_WIDTH_DP.dp,
): AbsoluteRoundedCornerShape =
    if (left) {
        AbsoluteRoundedCornerShape(topRight = cornerRadius, bottomRight = cornerRadius)
    } else {
        AbsoluteRoundedCornerShape(topLeft = cornerRadius, bottomLeft = cornerRadius)
    }

/**
 * Pure visual token resolver for the `7.5.dp x 54.dp` flush-edge ear handle.
 * - Liquid Glass shares the neutral [GlassMaterialTier.FLOATING_GEM] crystal base; when
 *   [goalModeActive] is true, shifts the core filament toward warm amber-gold with a crisp
 *   upper-crown concentric target beacon.
 * - Paper Journal uses warm kraft bookmark stock with a delicate seal center line and strictly
 *   0 [GlassProbe] hits; when [goalModeActive] is true, shifts to a vermilion seal filament and
 *   crisp seal target mark with zero neon glow.
 */
internal fun resolveEdgeHandleVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
    active: Boolean = false,
    goalModeActive: Boolean = false,
): EdgeHandleVisualSpec {
    if (paper) {
        val stamp = JournalPaper.stamp(palette, night)
        val seal = JournalPaper.margin(night)
        val noteBg = JournalPaper.note(night)
        val edge = when {
            goalModeActive -> if (active) seal else seal.copy(alpha = if (night) 0.78f else 0.72f)
            active -> stamp
            else -> JournalPaper.noteEdge(night)
        }
        val topBevel = if (night) Color(0xFFFFF6E5).copy(alpha = 0.14f) else Color(0xFFFFFDF8).copy(alpha = 0.78f)
        val centerLine = if (goalModeActive) {
            seal.copy(alpha = if (active) 0.98f else if (night) 0.92f else 0.88f)
        } else {
            stamp.copy(alpha = if (active) 0.96f else if (night) 0.88f else 0.84f)
        }
        return EdgeHandleVisualSpec(
            glassTier = null,
            surfaceCore = noteBg,
            borderColor = edge,
            borderHighlightColor = topBevel,
            coreBarColor = centerLine,
            cornerRadiusDp = 6f,
            elevationDp = 0f,
            goalModeActive = goalModeActive,
            goalBeaconColor = Color.Transparent,
            goalBeaconRingColor = Color.Transparent,
            goalBeaconHaloColor = null,
        )
    }

    val accent = DreamColors.themeAccent(palette, night)
    val inkMain = DreamColors.inkPrimary(night, palette)
    val goalAmber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val baseGlassCore = resolveEdgeArcGlassCore(night = night, palette = palette)
    val resolvedCore = when {
        active -> lerp(baseGlassCore, if (goalModeActive) goalAmber else accent, if (night) 0.28f else 0.22f)
            .copy(alpha = if (night) 0.88f else 0.86f)
        goalModeActive -> lerp(baseGlassCore, goalAmber, if (night) 0.10f else 0.07f)
            .copy(alpha = baseGlassCore.alpha)
        else -> baseGlassCore
    }
    val pearlescentBorder = if (night) {
        lerp(Color.White, if (goalModeActive) goalAmber else accent, 0.24f).copy(alpha = if (active) 0.78f else 0.58f)
    } else {
        Color.White.copy(alpha = if (active) 0.98f else 0.94f)
    }
    val outerEdgeHint = when {
        goalModeActive -> goalAmber.copy(alpha = if (active) 0.56f else if (night) 0.36f else 0.28f)
        night -> accent.copy(alpha = if (active) 0.46f else 0.28f)
        else -> inkMain.copy(alpha = if (active) 0.24f else 0.16f)
    }
    val coreBar = when {
        goalModeActive -> goalAmber.copy(alpha = if (active) 0.98f else if (night) 0.92f else 0.88f)
        night -> lerp(accent, Color.White, 0.34f).copy(alpha = if (active) 0.96f else 0.84f)
        else -> accent.copy(alpha = if (active) 0.94f else 0.78f)
    }
    return EdgeHandleVisualSpec(
        glassTier = resolveEdgeArcGlassTier(),
        surfaceCore = resolvedCore,
        borderColor = outerEdgeHint,
        borderHighlightColor = pearlescentBorder,
        coreBarColor = coreBar,
        cornerRadiusDp = EDGE_HANDLE_VISUAL_WIDTH_DP,
        elevationDp = if (night) 5f else 4f,
        goalModeActive = goalModeActive,
        goalBeaconColor = Color.Transparent,
        goalBeaconRingColor = Color.Transparent,
        goalBeaconHaloColor = null,
    )
}

internal data class EdgeHandleDraftBeadVisualSpec(
    val beadSizeDp: Float,
    val beadColor: Color,
    val haloColor: Color?,
    val haloRadiusDp: Float,
    val rimColor: Color,
)

/**
 * Pure visual spec for the `4.5.dp` pending-draft bead anchored at the bottom of the P14 edge handle
 * (spatially and chromatically separated from the top amber/vermilion Goal Mode target beacon):
 * - Liquid Glass renders a cool sky-blue bead with a soft radial halo.
 * - Paper Journal renders a botanical pine seal dot with a crisp paper rim and zero glass/halo.
 */
internal fun resolveEdgeHandleDraftBeadVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeHandleDraftBeadVisualSpec {
    if (paper) {
        return EdgeHandleDraftBeadVisualSpec(
            beadSizeDp = EDGE_HANDLE_DRAFT_BEAD_SIZE_DP,
            beadColor = JournalPaper.pine(night),
            haloColor = null,
            haloRadiusDp = 0f,
            rimColor = JournalPaper.note(night),
        )
    }
    val skyBlue = if (night) Color(0xFF7CC4FA) else Color(0xFF2B8CEE)
    val halo = skyBlue.copy(alpha = if (night) 0.42f else 0.30f)
    val rim = if (night) Color(0xFFE0F2FE).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.92f)
    return EdgeHandleDraftBeadVisualSpec(
        beadSizeDp = EDGE_HANDLE_DRAFT_BEAD_SIZE_DP,
        beadColor = skyBlue,
        haloColor = halo,
        haloRadiusDp = 6.0f,
        rimColor = rim,
    )
}

/**
 * Pure placement helper for the enlarged invisible `64.dp x 132.dp` handle hit zone inside safe vertical bounds.
 */
internal fun placeEdgeHandle(
    viewport: Dp,
    topInset: Dp,
    bottomInset: Dp,
    fraction: Float,
    hitHeight: Dp = EDGE_HANDLE_HIT_HEIGHT_DP.dp,
): SidebarPlacement {
    val top = topInset.coerceIn(0.dp, viewport)
    val usable = (viewport - top - bottomInset).coerceAtLeast(0.dp)
    val resolvedHeight = usable.coerceAtMost(hitHeight)
    val travel = (usable - resolvedHeight).coerceAtLeast(0.dp)
    val offset = travel * fraction.coerceIn(0f, 1f)
    return SidebarPlacement(
        height = usable,
        panelTop = top,
        handleTop = top + offset,
        handleTravel = travel,
    )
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

/**
 * Continuous spatial optical overlay for the orthogonal single-axis P14 edge handle (P-1JK):
 * - Single unified composable tree across `pressing` -> `active` (Pull-to-Hub / Hold-to-Hub single pill) /
 *   `verticalSliding` (same-side height rail) -> `160ms` smooth exit.
 * - Pull-to-Hub / Stationary-Hold places a single unmistakable 「进中枢」 capsule pill cleanly outside
 *   the thumb shadow (`88dp` resting preview -> `126dp` armed, clamped inside viewport safe bounds):
 *   - Subtle asymmetric edge spotlight dimming (respecting `LocalReduceMotion`).
 *   - Prismatic / 6.8s calm flowing neon Edge Caustic Bar + Elliptical Soft Wash (Liquid Glass) or
 *     warm seal-ink wash (Paper Journal, strictly 0 [GlassProbe] hits).
 *   - Horizontal inward pull arms at `52dp` / disarms below `38dp`; stationary long-press (`115ms`)
 *     starts immediately armed (`126dp`, `1.08f` scale) and disarms on outward (`<= -10dp`) or
 *     vertical (`>= 56dp`) cancel.
 * - Same-side vertical height sliding renders a subtle flush-edge vertical track rail & handle glow
 *   without dimming or blurring chat text.
 */
@Composable
internal fun EdgeArcDockOverlay(
    state: EdgeArcOverlayState,
    viewportWidthPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    night: Boolean,
    palette: String,
    paper: Boolean,
) {
    if (viewportWidthPx <= 0f) return

    var snapshot by remember { mutableStateOf<EdgeArcOverlayState?>(null) }
    var exiting by remember { mutableStateOf(false) }
    var exitReason by remember { mutableStateOf(EdgeArcExitReason.NONE) }

    val reduceMotion = LocalReduceMotion.current
    val exitProgress = remember { Animatable(0f) }
    val chargeProgress = remember { Animatable(0f) }
    val pillEmerge = remember { Animatable(0f) }

    LaunchedEffect(state, reduceMotion) {
        if (state.isEngaged) {
            val prev = snapshot
            snapshot = state
            exiting = false
            exitReason = EdgeArcExitReason.NONE
            exitProgress.snapTo(1f)

            if (state.pressing && !state.active && !state.verticalSliding) {
                val isFreshPress = prev == null || !prev.pressing || prev.pressStartedAtMs != state.pressStartedAtMs
                if (isFreshPress) {
                    chargeProgress.snapTo(if (reduceMotion) 1f else 0f)
                    pillEmerge.snapTo(0f)
                    if (!reduceMotion) {
                        val chargeDurationMs = (EDGE_ARC_LONG_PRESS_MS - EDGE_ARC_PRESS_VISUAL_DELAY_MS)
                            .toInt()
                            .coerceAtLeast(1)
                        launch {
                            chargeProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = chargeDurationMs,
                                    easing = FastOutSlowInEasing,
                                ),
                            )
                        }
                    }
                }
            } else if (state.active) {
                val wasActive = prev?.active == true && prev.leftSide == state.leftSide
                if (!wasActive) {
                    chargeProgress.snapTo(1f)
                    launch {
                        if (reduceMotion) {
                            pillEmerge.snapTo(1f)
                        } else {
                            pillEmerge.snapTo(0f)
                            pillEmerge.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(
                                    dampingRatio = 0.68f,
                                    stiffness = 460f,
                                ),
                            )
                        }
                    }
                }
            } else if (state.verticalSliding && prev?.active == true) {
                launch {
                    if (reduceMotion) {
                        pillEmerge.snapTo(0f)
                    } else {
                        pillEmerge.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 100, easing = FastOutSlowInEasing),
                        )
                    }
                }
            }
        } else if (snapshot != null && !exiting) {
            exiting = true
            exitReason = if (state.exitReason != EdgeArcExitReason.NONE) {
                state.exitReason
            } else {
                EdgeArcExitReason.CANCELLED
            }
            exitProgress.snapTo(1f)
            exitProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = if (reduceMotion) 80 else EDGE_ARC_EXIT_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
            snapshot = null
            exiting = false
            exitReason = EdgeArcExitReason.NONE
            chargeProgress.snapTo(0f)
            pillEmerge.snapTo(0f)
        }
    }

    val renderState = if (state.isEngaged) state else snapshot ?: return
    val currentExit = if (state.isEngaged) 1f else exitProgress.value.coerceIn(0f, 1f)
    if (!state.isEngaged && currentExit <= 0.001f) return

    val density = LocalDensity.current
    val causticSpec = remember(night, palette, paper) {
        resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = paper)
    }
    val trackSpec = remember(night, palette, paper) {
        resolveEdgeRepositionTrackVisualSpec(night = night, palette = palette, paper = paper)
    }
    val neonPhase = rememberEdgeNeonFlowPhase(enabled = !paper && renderState.isEngaged)
    val neonSpec = resolveEdgeNeonSpectrumSpec(
        night = night,
        paper = paper,
        palette = palette,
        phase = neonPhase,
        reduceMotion = reduceMotion,
    )

    val showCausticOptics = renderState.pressing || renderState.active
    val showStageScrim = renderState.active
    val targetStageIntensity = when {
        renderState.active -> (0.46f + 0.54f * renderState.pullProgress.coerceIn(0f, 1f)) * currentExit
        else -> 0f
    }
    val smoothStageIntensity by animateFloatAsState(
        targetValue = if (showStageScrim) targetStageIntensity else 0f,
        animationSpec = if (reduceMotion) tween(durationMillis = 70, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.84f, stiffness = 460f),
        label = "edgePullStageIntensity",
    )
    val stageVisual = remember(night, paper, smoothStageIntensity, reduceMotion) {
        resolveEdgeArcStageVisualSpec(night = night, paper = paper, progress = smoothStageIntensity, reduceMotion = reduceMotion)
    }

    val animatedPullProgress by animateFloatAsState(
        targetValue = renderState.pullProgress.coerceIn(0f, 1f),
        animationSpec = if (reduceMotion) tween(durationMillis = 50, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.78f, stiffness = 620f),
        label = "edgeHubPullProgress",
    )

    val pillLayout = remember(
        renderState.leftSide,
        renderState.anchorY,
        animatedPullProgress,
        viewportWidthPx,
        safeTopPx,
        safeBottomPx,
        density.density,
    ) {
        resolveEdgeHubPullPillLayout(
            leftSide = renderState.leftSide,
            anchorY = renderState.anchorY,
            pullProgress = animatedPullProgress,
            viewportWidth = viewportWidthPx,
            safeTop = safeTopPx,
            safeBottom = safeBottomPx,
            density = density.density,
        )
    }

    val isTriggeredExit = exiting && exitReason == EdgeArcExitReason.TRIGGERED
    val isCancelledExit = exiting && exitReason != EdgeArcExitReason.TRIGGERED
    val pillArmedVisual = renderState.pullArmed || isTriggeredExit

    val armedScale by animateFloatAsState(
        targetValue = if (!reduceMotion && pillArmedVisual) EDGE_INWARD_HUB_ARMED_SCALE else 1f,
        animationSpec = if (reduceMotion) tween(durationMillis = 60, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "edgeHubPillArmedScale",
    )

    val rawEmerge = pillEmerge.value
    val emergeAlpha = rawEmerge.coerceIn(0f, 1f)
    val edgeOriginX = if (renderState.leftSide) 14f * density.density else (viewportWidthPx - 14f * density.density).coerceAtLeast(0f)
    val exitRetractFactor = when {
        reduceMotion -> 1f
        !exiting -> 1f
        isTriggeredExit -> 1f + 0.06f * (1f - currentExit)
        else -> 0.36f + 0.64f * currentExit
    }
    val glideFactor = if (reduceMotion) 1f else (0.28f + 0.72f * rawEmerge.coerceIn(0f, 1.12f)) * exitRetractFactor
    val currentPillCenterX = edgeOriginX + (pillLayout.centerX - edgeOriginX) * glideFactor
    val currentPillCenterY = pillLayout.centerY

    val liquidScale = if (reduceMotion) 1f else 0.56f + 0.44f * rawEmerge.coerceIn(0f, 1.04f)
    val effectivePillScale = when {
        reduceMotion -> 1f
        isTriggeredExit -> {
            val elapsed = 1f - currentExit
            val flashPeak = sin((elapsed / 0.45f).coerceIn(0f, 1f) * PI).toFloat()
            val targetFlash = armedScale + (EDGE_ARC_TRIGGER_FLASH_SCALE - armedScale) * flashPeak
            liquidScale * targetFlash
        }
        isCancelledExit -> liquidScale * armedScale * (0.62f + 0.38f * currentExit)
        else -> liquidScale * armedScale
    }
    val previewBaseAlpha = if (pillArmedVisual) 1f else (0.86f + 0.14f * animatedPullProgress)
    val effectivePillAlpha = when {
        isTriggeredExit -> emergeAlpha * (currentExit / 0.72f).coerceIn(0f, 1f)
        else -> emergeAlpha * previewBaseAlpha * currentExit
    }

    val showHubPill = (renderState.active || exiting) && effectivePillAlpha > 0.01f
    val showDualPeerPills = renderState.dualEntriesAvailable || renderState.goalModeActive
    val dualPillLayouts = remember(
        showDualPeerPills,
        renderState.leftSide,
        renderState.anchorY,
        animatedPullProgress,
        viewportWidthPx,
        safeTopPx,
        safeBottomPx,
        density.density,
    ) {
        if (showDualPeerPills) {
            resolveEdgeDualPillLayouts(
                leftSide = renderState.leftSide,
                anchorY = renderState.anchorY,
                pullProgress = animatedPullProgress,
                viewportWidth = viewportWidthPx,
                safeTop = safeTopPx,
                safeBottom = safeBottomPx,
                density = density.density,
            )
        } else {
            null
        }
    }
    val showVerticalTrack = renderState.verticalSliding
    val verticalTrackAlpha = if (showVerticalTrack) currentExit else 0f

    Box(Modifier.fillMaxSize()) {
        // Unified Continuous Optical Canvas: Edge Spotlight Scrim + Caustic Bar + Armed Bounce Glow / Vertical Track Rail
        Canvas(Modifier.fillMaxSize()) {
            // 1. Subtle Asymmetric Edge Spotlight Scrim during Pull-to-Hub
            if (stageVisual.farScrimAlpha > 0.002f) {
                val farColor = stageVisual.scrimBaseColor.copy(alpha = stageVisual.farScrimAlpha)
                val midColor = stageVisual.scrimBaseColor.copy(
                    alpha = stageVisual.nearScrimAlpha + (stageVisual.farScrimAlpha - stageVisual.nearScrimAlpha) * 0.48f,
                )
                val nearColor = stageVisual.scrimBaseColor.copy(alpha = stageVisual.nearScrimAlpha)
                val scrimBrush = if (renderState.leftSide) {
                    Brush.horizontalGradient(
                        0.00f to nearColor,
                        0.34f to midColor,
                        0.76f to farColor,
                        1.00f to farColor,
                        startX = 0f,
                        endX = size.width,
                    )
                } else {
                    Brush.horizontalGradient(
                        0.00f to farColor,
                        0.24f to farColor,
                        0.66f to midColor,
                        1.00f to nearColor,
                        startX = 0f,
                        endX = size.width,
                    )
                }
                drawRect(brush = scrimBrush, size = size)
            }

            // 2. Continuous Edge Caustic Bar + Vertically Elongated Elliptical Soft Wash (Pressing + Pull-to-Hub)
            if (showCausticOptics) {
                val pCharge = if (renderState.active) {
                    (0.55f + 0.45f * animatedPullProgress).coerceIn(0f, 1f)
                } else {
                    chargeProgress.value.coerceIn(0f, 1f)
                }
                val opticsAlpha = (if (renderState.active) 1f else (0.50f + 0.45f * pCharge)) * currentExit
                val clampedAnchorY = renderState.anchorY.coerceIn(safeTopPx, safeBottomPx.coerceAtLeast(safeTopPx))
                val edgeX = if (renderState.leftSide) 0f else viewportWidthPx

                val topEdgeColor = if (neonSpec.enabled) {
                    neonSpec.primaryColor.copy(alpha = if (night) 0.96f else 0.92f)
                } else {
                    causticSpec.causticTopColor
                }
                val midEdgeColor = if (neonSpec.enabled) {
                    lerp(Color.White, neonSpec.secondaryColor, if (night) 0.36f else 0.24f).copy(alpha = 0.98f)
                } else {
                    causticSpec.causticMidColor
                }
                val botEdgeColor = if (neonSpec.enabled) {
                    neonSpec.tertiaryColor.copy(alpha = if (night) 0.94f else 0.88f)
                } else {
                    causticSpec.causticBottomColor
                }
                val washInner = if (neonSpec.enabled) {
                    lerp(Color.White, neonSpec.primaryColor, if (night) 0.45f else 0.34f).copy(alpha = if (night) 0.40f else 0.46f)
                } else {
                    causticSpec.washInnerColor
                }
                val washMid = if (neonSpec.enabled) {
                    neonSpec.secondaryColor.copy(alpha = if (night) 0.26f else 0.20f)
                } else {
                    causticSpec.washMidColor
                }
                val washOuter = if (neonSpec.enabled) {
                    neonSpec.tertiaryColor.copy(alpha = if (night) 0.10f else 0.07f)
                } else {
                    causticSpec.washOuterColor
                }

                // 2a. Vertically elongated Elliptical Soft Wash
                val washVertPx = (causticSpec.washVerticalRadiusDp * (0.68f + 0.32f * pCharge)).dp.toPx()
                val washHorizPx = (causticSpec.washHorizontalRadiusDp * (0.62f + 0.38f * pCharge)).dp.toPx()
                val washCenter = Offset(edgeX, clampedAnchorY)
                if (washVertPx > 1f && washHorizPx > 1f) {
                    val scaleXRatio = (washHorizPx / washVertPx).coerceIn(0.35f, 1.2f)
                    withTransform({
                        scale(scaleX = scaleXRatio, scaleY = 1f, pivot = washCenter)
                    }) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to washInner.copy(alpha = washInner.alpha * opticsAlpha),
                                0.32f to washMid.copy(alpha = washMid.alpha * opticsAlpha),
                                0.68f to washOuter.copy(alpha = washOuter.alpha * opticsAlpha),
                                1.00f to Color.Transparent,
                                center = washCenter,
                                radius = washVertPx,
                            ),
                            radius = washVertPx,
                            center = washCenter,
                        )
                    }
                }

                // 2b. Prismatic / Flowing Neon Edge Caustic Bar flush to touched edge
                val barHeightPx = (
                    causticSpec.causticMinHeightDp +
                        (causticSpec.causticMaxHeightDp - causticSpec.causticMinHeightDp) * pCharge
                    ).dp.toPx()
                val barWidthPx = (
                    causticSpec.causticMinWidthDp +
                        (causticSpec.causticMaxWidthDp - causticSpec.causticMinWidthDp) * pCharge
                    ).dp.toPx()
                val barLeft = if (renderState.leftSide) 0.5.dp.toPx() else (viewportWidthPx - barWidthPx - 0.5.dp.toPx()).coerceAtLeast(0f)
                val barTop = clampedAnchorY - barHeightPx / 2f
                val bloomWidthPx = barWidthPx * 2.8f
                val bloomLeft = if (renderState.leftSide) 0f else (viewportWidthPx - bloomWidthPx).coerceAtLeast(0f)

                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.18f to topEdgeColor.copy(alpha = topEdgeColor.alpha * 0.36f * opticsAlpha),
                        0.50f to midEdgeColor.copy(alpha = midEdgeColor.alpha * 0.46f * opticsAlpha),
                        0.82f to botEdgeColor.copy(alpha = botEdgeColor.alpha * 0.34f * opticsAlpha),
                        1.00f to Color.Transparent,
                        startY = barTop - 8.dp.toPx(),
                        endY = barTop + barHeightPx + 8.dp.toPx(),
                    ),
                    topLeft = Offset(bloomLeft, barTop - 8.dp.toPx()),
                    size = Size(bloomWidthPx, barHeightPx + 16.dp.toPx()),
                    cornerRadius = CornerRadius(bloomWidthPx * 0.5f),
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.16f to topEdgeColor.copy(alpha = topEdgeColor.alpha * opticsAlpha),
                        0.50f to midEdgeColor.copy(alpha = midEdgeColor.alpha * opticsAlpha),
                        0.84f to botEdgeColor.copy(alpha = botEdgeColor.alpha * opticsAlpha),
                        1.00f to Color.Transparent,
                        startY = barTop,
                        endY = barTop + barHeightPx,
                    ),
                    topLeft = Offset(barLeft, barTop),
                    size = Size(barWidthPx, barHeightPx),
                    cornerRadius = CornerRadius(barWidthPx * 0.5f),
                )
                val coreWidthPx = (barWidthPx * 0.42f).coerceAtLeast(1.2.dp.toPx())
                val coreLeft = barLeft + (barWidthPx - coreWidthPx) * 0.5f
                val coreHeightPx = barHeightPx * 0.66f
                val coreTop = clampedAnchorY - coreHeightPx / 2f
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.25f to causticSpec.causticCoreColor.copy(alpha = causticSpec.causticCoreColor.alpha * opticsAlpha),
                        0.75f to causticSpec.causticCoreColor.copy(alpha = causticSpec.causticCoreColor.alpha * opticsAlpha),
                        1.00f to Color.Transparent,
                        startY = coreTop,
                        endY = coreTop + coreHeightPx,
                    ),
                    topLeft = Offset(coreLeft, coreTop),
                    size = Size(coreWidthPx, coreHeightPx),
                    cornerRadius = CornerRadius(coreWidthPx * 0.5f),
                )
            }

            // 3. Soft Directional Neon Aura + Ambient Bounce Glow when Pull-to-Hub is armed
            if (showHubPill && pillArmedVisual) {
                val activeDualLayout = if (showDualPeerPills && dualPillLayouts != null) {
                    if (renderState.selectedDualTarget == EdgeArcDualTarget.VIEW_GOAL) dualPillLayouts.first else dualPillLayouts.second
                } else {
                    null
                }
                val target = if (activeDualLayout != null) {
                    Offset(
                        edgeOriginX + (activeDualLayout.centerX - edgeOriginX) * glideFactor,
                        activeDualLayout.centerY,
                    )
                } else {
                    Offset(currentPillCenterX, currentPillCenterY)
                }
                val glowAlpha = effectivePillAlpha
                val baseRadiusPx = pillLayout.width * 0.78f
                val bounceInner = if (neonSpec.enabled) {
                    neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.82f)
                } else {
                    causticSpec.bounceGlowInnerColor
                }
                val bounceOuter = if (neonSpec.enabled) {
                    neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.34f)
                } else {
                    causticSpec.bounceGlowOuterColor
                }

                if (neonSpec.enabled) {
                    val edgeX = if (renderState.leftSide) 0f else viewportWidthPx
                    val handleOrigin = Offset(edgeX, renderState.anchorY.coerceIn(safeTopPx, safeBottomPx.coerceAtLeast(safeTopPx)))
                    val beamDx = target.x - handleOrigin.x
                    val beamDy = target.y - handleOrigin.y
                    val beamLen = hypot(beamDx.toDouble(), beamDy.toDouble()).toFloat()
                    if (beamLen > 8f) {
                        val beamMid = Offset(
                            handleOrigin.x + beamDx * 0.52f,
                            handleOrigin.y + beamDy * 0.52f,
                        )
                        val beamAngleDeg = (atan2(beamDy.toDouble(), beamDx.toDouble()) * 180.0 / PI).toFloat()
                        val beamRadius = (beamLen * 0.62f).coerceAtLeast(48.dp.toPx())
                        withTransform({
                            rotate(degrees = beamAngleDeg, pivot = beamMid)
                            scale(scaleX = 1.25f, scaleY = 0.42f, pivot = beamMid)
                        }) {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    0.00f to neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.44f * glowAlpha),
                                    0.45f to neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.22f * glowAlpha),
                                    0.78f to neonSpec.tertiaryColor.copy(alpha = neonSpec.glowAlpha * 0.08f * glowAlpha),
                                    1.00f to Color.Transparent,
                                    center = beamMid,
                                    radius = beamRadius,
                                ),
                                radius = beamRadius,
                                center = beamMid,
                            )
                        }
                    }
                }

                withTransform({
                    scale(scaleX = 1.26f, scaleY = 0.76f, pivot = target)
                }) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to bounceInner.copy(alpha = bounceInner.alpha * glowAlpha),
                            0.46f to bounceOuter.copy(alpha = bounceOuter.alpha * glowAlpha),
                            1.00f to Color.Transparent,
                            center = target,
                            radius = baseRadiusPx,
                        ),
                        radius = baseRadiusPx,
                        center = target,
                    )
                }
            }

            // 4. Same-Side Vertical Height Slide: Flush-edge vertical track rail & subtle handle glow
            if (showVerticalTrack && verticalTrackAlpha > 0.005f) {
                val trackTop = safeTopPx
                val trackBottom = safeBottomPx.coerceAtLeast(safeTopPx + 1f)
                val dropY = renderState.anchorY.coerceIn(trackTop, trackBottom)
                val trackWidthPx = trackSpec.trackWidthDp.dp.toPx()
                val insetPx = 1.5.dp.toPx()
                val railLeft = if (renderState.leftSide) {
                    insetPx
                } else {
                    (viewportWidthPx - insetPx - trackWidthPx).coerceAtLeast(0f)
                }
                val trackCenterX = railLeft + trackWidthPx * 0.5f

                val activeRailPrimary = if (neonSpec.enabled) {
                    neonSpec.primaryColor.copy(alpha = if (night) 0.90f else 0.82f)
                } else {
                    trackSpec.activeSegmentColor
                }
                val activeRailSecondary = if (neonSpec.enabled) {
                    neonSpec.secondaryColor.copy(alpha = if (night) 0.84f else 0.76f)
                } else {
                    trackSpec.activeSegmentColor
                }
                val dropGlowBase = if (neonSpec.enabled) {
                    neonSpec.primaryColor.copy(alpha = if (night) 0.44f else 0.34f)
                } else {
                    trackSpec.dropGlowColor
                }

                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.05f to trackSpec.trackColor.copy(alpha = trackSpec.trackColor.alpha * verticalTrackAlpha),
                        0.95f to trackSpec.trackColor.copy(alpha = trackSpec.trackColor.alpha * verticalTrackAlpha),
                        1.00f to Color.Transparent,
                        startY = trackTop,
                        endY = trackBottom,
                    ),
                    topLeft = Offset(railLeft, trackTop),
                    size = Size(trackWidthPx, (trackBottom - trackTop).coerceAtLeast(1f)),
                    cornerRadius = CornerRadius(trackWidthPx * 0.5f),
                )
                val dotRadiusPx = 2.dp.toPx()
                drawCircle(
                    color = trackSpec.endpointDotColor.copy(alpha = trackSpec.endpointDotColor.alpha * verticalTrackAlpha),
                    radius = dotRadiusPx,
                    center = Offset(trackCenterX, trackTop),
                )
                drawCircle(
                    color = trackSpec.endpointDotColor.copy(alpha = trackSpec.endpointDotColor.alpha * verticalTrackAlpha),
                    radius = dotRadiusPx,
                    center = Offset(trackCenterX, trackBottom),
                )

                val glowRadiusPx = 36.dp.toPx()
                val dropCenter = Offset(trackCenterX, dropY)
                val glowAlpha = dropGlowBase.alpha.coerceAtMost(0.52f) * verticalTrackAlpha
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to dropGlowBase.copy(alpha = glowAlpha),
                        0.45f to activeRailSecondary.copy(alpha = glowAlpha * 0.46f),
                        0.78f to dropGlowBase.copy(alpha = glowAlpha * 0.14f),
                        1.00f to Color.Transparent,
                        center = dropCenter,
                        radius = glowRadiusPx,
                    ),
                    radius = glowRadiusPx,
                    center = dropCenter,
                )

                val segHalfPx = 34.dp.toPx()
                val segTop = (dropY - segHalfPx).coerceAtLeast(trackTop)
                val segBot = (dropY + segHalfPx).coerceAtMost(trackBottom)
                if (segBot > segTop + 1f) {
                    val segWidthPx = (trackSpec.trackWidthDp + 0.9f).dp.toPx()
                    val segLeft = (trackCenterX - segWidthPx * 0.5f).coerceAtLeast(0f)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            0.32f to activeRailPrimary.copy(alpha = activeRailPrimary.alpha * verticalTrackAlpha),
                            0.68f to activeRailSecondary.copy(alpha = activeRailSecondary.alpha * verticalTrackAlpha),
                            1.00f to Color.Transparent,
                            startY = segTop,
                            endY = segBot,
                        ),
                        topLeft = Offset(segLeft, segTop),
                        size = Size(segWidthPx, segBot - segTop),
                        cornerRadius = CornerRadius(segWidthPx * 0.5f),
                    )
                }
            }
        }

        // 5. Focused Pull-to-Hub Capsule Pills (always peer dual pills View Goal / Hub in chat sessions; active vs inactive visual distinction)
        if (showHubPill) {
            if (showDualPeerPills && dualPillLayouts != null) {
                val (upperGoalLayout, lowerHubLayout) = dualPillLayouts
                val goalArmed = pillArmedVisual && renderState.selectedDualTarget == EdgeArcDualTarget.VIEW_GOAL
                val hubArmed = pillArmedVisual && renderState.selectedDualTarget == EdgeArcDualTarget.OPEN_HUB
                val goalScale by animateFloatAsState(
                    targetValue = if (!reduceMotion && goalArmed) EDGE_INWARD_HUB_ARMED_SCALE else 1f,
                    animationSpec = if (reduceMotion) tween(60, easing = FastOutSlowInEasing) else spring(0.64f, 520f),
                    label = "edgeDualGoalPillScale",
                )
                val hubScale by animateFloatAsState(
                    targetValue = if (!reduceMotion && hubArmed) EDGE_INWARD_HUB_ARMED_SCALE else 1f,
                    animationSpec = if (reduceMotion) tween(60, easing = FastOutSlowInEasing) else spring(0.64f, 520f),
                    label = "edgeDualHubPillScale",
                )
                val goalLabel = stringResource(R.string.goal_edge_arc_view_goal)
                val hubLabel = stringResource(R.string.goal_edge_arc_open_hub)
                val pillWidthDp = with(density) { upperGoalLayout.width.toDp() }
                val pillHeightDp = with(density) { upperGoalLayout.height.toDp() }

                // Upper slot: View Goal (amber/vermilion highlighted when active, restrained neutral when inactive)
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (edgeOriginX + (upperGoalLayout.centerX - edgeOriginX) * glideFactor - upperGoalLayout.width / 2f).roundToInt(),
                                (upperGoalLayout.centerY - upperGoalLayout.height / 2f).roundToInt(),
                            )
                        }
                        .size(pillWidthDp, pillHeightDp)
                        .graphicsLayer {
                            scaleX = liquidScale * goalScale
                            scaleY = liquidScale * goalScale
                            alpha = effectivePillAlpha * (if (goalArmed || !pillArmedVisual) 1f else 0.78f)
                        }
                        .semantics { contentDescription = goalLabel },
                ) {
                    if (paper) {
                        PaperEdgeArcPill(
                            armed = goalArmed,
                            night = night,
                            palette = palette,
                            goalVariant = true,
                            goalActive = renderState.goalModeActive,
                            label = goalLabel,
                        )
                    } else {
                        LiquidGlassEdgeArcPill(
                            armed = goalArmed,
                            night = night,
                            palette = palette,
                            neonSpec = neonSpec,
                            goalVariant = true,
                            goalActive = renderState.goalModeActive,
                            label = goalLabel,
                        )
                    }
                }

                // Lower slot: Engineering Hub
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (edgeOriginX + (lowerHubLayout.centerX - edgeOriginX) * glideFactor - lowerHubLayout.width / 2f).roundToInt(),
                                (lowerHubLayout.centerY - lowerHubLayout.height / 2f).roundToInt(),
                            )
                        }
                        .size(pillWidthDp, pillHeightDp)
                        .graphicsLayer {
                            scaleX = liquidScale * hubScale
                            scaleY = liquidScale * hubScale
                            alpha = effectivePillAlpha * (if (hubArmed || !pillArmedVisual) 1f else 0.78f)
                        }
                        .semantics { contentDescription = hubLabel },
                ) {
                    if (paper) {
                        PaperEdgeArcPill(
                            armed = hubArmed,
                            night = night,
                            palette = palette,
                            goalVariant = false,
                            label = hubLabel,
                        )
                    } else {
                        LiquidGlassEdgeArcPill(
                            armed = hubArmed,
                            night = night,
                            palette = palette,
                            neonSpec = neonSpec,
                            goalVariant = false,
                            label = hubLabel,
                        )
                    }
                }
            } else {
                val pillWidthDp = with(density) { pillLayout.width.toDp() }
                val pillHeightDp = with(density) { pillLayout.height.toDp() }

                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (currentPillCenterX - pillLayout.width / 2f).roundToInt(),
                                (currentPillCenterY - pillLayout.height / 2f).roundToInt(),
                            )
                        }
                        .size(pillWidthDp, pillHeightDp)
                        .graphicsLayer {
                            scaleX = effectivePillScale
                            scaleY = effectivePillScale
                            alpha = effectivePillAlpha
                        }
                        .semantics { contentDescription = EDGE_HUB_PULL_LABEL },
                ) {
                    if (paper) {
                        PaperEdgeArcPill(
                            armed = pillArmedVisual,
                            night = night,
                            palette = palette,
                        )
                    } else {
                        LiquidGlassEdgeArcPill(
                            armed = pillArmedVisual,
                            night = night,
                            palette = palette,
                            neonSpec = neonSpec,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidGlassEdgeArcPill(
    armed: Boolean,
    night: Boolean,
    palette: String,
    neonSpec: EdgeNeonSpectrumSpec = resolveEdgeNeonSpectrumSpec(night = night, paper = false, palette = palette),
    goalVariant: Boolean = false,
    goalActive: Boolean = false,
    label: String? = null,
) {
    val spec = remember(night, palette) { resolveEdgeArcGlassSpec(night = night, palette = palette) }
    val goalSpec = remember(night, palette, goalVariant, goalActive, armed, neonSpec) {
        if (goalVariant) {
            resolveEdgeArcGoalPillVisualSpec(
                paper = false,
                night = night,
                palette = palette,
                goalModeActive = goalActive,
                armed = armed,
                neonSpec = neonSpec,
            )
        } else null
    }
    val inkMain = DreamColors.inkPrimary(night, palette)
    val accent = DreamColors.themeAccent(palette, night)
    val surfaceFill = goalSpec?.surfaceFill ?: if (armed) spec.activeFill else spec.surfaceCore
    val labelColor = goalSpec?.labelColor ?: if (armed) spec.activeInk else inkMain.copy(alpha = 0.92f)
    val iconColor = goalSpec?.iconColor ?: if (armed) spec.activeInk else accent
    val haloColor1 = goalSpec?.haloPrimaryColor?.takeIf { it.alpha > 0f } ?: neonSpec.primaryColor
    val haloColor2 = goalSpec?.haloSecondaryColor?.takeIf { it.alpha > 0f } ?: neonSpec.secondaryColor
    val topRimStart = Color.White.copy(alpha = if (night) 0.42f else 0.76f)
    val topRimMid = Color.White.copy(alpha = if (night) 0.12f else 0.24f)
    val shadowColor = Color.Black.copy(alpha = if (night) 0.28f else 0.12f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val lift = if (armed) 4.dp.toPx() else 2.5.dp.toPx()
                drawRoundRect(
                    color = shadowColor,
                    topLeft = Offset(0f, lift),
                    size = size,
                    cornerRadius = CornerRadius(size.height * 0.5f),
                )
                // Calm 6.8s flowing neon outer halo when armed
                if (armed && neonSpec.enabled) {
                    val haloPad = 5.dp.toPx()
                    val haloCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    val haloRadius = (size.width * 0.64f).coerceAtLeast(size.height)
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            0.00f to haloColor1.copy(alpha = neonSpec.glowAlpha * 0.56f),
                            0.55f to haloColor2.copy(alpha = neonSpec.glowAlpha * 0.28f),
                            1.00f to Color.Transparent,
                            center = haloCenter,
                            radius = haloRadius,
                        ),
                        topLeft = Offset(-haloPad, -haloPad),
                        size = Size(size.width + haloPad * 2f, size.height + haloPad * 2f),
                        cornerRadius = CornerRadius((size.height + haloPad * 2f) * 0.5f),
                    )
                }
            }
            .liquidGlassTier(
                tier = spec.tier,
                shape = ContinuousCapsule,
                night = night,
                palette = palette,
                active = armed,
                surfaceCore = surfaceFill,
                elevation = (if (armed) spec.elevationDp + 4f else spec.elevationDp).dp,
            )
            .drawWithCache {
                val outline = ContinuousCapsule.createOutline(size, layoutDirection, this)
                val specularBrush = Brush.verticalGradient(
                    0.00f to topRimStart,
                    0.46f to topRimMid,
                    1.00f to Color.Transparent,
                )
                val specularStroke = Stroke(width = 0.75.dp.toPx())
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val sweepBrush = if (armed && neonSpec.enabled && neonSpec.stops.size >= 2) {
                    Brush.sweepGradient(colors = neonSpec.stops, center = center)
                } else {
                    null
                }
                val neonHaloStroke = Stroke(width = (neonSpec.ringStrokeWidthDp * 2.4f).dp.toPx())
                val neonCrispStroke = Stroke(width = neonSpec.ringStrokeWidthDp.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawOutline(outline = outline, brush = specularBrush, style = specularStroke)
                    if (sweepBrush != null) {
                        drawOutline(outline = outline, brush = sweepBrush, alpha = 0.30f, style = neonHaloStroke)
                        drawOutline(outline = outline, brush = sweepBrush, alpha = 0.94f, style = neonCrispStroke)
                    }
                }
            }
            .then(
                when {
                    armed -> Modifier.border(spec.activeBorderWidthDp.dp, spec.activeBorderColor, ContinuousCapsule)
                    goalSpec != null && goalSpec.borderWidthDp > 0f ->
                        Modifier.border(goalSpec.borderWidthDp.dp, goalSpec.borderColor, ContinuousCapsule)
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        EdgeHubPillContent(
            iconColor = iconColor,
            labelColor = labelColor,
            armed = armed,
            goalVariant = goalVariant,
            label = label,
        )
    }
}

@Composable
private fun PaperEdgeArcPill(
    armed: Boolean,
    night: Boolean,
    palette: String,
    goalVariant: Boolean = false,
    goalActive: Boolean = false,
    label: String? = null,
) {
    val goalSpec = remember(night, palette, goalVariant, goalActive, armed) {
        if (goalVariant) {
            resolveEdgeArcGoalPillVisualSpec(
                paper = true,
                night = night,
                palette = palette,
                goalModeActive = goalActive,
                armed = armed,
            )
        } else null
    }
    val stamp = JournalPaper.stamp(palette, night)
    val ink = JournalPaper.ink(night)
    val onSeal = JournalPaper.onSeal(night)
    val pillShape = RoundedCornerShape(10.dp)
    val labelColor = goalSpec?.labelColor ?: if (armed) onSeal else ink
    val iconColor = goalSpec?.iconColor ?: if (armed) onSeal else stamp
    val armedFill = goalSpec?.surfaceFill ?: stamp
    val borderColor = goalSpec?.borderColor ?: lerp(stamp, onSeal, 0.36f).copy(alpha = 0.84f)
    val borderWidthDp = goalSpec?.borderWidthDp ?: 1.1f
    val accentEdge = when {
        armed -> armedFill
        goalSpec != null && goalSpec.useActiveGoalAccent -> goalSpec.borderColor
        else -> null
    }
    val bevelColor = if (night) Color(0xFFFFF6E5).copy(alpha = 0.14f) else Color(0xFFFFFDF8).copy(alpha = 0.72f)
    val curlShadow = JournalPaper.shadow(night).copy(alpha = if (armed) 0.24f else 0.16f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val corner = 10.dp.toPx()
                drawRoundRect(
                    color = curlShadow,
                    topLeft = Offset(0f, if (armed) 3.dp.toPx() else 2.dp.toPx()),
                    size = size,
                    cornerRadius = CornerRadius(corner),
                )
            }
            .journalCard(
                night = night,
                cornerRadius = 10.dp,
                note = !armed,
                accentEdge = accentEdge,
                stackedShadow = true,
            )
            .drawWithCache {
                val outline = pillShape.createOutline(size, layoutDirection, this)
                val topRimBrush = Brush.verticalGradient(
                    0.00f to bevelColor,
                    0.42f to Color.Transparent,
                )
                val topRimStroke = Stroke(width = 0.75.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawOutline(outline = outline, brush = topRimBrush, style = topRimStroke)
                }
            }
            .then(
                when {
                    armed -> Modifier
                        .clip(pillShape)
                        .background(armedFill)
                        .border(borderWidthDp.dp, borderColor, pillShape)
                    goalSpec != null -> Modifier.border(borderWidthDp.dp, borderColor, pillShape)
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        EdgeHubPillContent(
            iconColor = iconColor,
            labelColor = labelColor,
            armed = armed,
            goalVariant = goalVariant,
            label = label,
        )
    }
}

@Composable
private fun EdgeHubPillContent(
    iconColor: Color,
    labelColor: Color,
    armed: Boolean,
    goalVariant: Boolean = false,
    label: String? = null,
) {
    Row(
        modifier = Modifier.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (goalVariant) {
            EdgeGoalTargetIcon(tint = iconColor)
        } else {
            EdgeHubGridIcon(tint = iconColor)
        }
        Text(
            text = label ?: stringResource(R.string.chat_edge_hub_pull),
            color = labelColor,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = if (armed) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun EdgeGoalTargetIcon(
    tint: Color,
) {
    Canvas(Modifier.size(15.dp)) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = tint.copy(alpha = 0.92f),
            radius = size.minDimension * 0.40f,
            center = center,
            style = Stroke(width = 1.45.dp.toPx()),
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.16f,
            center = center,
        )
    }
}

@Composable
private fun EdgeHubGridIcon(
    tint: Color,
) {
    Canvas(Modifier.size(15.dp)) {
        val w = size.width
        val stroke = Stroke(width = 1.55.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cell = w * 0.33f
        val r = CornerRadius(1.8.dp.toPx())
        val gap = w * 0.14f
        val inset = (w - cell * 2f - gap) / 2f
        drawRoundRect(tint, Offset(inset, inset), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset + cell + gap, inset), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset, inset + cell + gap), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset + cell + gap, inset + cell + gap), Size(cell, cell), r, style = stroke)
    }
}
