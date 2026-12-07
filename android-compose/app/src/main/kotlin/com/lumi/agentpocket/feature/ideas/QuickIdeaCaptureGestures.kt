package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Coordinates equal-peer focus state with [ChatContinuity], releases quick-note focus when the
 * user hides the IME, and drives the 2x 6.dp retraction nudge during [QuickNoteLifecyclePhase.Expiring].
 */
@Composable
internal fun QuickIdeaFocusAndNudgeEffects(
    continuity: ChatContinuity,
    noteFocused: Boolean,
    imeVisible: Boolean,
    focusManager: FocusManager,
    lifecyclePhase: QuickNoteLifecyclePhase,
    reduceMotion: Boolean,
    expiringProgress: Animatable<Float, AnimationVector1D>,
) {
    var sawImeWhileFocused by remember { mutableStateOf(false) }

    DisposableEffect(continuity) {
        onDispose {
            continuity.quickCaptureFocused.value = false
            continuity.quickCaptureActive.value = false
        }
    }

    LaunchedEffect(noteFocused) {
        continuity.quickCaptureFocused.value = noteFocused
        if (!noteFocused) sawImeWhileFocused = false
    }

    // If the user explicitly hides the keyboard while the quick note holds focus, release only the
    // quick note's own focus so the idle countdown can start without affecting the host composer.
    LaunchedEffect(noteFocused, imeVisible) {
        if (noteFocused && imeVisible) {
            sawImeWhileFocused = true
        } else if (noteFocused && sawImeWhileFocused && !imeVisible) {
            sawImeWhileFocused = false
            focusManager.clearFocus(force = false)
        }
    }

    // Drive the 2x 6.dp gentle retraction nudge during Expiring (zero displacement under Reduce Motion)
    LaunchedEffect(lifecyclePhase, reduceMotion) {
        if (lifecyclePhase == QuickNoteLifecyclePhase.Expiring && !reduceMotion) {
            expiringProgress.snapTo(0f)
            expiringProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = QUICK_NOTE_EXPIRING_DURATION_MS.toInt(),
                    easing = LinearEasing,
                ),
            )
        } else {
            expiringProgress.snapTo(0f)
        }
    }
}

/**
 * Sibling-shared non-blocking outside-tap observer (P-1JQ): drags pass straight through to chat
 * scrolling, touches inside Top Bar / Quick Note / Handle / Bottom Composer pass untouched, and
 * single taps in the middle non-control chat area cleanly dock the quick-capture sticky note.
 */
@Composable
internal fun QuickIdeaOutsideTapDismissObserver(
    visible: Boolean,
    leftSide: Boolean,
    safeTopPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    cardLeftPx: Float,
    cardTopPx: Float,
    cardWidthPx: Float,
    cardHeightPx: Float,
    handleCenterYPx: Float,
    choosingProject: Boolean,
    dockingOut: Boolean,
    confirmingSave: Boolean,
    densityValue: Float,
    onDockOutAndDismiss: () -> Unit,
) {
    val latestSafeTopPx by rememberUpdatedState(safeTopPx)
    val latestViewportWidthPx by rememberUpdatedState(viewportWidthPx)
    val latestViewportHeightPx by rememberUpdatedState(viewportHeightPx)
    val latestChatBottomPx by rememberUpdatedState(chatBottomPx)
    val latestImeBottomPx by rememberUpdatedState(imeBottomPx)
    val latestCardLeftPx by rememberUpdatedState(cardLeftPx)
    val latestCardTopPx by rememberUpdatedState(cardTopPx)
    val latestCardWidthPx by rememberUpdatedState(cardWidthPx)
    val latestCardHeightPx by rememberUpdatedState(cardHeightPx)
    val latestHandleCenterYPx by rememberUpdatedState(handleCenterYPx)
    val latestChoosingProject by rememberUpdatedState(choosingProject)
    val latestDockingOut by rememberUpdatedState(dockingOut)
    val latestSavedConfirm by rememberUpdatedState(confirmingSave)
    val latestDensityValue by rememberUpdatedState(densityValue)
    val latestOnDockOut by rememberUpdatedState(onDockOutAndDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .siblingSharedPointerInput(visible, leftSide, Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (latestDockingOut || latestChoosingProject || latestSavedConfirm) return@awaitEachGesture
                    val inDismissZone = isQuickNoteOutsideTapDismissZone(
                        tapX = down.position.x,
                        tapY = down.position.y,
                        safeTopPx = latestSafeTopPx,
                        viewportWidthPx = latestViewportWidthPx,
                        viewportHeightPx = latestViewportHeightPx,
                        chatBottomPx = latestChatBottomPx,
                        imeBottomPx = latestImeBottomPx,
                        cardLeftPx = latestCardLeftPx,
                        cardTopPx = latestCardTopPx,
                        cardWidthPx = latestCardWidthPx,
                        cardHeightPx = latestCardHeightPx,
                        leftSide = leftSide,
                        handleCenterYPx = latestHandleCenterYPx,
                        density = latestDensityValue,
                    )
                    if (!inDismissZone) return@awaitEachGesture
                    val downPos = down.position
                    val downTimeMs = down.uptimeMillis
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - downPos).getDistance() >= viewConfiguration.touchSlop) {
                            // User is scrolling/dragging the chat — never consume or dismiss.
                            break
                        }
                        if (!change.pressed) {
                            val elapsedMs = change.uptimeMillis - downTimeMs
                            if (!change.isConsumed && elapsedMs < 400L && !latestDockingOut && !latestChoosingProject) {
                                change.consume()
                                latestOnDockOut()
                            }
                            break
                        }
                    }
                }
            }
    )
}

/**
 * Combined entrance/dock transform, non-consuming Initial-pass wake observer, and edge-directed
 * horizontal swipe-to-dock gesture for the quick-capture sticky note container.
 */
internal fun Modifier.quickIdeaCardMotionAndGestures(
    leftSide: Boolean,
    reduceMotion: Boolean,
    cardWidthPx: Float,
    densityValue: Float,
    nudgePx: Float,
    phaseAlpha: Float,
    swipeFade: Float,
    entranceProgress: Animatable<Float, AnimationVector1D>,
    dockProgress: Animatable<Float, AnimationVector1D>,
    swipeOffsetPx: Animatable<Float, AnimationVector1D>,
    coroutineScope: CoroutineScope,
    isBlocked: () -> Boolean,
    isDockingOut: () -> Boolean,
    onSwipingChange: (Boolean) -> Unit,
    onWake: () -> Unit,
    onDismiss: () -> Unit,
): Modifier = composed {
    val edgeSign = if (leftSide) -1f else 1f
    val latestOnWake by rememberUpdatedState(onWake)
    this
        .graphicsLayer {
            val enterT = entranceProgress.value
            val dockT = dockProgress.value
            transformOrigin = TransformOrigin(if (leftSide) 0f else 1f, 0.5f)
            val enterSlideX = if (reduceMotion) 0f else edgeSign * (1f - enterT) * (cardWidthPx * 0.24f)
            val dockSlideX = if (reduceMotion) 0f else edgeSign * dockT * (cardWidthPx * 0.48f)
            val enterScaleX = if (reduceMotion) 1f else 0.92f + 0.08f * enterT
            val dockScaleX = if (reduceMotion) 1f else 1f - 0.12f * dockT
            translationX = enterSlideX + dockSlideX + nudgePx + swipeOffsetPx.value
            scaleX = enterScaleX * dockScaleX
            alpha = (enterT * (1f - dockT) * phaseAlpha * swipeFade).coerceIn(0f, 1f)
        }
        // Non-consuming Initial-pass wake observer: touching any pixel on the note resets Idle/Expiring -> Active.
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                latestOnWake()
            }
        }
        .clickable(
            indication = null,
            interactionSource = remember { MutableInteractionSource() },
            onClick = { latestOnWake() },
        )
        .quickIdeaSwipeToDock(
            leftSide = leftSide,
            densityValue = densityValue,
            swipeOffsetPx = swipeOffsetPx,
            coroutineScope = coroutineScope,
            isBlocked = isBlocked,
            isDockingOut = isDockingOut,
            onSwipingChange = onSwipingChange,
            onWake = onWake,
            onDismiss = onDismiss,
        )
}

/**
 * Edge-directed horizontal swipe-to-dock on header and outer card frame (never steals BasicTextField selection).
 */
internal fun Modifier.quickIdeaSwipeToDock(
    leftSide: Boolean,
    densityValue: Float,
    swipeOffsetPx: Animatable<Float, AnimationVector1D>,
    coroutineScope: CoroutineScope,
    isBlocked: () -> Boolean,
    isDockingOut: () -> Boolean,
    onSwipingChange: (Boolean) -> Unit,
    onWake: () -> Unit,
    onDismiss: () -> Unit,
): Modifier = this.pointerInput(leftSide, densityValue) {
    var rawAccumDx = 0f
    var tracker: VelocityTracker? = null
    detectHorizontalDragGestures(
        onDragStart = {
            if (isBlocked()) return@detectHorizontalDragGestures
            rawAccumDx = 0f
            onSwipingChange(true)
            tracker = VelocityTracker()
            onWake()
        },
        onDragCancel = {
            onSwipingChange(false)
            tracker = null
            coroutineScope.launch {
                swipeOffsetPx.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium))
            }
        },
        onDragEnd = {
            onSwipingChange(false)
            val velocityX = tracker?.calculateVelocity()?.x ?: 0f
            tracker = null
            if (!isDockingOut() && shouldDismissQuickNoteBySwipe(
                    leftSide = leftSide,
                    totalDragDxPx = rawAccumDx,
                    density = densityValue,
                    velocityXPxPerSec = velocityX,
                )
            ) {
                onDismiss()
            } else {
                onWake()
                coroutineScope.launch {
                    swipeOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
                    )
                }
            }
        },
        onHorizontalDrag = { change, dragAmount ->
            if (isBlocked()) return@detectHorizontalDragGestures
            rawAccumDx += dragAmount
            val clamped = resolveQuickNoteSwipeOffsetPx(leftSide = leftSide, rawDragDxPx = rawAccumDx)
            if (clamped != 0f || swipeOffsetPx.value != 0f) {
                change.consume()
                tracker?.addPosition(change.uptimeMillis, Offset(rawAccumDx, 0f))
                coroutineScope.launch { swipeOffsetPx.snapTo(clamped) }
            }
        },
    )
}
