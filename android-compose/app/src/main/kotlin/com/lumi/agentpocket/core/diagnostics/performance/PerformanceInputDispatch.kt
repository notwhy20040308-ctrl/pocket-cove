package com.lumi.agentpocket

import android.view.MotionEvent

/** Only a synchronously dispatched UI callback inherits this gesture. Never retain coordinates or key contents. */
internal object PerformanceInputDispatch {
    private val current = ThreadLocal<String?>()
    private var gesture: String? = null // dispatchTouchEvent runs on the UI thread
    fun currentId(): String? = current.get()

    fun dispatch(event: MotionEvent, deliver: () -> Boolean): Boolean {
        if (!PerformanceDiagnosticsRecorder.isCaptureEnabled()) {
            gesture = null
            return deliver()
        }
        // MotionEvent.eventTime and uptimeMillis share the uptime timebase.
        val ageMs = (android.os.SystemClock.uptimeMillis() - event.eventTime).takeIf { it >= 0L }
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            gesture?.let { PerformanceDiagnosticsRecorder.finish(it, "cancelled") }
            gesture = PerformanceDiagnosticsRecorder.beginAction("input.touch", "activity", "input")
        }
        val id = gesture ?: return deliver()
        val previous = current.get()
        current.set(id)
        return try {
            PerformanceDiagnosticsRecorder.measureWork("input.dispatch", id, ageMs, deliver)
        } finally {
            if (previous == null) current.remove() else current.set(previous)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                PerformanceDiagnosticsRecorder.finish(id, if (action == MotionEvent.ACTION_UP) "released" else "cancelled")
                gesture = null
            }
        }
    }
}
