package com.lumi.agentpocket

import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val QuickCaptureConfirmButtonSize = 42.dp

internal const val QUICK_NOTE_EDGE_MARGIN_DP = 16f
internal const val QUICK_NOTE_TOP_CLEARANCE_DP = 10f
internal const val QUICK_NOTE_COMPOSER_CLEARANCE_DP = 12f
internal const val QUICK_NOTE_IME_CLEARANCE_DP = 10f
internal const val QUICK_NOTE_WIDTH_FRACTION = 0.82f
internal const val QUICK_NOTE_MIN_WIDTH_DP = 248f
internal const val QUICK_NOTE_MAX_WIDTH_DP = 340f
internal const val QUICK_NOTE_ESTIMATED_HEIGHT_DP = 144f

internal const val QUICK_NOTE_GLASS_ATTACHED_CORNER_DP = 10f
internal const val QUICK_NOTE_GLASS_OUTER_CORNER_DP = 20f
internal const val QUICK_NOTE_PAPER_ATTACHED_CORNER_DP = 4f
internal const val QUICK_NOTE_PAPER_OUTER_CORNER_DP = 10f
internal const val QUICK_NOTE_PAPER_SPINE_STRIPE_DP = 3f

internal const val QUICK_NOTE_IDLE_EMPTY_MS = 10_000L
internal const val QUICK_NOTE_IDLE_WITH_DRAFT_MS = 15_000L
internal const val QUICK_NOTE_EXPIRING_DURATION_MS = 3_000L
internal const val QUICK_NOTE_EXPIRING_ALPHA = 0.56f
internal const val QUICK_NOTE_EXPIRING_NUDGE_DP = 6f
internal const val QUICK_NOTE_EXPIRING_NUDGE_COUNT = 2
internal const val QUICK_NOTE_DOCK_ANIMATION_MS = 180
internal const val QUICK_NOTE_SAVE_CONFIRM_MS = 450L
internal const val QUICK_NOTE_SWIPE_DISMISS_THRESHOLD_DP = 48f
internal const val QUICK_NOTE_SWIPE_FLICK_VELOCITY_DP = 500f

internal enum class QuickNoteLifecyclePhase {
    Active,
    Idle,
    Expiring,
    Docked,
}

internal data class QuickNoteAnchoredGeometry(
    val leftSide: Boolean,
    val widthPx: Float,
    val leftPx: Float,
    val topPx: Float,
    val restingTopPx: Float,
    val minTopPx: Float,
    val restingMaxBottomPx: Float,
    val effectiveMaxBottomPx: Float,
    val imeAvoidanceActive: Boolean,
) {
    val rightPx: Float get() = leftPx + widthPx
}

internal data class QuickNoteCardCornerSpec(
    val topStartDp: Float,
    val topEndDp: Float,
    val bottomStartDp: Float,
    val bottomEndDp: Float,
    val spineStripeWidthDp: Float,
    val spineOnLeft: Boolean,
)

internal data class QuickNotePhaseVisualSpec(
    val targetAlpha: Float,
    val nudgeDirectionSign: Float,
    val maxNudgeDp: Float,
    val nudgeCount: Int,
)

internal fun resolveQuickCaptureEntranceDurationMs(reduceMotion: Boolean): Int =
    if (reduceMotion) 90 else 160

internal fun resolveQuickNoteDockDurationMs(reduceMotion: Boolean): Int =
    if (reduceMotion) 90 else QUICK_NOTE_DOCK_ANIMATION_MS

/**
 * Pure spatial anchoring geometry for the P14 handle-anchored non-modal quick note (ISS-229 / P-1JK):
 * - Horizontally attaches `16.dp` from the active handle edge (`leftSide`) so the sticky note sits
 *   cleanly beside the visible `7.5~11.dp` flush-edge handle ear with crisp breathing room, spanning
 *   `82%` of viewport width clamped to `[248.dp, 340.dp]`, leaving an unobstructed breathing channel
 *   on the opposite side for one-handed chat scrolling.
 * - Vertically centers on [handleCenterYPx], clamped strictly within
 *   `[safeTopPx + 10.dp, min(safeBottomPx, viewportHeightPx - chatBottomPx - 12.dp)]`.
 * - Temporarily lifts above the soft keyboard (`viewportHeightPx - imeBottomPx - 10.dp`) only
 *   when [imeBottomPx] > 0 would cover the resting bottom edge, never crossing [minTopPx], and
 *   returns smoothly to [restingTopPx] when the keyboard closes.
 */
internal fun resolveQuickNoteAnchoredGeometry(
    leftSide: Boolean,
    handleCenterYPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    cardHeightPx: Float,
    density: Float,
): QuickNoteAnchoredGeometry {
    val d = density.coerceAtLeast(0.5f)
    val edgeMarginPx = QUICK_NOTE_EDGE_MARGIN_DP * d
    val availableWidthPx = (viewportWidthPx - edgeMarginPx * 2f).coerceAtLeast(0f)
    val minWidthPx = QUICK_NOTE_MIN_WIDTH_DP * d
    val maxWidthPx = QUICK_NOTE_MAX_WIDTH_DP * d
    val desiredWidthPx = (viewportWidthPx * QUICK_NOTE_WIDTH_FRACTION).coerceIn(minWidthPx, maxWidthPx)
    val widthPx = desiredWidthPx.coerceAtMost(availableWidthPx)
    val leftPx = if (leftSide) {
        edgeMarginPx
    } else {
        (viewportWidthPx - edgeMarginPx - widthPx).coerceAtLeast(edgeMarginPx)
    }

    val safeHeightPx = cardHeightPx.coerceAtLeast(1f)
    val minTopPx = safeTopPx + QUICK_NOTE_TOP_CLEARANCE_DP * d
    val composerLimitBottomPx = viewportHeightPx - chatBottomPx - QUICK_NOTE_COMPOSER_CLEARANCE_DP * d
    val restingMaxBottomPx = minOf(safeBottomPx, composerLimitBottomPx).coerceAtLeast(minTopPx)
    val maxRestingTopPx = (restingMaxBottomPx - safeHeightPx).coerceAtLeast(minTopPx)
    val restingTopPx = (handleCenterYPx - safeHeightPx / 2f).coerceIn(minTopPx, maxRestingTopPx)
    val restingBottomPx = restingTopPx + safeHeightPx

    val imeLimitBottomPx = if (imeBottomPx > 0f) {
        (viewportHeightPx - imeBottomPx - QUICK_NOTE_IME_CLEARANCE_DP * d).coerceAtLeast(minTopPx)
    } else {
        Float.POSITIVE_INFINITY
    }
    val effectiveMaxBottomPx = minOf(restingMaxBottomPx, imeLimitBottomPx)
    val imeAvoidanceActive = imeBottomPx > 0f && restingBottomPx > imeLimitBottomPx
    val topPx = if (imeAvoidanceActive) {
        (imeLimitBottomPx - safeHeightPx).coerceAtLeast(minTopPx)
    } else {
        restingTopPx
    }

    return QuickNoteAnchoredGeometry(
        leftSide = leftSide,
        widthPx = widthPx,
        leftPx = leftPx,
        topPx = topPx,
        restingTopPx = restingTopPx,
        minTopPx = minTopPx,
        restingMaxBottomPx = restingMaxBottomPx,
        effectiveMaxBottomPx = effectiveMaxBottomPx,
        imeAvoidanceActive = imeAvoidanceActive,
    )
}

/**
 * Asymmetric corner radii and spine stripe spec linking the note physically to its side handle:
 * - Liquid Glass: `10.dp` attached edge / `20.dp` outer edge.
 * - Paper Journal: `4.dp` attached edge / `10.dp` outer edge + `3.dp` attached-edge seal stripe.
 */
internal fun resolveQuickNoteCardCornerSpec(
    leftSide: Boolean,
    tokens: UiSkinTokens,
): QuickNoteCardCornerSpec {
    val attached = if (!tokens.capabilities.floatingChrome) {
        QUICK_NOTE_PAPER_ATTACHED_CORNER_DP
    } else {
        QUICK_NOTE_GLASS_ATTACHED_CORNER_DP
    }
    val outer = if (!tokens.capabilities.floatingChrome) {
        QUICK_NOTE_PAPER_OUTER_CORNER_DP
    } else {
        QUICK_NOTE_GLASS_OUTER_CORNER_DP
    }
    val stripe = if (!tokens.capabilities.floatingChrome) {
        QUICK_NOTE_PAPER_SPINE_STRIPE_DP
    } else {
        0f
    }
    return if (leftSide) {
        QuickNoteCardCornerSpec(
            topStartDp = attached,
            topEndDp = outer,
            bottomStartDp = attached,
            bottomEndDp = outer,
            spineStripeWidthDp = stripe,
            spineOnLeft = true,
        )
    } else {
        QuickNoteCardCornerSpec(
            topStartDp = outer,
            topEndDp = attached,
            bottomStartDp = outer,
            bottomEndDp = attached,
            spineStripeWidthDp = stripe,
            spineOnLeft = false,
        )
    }
}

internal fun resolveQuickNoteCardCornerSpec(
    leftSide: Boolean,
    paper: Boolean,
): QuickNoteCardCornerSpec = resolveQuickNoteCardCornerSpec(
    leftSide = leftSide,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = false),
)

/**
 * Equal-peer dual-input focus arbitration (ISS-229):
 * Opening the quick-capture sticky note never auto-focuses or forces the soft keyboard up (P-1J8).
 * It unfolds quietly at handle height without stealing host composer focus or covering the screen;
 * the keyboard only opens when the user explicitly taps the note input box.
 */
internal fun shouldAutoFocusQuickNoteOnOpen(
    hostComposerFocused: Boolean,
    imeOpen: Boolean,
): Boolean = false

internal fun resolveQuickNoteIdleTimeoutMs(hasDraft: Boolean): Long =
    if (hasDraft) QUICK_NOTE_IDLE_WITH_DRAFT_MS else QUICK_NOTE_IDLE_EMPTY_MS

internal fun shouldPauseQuickNoteLifecycle(
    focused: Boolean,
    choosingProject: Boolean,
    confirmingSave: Boolean = false,
    dragging: Boolean = false,
): Boolean = focused || choosingProject || confirmingSave || dragging

internal fun resolveQuickNoteLifecyclePhase(
    elapsedIdleMs: Long,
    hasDraft: Boolean,
    paused: Boolean,
): QuickNoteLifecyclePhase {
    if (paused) return QuickNoteLifecyclePhase.Active
    val idleMs = resolveQuickNoteIdleTimeoutMs(hasDraft)
    val clampedElapsed = elapsedIdleMs.coerceAtLeast(0L)
    return when {
        clampedElapsed < idleMs -> QuickNoteLifecyclePhase.Idle
        clampedElapsed < idleMs + QUICK_NOTE_EXPIRING_DURATION_MS -> QuickNoteLifecyclePhase.Expiring
        else -> QuickNoteLifecyclePhase.Docked
    }
}

internal fun resolveQuickNotePhaseVisualSpec(
    phase: QuickNoteLifecyclePhase,
    leftSide: Boolean,
    reduceMotion: Boolean,
): QuickNotePhaseVisualSpec {
    val edgeSign = if (leftSide) -1f else 1f
    return when (phase) {
        QuickNoteLifecyclePhase.Active, QuickNoteLifecyclePhase.Idle -> QuickNotePhaseVisualSpec(
            targetAlpha = 1f,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = 0f,
            nudgeCount = 0,
        )
        QuickNoteLifecyclePhase.Expiring -> QuickNotePhaseVisualSpec(
            targetAlpha = QUICK_NOTE_EXPIRING_ALPHA,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = if (reduceMotion) 0f else QUICK_NOTE_EXPIRING_NUDGE_DP,
            nudgeCount = if (reduceMotion) 0 else QUICK_NOTE_EXPIRING_NUDGE_COUNT,
        )
        QuickNoteLifecyclePhase.Docked -> QuickNotePhaseVisualSpec(
            targetAlpha = 0f,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = 0f,
            nudgeCount = 0,
        )
    }
}

/**
 * Pure two-pulse gentle edge-retraction nudge curve across the `3_000L` ms [QuickNoteLifecyclePhase.Expiring]
 * window (`progressFraction` in `0f..1f`). Always returns `0f` when [reduceMotion] is enabled.
 */
internal fun resolveQuickNoteExpiringNudgeDp(
    progressFraction: Float,
    leftSide: Boolean,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return 0f
    val p = progressFraction.coerceIn(0f, 1f)
    val edgeSign = if (leftSide) -1f else 1f
    fun pulse(start: Float, end: Float): Float {
        if (p <= start || p >= end) return 0f
        val t = (p - start) / (end - start)
        return sin(t * PI).toFloat()
    }
    val intensity = maxOf(pulse(0.12f, 0.42f), pulse(0.54f, 0.84f))
    return edgeSign * QUICK_NOTE_EXPIRING_NUDGE_DP * intensity
}

internal fun resolveQuickNoteSwipeOffsetPx(
    leftSide: Boolean,
    rawDragDxPx: Float,
): Float = if (leftSide) {
    rawDragDxPx.coerceAtMost(0f)
} else {
    rawDragDxPx.coerceAtLeast(0f)
}

internal fun shouldDismissQuickNoteBySwipe(
    leftSide: Boolean,
    totalDragDxPx: Float,
    density: Float,
    velocityXPxPerSec: Float = 0f,
): Boolean {
    val d = density.coerceAtLeast(0.5f)
    val thresholdPx = QUICK_NOTE_SWIPE_DISMISS_THRESHOLD_DP * d
    val towardEdgePx = if (leftSide) -totalDragDxPx else totalDragDxPx
    val towardEdgeVelDp = (if (leftSide) -velocityXPxPerSec else velocityXPxPerSec) / d
    return towardEdgePx >= thresholdPx ||
        (towardEdgePx >= thresholdPx * 0.5f && towardEdgeVelDp >= QUICK_NOTE_SWIPE_FLICK_VELOCITY_DP)
}

internal fun shouldShowQuickNoteDraftBead(
    captureOpen: Boolean,
    draftText: String,
): Boolean = !captureOpen && draftText.isNotBlank()

/**
 * Pure spatial classifier deciding whether a touch at `(tapX, tapY)` falls in the middle chat
 * reading area outside all 4 active control zones (P-1JQ):
 * 1. Top chrome (`y < safeTopPx`)
 * 2. Quick-capture sticky note card (`cardLeft..cardRight`, `cardTop..cardBottom`)
 * 3. Visible edge handle beside the note (`handleLeft..handleRight`, `handleTop..handleBottom`)
 * 4. Bottom composer / soft keyboard (`y > viewportHeightPx - max(chatBottomPx, imeBottomPx)`)
 *
 * Single taps in this non-control area cleanly dock the quick-capture note away without blocking
 * chat scrolling or interactions inside the 4 active control zones.
 */
internal fun isQuickNoteOutsideTapDismissZone(
    tapX: Float,
    tapY: Float,
    safeTopPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    cardLeftPx: Float,
    cardTopPx: Float,
    cardWidthPx: Float,
    cardHeightPx: Float,
    leftSide: Boolean,
    handleCenterYPx: Float,
    density: Float,
): Boolean {
    if (tapY < safeTopPx) return false
    val bottomControlTopPx = viewportHeightPx - maxOf(chatBottomPx, imeBottomPx)
    if (tapY > bottomControlTopPx) return false
    if (tapX in cardLeftPx..(cardLeftPx + cardWidthPx) &&
        tapY in cardTopPx..(cardTopPx + cardHeightPx)
    ) {
        return false
    }
    val d = density.coerceAtLeast(0.5f)
    val handleW = EDGE_HANDLE_CAPTURE_OPEN_HIT_WIDTH_DP * d
    val handleH = EDGE_HANDLE_HIT_HEIGHT_DP * d
    val handleLeft = if (leftSide) 0f else (viewportWidthPx - handleW).coerceAtLeast(0f)
    val handleTop = handleCenterYPx - handleH / 2f
    if (tapX in handleLeft..(handleLeft + handleW) &&
        tapY in handleTop..(handleTop + handleH)
    ) {
        return false
    }
    return true
}
