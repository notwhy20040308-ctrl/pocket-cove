package com.lumi.agentpocket

import androidx.annotation.StringRes
import org.json.JSONObject

data class ScheduleCountSummary(
    val active: Int = 0,
    val paused: Int = 0,
    val total: Int = 0
) {
    val hasAny: Boolean get() = total > 0
    val hasActive: Boolean get() = active > 0
    val hasInactive: Boolean get() = total > active
    val allActive: Boolean get() = total > 0 && active == total
    val allPaused: Boolean get() = total > 0 && paused == total

    fun compactBadgeText(): String = when {
        total <= 0 -> ""
        hasInactive -> "$active/$total"
        else -> active.toString()
    }

    @StringRes
    fun headerBadgeLabelRes(): Int = if (hasInactive) {
        R.string.session_tasks_header_active_of_total
    } else {
        R.string.session_tasks_header_active_only
    }

    @StringRes
    fun topBadgeDescriptionRes(): Int = if (hasInactive) {
        R.string.session_tasks_top_badge_desc_partial
    } else {
        R.string.session_tasks_top_badge_desc
    }

    @StringRes
    fun edgeArcPillLabelRes(): Int = if (hasInactive) {
        R.string.session_tasks_edge_arc_pill_partial
    } else {
        R.string.session_tasks_edge_arc_pill
    }

    @StringRes
    fun handleSuffixRes(): Int = if (hasInactive) {
        R.string.session_tasks_handle_suffix_partial
    } else {
        R.string.session_tasks_handle_suffix
    }

    fun formatArgs(): List<Int> = when {
        total <= 0 -> emptyList()
        hasInactive -> listOf(active, total)
        else -> listOf(active)
    }

    companion object {
        val EMPTY = ScheduleCountSummary()

        fun isActiveState(state: String?): Boolean =
            state?.trim()?.equals("active", ignoreCase = true) == true

        fun isPausedState(state: String?): Boolean =
            state?.trim()?.equals("paused", ignoreCase = true) == true

        @StringRes
        fun stateLabelRes(state: String?): Int = when (state?.trim()?.lowercase()) {
            "active" -> R.string.session_task_active
            "paused" -> R.string.session_task_paused
            "recorded" -> R.string.session_task_recorded
            else -> R.string.session_task_unknown
        }

        fun fromStates(states: Iterable<String?>): ScheduleCountSummary {
            var active = 0
            var paused = 0
            var total = 0
            for (raw in states) {
                total++
                when {
                    isActiveState(raw) -> active++
                    isPausedState(raw) -> paused++
                }
            }
            return if (total == 0) EMPTY else ScheduleCountSummary(active = active, paused = paused, total = total)
        }

        fun fromTasks(tasks: List<SessionScheduledTasks.Task>?): ScheduleCountSummary =
            if (tasks.isNullOrEmpty()) EMPTY else fromStates(tasks.map { it.state })

        fun fromSnapshot(snapshot: SessionScheduledTasks?): ScheduleCountSummary =
            fromTasks(snapshot?.tasks)

        fun fromPlatformSchedules(items: List<WorkbenchModels.PlatformScheduleItem>?): ScheduleCountSummary =
            if (items.isNullOrEmpty()) EMPTY else fromStates(items.map { it.status })
    }
}

data class SessionScheduledTasks(
    val sessionId: String,
    val tasks: List<Task>,
    val stale: Boolean = false
) {
    data class LastRun(val triggeredAt: Long, val finishedAt: Long?, val summary: String?, val silent: Boolean)
    data class Task(
        val id: String,
        val name: String,
        val state: String,
        val cadence: Cadence?,
        val nextRunAtSec: Long?,
        val lastRun: LastRun? = null
    ) {
        val isActive: Boolean get() = ScheduleCountSummary.isActiveState(state)
        val isPaused: Boolean get() = ScheduleCountSummary.isPausedState(state)
    }
    data class Cadence(val unit: String, val interval: Int)

    val countSummary: ScheduleCountSummary
        get() = ScheduleCountSummary.fromTasks(tasks)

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
                val run = row.optJSONObject("lastRun")?.let { entry ->
                    val start = PocketModels.parseIsoMs(entry.optString("triggeredAt"))
                    if (start <= 0) return@let null
                    val end = PocketModels.parseIsoMs(entry.optString("finishedAt")).takeIf { it >= start }
                    LastRun(
                        start / 1000,
                        end?.div(1000),
                        (entry.opt("summary") as? String)?.trim()?.takeIf { end != null && it.isNotBlank() },
                        entry.optBoolean("silent")
                    )
                }
                tasks[id] = Task(id, name, row.optString("state", "unknown"), cadence, nextRun?.div(1000), run)
            }
            return SessionScheduledTasks(sessionId, tasks.values.toList())
        }

        private val units = setOf("minute", "hour", "day", "week", "month")
    }
}
