package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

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
): ExpandedProcessTopBanner? = resolveActiveStickyProcessBanner(
    expandedSpans, visibleItems, viewportStartOffsetPx, viewportEndOffsetPx,
    beforeContentPaddingPx, afterContentPaddingPx, topHideThresholdPx, minSpanHeightPx,
    bottomToggleClearancePx, bottomRemainingClearancePx,
    indexOf = { it.index }, offsetOf = { it.offsetPx }, sizeOf = { it.sizePx },
)

internal fun resolveActiveStickyProcessBanner(
    expandedSpans: List<StickyProcessSpan>,
    layout: LazyListLayoutInfo,
    topHideThresholdPx: Float,
    minSpanHeightPx: Float,
    bottomToggleClearancePx: Float,
    bottomRemainingClearancePx: Float,
): ExpandedProcessTopBanner? = resolveActiveStickyProcessBanner(
    expandedSpans, layout.visibleItemsInfo, layout.viewportStartOffset, layout.viewportEndOffset,
    layout.beforeContentPadding, layout.afterContentPadding, topHideThresholdPx, minSpanHeightPx,
    bottomToggleClearancePx, bottomRemainingClearancePx,
    indexOf = { it.index }, offsetOf = { it.offset }, sizeOf = { it.size },
)

private inline fun <T> resolveActiveStickyProcessBanner(
    expandedSpans: List<StickyProcessSpan>,
    visibleItems: List<T>,
    viewportStartOffsetPx: Int,
    viewportEndOffsetPx: Int,
    beforeContentPaddingPx: Int,
    afterContentPaddingPx: Int,
    topHideThresholdPx: Float,
    minSpanHeightPx: Float,
    bottomToggleClearancePx: Float,
    bottomRemainingClearancePx: Float,
    indexOf: (T) -> Int,
    offsetOf: (T) -> Int,
    sizeOf: (T) -> Int,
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
        val index = indexOf(item)
        val offset = offsetOf(item)
        if (index < minVisibleIndex) minVisibleIndex = index
        if (index > maxVisibleIndex) maxVisibleIndex = index
        val itemTopY = (readableTopAxis - (offset + sizeOf(item))).toFloat()
        val itemBottomY = (readableTopAxis - offset).toFloat()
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
        if (span.bottomProcessReverseIndex > maxVisibleIndex || span.topProcessReverseIndex < minVisibleIndex) continue

        var visibleProcessOverlapPx = 0f
        var maxProcessBottomY = Float.NEGATIVE_INFINITY
        var topItemY = Float.NaN
        var finalItemY = Float.NaN

        for (item in visibleItems) {
            val index = indexOf(item)
            if (index == span.finalReverseIndex) {
                finalItemY = (readableTopAxis - (offsetOf(item) + sizeOf(item))).toFloat()
            } else if (index in span.bottomProcessReverseIndex..span.topProcessReverseIndex) {
                val offset = offsetOf(item)
                val itemTopY = (readableTopAxis - (offset + sizeOf(item))).toFloat()
                val itemBottomY = (readableTopAxis - offset).toFloat()
                if (index == span.topProcessReverseIndex) topItemY = itemTopY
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
        val spanTopY: Float = if (!topItemY.isNaN()) {
            if (topItemY >= -hideThreshold) continue
            topItemY
        } else {
            if (span.topProcessReverseIndex <= maxVisibleIndex) continue
            minOf(highestVisibleTopY, -hideThreshold)
        }

        // Bottom control (`TurnProcessToggleBar` at top of final reply) must still be below readable bottom zone.
        val spanBottomY: Float = if (!finalItemY.isNaN()) {
            if (finalItemY <= bottomClearThresholdY) continue
            finalItemY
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

internal data class StickyMetrics(
    val topInsetPx: Float,
    val bottomInsetPx: Float,
    val headerClearancePx: Float,
    val minCardHeightPx: Float,
    val bottomClearancePx: Float,
    val bottomPillGuardPx: Float
)

private class RegisteredThoughtsEntry(
    var overlay: StickyThoughtsOverlayState,
    var coords: LayoutCoordinates?,
    var hasBottomCollapsePill: Boolean,
    var onCollapse: () -> Unit
)

internal class PositionedStickyThoughtsHost(
    private val metrics: () -> StickyMetrics,
    private val observeListLayout: () -> Unit,
) : StickyThoughtsHost {
    private val entries = LinkedHashMap<String, RegisteredThoughtsEntry>()
    private var viewportCoords: LayoutCoordinates? = null
    private var generation = 0
    private val geometryChanged = mutableIntStateOf(0)

    // Placement callbacks only publish invalidation. The isolated slot queries the settled
    // coordinates once per observed snapshot, even if every expanded card moved in that layout.
    override val activeOverlay: StickyThoughtsOverlayState? by derivedStateOf(structuralEqualityPolicy()) {
        geometryChanged.intValue
        val viewport = viewportCoords ?: return@derivedStateOf null
        if (!viewport.isAttached || entries.isEmpty()) return@derivedStateOf null
        observeListLayout()
        val viewportHeight = viewport.size.height.toFloat()
        if (viewportHeight <= 0f) return@derivedStateOf null

        val m = metrics()
        val top = m.topInsetPx.coerceIn(0f, viewportHeight)
        val bottom = (viewportHeight - m.bottomInsetPx).coerceIn(top, viewportHeight)
        var winner: StickyThoughtsOverlayState? = null
        var winnerTop = Float.NEGATIVE_INFINITY
        for (entry in entries.values) {
            val coords = entry.coords ?: continue
            if (!coords.isAttached) continue
            val rect = runCatching { viewport.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull()
                ?: continue
            if (rect.top > winnerTop && evaluateStickyThoughtsOverlay(
                    cardTopPx = rect.top, cardBottomPx = rect.bottom, viewportTopPx = top, viewportBottomPx = bottom,
                    headerClearancePx = m.headerClearancePx, minCardHeightPx = m.minCardHeightPx,
                    bottomClearancePx = m.bottomClearancePx, hasBottomCollapsePill = entry.hasBottomCollapsePill,
                    bottomPillGuardPx = m.bottomPillGuardPx,
                )
            ) {
                winner = entry.overlay
                winnerTop = rect.top
            }
        }
        winner
    }

    override fun updateViewportCoordinates(coords: LayoutCoordinates) {
        viewportCoords = coords
        refresh()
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
        val entry = entries[key]
        if (entry == null) {
            entries[key] = RegisteredThoughtsEntry(
                StickyThoughtsOverlayState(key, title, countLabel, streaming), coords, hasBottomCollapsePill, onCollapse,
            )
            refresh()
            return
        }
        val overlay = entry.overlay
        val textChanged = overlay.title != title || overlay.countLabel != countLabel || overlay.streaming != streaming
        val bottomPillChanged = entry.hasBottomCollapsePill != hasBottomCollapsePill
        if (textChanged) entry.overlay = StickyThoughtsOverlayState(key, title, countLabel, streaming)
        entry.hasBottomCollapsePill = hasBottomCollapsePill
        entry.onCollapse = onCollapse
        if (coords != null) entry.coords = coords
        // LayoutCoordinates are reused and may represent a different position on every callback.
        if (coords != null || textChanged || bottomPillChanged) refresh()
    }

    override fun unregister(key: String) {
        if (entries.remove(key) != null) refresh()
    }

    override fun refresh() {
        geometryChanged.intValue = ++generation
    }

    override fun triggerCollapse(key: String) {
        val removed = entries.remove(key) ?: return
        refresh()
        removed.onCollapse()
    }
}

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
    return remember(listState) {
        // Track layout results, including jumps and remeasurements at the same scroll offset.
        PositionedStickyThoughtsHost(metrics = { metrics }, observeListLayout = { listState.layoutInfo })
    }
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
    onCollapseProcess: ((ExpandedProcessTopBanner) -> Unit)? = null,
    onOpenProcess: ((ExpandedProcessTopBanner) -> Unit)? = null,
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
        derivedStateOf(structuralEqualityPolicy()) {
            if (listState == null || expandedProcessSpans.isEmpty()) return@derivedStateOf null
            resolveActiveStickyProcessBanner(
                expandedSpans = expandedProcessSpans,
                layout = listState.layoutInfo,
                topHideThresholdPx = topHideThresholdPx,
                minSpanHeightPx = minSpanHeightPx,
                bottomToggleClearancePx = bottomToggleClearancePx,
                bottomRemainingClearancePx = bottomRemainingClearancePx
            )
        }
    }

    val thoughtsOverlay = host.activeOverlay
    val rawActiveSlot = resolveUnifiedStickyTopSlot(thoughtsOverlay, if (thoughtsOverlay == null) activeProcessBanner else null)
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

    AnimatedVisibility(
        visible = activeSlot != null,
        enter = fadeIn(tween(150)) + slideInVertically(tween(160)) { -it / 2 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(130)) { -it / 2 },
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
        val onTapOpenProcess: (() -> Unit)? = if (
            activeSlot?.kind == StickyTopSlotKind.PROCESS &&
            activeSlot.processBanner != null &&
            onOpenProcess != null
        ) {
            { activeSlot.processBanner.let { onOpenProcess(it) } }
        } else {
            null
        }
        StickyThoughtsFloatingRibbon(
            state = display,
            enabled = activeSlot != null,
            onCollapse = onTapCollapse,
            onOpenProcess = onTapOpenProcess,
        )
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
 * Authoritative material binding spec for floating sticky thoughts / process collapse contracts.
 * Resolves via skin tokens (zero GlassProbe hits).
 */
internal fun resolveStickyThoughtsGlassTier(): GlassMaterialTier = GlassMaterialTier.FLOATING_GEM

internal fun resolveStickyThoughtsGlassCore(night: Boolean, palette: String): Color {
    val glassTokens = BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = night, palette = palette)
    return if (night) {
        glassTokens.colors.insetBg.copy(alpha = 0.82f)
    } else {
        glassTokens.colors.cardBg.copy(alpha = 0.78f)
    }
}

internal fun resolveStickyThoughtsGlassSpec(
    night: Boolean,
    palette: String,
): StickyThoughtsGlassSpec {
    val glassTokens = BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = night, palette = palette)
    val accent = glassTokens.colors.accent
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
private fun StickyThoughtsFloatingRibbon(
    state: StickyThoughtsOverlayState,
    enabled: Boolean,
    onCollapse: () -> Unit,
    onOpenProcess: (() -> Unit)? = null,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val cleanTitle = state.title.removePrefix("✦").trimStart()
    val processDesc = stringResource(R.string.chat_paper_turn_process_title)

    Box(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .let { mod ->
                with(surfaceProvider) {
                    mod.floatingOverlaySurface(
                        tokens = skinTokens,
                        tint = accent,
                        shape = skinTokens.shapes.chip,
                    )
                }
            }
            .semantics { contentDescription = state.contentDescription }
            .clickable(enabled = enabled, role = Role.Button, onClick = onCollapse)
    ) {
        Row(
            modifier = Modifier.padding(start = 11.dp, end = 6.dp, top = 5.5.dp, bottom = 5.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (state.streaming) {
                    StreamingPulseDot(color = accent)
                } else {
                    SculptedStarburstIcon(
                        tint = accent,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Text(
                    text = cleanTitle.ifEmpty { state.title },
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (state.streaming) accent else inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "· ${state.countLabel}",
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    color = inkSub,
                    maxLines = 1
                )
            }
            if (onOpenProcess != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = with(surfaceProvider) {
                        Modifier.tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = accent,
                            selected = false,
                            shape = skinTokens.shapes.badge,
                        )
                    }
                        .semantics { contentDescription = processDesc }
                        .clickable(enabled = enabled, role = Role.Button, onClick = onOpenProcess)
                        .padding(horizontal = 7.dp, vertical = 3.5.dp),
                ) {
                    PadInspectorTabGlyph(
                        tab = PadInspectorTab.PROGRESS,
                        tint = accent,
                        size = 12.5.dp,
                    )
                }
            }
            Row(
                modifier = with(surfaceProvider) {
                    Modifier.tintedBadgeSurface(
                        tokens = skinTokens,
                        tone = accent,
                        selected = false,
                        shape = skinTokens.shapes.badge,
                    )
                }
                    .padding(start = 7.dp, end = 4.5.dp, top = 2.5.dp, bottom = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                Text(
                    text = stringResource(R.string.common_collapse),
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}
