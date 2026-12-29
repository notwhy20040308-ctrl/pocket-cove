package com.lumi.agentpocket

import android.content.Context
import android.os.Build
import com.lumi.agentpocket.WorkbenchModelParsers.jsonObjectToMap
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import org.json.JSONObject
import java.util.Locale

data class SubagentLink(
    val targetSessionId: String,
    val targetTitle: String,
    val direction: String,
    val actionKind: String,
    val summary: String
) {
    internal fun toJson(): JSONObject = JSONObject()
        .put("targetSessionId", targetSessionId)
        .put("targetTitle", targetTitle)
        .put("direction", direction)
        .put("actionKind", actionKind)
        .put("summary", summary)

    companion object {
        private val sessionKey = Regex("[a-z][a-z0-9_-]{0,31}:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}")

        internal fun parse(fields: Map<*, *>?): SubagentLink? {
            fun field(key: String) = (fields?.get(key) as? String)?.trim().orEmpty()
            val id = field("targetSessionId").takeIf(sessionKey::matches) ?: return null
            return SubagentLink(id, field("targetTitle").ifEmpty { id }, field("direction"), field("actionKind"), field("summary"))
        }

        internal fun fromActivity(activity: JSONObject, previous: SubagentLink? = null): SubagentLink? {
            if (!activity.has("subagentLink")) return previous
            return parse(activity.optJSONObject("subagentLink")?.let(::jsonObjectToMap))
        }
    }
}

internal fun shouldUseEnglishModelLabels(): Boolean {
    val selected = AppLanguageStore.languageFlow.value
    if (selected == AppLanguage.EN) return true
    if (selected == AppLanguage.ZH) return false
    if (Build.VERSION.SDK_INT == 0) return false
    return !Locale.getDefault().language.equals("zh", ignoreCase = true)
}

/**
 * Cross-platform live run-progress domain models, pure Map/JSON parsers, legacy SSE mergers,
 * local 1s timer & wait/countdown helpers, and verification fixtures aligned with:
 * docs/designs/run-progress-contract-20261125.md (v1.1)
 */
object RunProgressModels {

    private fun optStr(map: Map<String, Any?>, key: String): String? {
        val v = map[key] ?: return null
        val s = v.toString().trim()
        return if (s.isEmpty() || s == "null") null else s
    }

    private fun cleanDisplayText(raw: String?): String? {
        val t = raw?.trim() ?: return null
        if (t.isEmpty()) return null
        val stripped = when {
            t.length >= 2 && t.startsWith("\"") && t.endsWith("\"") -> t.substring(1, t.length - 1).trim()
            t.startsWith("\"") && !t.drop(1).contains("\"") -> t.drop(1).trim()
            else -> t
        }
        return stripped.ifEmpty { null }
    }

    fun isSameTurn(existing: RunProgressSnapshot?, incomingTurnId: String, incomingTurnStartedAt: String): Boolean {
        if (existing == null) return false
        if (incomingTurnId.isNotBlank() && existing.turnId.isNotBlank()) {
            return incomingTurnId == existing.turnId
        }
        if (incomingTurnStartedAt.isNotBlank() && existing.turnStartedAt.isNotBlank()) {
            return incomingTurnStartedAt == existing.turnStartedAt
        }
        return true
    }

    private val antigravityAnchorPattern = Regex("""^ag-\d+$""")

    private fun isSyntheticClientMessageId(id: String): Boolean {
        val trimmed = id.trim()
        return trimmed.isEmpty() ||
            trimmed.startsWith("local-") ||
            trimmed.startsWith("pending-") ||
            trimmed.startsWith("delivery-") ||
            trimmed.startsWith("stream-")
    }

    internal fun isCompleteTurnActivities(
        activities: List<LiveToolActivity>,
        observedActivityCount: Int?
    ): Boolean {
        if (observedActivityCount == null || observedActivityCount <= 0) return false
        if (activities.size != observedActivityCount) return false
        return activities.indices.all { idx -> activities[idx].activityOrdinal == idx + 1 }
    }

    internal fun resolveRunProgressTraceMessageId(
        turns: List<PocketModels.TurnNode>,
        snapshot: RunProgressSnapshot?,
        active: Boolean
    ): String? {
        val platform = snapshot?.platform.orEmpty().lowercase(Locale.ROOT)
        val turnId = snapshot?.turnId?.trim().orEmpty()
        if (platform == "antigravity" && antigravityAnchorPattern.matches(turnId)) {
            return turnId
        }
        val lastUserIdx = turns.indexOfLast { it.role == "user" }
        if (lastUserIdx >= 0) {
            val lastUser = turns[lastUserIdx]
            if (isSyntheticClientMessageId(lastUser.id)) {
                return if (active) null else turns.lastOrNull { it.canViewProcess() }?.id
            }
            val assistantAfterUser = turns.subList(lastUserIdx + 1, turns.size)
                .lastOrNull { it.role == "assistant" && !isSyntheticClientMessageId(it.id) }
            if (assistantAfterUser != null) return assistantAfterUser.id
            return lastUser.id
        }
        return turns.lastOrNull { it.canViewProcess() }?.id
            ?: turns.lastOrNull { it.role == "assistant" && !isSyntheticClientMessageId(it.id) }?.id
            ?: if (antigravityAnchorPattern.matches(turnId)) turnId else null
    }

    internal fun mergeFullTurnWithLiveActivities(
        fetched: TurnProcessDetail,
        live: List<LiveToolActivity>,
        active: Boolean
    ): List<LiveToolActivity>? {
        if (fetched.readFailed || fetched.tools.isEmpty()) return null
        if (active && fetched.complete && live.isNotEmpty() && fetched.tools.none { f -> live.any { it.id == f.id } }) {
            return null
        }
        val merged = LinkedHashMap<String, LiveToolActivity>(fetched.tools.size + live.size)
        for (tool in fetched.tools) {
            if (tool.id.isNotBlank()) merged[tool.id] = tool
        }
        if (merged.isEmpty()) return null
        val isRecorded = fetched.availability == TurnToolAvailability.Recorded
        var nextSequentialOrdinal = if (isRecorded) {
            merged.values.mapNotNull { it.activityOrdinal }.maxOrNull()?.let { it + 1 }
                ?: (merged.size + 1)
        } else null
        for (liveItem in live) {
            if (liveItem.id.isBlank()) continue
            val prev = merged[liveItem.id]
            if (prev != null) {
                merged[liveItem.id] = prev.copy(
                    name = liveItem.name.ifBlank { prev.name },
                    state = activityStateAfterReplay(prev.state, liveItem.state),
                    summary = liveItem.summary.ifBlank { prev.summary },
                    detailSummary = liveItem.detailSummary.ifBlank { prev.detailSummary },
                    toolKind = liveItem.toolKind.ifBlank { prev.toolKind },
                    target = liveItem.target.ifBlank { prev.target },
                    detailAvailable = liveItem.detailAvailable || prev.detailAvailable,
                    exitCode = liveItem.exitCode ?: prev.exitCode,
                    durationMs = liveItem.durationMs ?: prev.durationMs,
                    isSubagent = liveItem.isSubagent || prev.isSubagent,
                    subagentRole = liveItem.subagentRole ?: prev.subagentRole,
                    subagentLink = liveItem.subagentLink ?: prev.subagentLink,
                    activityOrdinal = prev.activityOrdinal ?: liveItem.activityOrdinal
                )
            } else {
                val resolvedOrdinal = liveItem.activityOrdinal ?: nextSequentialOrdinal?.also { nextSequentialOrdinal = it + 1 }
                if (resolvedOrdinal != null && nextSequentialOrdinal != null && resolvedOrdinal >= nextSequentialOrdinal!!) {
                    nextSequentialOrdinal = resolvedOrdinal + 1
                }
                merged[liveItem.id] = liveItem.copy(activityOrdinal = resolvedOrdinal)
            }
        }
        val values = merged.values.toList()
        return if (values.all { it.activityOrdinal != null }) {
            values.sortedBy { it.activityOrdinal }
        } else {
            values
        }
    }

    private fun mergeActivitiesPreserveOrder(
        existing: List<LiveToolActivity>,
        incoming: List<LiveToolActivity>
    ): List<LiveToolActivity> {
        if (incoming.isEmpty()) return existing
        if (existing.isEmpty()) return incoming
        val merged = LinkedHashMap<String, LiveToolActivity>(existing.size + incoming.size)
        for (a in existing) merged[a.id] = a
        for (a in incoming) {
            val prev = merged[a.id]
            merged[a.id] = if (prev != null) {
                a.copy(
                    name = a.name.ifBlank { prev.name },
                    state = activityStateAfterReplay(prev.state, a.state),
                    summary = a.summary.ifBlank { prev.summary },
                    detailSummary = a.detailSummary.ifBlank { prev.detailSummary },
                    toolKind = a.toolKind.ifBlank { prev.toolKind },
                    target = a.target.ifBlank { prev.target },
                    detailAvailable = a.detailAvailable || prev.detailAvailable,
                    exitCode = a.exitCode ?: prev.exitCode,
                    durationMs = a.durationMs ?: prev.durationMs,
                    activityOrdinal = a.activityOrdinal ?: prev.activityOrdinal
                )
            } else a
        }
        val values = merged.values.toList()
        return if (values.all { it.activityOrdinal != null }) {
            values.sortedBy { it.activityOrdinal }
        } else {
            values
        }
    }

    private val rolePattern = Regex("""[\p{L}\p{N} _.\-]{1,48}""")
    private val opaqueId = Regex("""(?i)[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}|[a-f\d]{24,}""")

    internal fun shortRole(raw: String?): String? = raw?.trim()?.takeIf {
        it.isNotEmpty() && it != "null" && rolePattern.matches(it) && !opaqueId.containsMatchIn(it)
    }?.take(20)

    internal fun activityStateAfterReplay(previous: String?, incoming: String): String {
        if (previous in setOf("returned", "failed") && incoming in setOf("scheduled", "running", "waiting")) {
            return previous.orEmpty()
        }
        return incoming.ifBlank { previous.orEmpty() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun optSubMap(map: Map<String, Any?>, key: String): Map<String, Any?>? {
        return map[key] as? Map<String, Any?>
    }

    private fun optLng(map: Map<String, Any?>, key: String): Long? {
        return when (val v = map[key]) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    private fun optInt(map: Map<String, Any?>, key: String): Int? = optLng(map, key)?.toInt()

    data class RunGoal(
        val title: String,
        val detail: String = "",
        val status: String = "active", // active | completed | paused | blocked | canceled
        val mode: String = "",         // long_goal | turn_plan | task_boundary | turn_task | ""
        val id: String = "",
        val startedAt: String = "",
        val updatedAt: String = "",
        val completedAt: String = "",
        val source: String = ""
    ) {
        val isLongGoal: Boolean
            get() = mode.equals("long_goal", ignoreCase = true)
    }

    data class ParsedGoalField(
        val present: Boolean,
        val goal: RunGoal?
    )

    data class ParsedPastGoalsField(
        val present: Boolean,
        val pastGoals: List<RunGoal>
    )

    fun parseGoalObjectMap(gRaw: Map<String, Any?>, defaultStatus: String = "active"): RunGoal? {
        val title = cleanDisplayText(optStr(gRaw, "title") ?: optStr(gRaw, "text")) ?: return null
        val updatedAt = optStr(gRaw, "updatedAt").orEmpty()
        val completedAt = optStr(gRaw, "completedAt").orEmpty()
        return RunGoal(
            title = title,
            detail = cleanDisplayText(optStr(gRaw, "detail") ?: optStr(gRaw, "summary")).orEmpty(),
            status = optStr(gRaw, "status") ?: defaultStatus,
            mode = optStr(gRaw, "mode").orEmpty(),
            id = optStr(gRaw, "goalId") ?: optStr(gRaw, "id").orEmpty(),
            startedAt = optStr(gRaw, "startedAt").orEmpty(),
            updatedAt = updatedAt.ifBlank { completedAt },
            completedAt = completedAt,
            source = optStr(gRaw, "source").orEmpty()
        )
    }

    fun parsePastGoalsField(raw: Map<String, Any?>): ParsedPastGoalsField {
        if (!raw.containsKey("pastGoals")) return ParsedPastGoalsField(present = false, pastGoals = emptyList())
        val arr = raw["pastGoals"] as? List<*> ?: return ParsedPastGoalsField(present = true, pastGoals = emptyList())
        val parsed = arr.mapNotNull { entry ->
            val gm = entry as? Map<String, Any?> ?: return@mapNotNull null
            parseGoalObjectMap(gm, defaultStatus = "completed")?.let { g ->
                g.copy(mode = g.mode.ifBlank { "long_goal" })
            }
        }
        return ParsedPastGoalsField(present = true, pastGoals = dedupePastGoals(parsed))
    }

    fun parsePastGoalsFieldJson(obj: JSONObject?): ParsedPastGoalsField {
        if (obj == null || !obj.has("pastGoals")) return ParsedPastGoalsField(present = false, pastGoals = emptyList())
        if (obj.isNull("pastGoals")) return ParsedPastGoalsField(present = true, pastGoals = emptyList())
        val arr = obj.optJSONArray("pastGoals") ?: return ParsedPastGoalsField(present = true, pastGoals = emptyList())
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                parseGoalObjectMap(jsonObjectToMap(item), defaultStatus = "completed")?.let { g ->
                    add(g.copy(mode = g.mode.ifBlank { "long_goal" }))
                }
            }
        }
        return ParsedPastGoalsField(present = true, pastGoals = dedupePastGoals(parsed))
    }

    fun parseSessionPastGoalsField(session: PocketModels.SessionItem?): ParsedPastGoalsField {
        if (session == null) return ParsedPastGoalsField(present = false, pastGoals = emptyList())
        if (!session.hasPastGoalsField) {
            return parsePastGoalsFieldJson(session.raw)
        }
        val arr = session.pastGoalsJson ?: return ParsedPastGoalsField(present = true, pastGoals = emptyList())
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                parseGoalObjectMap(jsonObjectToMap(item), defaultStatus = "completed")?.let { g ->
                    add(g.copy(mode = g.mode.ifBlank { "long_goal" }))
                }
            }
        }
        return ParsedPastGoalsField(present = true, pastGoals = dedupePastGoals(parsed))
    }

    internal fun isSameGoalRecord(a: RunGoal?, b: RunGoal?): Boolean {
        if (a == null || b == null) return false
        if (a.id.isNotBlank() && b.id.isNotBlank() && a.id == b.id) return true
        if (a.title != b.title) return false
        if (a.startedAt.isNotBlank() && b.startedAt.isNotBlank() && a.startedAt == b.startedAt) return true
        val aDone = a.completedAt.ifBlank { a.updatedAt }
        val bDone = b.completedAt.ifBlank { b.updatedAt }
        if (aDone.isNotBlank() && bDone.isNotBlank() && aDone == bDone) return true
        return false
    }

    internal fun dedupePastGoals(items: List<RunGoal>, limit: Int = 5): List<RunGoal> {
        if (items.isEmpty()) return emptyList()
        val result = ArrayList<RunGoal>(minOf(items.size, limit))
        for (item in items) {
            if (item.title.isBlank()) continue
            if (result.none { isSameGoalRecord(it, item) }) {
                result.add(item)
                if (result.size >= limit) break
            }
        }
        return result
    }

    fun parseGoalField(raw: Map<String, Any?>): ParsedGoalField {
        if (!raw.containsKey("goal")) return ParsedGoalField(present = false, goal = null)
        val gRaw = optSubMap(raw, "goal")
        if (gRaw != null) {
            return ParsedGoalField(present = true, goal = parseGoalObjectMap(gRaw))
        }
        val titleStr = cleanDisplayText(optStr(raw, "goal"))
        return ParsedGoalField(
            present = true,
            goal = if (!titleStr.isNullOrBlank()) RunGoal(title = titleStr, mode = "") else null
        )
    }

    fun parseGoalFieldJson(obj: JSONObject?): ParsedGoalField {
        if (obj == null || !obj.has("goal")) return ParsedGoalField(present = false, goal = null)
        if (obj.isNull("goal")) return ParsedGoalField(present = true, goal = null)
        val goalObj = obj.optJSONObject("goal")
        if (goalObj != null) {
            return ParsedGoalField(present = true, goal = parseGoalObjectMap(jsonObjectToMap(goalObj)))
        }
        val titleStr = cleanDisplayText(obj.optString("goal", ""))
        return ParsedGoalField(
            present = true,
            goal = if (!titleStr.isNullOrBlank()) RunGoal(title = titleStr, mode = "") else null
        )
    }

    fun parseSessionGoalField(session: PocketModels.SessionItem?): ParsedGoalField {
        if (session == null) return ParsedGoalField(present = false, goal = null)
        if (!session.hasGoalField) {
            return parseGoalFieldJson(session.raw)
        }
        val goalObj = session.goalJson
        if (goalObj != null) {
            return ParsedGoalField(present = true, goal = parseGoalObjectMap(jsonObjectToMap(goalObj)))
        }
        val goalStr = cleanDisplayText(session.goalText)
        return ParsedGoalField(
            present = true,
            goal = if (!goalStr.isNullOrBlank()) RunGoal(title = goalStr, mode = "") else null
        )
    }

    data class RunStepItem(
        val id: String,
        val title: String,
        val status: String = "pending", // pending | in_progress | done | completed | skipped | failed
        val note: String = ""
    ) {
        val isDone: Boolean get() = status == "done" || status == "completed"
        val isInProgress: Boolean get() = status == "in_progress"
        val isFailed: Boolean get() = status == "failed" || status == "error"
        val isSkipped: Boolean get() = status == "skipped"
    }

    data class RunSubagentItem(
        val id: String,
        val label: String,
        val status: String = "running",
        val summary: String = "",
        val startedAt: String = ""
    )

    data class PendingApproval(
        val kind: String = "user_input", // user_input | permission
        val title: String,
        val summary: String = "",
        val at: String = ""
    )

    data class CompactionState(
        val state: String, // active | completed | failed
        val trigger: String = "unknown", // manual | auto | unknown
        val eventId: String = "",
        val source: String = "",
        val startedAt: String = "",
        val completedAt: String = "",
        val durationMs: Long? = null,
        val beforeTokens: Long? = null,
        val afterTokens: Long? = null,
        val windowTokens: Long? = null,
        val beforePercent: Double? = null,
        val afterPercent: Double? = null,
        val compactionCount: Int? = null
    ) {
        val isActive: Boolean get() = state.equals("active", ignoreCase = true)
        val isCompleted: Boolean get() = state.equals("completed", ignoreCase = true)
        val isFailed: Boolean get() = state.equals("failed", ignoreCase = true)
        val isAuto: Boolean get() = trigger.equals("auto", ignoreCase = true)
        val isManual: Boolean get() = trigger.equals("manual", ignoreCase = true)

        fun eventKey(sessionId: String): String {
            val suffix = eventId.ifBlank { completedAt.ifBlank { startedAt } }
            if (suffix.isBlank()) return ""
            return if (sessionId.isBlank()) suffix else "$sessionId|$suffix"
        }

        fun formatReductionDelta(): String {
            val bPct = beforePercent
            val aPct = afterPercent
            if (bPct != null && aPct != null) {
                return "${formatCompactPercent(bPct)}% → ${formatCompactPercent(aPct)}%"
            }
            val bTok = beforeTokens
            val aTok = afterTokens
            if (bTok != null && bTok > 0L && aTok != null && aTok >= 0L) {
                return "${WorkbenchModels.formatTokensCompact(bTok)} → ${WorkbenchModels.formatTokensCompact(aTok)}"
            }
            return ""
        }

        companion object {
            private fun formatCompactPercent(pct: Double): String {
                val clamped = pct.coerceIn(0.0, 100.0)
                val rounded = kotlin.math.round(clamped * 10.0) / 10.0
                return if (kotlin.math.abs(rounded - kotlin.math.round(rounded)) < 0.05) {
                    kotlin.math.round(rounded).toInt().toString()
                } else {
                    String.format(Locale.US, "%.1f", rounded)
                }
            }
        }
    }

    data class WaitTimerItem(
        val id: String,
        val kind: String, // sleep | timer | wait_agent | wait_command | cron
        val source: String, // codex.sleep | codex.wait_agent | codex.wait | antigravity.schedule
        val label: String,
        val startedAt: String,
        val durationMs: Long? = null,
        val dueAt: String? = null,
        val cancellable: Boolean = false,
        val condition: String? = null,
        val cronExpression: String? = null,
        val state: String = "active" // active | completed | interrupted
    ) {
        val isActive: Boolean get() = state.equals("active", ignoreCase = true)
        val hasCountdown: Boolean get() = !dueAt.isNullOrBlank()
    }

    data class ChangedFileItem(
        val path: String,
        val basename: String,
        val op: String = "edit", // edit | write | delete
        val count: Int = 1
    )

    data class ChangedCommitItem(
        val sha: String,
        val summary: String
    )

    data class ChangedDocItem(
        val path: String,
        val title: String
    )

    data class RunChanges(
        val files: List<ChangedFileItem> = emptyList(),
        val commits: List<ChangedCommitItem> = emptyList(),
        val docs: List<ChangedDocItem> = emptyList()
    ) {
        val isEmpty: Boolean get() = files.isEmpty() && commits.isEmpty() && docs.isEmpty()

        fun summaryChipLabel(english: Boolean = shouldUseEnglishModelLabels()): String {
            val parts = buildList {
                if (files.isNotEmpty()) {
                    add(if (english) "${files.size} files changed" else "改动 ${files.size} 文件")
                }
                if (commits.isNotEmpty()) {
                    add(if (english) "${commits.size} commits" else "${commits.size} 提交")
                }
                if (docs.isNotEmpty()) {
                    add(if (english) "${docs.size} docs" else "${docs.size} 文档")
                }
            }
            return parts.joinToString(" · ")
        }

        fun summaryChipLabel(context: Context): String {
            val parts = buildList {
                if (files.isNotEmpty()) add(context.getString(R.string.progress_changes_files_count, files.size))
                if (commits.isNotEmpty()) add(context.getString(R.string.progress_changes_commits_count, commits.size))
                if (docs.isNotEmpty()) add(context.getString(R.string.progress_changes_docs_count, docs.size))
            }
            return parts.joinToString(" · ")
        }
    }

    private val KNOWN_CORE_PROGRESS_KEYS = setOf(
        "schemaVersion",
        "sessionId",
        "platform",
        "turnId",
        "status",
        "turnStartedAt",
        "activeStepStartedAt",
        "lastEventAt",
        "updatedAt",
        "waitReason",
        "waitDetail",
        "headline",
        "phase",
        "goal",
        "pastGoals",
        "focus",
        "pendingApproval",
        "steps",
        "items",
        "subagents",
        "activities",
        "observedActivityCount",
        "changes",
        "backgroundTaskCount",
        "waitTimers",
        "compaction",
        "extensions",
    )

    data class RunProgressSnapshot(
        val schemaVersion: Int = 1,
        val platform: String = "",
        val turnId: String = "",
        val status: String = "running",
        val turnStartedAt: String = "",
        val activeStepStartedAt: String = "",
        val lastEventAt: String = "",
        val updatedAt: String = "",
        val waitReason: String? = null, // thinking | tool | subagent | approval | queued | timer | compacting
        val waitDetail: String? = null,
        val headline: String = "",
        val phase: String? = null,
        val goal: RunGoal? = null,
        val pastGoals: List<RunGoal> = emptyList(),
        val focus: String? = null,
        val pendingApproval: PendingApproval? = null,
        val steps: List<RunStepItem> = emptyList(),
        val subagents: List<RunSubagentItem> = emptyList(),
        val activities: List<LiveToolActivity> = emptyList(),
        val observedActivityCount: Int? = null,
        val changes: RunChanges? = null,
        val extensions: Map<String, Map<String, Any?>> = emptyMap(),
        val sessionId: String = "",
        val hasGoalField: Boolean = false,
        val backgroundTaskCount: Int = 0,
        val waitTimers: List<WaitTimerItem> = emptyList(),
        val compaction: CompactionState? = null
    ) {
        val doneStepsCount: Int get() = steps.count { it.isDone }
        val activeStep: RunStepItem? get() = steps.firstOrNull { it.isInProgress }
        val activeWaitTimers: List<WaitTimerItem> get() = waitTimers.filter { it.isActive }
        val primaryWaitTimer: WaitTimerItem?
            get() = activeWaitTimers.firstOrNull { it.hasCountdown } ?: activeWaitTimers.firstOrNull()
        val isCompacting: Boolean get() = compaction?.isActive == true
        val hasRichContent: Boolean
            get() = pendingApproval != null ||
                compaction?.isActive == true ||
                goal != null ||
                !focus.isNullOrBlank() ||
                steps.isNotEmpty() ||
                subagents.isNotEmpty() ||
                activities.isNotEmpty() ||
                backgroundTaskCount > 0 ||
                activeWaitTimers.isNotEmpty() ||
                (changes != null && !changes.isEmpty) ||
                PocketExtensionRegistry.hasRunProgressContent(platform, extensions)
    }

    fun hasActiveWaitTimers(snapshot: RunProgressSnapshot?): Boolean =
        snapshot?.activeWaitTimers?.isNotEmpty() == true

    fun hasActiveCountdownTimer(snapshot: RunProgressSnapshot?): Boolean =
        snapshot?.activeWaitTimers?.any { it.hasCountdown } == true

    fun hasActiveBackgroundTasks(
        snapshot: RunProgressSnapshot?,
        fallbackTools: List<LiveToolActivity> = emptyList()
    ): Boolean {
        if ((snapshot?.backgroundTaskCount ?: 0) > 0) return true
        val list = snapshot?.activities?.takeIf { it.isNotEmpty() } ?: fallbackTools
        return list.any {
            it.toolKind.equals("background", ignoreCase = true) &&
                it.state.trim().lowercase(Locale.ROOT) in setOf("running", "waiting", "scheduled")
        }
    }

    fun phaseLabel(phase: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (phase?.trim()?.lowercase(Locale.ROOT)) {
            "planning", "plan" -> if (english) "Planning" else "规划"
            "execution", "executing", "coding" -> if (english) "Executing" else "执行"
            "verification", "verifying", "testing" -> if (english) "Verifying" else "验证"
            "review", "reviewing" -> if (english) "Reviewing" else "评审"
            "compacting", "compaction" -> if (english) "Compacting" else "压缩中"
            else -> phase?.trim().orEmpty()
        }

    fun phaseLabel(context: Context, phase: String?): String = when (phase?.trim()?.lowercase(Locale.ROOT)) {
        "planning", "plan" -> context.getString(R.string.progress_phase_planning)
        "execution", "executing", "coding" -> context.getString(R.string.progress_phase_execution)
        "verification", "verifying", "testing" -> context.getString(R.string.progress_phase_verification)
        "review", "reviewing" -> context.getString(R.string.progress_phase_review)
        "compacting", "compaction" -> if (shouldUseEnglishModelLabels()) "Compacting" else "压缩中"
        else -> phase?.trim().orEmpty()
    }

    fun goalStatusLabel(status: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (status?.trim()?.lowercase(Locale.ROOT)) {
            "completed", "done" -> if (english) "Done" else "已达成"
            "paused" -> if (english) "Paused" else "已暂停"
            "blocked" -> if (english) "Blocked" else "阻塞"
            else -> if (english) "Active" else "进行中"
        }

    fun goalStatusLabel(context: Context, status: String?): String = when (status?.trim()?.lowercase(Locale.ROOT)) {
        "completed", "done" -> context.getString(R.string.progress_goal_completed)
        "paused" -> context.getString(R.string.progress_goal_paused)
        "blocked" -> context.getString(R.string.progress_goal_blocked)
        else -> context.getString(R.string.progress_goal_in_progress)
    }

    fun waitReasonLabel(reason: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (reason?.trim()?.lowercase(Locale.ROOT)) {
            "thinking" -> if (english) "Thinking" else "思考中"
            "tool" -> if (english) "Running tool" else "执行工具"
            "subagent" -> if (english) "Waiting for subagent" else "等待子代理"
            "approval" -> if (english) "Waiting for approval" else "等待确认"
            "queued" -> if (english) "Queued" else "排队中"
            "timer" -> if (english) "Waiting on timer" else "倒计时等待"
            "compacting" -> if (english) "Compacting context" else "正在压缩上下文"
            else -> ""
        }

    fun waitReasonLabel(context: Context, reason: String?): String = when (reason?.trim()?.lowercase(Locale.ROOT)) {
        "thinking" -> context.getString(R.string.progress_wait_thinking)
        "tool" -> context.getString(R.string.progress_wait_tool)
        "subagent" -> context.getString(R.string.progress_wait_subagent)
        "approval" -> context.getString(R.string.progress_wait_approval)
        "queued" -> context.getString(R.string.progress_wait_queued)
        "timer" -> context.getString(R.string.progress_wait_timer)
        "compacting" -> if (shouldUseEnglishModelLabels()) "Compacting context" else "正在压缩上下文"
        else -> ""
    }

    fun activityStateLabel(state: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        when (state?.trim()?.lowercase(Locale.ROOT)) {
            "returned", "completed", "done" -> if (english) "Done" else "已返回"
            "running", "in_progress" -> if (english) "Running" else "运行中"
            "scheduled", "queued" -> if (english) "Queued" else "已调度"
            "failed", "error" -> if (english) "Error" else "异常"
            else -> state?.trim().orEmpty().ifBlank { if (english) "Calling" else "调用中" }
        }

    fun activityStateLabel(context: Context, state: String?): String = when (state?.trim()?.lowercase(Locale.ROOT)) {
        "returned", "completed", "done" -> context.getString(R.string.progress_activity_returned)
        "running", "in_progress" -> context.getString(R.string.progress_activity_running)
        "scheduled", "queued" -> context.getString(R.string.progress_activity_scheduled)
        "failed", "error" -> context.getString(R.string.progress_activity_failed)
        else -> state?.trim().orEmpty().ifBlank { context.getString(R.string.progress_activity_calling) }
    }

    fun formatDurationCompact(durationMs: Long?): String {
        if (durationMs == null || durationMs < 0L) return ""
        return when {
            durationMs < 1000L -> "${durationMs}ms"
            durationMs < 60_000L -> String.format(Locale.US, "%.1fs", durationMs / 1000.0)
            else -> {
                val mins = durationMs / 60_000L
                val secs = (durationMs % 60_000L) / 1000L
                "${mins}m${secs}s"
            }
        }
    }

    fun formatElapsedMmSs(startIso: String?, nowMs: Long): String {
        val startMs = PocketModels.parseIsoMs(startIso)
        if (startMs <= 0L || nowMs < startMs) return ""
        val totalSec = ((nowMs - startMs) / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatElapsedCompact(startIso: String?, nowMs: Long): String {
        val startMs = PocketModels.parseIsoMs(startIso)
        if (startMs <= 0L || nowMs < startMs) return ""
        val totalSec = ((nowMs - startMs) / 1000L).coerceAtLeast(0L)
        return when {
            totalSec < 60L -> "${totalSec}s"
            totalSec < 3600L -> "${totalSec / 60L}m${String.format(Locale.US, "%02d", totalSec % 60L)}s"
            else -> "${totalSec / 3600L}h${String.format(Locale.US, "%02d", (totalSec % 3600L) / 60L)}m"
        }
    }

    fun staleWaitSeconds(lastEventAtIso: String?, nowMs: Long): Long {
        val lastMs = PocketModels.parseIsoMs(lastEventAtIso)
        if (lastMs <= 0L || nowMs <= lastMs) return 0L
        return (nowMs - lastMs) / 1000L
    }

    fun isStaleWait(lastEventAtIso: String?, nowMs: Long, thresholdMs: Long = 45_000L): Boolean {
        val lastMs = PocketModels.parseIsoMs(lastEventAtIso)
        return lastMs > 0L && (nowMs - lastMs) >= thresholdMs
    }

    /**
     * Exact remaining countdown for active wait/sleep/schedule timers:
     * - Returns `"MM:SS"` (or `"H:MM:SS"` if >= 1h) while remaining > 0s.
     * - Returns `""` when [dueAtIso] is invalid/blank or expired (`<= 0s`) so callers can
     *   honestly render `"即将唤醒"` / `"Due now"` instead of negative numbers.
     */
    fun formatRemainingMmSs(dueAtIso: String?, nowMs: Long): String {
        val dueMs = PocketModels.parseIsoMs(dueAtIso)
        if (dueMs <= 0L) return ""
        val remainingMs = dueMs - nowMs
        if (remainingMs <= 0L) return ""
        val totalSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    /**
     * Returns remaining progress fraction in `[0f, 1f]` for a bounded wait timer (1f at start -> 0f at dueAt),
     * or `null` if start/due bounds are missing or degenerate.
     */
    fun remainingProgressFraction(startedAtIso: String?, dueAtIso: String?, nowMs: Long, durationMs: Long? = null): Float? {
        val dueMs = PocketModels.parseIsoMs(dueAtIso)
        if (dueMs <= 0L) return null
        val startMs = PocketModels.parseIsoMs(startedAtIso)
        val totalMs = when {
            durationMs != null && durationMs > 0L -> durationMs
            startMs > 0L && dueMs > startMs -> dueMs - startMs
            else -> return null
        }
        val remainingMs = (dueMs - nowMs).coerceIn(0L, totalMs)
        return (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }

    fun isTimerDueNow(dueAtIso: String?, nowMs: Long): Boolean {
        val dueMs = PocketModels.parseIsoMs(dueAtIso)
        return dueMs > 0L && nowMs >= dueMs
    }

    fun formatCountdown(dueAtIso: String?, nowMs: Long, english: Boolean = shouldUseEnglishModelLabels()): String {
        val dueMs = PocketModels.parseIsoMs(dueAtIso)
        if (dueMs <= 0L) return ""
        val diffSec = (dueMs - nowMs) / 1000L
        return when {
            diffSec <= 60L -> if (english) "Soon" else "即将触发"
            diffSec < 3600L -> if (english) "in ${diffSec / 60L}m" else "${diffSec / 60L}分后"
            diffSec < 86_400L -> {
                val h = diffSec / 3600L
                val m = (diffSec % 3600L) / 60L
                if (english) {
                    if (m > 0L) "in ${h}h ${m}m" else "in ${h}h"
                } else {
                    if (m > 0L) "${h}小时${m}分后" else "${h}小时后"
                }
            }
            else -> if (english) "in ${diffSec / 86_400L}d" else "${diffSec / 86_400L}天后"
        }
    }

    fun formatCountdown(context: Context, dueAtIso: String?, nowMs: Long): String {
        val dueMs = PocketModels.parseIsoMs(dueAtIso)
        if (dueMs <= 0L) return ""
        val diffSec = (dueMs - nowMs) / 1000L
        return when {
            diffSec <= 60L -> context.getString(R.string.progress_countdown_soon)
            diffSec < 3600L -> context.getString(R.string.progress_countdown_mins, diffSec / 60L)
            diffSec < 86_400L -> {
                val h = diffSec / 3600L
                val m = (diffSec % 3600L) / 60L
                if (m > 0L) context.getString(R.string.progress_countdown_hours_mins, h, m)
                else context.getString(R.string.progress_countdown_hours, h)
            }
            else -> context.getString(R.string.progress_countdown_days, diffSec / 86_400L)
        }
    }

    /**
     * Resolves a concise 1-line headline for the collapsed progress bar:
     * pendingApproval -> focus -> active in-progress step -> active extension step -> explicit headline -> latest tool -> goal title -> status label.
     */
    fun resolveCompactHeadline(
        snapshot: RunProgressSnapshot?,
        chatStatus: String,
        fallbackTools: List<LiveToolActivity> = emptyList(),
        fallbackSteps: List<WorkbenchModels.PlanStepItem> = emptyList(),
        english: Boolean = shouldUseEnglishModelLabels()
    ): String {
        snapshot?.pendingApproval?.title?.takeIf { it.isNotBlank() }?.let { return it }
        snapshot?.compaction?.takeIf { it.isActive }?.let { c ->
            return if (english) {
                if (c.isAuto) "Auto-compacting context" else "Compacting context"
            } else {
                if (c.isAuto) "正在自动压缩上下文" else "正在压缩上下文"
            }
        }
        snapshot?.focus?.takeIf { it.isNotBlank() }?.let { return it }
        snapshot?.activeStep?.title?.takeIf { it.isNotBlank() }?.let { return it }
        snapshot?.let {
            PocketExtensionRegistry.resolveRunProgressHeadline(it.platform, it.extensions)
        }?.takeIf { it.isNotBlank() }?.let { return it }
        snapshot?.headline?.takeIf { it.isNotBlank() }?.let { return it }
        snapshot?.backgroundTaskCount?.takeIf { it > 0 }?.let { count ->
            return if (english) "$count background tasks running" else "后台 $count 个任务进行中"
        }
        val tools = snapshot?.activities?.takeIf { it.isNotEmpty() } ?: fallbackTools
        tools.lastOrNull()?.let { last ->
            val verb = if (last.state == "returned" || last.state == "completed") {
                if (english) "Done " else "已返回 "
            } else {
                ""
            }
            return "$verb${last.name}".trim()
        }
        snapshot?.goal?.title?.takeIf { it.isNotBlank() }?.let { return it }
        fallbackSteps.firstOrNull { it.state == "in_progress" }?.title?.takeIf { it.isNotBlank() }?.let { return it }
        if (english) {
            return when (chatStatus.trim().lowercase(Locale.ROOT)) {
                "running", "working", "thinking" -> "Working"
                "waiting_user", "waiting", "approval" -> "Waiting for input"
                "settled", "done", "completed" -> "Settled"
                "idle" -> "Idle"
                else -> fallbackStatusLabel(chatStatus)
            }
        }
        return fallbackStatusLabel(chatStatus)
    }

    private fun fallbackStatusLabel(status: String): String = when (status) {
        "running" -> "运行中"
        "unknown" -> "状态待同步"
        "waiting" -> "等待中"
        "accepted" -> "已到 PC"
        "queued" -> "等待发送"
        "applied" -> "窗口接手"
        "uncertain" -> "结果待核对"
        "cancelled" -> "已撤回"
        "rejected", "error" -> "异常"
        "done", "verified", "completed" -> "已完成"
        else -> "空闲"
    }

    fun parseProgressJson(
        json: JSONObject,
        fallbackPlatform: String = "",
        existing: RunProgressSnapshot? = null
    ): RunProgressSnapshot = parseProgressMap(jsonObjectToMap(json), fallbackPlatform, existing)

    fun toJson(snapshot: RunProgressSnapshot): JSONObject {
        val obj = JSONObject()
            .put("schemaVersion", snapshot.schemaVersion)
            .put("platform", snapshot.platform)
            .put("turnId", snapshot.turnId)
            .put("status", snapshot.status)
            .put("turnStartedAt", snapshot.turnStartedAt)
            .put("activeStepStartedAt", snapshot.activeStepStartedAt)
            .put("lastEventAt", snapshot.lastEventAt)
            .put("updatedAt", snapshot.updatedAt)
            .put("headline", snapshot.headline)
        if (snapshot.sessionId.isNotBlank()) obj.put("sessionId", snapshot.sessionId)
        snapshot.waitReason?.let { obj.put("waitReason", it) }
        snapshot.waitDetail?.let { obj.put("waitDetail", it) }
        snapshot.phase?.let { obj.put("phase", it) }
        snapshot.focus?.let { obj.put("focus", it) }
        snapshot.goal?.let { g ->
            val gObj = JSONObject()
                .put("title", g.title)
                .put("detail", g.detail)
                .put("status", g.status)
                .put("mode", g.mode)
            if (g.id.isNotBlank()) gObj.put("id", g.id)
            if (g.startedAt.isNotBlank()) gObj.put("startedAt", g.startedAt)
            if (g.updatedAt.isNotBlank()) gObj.put("updatedAt", g.updatedAt)
            if (g.completedAt.isNotBlank()) gObj.put("completedAt", g.completedAt)
            if (g.source.isNotBlank()) gObj.put("source", g.source)
            obj.put("goal", gObj)
        }
        if (snapshot.pastGoals.isNotEmpty()) {
            val arr = org.json.JSONArray()
            snapshot.pastGoals.forEach { g ->
                val gObj = JSONObject()
                    .put("title", g.title)
                    .put("detail", g.detail)
                    .put("status", g.status)
                    .put("mode", g.mode)
                if (g.id.isNotBlank()) gObj.put("id", g.id)
                if (g.startedAt.isNotBlank()) gObj.put("startedAt", g.startedAt)
                if (g.updatedAt.isNotBlank()) gObj.put("updatedAt", g.updatedAt)
                if (g.completedAt.isNotBlank()) gObj.put("completedAt", g.completedAt)
                if (g.source.isNotBlank()) gObj.put("source", g.source)
                arr.put(gObj)
            }
            obj.put("pastGoals", arr)
        }
        snapshot.pendingApproval?.let { a ->
            obj.put(
                "pendingApproval",
                JSONObject()
                    .put("kind", a.kind)
                    .put("title", a.title)
                    .put("summary", a.summary)
                    .put("at", a.at)
            )
        }
        if (snapshot.steps.isNotEmpty()) {
            val arr = org.json.JSONArray()
            snapshot.steps.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("title", s.title)
                        .put("status", s.status)
                        .put("note", s.note)
                )
            }
            obj.put("steps", arr)
        }
        if (snapshot.subagents.isNotEmpty()) {
            val arr = org.json.JSONArray()
            snapshot.subagents.forEach { sub ->
                arr.put(
                    JSONObject()
                        .put("id", sub.id)
                        .put("label", sub.label)
                        .put("status", sub.status)
                        .put("summary", sub.summary)
                        .put("startedAt", sub.startedAt)
                )
            }
            obj.put("subagents", arr)
        }
        snapshot.observedActivityCount?.takeIf { it > 0 }?.let { obj.put("observedActivityCount", it) }
        if (snapshot.backgroundTaskCount > 0) obj.put("backgroundTaskCount", snapshot.backgroundTaskCount)
        if (snapshot.waitTimers.isNotEmpty()) {
            val arr = org.json.JSONArray()
            snapshot.waitTimers.forEach { timer ->
                val to = JSONObject()
                    .put("id", timer.id)
                    .put("kind", timer.kind)
                    .put("source", timer.source)
                    .put("label", timer.label)
                    .put("startedAt", timer.startedAt)
                    .put("state", timer.state)
                timer.durationMs?.let { to.put("durationMs", it) }
                timer.dueAt?.takeIf { it.isNotBlank() }?.let { to.put("dueAt", it) }
                if (timer.cancellable) to.put("cancellable", true)
                timer.condition?.takeIf { it.isNotBlank() }?.let { to.put("condition", it) }
                timer.cronExpression?.takeIf { it.isNotBlank() }?.let { to.put("cronExpression", it) }
                arr.put(to)
            }
            obj.put("waitTimers", arr)
        }
        snapshot.compaction?.let { c ->
            val co = JSONObject()
                .put("state", c.state)
                .put("trigger", c.trigger)
            if (c.eventId.isNotBlank()) co.put("eventId", c.eventId)
            if (c.source.isNotBlank()) co.put("source", c.source)
            if (c.startedAt.isNotBlank()) co.put("startedAt", c.startedAt)
            if (c.completedAt.isNotBlank()) co.put("completedAt", c.completedAt)
            c.durationMs?.let { co.put("durationMs", it) }
            c.beforeTokens?.let { co.put("beforeTokens", it) }
            c.afterTokens?.let { co.put("afterTokens", it) }
            c.windowTokens?.let { co.put("windowTokens", it) }
            c.beforePercent?.let { co.put("beforePercent", it) }
            c.afterPercent?.let { co.put("afterPercent", it) }
            c.compactionCount?.let { co.put("compactionCount", it) }
            obj.put("compaction", co)
        }
        if (snapshot.activities.isNotEmpty()) {
            val arr = org.json.JSONArray()
            snapshot.activities.forEach { act ->
                val ao = JSONObject()
                    .put("id", act.id)
                    .put("title", act.name)
                    .put("state", act.state)
                    .put("summary", act.summary)
                act.activityOrdinal?.takeIf { it > 0 }?.let { ao.put("activityOrdinal", it) }
                act.durationMs?.let { ao.put("durationMs", it) }
                if (act.detailSummary.isNotBlank()) ao.put("detailSummary", act.detailSummary)
                if (act.toolKind.isNotBlank()) ao.put("toolKind", act.toolKind)
                if (act.target.isNotBlank()) ao.put("target", act.target)
                if (act.isSubagent) {
                    ao.put("isSubagent", true)
                    act.subagentRole?.let { ao.put("subagentRole", it) }
                }
                act.subagentLink?.let { ao.put("subagentLink", it.toJson()) }
                if (act.detailAvailable) ao.put("detailAvailable", true)
                act.exitCode?.let { ao.put("exitCode", it) }
                arr.put(ao)
            }
            obj.put("activities", arr)
        }
        snapshot.changes?.takeIf { !it.isEmpty }?.let { ch ->
            val filesArr = org.json.JSONArray()
            ch.files.forEach { f ->
                filesArr.put(JSONObject().put("path", f.path).put("basename", f.basename).put("op", f.op).put("count", f.count))
            }
            val commitsArr = org.json.JSONArray()
            ch.commits.forEach { c -> commitsArr.put(JSONObject().put("sha", c.sha).put("summary", c.summary)) }
            val docsArr = org.json.JSONArray()
            ch.docs.forEach { d -> docsArr.put(JSONObject().put("path", d.path).put("title", d.title)) }
            obj.put("changes", JSONObject().put("files", filesArr).put("commits", commitsArr).put("docs", docsArr))
        }
        snapshot.extensions.forEach { (extKey, payload) ->
            if (extKey.isNotBlank() && payload.isNotEmpty()) {
                obj.put(extKey, mapToJsonObject(payload))
            }
        }
        return obj
    }

    private fun mapToJsonObject(map: Map<*, *>): JSONObject {
        val out = JSONObject()
        map.forEach { (k, v) ->
            val key = k?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
            if (v != null) out.put(key, toJsonValue(v))
        }
        return out
    }

    private fun toJsonValue(value: Any?): Any? = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> mapToJsonObject(value)
        is List<*> -> org.json.JSONArray().apply { value.forEach { put(toJsonValue(it)) } }
        is Boolean, is Int, is Long, is Double, is Float, is String -> value
        else -> value.toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun parseProgressMap(
        raw: Map<String, Any?>,
        fallbackPlatform: String = "",
        existing: RunProgressSnapshot? = null
    ): RunProgressSnapshot {
        val isFullSnapshot = raw.containsKey("schemaVersion") || raw.containsKey("sessionId")
        val schemaVersion = optInt(raw, "schemaVersion") ?: existing?.schemaVersion ?: 1
        val platform = optStr(raw, "platform") ?: existing?.platform ?: fallbackPlatform
        val rawTurnId = optStr(raw, "turnId").orEmpty()
        val rawTurnStartedAt = optStr(raw, "turnStartedAt").orEmpty()
        val sameTurn = isSameTurn(existing, rawTurnId, rawTurnStartedAt)
        val keepExisting = existing != null && (!isFullSnapshot || sameTurn)
        val turnId = rawTurnId.ifBlank { if (keepExisting) existing!!.turnId else "" }
        val status = optStr(raw, "status") ?: existing?.status ?: "running"
        val turnStartedAt = rawTurnStartedAt.ifBlank { if (keepExisting) existing!!.turnStartedAt else "" }
        val activeStepStartedAt = if (raw.containsKey("activeStepStartedAt")) {
            optStr(raw, "activeStepStartedAt").orEmpty().ifBlank { if (keepExisting) existing!!.activeStepStartedAt else "" }
        } else if (keepExisting) existing!!.activeStepStartedAt else ""
        val updatedAt = optStr(raw, "updatedAt") ?: existing?.updatedAt.orEmpty()
        val lastEventAt = optStr(raw, "lastEventAt") ?: updatedAt.ifBlank { existing?.lastEventAt.orEmpty() }
        val waitReason = if (raw.containsKey("waitReason")) optStr(raw, "waitReason") ?: (if (keepExisting) existing!!.waitReason else null)
            else if (keepExisting) existing!!.waitReason else null
        val waitDetail = if (raw.containsKey("waitDetail")) cleanDisplayText(optStr(raw, "waitDetail")) ?: (if (keepExisting) existing!!.waitDetail else null)
            else if (keepExisting) existing!!.waitDetail else null
        val headline = if (raw.containsKey("headline")) cleanDisplayText(optStr(raw, "headline")).orEmpty().ifBlank { if (keepExisting) existing!!.headline else "" }
            else if (keepExisting) existing!!.headline else ""
        val phase = if (raw.containsKey("phase")) optStr(raw, "phase") ?: (if (keepExisting) existing!!.phase else null)
            else if (keepExisting) existing!!.phase else null

        val goalField = parseGoalField(raw)
        val goal = when {
            goalField.present -> goalField.goal
            keepExisting -> existing!!.goal
            else -> null
        }

        val pastGoalsField = parsePastGoalsField(raw)
        val pastGoals = when {
            pastGoalsField.present -> pastGoalsField.pastGoals
            keepExisting -> existing!!.pastGoals
            else -> emptyList()
        }

        val parsedFocus = if (raw.containsKey("focus")) cleanDisplayText(optStr(raw, "focus")) else null
        val focus = parsedFocus ?: if (keepExisting) existing!!.focus else null

        val pendingApproval = if (raw.containsKey("pendingApproval")) {
            val aRaw = optSubMap(raw, "pendingApproval")
            val title = aRaw?.let { optStr(it, "title") }
            if (aRaw != null && !title.isNullOrBlank()) {
                PendingApproval(
                    kind = optStr(aRaw, "kind") ?: "user_input",
                    title = title,
                    summary = optStr(aRaw, "summary").orEmpty(),
                    at = optStr(aRaw, "at").orEmpty()
                )
            } else null
        } else if (!isFullSnapshot) existing?.pendingApproval else null

        val hasStepsKey = raw.containsKey("steps") || raw.containsKey("items")
        val parsedSteps = if (hasStepsKey) {
            val arr = (raw["steps"] as? List<*>) ?: (raw["items"] as? List<*>) ?: emptyList<Any?>()
            arr.mapIndexedNotNull { idx, item ->
                val typed = item as? Map<String, Any?> ?: return@mapIndexedNotNull null
                val title = cleanDisplayText(optStr(typed, "title") ?: optStr(typed, "step"))
                    ?: return@mapIndexedNotNull null
                RunStepItem(
                    id = optStr(typed, "id") ?: "step-$idx",
                    title = title,
                    status = (optStr(typed, "status") ?: optStr(typed, "state") ?: "pending")
                        .lowercase(Locale.ROOT),
                    note = cleanDisplayText(optStr(typed, "note") ?: optStr(typed, "detail")).orEmpty()
                )
            }
        } else emptyList()
        val steps = if (parsedSteps.isNotEmpty()) parsedSteps else if (keepExisting) existing!!.steps else emptyList()

        val parsedSubagents = if (raw.containsKey("subagents")) {
            val arr = raw["subagents"] as? List<*> ?: emptyList<Any?>()
            arr.mapIndexedNotNull { idx, item ->
                val typed = item as? Map<String, Any?> ?: return@mapIndexedNotNull null
                val label = cleanDisplayText(optStr(typed, "label") ?: optStr(typed, "name"))
                    ?: return@mapIndexedNotNull null
                RunSubagentItem(
                    id = optStr(typed, "id") ?: "sub-$idx",
                    label = label,
                    status = optStr(typed, "status") ?: "running",
                    summary = cleanDisplayText(optStr(typed, "summary")).orEmpty(),
                    startedAt = optStr(typed, "startedAt").orEmpty()
                )
            }
        } else emptyList()
        val subagents = if (parsedSubagents.isNotEmpty()) parsedSubagents else if (keepExisting) existing!!.subagents else emptyList()

        val priorActivities = if (sameTurn) existing!!.activities.associateBy { it.id } else emptyMap()
        val parsedActivities = if (raw.containsKey("activities")) {
            val arr = raw["activities"] as? List<*> ?: emptyList<Any?>()
            arr.mapIndexedNotNull { idx, item ->
                val typed = item as? Map<String, Any?> ?: return@mapIndexedNotNull null
                val id = optStr(typed, "id") ?: "act-$idx"
                val previous = priorActivities[id]
                val child = typed["isSubagent"] as? Boolean ?: previous?.isSubagent ?: false
                val title = cleanDisplayText(optStr(typed, "title") ?: optStr(typed, "name"))
                    ?: if (shouldUseEnglishModelLabels()) "Tool" else "工具"
                LiveToolActivity(
                    id = id,
                    name = title,
                    state = optStr(typed, "state") ?: optStr(typed, "status") ?: "running",
                    summary = cleanDisplayText(optStr(typed, "summary") ?: optStr(typed, "detail")).orEmpty(),
                    durationMs = optLng(typed, "durationMs"),
                    detailSummary = cleanDisplayText(optStr(typed, "detailSummary")).orEmpty(),
                    toolKind = optStr(typed, "toolKind").orEmpty(),
                    target = optStr(typed, "target").orEmpty(),
                    exitCode = optInt(typed, "exitCode"),
                    isSubagent = child,
                    subagentRole = if (!child) null else if ("subagentRole" in typed) shortRole(optStr(typed, "subagentRole")) else previous?.subagentRole,
                    subagentLink = if ("subagentLink" in typed) SubagentLink.parse(typed["subagentLink"] as? Map<*, *>) else previous?.subagentLink,
                    detailAvailable = typed["detailAvailable"] == true && !optStr(typed, "id").isNullOrBlank(),
                    activityOrdinal = optInt(typed, "activityOrdinal")?.takeIf { it > 0 } ?: previous?.activityOrdinal
                )
            }
        } else emptyList()
        val normalizedStatus = status.trim().lowercase(Locale.ROOT)
        val authoritativeIdleActivities = isFullSnapshot &&
            normalizedStatus !in setOf("running", "waiting", "streaming") &&
            raw.containsKey("activities")
        val activities = when {
            authoritativeIdleActivities -> parsedActivities
            sameTurn -> mergeActivitiesPreserveOrder(existing!!.activities, parsedActivities)
            else -> parsedActivities
        }
        val extBgCount = optSubMap(raw, "extensions")?.let { optInt(it, "backgroundTaskCount") }
        val parsedBgCount = optInt(raw, "backgroundTaskCount") ?: extBgCount
        val backgroundTaskCount = when {
            parsedBgCount != null -> parsedBgCount.coerceAtLeast(0)
            isFullSnapshot -> 0
            keepExisting -> existing!!.backgroundTaskCount
            else -> 0
        }
        val waitTimers = if (raw.containsKey("waitTimers")) {
            val arr = raw["waitTimers"] as? List<*> ?: emptyList<Any?>()
            arr.mapNotNull { entry ->
                val tm = entry as? Map<String, Any?> ?: return@mapNotNull null
                val id = optStr(tm, "id") ?: return@mapNotNull null
                val kind = optStr(tm, "kind")?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                val source = optStr(tm, "source") ?: return@mapNotNull null
                val startedAt = optStr(tm, "startedAt") ?: return@mapNotNull null
                val label = cleanDisplayText(optStr(tm, "label")) ?: waitReasonLabel("timer")
                val state = optStr(tm, "state")?.lowercase(Locale.ROOT) ?: "active"
                WaitTimerItem(
                    id = id,
                    kind = kind,
                    source = source,
                    label = label,
                    startedAt = startedAt,
                    durationMs = optLng(tm, "durationMs")?.takeIf { it > 0L },
                    dueAt = optStr(tm, "dueAt"),
                    cancellable = tm["cancellable"] == true,
                    condition = optStr(tm, "condition"),
                    cronExpression = optStr(tm, "cronExpression"),
                    state = state
                )
            }.take(4)
        } else if (isFullSnapshot) {
            emptyList()
        } else if (keepExisting) {
            existing!!.waitTimers
        } else {
            emptyList()
        }
        val compaction = if (raw.containsKey("compaction")) {
            val cm = optSubMap(raw, "compaction")
            val cState = cm?.let { optStr(it, "state")?.lowercase(Locale.ROOT) }
            if (cm != null && cState in setOf("active", "completed", "failed")) {
                fun optDbl(m: Map<String, Any?>, k: String): Double? = when (val v = m[k]) {
                    is Number -> v.toDouble().takeIf { it.isFinite() }
                    is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                    else -> null
                }
                CompactionState(
                    state = cState!!,
                    trigger = optStr(cm, "trigger")?.lowercase(Locale.ROOT)?.takeIf { it in setOf("manual", "auto", "unknown") } ?: "unknown",
                    eventId = optStr(cm, "eventId").orEmpty(),
                    source = optStr(cm, "source").orEmpty(),
                    startedAt = optStr(cm, "startedAt").orEmpty(),
                    completedAt = optStr(cm, "completedAt").orEmpty(),
                    durationMs = optLng(cm, "durationMs")?.takeIf { it >= 0L },
                    beforeTokens = optLng(cm, "beforeTokens")?.takeIf { it > 0L },
                    afterTokens = optLng(cm, "afterTokens")?.takeIf { it >= 0L },
                    windowTokens = optLng(cm, "windowTokens")?.takeIf { it > 0L },
                    beforePercent = optDbl(cm, "beforePercent")?.takeIf { it in 0.0..100.0 },
                    afterPercent = optDbl(cm, "afterPercent")?.takeIf { it in 0.0..100.0 },
                    compactionCount = optInt(cm, "compactionCount")?.takeIf { it > 0 }
                )
            } else null
        } else if (isFullSnapshot) {
            null
        } else if (keepExisting) {
            existing!!.compaction
        } else {
            null
        }
        val parsedObservedActivityCount = optInt(raw, "observedActivityCount")?.takeIf { it > 0 }
        val maxKnownOrdinal = activities.mapNotNull { it.activityOrdinal }.maxOrNull()
        val observedActivityCount = when {
            sameTurn -> listOfNotNull(
                existing?.observedActivityCount?.takeIf { it > 0 },
                parsedObservedActivityCount,
                if (existing?.observedActivityCount != null || parsedObservedActivityCount != null) maxKnownOrdinal else null
            ).maxOrNull()
            else -> listOfNotNull(
                parsedObservedActivityCount,
                if (parsedObservedActivityCount != null) maxKnownOrdinal else null
            ).maxOrNull()
        }

        val parsedChanges = if (raw.containsKey("changes")) {
            val cRaw = optSubMap(raw, "changes")
            if (cRaw != null) {
                val files = (cRaw["files"] as? List<*>).orEmpty().mapNotNull { entry ->
                    val fm = entry as? Map<String, Any?> ?: return@mapNotNull null
                    val path = cleanDisplayText(optStr(fm, "path") ?: optStr(fm, "basename")) ?: return@mapNotNull null
                    val base = cleanDisplayText(optStr(fm, "basename")) ?: path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path }
                    ChangedFileItem(
                        path = path,
                        basename = base,
                        op = optStr(fm, "op") ?: "edit",
                        count = (optInt(fm, "count") ?: 1).coerceAtLeast(1)
                    )
                }.take(20)
                val commits = (cRaw["commits"] as? List<*>).orEmpty().mapNotNull { entry ->
                    val cm = entry as? Map<String, Any?> ?: return@mapNotNull null
                    val sha = optStr(cm, "sha") ?: return@mapNotNull null
                    ChangedCommitItem(sha = sha, summary = optStr(cm, "summary").orEmpty())
                }.take(5)
                val docs = (cRaw["docs"] as? List<*>).orEmpty().mapNotNull { entry ->
                    val dm = entry as? Map<String, Any?> ?: return@mapNotNull null
                    val path = cleanDisplayText(optStr(dm, "path")) ?: return@mapNotNull null
                    ChangedDocItem(
                        path = path,
                        title = cleanDisplayText(optStr(dm, "title")) ?: path.substringAfterLast('/').substringAfterLast('\\')
                    )
                }.take(5)
                val pc = RunChanges(files = files, commits = commits, docs = docs)
                if (pc.isEmpty) null else pc
            } else null
        } else null
        val changes = parsedChanges ?: if (keepExisting) existing!!.changes else null

        val parsedExtensions = LinkedHashMap<String, Map<String, Any?>>()
        if (keepExisting) {
            parsedExtensions.putAll(existing!!.extensions)
        }
        optSubMap(raw, "extensions")?.forEach { (k, v) ->
            val nested = v as? Map<String, Any?>
            if (nested != null && nested.isNotEmpty()) {
                parsedExtensions[k] = nested
            }
        }
        raw.forEach { (k, v) ->
            if (k !in KNOWN_CORE_PROGRESS_KEYS) {
                val extMap = v as? Map<String, Any?>
                if (extMap != null && extMap.isNotEmpty()) {
                    parsedExtensions[k] = extMap
                } else if (v == null && k in parsedExtensions) {
                    parsedExtensions.remove(k)
                }
            }
        }

        return RunProgressSnapshot(
            sessionId = optStr(raw, "sessionId") ?: existing?.sessionId.orEmpty(),
            schemaVersion = schemaVersion,
            platform = platform,
            turnId = turnId,
            status = status,
            turnStartedAt = turnStartedAt,
            activeStepStartedAt = activeStepStartedAt,
            lastEventAt = lastEventAt,
            updatedAt = updatedAt,
            waitReason = waitReason,
            waitDetail = waitDetail,
            headline = headline,
            phase = phase,
            goal = goal,
            pastGoals = pastGoals,
            focus = focus,
            pendingApproval = pendingApproval,
            steps = steps,
            subagents = subagents,
            activities = activities,
            observedActivityCount = observedActivityCount,
            changes = changes,
            extensions = parsedExtensions.toMap(),
            hasGoalField = goalField.present,
            backgroundTaskCount = backgroundTaskCount,
            waitTimers = waitTimers,
            compaction = compaction
        )
    }

    fun mergeLegacyPlan(
        existing: RunProgressSnapshot?,
        platform: String,
        steps: List<WorkbenchModels.PlanStepItem>
    ): RunProgressSnapshot {
        val base = existing ?: RunProgressSnapshot(platform = platform, turnStartedAt = PocketModels.nowIsoUtc())
        return base.copy(
            platform = base.platform.ifBlank { platform },
            lastEventAt = PocketModels.nowIsoUtc(),
            steps = steps.map {
                RunStepItem(
                    id = it.id,
                    title = it.title,
                    status = it.state.lowercase(Locale.ROOT)
                )
            }
        )
    }

    fun mergeLegacyActivities(
        existing: RunProgressSnapshot?,
        platform: String,
        activities: List<LiveToolActivity>
    ): RunProgressSnapshot {
        val nowIso = PocketModels.nowIsoUtc()
        val base = existing ?: RunProgressSnapshot(platform = platform, turnStartedAt = nowIso)
        val merged = mergeActivitiesPreserveOrder(base.activities, activities)
        val maxOrdinal = merged.mapNotNull { it.activityOrdinal }.maxOrNull()
        val observed = listOfNotNull(
            base.observedActivityCount?.takeIf { it > 0 },
            if (base.observedActivityCount != null) maxOrdinal else null
        ).maxOrNull()
        return base.copy(
            platform = base.platform.ifBlank { platform },
            turnStartedAt = base.turnStartedAt.ifBlank { nowIso },
            lastEventAt = nowIso,
            activities = merged,
            observedActivityCount = observed
        )
    }

    fun fixtureProgress(platform: String): RunProgressSnapshot {
        val nowMs = System.currentTimeMillis()
        val startIso = java.time.Instant.ofEpochMilli(nowMs - 142_000L).toString()
        val lastIso = java.time.Instant.ofEpochMilli(nowMs - 8_000L).toString()
        return when (platform.lowercase(Locale.ROOT)) {
            "antigravity" -> RunProgressSnapshot(
                schemaVersion = 2,
                platform = "antigravity",
                status = "running",
                turnStartedAt = startIso,
                lastEventAt = lastIso,
                phase = "execution",
                focus = "正在同步接入 v1.1 首屏进度与实时计时",
                steps = listOf(
                    RunStepItem("s1", "首屏第 1 页立即水合 progress 快照", "done"),
                    RunStepItem("s2", "接入本地 1s 计时与等待态识别", "done"),
                    RunStepItem("s3", "补充工作环境胶囊与变动清单", "in_progress", "保持零主屏新增占位"),
                    RunStepItem("s4", "跑通单元测试与 Release 编译", "pending")
                ),
                activities = listOf(
                    LiveToolActivity("ag-1", "读取文件 SessionHistoryController.kt", "returned", "已定位 cursor == null 节点", 120L, activityOrdinal = 1),
                    LiveToolActivity("ag-2", "修改文件 WorkbenchRunProgress.kt", "returned", "接入本地计时与变动速览", 340L, activityOrdinal = 2),
                    LiveToolActivity("ag-3", "运行 Android 构建或测试", "running", ":app:testDebugUnitTest", null, activityOrdinal = 3)
                ),
                observedActivityCount = 3,
                changes = RunChanges(
                    files = listOf(
                        ChangedFileItem("android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/progress/RunProgressModels.kt", "RunProgressModels.kt", "edit", 2),
                        ChangedFileItem("android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/workbench/WorkbenchRunProgress.kt", "WorkbenchRunProgress.kt", "edit", 1)
                    ),
                    docs = listOf(
                        ChangedDocItem("docs/designs/run-progress-contract-20261125.md", "跨平台运行进度契约 v1.1")
                    )
                )
            )
            else -> RunProgressSnapshot(
                schemaVersion = 2,
                platform = "codex",
                status = "running",
                turnStartedAt = startIso,
                lastEventAt = lastIso,
                waitReason = "tool",
                waitDetail = "执行回归测试",
                phase = "verification",
                goal = RunGoal(
                    title = "完成会话遥测网关采集、中继 304 透传与跨平台真机回读验收",
                    detail = "确保 Codex / Antigravity 与扩展平台单会话窗口占用与 Hamilton 分桶口径一致，验证大文件增量索引首屏 <150ms 后再提交。",
                    status = "active",
                    mode = "long_goal"
                ),
                focus = "正在复核分桶守恒与 Codex 38MB 增量游标计数",
                steps = listOf(
                    RunStepItem("c1", "完成三平台采集器与统一指标计算模块", "done"),
                    RunStepItem("c2", "隔离中继验证 ETag 304 零字节回包", "done"),
                    RunStepItem("c3", "复跑最终候选并独立对账真实 Codex 源文件计数", "in_progress")
                ),
                subagents = listOf(
                    RunSubagentItem("sub-1", "独立审查员", "running", "复核缓存失效与中继帧上限", startIso)
                ),
                activities = listOf(
                    LiveToolActivity("cx-1", "定位真实 Codex 压缩记录大小和失联子线程引用边界", "returned", "执行成功 · 发现 2 条已归档子线程", 2410L, activityOrdinal = 1),
                    LiveToolActivity("cx-2", "回读真实四平台、独立索引计数和最终分桶守恒校验", "returned", "执行成功 · 误差 0 token", 3180L, activityOrdinal = 2),
                    LiveToolActivity("cx-3", "调用 wait 等待独立审查子会话返回", "returned", "已收到审查结论", 14200L, activityOrdinal = 3),
                    LiveToolActivity("cx-4", "复跑最终候选并独立对账真实 Codex 源文件与中继回包", "running", "tests/session-telemetry.relay.test.mjs", null, activityOrdinal = 4)
                ),
                observedActivityCount = 4,
                changes = RunChanges(
                    files = listOf(
                        ChangedFileItem("gateway/application/session-telemetry.mjs", "session-telemetry.mjs", "edit", 3),
                        ChangedFileItem("gateway/http/sse.mjs", "sse.mjs", "edit", 2)
                    ),
                    commits = listOf(
                        ChangedCommitItem("e359d88", "接入三平台会话遥测与条件缓存")
                    )
                )
            )
        }
    }
}
