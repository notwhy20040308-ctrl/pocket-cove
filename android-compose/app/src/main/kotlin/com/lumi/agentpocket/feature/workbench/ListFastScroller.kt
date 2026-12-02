package com.lumi.agentpocket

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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val FastScrollHitWidth = 26.dp

internal fun LazyListState.showFastScroller(rowCount: Int): Boolean =
    FastScrollMath.shouldShow(rowCount, canScrollBackward || canScrollForward)

internal fun LazyListState.showOverflowFastScroller(
    rowCount: Int = layoutInfo.totalItemsCount,
    minItems: Int = FastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER
): Boolean = FastScrollMath.shouldShowOverflow(
    totalItems = rowCount,
    overflows = canScrollBackward || canScrollForward,
    minItems = minItems
)

internal object FastScrollMath {
    const val MIN_ITEMS_FOR_SCROLLER = 6
    const val MIN_OVERFLOW_ITEMS_FOR_SCROLLER = 2

    fun shouldShow(totalItems: Int, overflows: Boolean): Boolean =
        totalItems >= MIN_ITEMS_FOR_SCROLLER && overflows

    fun shouldShowOverflow(
        totalItems: Int,
        overflows: Boolean,
        minItems: Int = MIN_OVERFLOW_ITEMS_FOR_SCROLLER
    ): Boolean = totalItems >= minItems.coerceAtLeast(1) && overflows

    fun fractionForScroll(firstVisibleIndex: Int, visibleCount: Int, totalItems: Int): Float {
        if (totalItems <= 1) return 0f
        val maxFirst = (totalItems - visibleCount.coerceAtLeast(1)).coerceAtLeast(1)
        return (firstVisibleIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    }

    fun targetRowIndexForFraction(fraction: Float, totalItems: Int): Int {
        if (totalItems <= 1) return 0
        val clamped = fraction.coerceIn(0f, 1f)
        return (clamped * (totalItems - 1)).roundToInt().coerceIn(0, totalItems - 1)
    }

    fun lazyListIndexForRow(rowIndex: Int, hasHeaderRow: Boolean): Int =
        (rowIndex.coerceAtLeast(0)) + if (hasHeaderRow) 1 else 0

    fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
        return fraction.coerceIn(0f, 1f) * travel
    }
}

internal object ScrollStateFastScrollMath {
    fun shouldShow(maxValuePx: Int, minOverflowPx: Int = 1): Boolean =
        maxValuePx >= minOverflowPx.coerceAtLeast(1)

    fun fractionForScroll(valuePx: Int, maxValuePx: Int): Float {
        if (maxValuePx <= 0) return 0f
        return (valuePx.toFloat() / maxValuePx.toFloat()).coerceIn(0f, 1f)
    }

    fun targetScrollPxForFraction(fraction: Float, maxValuePx: Int): Int {
        if (maxValuePx <= 0) return 0
        return (fraction.coerceIn(0f, 1f) * maxValuePx.toFloat()).roundToInt().coerceIn(0, maxValuePx)
    }

    fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float =
        FastScrollMath.thumbOffsetPx(fraction, trackHeightPx, thumbHeightPx)

    fun fractionFromPointerY(yPx: Float, trackHeightPx: Float, thumbHeightPx: Float): Float {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        return ((yPx - thumbHeightPx / 2f) / travel).coerceIn(0f, 1f)
    }
}

internal data class FastScrollPreview(val position: String, val title: String, val detail: String = "")

/**
 * Right-edge draggable Fast Scroller with instant linear scrubbing, haptic ticks,
 * and a position preview supplied by the list.
 * Strictly zero `GlassProbe` hits when `paper == true`.
 */
@Composable
internal fun ListFastScroller(
    rowCount: Int,
    description: String,
    previewAt: (Int) -> FastScrollPreview?,
    listState: LazyListState,
    hasHeaderRow: Boolean,
    paper: Boolean,
    night: Boolean,
    palette: String,
    ink: Color,
    secondary: Color,
    accent: Color,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current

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
            FastScrollMath.fractionForScroll(firstRow, visible, rowCount)
        }
    }

    val effectiveFraction = if (isDragging) dragFraction else scrollFraction
    val thumbHeightDp = 52.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val thumbWidthDp by animateDpAsState(
        targetValue = if (isDragging) 11.dp else 6.dp,
        animationSpec = tween(120),
        label = "outlineThumbWidth"
    )
    val thumbHaloAlpha by animateFloatAsState(
        targetValue = if (isDragging) (if (night) 0.34f else 0.24f) else 0f,
        animationSpec = tween(120),
        label = "outlineThumbHalo"
    )
    val thumbOffsetPx = FastScrollMath.thumbOffsetPx(effectiveFraction, trackHeightPx, thumbHeightPx)

    DisposableEffect(Unit) {
        onDispose { onScrubbingChange(false) }
    }

    LaunchedEffect(isDragging) {
        onScrubbingChange(isDragging)
        if (isDragging) {
            showBubble = true
        } else {
            delay(200L)
            showBubble = false
        }
    }

    fun scrubToY(yPx: Float) {
        val h = trackHeightPx.coerceAtLeast(1f)
        val fraction = ((yPx - thumbHeightPx / 2f) / (h - thumbHeightPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
        dragFraction = fraction
        val targetRow = FastScrollMath.targetRowIndexForFraction(fraction, rowCount)
        activeRowIndex = targetRow
        if (targetRow == lastHapticRow) return
        lastHapticRow = targetRow
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val lazyIdx = FastScrollMath.lazyListIndexForRow(targetRow, hasHeaderRow)
        listState.requestScrollToItem(lazyIdx)
    }

    Box(modifier = modifier) {
        // Keep the preview to the left of the finger.
        val bubbleHeightPx = with(density) { 48.dp.toPx() }
        val bubbleY = (thumbOffsetPx + (thumbHeightPx - bubbleHeightPx) / 2f)
            .coerceIn(4f, (trackHeightPx - bubbleHeightPx - 4f).coerceAtLeast(4f))

        AnimatedVisibility(
            visible = showBubble,
            enter = fadeIn(tween(100)) + scaleIn(tween(110), initialScale = 0.92f),
            exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.94f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = (-30.dp.toPx()).roundToInt(), y = bubbleY.roundToInt()) }
        ) {
            previewAt(activeRowIndex)?.let { preview ->
                val bubbleShape = if (paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(14.dp)
                val bubbleBg = when {
                    paper -> JournalPaper.card(night)
                    night -> Color(0xFF10192D).copy(alpha = 0.94f)
                    else -> DreamColors.frostedSheetTop(false, palette).copy(alpha = 0.96f)
                }
                val bubbleBorder = when {
                    paper -> JournalPaper.rule(night)
                    night -> Color.White.copy(alpha = 0.22f)
                    else -> Color.White.copy(alpha = 0.85f)
                }
                Column(
                    modifier = Modifier
                        .widthIn(min = 128.dp, max = 210.dp)
                        .then(
                            if (paper) Modifier.border(1.dp, bubbleBorder, bubbleShape)
                            else Modifier
                                .shadow(6.dp, bubbleShape, ambientColor = Color.Black.copy(alpha = 0.16f), spotColor = Color.Black.copy(alpha = 0.22f))
                                .border(0.75.dp, bubbleBorder, bubbleShape)
                        )
                        .clip(bubbleShape)
                        .background(bubbleBg)
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = preview.position,
                            color = accent,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        if (preview.detail.isNotBlank()) {
                            Text(
                                text = "· ${preview.detail}",
                                color = secondary,
                                fontSize = 11.sp,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                    Text(
                        text = preview.title,
                        color = ink,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.5.dp)
                    )
                }
            }
        }

        // Draggable right-edge rail hitbox with instant press-down grab feedback
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(FastScrollHitWidth)
                .fillMaxHeight()
                .padding(vertical = 8.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = description }
                .pointerInput(listState, rowCount, hasHeaderRow) {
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
                }
        ) {
            // Subtle vertical track rail
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(
                        if (paper) JournalPaper.rule(night).copy(alpha = if (isDragging) 0.72f else 0.45f)
                        else secondary.copy(alpha = if (isDragging) (if (night) 0.30f else 0.24f) else (if (night) 0.16f else 0.14f))
                    )
            )
            // Soft outer grab halo around the thumb when held
            if (thumbHaloAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 0.dp)
                        .offset { IntOffset(x = 0, y = (thumbOffsetPx - 4.dp.toPx()).roundToInt()) }
                        .width(18.dp)
                        .height(thumbHeightDp + 8.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = thumbHaloAlpha))
                )
            }
            // Interactive tactile thumb pill (6dp idle -> 11dp grabbed with crisp inner grip bar)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = if (isDragging) 1.5.dp else 2.5.dp)
                    .offset { IntOffset(x = 0, y = thumbOffsetPx.roundToInt()) }
                    .width(thumbWidthDp)
                    .height(thumbHeightDp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = if (isDragging) 0.98f else 0.78f))
            ) {
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.86f))
                    )
                }
            }
        }
    }
}

/**
 * Right-edge draggable Fast Scroller for `ScrollState` (`verticalScroll`) pages and sheets (P-1Q7).
 * Only renders when `scrollState.maxValue >= minOverflowPx`.
 * Matches [ListFastScroller] dual-skin visual language with strictly zero `GlassProbe`,
 * zero `LiquidGlass`, zero `ContinuousCapsule`, and zero `surfaceVariant`.
 */
@Composable
internal fun ScrollStateFastScroller(
    scrollState: ScrollState,
    description: String,
    paper: Boolean,
    night: Boolean,
    secondary: Color,
    accent: Color,
    minOverflowPx: Int = 1,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val visible by remember(scrollState, minOverflowPx) {
        derivedStateOf { ScrollStateFastScrollMath.shouldShow(scrollState.maxValue, minOverflowPx) }
    }
    if (!visible) return

    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var lastHapticBucket by remember { mutableIntStateOf(-1) }

    val scrollFraction by remember(scrollState) {
        derivedStateOf { ScrollStateFastScrollMath.fractionForScroll(scrollState.value, scrollState.maxValue) }
    }

    val effectiveFraction = if (isDragging) dragFraction else scrollFraction
    val thumbHeightDp = 52.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val thumbWidthDp by animateDpAsState(
        targetValue = if (isDragging) 11.dp else 6.dp,
        animationSpec = tween(120),
        label = "scrollStateThumbWidth"
    )
    val thumbHaloAlpha by animateFloatAsState(
        targetValue = if (isDragging) (if (paper) (if (night) 0.22f else 0.14f) else (if (night) 0.34f else 0.24f)) else 0f,
        animationSpec = tween(120),
        label = "scrollStateThumbHalo"
    )
    val thumbOffsetPx = ScrollStateFastScrollMath.thumbOffsetPx(effectiveFraction, trackHeightPx, thumbHeightPx)
    val railShape = if (paper) RoundedCornerShape(3.dp) else CircleShape
    val thumbShape = if (paper) RoundedCornerShape(5.dp) else CircleShape

    DisposableEffect(Unit) {
        onDispose { onScrubbingChange(false) }
    }

    LaunchedEffect(isDragging) {
        onScrubbingChange(isDragging)
    }

    fun scrubToY(yPx: Float) {
        val fraction = ScrollStateFastScrollMath.fractionFromPointerY(yPx, trackHeightPx, thumbHeightPx)
        dragFraction = fraction
        val targetPx = ScrollStateFastScrollMath.targetScrollPxForFraction(fraction, scrollState.maxValue)
        val bucket = (fraction * 10f).roundToInt()
        if (bucket != lastHapticBucket) {
            lastHapticBucket = bucket
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        scope.launch {
            scrollState.scrollTo(targetPx)
        }
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(FastScrollHitWidth)
                .fillMaxHeight()
                .padding(vertical = 8.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = description }
                .pointerInput(scrollState) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isDragging = true
                        lastHapticBucket = -1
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
                }
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(railShape)
                    .background(
                        if (paper) JournalPaper.rule(night).copy(alpha = if (isDragging) 0.72f else 0.45f)
                        else secondary.copy(alpha = if (isDragging) (if (night) 0.30f else 0.24f) else (if (night) 0.16f else 0.14f))
                    )
            )
            if (thumbHaloAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 0.dp)
                        .offset { IntOffset(x = 0, y = (thumbOffsetPx - 4.dp.toPx()).roundToInt()) }
                        .width(18.dp)
                        .height(thumbHeightDp + 8.dp)
                        .clip(thumbShape)
                        .background(accent.copy(alpha = thumbHaloAlpha))
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = if (isDragging) 1.5.dp else 2.5.dp)
                    .offset { IntOffset(x = 0, y = thumbOffsetPx.roundToInt()) }
                    .width(thumbWidthDp)
                    .height(thumbHeightDp)
                    .clip(thumbShape)
                    .background(accent.copy(alpha = if (isDragging) 0.98f else 0.78f))
            ) {
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(railShape)
                            .background(Color.White.copy(alpha = 0.86f))
                    )
                }
            }
        }
    }
}
