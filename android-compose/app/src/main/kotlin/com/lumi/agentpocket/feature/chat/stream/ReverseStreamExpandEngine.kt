package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.runtime.MutableFloatState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure scroll-compensation and viewport-aware anchoring math for collapsible cards inside a
 * `LazyColumn(reverseLayout = true)`.
 *
 * Sign proof for `reverseLayout = true`:
 * - Index `0` is pinned to the bottom edge; increasing scroll offset (`dispatchRawDelta(+delta)`)
 *   advances the viewport UP toward older items, shifting rendered content DOWN on screen by `+delta`.
 * - When a card expands (`deltaHeightPx > 0`), `reverseLayout = true` keeps its bottom edge fixed
 *   and pushes its top header UP by `deltaHeightPx`. Calling `dispatchRawDelta(+deltaHeightPx)` in
 *   the SAME animation frame (before Compose layout/draw) shifts content DOWN by `deltaHeightPx`,
 *   yielding 0-frame phase lag and 0px top-edge jitter.
 * - When the list is already pinned at the bottom (`index == 0, offset <= slop`), expanding a bottom
 *   bubble that fits within the safe reading viewport absorbs growth upward (`ratio == 0f`), keeping
 *   the full expanded bubble visible above the composer without pushing content under the composer or
 *   falsely triggering the floating jump pill.
 */
internal enum class CollapseAnchorMode {
    /**
     * Unified upward collapse ("直接往上收起"):
     * keeps the card's top header anchored in place when visible (`topPx >= safeTopPx`), or
     * smoothly absorbs the scrolled-off top portion first so the collapsed header lands cleanly
     * at `safeTopPx` (clamped by `firstVisibleItemScrollOffsetPx` when `firstVisibleItemIndex == 0`).
     */
    KEEP_TOP,
    /** Preserve the card's bottom edge so the content immediately below (e.g. reply line 1) stays frozen in place. */
    KEEP_BOTTOM,
    /** Mid-read sticky collapse alias sharing the same upward collapse & safeTop landing math as [KEEP_TOP]. */
    STICKY_MID_READ
}

internal object ReverseStreamExpandCompensation {
    const val JUMP_PILL_OFFSET_THRESHOLD_PX = 160
    const val OUTLINE_JUMP_CLEARANCE_DP = 80

    /**
     * Computes `LazyListState.animateScrollToItem(index, scrollOffset)` offset for a
     * `reverseLayout = true` message stream so outline / previous-question jumps land cleanly
     * above the bottom-right floating jump bar (`↑ 上一问 | 目录 | ↓ 最新`) instead of underneath it.
     *
     * Sign proof (`reverseLayout = true`): positive `scrollOffset` is forward scroll (toward older
     * items, shifting content DOWN below the bottom edge); negative `scrollOffset` shifts the
     * target item UP into the readable viewport by `clearancePx` above `bottomContentPadding`.
     */
    fun resolveReverseStreamJumpScrollOffsetPx(
        targetReverseIndex: Int,
        pureReadingMode: Boolean,
        clearancePx: Int
    ): Int = if (targetReverseIndex > 0 && !pureReadingMode && clearancePx > 0) -clearancePx else 0

    data class ViewportMetrics(
        val viewportHeightPx: Float,
        val safeTopPx: Float,
        val safeBottomPx: Float,
        val isPinnedAtBottom: Boolean,
        val firstVisibleItemIndex: Int,
        val firstVisibleItemScrollOffsetPx: Int
    )

    data class CardBoundsInViewport(
        val topPx: Float,
        val bottomPx: Float
    )

    /**
     * Computes a constant scroll compensation ratio in `[0f, 1f]` for an expand transition:
     * - `1f`: 100% top-anchored downward expansion (history browsing or cards with ample space below).
     * - `0f`: 100% bottom-anchored upward expansion (bottom-pinned bubble that fits in safe viewport).
     * - `(0f, 1f)`: Smooth uniform bidirectional split so an oversized bottom bubble rises cleanly
     *   to `safeTopPx` and never pushes its first lines above the top floating bar.
     */
    fun computeExpandCompensationRatio(
        totalGrowthPx: Int,
        cardBounds: CardBoundsInViewport?,
        viewport: ViewportMetrics,
        bottomSlopPx: Float
    ): Float {
        if (totalGrowthPx <= 0) return 0f
        if (!viewport.isPinnedAtBottom) return 1f
        if (cardBounds == null) return 1f
        val rawBelowSpace = (viewport.safeBottomPx - cardBounds.bottomPx).coerceAtLeast(0f)
        val effectiveBelowSpace = if (rawBelowSpace <= bottomSlopPx) 0f else rawBelowSpace
        val aboveSpace = (cardBounds.topPx - viewport.safeTopPx).coerceAtLeast(0f)
        val overflowBelow = (totalGrowthPx.toFloat() - effectiveBelowSpace).coerceAtLeast(0f)
        val upwardAbsorb = min(overflowBelow, aboveSpace)
        val compensatePx = (totalGrowthPx.toFloat() - upwardAbsorb).coerceAtLeast(0f)
        return (compensatePx / totalGrowthPx.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Computes desired cumulative scroll compensation for an expand frame, dynamically re-evaluating
     * the ratio when live measured growth exceeds the initial pre-measured estimate (e.g. heavy
     * multi-paragraph thoughts or late-mounted bottom collapse pill) so extra height past `safeTopPx`
     * is 100% compensated downward instead of pushing the header out of view.
     */
    fun computeDynamicExpandDesiredScrollPx(
        cumulativeHeightDeltaPx: Int,
        initialTotalGrowthPx: Int,
        liveTotalGrowthPx: Int,
        cardBounds: CardBoundsInViewport?,
        viewport: ViewportMetrics,
        bottomSlopPx: Float
    ): Float {
        if (cumulativeHeightDeltaPx <= 0) return 0f
        val effectiveGrowth = maxOf(initialTotalGrowthPx, liveTotalGrowthPx)
        val effectiveRatio = computeExpandCompensationRatio(
            totalGrowthPx = effectiveGrowth,
            cardBounds = cardBounds,
            viewport = viewport,
            bottomSlopPx = bottomSlopPx
        )
        return cumulativeHeightDeltaPx.toFloat() * effectiveRatio
    }

    /**
     * Highest Y coordinate the card header is allowed to reach during and after an expand transition.
     * Preserves `cardBounds.topPx` when not pinned at bottom, and guarantees a visible header
     * (`cardBounds.topPx >= viewport.safeTopPx`) never rises above `viewport.safeTopPx`.
     */
    fun computeExpandAnchorTargetTopPx(
        totalGrowthPx: Int,
        cardBounds: CardBoundsInViewport?,
        viewport: ViewportMetrics,
        bottomSlopPx: Float
    ): Float? {
        if (cardBounds == null) return null
        if (!viewport.isPinnedAtBottom || totalGrowthPx <= 0) return cardBounds.topPx
        val ratio = computeExpandCompensationRatio(
            totalGrowthPx = totalGrowthPx,
            cardBounds = cardBounds,
            viewport = viewport,
            bottomSlopPx = bottomSlopPx
        )
        val upwardAbsorb = totalGrowthPx.toFloat() * (1f - ratio)
        val minAllowedTop = min(cardBounds.topPx, viewport.safeTopPx)
        return (cardBounds.topPx - upwardAbsorb).coerceAtLeast(minAllowedTop)
    }

    /**
     * Computes additional positive scroll compensation needed after Compose layout if the card's
     * measured header top drifted above [targetTopPx]. Returns `0f` when already at or below target.
     */
    fun computePostLayoutExpandCorrectionPx(
        actualTopPx: Float,
        targetTopPx: Float,
        tolerancePx: Float = 1f
    ): Float {
        val driftUpPx = targetTopPx - actualTopPx
        return if (driftUpPx > tolerancePx) driftUpPx else 0f
    }

    /**
     * Clamps the raw return value from `LazyListState.dispatchRawDelta(requestedDeltaPx)` to the
     * same sign and magnitude bound so consumed accounting stays strictly monotonic.
     */
    fun clampConsumedScrollDelta(requestedDeltaPx: Float, rawConsumedPx: Float): Float = when {
        requestedDeltaPx > 0f -> rawConsumedPx.coerceIn(0f, requestedDeltaPx)
        requestedDeltaPx < 0f -> rawConsumedPx.coerceIn(requestedDeltaPx, 0f)
        else -> 0f
    }

    /**
     * Tracks cumulative desired vs. actually consumed scroll pixels across multi-frame transitions.
     * Early-frame truncations (when `LazyListState.dispatchRawDelta` returns `0f` or a partial value
     * before item growth fills the viewport / unlocks `canScrollForward`) remain owed and are
     * carried forward automatically to subsequent frames and the post-layout settle pass.
     */
    class ScrollCompensationLedger {
        var appliedScrollPx: Float = 0f
            private set

        fun nextDeltaToRequest(desiredCumulativeScrollPx: Float): Float {
            val delta = desiredCumulativeScrollPx - appliedScrollPx
            return if (abs(delta) >= 0.5f) delta else 0f
        }

        fun recordConsumed(requestedDeltaPx: Float, rawConsumedPx: Float): Float {
            val consumed = clampConsumedScrollDelta(requestedDeltaPx, rawConsumedPx)
            appliedScrollPx += consumed
            return consumed
        }
    }

    /**
     * Computes a constant scroll compensation ratio in `[0f, 1f]` for a collapse transition:
     * - [CollapseAnchorMode.KEEP_TOP] / [CollapseAnchorMode.STICKY_MID_READ]: unified upward collapse.
     *   - When the header is in view (`cardBounds.topPx >= safeTopPx`), `ratio == 1f` (subject to
     *     the bottom scroll-offset floor when `firstVisibleItemIndex == 0`), keeping the header
     *     pinned in place while the bottom edge rolls cleanly upward.
     *   - When the header has scrolled above `safeTopPx` (mid-read sticky bar or bottom micro-pill),
     *     absorbs `hiddenTop = safeTopPx - cardBounds.topPx` first so the collapsed header lands
     *     at `safeTopPx` whenever `hiddenTop <= totalShrinkPx`, and returns `0f` without pulling
     *     content backward if the card has nearly left the top of the viewport (`hiddenTop > totalShrinkPx`).
     * - [CollapseAnchorMode.KEEP_BOTTOM]: always `0f`, letting `reverseLayout = true` naturally hold
     *   the card's bottom edge stationary in place.
     */
    fun computeCollapseCompensationRatio(
        totalShrinkPx: Int,
        cardBounds: CardBoundsInViewport?,
        viewport: ViewportMetrics,
        anchorMode: CollapseAnchorMode = CollapseAnchorMode.KEEP_TOP
    ): Float {
        if (totalShrinkPx <= 0) return 0f
        if (anchorMode == CollapseAnchorMode.KEEP_BOTTOM) return 0f
        if (viewport.isPinnedAtBottom && viewport.firstVisibleItemScrollOffsetPx <= 0) return 0f
        val shrinkF = totalShrinkPx.toFloat()
        val desiredCompensate = when (anchorMode) {
            CollapseAnchorMode.KEEP_TOP,
            CollapseAnchorMode.STICKY_MID_READ -> {
                if (cardBounds == null) {
                    shrinkF
                } else {
                    val hiddenTop = (viewport.safeTopPx - cardBounds.topPx).coerceAtLeast(0f)
                    (shrinkF - hiddenTop).coerceAtLeast(0f)
                }
            }
            CollapseAnchorMode.KEEP_BOTTOM -> 0f
        }
        val cappedCompensate = if (viewport.firstVisibleItemIndex == 0) {
            min(desiredCompensate, viewport.firstVisibleItemScrollOffsetPx.coerceAtLeast(0).toFloat())
        } else {
            desiredCompensate
        }
        return (cappedCompensate / shrinkF).coerceIn(0f, 1f)
    }

    /**
     * Vertical child placement offset inside a clipping collapsible body during collapse.
     * Always returns `0` so body content stays top-aligned while the bottom edge rolls cleanly
     * upward into the header bar.
     */
    @Suppress("UNUSED_PARAMETER")
    fun computeCollapseContentOffsetYPx(
        naturalHeightPx: Int,
        currentHeightPx: Int,
        anchorMode: CollapseAnchorMode?
    ): Int = 0

    /**
     * Cumulative-rounding frame scroll delta (zero net drift over multi-frame transitions).
     */
    fun computeFrameScrollDeltaPx(
        cumulativeHeightDeltaPx: Int,
        compensationRatio: Float,
        appliedScrollPx: Int
    ): Int {
        if (compensationRatio <= 0f) return 0
        val desiredCumulative = (cumulativeHeightDeltaPx * compensationRatio).roundToInt()
        return desiredCumulative - appliedScrollPx
    }

    /**
     * Shared visibility decision for the floating jump pill / paper bookmark tab.
     * Suppresses the bottom-offset-only trigger right after an in-place bottom card expand so the
     * pill never pops up on top of the freshly expanded bubble, while still surfacing immediately
     * when hidden updates arrive, when `index > 0`, or after user drag.
     */
    fun shouldShowJumpPill(
        hasHiddenUpdates: Boolean,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffsetPx: Int,
        suppressBottomOffsetOnly: Boolean
    ): Boolean {
        if (hasHiddenUpdates) return true
        if (firstVisibleItemIndex > 0) return true
        if (suppressBottomOffsetOnly) return false
        return firstVisibleItemScrollOffsetPx > JUMP_PILL_OFFSET_THRESHOLD_PX
    }

    fun computeScrollDeltaPx(
        previousHeightPx: Int,
        newHeightPx: Int,
        isCompensating: Boolean,
        expectedExpanding: Boolean
    ): Float {
        if (!isCompensating) return 0f
        if (previousHeightPx <= 0 || newHeightPx <= 0) return 0f
        val delta = newHeightPx - previousHeightPx
        if (delta == 0) return 0f
        if (expectedExpanding && delta < 0) return 0f
        if (!expectedExpanding && delta > 0) return 0f
        return delta.toFloat()
    }

    /**
     * Tracks multi-frame animated height transitions of a collapsible card while ignoring initial
     * layout measurements, recycled mounts, and post-settle streaming reflows.
     */
    class HeightDeltaTracker {
        var lastHeightPx: Int = 0
            private set
        var compensating: Boolean = false
            private set
        var expectedExpanding: Boolean = false
            private set

        fun reset() {
            lastHeightPx = 0
            compensating = false
            expectedExpanding = false
        }

        fun beginTransition(expanding: Boolean) {
            expectedExpanding = expanding
            compensating = true
        }

        fun endTransition() {
            compensating = false
        }

        fun onMeasuredHeight(newHeightPx: Int): Float {
            if (newHeightPx <= 0) return 0f
            val prev = lastHeightPx
            lastHeightPx = newHeightPx
            return computeScrollDeltaPx(
                previousHeightPx = prev,
                newHeightPx = newHeightPx,
                isCompensating = compensating,
                expectedExpanding = expectedExpanding
            )
        }
    }
}

internal interface ExpandCompensationSession {
    val compensationRatio: Float
    /** Applies a synchronized same-frame pixel scroll delta before Compose layout. Returns false if user drag took over. */
    fun applyFrameScrollDelta(deltaPx: Int): Boolean
    /**
     * Applies a synchronized same-frame pixel scroll delta and returns the actual scroll pixels
     * consumed by `LazyListState.dispatchRawDelta`, or `null` if user drag took over.
     */
    fun applyFrameScrollDeltaConsumed(deltaPx: Float): Float? =
        if (applyFrameScrollDelta(deltaPx.roundToInt())) deltaPx else null
    /**
     * Computes cumulative desired scroll compensation for the current expand frame, dynamically
     * re-evaluating the ratio whenever live measured growth exceeds the initial estimate.
     */
    fun computeDesiredScrollPx(cumulativeHeightDeltaPx: Int, liveTotalGrowthPx: Int): Float =
        cumulativeHeightDeltaPx * compensationRatio
    /**
     * Post-layout anchor guard (expand only): measures actual card top in viewport and returns
     * any positive scroll delta required so the header never settles above its anchored target top.
     */
    fun computePostLayoutAnchorCorrectionPx(liveTotalGrowthPx: Int): Float = 0f
    fun finish(totalAppliedScrollPx: Int, completed: Boolean)
}

internal interface ReverseStreamExpandCompensator {
    fun updateViewportCoordinates(coords: LayoutCoordinates)
    fun beginExpandTransition(
        totalGrowthPx: Int,
        cardCoords: LayoutCoordinates?,
        liveCardCoordsProvider: (() -> LayoutCoordinates?)? = null
    ): ExpandCompensationSession
    fun beginCollapseTransition(
        totalShrinkPx: Int,
        cardCoords: LayoutCoordinates?,
        anchorMode: CollapseAnchorMode = CollapseAnchorMode.KEEP_TOP
    ): ExpandCompensationSession
}

internal val LocalReverseStreamExpandCompensator =
    staticCompositionLocalOf<ReverseStreamExpandCompensator?> { null }

/**
 * Coordinates same-frame height & scroll updates (`dispatchRawDelta` inside `withFrameNanos`,
 * strictly prior to Compose Measure/Layout/Draw) so expanding or collapsing any card inside a
 * `LazyColumn(reverseLayout = true)` has zero 1-frame phase lag and never fights user touch drags.
 */
@Composable
internal fun rememberReverseStreamExpandCompensator(
    listState: LazyListState,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
    onExpandReadingShift: (scrolledOffBottom: Boolean, returnedToBottom: Boolean) -> Unit
): ReverseStreamExpandCompensator {
    val density = LocalDensity.current
    val topSafeMarginPx by rememberUpdatedState(with(density) { (topContentPadding + 8.dp).toPx() })
    val bottomPaddingPx by rememberUpdatedState(with(density) { bottomContentPadding.toPx() })
    val bottomSlopPx by rememberUpdatedState(with(density) { 48.dp.toPx() })
    val onReadingShift by rememberUpdatedState(onExpandReadingShift)
    val viewportRef = remember(listState) { arrayOfNulls<LayoutCoordinates>(1) }

    return remember(listState) {
        object : ReverseStreamExpandCompensator {
            override fun updateViewportCoordinates(coords: LayoutCoordinates) {
                viewportRef[0] = coords
            }

            private fun snapshotViewport(): ReverseStreamExpandCompensation.ViewportMetrics {
                val vp = viewportRef[0]
                val vpHeight = if (vp != null && vp.isAttached) {
                    vp.size.height.toFloat()
                } else {
                    listState.layoutInfo.viewportSize.height.toFloat()
                }
                val idx = listState.firstVisibleItemIndex
                val off = listState.firstVisibleItemScrollOffset
                val safeTop = topSafeMarginPx.coerceIn(0f, vpHeight)
                val safeBottom = (vpHeight - bottomPaddingPx).coerceIn(safeTop, vpHeight)
                return ReverseStreamExpandCompensation.ViewportMetrics(
                    viewportHeightPx = vpHeight,
                    safeTopPx = safeTop,
                    safeBottomPx = safeBottom,
                    isPinnedAtBottom = StreamScrollAnchor.isAtBottom(idx, off),
                    firstVisibleItemIndex = idx,
                    firstVisibleItemScrollOffsetPx = off
                )
            }

            private fun measureCardBounds(cardCoords: LayoutCoordinates?): ReverseStreamExpandCompensation.CardBoundsInViewport? {
                val vp = viewportRef[0] ?: return null
                val card = cardCoords ?: return null
                if (!vp.isAttached || !card.isAttached) return null
                return runCatching {
                    val rect = vp.localBoundingBoxOf(card, clipBounds = false)
                    ReverseStreamExpandCompensation.CardBoundsInViewport(
                        topPx = rect.top,
                        bottomPx = rect.bottom
                    )
                }.getOrNull()
            }

            private fun createSession(
                ratio: Float,
                wasPinnedAtBottom: Boolean,
                isExpanding: Boolean,
                initialGrowthPx: Int = 0,
                initialBounds: ReverseStreamExpandCompensation.CardBoundsInViewport? = null,
                initialViewport: ReverseStreamExpandCompensation.ViewportMetrics? = null,
                liveCardCoordsProvider: (() -> LayoutCoordinates?)? = null
            ): ExpandCompensationSession = object : ExpandCompensationSession {
                override val compensationRatio: Float = ratio

                override fun applyFrameScrollDelta(deltaPx: Int): Boolean {
                    if (deltaPx == 0) return true
                    if (listState.isScrollInProgress) return false
                    listState.dispatchRawDelta(deltaPx.toFloat())
                    return true
                }

                override fun applyFrameScrollDeltaConsumed(deltaPx: Float): Float? {
                    if (deltaPx == 0f) return 0f
                    if (listState.isScrollInProgress) return null
                    val rawConsumed = listState.dispatchRawDelta(deltaPx)
                    return ReverseStreamExpandCompensation.clampConsumedScrollDelta(deltaPx, rawConsumed)
                }

                override fun computeDesiredScrollPx(
                    cumulativeHeightDeltaPx: Int,
                    liveTotalGrowthPx: Int
                ): Float {
                    if (!isExpanding || initialViewport == null) {
                        return cumulativeHeightDeltaPx.toFloat() * ratio
                    }
                    return ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
                        cumulativeHeightDeltaPx = cumulativeHeightDeltaPx,
                        initialTotalGrowthPx = initialGrowthPx,
                        liveTotalGrowthPx = liveTotalGrowthPx,
                        cardBounds = initialBounds,
                        viewport = initialViewport,
                        bottomSlopPx = bottomSlopPx
                    )
                }

                override fun computePostLayoutAnchorCorrectionPx(liveTotalGrowthPx: Int): Float {
                    if (!isExpanding || initialViewport == null) return 0f
                    val liveBounds = measureCardBounds(liveCardCoordsProvider?.invoke()) ?: return 0f
                    val effectiveGrowth = maxOf(initialGrowthPx, liveTotalGrowthPx)
                    val targetTop = ReverseStreamExpandCompensation.computeExpandAnchorTargetTopPx(
                        totalGrowthPx = effectiveGrowth,
                        cardBounds = initialBounds,
                        viewport = initialViewport,
                        bottomSlopPx = bottomSlopPx
                    ) ?: initialViewport.safeTopPx
                    return ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                        actualTopPx = liveBounds.topPx,
                        targetTopPx = targetTop
                    )
                }

                override fun finish(totalAppliedScrollPx: Int, completed: Boolean) {
                    if (!completed) return
                    val nowAtBottom = StreamScrollAnchor.isAtBottom(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset
                    )
                    if (isExpanding && totalAppliedScrollPx > 0 && wasPinnedAtBottom && !nowAtBottom) {
                        onReadingShift(true, false)
                    } else if (!isExpanding && nowAtBottom && (totalAppliedScrollPx < 0 || !wasPinnedAtBottom)) {
                        onReadingShift(false, true)
                    }
                }
            }

            override fun beginExpandTransition(
                totalGrowthPx: Int,
                cardCoords: LayoutCoordinates?,
                liveCardCoordsProvider: (() -> LayoutCoordinates?)?
            ): ExpandCompensationSession {
                val vp = snapshotViewport()
                val bounds = measureCardBounds(cardCoords)
                val ratio = ReverseStreamExpandCompensation.computeExpandCompensationRatio(
                    totalGrowthPx = totalGrowthPx,
                    cardBounds = bounds,
                    viewport = vp,
                    bottomSlopPx = bottomSlopPx
                )
                return createSession(
                    ratio = ratio,
                    wasPinnedAtBottom = vp.isPinnedAtBottom,
                    isExpanding = true,
                    initialGrowthPx = totalGrowthPx,
                    initialBounds = bounds,
                    initialViewport = vp,
                    liveCardCoordsProvider = liveCardCoordsProvider ?: { cardCoords }
                )
            }

            override fun beginCollapseTransition(
                totalShrinkPx: Int,
                cardCoords: LayoutCoordinates?,
                anchorMode: CollapseAnchorMode
            ): ExpandCompensationSession {
                val vp = snapshotViewport()
                val bounds = measureCardBounds(cardCoords)
                val ratio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
                    totalShrinkPx = totalShrinkPx,
                    cardBounds = bounds,
                    viewport = vp,
                    anchorMode = anchorMode
                )
                return createSession(ratio = ratio, wasPinnedAtBottom = vp.isPinnedAtBottom, isExpanding = false)
            }
        }
    }
}

/**
 * Zero-phase-lag collapsible body container for disclosure cards (`ModelThoughtsCard`,
 * `CollapseTaggedBlockCard`) inside a `LazyColumn(reverseLayout = true)`.
 *
 * Pre-measures full natural body height at locked `0px` on frame 0, then steps height and
 * synchronized `dispatchRawDelta` together inside `withFrameNanos` before each layout pass.
 */
@Composable
internal fun AnchoredCollapsibleBody(
    expanded: Boolean,
    stateKey: Any,
    cardCoordsProvider: () -> LayoutCoordinates?,
    collapseAnchorModeProvider: () -> CollapseAnchorMode = { CollapseAnchorMode.KEEP_TOP },
    expandDurationMs: Int = 220,
    collapseDurationMs: Int = 190,
    paperCrease: MutableFloatState? = null,
    content: @Composable () -> Unit
) {
    val compensator = LocalReverseStreamExpandCompensator.current
    var settledExpanded by remember(stateKey) { mutableStateOf(expanded) }
    var renderContent by remember(stateKey) { mutableStateOf(expanded) }
    var animatingHeightPx by remember(stateKey) { mutableIntStateOf(-1) }
    var bodyAlpha by remember(stateKey) { mutableFloatStateOf(if (expanded) 1f else 0f) }
    var activeCollapseAnchorMode by remember(stateKey) { mutableStateOf<CollapseAnchorMode?>(null) }
    val heightRef = remember(stateKey) { IntArray(1) }

    if (expanded != settledExpanded) {
        if (expanded) {
            if (!renderContent) {
                renderContent = true
                if (animatingHeightPx < 0) animatingHeightPx = 0
                bodyAlpha = 0f
            }
        } else {
            if (renderContent && animatingHeightPx < 0) {
                val curH = heightRef[0]
                if (curH > 0) {
                    animatingHeightPx = curH
                } else {
                    renderContent = false
                    settledExpanded = false
                    bodyAlpha = 0f
                }
            }
        }
    }

    LaunchedEffect(stateKey, expanded, paperCrease) {
        val timeScale = if (paperCrease != null) coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f else 1f
        if (expanded == settledExpanded && animatingHeightPx < 0) {
            renderContent = expanded
            bodyAlpha = if (expanded) 1f else 0f
            activeCollapseAnchorMode = null
            return@LaunchedEffect
        }
        if (expanded) {
            activeCollapseAnchorMode = null
            renderContent = true
            val startH = animatingHeightPx.coerceAtLeast(0)
            animatingHeightPx = startH
            var startNs = withFrameNanos { it }
            var targetH = heightRef[0]
            var waitFrames = 0
            while (targetH <= 0 && waitFrames < 6) {
                startNs = withFrameNanos { it }
                targetH = heightRef[0]
                waitFrames++
            }
            val growthPx = (targetH - startH).coerceAtLeast(0)
            if (growthPx <= 0) {
                animatingHeightPx = -1
                bodyAlpha = 1f
                settledExpanded = true
                return@LaunchedEffect
            }
            val session = compensator?.beginExpandTransition(
                totalGrowthPx = growthPx,
                cardCoords = cardCoordsProvider(),
                liveCardCoordsProvider = cardCoordsProvider
            )
            val ledger = ReverseStreamExpandCompensation.ScrollCompensationLedger()
            val durationNs = expandDurationMs.coerceAtLeast(1) * 1_000_000L * timeScale
            var lastLiveTargetH = targetH
            var scrollStopped = false
            var completed = false
            try {
                while (true) {
                    val raw = if (durationNs <= 0f) 1f else withFrameNanos {
                        ((it - startNs) / durationNs).coerceIn(0f, 1f)
                    }
                    paperCrease?.floatValue = PaperMotion.crease(raw * expandDurationMs, expanding = true)
                    val eased = FastOutSlowInEasing.transform(raw)
                    val liveTargetH = heightRef[0].takeIf { it > 0 } ?: lastLiveTargetH
                    lastLiveTargetH = maxOf(lastLiveTargetH, liveTargetH)
                    val nextH = (startH + (liveTargetH - startH) * eased).roundToInt().coerceAtLeast(0)
                    animatingHeightPx = nextH
                    bodyAlpha = (raw / 0.72f).coerceIn(0f, 1f)
                    if (session != null && !scrollStopped) {
                        val liveTotalGrowth = (liveTargetH - startH).coerceAtLeast(growthPx)
                        val desiredScroll = session.computeDesiredScrollPx(
                            cumulativeHeightDeltaPx = nextH - startH,
                            liveTotalGrowthPx = liveTotalGrowth
                        )
                        val deltaScroll = ledger.nextDeltaToRequest(desiredScroll)
                        if (deltaScroll != 0f) {
                            Snapshot.sendApplyNotifications()
                            val consumed = session.applyFrameScrollDeltaConsumed(deltaScroll)
                            if (consumed != null) {
                                ledger.recordConsumed(deltaScroll, consumed)
                            } else {
                                scrollStopped = true
                            }
                        }
                    }
                    if (raw >= 1f) break
                }

                // Release height lock so final natural height and card coordinates settle before
                // draining any early/final-frame truncated scroll debt or upward header drift.
                animatingHeightPx = -1
                bodyAlpha = 1f

                if (session != null && !scrollStopped) {
                    for (pass in 0 until 3) {
                        withFrameNanos { }
                        if (scrollStopped) break
                        val settledTargetH = heightRef[0].takeIf { it > 0 } ?: lastLiveTargetH
                        val settledGrowth = (settledTargetH - startH).coerceAtLeast(growthPx)
                        val desiredTotal = session.computeDesiredScrollPx(
                            cumulativeHeightDeltaPx = settledGrowth,
                            liveTotalGrowthPx = settledGrowth
                        )
                        val debtDelta = ledger.nextDeltaToRequest(desiredTotal).coerceAtLeast(0f)
                        val guardDelta = session.computePostLayoutAnchorCorrectionPx(settledGrowth)
                        val correction = maxOf(debtDelta, guardDelta)
                        if (correction < 1f) break
                        val consumed = session.applyFrameScrollDeltaConsumed(correction)
                        if (consumed == null) {
                            scrollStopped = true
                            break
                        }
                        ledger.recordConsumed(correction, consumed)
                        if (consumed < 0.5f) break
                    }
                }
                completed = true
            } finally {
                paperCrease?.floatValue = 0f
                session?.finish(ledger.appliedScrollPx.roundToInt(), completed)
            }
            animatingHeightPx = -1
            bodyAlpha = 1f
            settledExpanded = true
        } else {
            val startH = if (animatingHeightPx >= 0) animatingHeightPx else heightRef[0]
            if (startH <= 0) {
                renderContent = false
                animatingHeightPx = -1
                bodyAlpha = 0f
                activeCollapseAnchorMode = null
                settledExpanded = false
                return@LaunchedEffect
            }
            val anchorMode = collapseAnchorModeProvider()
            activeCollapseAnchorMode = anchorMode
            animatingHeightPx = startH
            val session = compensator?.beginCollapseTransition(
                totalShrinkPx = startH,
                cardCoords = cardCoordsProvider(),
                anchorMode = anchorMode
            )
            val ledger = ReverseStreamExpandCompensation.ScrollCompensationLedger()
            val durationNs = collapseDurationMs.coerceAtLeast(1) * 1_000_000L * timeScale
            val startNs = if (timeScale == 0f) 0L else withFrameNanos { it }
            var scrollStopped = false
            var completed = false
            try {
                while (true) {
                    val raw = if (durationNs <= 0f) 1f else withFrameNanos {
                        ((it - startNs) / durationNs).coerceIn(0f, 1f)
                    }
                    paperCrease?.floatValue = PaperMotion.crease(raw * collapseDurationMs, expanding = false)
                    val eased = FastOutSlowInEasing.transform(raw)
                    val nextH = (startH * (1f - eased)).roundToInt().coerceAtLeast(0)
                    animatingHeightPx = nextH
                    bodyAlpha = (1f - (raw / 0.78f).coerceIn(0f, 1f))
                    if (session != null && !scrollStopped) {
                        val desiredScroll = (nextH - startH).toFloat() * session.compensationRatio
                        val deltaScroll = ledger.nextDeltaToRequest(desiredScroll)
                        if (deltaScroll != 0f) {
                            Snapshot.sendApplyNotifications()
                            val consumed = session.applyFrameScrollDeltaConsumed(deltaScroll)
                            if (consumed != null) {
                                ledger.recordConsumed(deltaScroll, consumed)
                            } else {
                                scrollStopped = true
                            }
                        }
                    }
                    if (raw >= 1f) break
                }
                completed = true
            } finally {
                paperCrease?.floatValue = 0f
                session?.finish(ledger.appliedScrollPx.roundToInt(), completed)
            }
            renderContent = false
            animatingHeightPx = -1
            bodyAlpha = 0f
            activeCollapseAnchorMode = null
            settledExpanded = false
        }
    }

    if (renderContent) {
        Layout(
            content = content,
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds()
                .graphicsLayer { alpha = if (paperCrease != null) 1f else bodyAlpha }
        ) { measurables, constraints ->
            val childConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
            val placeable = measurables.firstOrNull()?.measure(childConstraints)
            val naturalH = placeable?.height ?: 0
            heightRef[0] = naturalH
            val lockedH = animatingHeightPx
            val rawOutH = if (lockedH >= 0) lockedH else naturalH
            val outH = rawOutH.coerceIn(constraints.minHeight, constraints.maxHeight)
            val outW = placeable?.width ?: constraints.minWidth
            val contentOffsetY = if (lockedH >= 0) {
                ReverseStreamExpandCompensation.computeCollapseContentOffsetYPx(
                    naturalHeightPx = naturalH,
                    currentHeightPx = outH,
                    anchorMode = activeCollapseAnchorMode
                )
            } else {
                0
            }
            layout(outW, outH) {
                placeable?.placeRelative(0, contentOffsetY)
            }
        }
    }
}
