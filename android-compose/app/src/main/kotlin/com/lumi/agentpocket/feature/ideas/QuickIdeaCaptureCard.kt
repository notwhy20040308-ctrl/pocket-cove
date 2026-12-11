package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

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
            spring(dampingRatio = 0.86f, stiffness = if (externalDragging) 1200f else 460f)
        },
        label = "quickNoteAnchoredTopPx",
    )

    var draft by remember(preferences, sessionId, project) {
        mutableStateOf(preferences.captureDraft(sessionId, project))
    }
    var choosingProject by remember { mutableStateOf(false) }
    var noteFocused by remember { mutableStateOf(false) }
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

    QuickIdeaFocusAndNudgeEffects(
        continuity = continuity,
        noteFocused = noteFocused,
        imeVisible = imeVisible,
        focusManager = focusManager,
        lifecyclePhase = lifecyclePhase,
        reduceMotion = reduceMotion,
        expiringProgress = expiringProgress,
    )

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

    // In-place 450ms save confirmation followed by horizontal retract into the side handle
    LaunchedEffect(savedConfirmLabel) {
        if (savedConfirmLabel != null) {
            delay(QUICK_NOTE_SAVE_CONFIRM_MS)
            dockOutAndDismiss()
        }
    }

    val phaseVisual = resolveQuickNotePhaseVisualSpec(lifecyclePhase, leftSide, reduceMotion)
    val phaseAlpha by animateFloatAsState(
        targetValue = if (dockingOut) 1f else phaseVisual.targetAlpha,
        animationSpec = tween(durationMillis = if (reduceMotion) 120 else 240, easing = FastOutSlowInEasing),
        label = "quickNoteLifecycleAlpha",
    )

    val cardWidthDp = with(density) { geometry.widthPx.toDp() }
    val nudgePx = with(density) {
        resolveQuickNoteExpiringNudgeDp(expiringProgress.value, leftSide, reduceMotion).dp.toPx()
    }
    val swipeFade = (1f - (abs(swipeOffsetPx.value) / (geometry.widthPx.coerceAtLeast(1f) * 0.85f)))
        .coerceIn(0.45f, 1f)

    Box(modifier = Modifier.fillMaxSize()) {
        QuickIdeaOutsideTapDismissObserver(
            visible = visible,
            leftSide = leftSide,
            safeTopPx = safeTopPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            chatBottomPx = chatBottomPx,
            imeBottomPx = imeBottomPx,
            cardLeftPx = geometry.leftPx,
            cardTopPx = animatedTopPx,
            cardWidthPx = geometry.widthPx,
            cardHeightPx = effectiveCardHeightPx,
            handleCenterYPx = handleCenterYPx,
            choosingProject = choosingProject,
            dockingOut = dockingOut,
            confirmingSave = savedConfirmLabel != null,
            densityValue = density.density,
            onDockOutAndDismiss = ::dockOutAndDismiss,
        )

        Box(
            modifier = Modifier
                .absoluteOffset { IntOffset(geometry.leftPx.roundToInt(), animatedTopPx.roundToInt()) }
                .width(cardWidthDp)
                .onSizeChanged { size ->
                    if (size.height > 0 && size.height != measuredHeightPx) measuredHeightPx = size.height
                }
                .quickIdeaCardMotionAndGestures(
                    leftSide = leftSide,
                    reduceMotion = reduceMotion,
                    cardWidthPx = geometry.widthPx,
                    densityValue = density.density,
                    nudgePx = nudgePx,
                    phaseAlpha = phaseAlpha,
                    swipeFade = swipeFade,
                    entranceProgress = entranceProgress,
                    dockProgress = dockProgress,
                    swipeOffsetPx = swipeOffsetPx,
                    coroutineScope = coroutineScope,
                    isBlocked = { dockingOut || savedConfirmLabel != null },
                    isDockingOut = { dockingOut },
                    onSwipingChange = { isSwiping = it },
                    onWake = ::wakeToActive,
                    onDismiss = ::dockOutAndDismiss,
                ),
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

            QuickIdeaCaptureCardContainer(leftSide = leftSide, content = cardContent)
        }
    }
}

@Composable
private fun QuickIdeaCaptureCardContainer(
    leftSide: Boolean,
    content: @Composable () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val corners = remember(leftSide, skinTokens.capabilities.floatingChrome) {
        resolveQuickNoteCardCornerSpec(leftSide = leftSide, paper = !skinTokens.capabilities.floatingChrome)
    }
    val cardShape = remember(corners) {
        RoundedCornerShape(
            topStart = corners.topStartDp.dp,
            topEnd = corners.topEndDp.dp,
            bottomStart = corners.bottomStartDp.dp,
            bottomEnd = corners.bottomEndDp.dp,
        )
    }
    val spineColor = skinTokens.colors.accent.copy(
        alpha = if (skinTokens.night) 0.86f else 0.82f,
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .let { mod ->
                with(surfaceProvider) {
                    mod.surfaceRole(
                        role = UiSurfaceRole.CHROME,
                        tokens = skinTokens,
                        shape = cardShape,
                        tint = if (skinTokens.capabilities.floatingChrome) skinTokens.colors.accent else Color.Unspecified,
                        active = false,
                    )
                }
            }
            .then(
                if (corners.spineStripeWidthDp > 0f) {
                    Modifier.drawWithContent {
                        drawContent()
                        val stripeW = corners.spineStripeWidthDp.dp.toPx()
                        val stripeX = if (corners.spineOnLeft) 0f else size.width - stripeW
                        drawRect(
                            color = spineColor,
                            topLeft = Offset(stripeX, 0f),
                            size = Size(stripeW, size.height),
                        )
                    }
                } else {
                    Modifier
                }
            ),
    ) {
        content()
    }
}
