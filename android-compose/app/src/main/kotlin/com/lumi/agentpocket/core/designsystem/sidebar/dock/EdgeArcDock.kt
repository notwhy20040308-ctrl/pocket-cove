@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import com.lumi.agentpocket.R
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Continuous spatial optical overlay for the orthogonal single-axis P14 edge handle (P-1JK):
 * - Single unified composable tree across `pressing` -> `active` (Pull-to-Hub / Hold-to-Hub single pill) /
 *   `verticalSliding` (same-side height rail) -> `160ms` smooth exit.
 * - Pull-to-Hub / Stationary-Hold places a single unmistakable 「进中枢」 capsule pill cleanly outside
 *   the thumb shadow (`88dp` resting preview -> `126dp` armed, clamped inside viewport safe bounds):
 *   - Subtle asymmetric edge spotlight dimming (respecting `LocalReduceMotion`).
 *   - Prismatic / 6.8s calm flowing neon Edge Caustic Bar + Elliptical Soft Wash (Liquid Glass) or
 *     warm seal-ink wash (Paper Journal, strictly 0 [GlassProbe] hits).
 *   - Horizontal inward pull arms at `52dp` / disarms below `38dp`; stationary long-press (`115ms`)
 *     starts immediately armed (`126dp`, `1.08f` scale) and disarms on outward (`<= -10dp`) or
 *     vertical (`>= 56dp`) cancel.
 * - Same-side vertical height sliding renders a subtle flush-edge vertical track rail & handle glow
 *   without dimming or blurring chat text.
 */
@Composable
internal fun EdgeArcDockOverlay(
    state: EdgeArcOverlayState,
    viewportWidthPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    night: Boolean,
    palette: String,
    paper: Boolean,
) {
    // The destination owns the release frame. Disposing this subtree also cancels
    // the pill animations; an ordinary cancellation still plays its exit.
    if (viewportWidthPx <= 0f || state.stage == EdgeArcStage.PANEL_HANDOFF) return

    var snapshot by remember { mutableStateOf<EdgeArcOverlayState?>(null) }
    var exiting by remember { mutableStateOf(false) }
    var exitReason by remember { mutableStateOf(EdgeArcExitReason.NONE) }

    val reduceMotion = LocalReduceMotion.current
    val exitProgress = remember { Animatable(0f) }
    val chargeProgress = remember { Animatable(0f) }
    val pillEmerge = remember { Animatable(0f) }

    if (state.isEngaged) SideEffect { snapshot = state }
    // Drag samples update placement, but a change of target must not cancel the
    // spring that is still bringing the two choices into view.
    LaunchedEffect(state.pressing, state.active, state.verticalSliding, state.pressStartedAtMs, reduceMotion) {
        if (state.isEngaged) {
            exiting = false
            exitReason = EdgeArcExitReason.NONE
            exitProgress.snapTo(1f)

            if (state.pressing && !state.active && !state.verticalSliding) {
                chargeProgress.snapTo(if (reduceMotion) 1f else 0f)
                pillEmerge.snapTo(0f)
                if (!reduceMotion) {
                    chargeProgress.animateTo(
                        1f,
                        tween((EDGE_ARC_LONG_PRESS_MS - EDGE_ARC_PRESS_VISUAL_DELAY_MS).toInt().coerceAtLeast(1),
                            easing = FastOutSlowInEasing),
                    )
                }
            } else if (state.active) {
                chargeProgress.snapTo(1f)
                if (reduceMotion) {
                    pillEmerge.snapTo(1f)
                } else {
                    pillEmerge.snapTo(0f)
                    pillEmerge.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 460f))
                }
            } else if (state.verticalSliding) {
                if (reduceMotion) pillEmerge.snapTo(0f)
                else pillEmerge.animateTo(0f, tween(durationMillis = 100, easing = FastOutSlowInEasing))
            }
        } else if (snapshot != null && !exiting) {
            exiting = true
            exitReason = if (state.exitReason != EdgeArcExitReason.NONE) {
                state.exitReason
            } else {
                EdgeArcExitReason.CANCELLED
            }
            exitProgress.snapTo(1f)
            exitProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = if (reduceMotion) 80 else EDGE_ARC_EXIT_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
            snapshot = null
            exiting = false
            exitReason = EdgeArcExitReason.NONE
            chargeProgress.snapTo(0f)
            pillEmerge.snapTo(0f)
        }
    }

    val renderState = if (state.isEngaged) state else snapshot ?: return
    val currentExit = if (state.isEngaged) 1f else exitProgress.value.coerceIn(0f, 1f)
    if (!state.isEngaged && currentExit <= 0.001f) return

    val density = LocalDensity.current
    val causticSpec = remember(night, palette, paper) {
        resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = paper)
    }
    val trackSpec = remember(night, palette, paper) {
        resolveEdgeRepositionTrackVisualSpec(night = night, palette = palette, paper = paper)
    }
    val hasVisibleNeonSurface = currentExit > 0.001f &&
        (renderState.pressing || renderState.active || renderState.verticalSliding)
    val neonPhase = rememberEdgeNeonFlowPhase(
        enabled = state.isEngaged,
        visible = hasVisibleNeonSurface,
        glassEnabled = !paper,
    )
    val neonSpec = resolveEdgeNeonSpectrumSpec(
        night = night,
        paper = paper,
        palette = palette,
        phase = neonPhase,
        reduceMotion = reduceMotion,
    )

    val showCausticOptics = renderState.pressing || renderState.active
    val showStageScrim = renderState.active
    val targetStageIntensity = when {
        renderState.active -> (0.46f + 0.54f * renderState.pullProgress.coerceIn(0f, 1f)) * currentExit
        else -> 0f
    }
    val smoothStageIntensity by animateFloatAsState(
        targetValue = if (showStageScrim) targetStageIntensity else 0f,
        animationSpec = if (reduceMotion) tween(durationMillis = 70, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.84f, stiffness = 460f),
        label = "edgePullStageIntensity",
    )
    val stageVisual = remember(night, paper, smoothStageIntensity, reduceMotion) {
        resolveEdgeArcStageVisualSpec(night = night, paper = paper, progress = smoothStageIntensity, reduceMotion = reduceMotion)
    }

    val animatedPullProgress by animateFloatAsState(
        targetValue = renderState.pullProgress.coerceIn(0f, 1f),
        animationSpec = if (reduceMotion) tween(durationMillis = 50, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.78f, stiffness = 620f),
        label = "edgeHubPullProgress",
    )

    val pillLayout = remember(
        renderState.leftSide,
        renderState.anchorY,
        animatedPullProgress,
        viewportWidthPx,
        safeTopPx,
        safeBottomPx,
        density.density,
    ) {
        resolveEdgeHubPullPillLayout(
            leftSide = renderState.leftSide,
            anchorY = renderState.anchorY,
            pullProgress = animatedPullProgress,
            viewportWidth = viewportWidthPx,
            safeTop = safeTopPx,
            safeBottom = safeBottomPx,
            density = density.density,
        )
    }

    val isTriggeredExit = exiting && exitReason == EdgeArcExitReason.TRIGGERED
    val isCancelledExit = exiting && exitReason != EdgeArcExitReason.TRIGGERED
    val pillArmedVisual = renderState.pullArmed || isTriggeredExit

    val armedScale by animateFloatAsState(
        targetValue = if (!reduceMotion && pillArmedVisual) EDGE_INWARD_HUB_ARMED_SCALE else 1f,
        animationSpec = if (reduceMotion) tween(durationMillis = 60, easing = FastOutSlowInEasing) else spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "edgeHubPillArmedScale",
    )

    val rawEmerge = pillEmerge.value
    val emergeAlpha = rawEmerge.coerceIn(0f, 1f)
    val edgeOriginX = if (renderState.leftSide) 14f * density.density else (viewportWidthPx - 14f * density.density).coerceAtLeast(0f)
    val exitRetractFactor = when {
        reduceMotion -> 1f
        !exiting -> 1f
        isTriggeredExit -> 1f + 0.06f * (1f - currentExit)
        else -> 0.36f + 0.64f * currentExit
    }
    val glideFactor = if (reduceMotion) 1f else (0.28f + 0.72f * rawEmerge.coerceIn(0f, 1.12f)) * exitRetractFactor
    val currentPillCenterX = edgeOriginX + (pillLayout.centerX - edgeOriginX) * glideFactor
    val currentPillCenterY = pillLayout.centerY

    val liquidScale = if (reduceMotion) 1f else 0.56f + 0.44f * rawEmerge.coerceIn(0f, 1.04f)
    val effectivePillScale = when {
        reduceMotion -> 1f
        isTriggeredExit -> {
            val elapsed = 1f - currentExit
            val flashPeak = sin((elapsed / 0.45f).coerceIn(0f, 1f) * PI).toFloat()
            val targetFlash = armedScale + (EDGE_ARC_TRIGGER_FLASH_SCALE - armedScale) * flashPeak
            liquidScale * targetFlash
        }
        isCancelledExit -> liquidScale * armedScale * (0.62f + 0.38f * currentExit)
        else -> liquidScale * armedScale
    }
    val previewBaseAlpha = if (pillArmedVisual) 1f else (0.86f + 0.14f * animatedPullProgress)
    val effectivePillAlpha = when {
        isTriggeredExit -> emergeAlpha * (currentExit / 0.72f).coerceIn(0f, 1f)
        else -> emergeAlpha * previewBaseAlpha * currentExit
    }

    val showHubPill = (renderState.active || exiting) && effectivePillAlpha > 0.01f
    val showPeerPills = renderState.dualEntriesAvailable || renderState.goalModeActive
    val peerSlots = remember(
        showPeerPills,
        renderState.scheduledTaskSummary.hasAny,
        renderState.docsAvailable,
    ) {
        if (showPeerPills) {
            resolveEdgeArcSlots(
                dualEntriesAvailable = true,
                scheduledTasksAvailable = renderState.scheduledTaskSummary.hasAny,
                docsAvailable = renderState.docsAvailable,
            )
        } else {
            emptyList()
        }
    }
    val peerPillLayouts = remember(
        peerSlots.size,
        renderState.leftSide,
        renderState.anchorY,
        animatedPullProgress,
        viewportWidthPx,
        safeTopPx,
        safeBottomPx,
        density.density,
    ) {
        if (peerSlots.size >= 2) {
            resolveEdgeOrderedPillLayouts(
                count = peerSlots.size,
                leftSide = renderState.leftSide,
                anchorY = renderState.anchorY,
                pullProgress = animatedPullProgress,
                viewportWidth = viewportWidthPx,
                safeTop = safeTopPx,
                safeBottom = safeBottomPx,
                density = density.density,
            )
        } else {
            emptyList()
        }
    }
    val showVerticalTrack = renderState.verticalSliding
    val verticalTrackAlpha = if (showVerticalTrack) currentExit else 0f

    Box(Modifier.fillMaxSize()) {
        // Unified Continuous Optical Canvas: Edge Spotlight Scrim + Caustic Bar + Armed Bounce Glow / Vertical Track Rail
        Canvas(Modifier.fillMaxSize()) {
            // 1. Subtle Asymmetric Edge Spotlight Scrim during Pull-to-Hub
            if (stageVisual.farScrimAlpha > 0.002f) {
                drawStageScrim(stageVisual, renderState)
            }

            // 2. Continuous Edge Caustic Bar + Vertically Elongated Elliptical Soft Wash (Pressing + Pull-to-Hub)
            if (showCausticOptics) {
                val pCharge = if (renderState.active) {
                    (0.55f + 0.45f * animatedPullProgress).coerceIn(0f, 1f)
                } else {
                    chargeProgress.value.coerceIn(0f, 1f)
                }
                drawEdgeCaustic(
                    renderState = renderState,
                    pCharge = pCharge,
                    currentExit = currentExit,
                    safeTopPx = safeTopPx,
                    safeBottomPx = safeBottomPx,
                    viewportWidthPx = viewportWidthPx,
                    neonSpec = neonSpec,
                    night = night,
                    causticSpec = causticSpec,
                )
            }

            // 3. Soft Directional Neon Aura + Ambient Bounce Glow when Pull-to-Hub is armed
            if (showHubPill && pillArmedVisual) {
                val activePeerLayout = if (peerPillLayouts.size == peerSlots.size && peerPillLayouts.isNotEmpty()) {
                    val idx = peerSlots.indexOf(renderState.selectedDualTarget)
                    peerPillLayouts.getOrNull(if (idx >= 0) idx else peerPillLayouts.lastIndex)
                } else {
                    null
                }
                val target = if (activePeerLayout != null) {
                    Offset(
                        edgeOriginX + (activePeerLayout.centerX - edgeOriginX) * glideFactor,
                        activePeerLayout.centerY,
                    )
                } else {
                    Offset(currentPillCenterX, currentPillCenterY)
                }
                drawArmedGlow(
                    renderState = renderState,
                    target = target,
                    effectivePillAlpha = effectivePillAlpha,
                    pillLayout = pillLayout,
                    neonSpec = neonSpec,
                    causticSpec = causticSpec,
                    viewportWidthPx = viewportWidthPx,
                    safeTopPx = safeTopPx,
                    safeBottomPx = safeBottomPx,
                )
            }

            // 4. Same-Side Vertical Height Slide: Flush-edge vertical track rail & subtle handle glow
            if (showVerticalTrack && verticalTrackAlpha > 0.005f) {
                drawRepositionTrack(
                    safeTopPx = safeTopPx,
                    safeBottomPx = safeBottomPx,
                    renderState = renderState,
                    trackSpec = trackSpec,
                    viewportWidthPx = viewportWidthPx,
                    neonSpec = neonSpec,
                    night = night,
                    verticalTrackAlpha = verticalTrackAlpha,
                )
            }
        }

        // 5. Focused Pull-to-Hub Capsule Pills (1/2/3/4 ordered peer slots: Goal / Tasks / Docs / Hub)
        if (showHubPill) {
            if (peerPillLayouts.size == peerSlots.size && peerSlots.size >= 2) {
                val goalLabel = stringResource(R.string.goal_edge_arc_view_goal)
                val scheduledLabel = if (renderState.scheduledTaskSummary.hasAny) {
                    renderState.scheduledTaskSummary.localizedText(
                        renderState.scheduledTaskSummary.edgeArcPillLabelRes(),
                    )
                } else {
                    ""
                }
                val docsLabel = stringResource(R.string.docs_edge_arc_view_docs)
                val hubLabel = stringResource(R.string.goal_edge_arc_open_hub)

                peerSlots.forEachIndexed { idx, slot ->
                    val slotLayout = peerPillLayouts[idx]
                    val pillWidthDp = with(density) { slotLayout.width.toDp() }
                    val pillHeightDp = with(density) { slotLayout.height.toDp() }
                    val compactPill = slotLayout.height < 36f * density.density
                    val slotLabel = when (slot) {
                        EdgeArcDualTarget.VIEW_GOAL -> goalLabel
                        EdgeArcDualTarget.VIEW_SCHEDULED_TASKS -> scheduledLabel
                        EdgeArcDualTarget.VIEW_DOCS -> docsLabel
                        else -> hubLabel
                    }
                    key(slot) {
                        val slotArmed = pillArmedVisual && renderState.selectedDualTarget == slot
                        val slotScale by animateFloatAsState(
                            targetValue = if (!reduceMotion && slotArmed) EDGE_INWARD_HUB_ARMED_SCALE else 1f,
                            animationSpec = if (reduceMotion) tween(60, easing = FastOutSlowInEasing) else spring(0.64f, 520f),
                            label = "edgePeerPillScale_${slot.name}",
                        )
                        Box(
                            modifier = Modifier
                                .absoluteOffset {
                                    IntOffset(
                                        (edgeOriginX + (slotLayout.centerX - edgeOriginX) * glideFactor - slotLayout.width / 2f).roundToInt(),
                                        (slotLayout.centerY - slotLayout.height / 2f).roundToInt(),
                                    )
                                }
                                .size(pillWidthDp, pillHeightDp)
                                .graphicsLayer {
                                    scaleX = liquidScale * slotScale
                                    scaleY = liquidScale * slotScale
                                    alpha = effectivePillAlpha * (if (slotArmed || !pillArmedVisual) 1f else 0.78f)
                                }
                                .semantics { contentDescription = slotLabel },
                        ) {
                            val isGoal = slot == EdgeArcDualTarget.VIEW_GOAL
                            val isScheduled = slot == EdgeArcDualTarget.VIEW_SCHEDULED_TASKS
                            val isDocs = slot == EdgeArcDualTarget.VIEW_DOCS
                            if (paper) {
                                PaperEdgeArcPill(
                                    armed = slotArmed,
                                    night = night,
                                    palette = palette,
                                    goalVariant = isGoal,
                                    goalActive = renderState.goalModeActive,
                                    scheduledVariant = isScheduled,
                                    docsVariant = isDocs,
                                    compactHeight = compactPill,
                                    label = slotLabel,
                                )
                            } else {
                                LiquidGlassEdgeArcPill(
                                    armed = slotArmed,
                                    night = night,
                                    palette = palette,
                                    neonSpec = neonSpec,
                                    goalVariant = isGoal,
                                    goalActive = renderState.goalModeActive,
                                    scheduledVariant = isScheduled,
                                    docsVariant = isDocs,
                                    compactHeight = compactPill,
                                    label = slotLabel,
                                )
                            }
                        }
                    }
                }
            } else if (pillLayout.height > 0f) {
                val pillWidthDp = with(density) { pillLayout.width.toDp() }
                val pillHeightDp = with(density) { pillLayout.height.toDp() }
                val compactSinglePill = pillLayout.height < 36f * density.density

                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (currentPillCenterX - pillLayout.width / 2f).roundToInt(),
                                (currentPillCenterY - pillLayout.height / 2f).roundToInt(),
                            )
                        }
                        .size(pillWidthDp, pillHeightDp)
                        .graphicsLayer {
                            scaleX = effectivePillScale
                            scaleY = effectivePillScale
                            alpha = effectivePillAlpha
                        }
                        .semantics { contentDescription = EDGE_HUB_PULL_LABEL },
                ) {
                    if (paper) {
                        PaperEdgeArcPill(
                            armed = pillArmedVisual,
                            night = night,
                            palette = palette,
                            compactHeight = compactSinglePill,
                        )
                    } else {
                        LiquidGlassEdgeArcPill(
                            armed = pillArmedVisual,
                            night = night,
                            palette = palette,
                            neonSpec = neonSpec,
                            compactHeight = compactSinglePill,
                        )
                    }
                }
            }
        }
    }
}
