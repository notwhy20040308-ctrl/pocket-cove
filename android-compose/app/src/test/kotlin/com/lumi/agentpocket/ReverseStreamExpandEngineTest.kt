package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Regression suite for ISS-161: ensures long thoughts cards (1,600+ chars, expanded height > 1.5x
 * viewport) stay anchored inside the safe reading zone (`topPx >= safeTopPx`) across both Glass
 * and Paper skins even when `LazyListState.dispatchRawDelta` returns `0f` or partial consumption
 * before `LazyColumn(reverseLayout = true)` lays out the expanded height.
 */
class ReverseStreamExpandEngineTest {

    /**
     * Faithful 1D physical simulator of Compose `LazyColumn(reverseLayout = true)` where:
     * - `dispatchRawDelta(+delta)` executes BEFORE the current frame's Compose Layout pass, so
     *   `canScrollForward` and `maxScrollOffset` reflect the PREVIOUS frame's laid-out height.
     * - `commitLayout(cardBodyHeightPx)` advances layout to the current frame's height, keeping
     *   the card's bottom edge anchored by `scrollOffsetPx` and pushing its top edge upward by
     *   `(cardBodyHeightPx - scrollOffsetPx)`.
     */
    private class SimulatedReverseLazyColumn(
        private val viewportHeightPx: Float,
        private val topContentPaddingPx: Float,
        private val bottomContentPaddingPx: Float,
        private val initialContentHeightPx: Float,
        private val initialCardTopPx: Float,
        private val initialCardBottomPx: Float,
        private val initialScrollOffsetPx: Float = 0f
    ) {
        private var currentScrollOffsetPx: Float = initialScrollOffsetPx
        private var laidOutBodyHeightPx: Int = 0
        var dispatchCalls: Int = 0
            private set

        private val usableViewportPx: Float
            get() = (viewportHeightPx - topContentPaddingPx - bottomContentPaddingPx).coerceAtLeast(1f)

        val currentMaxScrollPx: Float
            get() = max(0f, (initialContentHeightPx + laidOutBodyHeightPx) - usableViewportPx)

        val currentCardTopPx: Float
            get() = initialCardTopPx - laidOutBodyHeightPx + (currentScrollOffsetPx - initialScrollOffsetPx)

        val currentCardBottomPx: Float
            get() = initialCardBottomPx + (currentScrollOffsetPx - initialScrollOffsetPx)

        val scrollOffsetPx: Float
            get() = currentScrollOffsetPx

        fun dispatchRawDelta(deltaPx: Float): Float {
            dispatchCalls++
            val maxScroll = currentMaxScrollPx
            if (deltaPx > 0f) {
                val availableForward = (maxScroll - currentScrollOffsetPx).coerceAtLeast(0f)
                if (availableForward <= 0f) return 0f
                val consumed = minOf(deltaPx, availableForward)
                currentScrollOffsetPx += consumed
                return consumed
            }
            if (deltaPx < 0f) {
                val availableBackward = currentScrollOffsetPx.coerceAtLeast(0f)
                if (availableBackward <= 0f) return 0f
                val consumed = -minOf(-deltaPx, availableBackward)
                currentScrollOffsetPx += consumed
                return consumed
            }
            return 0f
        }

        fun commitLayout(bodyHeightPx: Int) {
            laidOutBodyHeightPx = bodyHeightPx
        }
    }

    @Test
    fun `1600+ char thoughts card in short conversation survives early zero-consumption dispatchRawDelta without header drifting off screen`() {
        // Real ISS-161 reproduction: short conversation (total content 540px < 1860px usable viewport)
        // pinned at bottom, expanding a 1,600+ char thoughts card (3,600px > 1.5x 2,400px viewport).
        val viewportHeight = 2400f
        val topPadding = 240f
        val safeTop = 264f // topPadding + 8dp
        val bottomPadding = 300f
        val safeBottom = viewportHeight - bottomPadding // 2100f
        val initialCardTop = 1700f
        val initialCardBottom = 1820f
        val totalGrowthPx = 3600

        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = viewportHeight,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val initialBounds = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = initialCardTop,
            bottomPx = initialCardBottom
        )

        val list = SimulatedReverseLazyColumn(
            viewportHeightPx = viewportHeight,
            topContentPaddingPx = topPadding,
            bottomContentPaddingPx = bottomPadding,
            initialContentHeightPx = 540f, // user message (100) + gap (40) + collapsed AI turn (400)
            initialCardTopPx = initialCardTop,
            initialCardBottomPx = initialCardBottom
        )

        val ledger = ReverseStreamExpandCompensation.ScrollCompensationLedger()
        val frames = 14
        var sawZeroConsumptionEarlyFrame = false
        for (i in 1..frames) {
            val raw = i.toFloat() / frames.toFloat()
            val eased = FastOutSlowInEasing.transform(raw)
            val nextH = (totalGrowthPx * eased).roundToInt()
            val desired = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
                cumulativeHeightDeltaPx = nextH,
                initialTotalGrowthPx = totalGrowthPx,
                liveTotalGrowthPx = totalGrowthPx,
                cardBounds = initialBounds,
                viewport = viewport,
                bottomSlopPx = 144f
            )
            val delta = ledger.nextDeltaToRequest(desired)
            if (delta != 0f) {
                val consumed = list.dispatchRawDelta(delta)
                if (consumed == 0f) sawZeroConsumptionEarlyFrame = true
                ledger.recordConsumed(delta, consumed)
            }
            list.commitLayout(nextH)
        }
        assertTrue("Early frames before viewport fills must hit 0f consumption", sawZeroConsumptionEarlyFrame)

        // Post-layout settle & anchor guard passes (mirrors AnchoredCollapsibleBody)
        val targetTop = ReverseStreamExpandCompensation.computeExpandAnchorTargetTopPx(
            totalGrowthPx = totalGrowthPx,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )!!
        assertEquals(safeTop, targetTop, 0.01f)

        for (pass in 0 until 3) {
            val desiredTotal = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
                cumulativeHeightDeltaPx = totalGrowthPx,
                initialTotalGrowthPx = totalGrowthPx,
                liveTotalGrowthPx = totalGrowthPx,
                cardBounds = initialBounds,
                viewport = viewport,
                bottomSlopPx = 144f
            )
            val debtDelta = ledger.nextDeltaToRequest(desiredTotal).coerceAtLeast(0f)
            val guardDelta = ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = list.currentCardTopPx,
                targetTopPx = targetTop
            )
            val correction = maxOf(debtDelta, guardDelta)
            if (correction < 1f) break
            val consumed = list.dispatchRawDelta(correction)
            ledger.recordConsumed(correction, consumed)
            if (consumed < 0.5f) break
        }

        // Header MUST land squarely at safeTopPx (264px), never negative / off-screen!
        assertEquals(safeTop, list.currentCardTopPx, 1f)
        assertTrue("Header top ${list.currentCardTopPx} must stay >= safeTop $safeTop", list.currentCardTopPx >= safeTop - 1f)
    }

    @Test
    fun `history mode long thoughts card near top of stream carries forward partial consumption to keep header pinned`() {
        // User scrolled up near the oldest message in a long session (only 120px forward headroom left).
        // Expanding a 3,800px thoughts card must keep its header fixed at initialCardTop (420px).
        val viewportHeight = 2400f
        val topPadding = 240f
        val safeTop = 264f
        val bottomPadding = 300f
        val initialCardTop = 420f
        val initialCardBottom = 540f
        val totalGrowthPx = 3800

        // Current scroll is 2000px; total content is 3980px -> maxScroll = 3980 - 1860 = 2120px (only 120px headroom)
        val list = SimulatedReverseLazyColumn(
            viewportHeightPx = viewportHeight,
            topContentPaddingPx = topPadding,
            bottomContentPaddingPx = bottomPadding,
            initialContentHeightPx = 3980f,
            initialCardTopPx = initialCardTop,
            initialCardBottomPx = initialCardBottom,
            initialScrollOffsetPx = 2000f
        )
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = viewportHeight,
            safeTopPx = safeTop,
            safeBottomPx = viewportHeight - bottomPadding,
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 3,
            firstVisibleItemScrollOffsetPx = 400
        )
        val initialBounds = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = initialCardTop,
            bottomPx = initialCardBottom
        )

        val ledger = ReverseStreamExpandCompensation.ScrollCompensationLedger()
        var sawPartialConsumption = false
        for (i in 1..12) {
            val raw = i.toFloat() / 12f
            val nextH = (totalGrowthPx * FastOutSlowInEasing.transform(raw)).roundToInt()
            val desired = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
                cumulativeHeightDeltaPx = nextH,
                initialTotalGrowthPx = totalGrowthPx,
                liveTotalGrowthPx = totalGrowthPx,
                cardBounds = initialBounds,
                viewport = viewport,
                bottomSlopPx = 144f
            )
            val delta = ledger.nextDeltaToRequest(desired)
            if (delta != 0f) {
                val consumed = list.dispatchRawDelta(delta)
                if (consumed < delta - 1f) sawPartialConsumption = true
                ledger.recordConsumed(delta, consumed)
            }
            list.commitLayout(nextH)
        }
        assertTrue("Tight forward headroom should trigger partial consumption mid-animation", sawPartialConsumption)

        // Post-layout settle drains the final frame's 1-frame layout lag
        val targetTop = ReverseStreamExpandCompensation.computeExpandAnchorTargetTopPx(
            totalGrowthPx = totalGrowthPx,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )!!
        assertEquals(initialCardTop, targetTop, 0.01f)

        for (pass in 0 until 3) {
            val debtDelta = ledger.nextDeltaToRequest(totalGrowthPx.toFloat()).coerceAtLeast(0f)
            val guardDelta = ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = list.currentCardTopPx,
                targetTopPx = targetTop
            )
            val correction = maxOf(debtDelta, guardDelta)
            if (correction < 1f) break
            val consumed = list.dispatchRawDelta(correction)
            ledger.recordConsumed(correction, consumed)
            if (consumed < 0.5f) break
        }

        assertEquals(initialCardTop, list.currentCardTopPx, 1f)
    }

    @Test
    fun `late height growth beyond initial pre-measure dynamically upgrades compensation so header never clips safeTop`() {
        // Initial frame measures only 500px (looks like it fits above safeTop -> ratio = 0f),
        // then full multi-paragraph thoughts + bottom collapse pill lay out at 3,200px!
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 280f,
            safeBottomPx = 1600f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val initialBounds = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 1000f, // 720px headroom above safeTop
            bottomPx = 1520f // within bottomSlop (144px) -> bottom-flush
        )

        val initialDesired = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
            cumulativeHeightDeltaPx = 500,
            initialTotalGrowthPx = 500,
            liveTotalGrowthPx = 500,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )
        assertEquals(0f, initialDesired, 0.01f)

        // Once live height jumps to 3,200px, upward absorption caps at 720px -> 2,480px must be compensated!
        val upgradedDesired = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
            cumulativeHeightDeltaPx = 3200,
            initialTotalGrowthPx = 500,
            liveTotalGrowthPx = 3200,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )
        assertEquals(2480f, upgradedDesired, 0.5f)

        val finalTop = initialBounds.topPx - (3200f - upgradedDesired)
        assertEquals(viewport.safeTopPx, finalTop, 0.5f)
    }

    @Test
    fun `zero-duration reduced-motion expand settles cleanly via post-layout pass even when frame 0 returns 0f`() {
        val viewportHeight = 2200f
        val topPadding = 220f
        val safeTop = 244f
        val bottomPadding = 280f
        val initialCardTop = 1400f
        val initialCardBottom = 1520f
        val totalGrowthPx = 3400

        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = viewportHeight,
            safeTopPx = safeTop,
            safeBottomPx = viewportHeight - bottomPadding,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val initialBounds = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = initialCardTop,
            bottomPx = initialCardBottom
        )
        val list = SimulatedReverseLazyColumn(
            viewportHeightPx = viewportHeight,
            topContentPaddingPx = topPadding,
            bottomContentPaddingPx = bottomPadding,
            initialContentHeightPx = 600f,
            initialCardTopPx = initialCardTop,
            initialCardBottomPx = initialCardBottom
        )
        val ledger = ReverseStreamExpandCompensation.ScrollCompensationLedger()

        // Single animation frame (timeScale == 0f): raw = 1f, dispatchRawDelta runs before Layout -> returns 0f!
        val desired = ReverseStreamExpandCompensation.computeDynamicExpandDesiredScrollPx(
            cumulativeHeightDeltaPx = totalGrowthPx,
            initialTotalGrowthPx = totalGrowthPx,
            liveTotalGrowthPx = totalGrowthPx,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )
        val frame0Delta = ledger.nextDeltaToRequest(desired)
        val frame0Consumed = list.dispatchRawDelta(frame0Delta)
        assertEquals(0f, frame0Consumed, 0.01f)
        ledger.recordConsumed(frame0Delta, frame0Consumed)
        list.commitLayout(totalGrowthPx)

        // Post-layout settle pass immediately recovers the full drift on the very next frame!
        val targetTop = ReverseStreamExpandCompensation.computeExpandAnchorTargetTopPx(
            totalGrowthPx = totalGrowthPx,
            cardBounds = initialBounds,
            viewport = viewport,
            bottomSlopPx = 144f
        )!!
        val debtDelta = ledger.nextDeltaToRequest(desired).coerceAtLeast(0f)
        val guardDelta = ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
            actualTopPx = list.currentCardTopPx,
            targetTopPx = targetTop
        )
        val correction = maxOf(debtDelta, guardDelta)
        val consumed = list.dispatchRawDelta(correction)
        ledger.recordConsumed(correction, consumed)

        assertEquals(safeTop, list.currentCardTopPx, 1f)
    }

    @Test
    fun `missing cardBounds defaults safely to top-anchored 1f and anchor correction never pulls downward`() {
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 280f,
            safeBottomPx = 1600f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        // Unknown card bounds must not return 0f (which would shove a 3,000px card completely off-screen)
        assertEquals(
            1f,
            ReverseStreamExpandCompensation.computeExpandCompensationRatio(
                totalGrowthPx = 3000,
                cardBounds = null,
                viewport = viewport,
                bottomSlopPx = 144f
            ),
            0.0001f
        )

        // Post-layout anchor correction only rescues upward drift; never shifts a card already below targetTop
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = 380f,
                targetTopPx = 280f
            ),
            0.0001f
        )
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = 279.5f,
                targetTopPx = 280f
            ),
            0.0001f
        )
        assertEquals(
            420f,
            ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = -140f,
                targetTopPx = 280f
            ),
            0.0001f
        )

        // Consumed clamping guards sign & magnitude bounds
        assertEquals(0f, ReverseStreamExpandCompensation.clampConsumedScrollDelta(100f, -15f), 0.0001f)
        assertEquals(100f, ReverseStreamExpandCompensation.clampConsumedScrollDelta(100f, 140f), 0.0001f)
        assertEquals(-60f, ReverseStreamExpandCompensation.clampConsumedScrollDelta(-100f, -60f), 0.0001f)
        assertEquals(0f, ReverseStreamExpandCompensation.clampConsumedScrollDelta(-100f, 20f), 0.0001f)
    }

    @Test
    fun `already partially scrolled-above-safeTop card preserves its own top without jumping down`() {
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 280f,
            safeBottomPx = 1600f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val partiallyAbove = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 180f,
            bottomPx = 295f
        )
        val targetTop = ReverseStreamExpandCompensation.computeExpandAnchorTargetTopPx(
            totalGrowthPx = 2800,
            cardBounds = partiallyAbove,
            viewport = viewport,
            bottomSlopPx = 144f
        )!!
        assertEquals(180f, targetTop, 0.01f)
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computePostLayoutExpandCorrectionPx(
                actualTopPx = 180f,
                targetTopPx = targetTop
            ),
            0.0001f
        )
    }
}
