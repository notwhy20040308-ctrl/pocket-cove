@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
 * - Preserves exact single/dual/triple layout contracts for counts `1..3`.
 * - For `4+` slots, stacks symmetrically around [anchorY] with `>= 10dp` inter-pill gap whenever
 *   safe viewport height permits, compressing step smoothly only inside very short viewports so
 *   all pills stay strictly clamped within `[safeTop, safeBottom]`.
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
    if (count == 2) {
        val (upper, lower) = resolveEdgeDualPillLayouts(
            leftSide = leftSide,
            anchorY = anchorY,
            pullProgress = pullProgress,
            viewportWidth = viewportWidth,
            safeTop = safeTop,
            safeBottom = safeBottom,
            density = density,
        )
        return listOf(upper, lower)
    }
    if (count == 3) {
        val (upper, middle, lower) = resolveEdgeTriplePillLayouts(
            leftSide = leftSide,
            anchorY = anchorY,
            pullProgress = pullProgress,
            viewportWidth = viewportWidth,
            safeTop = safeTop,
            safeBottom = safeBottom,
            density = density,
        )
        return listOf(upper, middle, lower)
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
    val margin = EDGE_ARC_SAFE_MARGIN_DP * safeDensity
    val minCenterY = safeTop + margin + base.height / 2f
    val maxCenterY = (safeBottom - margin - base.height / 2f).coerceAtLeast(minCenterY)
    val availableSpan = (maxCenterY - minCenterY).coerceAtLeast(0f)
    val desiredStepPx = maxOf(EDGE_QUAD_PILL_VERTICAL_STEP_DP * safeDensity, base.height + 10f * safeDensity)
    val stepPx = minOf(desiredStepPx, availableSpan / (count - 1).toFloat())
    val halfSpan = stepPx * (count - 1).toFloat() / 2f
    val minMidY = (minCenterY + halfSpan).coerceAtMost(maxCenterY)
    val maxMidY = (maxCenterY - halfSpan).coerceAtLeast(minMidY)
    val midY = anchorY.coerceIn(minMidY, maxMidY)
    return List(count) { idx ->
        val centerY = (midY + (idx - (count - 1) / 2f) * stepPx).coerceIn(minCenterY, maxCenterY)
        base.copy(centerY = centerY)
    }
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
