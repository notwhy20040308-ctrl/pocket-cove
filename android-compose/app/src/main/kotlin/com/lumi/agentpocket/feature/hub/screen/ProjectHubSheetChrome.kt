package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal class HubSheetDragController(
    val handleDragState: DraggableState,
    val nestedScroll: NestedScrollConnection,
    val settleAfterDrag: (Float) -> Unit,
)

@Composable
internal fun rememberHubSheetDragController(
    visible: Boolean,
    scope: CoroutineScope,
    hiddenFraction: Animatable<Float, AnimationVector1D>,
    readSheetHeightPx: () -> Float,
    onDismiss: () -> Unit,
): HubSheetDragController {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestReadHeight by rememberUpdatedState(readSheetHeightPx)

    fun snapOffset(next: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val h = latestReadHeight()
            if (h > 1f) hiddenFraction.snapTo((next / h).coerceIn(0f, 1f))
        }
    }

    fun settleAfterDrag(velocityY: Float) {
        val h = latestReadHeight()
        if (!visible || h <= 1f) return
        if (velocityY > 1100f || hiddenFraction.value > 0.24f) {
            latestOnDismiss()
        } else {
            scope.launch {
                hiddenFraction.animateTo(
                    targetValue = 0f,
                    initialVelocity = velocityY / h,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
        }
    }

    val handleDragState = rememberDraggableState { delta ->
        val h = latestReadHeight()
        if (!visible || h <= 1f) return@rememberDraggableState
        val next = (hiddenFraction.value * h + delta).coerceIn(0f, h)
        snapOffset(next)
    }

    val nestedScroll = rememberHubSheetNestedScroll(
        visible = visible,
        readSheetHeightPx = { latestReadHeight() },
        readHiddenFraction = { hiddenFraction.value },
        snapOffset = ::snapOffset,
        settleAfterDrag = ::settleAfterDrag
    )

    return HubSheetDragController(
        handleDragState = handleDragState,
        nestedScroll = nestedScroll,
        settleAfterDrag = ::settleAfterDrag
    )
}

@Composable
internal fun rememberHubSheetNestedScroll(
    visible: Boolean,
    readSheetHeightPx: () -> Float,
    readHiddenFraction: () -> Float,
    snapOffset: (Float) -> Unit,
    settleAfterDrag: (Float) -> Unit,
): NestedScrollConnection {
    val latestReadHeight by rememberUpdatedState(readSheetHeightPx)
    val latestReadHidden by rememberUpdatedState(readHiddenFraction)
    val latestSnap by rememberUpdatedState(snapOffset)
    val latestSettle by rememberUpdatedState(settleAfterDrag)
    return remember(visible) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val h = latestReadHeight()
                if (!visible || h <= 1f || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                val cur = latestReadHidden() * h
                if (cur > 0.5f && dy != 0f) {
                    val next = (cur + dy).coerceIn(0f, h)
                    val consumed = next - cur
                    latestSnap(next)
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val h = latestReadHeight()
                if (!visible || h <= 1f || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    val cur = latestReadHidden() * h
                    val next = (cur + dy).coerceIn(0f, h)
                    val consumedY = next - cur
                    latestSnap(next)
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val h = latestReadHeight()
                if (!visible || h <= 1f) return Velocity.Zero
                if (latestReadHidden() * h > 0.5f) {
                    latestSettle(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val h = latestReadHeight()
                if (!visible || h <= 1f) return Velocity.Zero
                if (latestReadHidden() * h > 0.5f) {
                    latestSettle(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }
}

@Composable
internal fun ProjectHubSheetSurface(
    visible: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    @Suppress("UNUSED_PARAMETER") paperPageColor: Color,
    @Suppress("UNUSED_PARAMETER") inkMain: Color,
    @Suppress("UNUSED_PARAMETER") accent: Color,
    dragController: HubSheetDragController,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val skinTokens = rememberAdaptiveSheetTokens(night = night, palette = palette).skinTokens
    val topCorner = skinTokens.sheetTopCorner
    val sheetShape = RoundedCornerShape(topStart = topCorner, topEnd = topCorner)
    val hasWindowBlur = LocalRenderPolicy.current.allowWindowBlur && skinTokens.supportsLiveBackdrop
    val handleColor = if (skinTokens.floatingChrome) {
        skinTokens.inkPrimary.copy(alpha = if (night) 0.30f else 0.22f)
    } else {
        skinTokens.divider
    }
    val sheetMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .sheetBackdropSurface(
                tokens = skinTokens,
                shape = sheetShape,
                hasWindowBlur = hasWindowBlur,
            )
            .navigationBarsPadding()
    }
    Column(modifier = sheetMod) {
        if (skinTokens.showEditorialDoubleRules) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(skinTokens.accent.copy(alpha = if (night) 0.72f else 0.85f))
            )
        }
        HubSheetDragHandle(visible = visible, dragController = dragController) {
            Box(
                modifier = Modifier
                    .size(width = 38.dp, height = 4.dp)
                    .clip(skinTokens.chipShape)
                    .background(handleColor)
            )
        }
        content()
    }
}

@Composable
private fun HubSheetDragHandle(
    visible: Boolean,
    dragController: HubSheetDragController,
    bar: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .then(
                if (visible) {
                    Modifier.draggable(
                        state = dragController.handleDragState,
                        orientation = Orientation.Vertical,
                        onDragStopped = { velocity -> dragController.settleAfterDrag(velocity) }
                    )
                } else {
                    Modifier
                }
            )
    ) {
        bar()
    }
}
