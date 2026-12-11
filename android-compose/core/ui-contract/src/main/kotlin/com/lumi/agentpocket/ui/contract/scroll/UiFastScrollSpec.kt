package com.lumi.agentpocket.ui.contract.scroll

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Skin-agnostic preview payload shown beside a fast-scroll thumb while scrubbing.
 */
@Immutable
public data class UiFastScrollPreview(
    val position: String,
    val title: String,
    val detail: String = "",
)

/**
 * Horizontal screen edge hosting an edge fast-scroll rail.
 */
public enum class UiFastScrollSide {
    LEFT,
    RIGHT,
}

/**
 * Horizontal touch gutter bounds in viewport pixel coordinates for edge drag scrubbing.
 */
@Immutable
public data class UiFastScrollGutterBounds(
    val leftPx: Float,
    val rightPx: Float,
) {
    public val widthPx: Float
        get() = (rightPx - leftPx).coerceAtLeast(0f)

    public fun containsX(xPx: Float): Boolean =
        xPx.isFinite() && widthPx > 0f && xPx in leftPx..rightPx

    public fun overlaps(other: UiFastScrollGutterBounds): Boolean =
        widthPx > 0f && other.widthPx > 0f && leftPx < other.rightPx && other.leftPx < rightPx
}

/**
 * Deterministic alignment, gutter, and preview-bubble placement spec for a left- or right-docked
 * edge fast scroller.
 */
@Immutable
public data class UiFastScrollPlacement(
    val side: UiFastScrollSide,
    val railBoxAlignment: Alignment,
    val railLineAlignment: Alignment,
    val thumbAlignment: Alignment,
    val bubbleAlignment: Alignment,
    val bubbleOffsetSign: Int,
    val bubbleScalePivotX: Float,
) {
    public val isLeft: Boolean
        get() = side == UiFastScrollSide.LEFT

    public val isRight: Boolean
        get() = side == UiFastScrollSide.RIGHT

    public fun bubbleOffsetXPx(hitWidthPx: Float, gapPx: Float): Float {
        val safeHit = hitWidthPx.takeIf(Float::isFinite)?.coerceAtLeast(0f) ?: 0f
        val safeGap = gapPx.takeIf(Float::isFinite)?.coerceAtLeast(0f) ?: 0f
        return bubbleOffsetSign * (safeHit + safeGap)
    }

    public fun startEdgePadding(inset: Dp): Dp =
        if (isLeft) inset.coerceAtLeast(0.dp) else 0.dp

    public fun endEdgePadding(inset: Dp): Dp =
        if (isRight) inset.coerceAtLeast(0.dp) else 0.dp

    public fun gutterDragBounds(viewportWidthPx: Float, hitWidthPx: Float): UiFastScrollGutterBounds {
        val safeViewport = viewportWidthPx.takeIf(Float::isFinite)?.coerceAtLeast(0f) ?: 0f
        val safeHit = hitWidthPx.takeIf(Float::isFinite)?.coerceIn(0f, safeViewport) ?: 0f
        return when (side) {
            UiFastScrollSide.LEFT -> UiFastScrollGutterBounds(leftPx = 0f, rightPx = safeHit)
            UiFastScrollSide.RIGHT -> UiFastScrollGutterBounds(leftPx = safeViewport - safeHit, rightPx = safeViewport)
        }
    }
}

/**
 * Strict left/right mutual exclusion against `EdgeArcHandle`:
 * - `edgeHandleLeft == true` (side handle on LEFT)  -> scroller on [UiFastScrollSide.RIGHT]
 * - `edgeHandleLeft == false` (side handle on RIGHT) -> scroller on [UiFastScrollSide.LEFT]
 */
public fun resolveUiFastScrollSide(edgeHandleLeft: Boolean): UiFastScrollSide =
    if (edgeHandleLeft) UiFastScrollSide.RIGHT else UiFastScrollSide.LEFT

public fun resolveUiFastScrollPlacement(side: UiFastScrollSide): UiFastScrollPlacement = when (side) {
    UiFastScrollSide.RIGHT -> UiFastScrollPlacement(
        side = UiFastScrollSide.RIGHT,
        railBoxAlignment = Alignment.CenterEnd,
        railLineAlignment = Alignment.CenterEnd,
        thumbAlignment = Alignment.TopEnd,
        bubbleAlignment = Alignment.TopEnd,
        bubbleOffsetSign = -1,
        bubbleScalePivotX = 1f,
    )

    UiFastScrollSide.LEFT -> UiFastScrollPlacement(
        side = UiFastScrollSide.LEFT,
        railBoxAlignment = Alignment.CenterStart,
        railLineAlignment = Alignment.CenterStart,
        thumbAlignment = Alignment.TopStart,
        bubbleAlignment = Alignment.TopStart,
        bubbleOffsetSign = 1,
        bubbleScalePivotX = 0f,
    )
}

/**
 * Ambient edge-scroller side resolved opposite the active `EdgeArcHandle` edge.
 * Defaults to [UiFastScrollSide.LEFT] matching `edgeHandleLeft = false` (handle on right).
 */
public val LocalUiFastScrollSide = staticCompositionLocalOf {
    resolveUiFastScrollSide(edgeHandleLeft = false)
}
