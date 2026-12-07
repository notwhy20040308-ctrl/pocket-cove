package com.lumi.agentpocket

import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.pocket.theme.ScalarWasm
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun <T> pocketPresentation(presets: List<T>, fallback: T): T {
    val pack = LocalPocketPack.current ?: return fallback
    val viewport = LocalConfiguration.current
    val index = remember(pack.digest, viewport.screenWidthDp, viewport.screenHeightDp, presets.size) {
        pocketModulePreset(pack, viewport.screenWidthDp, viewport.screenHeightDp, presets.size)
    }
    return index?.let(presets::get) ?: fallback
}

/** Place inside the surface's clip, after its static material and before native content. */
@Composable
internal fun Modifier.pocketModuleEffect(
    pack: PocketPack,
    projection: PackSlotProjection,
    dark: Boolean,
    dispatch: (PackIntent) -> Boolean
): Modifier {
    val effect = remember(pack, projection.slot) {
        PocketModuleEffects.resolve(pack, projection.slot)
    } ?: return this

    var measured by remember { mutableStateOf(IntSize.Zero) }
    val measuredModifier = this.onSizeChanged { measured = it }
    val density = LocalDensity.current
    val plan = with(density) {
        PocketModuleEffects.plan(effect, measured.width.toDp().value.toInt(), measured.height.toDp().value.toInt(), dark)
    } ?: return measuredModifier

    val state = remember(pack.digest, effect, projection.contentId) { mutableIntStateOf(0) }
    val phase = if (plan.animate && !LocalReduceMotion.current) {
        val animatedPhase = remember(pack.digest, effect, projection.contentId) { mutableIntStateOf(0) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(animatedPhase, lifecycle) {
            val scale = coroutineContext[MotionDurationScale]
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { scale?.scaleFactor ?: 1f }.collectLatest { durationScale ->
                    if (durationScale <= 0f) return@collectLatest
                    val start = withFrameNanos { it }
                    try {
                        while (true) {
                            delay(50)
                            animatedPhase.intValue = withFrameNanos { now ->
                                val cycles = (now - start) / (4_000_000_000.0 * durationScale)
                                ((cycles % 1.0) * 256).toInt()
                            }
                        }
                    } finally {
                        animatedPhase.intValue = 0
                    }
                }
            }
        }
        animatedPhase
    } else null

    val surface = effect.surface
    val background = if (surface == null) measuredModifier else measuredModifier.drawWithCache {
        val width = size.width
        val height = size.height
        val columnWidth = width / plan.columns
        val rowHeight = height / plan.rows
        val renderPhase = phase?.intValue ?: 0
        val renderState = if (surface.usesParameter(3)) state.intValue else 0
        val colors = IntArray(plan.columns * plan.rows) { index ->
            val argb = surface.call(index % plan.columns, index / plan.columns, renderPhase, renderState)
            PocketModuleEffects.cellColor(argb, plan.alphaLimit)
        }
        onDrawBehind {
            clipRect {
                for (index in colors.indices) {
                    if (colors[index] ushr 24 == 0) continue
                    val column = index % plan.columns
                    val row = index / plan.columns
                    val left = column * columnWidth
                    val top = row * rowHeight
                    val right = if (column + 1 == plan.columns) width else (column + 1) * columnWidth
                    val bottom = if (row + 1 == plan.rows) height else (row + 1) * rowHeight
                    drawRect(Color(colors[index]), Offset(left, top), Size(right - left, bottom - top))
                }
            }
        }
    }

    val gesture = effect.gesture ?: return background
    if (!plan.drag) return background
    val view = LocalView.current
    val inputBounds = remember { ModuleInputBounds() }
    val currentProjection by rememberUpdatedState(projection)
    val currentDispatch by rememberUpdatedState(dispatch)
    return background.onGloballyPositioned { inputBounds.coordinates = it }.pointerInput(state, view) {
        // Final observes consumption from both native children and scrolling ancestors in Main.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            // Text selection and ordinary click targets consume DOWN before deciding whether a drag starts.
            if (down.type != PointerType.Touch || currentEvent.changes.size != 1) {
                return@awaitEachGesture
            }
            val start = down.position
            if (!size.contains(start) || inputBounds.nearSystemEdge(view, start, 24.dp.toPx())) {
                return@awaitEachGesture
            }
            val owner = currentProjection
            val slop = viewConfiguration.touchSlop
            var last = start
            var dragging = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                    if (change.id != down.id || !size.contains(change.position)) break
                    if (change.isConsumed && (change.pressed || !dragging)) break
                    val latest = currentProjection
                    if (latest.slot != owner.slot || latest.contentId != owner.contentId) break
                    val delta = change.position - start
                    if (abs(delta.y) > slop && abs(delta.y) >= abs(delta.x)) break
                    if (!change.pressed) {
                        if (dragging && PocketModuleEffects.isHorizontalDrag(delta.x, delta.y, slop)) {
                            val result = gesture.sample(change.position, size, PocketModuleEffects.Up, state.intValue)
                            state.intValue = PocketModuleEffects.state(result)
                            dragging = false
                            val intent = PocketModuleEffects.releaseIntent(result, owner, latest)
                            // An accepted release has already passed through native gesture handling.
                            if (intent != null && currentDispatch(intent)) change.consume()
                        }
                        break
                    }
                    if (!dragging) {
                        if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        if (!PocketModuleEffects.isHorizontalDrag(delta.x, delta.y, slop)) continue
                        state.intValue = PocketModuleEffects.state(
                            gesture.sample(start, size, PocketModuleEffects.Down, state.intValue)
                        )
                        dragging = true
                    }
                    if (change.position != last) {
                        last = change.position
                        state.intValue = PocketModuleEffects.state(
                            gesture.sample(last, size, PocketModuleEffects.Move, state.intValue)
                        )
                        if (state.intValue != 0) change.consume()
                    }
                }
            } finally {
                if (dragging && size.width > 0 && size.height > 0) {
                    state.intValue = PocketModuleEffects.state(
                        gesture.sample(last, size, PocketModuleEffects.Cancel, state.intValue)
                    )
                }
            }
        }
    }
}

private fun IntSize.contains(position: Offset): Boolean =
    position.x >= 0f && position.x < width && position.y >= 0f && position.y < height

private fun ScalarWasm.Function.sample(position: Offset, size: IntSize, kind: Int, prior: Int): Int =
    call(
        PocketModuleEffects.normalized(position.x, size.width),
        PocketModuleEffects.normalized(position.y, size.height),
        kind,
        prior
    )

private class ModuleInputBounds {
    var coordinates: LayoutCoordinates? = null

    fun nearSystemEdge(view: View, down: Offset, backGutter: Float): Boolean {
        val layout = coordinates?.takeIf { it.isAttached } ?: return true
        val insets = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemGestures())
        val point = layout.localToWindow(down)
        val left = maxOf(backGutter, (insets?.left ?: 0).toFloat())
        val right = maxOf(backGutter, (insets?.right ?: 0).toFloat())
        val root = view.rootView
        return point.x < left || point.x >= root.width - right ||
            point.y < (insets?.top ?: 0) || point.y >= root.height - (insets?.bottom ?: 0)
    }
}
