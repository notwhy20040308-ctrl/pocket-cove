package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val CyclicPageCount = Int.MAX_VALUE

internal fun cyclicTabIndex(page: Int, tabCount: Int): Int = Math.floorMod(page, tabCount)

internal fun initialCyclicTabPage(tabIndex: Int, tabCount: Int): Int {
    val middle = CyclicPageCount / 2
    return middle - cyclicTabIndex(middle, tabCount) + tabIndex
}

internal fun nearestCyclicTabPage(page: Int, tabIndex: Int, tabCount: Int): Int {
    val direct = tabIndex - cyclicTabIndex(page, tabCount)
    val wrapped = if (direct > 0) direct - tabCount else direct + tabCount
    val offset = if (abs(wrapped) < abs(direct)) wrapped else direct
    val target = page.toLong() + offset
    return when {
        target < 0 -> (target + tabCount).toInt()
        target >= CyclicPageCount -> (target - tabCount).toInt()
        else -> target.toInt()
    }
}

internal class CyclicTabsMotion(private val pager: PagerState, val tabCount: Int) {
    val selectedIndex get() = cyclicTabIndex(pager.currentPage, tabCount)

    fun indicator(bounds: Map<Int, Pair<Float, Float>>, copy: Int): Pair<Float, Float>? =
        cyclicTabIndicatorBounds(bounds, pager.currentPage, pager.currentPageOffsetFraction, tabCount, copy)
}

internal fun cyclicTabIndicatorBounds(
    bounds: Map<Int, Pair<Float, Float>>,
    page: Int,
    offset: Float,
    tabCount: Int,
    copy: Int = 0
): Pair<Float, Float>? {
    val leftPage = if (offset < 0f) page - 1 else page
    val from = cyclicTabIndex(leftPage, tabCount)
    val to = cyclicTabIndex(leftPage + 1, tabCount)
    val (start, startWidth) = bounds[from] ?: return null
    if (offset == 0f) return bounds[from].takeIf { copy == 0 }
    val (end, endWidth) = bounds[to] ?: return bounds[from].takeIf { copy == 0 }
    val wraps = from == tabCount - 1 && tabCount > 1
    if (copy != 0 && !wraps) return null
    val period = if (wraps) {
        val span = maxOf(start + startWidth, end + endWidth) - minOf(start, end)
        if (start >= end) span else -span
    } else 0f
    val progress = if (offset < 0f) 1f + offset else offset
    return (start + (end + period - start) * progress - period * copy) to
        (startWidth + (endWidth - startWidth) * progress)
}

@Composable
internal fun CyclicTabIndicator(
    motion: CyclicTabsMotion,
    bounds: Map<Int, Pair<Float, Float>>,
    height: Float,
    modifier: Modifier
) {
    for (copy in 0..1) {
        Box(Modifier.layout { measurable, _ ->
            val frame = motion.indicator(bounds, copy)
            if (frame == null || height <= 0f) {
                layout(0, 0) {}
            } else {
                val (x, width) = frame
                val placeable = measurable.measure(Constraints.fixed(width.roundToInt(), height.roundToInt()))
                layout(0, 0) { placeable.place(x.roundToInt(), 0) }
            }
        }.then(modifier))
    }
}

/**
 * Renders a tab bar and a horizontal pager as siblings in the caller's column.
 * Slots use logical tab indices. The pager starts in the middle of a repeated
 * sequence, so the last and first tabs meet without a jump or a change of direction.
 */
@Composable
internal fun ColumnScope.CyclicSwipeTabs(
    tabCount: Int,
    initialTabIndex: Int,
    modifier: Modifier = Modifier,
    stateKey: Any? = null,
    onTabSettled: (Int) -> Unit = {},
    tabBar: @Composable (motion: CyclicTabsMotion, selectTab: (Int) -> Unit) -> Unit,
    content: @Composable (tabIndex: Int) -> Unit
) {
    require(initialTabIndex in 0 until tabCount)
    key(tabCount, stateKey) {
        val pager = rememberPagerState(
            initialPage = if (tabCount == 1) 0 else initialCyclicTabPage(initialTabIndex, tabCount)
        ) { if (tabCount == 1) 1 else CyclicPageCount }
        val scope = rememberCoroutineScope()
        val settledTab = cyclicTabIndex(pager.settledPage, tabCount)
        LaunchedEffect(settledTab) { onTabSettled(settledTab) }

        val motion = remember(pager, tabCount) { CyclicTabsMotion(pager, tabCount) }
        tabBar(motion) { tab ->
            scope.launch {
                val target = nearestCyclicTabPage(pager.currentPage, tab, tabCount)
                pager.animateScrollToPage(target)
            }
        }
        HorizontalPager(
            state = pager,
            modifier = modifier,
            verticalAlignment = Alignment.Top,
            userScrollEnabled = tabCount > 1
        ) { page ->
            content(cyclicTabIndex(page, tabCount))
        }
    }
}
