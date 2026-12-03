package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import com.lumi.agentpocket.R
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal fun settleSidebar(wasOpen: Boolean, fraction: Float, velocityDp: Float): Boolean =
    if (abs(velocityDp) >= 650f) velocityDp > 0f else if (wasOpen) fraction > 2f / 3f else fraction >= 1f / 3f

/**
 * Pointer-input modifier that shares pointer streams with underlying sibling composables (such as the chat
 * `LazyColumn`). Because [sharePointerInputWithSiblings] returns `true` and the handle does NOT consume
 * `down` prior to gesture recognition, accidental grazing taps outside the tight `36.dp × 76.dp` tap core
 * inside the generous `64.dp × 132.dp` outer hit band are silently ignored without interrupting chat.
 */
internal fun Modifier.siblingSharedPointerInput(
    key1: Any?,
    key2: Any?,
    key3: Any?,
    block: suspend PointerInputScope.() -> Unit,
): Modifier = this.then(SiblingSharedPointerInputElement(key1, key2, key3, block))

private class SiblingSharedPointerInputElement(
    private val key1: Any?,
    private val key2: Any?,
    private val key3: Any?,
    private val block: suspend PointerInputScope.() -> Unit,
) : ModifierNodeElement<SiblingSharedPointerInputNode>() {
    override fun create(): SiblingSharedPointerInputNode = SiblingSharedPointerInputNode(key1, key2, key3, block)

    override fun update(node: SiblingSharedPointerInputNode) {
        node.update(key1, key2, key3, block)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "siblingSharedPointerInput"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SiblingSharedPointerInputElement) return false
        return key1 == other.key1 && key2 == other.key2 && key3 == other.key3
    }

    override fun hashCode(): Int {
        var result = key1?.hashCode() ?: 0
        result = 31 * result + (key2?.hashCode() ?: 0)
        result = 31 * result + (key3?.hashCode() ?: 0)
        return result
    }
}

private class SiblingSharedPointerInputNode(
    private var key1: Any?,
    private var key2: Any?,
    private var key3: Any?,
    private var block: suspend PointerInputScope.() -> Unit,
) : DelegatingNode(), PointerInputModifierNode {
    private val delegate = delegate(SuspendingPointerInputModifierNode { block() })

    override fun sharePointerInputWithSiblings(): Boolean = true

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        delegate.onPointerEvent(pointerEvent, pass, bounds)
    }

    override fun onCancelPointerInput() {
        delegate.onCancelPointerInput()
    }

    fun update(
        newKey1: Any?,
        newKey2: Any?,
        newKey3: Any?,
        newBlock: suspend PointerInputScope.() -> Unit,
    ) {
        val keysChanged = key1 != newKey1 || key2 != newKey2 || key3 != newKey3
        key1 = newKey1
        key2 = newKey2
        key3 = newKey3
        block = newBlock
        if (keysChanged) {
            delegate.resetPointerInputHandler()
        }
    }
}

/**
 * Orthogonal single-axis P14 edge handle (P-1JK):
 * - Sculpted `7.5.dp x 54.dp` flush-edge micro-arc ear tab (`11.dp x 62.dp` when pressing/active)
 *   inside a layered hit target: generous `64.dp x 132.dp` outer band (narrowed to `22.dp` while
 *   the anchored sticky note is open so note controls stay unobstructed) and tight `36.dp x 76.dp`
 *   inner core ([isWithinEdgeHandleTapCore]) for quick-capture tap.
 * - Tap (in inner tap core, `< touchSlop`): toggles anchored non-modal Quick Capture note.
 * - Vertical Slide (`|dy| >= 12dp` and `|dy| > inwardDx`): `0ms` instant same-side vertical height
 *   adjustment ONLY (strictly locked to `startPos.left` until release; never flips sides or switches modes).
 * - Inward Horizontal Pull (`inwardDx >= 14dp` and `inwardDx >= |dy|`): `0ms` direct Pull-to-Hub
 *   (`进中枢`) single-pill preview (`88dp..126dp` clear of thumb; `52dp` arm / `38dp` disarm hysteresis).
 * - Stationary Hold (`>= 115ms`): immediately ARMED (`armed = true, progress = 1f`, `LongPress` haptic,
 *   lit `进中枢` pill at `126dp` clear of thumb). Releasing opens Hub immediately; sliding outward
 *   (`<= -10dp`) or vertically (`>= 56dp`) cleanly disarms to cancel before release (sliding back
 *   inward `>= 24dp` re-arms). Strictly single-axis locked until release.
 */
@Composable
internal fun EdgeArcHandle(
    modifier: Modifier,
    left: Boolean,
    height: Float,
    material: SidebarMaterial,
    viewportWidthPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    trackTopPx: Float,
    trackTravelPx: Float,
    tabXPx: Float,
    handleTopPx: Float,
    overlayActive: Boolean,
    pressing: Boolean = false,
    hasPendingDraft: Boolean = false,
    goalModeActive: Boolean = false,
    hitWidthDp: Float = EDGE_HANDLE_HIT_WIDTH_DP,
    onQuickCapture: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenGoalInspector: (() -> Unit)? = null,
    onOverlayChange: (EdgeArcOverlayState) -> Unit,
    onMove: (Boolean, Float) -> Unit,
    onPersist: (SidebarPosition) -> Unit,
) {
    val latestPosition by rememberUpdatedState(SidebarPosition(left, height))
    val latestOrigin by rememberUpdatedState(Offset(tabXPx, handleTopPx))
    val latestBounds by rememberUpdatedState(EdgeArcViewportBounds(viewportWidthPx, safeTopPx, safeBottomPx, trackTopPx, trackTravelPx))
    val latestHitWidthDp by rememberUpdatedState(hitWidthDp)
    val latestGoalModeActive by rememberUpdatedState(goalModeActive)
    val quickCaptureCb by rememberUpdatedState(onQuickCapture)
    val openHubCb by rememberUpdatedState(onOpenHub)
    val openGoalInspectorCb by rememberUpdatedState(onOpenGoalInspector)
    val overlayCb by rememberUpdatedState(onOverlayChange)
    val moveCb by rememberUpdatedState(onMove)
    val persistCb by rememberUpdatedState(onPersist)
    val haptics = LocalHapticFeedback.current
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val earActive = pressing || overlayActive
    val earWidth by animateDpAsState(
        targetValue = if (earActive) EDGE_HANDLE_ACTIVE_VISUAL_WIDTH_DP.dp else EDGE_HANDLE_VISUAL_WIDTH_DP.dp,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 460f),
        label = "edgeHandleVisualWidth",
    )
    val earHeight by animateDpAsState(
        targetValue = if (earActive) EDGE_HANDLE_ACTIVE_VISUAL_HEIGHT_DP.dp else EDGE_HANDLE_VISUAL_HEIGHT_DP.dp,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 460f),
        label = "edgeHandleVisualHeight",
    )
    val coreHeight by animateDpAsState(
        targetValue = if (earActive) EDGE_HANDLE_ACTIVE_CORE_HEIGHT_DP.dp else EDGE_HANDLE_CORE_HEIGHT_DP.dp,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 460f),
        label = "edgeHandleCoreHeight",
    )
    val liquidTensionScaleX by animateFloatAsState(
        targetValue = if (pressing && !overlayActive) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 440f),
        label = "edgeHandleTensionX",
    )
    val liquidTensionScaleY by animateFloatAsState(
        targetValue = if (pressing && !overlayActive) 1.05f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 440f),
        label = "edgeHandleTensionY",
    )

    val baseQuickIdeaDesc = stringResource(
        if (hasPendingDraft) R.string.chat_handle_quick_idea_desc_draft else R.string.chat_handle_quick_idea_desc
    )
    val goalModeDescSuffix = if (goalModeActive) stringResource(R.string.chat_handle_goal_mode_suffix) else ""
    val quickIdeaDesc = baseQuickIdeaDesc + goalModeDescSuffix
    val actionCapture = stringResource(R.string.chat_handle_action_capture)
    val actionViewGoal = stringResource(R.string.goal_edge_arc_view_goal)
    val actionHub = stringResource(R.string.chat_handle_action_hub)
    val actionSwitchSide = stringResource(R.string.chat_handle_action_switch_side)
    val actionMoveUp = stringResource(R.string.chat_handle_action_move_up)
    val actionMoveDown = stringResource(R.string.chat_handle_action_move_down)

    Box(
        modifier = modifier
            .size(hitWidthDp.dp, EDGE_HANDLE_HIT_HEIGHT_DP.dp)
            .onGloballyPositioned { handleCoords = it }
            .semantics {
                role = Role.Button
                contentDescription = quickIdeaDesc
                onClick { quickCaptureCb(); true }
                customActions = buildList {
                    add(CustomAccessibilityAction(actionCapture) { quickCaptureCb(); true })
                    if (openGoalInspectorCb != null) {
                        add(CustomAccessibilityAction(actionViewGoal) { openGoalInspectorCb?.invoke(); true })
                    }
                    add(CustomAccessibilityAction(actionHub) { openHubCb(); true })
                    add(
                        CustomAccessibilityAction(actionSwitchSide) {
                            val next = SidebarPosition(!latestPosition.left, latestPosition.height)
                            moveCb(next.left, next.height)
                            persistCb(next)
                            true
                        }
                    )
                    add(
                        CustomAccessibilityAction(actionMoveUp) {
                            val next = SidebarPosition(latestPosition.left, (latestPosition.height - 0.1f).coerceAtLeast(0f))
                            moveCb(next.left, next.height)
                            persistCb(next)
                            true
                        }
                    )
                    add(
                        CustomAccessibilityAction(actionMoveDown) {
                            val next = SidebarPosition(latestPosition.left, (latestPosition.height + 0.1f).coerceAtMost(1f))
                            moveCb(next.left, next.height)
                            persistCb(next)
                            true
                        }
                    )
                }
            }
            .siblingSharedPointerInput(viewportWidthPx > 0f, Unit, Unit) {
                var transitionSeq = 0L
                fun toViewport(local: Offset): Offset {
                    val coords = handleCoords
                    return if (coords != null && coords.isAttached) {
                        coords.positionInParent() + local
                    } else {
                        latestOrigin + local
                    }
                }

                awaitEachGesture {
                    // Never consume `down` prematurely so grazing taps outside the tight tap core stay unobstructed.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val startPos = latestPosition
                    val downViewport = toViewport(down.position)
                    val hitWidthPx = latestHitWidthDp.dp.toPx()
                    val hitHeightPx = EDGE_HANDLE_HIT_HEIGHT_DP.dp.toPx()
                    val anchorY = latestOrigin.y + hitHeightPx / 2f
                    val safeDensity = density.coerceAtLeast(0.5f)

                    var latestViewport = downViewport
                    var pressingEmitted = false

                    // 0ms immediate light haptic + subtle handle charge glow upon touching the handle band
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    pressingEmitted = true
                    overlayCb(
                        EdgeArcOverlayState(
                            active = false,
                            leftSide = startPos.left,
                            anchorY = anchorY,
                            pressing = true,
                            pressStartedAtMs = down.uptimeMillis,
                            transitionSeq = ++transitionSeq,
                        )
                    )

                    suspend fun AwaitPointerEventScope.pollPreLongPress(timeoutMs: Long): PreLongPressOutcome? =
                        withTimeoutOrNull(timeoutMs) {
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                                latestViewport = toViewport(change.position)
                                val delta = latestViewport - downViewport
                                val distancePx = delta.getDistance()
                                if (!change.pressed) {
                                    if (!change.isConsumed && distancePx < viewConfiguration.touchSlop) {
                                        val inTapCore = isWithinEdgeHandleTapCore(
                                            touchX = down.position.x,
                                            touchY = down.position.y,
                                            leftSide = startPos.left,
                                            hitWidthPx = hitWidthPx,
                                            hitHeightPx = hitHeightPx,
                                            density = safeDensity,
                                        )
                                        return@withTimeoutOrNull if (inTapCore) {
                                            change.consume()
                                            PreLongPressOutcome.Tap
                                        } else {
                                            PreLongPressOutcome.SilentIgnore
                                        }
                                    }
                                    return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                                }
                                // Only cancel when an underlying layer actually took over a drag past touchSlop;
                                // keep stationary finger presses alive until EDGE_ARC_LONG_PRESS_MS completes.
                                if (shouldCancelPreLongPressOnConsumed(distancePx, viewConfiguration.touchSlop, change.isConsumed)) {
                                    return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                                }
                                when (classifyEdgeHandlePreMenuDrag(startPos.left, delta.x, delta.y, safeDensity)) {
                                    EdgeHandlePreMenuGesture.INWARD_PULL_HUB -> {
                                        change.consume()
                                        return@withTimeoutOrNull PreLongPressOutcome.InwardPullHub
                                    }
                                    EdgeHandlePreMenuGesture.VERTICAL_SLIDE -> {
                                        change.consume()
                                        return@withTimeoutOrNull PreLongPressOutcome.VerticalSlide
                                    }
                                    EdgeHandlePreMenuGesture.PENDING -> Unit
                                }
                            }
                            @Suppress("UNREACHABLE_CODE")
                            PreLongPressOutcome.Cancelled
                        }

                    val preResult = try {
                        pollPreLongPress((EDGE_ARC_LONG_PRESS_MS - EDGE_ARC_PRESS_VISUAL_DELAY_MS).coerceAtLeast(1L))
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        if (pressingEmitted) {
                            overlayCb(
                                EdgeArcOverlayState(
                                    exitReason = EdgeArcExitReason.CANCELLED,
                                    transitionSeq = ++transitionSeq,
                                )
                            )
                        }
                        throw cancel
                    }

                    when (preResult) {
                        PreLongPressOutcome.Tap -> {
                            if (pressingEmitted) {
                                overlayCb(
                                    EdgeArcOverlayState(
                                        exitReason = EdgeArcExitReason.CANCELLED,
                                        transitionSeq = ++transitionSeq,
                                    )
                                )
                            }
                            quickCaptureCb()
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.SilentIgnore, PreLongPressOutcome.Cancelled -> {
                            if (pressingEmitted) {
                                overlayCb(
                                    EdgeArcOverlayState(
                                        exitReason = EdgeArcExitReason.CANCELLED,
                                        transitionSeq = ++transitionSeq,
                                    )
                                )
                            }
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.VerticalSlide -> {
                            runSameSideVerticalHeightDrag(
                                pointerId = down.id,
                                startPos = startPos,
                                downViewport = downViewport,
                                initialLatestViewport = latestViewport,
                                anchorY = anchorY,
                                hitHeightPx = hitHeightPx,
                                toViewport = ::toViewport,
                                latestBounds = { latestBounds },
                                haptics = haptics,
                                onMove = moveCb,
                                onPersist = persistCb,
                                onOverlayChange = { state ->
                                    overlayCb(state.copy(transitionSeq = ++transitionSeq))
                                },
                            )
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.InwardPullHub, null -> {
                            // 0ms inward horizontal pull or 115ms stationary hold -> locked Pull-to-Hub / Hold-to-Hub loop
                        }
                    }

                    val fromStationaryHold = preResult == null
                    val dualEntries = openGoalInspectorCb != null
                    val activeGoalMode = latestGoalModeActive
                    val holdVerticalCancelDp = if (dualEntries) EDGE_HOLD_DUAL_VERTICAL_CANCEL_DP else EDGE_HOLD_VERTICAL_CANCEL_DP
                    var exitEmitted = false
                    try {
                        val initialDelta = latestViewport - downViewport
                        val initialInwardDp = (if (startPos.left) initialDelta.x else -initialDelta.x) / safeDensity
                        val initialDyDp = initialDelta.y / safeDensity
                        val initialAbsDyDp = abs(initialDyDp)
                        var pullState = resolveEdgeHoldPullToHubState(
                            inwardDxDp = initialInwardDp,
                            absDyDp = initialAbsDyDp,
                            previouslyArmed = fromStationaryHold,
                            startedFromHold = fromStationaryHold,
                            verticalCancelDp = holdVerticalCancelDp,
                        )
                        var selectedDualTarget = classifyEdgeArcDualTarget(
                            goalModeActive = activeGoalMode,
                            armed = pullState.armed,
                            dyDp = initialDyDp,
                            previouslySelected = EdgeArcDualTarget.NONE,
                            dualEntriesAvailable = dualEntries,
                        )
                        if (fromStationaryHold) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else if (pullState.armed) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        overlayCb(
                            EdgeArcOverlayState(
                                active = true,
                                leftSide = startPos.left,
                                anchorY = anchorY,
                                pullProgress = pullState.progress,
                                pullArmed = pullState.armed,
                                pressing = false,
                                pressStartedAtMs = 0L,
                                transitionSeq = ++transitionSeq,
                                dualEntriesAvailable = dualEntries,
                                goalModeActive = activeGoalMode,
                                selectedDualTarget = selectedDualTarget,
                            )
                        )

                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            val pointerViewport = toViewport(c.position)
                            val delta = pointerViewport - downViewport

                            if (!c.pressed) {
                                exitEmitted = true
                                if (pullState.armed) {
                                    overlayCb(
                                        EdgeArcOverlayState(
                                            exitReason = EdgeArcExitReason.OPENED_PANEL,
                                            transitionSeq = ++transitionSeq,
                                            dualEntriesAvailable = dualEntries,
                                            goalModeActive = activeGoalMode,
                                            selectedDualTarget = selectedDualTarget,
                                        )
                                    )
                                    if (dualEntries && selectedDualTarget == EdgeArcDualTarget.VIEW_GOAL) {
                                        openGoalInspectorCb?.invoke()
                                    } else {
                                        openHubCb()
                                    }
                                } else {
                                    overlayCb(
                                        EdgeArcOverlayState(
                                            exitReason = EdgeArcExitReason.CANCELLED,
                                            transitionSeq = ++transitionSeq,
                                            dualEntriesAvailable = dualEntries,
                                            goalModeActive = activeGoalMode,
                                        )
                                    )
                                }
                                break
                            }

                            // Strictly single-axis locked to the Pull-to-Hub / Dual Goal-Hub loop until release
                            val inwardDxDp = (if (startPos.left) delta.x else -delta.x) / safeDensity
                            val dyDp = delta.y / safeDensity
                            val absDyDp = abs(dyDp)
                            val nextPull = resolveEdgeHoldPullToHubState(
                                inwardDxDp = inwardDxDp,
                                absDyDp = absDyDp,
                                previouslyArmed = pullState.armed,
                                startedFromHold = fromStationaryHold,
                                verticalCancelDp = holdVerticalCancelDp,
                            )
                            val nextTarget = classifyEdgeArcDualTarget(
                                goalModeActive = activeGoalMode,
                                armed = nextPull.armed,
                                dyDp = dyDp,
                                previouslySelected = selectedDualTarget,
                                dualEntriesAvailable = dualEntries,
                            )
                            if ((!pullState.armed && nextPull.armed) || (dualEntries && nextTarget != selectedDualTarget && nextTarget != EdgeArcDualTarget.NONE)) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            if (nextPull.armed != pullState.armed ||
                                nextTarget != selectedDualTarget ||
                                abs(nextPull.progress - pullState.progress) >= 0.01f
                            ) {
                                pullState = nextPull
                                selectedDualTarget = nextTarget
                                overlayCb(
                                    EdgeArcOverlayState(
                                        active = true,
                                        leftSide = startPos.left,
                                        anchorY = anchorY,
                                        pullProgress = pullState.progress,
                                        pullArmed = pullState.armed,
                                        pressing = false,
                                        transitionSeq = ++transitionSeq,
                                        dualEntriesAvailable = dualEntries,
                                        goalModeActive = activeGoalMode,
                                        selectedDualTarget = selectedDualTarget,
                                    )
                                )
                            }
                        }
                    } finally {
                        if (!exitEmitted) {
                            overlayCb(
                                EdgeArcOverlayState(
                                    exitReason = EdgeArcExitReason.CANCELLED,
                                    transitionSeq = ++transitionSeq,
                                )
                            )
                        }
                    }
                }
            },
        contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                transformOrigin = TransformOrigin(if (left) 0f else 1f, 0.5f)
                scaleX = liquidTensionScaleX
                scaleY = liquidTensionScaleY
            },
        ) {
            EdgeHandleEarTab(
                left = left,
                width = earWidth,
                height = earHeight,
                coreHeight = coreHeight,
                active = earActive,
                hasPendingDraft = hasPendingDraft,
                goalModeActive = goalModeActive,
                material = material,
            )
        }
    }
}

private enum class PreLongPressOutcome { Tap, SilentIgnore, InwardPullHub, VerticalSlide, Cancelled }

/**
 * Same-side vertical height adjustment drag loop (P-1JF):
 * Strictly locks `left = startPos.left` regardless of horizontal finger drift, renders the flush
 * vertical track rail & subtle handle glow, and persists `SidebarPosition(startPos.left, liveHeight)`
 * on release with a crisp light haptic tick.
 */
private suspend fun AwaitPointerEventScope.runSameSideVerticalHeightDrag(
    pointerId: PointerId,
    startPos: SidebarPosition,
    downViewport: Offset,
    initialLatestViewport: Offset,
    anchorY: Float,
    hitHeightPx: Float,
    toViewport: (Offset) -> Offset,
    latestBounds: () -> EdgeArcViewportBounds,
    haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
    onMove: (Boolean, Float) -> Unit,
    onPersist: (SidebarPosition) -> Unit,
    onOverlayChange: (EdgeArcOverlayState) -> Unit,
) {
    val grabOffsetY = downViewport.y - anchorY
    var livePos = startPos
    var exitEmitted = false

    fun applyPointer(pointerViewport: Offset) {
        val boundsNow = latestBounds()
        livePos = resolveSameSideVerticalHandlePosition(
            startLeft = startPos.left,
            pointerY = pointerViewport.y - grabOffsetY,
            trackTop = boundsNow.trackTopPx,
            trackTravel = boundsNow.trackTravelPx,
            handleHitHeight = hitHeightPx,
        )
        onMove(startPos.left, livePos.height)
        val liveAnchorY = boundsNow.trackTopPx + boundsNow.trackTravelPx * livePos.height + hitHeightPx / 2f
        onOverlayChange(
            EdgeArcOverlayState(
                active = false,
                leftSide = startPos.left,
                anchorY = liveAnchorY,
                verticalSliding = true,
                pressing = false,
            )
        )
    }

    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    applyPointer(initialLatestViewport)

    try {
        while (true) {
            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == pointerId } ?: break
            c.consume()
            val pointerViewport = toViewport(c.position)
            if (c.pressed) {
                applyPointer(pointerViewport)
            } else {
                exitEmitted = true
                onPersist(SidebarPosition(left = startPos.left, height = livePos.height))
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOverlayChange(
                    EdgeArcOverlayState(
                        exitReason = EdgeArcExitReason.TRIGGERED,
                    )
                )
                break
            }
        }
    } finally {
        if (!exitEmitted) {
            onPersist(SidebarPosition(left = startPos.left, height = livePos.height))
            onOverlayChange(
                EdgeArcOverlayState(
                    exitReason = EdgeArcExitReason.CANCELLED,
                )
            )
        }
    }
}

private data class EdgeArcViewportBounds(
    val viewportWidthPx: Float,
    val safeTopPx: Float,
    val safeBottomPx: Float,
    val trackTopPx: Float,
    val trackTravelPx: Float,
)

@Composable
private fun EdgeHandleEarTab(
    left: Boolean,
    width: Dp,
    height: Dp,
    coreHeight: Dp,
    active: Boolean,
    hasPendingDraft: Boolean = false,
    goalModeActive: Boolean = false,
    material: SidebarMaterial,
) {
    if (material.paper) {
        PaperEdgeHandleEar(
            left = left,
            width = width,
            height = height,
            coreHeight = coreHeight,
            active = active,
            hasPendingDraft = hasPendingDraft,
            goalModeActive = goalModeActive,
            night = material.night,
            palette = material.palette,
        )
    } else {
        LiquidGlassEdgeHandleEar(
            left = left,
            width = width,
            height = height,
            coreHeight = coreHeight,
            active = active,
            hasPendingDraft = hasPendingDraft,
            goalModeActive = goalModeActive,
            night = material.night,
            palette = material.palette,
        )
    }
}

@Composable
private fun LiquidGlassEdgeHandleEar(
    left: Boolean,
    width: Dp,
    height: Dp,
    coreHeight: Dp,
    active: Boolean,
    hasPendingDraft: Boolean,
    goalModeActive: Boolean,
    night: Boolean,
    palette: String,
) {
    val spec = remember(night, palette, active, goalModeActive) {
        resolveEdgeHandleVisualSpec(
            night = night,
            palette = palette,
            paper = false,
            active = active,
            goalModeActive = goalModeActive,
        )
    }
    val beadSpec = remember(night, palette) {
        resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = false)
    }
    val earShape = remember(left, spec.cornerRadiusDp) {
        edgeHandleEarShape(left = left, cornerRadius = spec.cornerRadiusDp.dp)
    }
    val reduceMotion = LocalReduceMotion.current
    val goalPerimeterSpec = remember(night) {
        resolveEdgeHandleGoalPerimeterSpec(paper = false, night = night)
    }
    val staticBreathState = remember { mutableFloatStateOf(0.92f) }
    val staticPerimeterDeg = remember { mutableFloatStateOf(EDGE_HANDLE_GOAL_FLOW_STATIC_DEG) }
    val goalBreathState: State<Float>
    val goalPerimeterDegState: State<Float>
    if (goalModeActive && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "edgeHandleGoalPerimeter")
        goalBreathState = transition.animateFloat(
            initialValue = 0.72f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2100, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "edgeHandleGoalBreathAlpha",
        )
        goalPerimeterDegState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = EDGE_HANDLE_GOAL_FLOW_DURATION_MS, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "edgeHandleGoalPerimeterDeg",
        )
    } else {
        goalBreathState = staticBreathState
        goalPerimeterDegState = staticPerimeterDeg
    }
    val neonPhase = rememberEdgeNeonFlowPhase(enabled = active)
    val neonSpec = remember(night, palette, neonPhase, reduceMotion) {
        resolveEdgeNeonSpectrumSpec(
            night = night,
            paper = false,
            palette = palette,
            phase = neonPhase,
            reduceMotion = reduceMotion,
        )
    }
    val backdrop = LocalContentBackdrop.current ?: LocalBgBackdrop.current
    Box(
        modifier = Modifier
            .size(width, height)
            .drawBehind {
                // P-1Q1: Subtle warm amber peripheral ambient aura around the handle while Goal is active (zero center dot)
                if (goalModeActive && !active && goalPerimeterSpec.outerAmbientGlowColor.alpha > 0f) {
                    val glowBreath = goalBreathState.value
                    val glowCenter = Offset(
                        x = if (left) 0f else size.width,
                        y = size.height * 0.5f,
                    )
                    val glowRadius = size.height * 0.62f
                    val baseGlow = goalPerimeterSpec.outerAmbientGlowColor
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to baseGlow.copy(alpha = baseGlow.alpha * glowBreath),
                            0.55f to baseGlow.copy(alpha = baseGlow.alpha * 0.36f * glowBreath),
                            1.00f to Color.Transparent,
                            center = glowCenter,
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                        center = glowCenter,
                    )
                }
                // Soft flowing neon scatter aura around the handle ear when pressing / active / repositioning
                if (active && neonSpec.enabled) {
                    val glowCenter = Offset(
                        x = if (left) 0f else size.width,
                        y = size.height * 0.5f,
                    )
                    val glowRadius = size.height * 0.78f
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.62f),
                            0.48f to neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.30f),
                            1.00f to Color.Transparent,
                            center = glowCenter,
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                        center = glowCenter,
                    )
                }
            }
            .drawWithCache {
                val crownX = if (left) size.width - 0.5.dp.toPx() else 0.5.dp.toPx()
                val beadCenter = Offset(
                    x = crownX,
                    y = (size.height - EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP.dp.toPx())
                        .coerceAtLeast(14.dp.toPx()),
                )
                val beadRadius = (beadSpec.beadSizeDp / 2f).dp.toPx()
                val haloRadius = beadSpec.haloRadiusDp.dp.toPx()
                val haloBrush = beadSpec.haloColor?.let { halo ->
                    Brush.radialGradient(
                        0.0f to halo,
                        0.55f to halo.copy(alpha = halo.alpha * 0.42f),
                        1.0f to Color.Transparent,
                        center = beadCenter,
                        radius = haloRadius.coerceAtLeast(1f),
                    )
                }
                val rimStroke = Stroke(width = 0.85.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    if (hasPendingDraft) {
                        haloBrush?.let {
                            drawCircle(brush = it, radius = haloRadius, center = beadCenter)
                        }
                        drawCircle(color = beadSpec.beadColor, radius = beadRadius, center = beadCenter)
                        drawCircle(color = beadSpec.rimColor, radius = beadRadius, center = beadCenter, style = rimStroke)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassTier(
                    tier = spec.glassTier ?: resolveEdgeArcGlassTier(),
                    shape = earShape,
                    night = night,
                    palette = palette,
                    backdrop = backdrop,
                    active = active,
                    surfaceCore = spec.surfaceCore,
                    elevation = spec.elevationDp.dp,
                )
                .drawWithCache {
                    val outline = earShape.createOutline(size, layoutDirection, this)
                    val outerStroke = Stroke(width = 1.35.dp.toPx())
                    val neonRimAlpha = if (active) (if (night) 0.86f else 0.72f) else (if (night) 0.48f else 0.34f)
                    val neonRimBrush = if (!goalModeActive && neonSpec.enabled) {
                        Brush.verticalGradient(
                            0.00f to neonSpec.primaryColor.copy(alpha = neonRimAlpha),
                            0.50f to neonSpec.secondaryColor.copy(alpha = neonRimAlpha),
                            1.00f to neonSpec.tertiaryColor.copy(alpha = neonRimAlpha),
                        )
                    } else {
                        null
                    }
                    val pearlBrush = Brush.verticalGradient(
                        0.00f to spec.borderHighlightColor,
                        0.50f to spec.borderHighlightColor.copy(alpha = spec.borderHighlightColor.alpha * 0.80f),
                        1.00f to spec.borderHighlightColor.copy(alpha = spec.borderHighlightColor.alpha * 0.90f),
                    )
                    val pearlStroke = Stroke(width = 0.85.dp.toPx())
                    val goalSweepStroke = Stroke(width = goalPerimeterSpec.strokeWidthDp.dp.toPx())
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    val goalSweepBrush = if (goalModeActive && !reduceMotion) {
                        Brush.sweepGradient(colors = goalPerimeterSpec.sweepColors, center = center)
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        if (goalModeActive) {
                            if (goalSweepBrush != null) {
                                drawOutline(outline = outline, color = spec.borderColor, style = outerStroke)
                                withTransform({ rotate(degrees = goalPerimeterDegState.value, pivot = center) }) {
                                    drawOutline(outline = outline, brush = goalSweepBrush, style = goalSweepStroke)
                                }
                            } else {
                                drawOutline(outline = outline, color = goalPerimeterSpec.staticBorderColor, style = outerStroke)
                            }
                        } else if (neonRimBrush != null) {
                            drawOutline(outline = outline, brush = neonRimBrush, style = outerStroke)
                        } else {
                            drawOutline(outline = outline, color = spec.borderColor, style = outerStroke)
                        }
                        drawOutline(outline = outline, brush = pearlBrush, style = pearlStroke)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(EDGE_HANDLE_CORE_WIDTH_DP.dp, coreHeight)
                    .clip(RoundedCornerShape(1.dp))
                    .drawBehind {
                        val coreRibbonBrush = if (goalModeActive) {
                            val goalBreath = goalBreathState.value
                            val amber = spec.coreBarColor.copy(alpha = (spec.coreBarColor.alpha * goalBreath).coerceIn(0.62f, 1f))
                            val crest = lerp(spec.coreBarColor, Color.White, if (night) 0.28f else 0.18f)
                                .copy(alpha = (0.90f * goalBreath).coerceIn(0.55f, 1f))
                            Brush.verticalGradient(
                                0.00f to crest,
                                0.40f to amber,
                                1.00f to amber,
                            )
                        } else if (neonSpec.enabled) {
                            val coreAlpha = if (active) 0.98f else if (night) 0.90f else 0.86f
                            Brush.verticalGradient(
                                0.00f to neonSpec.primaryColor.copy(alpha = coreAlpha),
                                0.50f to neonSpec.secondaryColor.copy(alpha = coreAlpha),
                                1.00f to neonSpec.tertiaryColor.copy(alpha = coreAlpha),
                            )
                        } else {
                            Brush.verticalGradient(listOf(spec.coreBarColor, spec.coreBarColor))
                        }
                        drawRect(brush = coreRibbonBrush)
                    }
            )
        }
    }
}

@Composable
private fun PaperEdgeHandleEar(
    left: Boolean,
    width: Dp,
    height: Dp,
    coreHeight: Dp,
    active: Boolean,
    hasPendingDraft: Boolean,
    goalModeActive: Boolean,
    night: Boolean,
    palette: String,
) {
    val spec = remember(night, palette, active, goalModeActive) {
        resolveEdgeHandleVisualSpec(
            night = night,
            palette = palette,
            paper = true,
            active = active,
            goalModeActive = goalModeActive,
        )
    }
    val beadSpec = remember(night, palette) {
        resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = true)
    }
    val earShape = remember(left, spec.cornerRadiusDp) {
        edgeHandleEarShape(left = left, cornerRadius = spec.cornerRadiusDp.dp)
    }
    val reduceMotion = LocalReduceMotion.current
    val goalPerimeterSpec = remember(night) {
        resolveEdgeHandleGoalPerimeterSpec(paper = true, night = night)
    }
    val staticPerimeterDeg = remember { mutableFloatStateOf(EDGE_HANDLE_GOAL_FLOW_STATIC_DEG) }
    val paperGoalDegState: State<Float> = if (goalModeActive && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "paperEdgeHandleGoalPerimeter")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = EDGE_HANDLE_GOAL_FLOW_DURATION_MS, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "paperEdgeHandleGoalPerimeterDeg",
        )
    } else {
        staticPerimeterDeg
    }
    val shadowLiftDp = if (active) 2.dp else 1.dp
    val shadowColor = if (active) {
        JournalPaper.shadowInk(night).copy(alpha = if (night) 0.72f else 0.24f)
    } else {
        JournalPaper.shadow(night)
    }
    Box(
        modifier = Modifier
            .size(width, height)
            .drawWithCache {
                val crownX = if (left) size.width - 0.5.dp.toPx() else 0.5.dp.toPx()
                val beadCenter = Offset(
                    x = crownX,
                    y = (size.height - EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP.dp.toPx())
                        .coerceAtLeast(14.dp.toPx()),
                )
                val beadRadius = (beadSpec.beadSizeDp / 2f).dp.toPx()
                val rimStroke = Stroke(width = 0.85.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    if (hasPendingDraft) {
                        // Botanical pine pending-draft dot anchored at bottom of tab
                        drawCircle(color = beadSpec.beadColor, radius = beadRadius, center = beadCenter)
                        drawCircle(color = beadSpec.rimColor, radius = beadRadius, center = beadCenter, style = rimStroke)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val liftPx = shadowLiftDp.toPx()
                    val shadowOffsetX = if (left) liftPx else -liftPx
                    drawRoundRect(
                        color = shadowColor,
                        topLeft = Offset(shadowOffsetX, liftPx),
                        size = size,
                        cornerRadius = CornerRadius(spec.cornerRadiusDp.dp.toPx()),
                    )
                }
                .clip(earShape)
                .background(spec.surfaceCore)
                .journalPaperGrain(night, stock = 0.55f)
                .drawBehind {
                    drawLine(
                        color = spec.borderHighlightColor,
                        start = Offset(0f, 0.5.dp.toPx()),
                        end = Offset(size.width, 0.5.dp.toPx()),
                        strokeWidth = 0.75.dp.toPx(),
                    )
                }
                .drawWithCache {
                    val outline = earShape.createOutline(size, layoutDirection, this)
                    val borderStroke = Stroke(width = (if (active) 1f else 0.85f).dp.toPx())
                    val goalStroke = Stroke(width = goalPerimeterSpec.strokeWidthDp.dp.toPx())
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    val paperGoalSweep = if (goalModeActive && !reduceMotion) {
                        Brush.sweepGradient(colors = goalPerimeterSpec.sweepColors, center = center)
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        if (goalModeActive) {
                            if (paperGoalSweep != null) {
                                // Flowing vermilion perimeter ink stroke (zero neon halo)
                                drawOutline(outline = outline, color = spec.borderColor.copy(alpha = 0.45f), style = borderStroke)
                                withTransform({ rotate(degrees = paperGoalDegState.value, pivot = center) }) {
                                    drawOutline(outline = outline, brush = paperGoalSweep, style = goalStroke)
                                }
                            } else {
                                drawOutline(outline = outline, color = goalPerimeterSpec.staticBorderColor, style = goalStroke)
                            }
                        } else {
                            drawOutline(outline = outline, color = spec.borderColor, style = borderStroke)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(EDGE_HANDLE_CORE_WIDTH_DP.dp, coreHeight)
                    .clip(RoundedCornerShape(1.dp))
                    .background(spec.coreBarColor)
            )
        }
    }
}

@Composable
internal fun SidebarHandle(
    modifier: Modifier, left: Boolean, open: Boolean, label: String, material: SidebarMaterial,
    widthPx: Float, trackPx: Float, screenPx: Float, height: Float, progress: Float,
    stop: () -> Unit, pull: (Float) -> Unit, settle: (Boolean) -> Unit,
    move: (Boolean, Float) -> Unit, persist: () -> Unit
) {
    val latest by rememberUpdatedState(HandlePosition(left, open, height, progress))
    val onStop by rememberUpdatedState(stop)
    val onPull by rememberUpdatedState(pull)
    val onSettle by rememberUpdatedState(settle)
    val onMove by rememberUpdatedState(move)
    val onPersist by rememberUpdatedState(persist)
    val haptics = LocalHapticFeedback.current
    val name = stringResource(if (open) R.string.chat_handle_collapse_label else R.string.chat_handle_open_label, label)
    val actionSwitchSide = stringResource(R.string.chat_handle_action_switch_side)
    val actionMoveUp = stringResource(R.string.chat_handle_action_move_up)
    val actionMoveDown = stringResource(R.string.chat_handle_action_move_down)
    Box(modifier.size(EDGE_HANDLE_HIT_WIDTH_DP.dp, EDGE_HANDLE_HIT_HEIGHT_DP.dp).semantics {
        role = Role.Button; contentDescription = name
        onClick { onSettle(!open); true }
        customActions = listOf(
            CustomAccessibilityAction(actionSwitchSide) { onMove(!left, height); onPersist(); true },
            CustomAccessibilityAction(actionMoveUp) { onMove(left, (height - .1f).coerceAtLeast(0f)); onPersist(); true },
            CustomAccessibilityAction(actionMoveDown) { onMove(left, (height + .1f).coerceAtMost(1f)); onPersist(); true }
        )
    }.siblingSharedPointerInput(widthPx, trackPx, screenPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = latest
            val dir = if (start.left) 1f else -1f
            var delta = Offset.Zero
            var portion = start.progress
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, Offset.Zero)
            onStop()
            val first = withTimeoutOrNull(EDGE_ARC_LONG_PRESS_MS) {
                var change: PointerInputChange
                do {
                    change = awaitPointerEvent().changes.first { it.id == down.id }
                    delta += change.positionChange()
                } while (change.pressed && delta.getDistance() < viewConfiguration.touchSlop)
                change
            }
            if (first != null && !first.pressed) {
                if (!first.isConsumed) {
                    first.consume()
                    onSettle(!start.open)
                } else {
                    onSettle(start.open)
                }
                return@awaitEachGesture
            }
            val moving = first == null
            if (!moving && abs(delta.y) > abs(delta.x)) {
                onSettle(start.open)
                return@awaitEachGesture
            }
            if (moving) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            val origin = if (start.left) widthPx * start.progress + 24.dp.toPx() else screenPx - widthPx * start.progress - 24.dp.toPx()
            var change = first
            try {
                while (true) {
                    val c = change ?: awaitPointerEvent().changes.first { it.id == down.id }.also { delta += it.positionChange() }
                    if (c.isConsumed) { onMove(start.left, start.height); onSettle(start.open); break }
                    c.consume()
                    if (moving) {
                        val crossed = (origin < screenPx / 2) != (origin + delta.x < screenPx / 2)
                        onMove(if (crossed) !start.left else start.left, (start.height + delta.y / trackPx.coerceAtLeast(1f)).coerceIn(0f, 1f))
                    } else {
                        portion = sidebarDragProgress(start.progress, delta.x, widthPx, start.left)
                        tracker.addPosition(c.uptimeMillis, delta); onPull(portion)
                    }
                    if (!c.pressed) {
                        if (moving) { onPersist(); onSettle(start.open) }
                        else onSettle(settleSidebar(start.open, portion, dir * tracker.calculateVelocity().x / density))
                        break
                    }
                    change = null
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                onMove(start.left, start.height); onSettle(start.open); throw cancel
            }
        }
    }, contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd) {
        EdgeHandleEarTab(
            left = left,
            width = EDGE_HANDLE_VISUAL_WIDTH_DP.dp,
            height = EDGE_HANDLE_VISUAL_HEIGHT_DP.dp,
            coreHeight = EDGE_HANDLE_CORE_HEIGHT_DP.dp,
            active = false,
            material = material,
        )
    }
}
private data class HandlePosition(val left: Boolean, val open: Boolean, val height: Float, val progress: Float)
