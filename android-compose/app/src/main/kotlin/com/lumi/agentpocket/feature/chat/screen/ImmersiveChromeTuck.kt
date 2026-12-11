package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val CHROME_TUCK_CENTER_START_FRACTION = 0.16f
internal const val CHROME_TUCK_CENTER_END_FRACTION = 0.84f
internal const val CHROME_TUCK_RESTORE_DISTANCE_RATIO = 0.65f
internal const val CHROME_TUCK_RESTORE_VELOCITY_RATIO = 0.70f

enum class ChromeTuckSide {
    NONE,
    LEFT,
    RIGHT,
}

enum class ChromeTuckSlot {
    TOP,
    BOTTOM,
}

data class ImmersiveChromeState(
    val topSide: ChromeTuckSide = ChromeTuckSide.NONE,
    val bottomSide: ChromeTuckSide = ChromeTuckSide.NONE,
) {
    val isTopTucked: Boolean get() = topSide != ChromeTuckSide.NONE
    val isBottomTucked: Boolean get() = bottomSide != ChromeTuckSide.NONE
    val isAnyTucked: Boolean get() = isTopTucked || isBottomTucked

    fun withTop(side: ChromeTuckSide): ImmersiveChromeState =
        if (topSide == side) this else copy(topSide = side)

    fun withBottom(side: ChromeTuckSide, bottomLocked: Boolean = false): ImmersiveChromeState {
        if (bottomLocked && side != ChromeTuckSide.NONE) return this
        return if (bottomSide == side) this else copy(bottomSide = side)
    }

    fun untuckTop(): ImmersiveChromeState =
        if (topSide == ChromeTuckSide.NONE) this else copy(topSide = ChromeTuckSide.NONE)

    fun untuckBottom(): ImmersiveChromeState =
        if (bottomSide == ChromeTuckSide.NONE) this else copy(bottomSide = ChromeTuckSide.NONE)

    fun untuckAll(): ImmersiveChromeState =
        if (!isAnyTucked) this else ImmersiveChromeState()
}

internal data class ChromeTuckVisuals(
    val translationX: Float,
    val alpha: Float,
    val scaleY: Float,
)

/**
 * Center-region horizontal gesture guard: stays clear of Android system edge-back zones
 * and outer corner navigation/menu buttons by accepting tuck drags only inside [startFraction]..[endFraction].
 */
internal fun isInCenterTuckZone(
    touchX: Float,
    barWidthPx: Float,
    startFraction: Float = CHROME_TUCK_CENTER_START_FRACTION,
    endFraction: Float = CHROME_TUCK_CENTER_END_FRACTION,
): Boolean {
    if (barWidthPx <= 0f || touchX.isNaN() || barWidthPx.isNaN()) return false
    val fraction = touchX / barWidthPx
    return fraction in startFraction..endFraction
}

/**
 * IME / active editing safety guard: disables bottom-bar horizontal tuck while typing,
 * focused on the input field, or actively editing/quoting a turn.
 */
internal fun isBottomChromeTuckLocked(
    imeVisible: Boolean,
    composerFocused: Boolean,
    hasActiveEditBanner: Boolean,
): Boolean = imeVisible || composerFocused || hasActiveEditBanner

/**
 * Pure decision engine for chrome tuck commit and ear-tab pull-back restore.
 */
internal fun resolveChromeTuckTarget(
    current: ChromeTuckSide,
    dragOffsetPx: Float,
    velocityPxPerSec: Float,
    thresholdPx: Float,
    velocityThresholdPxPerSec: Float,
): ChromeTuckSide {
    val safeThreshold = thresholdPx.coerceAtLeast(1f)
    val safeVelocityThreshold = velocityThresholdPxPerSec.coerceAtLeast(1f)
    return when (current) {
        ChromeTuckSide.NONE -> when {
            velocityPxPerSec < -safeVelocityThreshold -> ChromeTuckSide.LEFT
            velocityPxPerSec > safeVelocityThreshold -> ChromeTuckSide.RIGHT
            dragOffsetPx < -safeThreshold -> ChromeTuckSide.LEFT
            dragOffsetPx > safeThreshold -> ChromeTuckSide.RIGHT
            else -> ChromeTuckSide.NONE
        }
        ChromeTuckSide.LEFT -> {
            val restoreDist = safeThreshold * CHROME_TUCK_RESTORE_DISTANCE_RATIO
            val restoreVel = safeVelocityThreshold * CHROME_TUCK_RESTORE_VELOCITY_RATIO
            if (dragOffsetPx > restoreDist || velocityPxPerSec > restoreVel) {
                ChromeTuckSide.NONE
            } else {
                ChromeTuckSide.LEFT
            }
        }
        ChromeTuckSide.RIGHT -> {
            val restoreDist = safeThreshold * CHROME_TUCK_RESTORE_DISTANCE_RATIO
            val restoreVel = safeVelocityThreshold * CHROME_TUCK_RESTORE_VELOCITY_RATIO
            if (dragOffsetPx < -restoreDist || velocityPxPerSec < -restoreVel) {
                ChromeTuckSide.NONE
            } else {
                ChromeTuckSide.RIGHT
            }
        }
    }
}

internal fun computeChromeTuckVisuals(
    offsetPx: Float,
    barWidthPx: Float,
): ChromeTuckVisuals {
    val safeWidth = barWidthPx.coerceAtLeast(1f)
    val progress = (abs(offsetPx) / safeWidth).coerceIn(0f, 1f)
    val alpha = (1f - progress * progress).coerceIn(0f, 1f)
    val scaleY = (1f - progress * 0.04f).coerceIn(0.96f, 1f)
    return ChromeTuckVisuals(
        translationX = offsetPx,
        alpha = alpha,
        scaleY = scaleY,
    )
}

/**
 * Bottom ear tab vertical docking offset above navigation bar.
 * Right-docked bottom ear sits gently higher in the composer zone so it never overlaps
 * the bottom-right jump-to-latest pill when the user scrolls through earlier messages.
 */
internal fun resolveBottomEarBottomMarginDp(side: ChromeTuckSide): Dp = when (side) {
    ChromeTuckSide.RIGHT -> 56.dp
    else -> 16.dp
}

@Stable
internal class ImmersiveChromeBarController {
    val offsetX = Animatable(0f)
    var paperRelease by mutableIntStateOf(0)
    var barWidthPx by mutableFloatStateOf(0f)
    var isDraggingBar by mutableStateOf(false)
    var isDraggingEar by mutableStateOf(false)

    val isInteracting: Boolean get() = isDraggingBar || isDraggingEar

    fun offScreenDistancePx(fallbackWidthPx: Float, extraMarginPx: Float): Float {
        val base = if (barWidthPx > 0f) barWidthPx else fallbackWidthPx
        return (base + extraMarginPx).coerceAtLeast(1f)
    }

    fun targetOffsetPx(side: ChromeTuckSide, offScreenPx: Float): Float = when (side) {
        ChromeTuckSide.NONE -> 0f
        ChromeTuckSide.LEFT -> -offScreenPx
        ChromeTuckSide.RIGHT -> offScreenPx
    }

    fun isSettledOffScreen(side: ChromeTuckSide, minClearPx: Float): Boolean {
        if (side == ChromeTuckSide.NONE || isInteracting || offsetX.isRunning) return false
        return abs(offsetX.value) >= minClearPx
    }
}

@Composable
internal fun rememberImmersiveChromeBarController(key: Any?): ImmersiveChromeBarController =
    remember(key) { ImmersiveChromeBarController() }

internal data class ImmersiveChromeBarBinding(
    val side: ChromeTuckSide,
    val enabled: Boolean,
    val controller: ImmersiveChromeBarController,
    val onSideChange: (ChromeTuckSide) -> Unit,
)

/**
 * Wraps a top or bottom chat chrome bar with center-band horizontal slide-to-tuck physics,
 * 1:1 live finger tracking, subtle scale/fade, haptic commit feedback, and joyful spring settle.
 */
@Composable
internal fun ImmersiveTuckableChromeBar(
    binding: ImmersiveChromeBarBinding,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val floatingChrome = LocalUiSkinTokens.current.capabilities.floatingChrome
    val controller = binding.controller
    val currentSide by rememberUpdatedState(binding.side)
    val currentEnabled by rememberUpdatedState(binding.enabled)
    val currentOnSideChange by rememberUpdatedState(binding.onSideChange)

    val fallbackWidthPx = with(density) { 360.dp.toPx() }
    val extraMarginPx = with(density) { 40.dp.toPx() }
    val minThresholdPx = with(density) { 56.dp.toPx() }
    val maxThresholdPx = with(density) { 88.dp.toPx() }
    val velocityThresholdPxPerSec = with(density) { 520.dp.toPx() }

    val offScreenPx = controller.offScreenDistancePx(fallbackWidthPx, extraMarginPx)

    LaunchedEffect(binding.side, offScreenPx, controller.paperRelease) {
        if (!controller.isInteracting) {
            val target = controller.targetOffsetPx(binding.side, offScreenPx)
            if (abs(controller.offsetX.value - target) > 0.5f) {
                controller.offsetX.animateTo(
                    targetValue = target,
                    animationSpec = if (!floatingChrome) PaperMotion.ribbonSpring else spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
        }
    }

    val barWidthPx = if (controller.barWidthPx > 0f) controller.barWidthPx else fallbackWidthPx
    val settledOffScreen by remember(controller, binding.side, barWidthPx) {
        derivedStateOf(structuralEqualityPolicy()) {
            controller.isSettledOffScreen(side = binding.side, minClearPx = barWidthPx * 0.98f)
        }
    }

    if (!settledOffScreen) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (size.width > 0) {
                        controller.barWidthPx = size.width.toFloat()
                    }
                }
                .graphicsLayer {
                    val visuals = computeChromeTuckVisuals(
                        offsetPx = controller.offsetX.value,
                        barWidthPx = barWidthPx,
                    )
                    translationX = if (!floatingChrome) visuals.translationX.coerceIn(-offScreenPx, offScreenPx) else visuals.translationX
                    alpha = if (!floatingChrome) 1f else visuals.alpha
                    scaleY = if (!floatingChrome) 1f else visuals.scaleY
                }
                .pointerInput(controller, !floatingChrome && binding.enabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!currentEnabled || currentSide != ChromeTuckSide.NONE) return@awaitEachGesture
                        val widthPx = if (controller.barWidthPx > 0f) controller.barWidthPx else size.width.toFloat()
                        if (!isInCenterTuckZone(down.position.x, widthPx)) return@awaitEachGesture

                        var overSlopX = 0f
                        val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            change.consume()
                            overSlopX = over
                        } ?: return@awaitEachGesture

                        val maxOff = controller.offScreenDistancePx(fallbackWidthPx, extraMarginPx)
                        val thresholdPx = (widthPx * 0.24f).coerceIn(minThresholdPx, maxThresholdPx)
                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPosition(dragStart.uptimeMillis, dragStart.position)

                        controller.isDraggingBar = true
                        var liveOffset = overSlopX.coerceIn(-maxOff, maxOff)
                        var crossedThreshold = abs(liveOffset) >= thresholdPx
                        if (floatingChrome && crossedThreshold) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        scope.launch {
                            controller.offsetX.snapTo(if (!floatingChrome) PaperMotion.drag(liveOffset, thresholdPx) else liveOffset)
                        }

                        var completedNormally = false
                        try {
                            completedNormally = horizontalDrag(dragStart.id) { change ->
                                val dx = change.positionChange().x
                                if (dx != 0f) {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    liveOffset = (liveOffset + dx).coerceIn(-maxOff, maxOff)
                                    val nowCrossed = abs(liveOffset) >= thresholdPx
                                    if (floatingChrome && nowCrossed && !crossedThreshold) {
                                        crossedThreshold = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (!nowCrossed && crossedThreshold) {
                                        crossedThreshold = false
                                    }
                                    val snapTarget = if (!floatingChrome) PaperMotion.drag(liveOffset, thresholdPx) else liveOffset
                                    scope.launch { controller.offsetX.snapTo(snapTarget) }
                                }
                            }
                        } finally {
                            val finalOffset = liveOffset
                            val velocityX = if (completedNormally) velocityTracker.calculateVelocity().x else 0f
                            val resolved = if (completedNormally && currentEnabled) {
                                resolveChromeTuckTarget(
                                    current = ChromeTuckSide.NONE,
                                    dragOffsetPx = finalOffset,
                                    velocityPxPerSec = velocityX,
                                    thresholdPx = thresholdPx,
                                    velocityThresholdPxPerSec = velocityThresholdPxPerSec,
                                )
                            } else {
                                ChromeTuckSide.NONE
                            }
                            controller.isDraggingBar = false
                            if (resolved != ChromeTuckSide.NONE) {
                                haptic.performHapticFeedback(if (!floatingChrome) HapticFeedbackType.TextHandleMove else HapticFeedbackType.LongPress)
                                currentOnSideChange(resolved)
                            }
                            val target = controller.targetOffsetPx(resolved, maxOff)
                            if (!floatingChrome) controller.paperRelease++ else scope.launch {
                                controller.offsetX.animateTo(
                                    targetValue = target,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                            }
                        }
                    }
                },
        ) {
            content()
        }
    }
}

/**
 * Floating translucent side ear tab docked on the chosen edge whenever the top or bottom bar is tucked.
 * Supports both 1-tap spring restore and smooth inward drag-out pulling the bar right back into view.
 */
@Composable
internal fun BoxScope.ImmersiveChromeEarTab(
    slot: ChromeTuckSlot,
    side: ChromeTuckSide,
    visible: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    controller: ImmersiveChromeBarController,
    onRestore: () -> Unit,
) {
    val floatingChrome = LocalUiSkinTokens.current.capabilities.floatingChrome
    val lastDockedSide = remember { mutableStateOf(ChromeTuckSide.LEFT) }
    if (side != ChromeTuckSide.NONE) {
        lastDockedSide.value = side
    }
    val effectiveSide = if (side != ChromeTuckSide.NONE) side else lastDockedSide.value
    val isLeft = effectiveSide == ChromeTuckSide.LEFT
    val showEar = visible && side != ChromeTuckSide.NONE && !controller.isDraggingBar

    val alignment = when (slot) {
        ChromeTuckSlot.TOP -> if (isLeft) Alignment.TopStart else Alignment.TopEnd
        ChromeTuckSlot.BOTTOM -> if (isLeft) Alignment.BottomStart else Alignment.BottomEnd
    }
    val positionModifier = when (slot) {
        ChromeTuckSlot.TOP -> Modifier
            .align(alignment)
            .statusBarsPadding()
            .padding(top = 14.dp)
        ChromeTuckSlot.BOTTOM -> Modifier
            .align(alignment)
            .navigationBarsPadding()
            .padding(bottom = resolveBottomEarBottomMarginDp(effectiveSide))
    }

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentSide by rememberUpdatedState(side)
    val currentOnRestore by rememberUpdatedState(onRestore)

    val fallbackWidthPx = with(density) { 360.dp.toPx() }
    val extraMarginPx = with(density) { 40.dp.toPx() }
    val minThresholdPx = with(density) { 56.dp.toPx() }
    val maxThresholdPx = with(density) { 88.dp.toPx() }
    val velocityThresholdPxPerSec = with(density) { 520.dp.toPx() }

    AnimatedVisibility(
        visible = showEar,
        enter = if (!floatingChrome) slideInHorizontally(tween(110)) { with(density) { 4.dp.roundToPx() } * if (isLeft) -1 else 1 }
            else fadeIn() + slideInHorizontally(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        ) { fullWidth -> if (isLeft) -fullWidth else fullWidth },
        exit = if (!floatingChrome) slideOutHorizontally(tween(90)) { with(density) { 4.dp.roundToPx() } * if (isLeft) -1 else 1 }
            else fadeOut() + slideOutHorizontally { fullWidth -> if (isLeft) -fullWidth else fullWidth },
        modifier = positionModifier,
    ) {
        val earDragGestureModifier = Modifier.pointerInput(effectiveSide, controller) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val activeSide = currentSide
                if (activeSide == ChromeTuckSide.NONE) return@awaitEachGesture

                var overSlopX = 0f
                val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    val inward = (activeSide == ChromeTuckSide.LEFT && over > 0f) ||
                        (activeSide == ChromeTuckSide.RIGHT && over < 0f)
                    if (inward) {
                        change.consume()
                        overSlopX = over
                    }
                } ?: return@awaitEachGesture

                val inwardStart = (activeSide == ChromeTuckSide.LEFT && overSlopX > 0f) ||
                    (activeSide == ChromeTuckSide.RIGHT && overSlopX < 0f)
                if (!inwardStart) return@awaitEachGesture

                val maxOff = controller.offScreenDistancePx(fallbackWidthPx, extraMarginPx)
                val baseWidth = if (controller.barWidthPx > 0f) controller.barWidthPx else fallbackWidthPx
                val thresholdPx = (baseWidth * 0.24f).coerceIn(minThresholdPx, maxThresholdPx)
                val startBarOffset = if (!floatingChrome) controller.offsetX.value else controller.targetOffsetPx(activeSide, maxOff)
                fun pulledOffset(raw: Float): Float {
                    val travel = if (!floatingChrome) PaperMotion.drag(raw, thresholdPx * CHROME_TUCK_RESTORE_DISTANCE_RATIO) else raw
                    return if (activeSide == ChromeTuckSide.LEFT) (startBarOffset + travel).coerceIn(-maxOff, 0f)
                        else (startBarOffset + travel).coerceIn(0f, maxOff)
                }
                val velocityTracker = VelocityTracker()
                velocityTracker.addPosition(dragStart.uptimeMillis, dragStart.position)

                controller.isDraggingEar = true
                var cumulativeDragPx = overSlopX
                scope.launch {
                    controller.offsetX.snapTo(pulledOffset(cumulativeDragPx))
                }

                var completedNormally = false
                try {
                    completedNormally = horizontalDrag(dragStart.id) { change ->
                        val dx = change.positionChange().x
                        if (dx != 0f) {
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            cumulativeDragPx += dx
                            val pulled = pulledOffset(cumulativeDragPx)
                            scope.launch { controller.offsetX.snapTo(pulled) }
                        }
                    }
                } finally {
                    val velocityX = if (completedNormally) velocityTracker.calculateVelocity().x else 0f
                    val resolved = if (completedNormally) {
                        resolveChromeTuckTarget(
                            current = activeSide,
                            dragOffsetPx = cumulativeDragPx,
                            velocityPxPerSec = velocityX,
                            thresholdPx = thresholdPx,
                            velocityThresholdPxPerSec = velocityThresholdPxPerSec,
                        )
                    } else {
                        activeSide
                    }
                    controller.isDraggingEar = false
                    if (resolved == ChromeTuckSide.NONE) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnRestore()
                    }
                    val target = controller.targetOffsetPx(resolved, maxOff)
                    if (!floatingChrome) controller.paperRelease++ else scope.launch {
                        controller.offsetX.animateTo(
                            targetValue = target,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                    }
                }
            }
        }

        val desc = stringResource(if (slot == ChromeTuckSlot.TOP) R.string.chat_chrome_expand_topbar_desc else R.string.chat_chrome_expand_composer_desc)
        val interactionSource = remember { MutableInteractionSource() }
        val earTouchModifier = Modifier
            .systemGestureExclusion()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                currentOnRestore()
            }
            .then(earDragGestureModifier)

        if (!floatingChrome) {
            PaperBookmarkEarSurface(
                isLeft = isLeft,
                night = night,
                palette = palette,
                contentDesc = desc,
                modifier = earTouchModifier,
            )
        } else {
            LiquidGlassDewEarSurface(
                isLeft = isLeft,
                night = night,
                palette = palette,
                contentDesc = desc,
                modifier = Modifier
                    .graphicsLayer { alpha = if (controller.isDraggingEar) 0.42f else 1f }
                    .then(earTouchModifier),
            )
        }
    }
}

internal fun resolveEarTabGlassMaterialTier(): GlassMaterialTier = GlassMaterialTier.FLOATING_GEM

/**
 * Resolves the luminous gem core glaze for the edge-docked Liquid Glass `< |` ear tab (P-RX / ISS-155).
 * Keeps a jewel-tinted luminous core instead of a flat opaque dark-gray block so the ear tab reads
 * as part of the same `FLOATING_GEM` material family as the adjacent floating jump capsule.
 */
internal fun resolveEarTabGemCore(tokens: UiSkinTokens): Color {
    val accent = tokens.colors.accent
    return if (tokens.night) {
        lerp(Color(0xFF0E1B33), accent, 0.24f).copy(alpha = 0.44f)
    } else {
        lerp(Color.White, accent, 0.09f).copy(alpha = 0.30f)
    }
}

internal fun resolveEarTabGemCore(night: Boolean, palette: String): Color =
    resolveEarTabGemCore(
        BuiltInSkinsBootstrap.resolveSkinTokens(
            editorialSurface = false,
            night = night,
            palette = palette,
        )
    )

@Composable
private fun LiquidGlassDewEarSurface(
    isLeft: Boolean,
    night: Boolean,
    palette: String,
    contentDesc: String,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val shape = if (isLeft) {
        RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 18.dp, bottomEnd = 18.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 0.dp, bottomEnd = 0.dp)
    }

    // Generous 44dp edge touch zone wrapping the sculpted 30x50dp Floating Gem ear tab
    Box(
        contentAlignment = if (isLeft) Alignment.CenterStart else Alignment.CenterEnd,
        modifier = modifier
            .semantics { contentDescription = contentDesc }
            .width(44.dp)
            .height(54.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(30.dp)
                .height(50.dp)
                .let { mod ->
                    with(surfaceProvider) {
                        mod.floatingOverlaySurface(
                            tokens = skinTokens,
                            tint = accent,
                            shape = shape,
                        )
                    }
                }
                .drawWithCache {
                    val outline = shape.createOutline(size, layoutDirection, this)
                    val topDomeGlow = Brush.verticalGradient(
                        0.00f to Color.White.copy(alpha = if (night) 0.24f else 0.56f),
                        0.28f to Color.White.copy(alpha = if (night) 0.06f else 0.14f),
                        0.60f to Color.Transparent,
                        1.00f to accent.copy(alpha = if (night) 0.12f else 0.08f)
                    )
                    val rimBrush = Brush.linearGradient(
                        0.00f to Color.White.copy(alpha = if (night) 0.58f else 0.92f),
                        0.45f to accent.copy(alpha = if (night) 0.36f else 0.32f),
                        1.00f to Color.White.copy(alpha = if (night) 0.20f else 0.48f),
                        start = if (isLeft) Offset(size.width, 0f) else Offset(0f, 0f),
                        end = if (isLeft) Offset(0f, size.height) else Offset(size.width, size.height)
                    )
                    val rimStroke = Stroke(width = 0.95.dp.toPx())
                    onDrawWithContent {
                        drawOutline(outline = outline, brush = topDomeGlow)
                        drawContent()
                        drawOutline(outline = outline, brush = rimBrush, style = rimStroke)
                    }
                }
        ) {
            val gripColor = lerp(inkMain, accent, 0.35f).copy(alpha = if (night) 0.54f else 0.40f)
            val chevronColor = inkMain.copy(alpha = if (night) 0.92f else 0.88f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.5.dp),
            ) {
                if (isLeft) {
                    Box(
                        modifier = Modifier
                            .width(2.2.dp)
                            .height(15.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(gripColor),
                    )
                    Spacer(Modifier.width(3.5.dp))
                    EarChevronIcon(pointRight = true, tint = chevronColor)
                } else {
                    EarChevronIcon(pointRight = false, tint = chevronColor)
                    Spacer(Modifier.width(3.5.dp))
                    Box(
                        modifier = Modifier
                            .width(2.2.dp)
                            .height(15.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(gripColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun PaperBookmarkEarSurface(
    isLeft: Boolean,
    night: Boolean,
    palette: String,
    contentDesc: String,
    modifier: Modifier = Modifier,
) {
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) { provider.resolveTokens(night = night, palette = palette) }
    }
    val ink = tokens.colors.inkPrimary
    val noteBg = tokens.colors.badgeBacking
    val borderCol = tokens.colors.divider
    val topSheen = if (night) Color(0xFFFFF6E5).copy(alpha = 0.08f) else Color(0xFFFFFDF8).copy(alpha = 0.72f)
    val sealStripe = tokens.colors.accent.copy(alpha = if (night) 0.86f else 0.82f)
    val shape = if (isLeft) {
        RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 7.dp, bottomEnd = 7.dp)
    } else {
        RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp, topEnd = 0.dp, bottomEnd = 0.dp)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .semantics { contentDescription = contentDesc }
            .size(48.dp)
            .wrapContentSize(if (isLeft) Alignment.CenterStart else Alignment.CenterEnd)
            .width(28.dp)
            .height(48.dp)
            .clip(shape)
            .background(noteBg)
            .drawBehind {
                PaperTextureCache.overlayBrush(night)?.let { drawRect(brush = it) }
                // Crisp warm cotton-paper top bevel cutline (zero blur, zero glass probe)
                drawLine(
                    color = topSheen,
                    start = Offset(0f, 0.5.dp.toPx()),
                    end = Offset(size.width, 0.5.dp.toPx()),
                    strokeWidth = 0.75.dp.toPx(),
                )
                val stripeWidth = 3.dp.toPx()
                val stripeX = if (isLeft) 0f else size.width - stripeWidth
                drawRect(
                    color = sealStripe,
                    topLeft = Offset(stripeX, 0f),
                    size = Size(stripeWidth, size.height),
                )
            }
            .border(0.75.dp, borderCol, shape),
    ) {
        Box(
            modifier = Modifier.padding(
                start = if (isLeft) 4.dp else 0.dp,
                end = if (isLeft) 0.dp else 4.dp,
            ),
        ) {
            EarChevronIcon(pointRight = isLeft, tint = ink)
        }
    }
}

@Composable
private fun EarChevronIcon(
    pointRight: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(10.dp)) {
        val sw = 1.65.dp.toPx()
        val path = Path().apply {
            if (pointRight) {
                moveTo(size.width * 0.30f, size.height * 0.16f)
                lineTo(size.width * 0.72f, size.height * 0.50f)
                lineTo(size.width * 0.30f, size.height * 0.84f)
            } else {
                moveTo(size.width * 0.70f, size.height * 0.16f)
                lineTo(size.width * 0.28f, size.height * 0.50f)
                lineTo(size.width * 0.70f, size.height * 0.84f)
            }
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
