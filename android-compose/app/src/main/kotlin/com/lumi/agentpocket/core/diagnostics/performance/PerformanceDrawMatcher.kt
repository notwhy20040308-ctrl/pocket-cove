package com.lumi.agentpocket

/** Caller serializes access. View.drawingTime is the same window's actual VSYNC_TIMESTAMP in milliseconds. */
internal class PerformanceDrawMatcher(private val capacity: Int) {
    private data class Mark(val id: String, val window: Any, val drawingMs: Long)
    private val pending = ArrayList<Mark>()
    val hasPending: Boolean get() = pending.isNotEmpty()

    fun add(id: String, window: Any, drawingMs: Long) {
        if (pending.size >= capacity) pending.removeAt(0)
        pending.add(Mark(id, window, drawingMs))
    }

    fun match(window: Any?, vsyncNs: Long, consume: (String) -> Unit) {
        if (pending.isEmpty() || window == null || vsyncNs <= 0L) return
        val frameMs = vsyncNs / 1_000_000L
        for (i in pending.lastIndex downTo 0) {
            val mark = pending[i]
            if (mark.window == window && mark.drawingMs == frameMs) {
                pending.removeAt(i)
                consume(mark.id)
            } else if (frameMs - mark.drawingMs > 2000L) {
                pending.removeAt(i)
            }
        }
    }
}
