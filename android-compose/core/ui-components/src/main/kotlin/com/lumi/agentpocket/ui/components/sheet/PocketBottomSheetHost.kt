package com.lumi.agentpocket.ui.components.sheet

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.host.LocalUiDialogHost
import com.lumi.agentpocket.ui.contract.host.LocalUiOverlayPortal
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalEntry
import com.lumi.agentpocket.ui.contract.render.LocalUiSurfaceRenderState
import com.lumi.agentpocket.ui.contract.render.ObserveSurfaceResizeMotion
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Single skin-agnostic modal bottom sheet & Pad floating card host shared by ALL skins
 * (Liquid Glass, Paper Journal, Brushed Metal, and dynamic `v3:*` themes).
 *
 * Owns 100% of gesture physics, 3-anchor peek/expand/dismiss spring settling, 2-vsync
 * pre-roll entrance, short-travel synchronized tint/alpha entry, nested-scroll coordination
 * (disabled on Pad floating cards per ISS-358), and dual overlay-portal / dialog hosting.
 * Delegates 100% of visual appearance (scrim, shape, material surface, header decoration,
 * and optional verified window blur) to [provider] via `:core:ui-contract` hooks.
 */
@Composable
public fun PocketBottomSheetHost(
    onDismiss: () -> Unit,
    spec: UiBottomSheetSpec = UiBottomSheetSpec(),
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    val chromeSpec = remember(provider, tokens, spec) {
        provider.resolveSheetChromeSpec(tokens = tokens, spec = spec)
    }
    val configuration = LocalConfiguration.current
    val isPadFloatingCard = SheetPhysics.isPadFloatingCard(
        fullBleedTop = spec.fullBleedTop,
        screenWidthDp = configuration.screenWidthDp,
        supportsPadFloatingCard = chromeSpec.supportsPadFloatingCard,
    )
    val effectiveCornerRadius = SheetPhysics.resolveEffectiveCornerRadius(
        specCornerRadius = spec.cornerRadius,
        defaultTopCorner = chromeSpec.defaultTopCorner,
        isPadFloatingCard = isPadFloatingCard,
    )
    val sheetShape = remember(provider, tokens, spec, effectiveCornerRadius, isPadFloatingCard) {
        provider.resolveSheetShape(
            tokens = tokens,
            spec = spec,
            cornerRadius = effectiveCornerRadius,
            isPadFloatingCard = isPadFloatingCard,
        )
    }
    val effectiveSpec = remember(spec, effectiveCornerRadius) {
        if (spec.cornerRadius == effectiveCornerRadius) {
            spec
        } else {
            spec.copy(cornerRadius = effectiveCornerRadius)
        }
    }

    val reduceMotion by rememberUpdatedState(LocalUiRenderPolicy.current.reduceMotion)
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestInterceptBack by rememberUpdatedState(spec.interceptBackPress)
    val latestOnBackPress by rememberUpdatedState(spec.onBackPress)
    val animateEntranceOnMount = remember { spec.animateEntrance && !reduceMotion }
    val entranceTravelPx = with(LocalDensity.current) { spec.entranceTravel?.toPx() }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    var offsetPx by remember { mutableFloatStateOf(if (animateEntranceOnMount) Float.NaN else 0f) }
    var awaitingFirstDraw by remember { mutableStateOf(false) }
    var entryTint by remember { mutableFloatStateOf(1f) }
    var entryAlpha by remember { mutableFloatStateOf(1f) }
    var closing by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    fun animateOffsetTo(
        target: Float,
        initialVelocity: Float = 0f,
        waitForFirstDraw: Boolean = false,
        shortEntry: Boolean = false,
        onFinished: (() -> Unit)? = null,
    ) {
        settleJob?.cancel()
        val maxH = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        val start = if (offsetPx.isNaN()) maxH else offsetPx.coerceIn(0f, maxH)
        val clampedTarget = target.coerceIn(0f, maxH)
        if (reduceMotion) {
            awaitingFirstDraw = false
            offsetPx = clampedTarget
            onFinished?.invoke()
            return
        }
        awaitingFirstDraw = waitForFirstDraw
        if (shortEntry) {
            entryTint = SheetPhysics.resolveEnteringPanelTint(0f)
            entryAlpha = SheetPhysics.resolveEnteringPanelContentAlpha(0f)
        }
        settleJob = scope.launch {
            try {
                val effectiveMaxH: Float
                val effectiveStart: Float
                val effectiveTarget: Float
                if (waitForFirstDraw) {
                    // Park offscreen across 2 vsyncs so Dialog creation, first layout, and GPU upload
                    // complete before the entrance spring starts ticking at a clean t = 0 frame.
                    withFrameNanos { }
                    withFrameNanos { }
                    awaitingFirstDraw = false
                    val readyHeight = if (sheetHeightPx > 1f) sheetHeightPx else start
                    effectiveMaxH = readyHeight
                    effectiveStart = readyHeight
                    effectiveTarget = SheetPhysics.resolvePeekOffsetPx(readyHeight, spec.peekFraction)
                        .coerceIn(0f, readyHeight)
                    offsetPx = readyHeight
                } else {
                    effectiveMaxH = maxH
                    effectiveStart = start
                    effectiveTarget = clampedTarget
                }
                animate(
                    initialValue = effectiveStart,
                    targetValue = effectiveTarget,
                    initialVelocity = initialVelocity,
                    animationSpec = if (onFinished != null) {
                        tween(durationMillis = SHEET_DISMISS_MILLIS, easing = FastOutSlowInEasing)
                    } else if (shortEntry) {
                        SheetShortEntryAnimationSpec
                    } else {
                        spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        )
                    },
                ) { value, _ ->
                    val currentMax = if (sheetHeightPx > 1f) sheetHeightPx else effectiveMaxH
                    offsetPx = value.coerceIn(0f, currentMax)
                    if (shortEntry && effectiveStart > effectiveTarget) {
                        val p = (effectiveStart - value) / (effectiveStart - effectiveTarget)
                        entryTint = SheetPhysics.resolveEnteringPanelTint(p)
                        entryAlpha = SheetPhysics.resolveEnteringPanelContentAlpha(p)
                    }
                }
            } finally {
                if (shortEntry) {
                    entryTint = 1f
                    entryAlpha = 1f
                }
                if (waitForFirstDraw) awaitingFirstDraw = false
                onFinished?.invoke()
            }
        }
    }

    fun dismissWithAnimation(initialVelocity: Float = 0f) {
        if (closing) return
        closing = true
        val target = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        animateOffsetTo(target, initialVelocity.coerceAtLeast(0f)) {
            latestOnDismiss()
        }
    }

    fun settleSheet(velocityY: Float) {
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return
        when (
            val action = SheetPhysics.resolveSettleAction(
                currentOffsetPx = offsetPx,
                sheetHeightPx = sheetHeightPx,
                velocityY = velocityY,
                peekFraction = spec.peekFraction,
            )
        ) {
            SheetSettleAction.Dismiss -> dismissWithAnimation(velocityY)
            SheetSettleAction.Expand -> animateOffsetTo(0f, velocityY)
            is SheetSettleAction.Peek -> animateOffsetTo(action.targetOffsetPx, velocityY)
        }
    }

    val sheetNestedScroll = remember(spec.peekFraction) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy < 0f && offsetPx > 0.5f) {
                    awaitingFirstDraw = false
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtLeast(0f)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                if (dy > 0f && offsetPx > 0.5f) {
                    awaitingFirstDraw = false
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtMost(sheetHeightPx)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtMost(sheetHeightPx)
                    val consumedY = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    val handleDragState = rememberDraggableState { delta ->
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return@rememberDraggableState
        awaitingFirstDraw = false
        settleJob?.cancel()
        offsetPx = (offsetPx + delta).coerceIn(0f, sheetHeightPx)
    }

    val dialogHost = LocalUiDialogHost.current
    val activePortal = LocalUiOverlayPortal.current
    val hostInPortal = activePortal != null &&
        provider.canUseSheetOverlayPortal(tokens = tokens, spec = effectiveSpec)
    val effectiveContentColor = if (spec.contentColor != Color.Unspecified) {
        spec.contentColor
    } else {
        tokens.colors.inkPrimary
    }

    val sheetBody: @Composable () -> Unit = {
        Box(modifier = Modifier.fillMaxSize()) {
            // Dynamic Scrim
            Box(
                modifier = with(dialogHost) {
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = SheetPhysics.resolveScrimAlpha(
                                maxScrimAlpha = chromeSpec.maxScrimAlpha,
                                sheetHeightPx = sheetHeightPx,
                                offsetPx = offsetPx,
                                animateEntranceOnMount = animateEntranceOnMount,
                                entryTint = entryTint,
                            )
                        }
                        .background(chromeSpec.scrimColor)
                        .sheetScrimGuard()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { dismissWithAnimation() },
                        )
                },
            )

            var restingCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
            val restingRootPosition: (() -> Offset?)? = if (hostInPortal) {
                remember {
                    { restingCoordinates?.takeIf { it.isAttached }?.positionInRoot() }
                }
            } else {
                null
            }

            // Bottom Sheet / Pad Centered Floating Card Container (ISS-353)
            Box(
                modifier = Modifier
                    .align(if (isPadFloatingCard) Alignment.Center else Alignment.BottomCenter)
                    .then(
                        if (isPadFloatingCard) {
                            Modifier
                                .widthIn(max = spec.padMaxWidthDp)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 20.dp)
                                .heightIn(max = SheetPhysics.resolvePadMaxHeightDp(configuration.screenHeightDp))
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    )
                    .statusBarsPadding()
                    .then(
                        when {
                            spec.fullBleedTop -> Modifier.fillMaxHeight()
                            isPadFloatingCard -> Modifier
                            else -> Modifier.padding(top = chromeSpec.topInsetPadding)
                        },
                    )
                    .imePadding()
                    .then(if (hostInPortal) Modifier.onGloballyPositioned { restingCoordinates = it } else Modifier),
            ) {
                val sheetMotionMod = Modifier
                    .fillMaxWidth()
                    .then(if (spec.fullBleedTop) Modifier.fillMaxHeight() else Modifier)
                    .onSizeChanged { sz ->
                        val h = sz.height.toFloat()
                        if (h <= 1f) return@onSizeChanged
                        val oldHeight = sheetHeightPx
                        val firstMeasure = oldHeight <= 1f || offsetPx.isNaN()
                        sheetHeightPx = h
                        if (firstMeasure) {
                            if (animateEntranceOnMount) {
                                val resting = SheetPhysics.resolvePeekOffsetPx(h, spec.peekFraction)
                                offsetPx = SheetPhysics.resolveEntranceStartOffsetPx(h, resting, entranceTravelPx)
                                animateOffsetTo(
                                    target = resting,
                                    waitForFirstDraw = entranceTravelPx == null,
                                    shortEntry = entranceTravelPx != null,
                                )
                            } else {
                                offsetPx = SheetPhysics.resolvePeekOffsetPx(h, spec.peekFraction)
                            }
                        } else if (!closing) {
                            offsetPx = when {
                                awaitingFirstDraw || (oldHeight > 1f && offsetPx >= oldHeight - 1f) -> h
                                offsetPx <= 0.5f -> 0f
                                else -> offsetPx.coerceIn(0f, h)
                            }
                        }
                    }
                    .graphicsLayer {
                        if (offsetPx.isNaN()) {
                            alpha = 0f
                            translationY = 4000f
                        } else {
                            alpha = entryAlpha
                            translationY = offsetPx
                        }
                    }
                    // On wide landscape Pad floating modal cards, disable inner-scroll pull-to-dismiss
                    // so scrolling long lists/diffs to the top never accidentally closes the dialog (ISS-358).
                    .then(if (isPadFloatingCard) Modifier else Modifier.nestedScroll(sheetNestedScroll))

                val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
                var lastObservedImePx by remember { mutableIntStateOf(imeBottomPx) }
                var isSheetDragging by remember { mutableStateOf(false) }
                var isResizing by remember { mutableStateOf(false) }
                LaunchedEffect(imeBottomPx, isSheetDragging) {
                    if (isSheetDragging || imeBottomPx != lastObservedImePx) {
                        lastObservedImePx = imeBottomPx
                        isResizing = true
                        if (!isSheetDragging) {
                            delay(140L)
                            isResizing = false
                        }
                    } else if (isResizing) {
                        delay(140L)
                        isResizing = false
                    }
                }
                ObserveSurfaceResizeMotion(active = isResizing)
                val imeOpenProgress by animateFloatAsState(
                    targetValue = if (imeBottomPx > 0) 1f else 0f,
                    animationSpec = tween(durationMillis = if (reduceMotion) 0 else 260, easing = FastOutSlowInEasing),
                    label = "sheetImeOpen",
                )
                val resizeActivity by animateFloatAsState(
                    targetValue = if (isResizing) 1f else 0f,
                    animationSpec = tween(durationMillis = if (reduceMotion) 0 else 180),
                    label = "sheetResizeActivity",
                )
                val parentRenderState = LocalUiSurfaceRenderState.current
                val sheetRenderState = remember(parentRenderState, imeOpenProgress, resizeActivity, isResizing) {
                    parentRenderState.copy(
                        imeOpen = maxOf(parentRenderState.imeOpen, imeOpenProgress),
                        resizeActivity = maxOf(parentRenderState.resizeActivity, resizeActivity),
                        isResizing = parentRenderState.isResizing || isResizing,
                    )
                }

                val handleModifier = Modifier.draggable(
                    state = handleDragState,
                    orientation = Orientation.Vertical,
                    onDragStarted = { isSheetDragging = true },
                    onDragStopped = { velocity ->
                        isSheetDragging = false
                        settleSheet(velocity)
                    },
                )

                CompositionLocalProvider(
                    LocalContentColor provides effectiveContentColor,
                    LocalUiSurfaceRenderState provides sheetRenderState,
                ) {
                    val sheetSurfaceMod = with(provider) {
                        sheetMotionMod.sheetSurface(
                            tokens = tokens,
                            spec = effectiveSpec,
                            shape = sheetShape,
                            restingRootPosition = restingRootPosition,
                        )
                    }
                    Column(
                        modifier = sheetSurfaceMod
                            .semantics(mergeDescendants = false) { isTraversalGroup = true }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            )
                            .then(if (isPadFloatingCard) Modifier else Modifier.navigationBarsPadding()),
                    ) {
                        provider.SheetHeaderDecoration(
                            tokens = tokens,
                            spec = effectiveSpec,
                            isPadFloatingCard = isPadFloatingCard,
                            handleModifier = handleModifier,
                        )
                        content()
                    }
                }
            }
        }
    }

    val portalHost = if (hostInPortal) activePortal else null
    if (portalHost != null) {
        val portalEntryId = remember { "pocket-sheet-${System.identityHashCode(scope)}" }
        val portalContent: @Composable () -> Unit = {
            BackHandler(enabled = true) {
                if (latestInterceptBack && latestOnBackPress != null) {
                    latestOnBackPress?.invoke()
                } else {
                    dismissWithAnimation()
                }
            }
            sheetBody()
        }
        val entry = remember(portalEntryId) {
            UiOverlayPortalEntry(
                id = portalEntryId,
                anchorBoundsInRoot = null,
                offset = DpOffset.Zero,
                onDismiss = { dismissWithAnimation() },
                fullscreenModal = true,
                content = portalContent,
            )
        }
        entry.onDismiss = { dismissWithAnimation() }
        entry.content = portalContent
        DisposableEffect(portalHost, portalEntryId) {
            portalHost.upsert(entry)
            onDispose { portalHost.remove(portalEntryId) }
        }
    } else {
        dialogHost.SheetDialog(
            onDismissRequest = { dismissWithAnimation() },
            interceptBackPress = latestInterceptBack,
            onBackPress = latestOnBackPress,
        ) {
            provider.ProvideSheetWindowHostEffects(
                tokens = tokens,
                spec = effectiveSpec,
            ) {
                sheetBody()
            }
        }
    }
}

/**
 * Skin-agnostic modal close button delegating directly to [UiSurfaceProvider.SheetCloseButton]
 * with default CompositionLocal resolution for [tokens] and [provider].
 */
@Composable
public fun PocketSheetCloseButton(
    onClick: () -> Unit,
    contentDescription: String,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    provider.SheetCloseButton(
        tokens = tokens,
        contentDescription = contentDescription,
        onClick = onClick,
    )
}
