package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.role
import com.lumi.agentpocket.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule

internal object StickyThoughtsDefaults {
    const val MIN_CARD_HEIGHT_DP = 320f
    const val HEADER_HIDE_THRESHOLD_DP = 28f
    const val BOTTOM_CLEARANCE_DP = 140f
    /**
     * Guard distance below `viewportBottomPx` where the card's own bottom collapse micro-pill
     * (`^ 收起思考`, whose capsule sits ~10–32dp above `cardBottomPx`) has cleanly entered the
     * unobstructed reading viewport, so the floating top sticky bar must fade out immediately.
     */
    const val BOTTOM_PILL_OVERLAP_GUARD_DP = 8f
}

internal data class StickyThoughtsCandidate(
    val key: String,
    val title: String,
    val countLabel: String,
    val streaming: Boolean,
    val cardTopPx: Float,
    val cardBottomPx: Float,
    val hasBottomCollapsePill: Boolean = !streaming
)

/**
 * Pure visibility predicate for the mid-read sticky thoughts collapse bar.
 *
 * Returns `true` ONLY when all hold:
 * 1. The expanded thoughts card is tall enough (`cardHeightPx > minCardHeightPx`, default ~320dp);
 * 2. Its own top header has scrolled above the visible reading top (`cardTopPx < viewportTopPx - headerClearancePx`);
 * 3. Its bottom tail is still far enough below the reading top (`cardBottomPx > viewportTopPx + bottomClearancePx`);
 * 4. When the card renders its own bottom collapse micro-pill (`hasBottomCollapsePill == true`), the
 *    bottom pill has NOT yet entered the visible viewport (`cardBottomPx > viewportBottomPx + bottomPillGuardPx`),
 *    guaranteeing at most ONE collapse control is visible on screen at every scroll position.
 */
internal fun evaluateStickyThoughtsOverlay(
    cardTopPx: Float,
    cardBottomPx: Float,
    viewportTopPx: Float,
    viewportBottomPx: Float,
    headerClearancePx: Float,
    minCardHeightPx: Float = headerClearancePx * (StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP),
    bottomClearancePx: Float = headerClearancePx * (StickyThoughtsDefaults.BOTTOM_CLEARANCE_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP),
    hasBottomCollapsePill: Boolean = true,
    bottomPillGuardPx: Float = headerClearancePx * (StickyThoughtsDefaults.BOTTOM_PILL_OVERLAP_GUARD_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP)
): Boolean {
    if (!cardTopPx.isFinite() || !cardBottomPx.isFinite()) return false
    if (!viewportTopPx.isFinite() || !viewportBottomPx.isFinite()) return false
    if (viewportBottomPx <= viewportTopPx) return false
    val cardHeightPx = cardBottomPx - cardTopPx
    if (cardHeightPx <= 0f) return false
    if (minCardHeightPx > 0f && cardHeightPx <= minCardHeightPx) return false
    val headerHidden = cardTopPx < (viewportTopPx - headerClearancePx.coerceAtLeast(0f))
    if (!headerHidden) return false
    val tailBelowTopZone = cardBottomPx > (viewportTopPx + bottomClearancePx.coerceAtLeast(0f))
    if (!tailBelowTopZone) return false
    if (hasBottomCollapsePill) {
        val bottomPillStillOffscreen = cardBottomPx > (viewportBottomPx + bottomPillGuardPx.coerceAtLeast(0f))
        if (!bottomPillStillOffscreen) return false
    }
    return true
}

/**
 * Selects the single active expanded thoughts card spanning the reading top edge, if any.
 * When multiple expanded cards exist in the stream, picks the one currently crossing `viewportTopPx`
 * (highest `cardTopPx` still above `viewportTopPx - headerClearancePx`).
 */
internal fun selectActiveStickyThoughtsCandidate(
    candidates: List<StickyThoughtsCandidate>,
    viewportTopPx: Float,
    viewportBottomPx: Float,
    headerClearancePx: Float,
    minCardHeightPx: Float = headerClearancePx * (StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP),
    bottomClearancePx: Float = headerClearancePx * (StickyThoughtsDefaults.BOTTOM_CLEARANCE_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP),
    bottomPillGuardPx: Float = headerClearancePx * (StickyThoughtsDefaults.BOTTOM_PILL_OVERLAP_GUARD_DP / StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP)
): StickyThoughtsCandidate? {
    var best: StickyThoughtsCandidate? = null
    for (candidate in candidates) {
        if (
            evaluateStickyThoughtsOverlay(
                cardTopPx = candidate.cardTopPx,
                cardBottomPx = candidate.cardBottomPx,
                viewportTopPx = viewportTopPx,
                viewportBottomPx = viewportBottomPx,
                headerClearancePx = headerClearancePx,
                minCardHeightPx = minCardHeightPx,
                bottomClearancePx = bottomClearancePx,
                hasBottomCollapsePill = candidate.hasBottomCollapsePill,
                bottomPillGuardPx = bottomPillGuardPx
            )
        ) {
            if (best == null || candidate.cardTopPx > best.cardTopPx) {
                best = candidate
            }
        }
    }
    return best
}

internal data class StickyThoughtsOverlayState(
    val key: String,
    val title: String,
    val countLabel: String,
    val streaming: Boolean,
    val contentDescription: String = "收起模型思维链"
)

internal object StickyProcessDefaults {
    /** Minimum expanded process span height before the floating pill can appear. */
    const val MIN_SPAN_HEIGHT_DP = StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP
    /** Distance above readable top before `ExpandedProcessTopPill` is considered scrolled out of view. */
    const val TOP_PILL_HIDE_THRESHOLD_DP = StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP
    /**
     * Distance above readable bottom where the final reply's top (`TurnProcessToggleBar`) is
     * comfortably visible, hiding the floating top pill so only one collapse control appears.
     */
    const val BOTTOM_TOGGLE_CLEARANCE_DP = 36f
    /** Minimum remaining process content below readable top so the pill clears as the tail exits. */
    const val BOTTOM_REMAINING_CLEARANCE_DP = 96f
    /** Target top inset below the chat top bar when collapsing re-anchors to the final reply top. */
    const val TOP_LANDING_INSET_DP = 12f
}

internal data class StickyProcessSpan(
    val banner: ExpandedProcessTopBanner,
    val finalReverseIndex: Int,
    val bottomProcessReverseIndex: Int,
    val topProcessReverseIndex: Int
)

internal data class ReverseStreamVisibleItem(
    val index: Int,
    val offsetPx: Int,
    val sizePx: Int
)

internal enum class StickyTopSlotKind { THOUGHTS, PROCESS }

internal data class ResolvedStickyTopSlot(
    val kind: StickyTopSlotKind,
    val state: StickyThoughtsOverlayState,
    val processBanner: ExpandedProcessTopBanner? = null
)

/**
 * Pure visibility predicate selecting the single expanded process span currently being mid-read
 * inside a `reverseLayout = true` chat stream.
 *
 * Returns a non-null [ExpandedProcessTopBanner] ONLY when all hold:
 * 1. At least one expanded process bubble intersects the readable viewport and its tail still has
 *    meaningful content below the reading top (`maxProcessBottomY > bottomRemainingClearancePx`);
 * 2. The top collapse control (`ExpandedProcessTopPill` on `topProcessReverseIndex`) is scrolled
 *    above the comfortable reading top (`topY < -topHideThresholdPx` or off-screen above);
 * 3. The bottom collapse control (`TurnProcessToggleBar` at the top of `finalReverseIndex`) is
 *    still below the comfortable reading bottom (`finalTopY > readableHeight - bottomToggleClearancePx`
 *    or off-screen below);
 * 4. When every process item in the span is already within `visibleItems`, the observed span height
 *    exceeds `minSpanHeightPx` (preventing short processes from popping even in compact viewports).
 */
internal fun resolveActiveStickyProcessBanner(
    expandedSpans: List<StickyProcessSpan>,
    visibleItems: List<ReverseStreamVisibleItem>,
    viewportStartOffsetPx: Int,
    viewportEndOffsetPx: Int,
    beforeContentPaddingPx: Int,
    afterContentPaddingPx: Int,
    topHideThresholdPx: Float,
    minSpanHeightPx: Float,
    bottomToggleClearancePx: Float,
    bottomRemainingClearancePx: Float = 0f
): ExpandedProcessTopBanner? {
    if (expandedSpans.isEmpty() || visibleItems.isEmpty()) return null
    val readableBottomAxis = viewportStartOffsetPx + beforeContentPaddingPx
    val readableTopAxis = viewportEndOffsetPx - afterContentPaddingPx
    val readableHeight = (readableTopAxis - readableBottomAxis).toFloat()
    if (!readableHeight.isFinite() || readableHeight <= 0f) return null

    var minVisibleIndex = Int.MAX_VALUE
    var maxVisibleIndex = Int.MIN_VALUE
    var highestVisibleTopY = Float.POSITIVE_INFINITY
    var lowestVisibleBottomY = Float.NEGATIVE_INFINITY
    for (item in visibleItems) {
        if (item.index < minVisibleIndex) minVisibleIndex = item.index
        if (item.index > maxVisibleIndex) maxVisibleIndex = item.index
        val itemTopY = (readableTopAxis - (item.offsetPx + item.sizePx)).toFloat()
        val itemBottomY = (readableTopAxis - item.offsetPx).toFloat()
        if (itemTopY < highestVisibleTopY) highestVisibleTopY = itemTopY
        if (itemBottomY > lowestVisibleBottomY) lowestVisibleBottomY = itemBottomY
    }
    if (minVisibleIndex > maxVisibleIndex) return null

    val hideThreshold = topHideThresholdPx.coerceAtLeast(0f)
    val bottomClearThresholdY = (readableHeight - bottomToggleClearancePx.coerceAtLeast(0f)).coerceAtLeast(0f)
    val remainingGuard = bottomRemainingClearancePx.coerceAtLeast(0f)

    var bestSpan: StickyProcessSpan? = null
    var bestOverlap = 0f

    for (span in expandedSpans) {
        if (span.banner.count <= 0) continue
        if (span.finalReverseIndex < 0) continue
        if (span.finalReverseIndex >= span.bottomProcessReverseIndex) continue
        if (span.bottomProcessReverseIndex > span.topProcessReverseIndex) continue

        var visibleProcessOverlapPx = 0f
        var maxProcessBottomY = Float.NEGATIVE_INFINITY
        var topItem: ReverseStreamVisibleItem? = null
        var finalItem: ReverseStreamVisibleItem? = null

        for (item in visibleItems) {
            if (item.index == span.topProcessReverseIndex) topItem = item
            if (item.index == span.finalReverseIndex) finalItem = item
            if (item.index in span.bottomProcessReverseIndex..span.topProcessReverseIndex) {
                val itemTopY = (readableTopAxis - (item.offsetPx + item.sizePx)).toFloat()
                val itemBottomY = (readableTopAxis - item.offsetPx).toFloat()
                val overlapTop = maxOf(itemTopY, 0f)
                val overlapBottom = minOf(itemBottomY, readableHeight)
                if (overlapBottom > overlapTop) {
                    visibleProcessOverlapPx += (overlapBottom - overlapTop)
                }
                if (itemBottomY > maxProcessBottomY) {
                    maxProcessBottomY = itemBottomY
                }
            }
        }

        if (visibleProcessOverlapPx <= 0f) continue
        if (remainingGuard > 0f && maxProcessBottomY <= remainingGuard) continue

        // Top control (`ExpandedProcessTopPill`) must be scrolled off above readable top.
        val spanTopY: Float = if (topItem != null) {
            val topY = (readableTopAxis - (topItem.offsetPx + topItem.sizePx)).toFloat()
            if (topY >= -hideThreshold) continue
            topY
        } else {
            if (span.topProcessReverseIndex <= maxVisibleIndex) continue
            minOf(highestVisibleTopY, -hideThreshold)
        }

        // Bottom control (`TurnProcessToggleBar` at top of final reply) must still be below readable bottom zone.
        val spanBottomY: Float = if (finalItem != null) {
            val finalTopY = (readableTopAxis - (finalItem.offsetPx + finalItem.sizePx)).toFloat()
            if (finalTopY <= bottomClearThresholdY) continue
            finalTopY
        } else {
            if (span.finalReverseIndex >= minVisibleIndex) continue
            maxOf(lowestVisibleBottomY, readableHeight)
        }

        val hasUnmeasuredProcessOutside =
            span.topProcessReverseIndex > maxVisibleIndex || span.bottomProcessReverseIndex < minVisibleIndex
        val observedSpanHeightPx = spanBottomY - spanTopY
        if (!hasUnmeasuredProcessOutside && minSpanHeightPx > 0f && observedSpanHeightPx <= minSpanHeightPx) {
            continue
        }

        val better = bestSpan == null ||
            visibleProcessOverlapPx > bestOverlap ||
            (visibleProcessOverlapPx == bestOverlap && span.topProcessReverseIndex > bestSpan.topProcessReverseIndex)
        if (better) {
            bestSpan = span
            bestOverlap = visibleProcessOverlapPx
        }
    }

    return bestSpan?.banner
}

/**
 * Computes the `scrollBy` pixel delta in a `reverseLayout = true` stream to anchor the TOP edge
 * of a collapsed turn's final reply (`TurnProcessToggleBar`) right below the chat top bar.
 *
 * Positive delta scrolls forward (toward older items, shifting content DOWN so a tall reply's
 * off-screen top enters view); negative delta scrolls backward (toward newer items, gliding a
 * history reply smoothly UP to `desiredTopInsetPx`).
 */
internal fun computeFinalReplyTopAnchorDeltaPx(
    targetReverseIndex: Int,
    finalItemTopY: Float,
    desiredTopInsetPx: Float
): Float {
    if (targetReverseIndex < 0 || !finalItemTopY.isFinite() || !desiredTopInsetPx.isFinite()) return 0f
    val targetTop = desiredTopInsetPx.coerceAtLeast(0f)
    if (targetReverseIndex == 0 && finalItemTopY >= targetTop) return 0f
    return targetTop - finalItemTopY
}

/**
 * Resolves the single top-center floating collapse slot below the chat top bar so thoughts and
 * expanded process capsules never overlap or stack. Because `ModelThoughtsCard` sits strictly
 * inside a single bubble (innermost reading region), it takes precedence when both are active.
 */
internal fun resolveUnifiedStickyTopSlot(
    thoughtsOverlay: StickyThoughtsOverlayState?,
    processBanner: ExpandedProcessTopBanner?
): ResolvedStickyTopSlot? {
    if (thoughtsOverlay != null) {
        return ResolvedStickyTopSlot(
            kind = StickyTopSlotKind.THOUGHTS,
            state = thoughtsOverlay
        )
    }
    if (processBanner != null) {
        return ResolvedStickyTopSlot(
            kind = StickyTopSlotKind.PROCESS,
            state = StickyThoughtsOverlayState(
                key = "process:${processBanner.mainId}",
                title = "✦ 过程播报",
                countLabel = "${processBanner.count} 条",
                streaming = false,
                contentDescription = "收起过程播报"
            ),
            processBanner = processBanner
        )
    }
    return null
}

internal interface StickyThoughtsHost {
    val activeOverlay: StickyThoughtsOverlayState?
    fun updateViewportCoordinates(coords: LayoutCoordinates)
    fun registerOrUpdate(
        key: String,
        title: String,
        countLabel: String,
        streaming: Boolean,
        coords: LayoutCoordinates?,
        hasBottomCollapsePill: Boolean = !streaming,
        onCollapse: () -> Unit
    )
    fun unregister(key: String)
    fun refresh()
    fun triggerCollapse(key: String)
}

internal val LocalStickyThoughtsHost = staticCompositionLocalOf<StickyThoughtsHost?> { null }

private data class StickyMetrics(
    val topInsetPx: Float,
    val bottomInsetPx: Float,
    val headerClearancePx: Float,
    val minCardHeightPx: Float,
    val bottomClearancePx: Float,
    val bottomPillGuardPx: Float
)

private class RegisteredThoughtsEntry(
    val key: String,
    var title: String,
    var countLabel: String,
    var streaming: Boolean,
    var coords: LayoutCoordinates?,
    var hasBottomCollapsePill: Boolean,
    var onCollapse: () -> Unit
)

/**
 * Lightweight per-stream host tracking expanded `ModelThoughtsCard` bounds without causing
 * per-frame recomposition of the sibling `LazyColumn`. Only the isolated `StickyThoughtsOverlay`
 * recomposes on the two boundary transitions when the sticky ribbon appears or hides.
 */
@Composable
internal fun rememberStickyThoughtsHost(
    listState: LazyListState,
    topContentPadding: Dp,
    bottomContentPadding: Dp
): StickyThoughtsHost {
    val density = LocalDensity.current
    val metrics by rememberUpdatedState(
        with(density) {
            StickyMetrics(
                topInsetPx = topContentPadding.toPx(),
                bottomInsetPx = bottomContentPadding.toPx(),
                headerClearancePx = StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP.dp.toPx(),
                minCardHeightPx = StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP.dp.toPx(),
                bottomClearancePx = StickyThoughtsDefaults.BOTTOM_CLEARANCE_DP.dp.toPx(),
                bottomPillGuardPx = StickyThoughtsDefaults.BOTTOM_PILL_OVERLAP_GUARD_DP.dp.toPx()
            )
        }
    )

    val host = remember(listState) {
        object : StickyThoughtsHost {
            private val entries = LinkedHashMap<String, RegisteredThoughtsEntry>()
            private val candidateBuffer = ArrayList<StickyThoughtsCandidate>(4)
            private var viewportCoords: LayoutCoordinates? = null
            override var activeOverlay: StickyThoughtsOverlayState? by mutableStateOf(null)
                private set

            override fun updateViewportCoordinates(coords: LayoutCoordinates) {
                viewportCoords = coords
                recompute()
            }

            override fun registerOrUpdate(
                key: String,
                title: String,
                countLabel: String,
                streaming: Boolean,
                coords: LayoutCoordinates?,
                hasBottomCollapsePill: Boolean,
                onCollapse: () -> Unit
            ) {
                val existing = entries[key]
                if (existing == null) {
                    entries[key] = RegisteredThoughtsEntry(
                        key = key,
                        title = title,
                        countLabel = countLabel,
                        streaming = streaming,
                        coords = coords,
                        hasBottomCollapsePill = hasBottomCollapsePill,
                        onCollapse = onCollapse
                    )
                } else {
                    existing.title = title
                    existing.countLabel = countLabel
                    existing.streaming = streaming
                    if (coords != null) existing.coords = coords
                    existing.hasBottomCollapsePill = hasBottomCollapsePill
                    existing.onCollapse = onCollapse
                }
                recompute()
            }

            override fun unregister(key: String) {
                if (entries.remove(key) != null) {
                    recompute()
                }
            }

            override fun refresh() {
                recompute()
            }

            override fun triggerCollapse(key: String) {
                val removed = entries.remove(key)
                recompute()
                removed?.onCollapse?.invoke()
            }

            private fun recompute() {
                val vp = viewportCoords
                if (vp == null || !vp.isAttached || entries.isEmpty()) {
                    if (activeOverlay != null) activeOverlay = null
                    return
                }
                val vpHeight = vp.size.height.toFloat()
                if (vpHeight <= 0f) {
                    if (activeOverlay != null) activeOverlay = null
                    return
                }
                val m = metrics
                val viewportTopPx = m.topInsetPx.coerceIn(0f, vpHeight)
                val viewportBottomPx = (vpHeight - m.bottomInsetPx).coerceIn(viewportTopPx, vpHeight)

                candidateBuffer.clear()
                for (entry in entries.values) {
                    val coords = entry.coords ?: continue
                    if (!coords.isAttached) continue
                    val rect = runCatching { vp.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull() ?: continue
                    candidateBuffer.add(
                        StickyThoughtsCandidate(
                            key = entry.key,
                            title = entry.title,
                            countLabel = entry.countLabel,
                            streaming = entry.streaming,
                            cardTopPx = rect.top,
                            cardBottomPx = rect.bottom,
                            hasBottomCollapsePill = entry.hasBottomCollapsePill
                        )
                    )
                }
                val winner = selectActiveStickyThoughtsCandidate(
                    candidates = candidateBuffer,
                    viewportTopPx = viewportTopPx,
                    viewportBottomPx = viewportBottomPx,
                    headerClearancePx = m.headerClearancePx,
                    minCardHeightPx = m.minCardHeightPx,
                    bottomClearancePx = m.bottomClearancePx,
                    bottomPillGuardPx = m.bottomPillGuardPx
                )
                val next = winner?.let {
                    StickyThoughtsOverlayState(
                        key = it.key,
                        title = it.title,
                        countLabel = it.countLabel,
                        streaming = it.streaming
                    )
                }
                if (activeOverlay != next) {
                    activeOverlay = next
                }
            }
        }
    }

    // Re-evaluate on fast flings / programmatic jumps so detached or scrolled-past items clear immediately.
    LaunchedEffect(listState, host) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { host.refresh() }
    }
    LaunchedEffect(topContentPadding, bottomContentPadding, host) {
        host.refresh()
    }

    return host
}

/**
 * Floating mid-read collapse ribbon displayed cleanly below the top reading inset in a single
 * top-center slot shared by expanded thoughts cards and long expanded process commentary spans.
 * Supports both Liquid Glass (Day/Night, FLOATING_GEM / GLASS_GEM refraction) and Paper Journal
 * (Day/Night, zero GlassProbe hits).
 */
@Composable
internal fun StickyThoughtsOverlay(
    host: StickyThoughtsHost,
    nightMode: Boolean,
    palette: String,
    topContentPadding: Dp,
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
    expandedProcessSpans: List<StickyProcessSpan> = emptyList(),
    onCollapseProcess: ((ExpandedProcessTopBanner) -> Unit)? = null
) {
    val density = LocalDensity.current
    val topHideThresholdPx = with(density) { StickyProcessDefaults.TOP_PILL_HIDE_THRESHOLD_DP.dp.toPx() }
    val minSpanHeightPx = with(density) { StickyProcessDefaults.MIN_SPAN_HEIGHT_DP.dp.toPx() }
    val bottomToggleClearancePx = with(density) { StickyProcessDefaults.BOTTOM_TOGGLE_CLEARANCE_DP.dp.toPx() }
    val bottomRemainingClearancePx = with(density) { StickyProcessDefaults.BOTTOM_REMAINING_CLEARANCE_DP.dp.toPx() }

    val activeProcessBanner by remember(
        listState,
        expandedProcessSpans,
        topHideThresholdPx,
        minSpanHeightPx,
        bottomToggleClearancePx,
        bottomRemainingClearancePx
    ) {
        derivedStateOf {
            if (listState == null || expandedProcessSpans.isEmpty()) return@derivedStateOf null
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf null
            resolveActiveStickyProcessBanner(
                expandedSpans = expandedProcessSpans,
                visibleItems = visible.map { ReverseStreamVisibleItem(it.index, it.offset, it.size) },
                viewportStartOffsetPx = info.viewportStartOffset,
                viewportEndOffsetPx = info.viewportEndOffset,
                beforeContentPaddingPx = info.beforeContentPadding,
                afterContentPaddingPx = info.afterContentPadding,
                topHideThresholdPx = topHideThresholdPx,
                minSpanHeightPx = minSpanHeightPx,
                bottomToggleClearancePx = bottomToggleClearancePx,
                bottomRemainingClearancePx = bottomRemainingClearancePx
            )
        }
    }

    val rawActiveSlot = resolveUnifiedStickyTopSlot(
        thoughtsOverlay = host.activeOverlay,
        processBanner = activeProcessBanner
    )
    val activeSlot = when {
        rawActiveSlot == null -> null
        rawActiveSlot.kind == StickyTopSlotKind.PROCESS && rawActiveSlot.processBanner != null -> {
            val count = rawActiveSlot.processBanner.count
            rawActiveSlot.copy(
                state = rawActiveSlot.state.copy(
                    title = stringResource(R.string.chat_sticky_process_title),
                    countLabel = stringResource(R.string.chat_sticky_process_count, count),
                    contentDescription = stringResource(R.string.chat_sticky_process_collapse_desc)
                )
            )
        }
        else -> rawActiveSlot.copy(
            state = rawActiveSlot.state.copy(
                contentDescription = stringResource(R.string.chat_thoughts_collapse_desc)
            )
        )
    }
    var lastRendered by remember { mutableStateOf<StickyThoughtsOverlayState?>(null) }
    if (activeSlot != null) {
        lastRendered = activeSlot.state
    }
    val paper = LocalChatSurfaces.current.isPaperSurface

    AnimatedVisibility(
        visible = activeSlot != null,
        enter = if (paper) paperBookmarkEnter(fromTop = true) else fadeIn(tween(150)) + slideInVertically(tween(160)) { -it / 2 },
        exit = if (paper) paperBookmarkExit(toTop = true) else fadeOut(tween(120)) + slideOutVertically(tween(130)) { -it / 2 },
        modifier = modifier
            .padding(top = topContentPadding + 6.dp, start = 14.dp, end = 14.dp)
    ) {
        val display = activeSlot?.state ?: lastRendered ?: return@AnimatedVisibility
        val onTapCollapse: () -> Unit = {
            when (activeSlot?.kind) {
                StickyTopSlotKind.THOUGHTS -> host.triggerCollapse(activeSlot.state.key)
                StickyTopSlotKind.PROCESS -> activeSlot.processBanner?.let { onCollapseProcess?.invoke(it) }
                null -> Unit
            }
        }
        if (paper) {
            PaperStickyThoughtsRibbon(
                state = display,
                nightMode = nightMode,
                palette = palette,
                enabled = activeSlot != null,
                onCollapse = onTapCollapse
            )
        } else {
            LiquidGlassStickyThoughtsCapsule(
                state = display,
                nightMode = nightMode,
                palette = palette,
                enabled = activeSlot != null,
                onCollapse = onTapCollapse
            )
        }
    }
}

internal data class StickyThoughtsGlassSpec(
    val tier: GlassMaterialTier,
    val surfaceCore: Color,
    val elevationDp: Float,
    val starAccent: Color,
    val collapseChipFill: Color,
    val collapseActionTint: Color,
)

/**
 * Authoritative material binding for the floating sticky thoughts / process collapse capsule (ISS-196).
 * Strictly shares [GlassMaterialTier.FLOATING_GEM] and neutral pearlescent day / smoked obsidian night
 * core glaze with the top floating island and bottom jump capsule — never washing the capsule body
 * with saturated accent tint. Pure function (zero [GlassProbe] hits).
 */
internal fun resolveStickyThoughtsGlassTier(): GlassMaterialTier = GlassMaterialTier.FLOATING_GEM

internal fun resolveStickyThoughtsGlassCore(night: Boolean, palette: String): Color =
    if (night) {
        Color(0xFF070C17).copy(alpha = 0.82f)
    } else {
        Color.White.copy(alpha = 0.78f)
    }

internal fun resolveStickyThoughtsGlassSpec(
    night: Boolean,
    palette: String,
): StickyThoughtsGlassSpec {
    val accent = DreamColors.themeAccent(palette, night)
    return StickyThoughtsGlassSpec(
        tier = resolveStickyThoughtsGlassTier(),
        surfaceCore = resolveStickyThoughtsGlassCore(night = night, palette = palette),
        elevationDp = if (night) 6f else 5f,
        starAccent = accent,
        collapseChipFill = accent.copy(alpha = if (night) 0.15f else 0.085f),
        collapseActionTint = accent,
    )
}

@Composable
private fun LiquidGlassStickyThoughtsCapsule(
    state: StickyThoughtsOverlayState,
    nightMode: Boolean,
    palette: String,
    enabled: Boolean,
    onCollapse: () -> Unit
) {
    val glassSpec = resolveStickyThoughtsGlassSpec(night = nightMode, palette = palette)
    val inkMain = DreamColors.inkPrimary(nightMode, palette)
    val inkSub = DreamColors.chatSecondary(nightMode, palette)
    val cleanTitle = state.title.removePrefix("✦").trimStart()

    Box(
        modifier = Modifier
            .widthIn(max = 324.dp)
            .liquidGlassTier(
                tier = glassSpec.tier,
                shape = ContinuousCapsule,
                night = nightMode,
                palette = palette,
                surfaceCore = glassSpec.surfaceCore,
                elevation = glassSpec.elevationDp.dp
            )
            .clip(ContinuousCapsule)
            .semantics { contentDescription = state.contentDescription }
            .clickable(enabled = enabled, role = Role.Button, onClick = onCollapse)
    ) {
        Row(
            modifier = Modifier.padding(start = 11.dp, end = 5.5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (state.streaming) {
                    StreamingPulseDot(color = glassSpec.starAccent)
                } else {
                    SculptedStarburstIcon(
                        tint = glassSpec.starAccent,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Text(
                    text = cleanTitle.ifEmpty { state.title },
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain.copy(alpha = 0.92f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "· ${state.countLabel}",
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    color = inkSub.copy(alpha = 0.82f),
                    maxLines = 1
                )
            }
            Row(
                modifier = Modifier
                    .clip(ContinuousCapsule)
                    .background(glassSpec.collapseChipFill)
                    .padding(start = 7.dp, end = 4.5.dp, top = 2.5.dp, bottom = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                Text(
                    text = stringResource(R.string.common_collapse),
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = glassSpec.collapseActionTint,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = glassSpec.collapseActionTint,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

@Composable
private fun PaperStickyThoughtsRibbon(
    state: StickyThoughtsOverlayState,
    nightMode: Boolean,
    palette: String,
    enabled: Boolean,
    onCollapse: () -> Unit
) {
    val stamp = JournalPaper.stamp(palette, nightMode)
    val ink = JournalPaper.ink(nightMode)
    val inkMuted = JournalPaper.inkMuted(nightMode)
    val pillShape = RoundedCornerShape(8.dp)
    val actionShape = RoundedCornerShape(6.dp)
    val cleanTitle = state.title.removePrefix("✦").trimStart()

    Box(
        modifier = Modifier
            .widthIn(max = 328.dp)
            .journalCard(
                night = nightMode,
                cornerRadius = 8.dp,
                note = false,
                accentEdge = stamp,
                stackedShadow = true
            )
            .clip(pillShape)
            .semantics { contentDescription = state.contentDescription; role = Role.Button }
            .paperStampClick(stamp, enabled, bookmark = true) { onCollapse(); true }
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (state.streaming) {
                    StreamingPulseDot(color = stamp)
                } else {
                    SculptedStarburstIcon(
                        tint = stamp,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Text(
                    text = cleanTitle.ifEmpty { state.title },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (state.streaming) stamp else ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "· ${state.countLabel}",
                    fontSize = 11.sp,
                    color = inkMuted,
                    maxLines = 1
                )
            }
            Row(
                modifier = Modifier
                    .clip(actionShape)
                    .background(stamp.copy(alpha = if (nightMode) 0.18f else 0.10f))
                    .border(
                        width = 0.7.dp,
                        color = stamp.copy(alpha = if (nightMode) 0.45f else 0.36f),
                        shape = actionShape
                    )
                    .padding(start = 8.dp, end = 5.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.common_collapse),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = stamp,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = stamp,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
