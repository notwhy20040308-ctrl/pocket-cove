@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor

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
    val safeSpan = (safeBottom - safeTop).coerceAtLeast(0f)
    val margin = minOf(EDGE_ARC_SAFE_MARGIN_DP * safeDensity, safeSpan * 0.1f)
    val pillW = (EDGE_INWARD_HUB_PILL_WIDTH_DP * safeDensity)
        .coerceAtMost((viewportWidth - margin * 2f).coerceAtLeast(1f))
    val nominalPillH = EDGE_INWARD_HUB_PILL_HEIGHT_DP * safeDensity
    val maxSinglePillH = (safeSpan - margin * 2f).coerceAtLeast(0f)
    val pillH = if (safeSpan > 0f) minOf(nominalPillH, maxSinglePillH) else 0f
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
 * Pure deterministic layout for the three peer Goal / Scheduled Tasks / Hub edge-arc pills:
 * returns `Triple(upperViewGoalPill, middleScheduledTasksPill, lowerOpenHubPill)` clamped cleanly
 * inside viewport safe bounds with zero overlap.
 */
internal fun resolveEdgeTriplePillLayouts(
    leftSide: Boolean,
    anchorY: Float,
    pullProgress: Float,
    viewportWidth: Float,
    safeTop: Float,
    safeBottom: Float,
    density: Float,
): Triple<EdgeHubPullPillLayout, EdgeHubPullPillLayout, EdgeHubPullPillLayout> {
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
    val stepPx = maxOf(EDGE_TRIPLE_PILL_VERTICAL_OFFSET_DP * safeDensity, base.height + 10f * safeDensity)
    val minCenterY = safeTop + margin + base.height / 2f
    val maxCenterY = (safeBottom - margin - base.height / 2f).coerceAtLeast(minCenterY)
    val minMidY = (minCenterY + stepPx).coerceAtMost(maxCenterY)
    val maxMidY = (maxCenterY - stepPx).coerceAtLeast(minMidY)
    val middleY = anchorY.coerceIn(minMidY, maxMidY)
    val upperY = (middleY - stepPx).coerceIn(minCenterY, maxCenterY)
    val lowerY = (middleY + stepPx).coerceIn(minCenterY, maxCenterY)
    return Triple(
        base.copy(centerY = upperY),
        base.copy(centerY = middleY),
        base.copy(centerY = lowerY),
    )
}

/**
 * Pure deterministic layout for `1..N` ordered vertical edge-arc peer pills:
 * - Preserves exact single/dual/triple layout contracts when safe viewport height accommodates
 *   full-height (`44dp`) pills cleanly.
 * - On shorter viewports (e.g., landscape or split-screen) and for `4+` slots, adaptively scales
 *   pill height and vertical step inside `[safeTop, safeBottom]` while preserving a positive gap
 *   strictly larger than the `1.08x` armed-pill scale expansion so adjacent pills never overlap.
 */
internal fun resolveEdgeOrderedPillLayouts(
    count: Int,
    leftSide: Boolean,
    anchorY: Float,
    pullProgress: Float,
    viewportWidth: Float,
    safeTop: Float,
    safeBottom: Float,
    density: Float,
): List<EdgeHubPullPillLayout> {
    if (count <= 0) return emptyList()
    if (count == 1) {
        return listOf(
            resolveEdgeHubPullPillLayout(
                leftSide = leftSide,
                anchorY = anchorY,
                pullProgress = pullProgress,
                viewportWidth = viewportWidth,
                safeTop = safeTop,
                safeBottom = safeBottom,
                density = density,
            ),
        )
    }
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
    val safeSpan = (safeBottom - safeTop).coerceAtLeast(0f)
    val margin = minOf(EDGE_ARC_SAFE_MARGIN_DP * safeDensity, safeSpan * 0.1f)
    val availableHeight = (safeSpan - margin * 2f).coerceAtLeast(0f)
    val nominalPillH = EDGE_INWARD_HUB_PILL_HEIGHT_DP * safeDensity
    val desiredStepPx = when (count) {
        2 -> maxOf(EDGE_DUAL_PILL_VERTICAL_OFFSET_DP * 2f * safeDensity, nominalPillH + 10f * safeDensity)
        3 -> maxOf(EDGE_TRIPLE_PILL_VERTICAL_OFFSET_DP * safeDensity, nominalPillH + 10f * safeDensity)
        else -> maxOf(EDGE_QUAD_PILL_VERTICAL_STEP_DP * safeDensity, nominalPillH + 10f * safeDensity)
    }
    val fullRequiredSpan = nominalPillH + (count - 1).toFloat() * desiredStepPx
    if (count == 2 && availableHeight >= fullRequiredSpan) {
        val (upper, lower) = resolveEdgeDualPillLayouts(
            leftSide = leftSide,
            anchorY = anchorY,
            pullProgress = pullProgress,
            viewportWidth = viewportWidth,
            safeTop = safeTop,
            safeBottom = safeBottom,
            density = safeDensity,
        )
        return listOf(upper, lower)
    }
    if (count == 3 && availableHeight >= fullRequiredSpan) {
        val (upper, middle, lower) = resolveEdgeTriplePillLayouts(
            leftSide = leftSide,
            anchorY = anchorY,
            pullProgress = pullProgress,
            viewportWidth = viewportWidth,
            safeTop = safeTop,
            safeBottom = safeBottom,
            density = safeDensity,
        )
        return listOf(upper, middle, lower)
    }

    // Reserve >= 14% of pill height + 1px integer-rounding buffer as inter-pill gap so even after
    // IntOffset rounding and EDGE_INWARD_HUB_ARMED_SCALE (1.08x) expansion, adjacent pills retain a
    // strictly positive gap. If the safe band physically cannot fit `count` readable non-overlapping
    // pills (e.g. an ultra-crushed viewport), return emptyList() so the overlay degrades cleanly.
    val gapFraction = 0.14f
    fun minArmedGapPx(h: Float): Float = ceil(h * gapFraction) + 1f
    val minTopPx = ceil(safeTop + margin)
    val safeBottomBound = floor(safeBottom - margin)
    val floorAvailable = (safeBottomBound - minTopPx).coerceAtLeast(0f)
    val fullPillH = floor(nominalPillH).coerceAtLeast(1f)
    val fullStepPx = ceil(desiredStepPx)
    val fullIntegerSpan = fullPillH + (count - 1).toFloat() * fullStepPx
    val minReadablePillH = maxOf(1f, floor(12f * safeDensity))
    val minPossibleSpan = count * minReadablePillH + (count - 1).toFloat() * minArmedGapPx(minReadablePillH)
    if (floorAvailable < minPossibleSpan) {
        return emptyList()
    }

    val minFullHeightSpan = count * fullPillH + (count - 1).toFloat() * minArmedGapPx(fullPillH)
    val pillH: Float
    val stepPx: Float
    when {
        floorAvailable >= fullIntegerSpan -> {
            pillH = fullPillH
            stepPx = fullStepPx
        }
        floorAvailable >= minFullHeightSpan -> {
            pillH = fullPillH
            stepPx = floor((floorAvailable - pillH) / (count - 1).toFloat())
        }
        else -> {
            var candidate = minOf(
                fullPillH,
                floor((floorAvailable - (count - 1).toFloat()) / (count + (count - 1).toFloat() * gapFraction)),
            )
            while (candidate > minReadablePillH &&
                count * candidate + (count - 1).toFloat() * minArmedGapPx(candidate) > floorAvailable
            ) {
                candidate -= 1f
            }
            if (candidate < minReadablePillH ||
                count * candidate + (count - 1).toFloat() * minArmedGapPx(candidate) > floorAvailable
            ) {
                return emptyList()
            }
            pillH = candidate
            stepPx = floor((floorAvailable - pillH) / (count - 1).toFloat())
        }
    }

    val stackHeight = pillH + (count - 1).toFloat() * stepPx
    val maxTopPx = (safeBottomBound - stackHeight).coerceAtLeast(minTopPx)
    val idealTopPx = floor(anchorY - stackHeight / 2f)
    val firstTopPx = idealTopPx.coerceIn(minTopPx, maxTopPx)
    return List(count) { idx ->
        val topPx = firstTopPx + idx * stepPx
        base.copy(centerY = topPx + pillH / 2f, height = pillH)
    }
}

/**
 * Shared single source of truth for effective edge-arc slots used by BOTH gesture classification/dispatch
 * ([EdgeArcHandle]) and overlay rendering ([EdgeArcDockOverlay]). When the safe band cannot fit all
 * desired peer slots without overlap, both gesture and rendering degrade together to `[OPEN_HUB]`.
 */
internal fun resolveEffectiveEdgeArcSlots(
    dualEntriesAvailable: Boolean,
    scheduledTasksAvailable: Boolean = false,
    docsAvailable: Boolean = false,
    leftSide: Boolean,
    anchorY: Float,
    viewportWidth: Float,
    safeTop: Float,
    safeBottom: Float,
    density: Float,
): List<EdgeArcDualTarget> {
    val desired = resolveEdgeArcSlots(
        dualEntriesAvailable = dualEntriesAvailable,
        scheduledTasksAvailable = scheduledTasksAvailable,
        docsAvailable = docsAvailable,
    )
    if (desired.size <= 1) return desired
    val fitted = resolveEdgeOrderedPillLayouts(
        count = desired.size,
        leftSide = leftSide,
        anchorY = anchorY,
        pullProgress = 1f,
        viewportWidth = viewportWidth,
        safeTop = safeTop,
        safeBottom = safeBottom,
        density = density,
    )
    return if (fitted.size == desired.size) desired else listOf(EdgeArcDualTarget.OPEN_HUB)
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
