package com.lumi.agentpocket

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
internal fun RuntimeTransition(value: String, modifier: Modifier = Modifier, content: @Composable (String) -> Unit) {
    if (LocalReduceMotion.current || !canRunDecorativeMotionInForeground()) {
        Box(modifier) { content(value) }
    } else {
        val offset = with(LocalDensity.current) { 4.dp.roundToPx() }
        AnimatedContent(value, modifier, transitionSpec = {
            (fadeIn(tween(160)) + slideInVertically(tween(160)) { offset })
                .togetherWith(fadeOut(tween(100)))
        }, label = "Runtime title") { content(it) }
    }
}

@Composable
internal fun RuntimeIndicator(tint: Color, running: Boolean, clock: Boolean = false, modifier: Modifier = Modifier) {
    val motion = rememberVisibleDecorativeMotion(running && !clock)
    val phase = rememberDecorativePhase(motion.enabled, 1100)
    Canvas(modifier.size(12.dp).then(motion.modifier)) {
        val r = size.minDimension / 2f
        if (clock) {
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
internal fun RuntimeTrack(tint: Color, fraction: Float?, scanning: Boolean, modifier: Modifier = Modifier) {
    val motion = rememberVisibleDecorativeMotion(scanning && fraction == null)
    val phase = rememberDecorativePhase(motion.enabled, 2300, repeatMode = RepeatMode.Restart, easing = LinearEasing)
    Canvas(modifier.height(1.5.dp).then(motion.modifier)) {
        drawRect(tint.copy(alpha = .14f))
        if (fraction != null) {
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
