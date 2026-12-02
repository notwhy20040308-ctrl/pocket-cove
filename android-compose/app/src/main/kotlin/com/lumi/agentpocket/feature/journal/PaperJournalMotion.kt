package com.lumi.agentpocket

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.abs
import kotlin.math.sign

internal object PaperMotion {
    const val stampDuration = 144
    val ribbonSpring = spring(dampingRatio = .96f, stiffness = 900f, visibilityThreshold = .5f)
    val release = CubicBezierEasing(.20f, .72f, .24f, 1f)

    fun crease(elapsedMs: Float, expanding: Boolean): Float {
        val q = (elapsedMs - if (expanding) 0f else 64f) / 96f
        return minOf(3f * q, 1.5f * (1f - q)).coerceIn(0f, 1f)
    }

    fun ink(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return if (p <= 1f / 3f) .30f * p else .10f - .09f * (p - 1f / 3f)
    }

    fun drag(distance: Float, threshold: Float): Float {
        val free = threshold * .65f
        return sign(distance) * (minOf(abs(distance), free) + .78f * (abs(distance) - free).coerceAtLeast(0f))
    }
}

@Composable
internal fun paperBookmarkEnter(fromTop: Boolean = false): androidx.compose.animation.EnterTransition {
    val travel = with(LocalDensity.current) { 3.dp.roundToPx() } * if (fromTop) -1 else 1
    return fadeIn(tween(120)) + slideInVertically(spring(.96f, 900f, IntOffset(1, 1))) { travel }
}

@Composable
internal fun paperBookmarkExit(toTop: Boolean = false): androidx.compose.animation.ExitTransition {
    val travel = with(LocalDensity.current) { 3.dp.roundToPx() } * if (toTop) -1 else 1
    return fadeOut(tween(90)) + slideOutVertically(spring(.96f, 900f, IntOffset(1, 1))) { travel }
}

internal fun Modifier.paperFoldLine(night: Boolean, intensity: () -> Float) = drawBehind {
    val amount = intensity()
    if (amount > 0f) {
        val line = Size(size.width, 1f)
        drawRect(JournalPaper.shadowInk(night).copy(alpha = amount * if (night) .32f else .12f),
            Offset(0f, size.height - 2f), line)
        drawRect(Color(0xFFFFFCF3).copy(alpha = amount * if (night) .09f else .26f),
            Offset(0f, size.height - 1f), line)
    }
}

private fun Modifier.inkEdge(ink: Color, alpha: () -> Float) = drawWithContent {
    drawContent()
    val coverage = alpha()
    val width = 1.dp.toPx()
    if (coverage > 0f && size.minDimension > width) {
        drawRoundRect(ink.copy(alpha = coverage), Offset(width / 2, width / 2),
            Size(size.width - width, size.height - width), CornerRadius(4.dp.toPx()), style = Stroke(width))
    }
}

internal class PaperPrintObservation<T>(private var previous: T) {
    fun update(current: T, shouldPrint: (T, T) -> Boolean): Boolean {
        val print = shouldPrint(previous, current)
        previous = current
        return print
    }
}

internal fun printsFinalReply(previous: String, current: String) =
    current == "final" && (previous == "running" || previous == "streaming")

// A new control, message or resumed screen starts from its current business value.
@Composable
private fun <T> printProgress(identity: Any, value: T, shouldPrint: (T, T) -> Boolean): State<Float>? {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return null
    val progress = remember(identity) { Animatable(0f) }
    val observed = remember(identity) { PaperPrintObservation(value) }
    LaunchedEffect(identity, value) {
        if (observed.update(value, shouldPrint)) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(PaperMotion.stampDuration, easing = LinearEasing))
        } else {
            progress.snapTo(0f)
        }
    }
    return progress.asState()
}

@Composable
internal fun <T> Modifier.paperStateInk(
    identity: Any, state: T, ink: Color, shouldPrint: (T, T) -> Boolean = { before, after -> before != after }
): Modifier {
    val progress = printProgress(identity, state, shouldPrint) ?: return this
    return inkEdge(ink) { PaperMotion.ink(progress.value) }
}

@Composable
internal fun Modifier.foldHeaderClick(paper: Boolean, onClick: () -> Unit): Modifier =
    if (paper) clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
    else clickable(onClick = onClick)

@Composable
internal fun Modifier.paperStampAction(ink: Color, onClick: () -> Unit): Modifier =
    paperStampClick(ink) {
        onClick()
        true
    }

@Composable
internal fun Modifier.paperStampClick(
    ink: Color,
    enabled: Boolean = true,
    bookmark: Boolean = false,
    onAccept: () -> Boolean
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val push by animateFloatAsState(if (pressed && enabled) 1f else 0f,
        if (bookmark) spring(.96f, 900f, .005f) else if (pressed) tween(36, easing = LinearEasing)
        else tween(104, easing = PaperMotion.release), label = "paperPress")
    var accepted by remember { mutableIntStateOf(0) }
    var feedback: Modifier = Modifier
    val progress = printProgress(Unit, accepted) { before, after -> before != after }
    if (progress != null) {
        feedback = Modifier.graphicsLayer {
            translationY = 1.25.dp.toPx() * push
            // The impact also reads on a quick tap between two display frames.
            val impact = minOf(progress.value * 3f, (1f - progress.value) * 1.5f)
            scaleX = 1f - .018f * maxOf(push, impact)
            scaleY = scaleX
        }.inkEdge(ink) { PaperMotion.ink(progress.value) }
    }
    return then(feedback).clickable(enabled = enabled, interactionSource = source, indication = null) {
        if (onAccept()) accepted++
    }
}
