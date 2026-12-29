package com.lumi.agentpocket

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

internal fun runtimeTransitionKey(value: String, timerId: String?): String =
    timerId?.let { "timer:$it" } ?: "title:$value"

@Composable
internal fun RuntimeTransition(value: String, modifier: Modifier = Modifier, timerId: String? = null, content: @Composable (String) -> Unit) {
    val transitionKey = runtimeTransitionKey(value, timerId)
    if (LocalReduceMotion.current || !canRunDecorativeMotionInForeground()) {
        Box(modifier) { content(value) }
    } else {
        val offset = with(LocalDensity.current) { 4.dp.roundToPx() }
        // A ticking label keeps one target. Only a different timer or headline swaps content.
        val target = remember(transitionKey) { transitionKey to value }
        AnimatedContent(target, modifier, transitionSpec = {
            (fadeIn(tween(160)) + slideInVertically(tween(160)) { offset })
                .togetherWith(fadeOut(tween(100)))
        }, label = "Runtime title") { (key, initial) ->
            content(if (key == transitionKey) value else initial)
        }
    }
}

@Composable
internal fun RuntimeIndicator(tint: Color, running: Boolean, clock: Boolean = false, modifier: Modifier = Modifier, compacting: Boolean = false) {
    val motion = rememberVisibleDecorativeMotion(compacting || running && !clock)
    val phase = rememberDecorativePhase(motion.enabled, if (compacting) 1600 else 1100)
    Canvas(modifier.size(12.dp).then(motion.modifier)) {
        val r = size.minDimension / 2f
        if (compacting) {
            val spread = r * .32f * (1f - (phase?.value ?: 1f))
            for (index in 0..1) {
                val side = if (index == 0) -1f else 1f
                for (layer in 0..1) {
                    val tip = center + Offset(side * (r * (.09f + .35f * layer) + spread), 0f)
                    val ink = tint.copy(alpha = if (layer == 0) 1f else .58f)
                    val dx = side * r * .30f
                    drawLine(ink, tip, tip + Offset(dx, -r * .56f), 1.2.dp.toPx())
                    drawLine(ink, tip, tip + Offset(dx, r * .56f), 1.2.dp.toPx())
                }
            }
        } else if (clock) {
            drawArc(tint, -90f, 285f, false, style = Stroke(1.4.dp.toPx()))
            drawLine(tint, center, center - Offset(0f, r * .65f), 1.dp.toPx())
            drawLine(tint, center, center + Offset(r * .46f, r * .22f), 1.dp.toPx())
        } else {
            val glow = phase?.value ?: .5f
            if (running) drawCircle(tint.copy(alpha = .12f + .2f * glow), r * (.7f + .3f * glow))
            drawCircle(tint, r * .47f)
        }
    }
}

@Composable
internal fun RuntimeTrack(tint: Color, fraction: Float?, scanning: Boolean, modifier: Modifier = Modifier, converging: Boolean = false) {
    val motion = rememberVisibleDecorativeMotion(converging || scanning && fraction == null)
    val phase = rememberDecorativePhase(motion.enabled, if (converging) 1900 else 2300, repeatMode = RepeatMode.Restart, easing = LinearEasing)
    Canvas(modifier.height(1.5.dp).then(motion.modifier)) {
        drawRect(tint.copy(alpha = .14f))
        if (converging && size.width > 0f) {
            val p = phase?.value ?: 1f
            val radius = .24f * size.width
            for (index in 0..1) {
                val side = if (index == 0) -1f else 1f
                val x = center.x * (1f + side * (1f - p))
                val alpha = if (phase == null) .26f else .7f * kotlin.math.sin(Math.PI * p).toFloat()
                drawRect(Brush.horizontalGradient(
                    listOf(Color.Transparent, tint.copy(alpha = alpha), Color.Transparent),
                    x - radius, x + radius
                ))
            }
        } else if (fraction != null) {
            drawRect(tint.copy(alpha = .85f), size = size.copy(width = size.width * fraction.coerceIn(0f, 1f)))
        } else if (scanning && size.width > 0f) {
            val x = ((phase?.value ?: .5f) * 1.7f - .35f) * size.width
            drawRect(Brush.horizontalGradient(
                listOf(Color.Transparent, tint.copy(alpha = .9f), Color.Transparent),
                x - .35f * size.width, x + .35f * size.width
            ))
        }
    }
}
