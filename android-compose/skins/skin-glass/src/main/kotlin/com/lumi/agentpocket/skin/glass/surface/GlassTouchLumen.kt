package com.lumi.agentpocket.skin.glass.surface
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure deterministic optical parameter bundle for fingertip touch illumination on Liquid Glass surfaces (ISS-282).
 * Kept strictly pure (zero [GlassProbe] hits) for deterministic legibility & safety-ceiling tests.
 */
public data class GlassTouchLumenSpec(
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

public fun resolveGlassTouchLumenSpec(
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

public data class GlassTouchLumenLayers(val input: Modifier, val light: Modifier)

/**
 * Pure allocation gate for fingertip touch illumination on chat bubbles (ISS-356):
 * - Paper skin (`paper == true`) and disabled surfaces NEVER allocate or hit `GlassProbe`.
 * - API < 33 (Android 12 / MatePad 11) and non-`FULL_OPTICAL` tiers skip per-bubble
 *   `CoroutineScope`/`Animatable`/`pointerInput`/radial-gradient draw churn during fast scroll.
 * - API 33+ `FULL_OPTICAL` phones keep full fingertip touch illumination.
 */
public fun shouldAllocateGlassTouchLumen(
    enabled: Boolean,
    paper: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
    fullOpticalBackdrop: Boolean = true,
): Boolean = enabled &&
    !paper &&
    fullOpticalBackdrop &&
    (sdkInt == 0 || sdkInt >= Build.VERSION_CODES.TIRAMISU)

@Composable
public fun rememberGlassTouchLumenLayers(
    shape: Shape,
    night: Boolean,
    accent: Color,
    enabled: Boolean,
    paper: Boolean,
    bodyGlowScale: Float = 1f
): GlassTouchLumenLayers {
    val fullOpticalBackdrop = LocalUiRenderPolicy.current.backdropMode == UiBackdropMode.FULL_OPTICAL
    if (!shouldAllocateGlassTouchLumen(enabled = enabled, paper = paper, fullOpticalBackdrop = fullOpticalBackdrop)) {
        return GlassTouchLumenLayers(Modifier, Modifier)
    }
    val spec = resolveGlassTouchLumenSpec(night = night, enabled = enabled, paper = paper)
    if (!spec.enabled) return GlassTouchLumenLayers(Modifier, Modifier)
    LocalUiSkinDiagnosticHook.current.onSkinRenderHit("glassTouchLumen")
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

public data class GlassChromeIndication(val ink: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): Modifier.Node = object : Modifier.Node(), DrawModifierNode {
        private var active by mutableStateOf(false)
        private val wash = Brush.radialGradient(
            0f to ink.copy(alpha = 0.19f),
            0.45f to ink.copy(alpha = 0.15f),
            0.75f to ink.copy(alpha = 0.06f),
            1f to ink.copy(alpha = 0f),
            center = Offset.Zero,
            radius = 1f,
        )

        override fun onAttach() {
            val interactions = mutableSetOf<Interaction>()
            coroutineScope.launch {
                interactionSource.interactions.collect {
                    when (it) {
                        is PressInteraction.Press, is FocusInteraction.Focus, is HoverInteraction.Enter -> interactions.add(it)
                        is PressInteraction.Release -> interactions.remove(it.press)
                        is PressInteraction.Cancel -> interactions.remove(it.press)
                        is FocusInteraction.Unfocus -> interactions.remove(it.focus)
                        is HoverInteraction.Exit -> interactions.remove(it.enter)
                    }
                    active = interactions.isNotEmpty()
                }
            }
        }

        override fun onDetach() {
            active = false
        }

        override fun ContentDrawScope.draw() {
            if (active) {
                withTransform({
                    translate(center.x, center.y)
                    scale(size.width / 2f, size.height / 2f, Offset.Zero)
                }) { drawCircle(wash, radius = 1f, center = Offset.Zero) }
            }
            drawContent()
        }
    }
}
