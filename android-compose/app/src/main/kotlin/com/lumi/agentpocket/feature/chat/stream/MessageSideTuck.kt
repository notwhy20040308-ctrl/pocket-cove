package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.AbsoluteCutCornerShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.sign

/**
 * Pure deterministic specification for restrained bubble side-tuck discovery cues (ISS-164 / P-U7):
 * 1. One-shot global 14dp horizontal nudge & spring-back on the very first eligible long assistant reply.
 * 2. Progressive translucent mini ear-tab on horizontal drag past 8dp + crisp threshold haptic at 64dp.
 * 3. Quiet fallback tuck action inside the turn inspect sheet (zero permanent arrows on resting bubbles).
 */
internal object MessageSideTuckHintSpec {
    const val STORE_KEY = "hint_bubble_side_tuck_shown_v1"
    const val LONG_REPLY_MIN_CHARS = 280
    const val LONG_REPLY_MIN_LINES = 8
    const val NUDGE_OFFSET_DP = 14f
    const val EAR_REVEAL_START_DP = 8f
    const val TUCK_COMMIT_DISTANCE_DP = 64f

    fun isEligibleLongReply(role: String, fullText: String, status: String = "final"): Boolean {
        if (role == "user") return false
        if (status == "streaming" || status == "running") return false
        val trimmed = fullText.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.length >= LONG_REPLY_MIN_CHARS) return true
        return trimmed.count { it == '\n' } + 1 >= LONG_REPLY_MIN_LINES
    }

    fun dragEarRevealProgress(dragAbsPx: Float, revealStartPx: Float, thresholdPx: Float): Float {
        if (dragAbsPx <= revealStartPx) return 0f
        val span = (thresholdPx - revealStartPx).coerceAtLeast(1f)
        return ((dragAbsPx - revealStartPx) / span).coerceIn(0f, 1f)
    }

    fun defaultTuckSideForRole(role: String): ChromeTuckSide =
        if (role == "user") ChromeTuckSide.RIGHT else ChromeTuckSide.LEFT
}

/**
 * Coordinates the global one-shot side-tuck nudge across bubbles so it plays at most once ever.
 */
internal class OneShotTuckHintGate(
    private val readPersisted: () -> Boolean,
    private val writePersisted: () -> Unit,
) {
    private var shownOrClaimed: Boolean = readPersisted()
    private var claimedNodeId: String? = null

    fun tryClaim(nodeId: String): Boolean {
        if (nodeId.isBlank()) return false
        if (claimedNodeId == nodeId) return true
        if (shownOrClaimed) return false
        shownOrClaimed = true
        claimedNodeId = nodeId
        writePersisted()
        return true
    }

    fun hasShown(): Boolean = shownOrClaimed
}

@Composable
internal fun rememberOneShotTuckHintGate(resources: ChatResources): OneShotTuckHintGate =
    remember(resources) {
        OneShotTuckHintGate(
            readPersisted = { resources.hasShownBubbleSideTuckHint() },
            writePersisted = { resources.markBubbleSideTuckHintShown() },
        )
    }

/**
 * Pure vector icon for the quiet "收起气泡" fallback action inside turn inspect sheets (0 GlassProbe hits).
 */
@Composable
internal fun MessageSideTuckActionIcon(
    tint: Color,
    isTucked: Boolean = false,
    modifier: Modifier = Modifier.size(14.dp),
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.45.dp.toPx()
        // Edge rail line
        val railX = w * 0.18f
        drawLine(tint, Offset(railX, h * 0.20f), Offset(railX, h * 0.80f), sw, cap = StrokeCap.Round)
        // Arrow pointing toward rail (tuck) or away from rail (expand)
        val tipX = if (isTucked) w * 0.82f else w * 0.36f
        val tailX = if (isTucked) w * 0.36f else w * 0.82f
        val headOffset = if (isTucked) -w * 0.20f else w * 0.20f
        drawLine(tint, Offset(tailX, h * 0.50f), Offset(tipX, h * 0.50f), sw, cap = StrokeCap.Round)
        val chevron = Path().apply {
            moveTo(tipX + headOffset, h * 0.28f)
            lineTo(tipX, h * 0.50f)
            lineTo(tipX + headOffset, h * 0.72f)
        }
        drawPath(chevron, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

internal class MessageTucks {
    private val sides = mutableStateMapOf<String, ChromeTuckSide>()
    operator fun get(id: String) = sides[id] ?: ChromeTuckSide.NONE
    fun set(id: String, side: ChromeTuckSide) {
        if (side == ChromeTuckSide.NONE) sides.remove(id) else sides[id] = side
    }
}

@Composable
internal fun rememberMessageTucks(sessionId: String, chatOpenNonce: Long): MessageTucks =
    remember(sessionId, chatOpenNonce) { MessageTucks() }

// On wide windows the center band can start beyond the entire tab. Its inward
// half stays reachable, subject to Android's actual edge-back inset.
internal fun canStartTabPull(
    distanceFromEdge: Float, windowWidth: Float, tabWidth: Float, systemInset: Float, touchSlop: Float,
): Boolean {
    val band = minOf(windowWidth * CHROME_TUCK_CENTER_START_FRACTION, tabWidth / 2f)
    return distanceFromEdge >= maxOf(band, systemInset + touchSlop)
}

internal fun horizontalTuckIntent(x: Float, y: Float) = abs(x) > 1.8f * abs(y)

internal fun messageTuckTarget(
    side: ChromeTuckSide, dx: Float, dy: Float, vx: Float, vy: Float,
    distance: Float, speed: Float,
): ChromeTuckSide {
    if (!horizontalTuckIntent(dx, dy)) return side
    val fling = dx.sign == vx.sign && abs(vx) >= speed && horizontalTuckIntent(vx, vy)
    if (abs(dx) < distance && !fling) return side
    val direction = if (dx < 0) ChromeTuckSide.LEFT else ChromeTuckSide.RIGHT
    return when (side) {
        ChromeTuckSide.NONE -> direction
        direction -> side
        else -> ChromeTuckSide.NONE
    }
}

// Descendants mark exclusion on Initial pass (guaranteed before messageDrag's Main pass),
// and any horizontal NestedScroll (including scroll-boundary overscroll) also aborts tucking (ISS-249).
internal class TuckTouch {
    private val excludedPointerIds = HashSet<Long>(4)
    var excludedDown = Long.MIN_VALUE
    var horizontalChildScrollActive = false
    var windowX = 0f
    var pointerY by mutableFloatStateOf(0f)
    var drag by mutableFloatStateOf(0f)
    var rawDragX by mutableFloatStateOf(0f)
    var reachedThreshold by mutableStateOf(false)

    fun markExcludedPointer(pointerId: Long, uptimeMillis: Long) {
        excludedPointerIds.add(pointerId)
        excludedDown = uptimeMillis
    }

    fun clearExcludedPointers() {
        excludedPointerIds.clear()
    }

    fun markHorizontalChildScroll() {
        horizontalChildScrollActive = true
    }

    fun resetGestureFlags() {
        horizontalChildScrollActive = false
    }

    fun isGestureExcluded(pointerId: Long, downUptimeMillis: Long): Boolean =
        horizontalChildScrollActive || excludedDown == downUptimeMillis || pointerId in excludedPointerIds
}
private val LocalTuckTouch = staticCompositionLocalOf<TuckTouch?> { null }

@Composable
internal fun Modifier.excludeMessageTuck(): Modifier {
    val touch = LocalTuckTouch.current ?: return this
    return pointerInput(touch) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                var anyPressed = false
                for (change in event.changes) {
                    if (change.pressed) {
                        anyPressed = true
                        touch.markExcludedPointer(change.id.value, change.uptimeMillis)
                    }
                }
                if (!anyPressed) {
                    touch.clearExcludedPointers()
                    touch.resetGestureFlags()
                }
            }
        }
    }
}

// Selection sees Main first. Keep the enclosing bubble's click/long-click
// detector from opening details or quoting while a selection starts.
@Composable
internal fun Modifier.messageTextSelection(): Modifier {
    val touch = LocalTuckTouch.current ?: return this
    return pointerInput(touch) {
        awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
    }
}

@Composable
private fun Modifier.messageDrag(
    touch: TuckTouch, side: ChromeTuckSide, onCommit: (ChromeTuckSide) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val commit by rememberUpdatedState(onCommit)
    return onPlaced { touch.windowX = it.positionInWindow().x }.pointerInput(touch, side) {
        val distance = if (side == ChromeTuckSide.NONE) MessageSideTuckHintSpec.TUCK_COMMIT_DISTANCE_DP.dp.toPx() else 30.dp.toPx()
        val speed = 720.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            touch.resetGestureFlags()
            if (touch.isGestureExcluded(down.id.value, down.uptimeMillis)) return@awaitEachGesture
            val x = touch.windowX + down.position.x
            val width = view.rootView.width.toFloat()
            if (side == ChromeTuckSide.NONE) {
                if (!isInCenterTuckZone(x, width)) return@awaitEachGesture
            } else {
                val insets = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemGestures())
                val left = side == ChromeTuckSide.LEFT
                val distanceFromEdge = if (left) x else width - x
                val edge = if (left) insets?.left else insets?.right
                if (!canStartTabPull(distanceFromEdge, width, size.width.toFloat(),
                        (edge ?: 0).toFloat(), viewConfiguration.touchSlop)) return@awaitEachGesture
            }
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var claimed = false
            var tracked = false
            var thresholdNotified = false
            var lastMotion = down.uptimeMillis
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull() ?: break
                    if (touch.isGestureExcluded(change.id.value, down.uptimeMillis)) break
                    if (change.id != down.id || (change.pressed && change.isConsumed)) break
                    val delta = change.position - down.position
                    if (!tracked) {
                        if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        if (delta.getDistance() < viewConfiguration.touchSlop) {
                            if (!change.pressed) break
                            continue
                        }
                        tracked = true
                    }
                    if (!horizontalTuckIntent(delta.x, delta.y)) break
                    if ((side == ChromeTuckSide.LEFT && delta.x < 0) ||
                        (side == ChromeTuckSide.RIGHT && delta.x > 0)) break
                    if (change.position != change.previousPosition) {
                        lastMotion = change.uptimeMillis
                        tracker.addPosition(change.uptimeMillis, change.position)
                    }
                    val velocity = tracker.calculateVelocity()
                    val target = messageTuckTarget(side, delta.x, delta.y,
                        if (change.uptimeMillis - lastMotion < 90) velocity.x else 0f,
                        velocity.y, distance, speed)
                    val crossedNow = target != side
                    if (crossedNow && !thresholdNotified && !change.isConsumed) {
                        claimed = true
                        thresholdNotified = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } else if (!crossedNow && thresholdNotified) {
                        thresholdNotified = false
                    }
                    touch.reachedThreshold = crossedNow
                    if (claimed) change.consume()
                    if (!change.pressed) {
                        if (claimed && target != side) commit(target)
                        break
                    }
                    touch.rawDragX = delta.x
                    touch.drag = delta.x * .46f / (1f + abs(delta.x) / (distance * 4f))
                    touch.pointerY = change.position.y
                    if (!claimed && awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                }
            } finally {
                touch.drag = 0f
                touch.rawDragX = 0f
                touch.reachedThreshold = false
                touch.resetGestureFlags()
            }
        }
    }
}

private class TuckLayout {
    var coords: LayoutCoordinates? = null
    var height by mutableIntStateOf(0)
    var bodyHeight = 0
}

@Composable
internal fun MessageSideTuck(
    node: PocketModels.TurnNode, tucks: MessageTucks, night: Boolean, palette: String,
    gutter: Dp,
    sessionId: String,
    allowPackProcess: Boolean,
    dispatchPackIntent: (PackIntent) -> Boolean,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    hintGate: OneShotTuckHintGate? = null,
    content: @Composable () -> Unit,
) {
    val activeTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val floatingChrome = skinTokens.floatingChrome
    val density = LocalDensity.current
    val side = tucks[node.id]
    val damping = if (floatingChrome) .79f else .95f
    val setSide = remember(tucks, node.id) { { target: ChromeTuckSide -> tucks.set(node.id, target) } }
    val layout = remember { TuckLayout() }
    val nudgeOffsetPx = remember(node.id) { Animatable(0f) }

    // One-shot global 14dp nudge & elastic spring-back on the very first eligible long assistant reply.
    val eligibleForOneShotHint = hintGate != null &&
        side == ChromeTuckSide.NONE &&
        MessageSideTuckHintSpec.isEligibleLongReply(node.role, node.fullText, node.status)
    LaunchedEffect(node.id, eligibleForOneShotHint) {
        if (!eligibleForOneShotHint) return@LaunchedEffect
        val gate = hintGate ?: return@LaunchedEffect
        if (!gate.tryClaim(node.id)) return@LaunchedEffect
        delay(480L)
        if (tucks[node.id] != ChromeTuckSide.NONE) return@LaunchedEffect
        val peakPx = with(density) { -MessageSideTuckHintSpec.NUDGE_OFFSET_DP.dp.toPx() }
        nudgeOffsetPx.animateTo(
            targetValue = peakPx,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        )
        delay(90L)
        nudgeOffsetPx.animateTo(
            targetValue = 0f,
            animationSpec = spring(
                dampingRatio = if (floatingChrome) 0.72f else 0.94f,
                stiffness = 360f,
            ),
        )
    }

    var everTucked by remember(tucks, node.id) { mutableStateOf(side != ChromeTuckSide.NONE) }
    if (side != ChromeTuckSide.NONE && !everTucked) {
        everTucked = true
    }

    // Fast path for untucked messages: bypasses updateTransition, AnimatedContent,
    // SaveableStateHolder, and idle graphicsLayer RenderNode allocation during 120Hz scrolling.
    if (!everTucked) {
        val touch = remember(tucks, node.id) { TuckTouch() }
        val offset by animateFloatAsState(
            touch.drag,
            if (touch.drag == 0f) spring(damping, 460f) else snap(),
            label = "messageDrag",
        )
        val revealStartPx = with(density) { MessageSideTuckHintSpec.EAR_REVEAL_START_DP.dp.toPx() }
        val thresholdPx = with(density) { MessageSideTuckHintSpec.TUCK_COMMIT_DISTANCE_DP.dp.toPx() }
        val revealProgress = MessageSideTuckHintSpec.dragEarRevealProgress(
            dragAbsPx = abs(touch.rawDragX),
            revealStartPx = revealStartPx,
            thresholdPx = thresholdPx,
        )
        val horizontalScrollGuard = remember(touch) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (abs(available.x) > 0.5f) touch.markHorizontalChildScroll()
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (abs(consumed.x) > 0.5f || abs(available.x) > 0.5f) touch.markHorizontalChildScroll()
                    return Offset.Zero
                }
            }
        }
        val activeShiftPx = offset + nudgeOffsetPx.value
        val shiftMod = if (abs(activeShiftPx) > 0.05f) {
            Modifier.graphicsLayer { translationX = activeShiftPx }
        } else {
            Modifier
        }
        Box(
            Modifier
                .fillMaxWidth()
                .onPlaced { layout.coords = it }
                .onSizeChanged {
                    layout.height = it.height
                    layout.bodyHeight = it.height
                }
                .nestedScroll(horizontalScrollGuard)
                .messageDrag(touch, ChromeTuckSide.NONE, setSide),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(shiftMod)
                    .padding(horizontal = gutter),
            ) {
                CompositionLocalProvider(LocalTuckTouch provides touch) {
                    ChatPackMessageSurface(
                        sessionId = sessionId,
                        node = node,
                        dark = night,
                        interactive = allowPackProcess,
                        ownsGesture = { tucks[node.id] == ChromeTuckSide.NONE && !touch.reachedThreshold },
                        dispatch = dispatchPackIntent,
                    ) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = horizontalAlignment) {
                            content()
                        }
                    }
                }
            }
            if (revealProgress > 0f) {
                val left = touch.rawDragX < 0f
                DragPreviewSideEar(
                    left = left,
                    progress = revealProgress,
                    reachedThreshold = touch.reachedThreshold,
                    tokens = skinTokens,
                    modifier = Modifier
                        .align(if (left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
                        .graphicsLayer {
                            val maxY = (layout.bodyHeight - size.height).coerceAtLeast(0f)
                            translationY = (touch.pointerY - size.height / 2f).coerceIn(0f, maxY)
                            val scale = 0.72f + 0.28f * revealProgress
                            scaleX = scale
                            scaleY = scale
                            alpha = (revealProgress * 0.94f).coerceIn(0f, 1f)
                            val edgeSlip = (1f - revealProgress) * 8.dp.toPx()
                            translationX = if (left) -edgeSlip else edgeSlip
                        },
                )
            }
        }
        return
    }

    val holder = rememberSaveableStateHolder()
    val transition = updateTransition(side, label = "messageSideTuck")
    val compensator = LocalReverseStreamExpandCompensator.current
    val tabHeight = with(density) { 34.dp.roundToPx() }

    // A reverse list grows upward. Keep the touched row in the reading viewport
    // when a long body shrinks, including after expanding its thoughts.
    LaunchedEffect(side) {
        if (transition.currentState == side || compensator == null) return@LaunchedEffect
        val start = layout.height
        val session = if (side == ChromeTuckSide.NONE) {
            compensator.beginExpandTransition((layout.bodyHeight - start).coerceAtLeast(0), layout.coords)
        } else {
            compensator.beginCollapseTransition((start - tabHeight).coerceAtLeast(0), layout.coords)
        }
        var applied = 0
        var complete = false
        try {
            snapshotFlow { layout.height to transition.currentState }.first { (height, current) ->
                val delta = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
                    height - start, session.compensationRatio, applied)
                if (!session.applyFrameScrollDelta(delta)) return@first true
                applied += delta
                complete = current == side
                complete
            }
        } finally {
            session.finish(applied, complete)
        }
    }

    transition.AnimatedContent(
        modifier = Modifier.onPlaced { layout.coords = it }.onSizeChanged { layout.height = it.height },
        transitionSpec = {
            val left = targetState == ChromeTuckSide.LEFT || initialState == ChromeTuckSide.LEFT
            val direction = if (left) -1 else 1
            ((fadeIn() + slideInHorizontally { direction * it / 4 }) togetherWith
                (fadeOut() + slideOutHorizontally { direction * it / 3 })).using(
                    SizeTransform { _, _ -> spring(dampingRatio = damping, stiffness = 420f) })
        },
    ) { shown ->
        val touch = remember(tucks, node.id) { TuckTouch() }
        val offset by animateFloatAsState(touch.drag,
            if (touch.drag == 0f) spring(damping, 460f) else snap(), label = "messageDrag")
        if (shown == ChromeTuckSide.NONE) {
            val drag = if (side == shown) Modifier.messageDrag(touch, shown, setSide) else Modifier
            val revealStartPx = with(density) { MessageSideTuckHintSpec.EAR_REVEAL_START_DP.dp.toPx() }
            val thresholdPx = with(density) { MessageSideTuckHintSpec.TUCK_COMMIT_DISTANCE_DP.dp.toPx() }
            val revealProgress = MessageSideTuckHintSpec.dragEarRevealProgress(
                dragAbsPx = abs(touch.rawDragX),
                revealStartPx = revealStartPx,
                thresholdPx = thresholdPx,
            )
            val horizontalScrollGuard = remember(touch) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (abs(available.x) > 0.5f) touch.markHorizontalChildScroll()
                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (abs(consumed.x) > 0.5f || abs(available.x) > 0.5f) touch.markHorizontalChildScroll()
                        return Offset.Zero
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { layout.bodyHeight = it.height }
                    .nestedScroll(horizontalScrollGuard)
                    .then(drag)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .graphicsLayer { translationX = offset + nudgeOffsetPx.value }
                        .padding(horizontal = gutter),
                ) {
                    CompositionLocalProvider(LocalTuckTouch provides touch) {
                        holder.SaveableStateProvider("body") {
                            ChatPackMessageSurface(
                                sessionId = sessionId,
                                node = node,
                                dark = night,
                                interactive = allowPackProcess && side == shown,
                                ownsGesture = { tucks[node.id] == ChromeTuckSide.NONE && !touch.reachedThreshold },
                                dispatch = dispatchPackIntent,
                            ) {
                                Column(Modifier.fillMaxWidth(), horizontalAlignment = horizontalAlignment) {
                                    content()
                                }
                            }
                        }
                    }
                }
                if (revealProgress > 0f) {
                    val left = touch.rawDragX < 0f
                    DragPreviewSideEar(
                        left = left,
                        progress = revealProgress,
                        reachedThreshold = touch.reachedThreshold,
                        tokens = skinTokens,
                        modifier = Modifier
                            .align(if (left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
                            .graphicsLayer {
                                val maxY = (layout.bodyHeight - size.height).coerceAtLeast(0f)
                                translationY = (touch.pointerY - size.height / 2f).coerceIn(0f, maxY)
                                val scale = 0.72f + 0.28f * revealProgress
                                scaleX = scale
                                scaleY = scale
                                alpha = (revealProgress * 0.94f).coerceIn(0f, 1f)
                                val edgeSlip = (1f - revealProgress) * 8.dp.toPx()
                                translationX = if (left) -edgeSlip else edgeSlip
                            },
                    )
                }
            }
        } else {
            val left = shown == ChromeTuckSide.LEFT
            val expandLabel = stringResource(R.string.chat_tuck_expand_message)
            Box(Modifier.fillMaxWidth(), contentAlignment = if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight) {
                MessageTab(node, skinTokens, left, Modifier
                    .messageDrag(touch, shown, setSide)
                    .graphicsLayer { translationX = offset }
                    .clickable(enabled = side == shown, role = Role.Button, onClickLabel = expandLabel) { setSide(ChromeTuckSide.NONE) })
            }
        }
    }
}

/**
 * Progressive translucent mini ear-tab revealed strictly while dragging a bubble horizontally past 8dp.
 * Zero permanent resting noise; strictly 0 GlassProbe hits in Paper Journal.
 */
@Composable
private fun DragPreviewSideEar(
    left: Boolean,
    progress: Float,
    reachedThreshold: Boolean,
    tokens: PocketSkinTokens,
    modifier: Modifier = Modifier,
) {
    val night = tokens.night
    val ink = tokens.inkPrimary
    val accent = tokens.accent
    val earModifier = if (!tokens.floatingChrome) {
        val stripeColor = if (reachedThreshold) accent else tokens.divider
        modifier
            .width(26.dp)
            .height(34.dp)
            .messagePaperTab(left, night)
            .drawBehind {
                val stripeW = 2.5.dp.toPx()
                val x = if (left) 0f else size.width - stripeW
                drawRect(stripeColor, topLeft = Offset(x, 0f), size = Size(stripeW, size.height))
            }
    } else {
        val shape = if (left) AbsoluteRoundedCornerShape(topRight = 15.dp, bottomRight = 15.dp)
        else AbsoluteRoundedCornerShape(topLeft = 15.dp, bottomLeft = 15.dp)
        val fill = if (night) {
            lerp(Color(0xFF0E1B33), accent, if (reachedThreshold) 0.34f else 0.18f).copy(alpha = 0.80f)
        } else {
            lerp(Color.White, accent, if (reachedThreshold) 0.18f else 0.08f).copy(alpha = 0.86f)
        }
        val rim = if (reachedThreshold) accent.copy(alpha = if (night) 0.72f else 0.56f)
        else Color.White.copy(alpha = if (night) 0.28f else 0.82f)
        modifier
            .width(26.dp)
            .height(34.dp)
            .clip(shape)
            .background(fill)
            .border(0.8.dp, rim, shape)
    }
    Box(modifier = earModifier, contentAlignment = Alignment.Center) {
        val chevronColor = if (reachedThreshold) accent else ink.copy(alpha = 0.65f + 0.30f * progress)
        Canvas(Modifier.size(10.dp)) {
            val sw = 1.65.dp.toPx()
            val path = Path().apply {
                if (left) {
                    moveTo(size.width * 0.68f, size.height * 0.18f)
                    lineTo(size.width * 0.28f, size.height * 0.50f)
                    lineTo(size.width * 0.68f, size.height * 0.82f)
                } else {
                    moveTo(size.width * 0.32f, size.height * 0.18f)
                    lineTo(size.width * 0.72f, size.height * 0.50f)
                    lineTo(size.width * 0.32f, size.height * 0.82f)
                }
            }
            drawPath(path, chevronColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

internal fun Modifier.messagePaperTab(left: Boolean, night: Boolean): Modifier {
    val tokens = PocketSkinRegistry.resolveTokens(skinId = "paper_journal", night = night)
    val corner = 5.dp
    val shape = if (left) AbsoluteCutCornerShape(topRight = corner) else AbsoluteCutCornerShape(topLeft = corner)
    return clip(shape).background(tokens.insetBg).drawBehind {
        PaperTextureCache.overlayBrush(night)?.let { drawRect(it) }
    }.border(.5.dp, tokens.divider, shape)
}

@Composable
private fun MessageTab(
    node: PocketModels.TurnNode, skinTokens: PocketSkinTokens,
    left: Boolean, modifier: Modifier,
) {
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val isUser = node.role == "user"
    val ink = skinTokens.inkPrimary
    val shape = if (left) AbsoluteRoundedCornerShape(topRight = 18.dp, bottomRight = 18.dp)
        else AbsoluteRoundedCornerShape(topLeft = 18.dp, bottomLeft = 18.dp)
    val usePlaqueDistinction = skinTokens.floatingChrome && !skinTokens.supportsLiveBackdrop
    val surface = if (!skinTokens.floatingChrome) {
        Modifier.messagePaperTab(left, skinTokens.night)
    } else {
        with(surfaceProvider) {
            Modifier.controlPillSurface(
                tokens = skinTokens,
                shape = shape,
                active = usePlaqueDistinction && isUser,
                tint = skinTokens.accent,
            )
        }
    }
    val timeInk = skinTokens.inkSecondary
    val role = stringResource(if (isUser) R.string.chat_role_me else R.string.chat_role_assistant)
    val time = remember(node.createdAt) { PocketModels.shortTime(node.createdAt).substringAfterLast(' ') }
    Row(modifier.height(34.dp).then(surface).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!left) Text("‹", color = ink, fontSize = 17.sp)
        Box(Modifier.size(if (skinTokens.floatingChrome) 5.dp else 4.dp).background(
            when {
                !skinTokens.floatingChrome -> skinTokens.sealAccent
                !usePlaqueDistinction -> ink
                isUser -> skinTokens.accent
                else -> ink.copy(alpha = 0.62f)
            },
            CircleShape,
        ))
        Text(stringResource(R.string.chat_tuck_collapsed_label, role), color = ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1)
        if (time.isNotBlank()) Text(time, color = timeInk, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (left) Text("›", color = ink, fontSize = 17.sp)
    }
}
