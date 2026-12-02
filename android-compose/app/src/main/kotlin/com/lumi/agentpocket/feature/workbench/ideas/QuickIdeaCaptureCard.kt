package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val QuickCaptureConfirmButtonSize = 42.dp

internal const val QUICK_NOTE_EDGE_MARGIN_DP = 16f
internal const val QUICK_NOTE_TOP_CLEARANCE_DP = 10f
internal const val QUICK_NOTE_COMPOSER_CLEARANCE_DP = 12f
internal const val QUICK_NOTE_IME_CLEARANCE_DP = 10f
internal const val QUICK_NOTE_WIDTH_FRACTION = 0.82f
internal const val QUICK_NOTE_MIN_WIDTH_DP = 248f
internal const val QUICK_NOTE_MAX_WIDTH_DP = 340f
internal const val QUICK_NOTE_ESTIMATED_HEIGHT_DP = 144f

internal const val QUICK_NOTE_GLASS_ATTACHED_CORNER_DP = 10f
internal const val QUICK_NOTE_GLASS_OUTER_CORNER_DP = 20f
internal const val QUICK_NOTE_PAPER_ATTACHED_CORNER_DP = 4f
internal const val QUICK_NOTE_PAPER_OUTER_CORNER_DP = 10f
internal const val QUICK_NOTE_PAPER_SPINE_STRIPE_DP = 3f

internal const val QUICK_NOTE_IDLE_EMPTY_MS = 10_000L
internal const val QUICK_NOTE_IDLE_WITH_DRAFT_MS = 15_000L
internal const val QUICK_NOTE_EXPIRING_DURATION_MS = 3_000L
internal const val QUICK_NOTE_EXPIRING_ALPHA = 0.56f
internal const val QUICK_NOTE_EXPIRING_NUDGE_DP = 6f
internal const val QUICK_NOTE_EXPIRING_NUDGE_COUNT = 2
internal const val QUICK_NOTE_DOCK_ANIMATION_MS = 180
internal const val QUICK_NOTE_SAVE_CONFIRM_MS = 450L
internal const val QUICK_NOTE_SWIPE_DISMISS_THRESHOLD_DP = 48f
internal const val QUICK_NOTE_SWIPE_FLICK_VELOCITY_DP = 500f

internal enum class QuickNoteLifecyclePhase {
    Active,
    Idle,
    Expiring,
    Docked,
}

internal data class QuickNoteAnchoredGeometry(
    val leftSide: Boolean,
    val widthPx: Float,
    val leftPx: Float,
    val topPx: Float,
    val restingTopPx: Float,
    val minTopPx: Float,
    val restingMaxBottomPx: Float,
    val effectiveMaxBottomPx: Float,
    val imeAvoidanceActive: Boolean,
) {
    val rightPx: Float get() = leftPx + widthPx
}

internal data class QuickNoteCardCornerSpec(
    val topStartDp: Float,
    val topEndDp: Float,
    val bottomStartDp: Float,
    val bottomEndDp: Float,
    val spineStripeWidthDp: Float,
    val spineOnLeft: Boolean,
)

internal data class QuickNotePhaseVisualSpec(
    val targetAlpha: Float,
    val nudgeDirectionSign: Float,
    val maxNudgeDp: Float,
    val nudgeCount: Int,
)

internal fun resolveQuickCaptureEntranceDurationMs(reduceMotion: Boolean): Int =
    if (reduceMotion) 90 else 160

internal fun resolveQuickNoteDockDurationMs(reduceMotion: Boolean): Int =
    if (reduceMotion) 90 else QUICK_NOTE_DOCK_ANIMATION_MS

/**
 * Pure spatial anchoring geometry for the P14 handle-anchored non-modal quick note (ISS-229 / P-1JK):
 * - Horizontally attaches `16.dp` from the active handle edge (`leftSide`) so the sticky note sits
 *   cleanly beside the visible `7.5~11.dp` flush-edge handle ear with crisp breathing room, spanning
 *   `82%` of viewport width clamped to `[248.dp, 340.dp]`, leaving an unobstructed breathing channel
 *   on the opposite side for one-handed chat scrolling.
 * - Vertically centers on [handleCenterYPx], clamped strictly within
 *   `[safeTopPx + 10.dp, min(safeBottomPx, viewportHeightPx - chatBottomPx - 12.dp)]`.
 * - Temporarily lifts above the soft keyboard (`viewportHeightPx - imeBottomPx - 10.dp`) only
 *   when [imeBottomPx] > 0 would cover the resting bottom edge, never crossing [minTopPx], and
 *   returns smoothly to [restingTopPx] when the keyboard closes.
 */
internal fun resolveQuickNoteAnchoredGeometry(
    leftSide: Boolean,
    handleCenterYPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    cardHeightPx: Float,
    density: Float,
): QuickNoteAnchoredGeometry {
    val d = density.coerceAtLeast(0.5f)
    val edgeMarginPx = QUICK_NOTE_EDGE_MARGIN_DP * d
    val availableWidthPx = (viewportWidthPx - edgeMarginPx * 2f).coerceAtLeast(0f)
    val minWidthPx = QUICK_NOTE_MIN_WIDTH_DP * d
    val maxWidthPx = QUICK_NOTE_MAX_WIDTH_DP * d
    val desiredWidthPx = (viewportWidthPx * QUICK_NOTE_WIDTH_FRACTION).coerceIn(minWidthPx, maxWidthPx)
    val widthPx = desiredWidthPx.coerceAtMost(availableWidthPx)
    val leftPx = if (leftSide) {
        edgeMarginPx
    } else {
        (viewportWidthPx - edgeMarginPx - widthPx).coerceAtLeast(edgeMarginPx)
    }

    val safeHeightPx = cardHeightPx.coerceAtLeast(1f)
    val minTopPx = safeTopPx + QUICK_NOTE_TOP_CLEARANCE_DP * d
    val composerLimitBottomPx = viewportHeightPx - chatBottomPx - QUICK_NOTE_COMPOSER_CLEARANCE_DP * d
    val restingMaxBottomPx = minOf(safeBottomPx, composerLimitBottomPx).coerceAtLeast(minTopPx)
    val maxRestingTopPx = (restingMaxBottomPx - safeHeightPx).coerceAtLeast(minTopPx)
    val restingTopPx = (handleCenterYPx - safeHeightPx / 2f).coerceIn(minTopPx, maxRestingTopPx)
    val restingBottomPx = restingTopPx + safeHeightPx

    val imeLimitBottomPx = if (imeBottomPx > 0f) {
        (viewportHeightPx - imeBottomPx - QUICK_NOTE_IME_CLEARANCE_DP * d).coerceAtLeast(minTopPx)
    } else {
        Float.POSITIVE_INFINITY
    }
    val effectiveMaxBottomPx = minOf(restingMaxBottomPx, imeLimitBottomPx)
    val imeAvoidanceActive = imeBottomPx > 0f && restingBottomPx > imeLimitBottomPx
    val topPx = if (imeAvoidanceActive) {
        (imeLimitBottomPx - safeHeightPx).coerceAtLeast(minTopPx)
    } else {
        restingTopPx
    }

    return QuickNoteAnchoredGeometry(
        leftSide = leftSide,
        widthPx = widthPx,
        leftPx = leftPx,
        topPx = topPx,
        restingTopPx = restingTopPx,
        minTopPx = minTopPx,
        restingMaxBottomPx = restingMaxBottomPx,
        effectiveMaxBottomPx = effectiveMaxBottomPx,
        imeAvoidanceActive = imeAvoidanceActive,
    )
}

/**
 * Asymmetric corner radii and spine stripe spec linking the note physically to its side handle:
 * - Liquid Glass: `10.dp` attached edge / `20.dp` outer edge.
 * - Paper Journal: `4.dp` attached edge / `10.dp` outer edge + `3.dp` attached-edge seal stripe.
 */
internal fun resolveQuickNoteCardCornerSpec(
    leftSide: Boolean,
    paper: Boolean,
): QuickNoteCardCornerSpec {
    val attached = if (paper) QUICK_NOTE_PAPER_ATTACHED_CORNER_DP else QUICK_NOTE_GLASS_ATTACHED_CORNER_DP
    val outer = if (paper) QUICK_NOTE_PAPER_OUTER_CORNER_DP else QUICK_NOTE_GLASS_OUTER_CORNER_DP
    val stripe = if (paper) QUICK_NOTE_PAPER_SPINE_STRIPE_DP else 0f
    return if (leftSide) {
        QuickNoteCardCornerSpec(
            topStartDp = attached,
            topEndDp = outer,
            bottomStartDp = attached,
            bottomEndDp = outer,
            spineStripeWidthDp = stripe,
            spineOnLeft = true,
        )
    } else {
        QuickNoteCardCornerSpec(
            topStartDp = outer,
            topEndDp = attached,
            bottomStartDp = outer,
            bottomEndDp = attached,
            spineStripeWidthDp = stripe,
            spineOnLeft = false,
        )
    }
}

/**
 * Equal-peer dual-input focus arbitration (ISS-229):
 * Opening the quick-capture sticky note never auto-focuses or forces the soft keyboard up (P-1J8).
 * It unfolds quietly at handle height without stealing host composer focus or covering the screen;
 * the keyboard only opens when the user explicitly taps the note input box.
 */
internal fun shouldAutoFocusQuickNoteOnOpen(
    hostComposerFocused: Boolean,
    imeOpen: Boolean,
): Boolean = false

internal fun resolveQuickNoteIdleTimeoutMs(hasDraft: Boolean): Long =
    if (hasDraft) QUICK_NOTE_IDLE_WITH_DRAFT_MS else QUICK_NOTE_IDLE_EMPTY_MS

internal fun shouldPauseQuickNoteLifecycle(
    focused: Boolean,
    choosingProject: Boolean,
    confirmingSave: Boolean = false,
    dragging: Boolean = false,
): Boolean = focused || choosingProject || confirmingSave || dragging

internal fun resolveQuickNoteLifecyclePhase(
    elapsedIdleMs: Long,
    hasDraft: Boolean,
    paused: Boolean,
): QuickNoteLifecyclePhase {
    if (paused) return QuickNoteLifecyclePhase.Active
    val idleMs = resolveQuickNoteIdleTimeoutMs(hasDraft)
    val clampedElapsed = elapsedIdleMs.coerceAtLeast(0L)
    return when {
        clampedElapsed < idleMs -> QuickNoteLifecyclePhase.Idle
        clampedElapsed < idleMs + QUICK_NOTE_EXPIRING_DURATION_MS -> QuickNoteLifecyclePhase.Expiring
        else -> QuickNoteLifecyclePhase.Docked
    }
}

internal fun resolveQuickNotePhaseVisualSpec(
    phase: QuickNoteLifecyclePhase,
    leftSide: Boolean,
    reduceMotion: Boolean,
): QuickNotePhaseVisualSpec {
    val edgeSign = if (leftSide) -1f else 1f
    return when (phase) {
        QuickNoteLifecyclePhase.Active, QuickNoteLifecyclePhase.Idle -> QuickNotePhaseVisualSpec(
            targetAlpha = 1f,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = 0f,
            nudgeCount = 0,
        )
        QuickNoteLifecyclePhase.Expiring -> QuickNotePhaseVisualSpec(
            targetAlpha = QUICK_NOTE_EXPIRING_ALPHA,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = if (reduceMotion) 0f else QUICK_NOTE_EXPIRING_NUDGE_DP,
            nudgeCount = if (reduceMotion) 0 else QUICK_NOTE_EXPIRING_NUDGE_COUNT,
        )
        QuickNoteLifecyclePhase.Docked -> QuickNotePhaseVisualSpec(
            targetAlpha = 0f,
            nudgeDirectionSign = edgeSign,
            maxNudgeDp = 0f,
            nudgeCount = 0,
        )
    }
}

/**
 * Pure two-pulse gentle edge-retraction nudge curve across the `3_000L` ms [QuickNoteLifecyclePhase.Expiring]
 * window (`progressFraction` in `0f..1f`). Always returns `0f` when [reduceMotion] is enabled.
 */
internal fun resolveQuickNoteExpiringNudgeDp(
    progressFraction: Float,
    leftSide: Boolean,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return 0f
    val p = progressFraction.coerceIn(0f, 1f)
    val edgeSign = if (leftSide) -1f else 1f
    fun pulse(start: Float, end: Float): Float {
        if (p <= start || p >= end) return 0f
        val t = (p - start) / (end - start)
        return sin(t * PI).toFloat()
    }
    val intensity = maxOf(pulse(0.12f, 0.42f), pulse(0.54f, 0.84f))
    return edgeSign * QUICK_NOTE_EXPIRING_NUDGE_DP * intensity
}

internal fun resolveQuickNoteSwipeOffsetPx(
    leftSide: Boolean,
    rawDragDxPx: Float,
): Float = if (leftSide) {
    rawDragDxPx.coerceAtMost(0f)
} else {
    rawDragDxPx.coerceAtLeast(0f)
}

internal fun shouldDismissQuickNoteBySwipe(
    leftSide: Boolean,
    totalDragDxPx: Float,
    density: Float,
    velocityXPxPerSec: Float = 0f,
): Boolean {
    val d = density.coerceAtLeast(0.5f)
    val thresholdPx = QUICK_NOTE_SWIPE_DISMISS_THRESHOLD_DP * d
    val towardEdgePx = if (leftSide) -totalDragDxPx else totalDragDxPx
    val towardEdgeVelDp = (if (leftSide) -velocityXPxPerSec else velocityXPxPerSec) / d
    return towardEdgePx >= thresholdPx ||
        (towardEdgePx >= thresholdPx * 0.5f && towardEdgeVelDp >= QUICK_NOTE_SWIPE_FLICK_VELOCITY_DP)
}

internal fun shouldShowQuickNoteDraftBead(
    captureOpen: Boolean,
    draftText: String,
): Boolean = !captureOpen && draftText.isNotBlank()

/**
 * Pure spatial classifier deciding whether a touch at `(tapX, tapY)` falls in the middle chat
 * reading area outside all 4 active control zones (P-1JQ):
 * 1. Top chrome (`y < safeTopPx`)
 * 2. Quick-capture sticky note card (`cardLeft..cardRight`, `cardTop..cardBottom`)
 * 3. Visible edge handle beside the note (`handleLeft..handleRight`, `handleTop..handleBottom`)
 * 4. Bottom composer / soft keyboard (`y > viewportHeightPx - max(chatBottomPx, imeBottomPx)`)
 *
 * Single taps in this non-control area cleanly dock the quick-capture note away without blocking
 * chat scrolling or interactions inside the 4 active control zones.
 */
internal fun isQuickNoteOutsideTapDismissZone(
    tapX: Float,
    tapY: Float,
    safeTopPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    cardLeftPx: Float,
    cardTopPx: Float,
    cardWidthPx: Float,
    cardHeightPx: Float,
    leftSide: Boolean,
    handleCenterYPx: Float,
    density: Float,
): Boolean {
    if (tapY < safeTopPx) return false
    val bottomControlTopPx = viewportHeightPx - maxOf(chatBottomPx, imeBottomPx)
    if (tapY > bottomControlTopPx) return false
    if (tapX in cardLeftPx..(cardLeftPx + cardWidthPx) &&
        tapY in cardTopPx..(cardTopPx + cardHeightPx)
    ) {
        return false
    }
    val d = density.coerceAtLeast(0.5f)
    val handleW = EDGE_HANDLE_CAPTURE_OPEN_HIT_WIDTH_DP * d
    val handleH = EDGE_HANDLE_HIT_HEIGHT_DP * d
    val handleLeft = if (leftSide) 0f else (viewportWidthPx - handleW).coerceAtLeast(0f)
    val handleTop = handleCenterYPx - handleH / 2f
    if (tapX in handleLeft..(handleLeft + handleW) &&
        tapY in handleTop..(handleTop + handleH)
    ) {
        return false
    }
    return true
}

/**
 * Handle-anchored non-modal quick-capture sticky note (ISS-229):
 * - Mounts directly in the chat screen's overlay layer with zero modal Dialog and zero scrim,
 *   passing all touches outside the note card cleanly through to chat scrolling and the bottom composer.
 * - Anchors on the P14 handle's side and vertical height, clamping between top bar and bottom
 *   chat composer and temporarily lifting above the soft keyboard only when covered.
 * - Coordinates equal-peer focus with the host composer via [ChatContinuity.quickCaptureFocused].
 * - Drives the 3-stage auto-dock lifecycle (`Active -> Idle -> Expiring -> Docked`), edge-directed
 *   swipe-to-dock (`>= 48.dp`), and `450ms` in-place save confirmation.
 * - Liquid Glass uses neutral [GlassMaterialTier.FLOATING_GEM]; Paper Journal uses [journalCard]
 *   with a `3.dp` attached-edge seal stripe and strictly 0 [GlassProbe] hits.
 */
@Composable
internal fun QuickIdeaCaptureOverlay(
    visible: Boolean,
    leftSide: Boolean,
    handleCenterYPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    chatBottomPx: Float,
    imeBottomPx: Float,
    autoFocusOnOpen: Boolean,
    continuity: ChatContinuity,
    project: String,
    projects: Map<String, String>,
    sessionId: String,
    preferences: IdeaPanelPreferences,
    material: SidebarMaterial,
    canCapture: Boolean,
    externalDragging: Boolean = false,
    onSelectProject: (String) -> Unit,
    onCapture: (String) -> Boolean,
    onDraftChanged: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    if (!visible || viewportWidthPx <= 0f || viewportHeightPx <= 0f) return

    val ctx = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val reduceMotion = LocalReduceMotion.current
    val coroutineScope = rememberCoroutineScope()

    val imeVisible = imeBottomPx > 0f
    var measuredHeightPx by remember { mutableIntStateOf(0) }
    val estimatedHeightPx = with(density) { QUICK_NOTE_ESTIMATED_HEIGHT_DP.dp.toPx() }
    val effectiveCardHeightPx = if (measuredHeightPx > 0) measuredHeightPx.toFloat() else estimatedHeightPx

    val geometry = resolveQuickNoteAnchoredGeometry(
        leftSide = leftSide,
        handleCenterYPx = handleCenterYPx,
        viewportWidthPx = viewportWidthPx,
        viewportHeightPx = viewportHeightPx,
        safeTopPx = safeTopPx,
        safeBottomPx = safeBottomPx,
        chatBottomPx = chatBottomPx,
        imeBottomPx = imeBottomPx,
        cardHeightPx = effectiveCardHeightPx,
        density = density.density,
    )

    val animatedTopPx by animateFloatAsState(
        targetValue = geometry.topPx,
        animationSpec = if (reduceMotion) {
            tween(durationMillis = 90, easing = FastOutSlowInEasing)
        } else {
            spring(
                dampingRatio = 0.86f,
                stiffness = if (externalDragging) 1200f else 460f,
            )
        },
        label = "quickNoteAnchoredTopPx",
    )

    var draft by remember(preferences, sessionId, project) {
        mutableStateOf(preferences.captureDraft(sessionId, project))
    }
    var choosingProject by remember { mutableStateOf(false) }
    var noteFocused by remember { mutableStateOf(false) }
    var sawImeWhileFocused by remember { mutableStateOf(false) }
    var savedConfirmLabel by remember { mutableStateOf<String?>(null) }
    var failed by remember(sessionId, project) { mutableStateOf(false) }
    var lifecyclePhase by remember { mutableStateOf(QuickNoteLifecyclePhase.Active) }
    var interactionNonce by remember { mutableLongStateOf(0L) }
    var isSwiping by remember { mutableStateOf(false) }
    var dockingOut by remember { mutableStateOf(false) }

    val entranceProgress = remember { Animatable(0f) }
    val dockProgress = remember { Animatable(0f) }
    val swipeOffsetPx = remember { Animatable(0f) }
    val expiringProgress = remember { Animatable(0f) }

    val latestNoteFocused by rememberUpdatedState(noteFocused)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(Unit) {
        continuity.quickCaptureActive.value = true
        entranceProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = resolveQuickCaptureEntranceDurationMs(reduceMotion),
                easing = FastOutSlowInEasing,
            ),
        )
    }

    DisposableEffect(continuity) {
        onDispose {
            continuity.quickCaptureFocused.value = false
            continuity.quickCaptureActive.value = false
        }
    }

    LaunchedEffect(noteFocused) {
        continuity.quickCaptureFocused.value = noteFocused
        if (!noteFocused) {
            sawImeWhileFocused = false
        }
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

    fun releaseOwnFocusIfHeld() {
        if (latestNoteFocused) {
            continuity.quickCaptureFocused.value = false
            focusManager.clearFocus(force = false)
            keyboard?.hide()
        }
    }

    fun dockOutAndDismiss() {
        if (dockingOut) return
        dockingOut = true
        choosingProject = false
        lifecyclePhase = QuickNoteLifecyclePhase.Docked
        releaseOwnFocusIfHeld()
        coroutineScope.launch {
            dockProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = resolveQuickNoteDockDurationMs(reduceMotion),
                    easing = FastOutSlowInEasing,
                ),
            )
            latestOnDismiss()
        }
    }

    fun wakeToActive() {
        if (dockingOut) return
        lifecyclePhase = QuickNoteLifecyclePhase.Active
        interactionNonce++
    }

    BackHandler(enabled = visible && !dockingOut) {
        dockOutAndDismiss()
    }

    // 3-stage automatic lifecycle state machine: Active -> Idle (10s / 15s) -> Expiring (3s) -> Docked
    val lifecyclePaused = shouldPauseQuickNoteLifecycle(
        focused = noteFocused,
        choosingProject = choosingProject,
        confirmingSave = savedConfirmLabel != null,
        dragging = isSwiping || externalDragging,
    )
    val hasDraft = draft.isNotBlank()

    LaunchedEffect(visible, lifecyclePaused, hasDraft, interactionNonce, dockingOut) {
        if (!visible || dockingOut) return@LaunchedEffect
        if (lifecyclePaused) {
            lifecyclePhase = QuickNoteLifecyclePhase.Active
            return@LaunchedEffect
        }
        lifecyclePhase = QuickNoteLifecyclePhase.Idle
        delay(resolveQuickNoteIdleTimeoutMs(hasDraft))
        lifecyclePhase = QuickNoteLifecyclePhase.Expiring
        delay(QUICK_NOTE_EXPIRING_DURATION_MS)
        dockOutAndDismiss()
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

    // In-place 450ms save confirmation followed by horizontal retract into the side handle
    LaunchedEffect(savedConfirmLabel) {
        if (savedConfirmLabel != null) {
            delay(QUICK_NOTE_SAVE_CONFIRM_MS)
            dockOutAndDismiss()
        }
    }

    val phaseVisual = resolveQuickNotePhaseVisualSpec(
        phase = lifecyclePhase,
        leftSide = leftSide,
        reduceMotion = reduceMotion,
    )
    val phaseAlpha by animateFloatAsState(
        targetValue = if (dockingOut) 1f else phaseVisual.targetAlpha,
        animationSpec = tween(durationMillis = if (reduceMotion) 120 else 240, easing = FastOutSlowInEasing),
        label = "quickNoteLifecycleAlpha",
    )

    val cardWidthDp = with(density) { geometry.widthPx.toDp() }
    val edgeSign = if (leftSide) -1f else 1f
    val nudgePx = with(density) {
        resolveQuickNoteExpiringNudgeDp(
            progressFraction = expiringProgress.value,
            leftSide = leftSide,
            reduceMotion = reduceMotion,
        ).dp.toPx()
    }
    val swipeFade = (1f - (kotlin.math.abs(swipeOffsetPx.value) / (geometry.widthPx.coerceAtLeast(1f) * 0.85f)))
        .coerceIn(0.45f, 1f)

    val latestSafeTopPx by rememberUpdatedState(safeTopPx)
    val latestViewportWidthPx by rememberUpdatedState(viewportWidthPx)
    val latestViewportHeightPx by rememberUpdatedState(viewportHeightPx)
    val latestChatBottomPx by rememberUpdatedState(chatBottomPx)
    val latestImeBottomPx by rememberUpdatedState(imeBottomPx)
    val latestCardLeftPx by rememberUpdatedState(geometry.leftPx)
    val latestCardTopPx by rememberUpdatedState(animatedTopPx)
    val latestCardWidthPx by rememberUpdatedState(geometry.widthPx)
    val latestCardHeightPx by rememberUpdatedState(effectiveCardHeightPx)
    val latestHandleCenterYPx by rememberUpdatedState(handleCenterYPx)
    val latestChoosingProject by rememberUpdatedState(choosingProject)
    val latestDockingOut by rememberUpdatedState(dockingOut)
    val latestSavedConfirm by rememberUpdatedState(savedConfirmLabel != null)
    val latestDensityValue by rememberUpdatedState(density.density)

    Box(modifier = Modifier.fillMaxSize()) {
        // P-1JQ: Sibling-shared non-blocking outside-tap observer — drags pass straight through to chat
        // scrolling, touches inside Top Bar / Quick Note / Handle / Bottom Composer pass untouched, and
        // single taps in the middle non-control chat area cleanly dock the quick-capture sticky note.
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
                                    dockOutAndDismiss()
                                }
                                break
                            }
                        }
                    }
                }
        )

        Box(
            modifier = Modifier
                .absoluteOffset { IntOffset(geometry.leftPx.roundToInt(), animatedTopPx.roundToInt()) }
            .width(cardWidthDp)
            .onSizeChanged { size ->
                if (size.height > 0 && size.height != measuredHeightPx) {
                    measuredHeightPx = size.height
                }
            }
            .graphicsLayer {
                val enterT = entranceProgress.value
                val dockT = dockProgress.value
                transformOrigin = TransformOrigin(if (leftSide) 0f else 1f, 0.5f)
                val enterSlideX = if (reduceMotion) 0f else edgeSign * (1f - enterT) * (geometry.widthPx * 0.24f)
                val dockSlideX = if (reduceMotion) 0f else edgeSign * dockT * (geometry.widthPx * 0.48f)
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
                    wakeToActive()
                }
            }
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = ::wakeToActive,
            )
            // Edge-directed horizontal swipe-to-dock on header and outer card frame (never steals BasicTextField selection).
            .pointerInput(leftSide, density.density) {
                var rawAccumDx = 0f
                var tracker: VelocityTracker? = null
                detectHorizontalDragGestures(
                    onDragStart = {
                        if (dockingOut || savedConfirmLabel != null) return@detectHorizontalDragGestures
                        rawAccumDx = 0f
                        isSwiping = true
                        tracker = VelocityTracker()
                        wakeToActive()
                    },
                    onDragCancel = {
                        isSwiping = false
                        tracker = null
                        coroutineScope.launch {
                            swipeOffsetPx.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium))
                        }
                    },
                    onDragEnd = {
                        isSwiping = false
                        val velocityX = tracker?.calculateVelocity()?.x ?: 0f
                        tracker = null
                        if (!dockingOut && shouldDismissQuickNoteBySwipe(
                                leftSide = leftSide,
                                totalDragDxPx = rawAccumDx,
                                density = density.density,
                                velocityXPxPerSec = velocityX,
                            )
                        ) {
                            dockOutAndDismiss()
                        } else {
                            wakeToActive()
                            coroutineScope.launch {
                                swipeOffsetPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
                                )
                            }
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (dockingOut || savedConfirmLabel != null) return@detectHorizontalDragGestures
                        rawAccumDx += dragAmount
                        val clamped = resolveQuickNoteSwipeOffsetPx(leftSide = leftSide, rawDragDxPx = rawAccumDx)
                        if (clamped != 0f || swipeOffsetPx.value != 0f) {
                            change.consume()
                            tracker?.addPosition(change.uptimeMillis, Offset(rawAccumDx, 0f))
                            coroutineScope.launch { swipeOffsetPx.snapTo(clamped) }
                        }
                    },
                )
            },
    ) {
        val cardContent: @Composable () -> Unit = {
            QuickIdeaCaptureCardBody(
                leftSide = leftSide,
                project = project,
                projects = projects,
                draft = draft,
                choosingProject = choosingProject,
                savedConfirmLabel = savedConfirmLabel,
                failed = failed,
                autoFocusOnOpen = autoFocusOnOpen,
                reduceMotion = reduceMotion,
                material = material,
                canCapture = canCapture,
                onDraftChange = { next ->
                    draft = next
                    failed = false
                    preferences.saveCaptureDraft(sessionId, project, next)
                    onDraftChanged(next)
                    wakeToActive()
                },
                onChoosingProjectChange = { expanded ->
                    choosingProject = expanded
                    wakeToActive()
                },
                onFocusChange = { focused ->
                    noteFocused = focused
                    if (focused) wakeToActive()
                },
                onSelectProject = { next ->
                    choosingProject = false
                    onSelectProject(next)
                    wakeToActive()
                },
                onSubmit = {
                    val text = draft.trim()
                    if (text.isEmpty() || !canCapture) return@QuickIdeaCaptureCardBody false
                    if (onCapture(text)) {
                        draft = ""
                        failed = false
                        preferences.saveCaptureDraft(sessionId, project, "")
                        onDraftChanged("")
                        releaseOwnFocusIfHeld()
                        val projectLabel = projects[project] ?: drawerProjectDisplayName(project, project)
                        savedConfirmLabel = ctx.getString(R.string.hub_quick_note_saved_fmt, projectLabel)
                        true
                    } else {
                        failed = true
                        false
                    }
                },
                onDismiss = ::dockOutAndDismiss,
            )
        }

        if (material.paper) {
            PaperQuickIdeaCaptureCard(
                leftSide = leftSide,
                material = material,
                content = cardContent,
            )
        } else {
            LiquidGlassQuickIdeaCaptureCard(
                leftSide = leftSide,
                material = material,
                content = cardContent,
            )
        }
        }
    }
}

@Composable
private fun LiquidGlassQuickIdeaCaptureCard(
    leftSide: Boolean,
    material: SidebarMaterial,
    content: @Composable () -> Unit,
) {
    val corners = remember(leftSide) {
        resolveQuickNoteCardCornerSpec(leftSide = leftSide, paper = false)
    }
    val cardShape = remember(corners) {
        ContinuousRoundedRectangle(
            topStart = corners.topStartDp.dp,
            topEnd = corners.topEndDp.dp,
            bottomStart = corners.bottomStartDp.dp,
            bottomEnd = corners.bottomEndDp.dp,
        )
    }
    val glassSpec = remember(material.night, material.palette) {
        resolveEdgeArcGlassSpec(night = material.night, palette = material.palette)
    }
    val backdrop = LocalContentBackdrop.current ?: LocalBgBackdrop.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassTier(
                tier = glassSpec.tier,
                shape = cardShape,
                night = material.night,
                palette = material.palette,
                backdrop = backdrop,
                surfaceCore = glassSpec.surfaceCore,
                elevation = if (material.night) 10.dp else 12.dp,
            ),
    ) {
        content()
    }
}

@Composable
private fun PaperQuickIdeaCaptureCard(
    leftSide: Boolean,
    material: SidebarMaterial,
    content: @Composable () -> Unit,
) {
    val corners = remember(leftSide) {
        resolveQuickNoteCardCornerSpec(leftSide = leftSide, paper = true)
    }
    val cardShape = remember(corners) {
        RoundedCornerShape(
            topStart = corners.topStartDp.dp,
            topEnd = corners.topEndDp.dp,
            bottomStart = corners.bottomStartDp.dp,
            bottomEnd = corners.bottomEndDp.dp,
        )
    }
    val spineColor = JournalPaper.stamp(material.palette, material.night).copy(
        alpha = if (material.night) 0.86f else 0.82f,
    )
    val edgeColor = JournalPaper.noteEdge(material.night)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(
                night = material.night,
                cornerRadius = QUICK_NOTE_PAPER_OUTER_CORNER_DP.dp,
                note = true,
                accentEdge = edgeColor,
                stackedShadow = true,
                customShape = cardShape,
            )
            .drawWithContent {
                drawContent()
                val stripeW = corners.spineStripeWidthDp.dp.toPx()
                val stripeX = if (corners.spineOnLeft) 0f else size.width - stripeW
                drawRect(
                    color = spineColor,
                    topLeft = Offset(stripeX, 0f),
                    size = Size(stripeW, size.height),
                )
            },
    ) {
        content()
    }
}

@Composable
private fun QuickIdeaCaptureCardBody(
    leftSide: Boolean,
    project: String,
    projects: Map<String, String>,
    draft: String,
    choosingProject: Boolean,
    savedConfirmLabel: String?,
    failed: Boolean,
    autoFocusOnOpen: Boolean,
    reduceMotion: Boolean,
    material: SidebarMaterial,
    canCapture: Boolean,
    onDraftChange: (String) -> Unit,
    onChoosingProjectChange: (Boolean) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSelectProject: (String) -> Unit,
    onSubmit: () -> Boolean,
    onDismiss: () -> Unit,
) {
    val style = material.style
    val haptics = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(autoFocusOnOpen) {
        if (autoFocusOnOpen) {
            delay(50)
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    fun submitWithHaptics() {
        if (onSubmit()) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val projectLabel = projects[project] ?: drawerProjectDisplayName(project, project)
    val pillShape = if (material.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val inlayFill = style.ink.copy(alpha = if (material.paper) 0.055f else 0.07f)
    val inlayInk = sidebarReadableColor(style.ink, inlayFill.compositeOver(material.readableSurface))
    val fieldShape = RoundedCornerShape(if (material.paper) 8.dp else 15.dp)
    val fieldStyle = material.body.copy(color = style.ink, fontSize = 14.5.sp, lineHeight = 20.sp)
    val submitEnabled = canCapture && draft.isNotBlank()
    val startPad = if (material.paper && leftSide) 16.dp else 13.dp
    val endPad = if (material.paper && !leftSide) 16.dp else 13.dp

    AnimatedContent(
        targetState = savedConfirmLabel,
        transitionSpec = {
            val dur = if (reduceMotion) 60 else 120
            fadeIn(tween(dur)) togetherWith fadeOut(tween(dur))
        },
        label = "quickNoteSaveConfirm",
    ) { confirmedText ->
        if (confirmedText != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startPad, end = endPad, top = 16.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(style.accent.copy(alpha = if (material.paper) 0.14f else 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = style.accent,
                    )
                }
                Text(
                    text = confirmedText,
                    color = style.ink,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startPad, end = endPad, top = 11.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val switchProjectLabel = stringResource(R.string.hub_drawer_cd_switch_project)
                val closeQuickNoteDesc = stringResource(R.string.hub_quick_note_cd_close)
                val quickDraftDesc = stringResource(R.string.hub_quick_note_cd_draft)
                val quickPlaceholder = stringResource(R.string.hub_quick_note_placeholder)
                val quickSaveDesc = stringResource(R.string.hub_quick_note_cd_save)
                // Header bar: project selector capsule + close button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.weight(1f, fill = false)) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(pillShape)
                                .background(inlayFill)
                                .clickable(
                                    enabled = projects.size > 1,
                                    role = Role.Button,
                                    onClickLabel = switchProjectLabel,
                                ) { onChoosingProjectChange(true) }
                                .padding(start = 10.dp, end = if (projects.size > 1) 6.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = projectLabel,
                                color = inlayInk,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (projects.size > 1) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = inlayInk.copy(alpha = 0.85f),
                                )
                            }
                        }
                        AdaptiveDropdownMenu(
                            expanded = choosingProject,
                            onDismissRequest = { onChoosingProjectChange(false) },
                            night = material.night,
                            palette = material.palette,
                            paper = material.paper,
                        ) {
                            projects.forEach { (key, label) ->
                                AdaptiveDropdownMenuItem(
                                    if (key == project) "✓ $label" else label,
                                    { onSelectProject(key) },
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .semantics { contentDescription = closeQuickNoteDesc }
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = style.ink.copy(alpha = 0.78f),
                        )
                    }
                }

                // Body: 2-4 line adaptive note input + circular confirm button
                val fieldTapInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(fieldShape)
                        .background(style.ink.copy(alpha = 0.055f), fieldShape)
                        .border(0.5.dp, style.divider, fieldShape)
                        .clickable(
                            interactionSource = fieldTapInteraction,
                            indication = null,
                        ) {
                            runCatching { focusRequester.requestFocus() }
                            keyboard?.show()
                        }
                        .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onFocusChanged { onFocusChange(it.isFocused) }
                            .semantics { contentDescription = quickDraftDesc },
                        textStyle = fieldStyle,
                        cursorBrush = SolidColor(style.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitWithHaptics() }),
                        decorationBox = { innerField ->
                            Box(Modifier.fillMaxWidth()) {
                                if (draft.isEmpty()) {
                                    Text(
                                        text = quickPlaceholder,
                                        color = style.muted,
                                        style = fieldStyle,
                                    )
                                }
                                innerField()
                            }
                        },
                    )

                    Box(
                        modifier = Modifier
                            .size(QuickCaptureConfirmButtonSize)
                            .clip(CircleShape)
                            .background(if (submitEnabled) style.accent else style.ink.copy(alpha = 0.07f))
                            .semantics { contentDescription = quickSaveDesc }
                            .clickable(enabled = submitEnabled, role = Role.Button, onClick = ::submitWithHaptics),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (submitEnabled) material.onAccent else style.muted.copy(alpha = 0.45f),
                        )
                    }
                }

                if (failed) {
                    Text(
                        text = stringResource(R.string.hub_quick_note_save_failed),
                        color = style.accent,
                        style = material.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
