package com.lumi.agentpocket.skin.glass.river

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.ui.contract.render.LocalReadingSurface
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiSurfaceMotionGovernor
import com.lumi.agentpocket.ui.contract.render.UiRenderPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class RiverScene(val night: Boolean, val animated: Boolean) : RiverCurrent.Ink {
    val current = RiverCurrent(night)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var target: Canvas? = null

    fun observe(modifier: Modifier): Modifier = if (!animated) modifier else modifier.pointerInput(this) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                // Observe the primary contact without claiming taps, scrolling or long presses.
                val finger = event.changes.firstOrNull() ?: continue
                if (finger.pressed && (!finger.previousPressed || finger.position != finger.previousPosition)) {
                    current.ripple(finger.position.x, finger.position.y, !finger.previousPressed, density)
                }
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, reading: Boolean) {
        target = canvas
        try {
            current.draw(this, width, height, reading, !animated)
        } finally {
            target = null
        }
    }

    override fun dot(x: Float, y: Float, radius: Float, color: Int) {
        brush.color = color
        target?.drawCircle(x, y, radius, brush)
    }

    override fun stroke(x: Float, y: Float, x2: Float, y2: Float, width: Float, color: Int) {
        brush.color = color
        brush.strokeWidth = width
        target?.drawLine(x, y, x2, y2, brush)
    }
}

internal fun riverAnimated(policy: UiRenderPolicy, preview: Boolean, systemMotion: Boolean): Boolean =
    !preview && !policy.reduceMotion && policy.allowDecorativeAnimations && systemMotion

internal fun readingVeil(night: Boolean): Color =
    if (night) Color(0xB2030A22) else Color(0xBFF2F7FF)

@Composable
internal fun rememberRiverScene(night: Boolean, preview: Boolean = false): RiverScene {
    val policy = LocalUiRenderPolicy.current
    val animated = riverAnimated(policy, preview, ValueAnimator.areAnimatorsEnabled())
    return remember(night, animated) { RiverScene(night, animated) }
}

internal fun riverTextureSize(width: Int, height: Int): IntSize {
    val shortSide = minOf(width, height)
    if (shortSide <= 0) return IntSize.Zero
    val base = if (shortSide < 320) 160 else 384
    val longSide = (base * (maxOf(width, height).toFloat() / shortSide) / 32).roundToInt().coerceAtMost(32) * 32
    return if (width < height) IntSize(base, longSide) else IntSize(longSide, base)
}

/**
 * Static baked River sky texture (0fps invalidation) safe inside `bgKyantBackdrop` and shared
 * shell `GraphicsLayer` captures so live water currents/ripples never cascade full-screen blurs (ISS-445).
 */
@Composable
internal fun RiverStaticSky(
    night: Boolean,
    modifier: Modifier = Modifier,
) {
    var resolution by remember { mutableStateOf(IntSize.Zero) }
    var sky by remember(night) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(resolution, night) {
        val size = resolution
        if (size == IntSize.Zero) return@LaunchedEffect
        if (sky != null) delay(140) // keep the old image during window drags and keyboard transitions
        sky = withContext(Dispatchers.Default) {
            val pixels = RiverLight.bake(size.width, size.height, night)
            Bitmap.createBitmap(pixels, size.width, size.height, Bitmap.Config.ARGB_8888)
                .apply { prepareToDraw() }.asImageBitmap()
        }
    }
    Canvas(
        modifier.fillMaxSize().onSizeChanged {
            resolution = riverTextureSize(it.width, it.height)
        },
    ) {
        val backdrop = sky
        if (backdrop == null) {
            drawRect(if (night) Color(0xFF0A122F) else Color(0xFFDCE8FF))
        } else {
            drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
        }
    }
}

/**
 * Animated River water currents & touch ripples rendered OUTSIDE `LayerBackdrop` / `HazeState`
 * capture layers inside an isolated zero-FBO `graphicsLayer {}` RenderNode so currents flow
 * continuously during scroll without cascading backdrop invalidations (ISS-445 / P-46I).
 */
@Composable
internal fun RiverCurrentOverlay(
    scene: RiverScene,
    modifier: Modifier = Modifier,
) {
    val owner = LocalLifecycleOwner.current
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val reading by rememberUpdatedState(LocalReadingSurface.current)
    var frame by remember(scene) { mutableIntStateOf(0) }
    LaunchedEffect(scene, owner, tablet) {
        if (!scene.animated) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = 0L
            scene.current.clearRipples()
            while (true) {
                withFrameNanos { now ->
                    if (!UiSurfaceMotionGovernor.isAnySurfaceResizing) {
                        if (last != 0L) scene.current.advance((now - last) / 1_000_000_000f, reading)
                        frame++
                    }
                    last = now
                }
                delay(when {
                    reading && !scene.current.rippling() -> 65L
                    tablet -> 45L
                    else -> 27L
                })
            }
        }
    }
    Canvas(modifier.fillMaxSize().graphicsLayer {}) {
        @Suppress("UNUSED_VARIABLE") val drawingFrame = frame
        scene.draw(drawContext.canvas.nativeCanvas, size.width, size.height, reading)
        if (reading) drawRect(readingVeil(scene.night))
    }
}

@Composable
internal fun RiverBackdrop(scene: RiverScene) {
    Box(Modifier.fillMaxSize()) {
        RiverStaticSky(night = scene.night)
        RiverCurrentOverlay(scene = scene)
    }
}
