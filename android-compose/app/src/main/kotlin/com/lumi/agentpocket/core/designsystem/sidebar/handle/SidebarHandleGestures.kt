package com.lumi.agentpocket

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Immutable
internal data class EdgeHandleEarParams(
    val left: Boolean,
    val width: Dp,
    val height: Dp,
    val coreHeight: Dp,
    val active: Boolean,
    val hasPendingDraft: Boolean = false,
    val goalModeActive: Boolean = false,
    val hasActiveScheduledTasks: Boolean = false,
    val night: Boolean,
    val palette: String,
)

@Immutable
internal data class EdgeArcHandleMotion(
    val earWidth: Dp,
    val earHeight: Dp,
    val coreHeight: Dp,
    val tensionScaleX: Float,
    val tensionScaleY: Float,
)

@Composable
internal fun rememberEdgeArcHandleMotion(
    pressing: Boolean,
    overlayActive: Boolean,
    earActive: Boolean,
): EdgeArcHandleMotion {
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
    val tensionScaleX by animateFloatAsState(
        targetValue = if (pressing && !overlayActive) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 440f),
        label = "edgeHandleTensionX",
    )
    val tensionScaleY by animateFloatAsState(
        targetValue = if (pressing && !overlayActive) 1.05f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 440f),
        label = "edgeHandleTensionY",
    )
    return EdgeArcHandleMotion(earWidth, earHeight, coreHeight, tensionScaleX, tensionScaleY)
}

@Composable
internal fun Modifier.edgeArcHandleSemantics(
    hasPendingDraft: Boolean,
    goalModeActive: Boolean,
    scheduledTaskSummary: ScheduleCountSummary = ScheduleCountSummary.EMPTY,
    latestPosition: () -> SidebarPosition,
    onQuickCapture: () -> Unit,
    onOpenGoalInspector: (() -> Unit)?,
    onOpenScheduledTasks: (() -> Unit)? = null,
    onOpenDocs: (() -> Unit)? = null,
    onOpenHub: () -> Unit,
    onMove: (Boolean, Float) -> Unit,
    onPersist: (SidebarPosition) -> Unit,
): Modifier {
    val baseQuickIdeaDesc = stringResource(
        if (hasPendingDraft) R.string.chat_handle_quick_idea_desc_draft else R.string.chat_handle_quick_idea_desc
    )
    val goalModeDescSuffix = if (goalModeActive) stringResource(R.string.chat_handle_goal_mode_suffix) else ""
    val scheduledDescSuffix = if (scheduledTaskSummary.hasAny) {
        scheduledTaskSummary.localizedText(scheduledTaskSummary.handleSuffixRes())
    } else ""
    val quickIdeaDesc = baseQuickIdeaDesc + goalModeDescSuffix + scheduledDescSuffix
    val actionCapture = stringResource(R.string.chat_handle_action_capture)
    val actionViewGoal = stringResource(R.string.goal_edge_arc_view_goal)
    val actionScheduledTasks = stringResource(R.string.session_tasks_edge_arc_action)
    val actionViewDocs = stringResource(R.string.docs_edge_arc_action)
    val actionHub = stringResource(R.string.chat_handle_action_hub)
    val actionSwitchSide = stringResource(R.string.chat_handle_action_switch_side)
    val actionMoveUp = stringResource(R.string.chat_handle_action_move_up)
    val actionMoveDown = stringResource(R.string.chat_handle_action_move_down)

    return this.semantics {
        role = Role.Button
        contentDescription = quickIdeaDesc
        onClick { onQuickCapture(); true }
        customActions = buildList {
            add(CustomAccessibilityAction(actionCapture) { onQuickCapture(); true })
            if (onOpenGoalInspector != null) {
                add(CustomAccessibilityAction(actionViewGoal) { onOpenGoalInspector.invoke(); true })
            }
            if (scheduledTaskSummary.hasAny && onOpenScheduledTasks != null) {
                add(CustomAccessibilityAction(actionScheduledTasks) { onOpenScheduledTasks.invoke(); true })
            }
            if (onOpenDocs != null) {
                add(CustomAccessibilityAction(actionViewDocs) { onOpenDocs.invoke(); true })
            }
            add(CustomAccessibilityAction(actionHub) { onOpenHub(); true })
            add(CustomAccessibilityAction(actionSwitchSide) {
                val pos = latestPosition()
                val next = SidebarPosition(!pos.left, pos.height)
                onMove(next.left, next.height); onPersist(next); true
            })
            add(CustomAccessibilityAction(actionMoveUp) {
                val pos = latestPosition()
                val next = SidebarPosition(pos.left, (pos.height - 0.1f).coerceAtLeast(0f))
                onMove(next.left, next.height); onPersist(next); true
            })
            add(CustomAccessibilityAction(actionMoveDown) {
                val pos = latestPosition()
                val next = SidebarPosition(pos.left, (pos.height + 0.1f).coerceAtMost(1f))
                onMove(next.left, next.height); onPersist(next); true
            })
        }
    }
}

@Composable
internal fun Modifier.legacySidebarHandleSemantics(
    left: Boolean,
    open: Boolean,
    height: Float,
    label: String,
    onSettle: (Boolean) -> Unit,
    onMove: (Boolean, Float) -> Unit,
    onPersist: () -> Unit,
): Modifier {
    val name = stringResource(if (open) R.string.chat_handle_collapse_label else R.string.chat_handle_open_label, label)
    val actionSwitchSide = stringResource(R.string.chat_handle_action_switch_side)
    val actionMoveUp = stringResource(R.string.chat_handle_action_move_up)
    val actionMoveDown = stringResource(R.string.chat_handle_action_move_down)

    return this.semantics {
        role = Role.Button
        contentDescription = name
        onClick { onSettle(!open); true }
        customActions = listOf(
            CustomAccessibilityAction(actionSwitchSide) { onMove(!left, height); onPersist(); true },
            CustomAccessibilityAction(actionMoveUp) { onMove(left, (height - .1f).coerceAtLeast(0f)); onPersist(); true },
            CustomAccessibilityAction(actionMoveDown) { onMove(left, (height + .1f).coerceAtMost(1f)); onPersist(); true },
        )
    }
}

internal enum class EdgeArcPreLongPressSignal { Tap, SilentIgnore, InwardPullHub, VerticalSlide, Cancelled }

internal suspend fun AwaitPointerEventScope.pollEdgeArcPreLongPress(
    timeoutMs: Long,
    pointerId: PointerId,
    startLeft: Boolean,
    downViewport: Offset,
    safeDensity: Float,
    toViewport: (Offset) -> Offset,
    onLatestViewport: (Offset) -> Unit,
    isInTapCore: () -> Boolean,
    shouldCancelOnConsumed: (distancePx: Float, touchSlop: Float, isConsumed: Boolean) -> Boolean,
): EdgeArcPreLongPressSignal? = withTimeoutOrNull(timeoutMs) {
    while (true) {
        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == pointerId }
            ?: return@withTimeoutOrNull EdgeArcPreLongPressSignal.Cancelled
        val latest = toViewport(change.position)
        onLatestViewport(latest)
        val delta = latest - downViewport
        val distancePx = delta.getDistance()
        if (!change.pressed) {
            if (!change.isConsumed && distancePx < viewConfiguration.touchSlop) {
                return@withTimeoutOrNull if (isInTapCore()) {
                    change.consume()
                    EdgeArcPreLongPressSignal.Tap
                } else {
                    EdgeArcPreLongPressSignal.SilentIgnore
                }
            }
            return@withTimeoutOrNull EdgeArcPreLongPressSignal.Cancelled
        }
        // Only cancel when an underlying layer actually took over a drag past touchSlop;
        // keep stationary finger presses alive until EDGE_ARC_LONG_PRESS_MS completes.
        if (shouldCancelOnConsumed(distancePx, viewConfiguration.touchSlop, change.isConsumed)) {
            return@withTimeoutOrNull EdgeArcPreLongPressSignal.Cancelled
        }
        when (classifyEdgeHandlePreMenuDrag(startLeft, delta.x, delta.y, safeDensity)) {
            EdgeHandlePreMenuGesture.INWARD_PULL_HUB -> {
                change.consume()
                return@withTimeoutOrNull EdgeArcPreLongPressSignal.InwardPullHub
            }
            EdgeHandlePreMenuGesture.VERTICAL_SLIDE -> {
                change.consume()
                return@withTimeoutOrNull EdgeArcPreLongPressSignal.VerticalSlide
            }
            EdgeHandlePreMenuGesture.PENDING -> Unit
        }
    }
    @Suppress("UNREACHABLE_CODE")
    EdgeArcPreLongPressSignal.Cancelled
}

internal suspend fun AwaitPointerEventScope.awaitVerticalHandleDragLoop(
    pointerId: PointerId,
    toViewport: (Offset) -> Offset,
    onMovePointer: (Offset) -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
) {
    var exitEmitted = false
    try {
        while (true) {
            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == pointerId } ?: break
            c.consume()
            val pointerViewport = toViewport(c.position)
            if (c.pressed) {
                onMovePointer(pointerViewport)
            } else {
                exitEmitted = true
                onRelease()
                break
            }
        }
    } finally {
        if (!exitEmitted) onCancel()
    }
}

/**
 * Locked Pull-to-Hub / Hold-to-Hub / Dual Goal-Hub pointer loop (P-1JK):
 * Stays single-axis locked until pointer release or cancellation, emitting overlay transitions
 * and firing either `onOpenGoalInspector` or `onOpenHub` when armed at release.
 */
internal suspend fun AwaitPointerEventScope.runEdgeArcHoldPullLoop(
    pointerId: PointerId,
    startPos: SidebarPosition,
    downViewport: Offset,
    anchorY: Float,
    safeDensity: Float,
    fromStationaryHold: Boolean,
    dualEntries: Boolean,
    activeGoalMode: Boolean,
    scheduledTaskSummary: ScheduleCountSummary = ScheduleCountSummary.EMPTY,
    holdVerticalCancelDp: Float,
    initialPullState: EdgeInwardPullToHubState,
    initialSelectedDualTarget: EdgeArcDualTarget,
    toViewport: (Offset) -> Offset,
    haptics: HapticFeedback,
    onOpenHub: () -> Unit,
    onOpenGoalInspector: (() -> Unit)?,
    onOpenScheduledTasks: (() -> Unit)? = null,
    onOpenDocs: (() -> Unit)? = null,
    onOverlayChange: (EdgeArcOverlayState) -> Unit,
    nextTransitionSeq: () -> Long,
) {
    val scheduledAvailable = dualEntries && scheduledTaskSummary.hasAny && onOpenScheduledTasks != null
    val docsAvailable = dualEntries && onOpenDocs != null
    val overlayScheduledSummary = if (scheduledAvailable) scheduledTaskSummary else ScheduleCountSummary.EMPTY
    var pullState = initialPullState
    var selectedDualTarget = initialSelectedDualTarget
    var exitEmitted = false
    try {
        onOverlayChange(
            EdgeArcOverlayState(
                active = true,
                leftSide = startPos.left,
                anchorY = anchorY,
                pullProgress = pullState.progress,
                pullArmed = pullState.armed,
                pressing = false,
                pressStartedAtMs = 0L,
                transitionSeq = nextTransitionSeq(),
                dualEntriesAvailable = dualEntries,
                goalModeActive = activeGoalMode,
                scheduledTaskSummary = overlayScheduledSummary,
                docsAvailable = docsAvailable,
                selectedDualTarget = selectedDualTarget,
            )
        )

        while (true) {
            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == pointerId } ?: break
            c.consume()
            val delta = toViewport(c.position) - downViewport

            if (!c.pressed) {
                exitEmitted = true
                if (pullState.armed) {
                    onOverlayChange(
                        EdgeArcOverlayState(
                            exitReason = EdgeArcExitReason.OPENED_PANEL,
                            transitionSeq = nextTransitionSeq(),
                            dualEntriesAvailable = dualEntries,
                            goalModeActive = activeGoalMode,
                            scheduledTaskSummary = overlayScheduledSummary,
                            docsAvailable = docsAvailable,
                            selectedDualTarget = selectedDualTarget,
                        )
                    )
                    when {
                        dualEntries && selectedDualTarget == EdgeArcDualTarget.VIEW_GOAL -> onOpenGoalInspector?.invoke()
                        scheduledAvailable && selectedDualTarget == EdgeArcDualTarget.VIEW_SCHEDULED_TASKS -> onOpenScheduledTasks.invoke()
                        docsAvailable && selectedDualTarget == EdgeArcDualTarget.VIEW_DOCS -> onOpenDocs.invoke()
                        else -> onOpenHub()
                    }
                } else {
                    onOverlayChange(
                        EdgeArcOverlayState(
                            exitReason = EdgeArcExitReason.CANCELLED,
                            transitionSeq = nextTransitionSeq(),
                            dualEntriesAvailable = dualEntries,
                            goalModeActive = activeGoalMode,
                            scheduledTaskSummary = overlayScheduledSummary,
                            docsAvailable = docsAvailable,
                        )
                    )
                }
                break
            }

            // Strictly single-axis locked to the Pull-to-Hub / Goal-Tasks-Docs-Hub loop until release
            val inwardDxDp = (if (startPos.left) delta.x else -delta.x) / safeDensity
            val dyDp = delta.y / safeDensity
            val nextPull = resolveEdgeHoldPullToHubState(
                inwardDxDp = inwardDxDp,
                absDyDp = abs(dyDp),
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
                scheduledTasksAvailable = scheduledAvailable,
                docsAvailable = docsAvailable,
            )
            if ((!pullState.armed && nextPull.armed) ||
                (dualEntries && nextTarget != selectedDualTarget && nextTarget != EdgeArcDualTarget.NONE)
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            if (nextPull.armed != pullState.armed ||
                nextTarget != selectedDualTarget ||
                abs(nextPull.progress - pullState.progress) >= 0.01f
            ) {
                pullState = nextPull
                selectedDualTarget = nextTarget
                onOverlayChange(
                    EdgeArcOverlayState(
                        active = true,
                        leftSide = startPos.left,
                        anchorY = anchorY,
                        pullProgress = pullState.progress,
                        pullArmed = pullState.armed,
                        pressing = false,
                        transitionSeq = nextTransitionSeq(),
                        dualEntriesAvailable = dualEntries,
                        goalModeActive = activeGoalMode,
                        scheduledTaskSummary = overlayScheduledSummary,
                        docsAvailable = docsAvailable,
                        selectedDualTarget = selectedDualTarget,
                    )
                )
            }
        }
    } finally {
        if (!exitEmitted) {
            onOverlayChange(EdgeArcOverlayState(exitReason = EdgeArcExitReason.CANCELLED, transitionSeq = nextTransitionSeq()))
        }
    }
}

internal data class HandlePosition(val left: Boolean, val open: Boolean, val height: Float, val progress: Float)

internal suspend fun AwaitPointerEventScope.runLegacySidebarHandleGesture(
    down: PointerInputChange,
    start: HandlePosition,
    widthPx: Float,
    trackPx: Float,
    screenPx: Float,
    haptics: HapticFeedback,
    onStop: () -> Unit,
    onPull: (Float) -> Unit,
    onSettle: (Boolean) -> Unit,
    onMove: (Boolean, Float) -> Unit,
    onPersist: () -> Unit,
) {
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
        if (!first.isConsumed) { first.consume(); onSettle(!start.open) } else onSettle(start.open)
        return
    }
    val moving = first == null
    if (!moving && abs(delta.y) > abs(delta.x)) { onSettle(start.open); return }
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
