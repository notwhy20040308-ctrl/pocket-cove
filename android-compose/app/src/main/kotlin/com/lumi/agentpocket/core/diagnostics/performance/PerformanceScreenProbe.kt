package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import android.view.View
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent

internal val LocalPerformanceCaptureEnabled = staticCompositionLocalOf { false }

/** One UI-thread probe per action path and pane. The expected UI value stays in memory. */
internal class PerformanceScreenProbe(
    private val pane: String,
    private val start: (String, String, String) -> String? = { name, slot, source ->
        PerformanceDiagnosticsRecorder.beginAction(name, slot, source)
    },
    private val apply: (String, String) -> Unit = PerformanceDiagnosticsRecorder::applied,
    private val end: (String, String) -> Unit = PerformanceDiagnosticsRecorder::finish,
) {
    private var ticket: String? = null
    private var expected: Any? = null
    private var ready = false
    val hasPending: Boolean get() = ticket != null

    fun begin(name: String, target: Any?, source: String = "user") {
        cancel("superseded")
        ticket = start(name, pane, source) ?: return
        expected = target
    }

    /** Called only by the component observing its accepted state, never by the button alone. */
    fun applied(value: Any?, change: String): Boolean {
        val id = ticket ?: return false
        if (value != expected || ready) return false
        ready = true
        apply(id, change)
        return true
    }

    fun drawn(view: View? = null) {
        if (!ready) return
        val id = ticket ?: return
        if (view == null) end(id, "drawn")
        else PerformanceDiagnosticsRecorder.drawnInWindow(id, view.windowToken, view.drawingTime)
        ticket = null
        expected = null
        ready = false
    }

    fun cancel(reason: String = "detached") {
        ticket?.let { end(it, reason) }
        ticket = null
        expected = null
        ready = false
    }
}

@Composable
internal fun rememberPerformanceScreenProbe(pane: String, owner: Any? = null): PerformanceScreenProbe {
    val probe = remember(pane, owner) { PerformanceScreenProbe(pane) }
    DisposableEffect(probe) { onDispose { probe.cancel() } }
    return probe
}

/** Completion of this component's draw command recording, measured before physical presentation. */
internal fun Modifier.performanceDraw(probe: PerformanceScreenProbe): Modifier = composed {
    if (!LocalPerformanceCaptureEnabled.current) return@composed Modifier
    val view = LocalView.current
    drawWithContent {
        drawContent()
        probe.drawn(view)
    }
}
