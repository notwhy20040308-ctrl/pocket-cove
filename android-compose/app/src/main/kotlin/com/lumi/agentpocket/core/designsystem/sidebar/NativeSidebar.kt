package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class SidebarLayout { Drawer, Page, Split }
internal data class SidebarPosition(val left: Boolean, val height: Float)
internal data class SidebarMotion(val openMs: Int = 220, val closeMs: Int = 160)

internal fun sidebarDragProgress(progress: Float, deltaPx: Float, widthPx: Float, left: Boolean): Float =
    (progress + (if (left) deltaPx else -deltaPx) / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

@Composable
internal fun NativeSidebar(
    label: String, night: Boolean, palette: String, top: Dp, bottom: Dp,
    handleTop: Dp, handleBottom: Dp, showTab: Boolean,
    initialPosition: SidebarPosition, onPlace: (SidebarPosition) -> Unit,
    motion: SidebarMotion, openRequested: Boolean, consumeOpenRequest: () -> Unit,
    onEnter: () -> Unit, onDismissed: () -> Unit,
    content: @Composable (SidebarMaterial, close: (after: (() -> Unit)?) -> Unit) -> Unit
) {
    var position by remember { mutableStateOf(initialPosition) }
    var progress by remember { mutableFloatStateOf(0f) }
    var targetOpen by remember { mutableStateOf(false) }
    var entered by remember { mutableStateOf(false) }
    var draggingDrawer by remember { mutableStateOf(false) }
    var animation by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismissed)
    val material = sidebarMaterial(night, palette)
    val density = LocalDensity.current
    val navigationBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }

    fun enter() {
        if (!entered) {
            entered = true
            onEnter()
        }
    }
    fun settle(open: Boolean, afterClose: (() -> Unit)? = null) {
        animation?.cancel()
        targetOpen = open
        if (open) enter()
        animation = scope.launch {
            val end = if (open) 1f else 0f
            val duration = if (open) motion.openMs else motion.closeMs
            animate(progress, end, animationSpec = tween((abs(end - progress) * duration).roundToInt())) { v, _ ->
                progress = v
            }
            if (!open && entered) {
                entered = false
                dismissed()
                afterClose?.invoke()
            }
        }
    }
    LaunchedEffect(openRequested) {
        if (openRequested) {
            consumeOpenRequest()
            settle(true)
        }
    }
    BackHandler(enabled = targetOpen || progress > 0f) { settle(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val drawerBottom = sidebarDrawerBottomInset(bottom, navigationBottom)
        val drawer = placeSidebar(maxHeight, top, drawerBottom, position.height)
        val handleInset = maxOf(handleBottom, sidebarComposerClearance(navigationBottom))
        val handle = placeSidebar(maxHeight, handleTop, handleInset, position.height)
        val scrimHeight = (maxHeight - drawerBottom).coerceAtLeast(0.dp)
        if (progress > 0f && scrimHeight > 0.dp) {
            Box(Modifier.fillMaxWidth().height(scrimHeight).background(Color.Black.copy(alpha = .22f * progress))
                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { settle(false) })
        }
        val width = (maxWidth - 24.dp).coerceIn(0.dp, 400.dp)
        val left = position.left
        val space = maxWidth
        val widthPx = with(density) { width.toPx() }
        if ((progress > 0f || draggingDrawer) && drawer.height > 0.dp && width > 0.dp) {
            val gesture = rememberDraggableState { delta ->
                progress = sidebarDragProgress(progress, delta, widthPx, left)
            }
            Box(
                Modifier.absoluteOffset {
                    val origin = if (left) 0.dp else space - width
                    val travel = (1f - progress) * width * (if (left) -1f else 1f)
                    IntOffset((origin + travel).roundToPx(), drawer.panelTop.roundToPx())
                }
                    .size(width, drawer.height)
                    .draggable(
                        state = gesture,
                        orientation = Orientation.Horizontal,
                        enabled = targetOpen,
                        onDragStarted = {
                            animation?.cancel()
                            draggingDrawer = true
                        },
                        onDragStopped = { velocity ->
                            draggingDrawer = false
                            val openingVelocity = (if (left) velocity else -velocity) / density.density
                            settle(settleSidebar(true, progress, openingVelocity))
                        }
                    )
                    .then(material.panelSurface(floating = true, left = left))
                    .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { }
            ) {
                CompositionLocalProvider(LocalContentColor provides material.style.ink) {
                    ProvideTextStyle(material.body) { content(material) { settle(false, it) } }
                }
            }
        }
        if (showTab && !targetOpen && !draggingDrawer && handle.height >= 56.dp && width > 0.dp) {
            val hitWidth = EDGE_HANDLE_HIT_WIDTH_DP.dp
            val tabX = if (left) 0.dp else (space - hitWidth).coerceAtLeast(0.dp)
            SidebarHandle(
                Modifier.absoluteOffset { IntOffset(tabX.roundToPx(), handle.handleTop.roundToPx()) }
                    .systemGestureExclusion()
                    .graphicsLayer { alpha = (1f - progress * 5f).coerceIn(0f, 1f) },
                left, targetOpen, label, material, widthPx,
                with(density) { handle.handleTravel.toPx() }, with(density) { space.toPx() },
                position.height, progress, stop = { animation?.cancel() },
                pull = { enter(); progress = it }, settle = { settle(it) },
                move = { side, fraction -> position = SidebarPosition(side, fraction) }, persist = { onPlace(position) }
            )
        }
    }
}
