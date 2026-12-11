package com.lumi.agentpocket

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val PixelFastScrollGutter = 12.dp

@Composable
internal fun rememberFastScrollOverflow(state: LazyListState): Boolean {
    val overflows by remember(state) {
        derivedStateOf { state.canScrollBackward || state.canScrollForward }
    }
    return overflows
}

@Composable
internal fun LazyPixelFastScroller(
    listState: LazyListState,
    description: String,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier,
    onScrubbingChange: (Boolean) -> Unit = {},
    onScrubTargetIndex: (Int) -> Unit = {},
    hitWidth: Dp = PixelFastScrollGutter,
    requireThumbHit: Boolean = false,
    side: FastScrollerSide = FastScrollerSide.RIGHT,
) {
    if (!rememberFastScrollOverflow(listState)) return

    fun visualFraction(fraction: Float): Float =
        if (listState.layoutInfo.reverseLayout) 1f - fraction else fraction

    PixelFastScroller(
        scrollKey = listState,
        description = description,
        paper = !tokens.capabilities.floatingChrome,
        night = tokens.night,
        secondary = tokens.colors.inkSecondary,
        accent = tokens.colors.accent,
        modifier = modifier,
        hitWidth = hitWidth,
        requireThumbHit = requireThumbHit,
        side = side,
        onScrubbingChange = onScrubbingChange,
        position = {
            visualFraction(
                when {
                    !listState.canScrollBackward -> 0f
                    !listState.canScrollForward -> 1f
                    else -> listState.visibleScrollFraction()
                }
            )
        },
        openScrub = {
            // Hold the map for the gesture so that measuring a new row under the
            // thumb cannot move the target while the finger stays still.
            val geometry = listState.pixelGeometry()
            val reverse = listState.layoutInfo.reverseLayout
            val scrub: suspend (Float) -> Unit = scrub@{ visual ->
                val count = listState.layoutInfo.totalItemsCount
                if (geometry == null || count == 0) return@scrub
                val fraction = if (reverse) 1f - visual else visual
                val lastIndex = count - 1
                when (fraction) {
                    0f -> {
                        onScrubTargetIndex(0)
                        listState.scrollToItem(0)
                    }
                    1f -> {
                        if (!listState.canScrollForward) return@scrub
                        onScrubTargetIndex(lastIndex)
                        listState.scrollToItem(lastIndex)
                        val lastSize = listState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == lastIndex }?.size
                        if (lastSize != null && listState.canScrollForward) {
                            listState.scrollToItem(lastIndex, lastSize + listState.layoutInfo.afterContentPadding)
                        }
                    }
                    else -> {
                        val (index, offset) = geometry.itemAt(fraction)
                        val clampedIndex = index.coerceAtMost(lastIndex)
                        onScrubTargetIndex(clampedIndex)
                        listState.scrollToItem(clampedIndex, offset)
                    }
                }
            }
            scrub
        },
    )
}

// Draw the thumb from the measured rows without building an index on each scroll frame.
private fun LazyListState.visibleScrollFraction(): Float {
    val layout = layoutInfo
    val items = layout.visibleItemsInfo
    val count = layout.totalItemsCount
    if (items.isEmpty() || count == 0) return 0f
    val spacing = layout.mainAxisItemSpacing
    val stride = (items.sumOf { it.size.toDouble() } / items.size + spacing).coerceAtLeast(1.0)
    val first = firstVisibleItemIndex
    var before = first * stride + firstVisibleItemScrollOffset
    for (item in items) {
        if (item.index < first) before += item.size + spacing - stride
    }
    val viewport = layout.viewportEndOffset - layout.viewportStartOffset -
        layout.beforeContentPadding - layout.afterContentPadding
    val travel = (count * stride - spacing - viewport).coerceAtLeast(1.0)
    return (before / travel).toFloat().coerceIn(0f, 1f)
}

private fun LazyListState.pixelGeometry(): LazyScrollGeometry? {
    val layout = layoutInfo
    val viewport = layout.viewportEndOffset - layout.viewportStartOffset
    val visible = layout.visibleItemsInfo
    if (viewport <= 0 || visible.isEmpty()) return null
    val spacing = layout.mainAxisItemSpacing
    val lastIndex = layout.totalItemsCount - 1
    val average = (visible.sumOf { it.size.toDouble() } / visible.size + spacing).coerceAtLeast(1.0)
    val spans = visible.associate { item ->
        item.index to (item.size + if (item.index == lastIndex) 0 else spacing).toDouble().coerceAtLeast(1.0)
    }
    return LazyScrollGeometry(
        itemCount = layout.totalItemsCount,
        estimatedSpan = average,
        visibleSpans = spans,
        viewportInsidePadding = viewport - layout.beforeContentPadding - layout.afterContentPadding,
        spacing = spacing,
    )
}

private class LazyScrollGeometry(
    private val itemCount: Int,
    private val estimatedSpan: Double,
    private val visibleSpans: Map<Int, Double>,
    viewportInsidePadding: Int,
    private val spacing: Int,
) {
    private val maxScroll = (startOf(itemCount) - viewportInsidePadding).coerceAtLeast(1.0)

    fun itemAt(fraction: Float): Pair<Int, Int> {
        val target = fraction * maxScroll
        var first = 0
        var last = itemCount - 1
        while (first < last) {
            val middle = (first + last + 1) / 2
            if (startOf(middle) <= target) first = middle else last = middle - 1
        }
        return first to (target - startOf(first)).roundToInt().coerceAtLeast(0)
    }

    private fun startOf(index: Int): Double {
        val measuredAdjustments = visibleSpans.entries.sumOf { (item, span) ->
            if (item < index) span - estimatedSpan else 0.0
        }
        val trailingSpacing = if (index == itemCount && itemCount - 1 !in visibleSpans) spacing else 0
        return index * estimatedSpan + measuredAdjustments - trailingSpacing
    }
}
