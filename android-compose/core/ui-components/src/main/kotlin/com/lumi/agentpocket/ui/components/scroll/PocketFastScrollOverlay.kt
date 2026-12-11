package com.lumi.agentpocket.ui.components.scroll

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollPreview
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollSide
import com.lumi.agentpocket.ui.contract.scroll.resolveUiFastScrollPlacement
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

public val PocketFastScrollHitWidth: Dp = 26.dp

public fun LazyListState.shouldShowPocketFastScroller(rowCount: Int): Boolean =
    PocketFastScrollMath.shouldShow(rowCount, canScrollBackward || canScrollForward)

public fun LazyListState.shouldShowPocketOverflowFastScroller(
    rowCount: Int = layoutInfo.totalItemsCount,
    minItems: Int = PocketFastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER,
): Boolean = PocketFastScrollMath.shouldShowOverflow(
    totalItems = rowCount,
    overflows = canScrollBackward || canScrollForward,
    minItems = minItems,
)

public object PocketFastScrollMath {
    public const val MIN_ITEMS_FOR_SCROLLER: Int = 6
    public const val MIN_OVERFLOW_ITEMS_FOR_SCROLLER: Int = 2

    public fun shouldShow(totalItems: Int, overflows: Boolean): Boolean =
        totalItems >= MIN_ITEMS_FOR_SCROLLER && overflows

    public fun shouldShowOverflow(
        totalItems: Int,
        overflows: Boolean,
        minItems: Int = MIN_OVERFLOW_ITEMS_FOR_SCROLLER,
    ): Boolean = totalItems >= minItems.coerceAtLeast(1) && overflows

    public fun fractionForScroll(firstVisibleIndex: Int, visibleCount: Int, totalItems: Int): Float {
        if (totalItems <= 1) return 0f
        val maxFirst = (totalItems - visibleCount.coerceAtLeast(1)).coerceAtLeast(1)
        return (firstVisibleIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    }

    public fun targetRowIndexForFraction(fraction: Float, totalItems: Int): Int {
        if (totalItems <= 1) return 0
        val clamped = fraction.coerceIn(0f, 1f)
        return (clamped * (totalItems - 1)).roundToInt().coerceIn(0, totalItems - 1)
    }

    public fun lazyListIndexForRow(rowIndex: Int, hasHeaderRow: Boolean): Int =
        rowIndex.coerceAtLeast(0) + if (hasHeaderRow) 1 else 0

    public fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
        return fraction.coerceIn(0f, 1f) * travel
    }
}

public object PocketScrollStateFastScrollMath {
    public fun shouldShow(maxValuePx: Int, minOverflowPx: Int = 1): Boolean =
        maxValuePx >= minOverflowPx.coerceAtLeast(1)

    public fun fractionForScroll(valuePx: Int, maxValuePx: Int): Float {
        if (maxValuePx <= 0) return 0f
        return (valuePx.toFloat() / maxValuePx.toFloat()).coerceIn(0f, 1f)
    }

    public fun targetScrollPxForFraction(fraction: Float, maxValuePx: Int): Int {
        if (maxValuePx <= 0) return 0
        return (fraction.coerceIn(0f, 1f) * maxValuePx.toFloat()).roundToInt().coerceIn(0, maxValuePx)
    }

    public fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float =
        PocketFastScrollMath.thumbOffsetPx(fraction, trackHeightPx, thumbHeightPx)

    public fun fractionFromPointerY(yPx: Float, trackHeightPx: Float, thumbHeightPx: Float): Float {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        return ((yPx - thumbHeightPx / 2f) / travel).coerceIn(0f, 1f)
    }
}

private fun resolveFastScrollerRailColor(tokens: UiSkinTokens, isDragging: Boolean): Color {
    val baseAlpha = tokens.colors.divider.alpha.coerceAtLeast(0.18f)
    val targetAlpha = if (isDragging) {
        (baseAlpha * 1.6f).coerceIn(0.28f, 0.82f)
    } else {
        baseAlpha.coerceIn(0.16f, 0.52f)
    }
    return tokens.colors.divider.copy(alpha = targetAlpha)
}

private fun resolveFastScrollerHaloAlpha(tokens: UiSkinTokens, isDragging: Boolean): Float {
    if (!isDragging) return 0f
    return when {
        tokens.capabilities.floatingChrome && tokens.night -> 0.34f
        tokens.capabilities.floatingChrome -> 0.24f
        tokens.night -> 0.22f
        else -> 0.14f
    }
}

/**
 * Skin-agnostic edge draggable fast-scroll overlay for a caller-owned [LazyListState].
 * Supports docking on either horizontal edge via [side] while preserving linear scrubbing,
 * tactile thumb expansion (6dp -> 11dp), haptic ticks, and an inward-popping position preview
 * rendered exclusively via [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 */
@Composable
public fun PocketLazyListFastScroller(
    rowCount: Int,
    description: String,
    previewAt: (Int) -> UiFastScrollPreview?,
    listState: LazyListState,
    hasHeaderRow: Boolean = false,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    hitWidth: Dp = 26.dp,
    side: UiFastScrollSide = UiFastScrollSide.RIGHT,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val latestOnScrubbingChange by rememberUpdatedState(onScrubbingChange)
    val placement = resolveUiFastScrollPlacement(side)

    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    var showBubble by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeRowIndex by remember { mutableIntStateOf(0) }
    var lastHapticRow by remember { mutableIntStateOf(-1) }

    val scrollFraction by remember(listState, rowCount, hasHeaderRow) {
        derivedStateOf {
            if (!listState.canScrollBackward) return@derivedStateOf 0f
            if (!listState.canScrollForward) return@derivedStateOf 1f
            val visible = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val firstRow = (listState.firstVisibleItemIndex - if (hasHeaderRow) 1 else 0).coerceAtLeast(0)
            PocketFastScrollMath.fractionForScroll(firstRow, visible, rowCount)
        }
    }

    val effectiveFraction = if (isDragging) dragFraction else scrollFraction
    val thumbHeightDp = 52.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val floatingChrome = tokens.capabilities.floatingChrome
    val railShape = if (floatingChrome) CircleShape else RoundedCornerShape(3.dp)
    val thumbShape = if (floatingChrome) CircleShape else RoundedCornerShape(5.dp)

    val thumbWidthDp by animateDpAsState(
        targetValue = if (isDragging) 11.dp else 6.dp,
        animationSpec = tween(120),
        label = "pocketLazyFastScrollThumbWidth",
    )
    val thumbHaloAlpha by animateFloatAsState(
        targetValue = resolveFastScrollerHaloAlpha(tokens, isDragging),
        animationSpec = tween(120),
        label = "pocketLazyFastScrollThumbHalo",
    )
    val thumbOffsetPx = PocketFastScrollMath.thumbOffsetPx(effectiveFraction, trackHeightPx, thumbHeightPx)

    DisposableEffect(Unit) {
        onDispose { latestOnScrubbingChange(false) }
    }

    LaunchedEffect(isDragging) {
        latestOnScrubbingChange(isDragging)
        if (isDragging) {
            showBubble = true
        } else {
            delay(200L)
            showBubble = false
        }
    }

    fun scrubToY(yPx: Float) {
        if (rowCount <= 0) return
        val fraction = PocketScrollStateFastScrollMath.fractionFromPointerY(
            yPx = yPx,
            trackHeightPx = trackHeightPx.coerceAtLeast(1f),
            thumbHeightPx = thumbHeightPx,
        )
        dragFraction = fraction
        val targetRow = PocketFastScrollMath.targetRowIndexForFraction(fraction, rowCount)
        activeRowIndex = targetRow
        if (targetRow == lastHapticRow) return
        lastHapticRow = targetRow
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val lazyIdx = PocketFastScrollMath.lazyListIndexForRow(targetRow, hasHeaderRow)
        listState.requestScrollToItem(lazyIdx)
    }

    Box(modifier = modifier) {
        val bubbleHeightPx = with(density) { 48.dp.toPx() }
        val bubbleY = (thumbOffsetPx + (thumbHeightPx - bubbleHeightPx) / 2f)
            .coerceIn(4f, (trackHeightPx - bubbleHeightPx - 4f).coerceAtLeast(4f))

        val bubblePivot = TransformOrigin(placement.bubbleScalePivotX, 0.5f)
        AnimatedVisibility(
            visible = showBubble,
            enter = fadeIn(tween(100)) + scaleIn(tween(110), initialScale = 0.92f, transformOrigin = bubblePivot),
            exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.94f, transformOrigin = bubblePivot),
            modifier = Modifier
                .align(placement.bubbleAlignment)
                .offset {
                    IntOffset(
                        x = placement.bubbleOffsetXPx(hitWidthPx = hitWidth.toPx(), gapPx = 4.dp.toPx()).roundToInt(),
                        y = bubbleY.roundToInt(),
                    )
                },
        ) {
            previewAt(activeRowIndex)?.let { preview ->
                val bubbleShape = tokens.shapes.card
                val shadowModifier = if (floatingChrome) {
                    Modifier.shadow(
                        elevation = 6.dp,
                        shape = bubbleShape,
                        ambientColor = Color.Black.copy(alpha = 0.16f),
                        spotColor = Color.Black.copy(alpha = 0.22f),
                    )
                } else {
                    Modifier
                }
                Column(
                    modifier = Modifier
                        .widthIn(min = 128.dp, max = 210.dp)
                        .then(shadowModifier)
                        .let { mod ->
                            with(surfaceProvider) {
                                mod.floatingOverlaySurface(
                                    tokens = tokens,
                                    tint = tokens.colors.divider,
                                    shape = bubbleShape,
                                )
                            }
                        }
                        .clip(bubbleShape)
                        .background(tokens.colors.modalBg.copy(alpha = if (floatingChrome) 0.94f else 0.98f))
                        .border(if (floatingChrome) 0.75.dp else 1.dp, tokens.colors.divider, bubbleShape)
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = preview.position,
                            color = tokens.colors.accent,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        if (preview.detail.isNotBlank()) {
                            Text(
                                text = "· ${preview.detail}",
                                color = tokens.colors.inkSecondary,
                                fontSize = 11.sp,
                                fontFamily = tokens.typography.metaFont,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                    Text(
                        text = preview.title,
                        color = tokens.colors.inkPrimary,
                        fontSize = 11.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.5.dp),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(placement.railBoxAlignment)
                .width(hitWidth)
                .fillMaxHeight()
                .padding(vertical = 8.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = description }
                .pointerInput(listState, rowCount, hasHeaderRow, side) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isDragging = true
                        lastHapticRow = -1
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        scrubToY(down.position.y)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: break
                                change.consume()
                                scrubToY(change.position.y)
                                if (!change.pressed) break
                            }
                        } finally {
                            isDragging = false
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .align(placement.railLineAlignment)
                    .padding(
                        start = placement.startEdgePadding(4.dp),
                        end = placement.endEdgePadding(4.dp),
                    )
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(railShape)
                    .background(resolveFastScrollerRailColor(tokens, isDragging)),
            )
            if (thumbHaloAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(placement.thumbAlignment)
                        .offset { IntOffset(x = 0, y = (thumbOffsetPx - 4.dp.toPx()).roundToInt()) }
                        .width(18.dp)
                        .height(thumbHeightDp + 8.dp)
                        .clip(thumbShape)
                        .background(tokens.colors.accent.copy(alpha = thumbHaloAlpha)),
                )
            }
            val thumbEdgeInset = if (isDragging) 1.5.dp else 2.5.dp
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(placement.thumbAlignment)
                    .padding(
                        start = placement.startEdgePadding(thumbEdgeInset),
                        end = placement.endEdgePadding(thumbEdgeInset),
                    )
                    .offset { IntOffset(x = 0, y = thumbOffsetPx.roundToInt()) }
                    .width(thumbWidthDp)
                    .height(thumbHeightDp)
                    .clip(thumbShape)
                    .background(tokens.colors.accent.copy(alpha = if (isDragging) 0.98f else 0.78f)),
            ) {
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(railShape)
                            .background(tokens.colors.onAccent.copy(alpha = 0.86f)),
                    )
                }
            }
        }
    }
}

/**
 * Skin-agnostic edge draggable fast-scroll overlay for [ScrollState] containers.
 * Only renders when `scrollState.maxValue >= minOverflowPx`.
 */
@Composable
public fun PocketScrollStateFastScroller(
    scrollState: ScrollState,
    description: String,
    minOverflowPx: Int = 1,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    hitWidth: Dp = 26.dp,
    side: UiFastScrollSide = UiFastScrollSide.RIGHT,
) {
    val visible by remember(scrollState, minOverflowPx) {
        derivedStateOf { PocketScrollStateFastScrollMath.shouldShow(scrollState.maxValue, minOverflowPx) }
    }
    if (!visible) return

    PocketPixelFastScroller(
        scrollKey = scrollState,
        description = description,
        position = { PocketScrollStateFastScrollMath.fractionForScroll(scrollState.value, scrollState.maxValue) },
        openScrub = {
            { fraction ->
                scrollState.scrollTo(
                    PocketScrollStateFastScrollMath.targetScrollPxForFraction(fraction, scrollState.maxValue),
                )
                Unit
            }
        },
        modifier = modifier,
        onScrubbingChange = onScrubbingChange,
        hitWidth = hitWidth,
        side = side,
    )
}

/**
 * Skin-agnostic pixel-level fast-scroll rail supporting conflated asynchronous scrub updates,
 * left/right edge docking via [side], and optional thumb-hit gating.
 */
@Composable
public fun PocketPixelFastScroller(
    scrollKey: Any,
    description: String,
    position: () -> Float,
    openScrub: () -> suspend (Float) -> Unit,
    modifier: Modifier = Modifier,
    onScrubbingChange: (Boolean) -> Unit = {},
    hitWidth: Dp = 26.dp,
    requireThumbHit: Boolean = false,
    side: UiFastScrollSide = UiFastScrollSide.RIGHT,
) {
    val tokens = LocalUiSkinTokens.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val latestPosition by rememberUpdatedState(position)
    val latestOpenScrub by rememberUpdatedState(openScrub)
    val latestOnScrubbingChange by rememberUpdatedState(onScrubbingChange)
    val placement = resolveUiFastScrollPlacement(side)

    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val thumbHeightDp = 52.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val floatingChrome = tokens.capabilities.floatingChrome
    val railShape = if (floatingChrome) CircleShape else RoundedCornerShape(3.dp)
    val thumbShape = if (floatingChrome) CircleShape else RoundedCornerShape(5.dp)

    val thumbWidthDp by animateDpAsState(
        targetValue = if (isDragging) 11.dp else 6.dp,
        animationSpec = tween(120),
        label = "pocketPixelFastScrollThumbWidth",
    )
    val thumbHaloAlpha by animateFloatAsState(
        targetValue = resolveFastScrollerHaloAlpha(tokens, isDragging),
        animationSpec = tween(120),
        label = "pocketPixelFastScrollThumbHalo",
    )

    fun currentThumbOffsetPx(): Float = PocketScrollStateFastScrollMath.thumbOffsetPx(
        fraction = if (isDragging) dragFraction else latestPosition(),
        trackHeightPx = trackHeightPx,
        thumbHeightPx = thumbHeightPx,
    )

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .align(placement.railBoxAlignment)
                .width(hitWidth)
                .fillMaxHeight()
                .padding(vertical = 8.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = description }
                .pointerInput(scrollKey, thumbHeightPx, requireThumbHit, side) {
                    coroutineScope {
                        var previousDrag: Job? = null
                        var dragGeneration = 0
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val thumbTop = currentThumbOffsetPx()
                            val hitSlop = if (requireThumbHit) 18.dp.toPx() else 0f
                            val onThumb = down.position.y in (thumbTop - hitSlop)..(thumbTop + thumbHeightPx + hitSlop)
                            if (requireThumbHit && !onThumb) return@awaitEachGesture
                            down.consume()
                            val gripOffset = if (onThumb) {
                                (down.position.y - thumbTop).coerceIn(0f, thumbHeightPx)
                            } else {
                                thumbHeightPx / 2f
                            }
                            val scrubTo = latestOpenScrub()
                            val requests = Channel<Float>(Channel.CONFLATED)
                            val generation = ++dragGeneration
                            previousDrag?.cancel()
                            previousDrag = launch(start = CoroutineStart.UNDISPATCHED) {
                                val onScrubbing = latestOnScrubbingChange
                                onScrubbing(true)
                                try {
                                    for (fraction in requests) scrubTo(fraction)
                                } finally {
                                    if (generation == dragGeneration) onScrubbing(false)
                                }
                            }
                            dragFraction = latestPosition()
                            isDragging = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            var lastBucket = (dragFraction * 10f).roundToInt()

                            fun send(y: Float) {
                                val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
                                val fraction = ((y - gripOffset) / travel).coerceIn(0f, 1f)
                                dragFraction = fraction
                                val bucket = (fraction * 10f).roundToInt()
                                if (lastBucket != bucket) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastBucket = bucket
                                requests.trySend(fraction)
                            }

                            try {
                                if (!onThumb) send(down.position.y)
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed) break
                                    if (change.position.y != change.previousPosition.y) send(change.position.y)
                                    change.consume()
                                    if (!change.pressed) break
                                }
                            } finally {
                                requests.close()
                                isDragging = false
                            }
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .align(placement.railLineAlignment)
                    .padding(
                        start = placement.startEdgePadding(4.dp),
                        end = placement.endEdgePadding(4.dp),
                    )
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(railShape)
                    .background(resolveFastScrollerRailColor(tokens, isDragging)),
            )
            if (thumbHaloAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(placement.thumbAlignment)
                        .offset { IntOffset(x = 0, y = (currentThumbOffsetPx() - 4.dp.toPx()).roundToInt()) }
                        .width(18.dp)
                        .height(thumbHeightDp + 8.dp)
                        .clip(thumbShape)
                        .background(tokens.colors.accent.copy(alpha = thumbHaloAlpha)),
                )
            }
            val thumbEdgeInset = if (isDragging) 1.5.dp else 2.5.dp
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(placement.thumbAlignment)
                    .padding(
                        start = placement.startEdgePadding(thumbEdgeInset),
                        end = placement.endEdgePadding(thumbEdgeInset),
                    )
                    .offset { IntOffset(x = 0, y = currentThumbOffsetPx().roundToInt()) }
                    .width(thumbWidthDp)
                    .height(thumbHeightDp)
                    .clip(thumbShape)
                    .background(tokens.colors.accent.copy(alpha = if (isDragging) 0.98f else 0.78f)),
            ) {
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(railShape)
                            .background(tokens.colors.onAccent.copy(alpha = 0.86f)),
                    )
                }
            }
        }
    }
}
