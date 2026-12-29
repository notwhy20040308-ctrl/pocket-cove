package com.lumi.agentpocket

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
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
    override fun update(node: SiblingSharedPointerInputNode) { node.update(key1, key2, key3, block) }
    override fun InspectorInfo.inspectableProperties() { name = "siblingSharedPointerInput" }
    override fun equals(other: Any?): Boolean =
        this === other || (other is SiblingSharedPointerInputElement && key1 == other.key1 && key2 == other.key2 && key3 == other.key3)
    override fun hashCode(): Int = ((key1?.hashCode() ?: 0) * 31 + (key2?.hashCode() ?: 0)) * 31 + (key3?.hashCode() ?: 0)
}

private class SiblingSharedPointerInputNode(
    private var key1: Any?,
    private var key2: Any?,
    private var key3: Any?,
    private var block: suspend PointerInputScope.() -> Unit,
) : DelegatingNode(), PointerInputModifierNode {
    private val delegate = delegate(SuspendingPointerInputModifierNode { block() })

    override fun sharePointerInputWithSiblings(): Boolean = true

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        delegate.onPointerEvent(pointerEvent, pass, bounds)
    }

    override fun onCancelPointerInput() {
        delegate.onCancelPointerInput()
    }

    fun update(newKey1: Any?, newKey2: Any?, newKey3: Any?, newBlock: suspend PointerInputScope.() -> Unit) {
        val keysChanged = key1 != newKey1 || key2 != newKey2 || key3 != newKey3
        key1 = newKey1; key2 = newKey2; key3 = newKey3; block = newBlock
        if (keysChanged) delegate.resetPointerInputHandler()
    }
}

/**
 * Orthogonal single-axis P14 edge handle (P-1JK):
 * - Tap in tight `36.dp × 76.dp` core: toggles anchored non-modal Quick Capture note.
 * - Vertical Slide (`|dy| >= 12dp` and `|dy| > inwardDx`): instant same-side vertical height drag.
 * - Inward Horizontal Pull (`inwardDx >= 14dp`) or Stationary Hold (`>= 115ms`): locked Pull/Hold-to-Hub loop.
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
    scheduledTaskSummary: ScheduleCountSummary = ScheduleCountSummary.EMPTY,
    hitWidthDp: Float = EDGE_HANDLE_HIT_WIDTH_DP,
    onQuickCapture: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenGoalInspector: (() -> Unit)? = null,
    onOpenScheduledTasks: (() -> Unit)? = null,
    onOpenDocs: (() -> Unit)? = null,
    onOverlayChange: (EdgeArcOverlayState) -> Unit,
    onMove: (Boolean, Float) -> Unit,
    onPersist: (SidebarPosition) -> Unit,
) {
    val latestPosition by rememberUpdatedState(SidebarPosition(left, height))
    val latestOrigin by rememberUpdatedState(Offset(tabXPx, handleTopPx))
    val latestBounds by rememberUpdatedState(EdgeArcViewportBounds(viewportWidthPx, safeTopPx, safeBottomPx, trackTopPx, trackTravelPx))
    val latestHitWidthDp by rememberUpdatedState(hitWidthDp)
    val latestGoalModeActive by rememberUpdatedState(goalModeActive)
    val latestScheduledTaskSummary by rememberUpdatedState(scheduledTaskSummary)
    val quickCaptureCb by rememberUpdatedState(onQuickCapture)
    val openHubCb by rememberUpdatedState(onOpenHub)
    val openGoalInspectorCb by rememberUpdatedState(onOpenGoalInspector)
    val openScheduledTasksCb by rememberUpdatedState(onOpenScheduledTasks)
    val openDocsCb by rememberUpdatedState(onOpenDocs)
    val overlayCb by rememberUpdatedState(onOverlayChange)
    val moveCb by rememberUpdatedState(onMove)
    val persistCb by rememberUpdatedState(onPersist)
    val haptics = LocalHapticFeedback.current
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val earActive = pressing || overlayActive
    val motion = rememberEdgeArcHandleMotion(pressing = pressing, overlayActive = overlayActive, earActive = earActive)

    Box(
        modifier = modifier
            .size(hitWidthDp.dp, EDGE_HANDLE_HIT_HEIGHT_DP.dp)
            .onGloballyPositioned { handleCoords = it }
            .edgeArcHandleSemantics(
                hasPendingDraft = hasPendingDraft,
                goalModeActive = goalModeActive,
                scheduledTaskSummary = scheduledTaskSummary,
                latestPosition = { latestPosition },
                onQuickCapture = { quickCaptureCb() },
                onOpenGoalInspector = openGoalInspectorCb,
                onOpenScheduledTasks = openScheduledTasksCb,
                onOpenDocs = openDocsCb,
                onOpenHub = { openHubCb() },
                onMove = { side, h -> moveCb(side, h) },
                onPersist = { persistCb(it) },
            )
            .siblingSharedPointerInput(viewportWidthPx > 0f, Unit, Unit) {
                var transitionSeq = 0L
                fun toViewport(local: Offset): Offset {
                    val coords = handleCoords
                    return if (coords != null && coords.isAttached) coords.positionInParent() + local else latestOrigin + local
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

                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

                    val preSignal = try {
                        pollEdgeArcPreLongPress(
                            timeoutMs = (EDGE_ARC_LONG_PRESS_MS - EDGE_ARC_PRESS_VISUAL_DELAY_MS).coerceAtLeast(1L),
                            pointerId = down.id,
                            startLeft = startPos.left,
                            downViewport = downViewport,
                            safeDensity = safeDensity,
                            toViewport = ::toViewport,
                            onLatestViewport = { latestViewport = it },
                            isInTapCore = {
                                isWithinEdgeHandleTapCore(down.position.x, down.position.y, startPos.left, hitWidthPx, hitHeightPx, safeDensity)
                            },
                            shouldCancelOnConsumed = { d, slop, consumed -> shouldCancelPreLongPressOnConsumed(d, slop, consumed) },
                        )
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        overlayCb(EdgeArcOverlayState(exitReason = EdgeArcExitReason.CANCELLED, transitionSeq = ++transitionSeq))
                        throw cancel
                    }

                    val preResult = preSignal?.let { PreLongPressOutcome.entries[it.ordinal] }
                    when (preResult) {
                        PreLongPressOutcome.Tap -> {
                            overlayCb(EdgeArcOverlayState(exitReason = EdgeArcExitReason.CANCELLED, transitionSeq = ++transitionSeq))
                            quickCaptureCb()
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.SilentIgnore, PreLongPressOutcome.Cancelled -> {
                            overlayCb(EdgeArcOverlayState(exitReason = EdgeArcExitReason.CANCELLED, transitionSeq = ++transitionSeq))
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.VerticalSlide -> {
                            runSameSideVerticalHeightDrag(
                                pointerId = down.id, startPos = startPos, downViewport = downViewport,
                                initialLatestViewport = latestViewport, anchorY = anchorY, hitHeightPx = hitHeightPx,
                                toViewport = ::toViewport, latestBounds = { latestBounds }, haptics = haptics,
                                onMove = moveCb, onPersist = persistCb,
                                onOverlayChange = { state -> overlayCb(state.copy(transitionSeq = ++transitionSeq)) },
                            )
                            return@awaitEachGesture
                        }
                        PreLongPressOutcome.InwardPullHub, null -> Unit
                    }

                    val fromStationaryHold = preResult == null
                    val rawDualEntries = openGoalInspectorCb != null
                    val activeGoalMode = latestGoalModeActive
                    val currentScheduledSummary = latestScheduledTaskSummary
                    val rawScheduledAvailable = rawDualEntries && currentScheduledSummary.hasAny && openScheduledTasksCb != null
                    val rawDocsAvailable = rawDualEntries && openDocsCb != null
                    val boundsSnapshot = latestBounds
                    val effectiveSlots = resolveEffectiveEdgeArcSlots(
                        dualEntriesAvailable = rawDualEntries,
                        scheduledTasksAvailable = rawScheduledAvailable,
                        docsAvailable = rawDocsAvailable,
                        leftSide = startPos.left,
                        anchorY = anchorY,
                        viewportWidth = boundsSnapshot.viewportWidthPx,
                        safeTop = boundsSnapshot.safeTopPx,
                        safeBottom = boundsSnapshot.safeBottomPx,
                        density = safeDensity,
                    )
                    val dualEntries = effectiveSlots.size >= 2
                    val scheduledAvailable = EdgeArcDualTarget.VIEW_SCHEDULED_TASKS in effectiveSlots
                    val docsAvailable = EdgeArcDualTarget.VIEW_DOCS in effectiveSlots
                    val holdVerticalCancelDp = resolveEdgeHoldVerticalCancelDp(effectiveSlots.size)
                    val effectiveScheduledSummary = if (scheduledAvailable) currentScheduledSummary else ScheduleCountSummary.EMPTY
                    val effectiveGoalCallback = if (dualEntries) openGoalInspectorCb else null
                    val effectiveScheduledCallback = if (scheduledAvailable) openScheduledTasksCb else null
                    val effectiveDocsCallback = if (docsAvailable) openDocsCb else null
                    val initialDelta = latestViewport - downViewport
                    val initialInwardDp = (if (startPos.left) initialDelta.x else -initialDelta.x) / safeDensity
                    val initialDyDp = initialDelta.y / safeDensity
                    val initialPullState = resolveEdgeHoldPullToHubState(
                        inwardDxDp = initialInwardDp,
                        absDyDp = abs(initialDyDp),
                        previouslyArmed = fromStationaryHold,
                        startedFromHold = fromStationaryHold,
                        verticalCancelDp = holdVerticalCancelDp,
                    )
                    val initialSelectedTarget = classifyEdgeArcDualTarget(
                        goalModeActive = activeGoalMode,
                        armed = initialPullState.armed,
                        dyDp = initialDyDp,
                        previouslySelected = EdgeArcDualTarget.NONE,
                        dualEntriesAvailable = dualEntries,
                        scheduledTasksAvailable = scheduledAvailable,
                        docsAvailable = docsAvailable,
                    )
                    if (fromStationaryHold) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    else if (initialPullState.armed) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                    runEdgeArcHoldPullLoop(
                        pointerId = down.id, startPos = startPos, downViewport = downViewport, anchorY = anchorY,
                        safeDensity = safeDensity, fromStationaryHold = fromStationaryHold, dualEntries = dualEntries,
                        activeGoalMode = activeGoalMode, scheduledTaskSummary = effectiveScheduledSummary,
                        holdVerticalCancelDp = holdVerticalCancelDp,
                        initialPullState = initialPullState, initialSelectedDualTarget = initialSelectedTarget,
                        toViewport = ::toViewport, haptics = haptics, onOpenHub = openHubCb,
                        onOpenGoalInspector = effectiveGoalCallback, onOpenScheduledTasks = effectiveScheduledCallback,
                        onOpenDocs = effectiveDocsCallback,
                        onOverlayChange = overlayCb,
                        nextTransitionSeq = { ++transitionSeq },
                    )
                }
            },
        contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                transformOrigin = TransformOrigin(if (left) 0f else 1f, 0.5f)
                scaleX = motion.tensionScaleX
                scaleY = motion.tensionScaleY
            },
        ) {
            EdgeHandleEarTab(
                params = EdgeHandleEarParams(
                    left = left, width = motion.earWidth, height = motion.earHeight, coreHeight = motion.coreHeight,
                    active = earActive, hasPendingDraft = hasPendingDraft, goalModeActive = goalModeActive,
                    hasActiveScheduledTasks = scheduledTaskSummary.hasActive,
                    night = material.night, palette = material.palette,
                ),
                paper = material.paper,
            )
        }
    }
}

private enum class PreLongPressOutcome { Tap, SilentIgnore, InwardPullHub, VerticalSlide, Cancelled }

/**
 * Same-side vertical height adjustment drag loop (P-1JF):
 * Strictly locks `left = startPos.left` regardless of horizontal finger drift and persists
 * `SidebarPosition(startPos.left, liveHeight)` on release.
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
    haptics: HapticFeedback,
    onMove: (Boolean, Float) -> Unit,
    onPersist: (SidebarPosition) -> Unit,
    onOverlayChange: (EdgeArcOverlayState) -> Unit,
) {
    val grabOffsetY = downViewport.y - anchorY
    var livePos = startPos
    fun applyPointer(pointerViewport: Offset) {
        val boundsNow = latestBounds()
        livePos = resolveSameSideVerticalHandlePosition(
            startLeft = startPos.left, pointerY = pointerViewport.y - grabOffsetY,
            trackTop = boundsNow.trackTopPx, trackTravel = boundsNow.trackTravelPx, handleHitHeight = hitHeightPx,
        )
        onMove(startPos.left, livePos.height)
        val liveAnchorY = boundsNow.trackTopPx + boundsNow.trackTravelPx * livePos.height + hitHeightPx / 2f
        onOverlayChange(EdgeArcOverlayState(active = false, leftSide = startPos.left, anchorY = liveAnchorY, verticalSliding = true))
    }

    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    applyPointer(initialLatestViewport)
    awaitVerticalHandleDragLoop(
        pointerId = pointerId,
        toViewport = toViewport,
        onMovePointer = ::applyPointer,
        onRelease = {
            onPersist(SidebarPosition(left = startPos.left, height = livePos.height))
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onOverlayChange(EdgeArcOverlayState(exitReason = EdgeArcExitReason.TRIGGERED))
        },
        onCancel = {
            onPersist(SidebarPosition(left = startPos.left, height = livePos.height))
            onOverlayChange(EdgeArcOverlayState(exitReason = EdgeArcExitReason.CANCELLED))
        },
    )
}

private data class EdgeArcViewportBounds(
    val viewportWidthPx: Float,
    val safeTopPx: Float,
    val safeBottomPx: Float,
    val trackTopPx: Float,
    val trackTravelPx: Float,
)

@Composable
private fun EdgeHandleEarTab(params: EdgeHandleEarParams, paper: Boolean) {
    if (paper) PaperEdgeHandleEar(params) else LiquidGlassEdgeHandleEar(params)
}

@Composable
private fun LiquidGlassEdgeHandleEar(params: EdgeHandleEarParams) {
    val active = params.active
    val spec = remember(params.night, params.palette, active, params.goalModeActive) {
        resolveEdgeHandleVisualSpec(params.night, params.palette, paper = false, active = active, goalModeActive = params.goalModeActive)
    }
    val reduceMotion = LocalReduceMotion.current
    val neonPhase = rememberEdgeNeonFlowPhase(
        enabled = active,
        visible = active && params.width > 0.dp && params.height > 0.dp,
        glassEnabled = true,
    )
    val neonSpec = remember(params.night, params.palette, neonPhase, reduceMotion) {
        resolveEdgeNeonSpectrumSpec(params.night, paper = false, palette = params.palette, phase = neonPhase, reduceMotion = reduceMotion)
    }
    val neonRimBrush = remember(params.goalModeActive, neonSpec, active, params.night) {
        buildLiquidGlassNeonRimBrush(params.goalModeActive, neonSpec, active, params.night)
    }
    val coreRibbonBrush = remember(spec, neonSpec, params.goalModeActive, active, params.night) {
        buildLiquidGlassCoreRibbonBrush(spec, neonSpec, params.goalModeActive, active, params.night)
    }
    LiquidGlassEdgeHandleEarBody(params, spec, neonSpec, neonRimBrush, coreRibbonBrush)
}

@Composable
private fun PaperEdgeHandleEar(params: EdgeHandleEarParams) {
    PaperEdgeHandleEarBody(params)
}

@Composable
internal fun SidebarHandle(
    modifier: Modifier, left: Boolean, open: Boolean, label: String, material: SidebarMaterial,
    widthPx: Float, trackPx: Float, screenPx: Float, height: Float, progress: Float,
    stop: () -> Unit, pull: (Float) -> Unit, settle: (Boolean) -> Unit,
    move: (Boolean, Float) -> Unit, persist: () -> Unit,
) {
    val latest by rememberUpdatedState(HandlePosition(left, open, height, progress))
    val onStop by rememberUpdatedState(stop)
    val onPull by rememberUpdatedState(pull)
    val onSettle by rememberUpdatedState(settle)
    val onMove by rememberUpdatedState(move)
    val onPersist by rememberUpdatedState(persist)
    val haptics = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .size(EDGE_HANDLE_HIT_WIDTH_DP.dp, EDGE_HANDLE_HIT_HEIGHT_DP.dp)
            .legacySidebarHandleSemantics(left, open, height, label, { onSettle(it) }, { s, h -> onMove(s, h) }, { onPersist() })
            .siblingSharedPointerInput(widthPx, trackPx, screenPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    runLegacySidebarHandleGesture(down, latest, widthPx, trackPx, screenPx, haptics, onStop, onPull, onSettle, onMove, onPersist)
                }
            },
        contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        EdgeHandleEarTab(
            params = EdgeHandleEarParams(
                left = left, width = EDGE_HANDLE_VISUAL_WIDTH_DP.dp, height = EDGE_HANDLE_VISUAL_HEIGHT_DP.dp,
                coreHeight = EDGE_HANDLE_CORE_HEIGHT_DP.dp, active = false, night = material.night, palette = material.palette,
            ),
            paper = material.paper,
        )
    }
}
