package com.lumi.agentpocket

import android.os.SystemClock
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class VisibleDecorativeMotion(val enabled: Boolean, val modifier: Modifier)

private val StaticDecorativeMotion = VisibleDecorativeMotion(false, Modifier)

@Composable
internal fun canRunDecorativeMotionInForeground(): Boolean =
    LocalRenderPolicy.current.allowDecorativeAnimations &&
        LocalWindowInfo.current.isWindowFocused &&
        LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED

@Composable
internal fun rememberVisibleDecorativeMotion(
    active: Boolean,
    reduceMotion: Boolean = LocalReduceMotion.current,
): VisibleDecorativeMotion {
    if (!active || reduceMotion || !canRunDecorativeMotionInForeground()) return StaticDecorativeMotion
    val visible = remember { mutableStateOf(false) }
    val visibility = remember {
        Modifier.onVisibilityChanged(minFractionVisible = 0f) { visible.value = it }
    }
    return VisibleDecorativeMotion(visible.value, visibility)
}

private const val DECORATIVE_UPDATE_INTERVAL_MS = 50L

internal class PocketDecorativeClock(private val scope: CoroutineScope) {
    val now = mutableLongStateOf(0L)
    private var readers = 0
    private var ticker: Job? = null

    fun subscribe() {
        if (++readers != 1) return
        now.longValue = SystemClock.uptimeMillis()
        ticker = scope.launch {
            while (true) {
                delay(DECORATIVE_UPDATE_INTERVAL_MS)
                now.longValue = SystemClock.uptimeMillis()
            }
        }
    }

    fun unsubscribe() {
        if (--readers == 0) {
            ticker?.cancel()
            ticker = null
        }
    }
}

internal val LocalDecorativeClock = staticCompositionLocalOf<PocketDecorativeClock?> { null }

@Composable
internal fun rememberPocketDecorativeClock(): PocketDecorativeClock {
    val scope = rememberCoroutineScope()
    return remember(scope) { PocketDecorativeClock(scope) }
}

/** Sample slow decorative motion independently of the display refresh rate. Read in draw or layer. */
@Composable
internal fun rememberDecorativePhase(
    enabled: Boolean,
    durationMillis: Int,
    initialValue: Float = 0f,
    targetValue: Float = 1f,
    repeatMode: RepeatMode = RepeatMode.Reverse,
    easing: Easing = FastOutSlowInEasing,
): State<Float>? {
    if (!enabled) return null
    val clock = LocalDecorativeClock.current ?: rememberPocketDecorativeClock()
    DisposableEffect(clock) {
        clock.subscribe()
        onDispose { clock.unsubscribe() }
    }
    return remember(clock, durationMillis, initialValue, targetValue, repeatMode, easing) {
        val duration = durationMillis.coerceAtLeast(1).toLong()
        val start = SystemClock.uptimeMillis()
        derivedStateOf {
            val elapsed = (clock.now.longValue - start).coerceAtLeast(0L)
            val fraction = (elapsed % duration).toFloat() / duration
            val reverse = repeatMode == RepeatMode.Reverse && (elapsed / duration) % 2 == 1L
            val eased = easing.transform(if (reverse) 1f - fraction else fraction)
            initialValue + (targetValue - initialValue) * eased
        }
    }
}
