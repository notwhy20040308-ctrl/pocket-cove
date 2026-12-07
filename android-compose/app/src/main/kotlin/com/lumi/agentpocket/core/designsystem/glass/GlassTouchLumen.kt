package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure deterministic optical parameter bundle for fingertip touch illumination on Liquid Glass surfaces (ISS-282).
 * Kept strictly pure (zero [GlassProbe] hits) for deterministic legibility & safety-ceiling tests.
 */
internal data class GlassTouchLumenSpec(
    val enabled: Boolean,
    val coreAlpha: Float,
    val haloAlpha: Float,
    val rimCoreAlpha: Float,
    val rimHaloAlpha: Float,
    val glowRadiusDp: Float,
    val rimRadiusDp: Float,
    val rimStrokeWidthDp: Float,
    val pressInMs: Int,
    val releaseOutMs: Int
)

internal fun resolveGlassTouchLumenSpec(
    night: Boolean,
    enabled: Boolean = true,
    paper: Boolean = false
): GlassTouchLumenSpec {
    if (!enabled || paper) {
        return GlassTouchLumenSpec(
            enabled = false,
            coreAlpha = 0f,
            haloAlpha = 0f,
            rimCoreAlpha = 0f,
            rimHaloAlpha = 0f,
            glowRadiusDp = 0f,
            rimRadiusDp = 0f,
            rimStrokeWidthDp = 0f,
            pressInMs = 0,
            releaseOutMs = 0
        )
    }
    return GlassTouchLumenSpec(
        enabled = true,
        coreAlpha = if (night) 0.14f else 0.20f,
        haloAlpha = if (night) 0.085f else 0.10f,
        rimCoreAlpha = if (night) 0.48f else 0.46f,
        rimHaloAlpha = if (night) 0.26f else 0.24f,
        glowRadiusDp = 116f,
        rimRadiusDp = 88f,
        rimStrokeWidthDp = 1.15f,
        pressInMs = 110,
        releaseOutMs = 320
    )
}

/**
 * Liquid Glass fingertip touch illumination modifier (ISS-282):
 * - Strictly Liquid Glass only: returns `this` immediately when [enabled] is false or [paper] is true
 *   (zero pointer listener, zero animation allocation, zero [GlassProbe] hits on Paper Journal).
 * - Observes pointer position on [PointerEventPass.Initial] without consuming any pointer changes so
 *   clicks, long-presses, links, text selection, and scrolling stay 100% undisturbed.
 * - Draws a localized radial micro-glow plus a specular edge catchlight strictly within [shape]'s
 *   outline without adding a `clip(shape)` layer (preserving ISS-250 tall-bubble descendant hit tests).
 */
@Composable
fun Modifier.glassTouchLumen(
    shape: Shape,
    night: Boolean,
    accent: Color,
    enabled: Boolean = true,
    paper: Boolean = false
): Modifier {
    val layers = rememberGlassTouchLumenLayers(shape, night, accent, enabled, paper)
    return this.then(layers.input).then(layers.light)
}

internal data class GlassTouchLumenLayers(val input: Modifier, val light: Modifier)

@Composable
internal fun rememberGlassTouchLumenLayers(
    shape: Shape,
    night: Boolean,
    accent: Color,
    enabled: Boolean,
    paper: Boolean,
    bodyGlowScale: Float = 1f
): GlassTouchLumenLayers {
    val spec = resolveGlassTouchLumenSpec(night = night, enabled = enabled, paper = paper)
    if (!spec.enabled) return GlassTouchLumenLayers(Modifier, Modifier)
    if (TRACE_GLASS) GlassProbe.hit("glassTouchLumen")
    val fastShape = remember(shape) { resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp) }

    val scope = rememberCoroutineScope()
    val intensity = remember { Animatable(0f) }
    var touchPos by remember { mutableStateOf(Offset.Unspecified) }
    var animJob by remember { mutableStateOf<Job?>(null) }

    val input = Modifier.pointerInput(spec.pressInMs, spec.releaseOutMs) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touchPos = down.position
            animJob?.cancel()
            animJob = scope.launch {
                intensity.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = spec.pressInMs, easing = FastOutSlowInEasing)
                )
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) break
                    touchPos = change.position
                }
            } finally {
                animJob?.cancel()
                animJob = scope.launch {
                    intensity.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = spec.releaseOutMs, easing = FastOutSlowInEasing)
                    )
                }
            }
        }
    }
    val light = Modifier.drawWithContent {
        drawContent()
        val level = intensity.value
        val center = touchPos
        if (level > 0.004f && center.isSpecified) {
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val resolvedAccent = if (accent != Color.Unspecified && accent.alpha > 0.01f) {
                accent
            } else {
                Color(0xFF60A5FA)
            }
            val glowRadius = spec.glowRadiusDp.dp.toPx()
            val rimRadius = spec.rimRadiusDp.dp.toPx()
            val coreColor = if (night) Color(0xFFF8FAFF) else Color.White

            val surfaceGlow = Brush.radialGradient(
                0.00f to coreColor.copy(alpha = spec.coreAlpha * level * bodyGlowScale),
                0.46f to resolvedAccent.copy(alpha = spec.haloAlpha * level * bodyGlowScale),
                1.00f to Color.Transparent,
                center = center,
                radius = glowRadius
            )
            drawOutline(outline = outline, brush = surfaceGlow)

            val rimCatchlight = Brush.radialGradient(
                0.00f to Color.White.copy(alpha = spec.rimCoreAlpha * level),
                0.52f to resolvedAccent.copy(alpha = spec.rimHaloAlpha * level),
                1.00f to Color.Transparent,
                center = center,
                radius = rimRadius
            )
            drawOutline(
                outline = outline,
                brush = rimCatchlight,
                style = Stroke(width = spec.rimStrokeWidthDp.dp.toPx())
            )
        }
    }
    return GlassTouchLumenLayers(input, light)
}
