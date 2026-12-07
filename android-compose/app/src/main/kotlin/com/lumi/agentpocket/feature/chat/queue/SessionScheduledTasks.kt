package com.lumi.agentpocket

import org.json.JSONObject

data class SessionScheduledTasks(
    val sessionId: String,
    val tasks: List<Task>,
    val stale: Boolean = false
) {
    data class Task(val id: String, val name: String, val state: String, val cadence: Cadence?, val nextRunAtSec: Long?)
    data class Cadence(val unit: String, val interval: Int)

    fun asStale(): SessionScheduledTasks = if (stale) this else copy(stale = true)

    companion object {
        fun read(sessionId: String, data: JSONObject?, previous: SessionScheduledTasks?): SessionScheduledTasks? {
            val known = previous?.takeIf { it.sessionId == sessionId }
            when (data?.optString("availability")) {
                "unavailable" -> return known?.asStale()
                "available" -> Unit
                else -> return null
            }
            val rows = data.optJSONArray("tasks") ?: return known?.asStale()
            val tasks = linkedMapOf<String, Task>()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = (row.opt("id") as? String)?.trim().orEmpty()
                val name = (row.opt("name") as? String)?.trim().orEmpty()
                if (id.isEmpty() || name.isEmpty()) continue
                val cadence = row.optJSONObject("cadence")?.let {
                    val unit = it.optString("unit")
                    val interval = it.opt("interval")?.toString()?.toIntOrNull()
                    if (interval != null && interval > 0 && unit in units) Cadence(unit, interval) else null
                }
                val nextRun = PocketModels.parseIsoMs(row.optString("nextRunAt")).takeIf { it > 0 }
                tasks[id] = Task(id, name, row.optString("state", "unknown"), cadence, nextRun?.div(1000))
            }
            return SessionScheduledTasks(sessionId, tasks.values.toList())
        }

        private val units = setOf("minute", "hour", "day", "week", "month")
    }
}
