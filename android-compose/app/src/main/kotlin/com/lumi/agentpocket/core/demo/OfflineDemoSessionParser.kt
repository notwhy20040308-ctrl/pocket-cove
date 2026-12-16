package com.lumi.agentpocket

import android.graphics.Color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared JSON/timestamp helpers and session/progress/queue/pending parsers for Offline Demo Mode.
 */
internal object OfflineDemoSessionParser {

    fun formatIsoUtc(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    fun offsetIso(nowMs: Long, offsetSec: Long): String = formatIsoUtc(nowMs + offsetSec * 1000L)

    fun parseColorHex(raw: String, fallback: Int): Int =
        runCatching { Color.parseColor(raw) }.getOrDefault(fallback)

    fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    fun materializeGoalJson(raw: JSONObject, nowMs: Long): JSONObject = JSONObject().apply {
        put("goalId", raw.optString("goalId", ""))
        put("title", raw.optString("title", ""))
        put("detail", raw.optString("detail", ""))
        put("status", raw.optString("status", "active"))
        put("mode", raw.optString("mode", "long_goal"))
        if (raw.has("startedOffsetSec")) put("startedAt", offsetIso(nowMs, raw.optLong("startedOffsetSec", 0L)))
        if (raw.has("updatedOffsetSec")) put("updatedAt", offsetIso(nowMs, raw.optLong("updatedOffsetSec", 0L)))
        if (raw.has("completedOffsetSec")) put("completedAt", offsetIso(nowMs, raw.optLong("completedOffsetSec", 0L)))
        raw.optString("source", "").takeIf { it.isNotBlank() }?.let { put("source", it) }
    }

    fun parseRunGoal(raw: JSONObject, nowMs: Long): RunProgressModels.RunGoal = RunProgressModels.RunGoal(
        title = raw.optString("title", ""),
        detail = raw.optString("detail", ""),
        status = raw.optString("status", "active"),
        mode = raw.optString("mode", "long_goal"),
        id = raw.optString("goalId", ""),
        startedAt = if (raw.has("startedOffsetSec")) offsetIso(nowMs, raw.optLong("startedOffsetSec", 0L)) else "",
        updatedAt = if (raw.has("updatedOffsetSec")) offsetIso(nowMs, raw.optLong("updatedOffsetSec", 0L)) else "",
        completedAt = if (raw.has("completedOffsetSec")) offsetIso(nowMs, raw.optLong("completedOffsetSec", 0L)) else "",
        source = raw.optString("source", "")
    )

    fun runGoalToJson(goal: RunProgressModels.RunGoal): JSONObject = JSONObject().apply {
        put("goalId", goal.id)
        put("title", goal.title)
        put("detail", goal.detail)
        put("status", goal.status)
        put("mode", goal.mode.ifBlank { "long_goal" })
        if (goal.startedAt.isNotBlank()) put("startedAt", goal.startedAt)
        if (goal.updatedAt.isNotBlank()) put("updatedAt", goal.updatedAt)
        if (goal.completedAt.isNotBlank()) put("completedAt", goal.completedAt)
        if (goal.source.isNotBlank()) put("source", goal.source)
    }

    fun parseLiveActivities(arr: JSONArray?): List<LiveToolActivity> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                add(
                    LiveToolActivity(
                        id = a.optString("id", "act-$i"),
                        name = a.optString("name", ""),
                        state = a.optString("state", "returned"),
                        summary = a.optString("summary", ""),
                        durationMs = if (a.has("durationMs") && !a.isNull("durationMs")) a.optLong("durationMs") else null,
                        detailSummary = a.optString("name", ""),
                        toolKind = a.optString("toolKind", "command"),
                        exitCode = if (a.has("exitCode") && !a.isNull("exitCode")) a.optInt("exitCode") else null,
                        detailAvailable = a.optBoolean("detailAvailable", true)
                    )
                )
            }
        }
    }

    fun buildSessions(pack: JSONObject): List<PocketModels.SessionItem> {
        val arr = pack.optJSONArray("sessions") ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        val isZh = pack.optString("locale", "en") == "zh"
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseSessionObject(obj, nowMs, isZh))
            }
        }
    }

    fun parseSessionObject(obj: JSONObject, nowMs: Long, isZh: Boolean = false): PocketModels.SessionItem {
        val sid = obj.optString("id", "")
        val agentName = obj.optString("agent", "codex")
        val updatedTs = nowMs + obj.optLong("updatedOffsetSec", -60L) * 1000L
        val updatedIso = formatIsoUtc(updatedTs)
        val isArchived = obj.optBoolean("archived", false)
        val archivedIso = when {
            !isArchived -> ""
            obj.has("archivedOffsetSec") -> offsetIso(nowMs, obj.optLong("archivedOffsetSec", -3_600L))
            else -> obj.optString("archivedAt", "").ifBlank { updatedIso }
        }
        val turnStartIso = if (obj.has("turnStartedOffsetSec")) {
            offsetIso(nowMs, obj.optLong("turnStartedOffsetSec", -30L))
        } else ""
        val caps = jsonStringList(obj.optJSONArray("capabilities"))
        val goalObj = obj.optJSONObject("goal")?.let { materializeGoalJson(it, nowMs) }
        val packPastGoals = buildList {
            val src = obj.optJSONArray("pastGoals")
            if (src != null) {
                for (j in 0 until src.length()) {
                    src.optJSONObject(j)?.let { add(parseRunGoal(it, nowMs)) }
                }
            }
        }
        val extraPastGoals = OfflineDemoShowcaseData.pastGoalsForSession(sid, isZh, nowMs)
        val mergedPastGoals = RunProgressModels.dedupePastGoals(packPastGoals + extraPastGoals, limit = 5)
        val pastGoalsArr = if (mergedPastGoals.isNotEmpty()) {
            JSONArray().apply {
                mergedPastGoals.forEach { put(runGoalToJson(it)) }
            }
        } else null
        val projectIdStr = obj.optString("projectId", "")
        val projectNameStr = obj.optString("projectName", "")
        val normalizedSendModes = obj.optJSONObject("sendModes")?.let { src ->
            JSONObject(src.toString()).apply {
                // Normalize legacy "queued" key to wire "wait" key so WorkbenchModels.parseSendModes enables queueing.
                if (!has("wait") && has("queued")) {
                    put("wait", optJSONObject("queued")?.let { JSONObject(it.toString()) })
                }
            }
        }
        val slashScope = if (agentName.equals("antigravity", ignoreCase = true) || sid.contains("agy", ignoreCase = true)) {
            "demo:antigravity"
        } else {
            "demo:codex"
        }
        val rawObj = JSONObject().apply {
            put("id", sid)
            put("agent", agentName)
            put("title", obj.optString("displayTitle", ""))
            put("displayTitle", obj.optString("displayTitle", ""))
            put("preview", obj.optString("preview", ""))
            put("status", obj.optString("status", "idle"))
            obj.optString("runHeadline", "").takeIf { it.isNotBlank() }?.let { put("runHeadline", it) }
            if (turnStartIso.isNotBlank()) put("turnStartedAt", turnStartIso)
            obj.optString("currentTurnId", "").takeIf { it.isNotBlank() }?.let { put("currentTurnId", it) }
            obj.optString("accountRef", "").takeIf { it.isNotBlank() }?.let { put("accountRef", it) }
            put("modelId", obj.optString("modelId", ""))
            obj.optString("cwd", "").takeIf { it.isNotBlank() }?.let { put("cwd", it) }
            put("writable", obj.optBoolean("writable", !isArchived))
            put("updatedAt", updatedIso)
            put("timestampMs", updatedTs)
            if (isArchived) {
                put("archived", true)
                if (archivedIso.isNotBlank()) put("archivedAt", archivedIso)
            }
            if (obj.optBoolean("isSubagent", false)) {
                put("isSubagent", true)
                put("parentSessionId", obj.optString("parentSessionId", ""))
                put("subagentRole", obj.optString("subagentRole", ""))
                put("subagentNickname", obj.optString("subagentNickname", ""))
            }
            if (obj.has("subagentCount")) {
                put("subagentCount", obj.optInt("subagentCount", 0))
                put("activeSubagentCount", obj.optInt("activeSubagentCount", 0))
            }
            put("capabilities", JSONArray(caps))
            if (normalizedSendModes != null) put("sendModes", normalizedSendModes)
            put(
                "slashCatalog",
                obj.optJSONObject("slashCatalog")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    .put("scopeId", slashScope)
                    .put("catalogRevision", "demo-slash-v1")
                    .put("availability", "available")
            )
            if (goalObj != null) put("goal", goalObj)
            if (pastGoalsArr != null) put("pastGoals", pastGoalsArr)
            if (projectIdStr.isNotBlank()) {
                put("project", JSONObject().put("id", projectIdStr).put("name", projectNameStr))
            }
        }
        return PocketModels.SessionItem().apply {
            id = sid
            agent = agentName
            nativeId = obj.optString("nativeId", sid)
            displayTitle = obj.optString("displayTitle", "")
            preview = obj.optString("preview", "")
            status = obj.optString("status", "idle")
            runHeadline = obj.optString("runHeadline", "")
            turnStartedAt = turnStartIso
            currentTurnId = obj.optString("currentTurnId", "")
            writable = obj.optBoolean("writable", !isArchived)
            archived = isArchived
            archivedAt = archivedIso
            updatedAt = updatedIso
            timestampMs = updatedTs
            turnCount = obj.optInt("turnCount", 0)
            sessionKind = if (obj.optBoolean("isSubagent", false)) "subagent" else "primary"
            parentSessionId = obj.optString("parentSessionId", "")
            subagentRole = obj.optString("subagentRole", "")
            subagentNickname = obj.optString("subagentNickname", "")
            if (obj.has("subagentCount")) {
                subagentCount = obj.optInt("subagentCount", 0)
                activeSubagentCount = obj.optInt("activeSubagentCount", 0)
                hasExplicitActiveSubagentCount = true
            }
            projectId = projectIdStr
            projectName = projectNameStr
            projectSource = if (projectIdStr.isNotBlank()) "path" else ""
            projectReason = ""
            projectRevision = ""
            projectColor = parseColorHex(obj.optString("projectColorHex", "#2ABAAA"), 0xFF2ABAAA.toInt())
            accountRef = obj.optString("accountRef", "")
            modelId = obj.optString("modelId", "")
            capabilities.addAll(caps)
            if (goalObj != null) {
                hasGoalField = true
                goalJson = goalObj
            }
            if (pastGoalsArr != null) {
                hasPastGoalsField = true
                pastGoalsJson = pastGoalsArr
            }
            raw = rawObj
        }
    }

    fun buildSubagentSessions(pack: JSONObject, parentSessionId: String): List<PocketModels.SessionItem> {
        val arr = pack.optJSONObject("subagentsByParent")?.optJSONArray(parentSessionId) ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseSessionObject(it, nowMs)) }
            }
        }
    }

    fun buildQueuedOps(pack: JSONObject, sessionId: String): List<QueuedOperationItem> {
        val arr = pack.optJSONObject("queuedOperationsBySession")?.optJSONArray(sessionId) ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val q = arr.optJSONObject(i) ?: continue
                add(
                    QueuedOperationItem(
                        operationId = q.optString("operationId", "demo-op-$i"),
                        reference = q.optString("reference", ""),
                        text = q.optString("text", ""),
                        receiptState = q.optString("receiptState", "queued"),
                        waitReason = q.optString("waitReason", "WAITING_FOR_ACTIVE_TURN"),
                        waitingAhead = q.optString("waitingAhead", ""),
                        createdAt = offsetIso(nowMs, q.optLong("offsetSec", -(arr.length() - i) * 10L)),
                        canCancel = q.optBoolean("canCancel", true),
                        canPromote = q.optBoolean("canPromote", true)
                    )
                )
            }
        }
    }

    fun buildRunProgress(pack: JSONObject, sessionId: String): RunProgressModels.RunProgressSnapshot? {
        val obj = pack.optJSONObject("runProgressBySession")?.optJSONObject(sessionId) ?: return null
        val isZh = pack.optString("locale", "en") == "zh"
        val nowMs = System.currentTimeMillis()
        val nowIso = formatIsoUtc(nowMs)
        val stepsArr = obj.optJSONArray("steps")
        val parsedSteps = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    add(
                        RunProgressModels.RunStepItem(
                            id = s.optString("id", "step-$i"),
                            title = s.optString("title", ""),
                            status = s.optString("status", "pending")
                        )
                    )
                }
            }
        }
        val steps = parsedSteps.ifEmpty { OfflineDemoShowcaseData.goalStepsForSession(sessionId, isZh) }
        val subsArr = obj.optJSONArray("subagents")
        val subagents = buildList {
            if (subsArr != null) {
                for (i in 0 until subsArr.length()) {
                    val sub = subsArr.optJSONObject(i) ?: continue
                    add(
                        RunProgressModels.RunSubagentItem(
                            id = sub.optString("id", "sub-$i"),
                            label = sub.optString("label", ""),
                            status = sub.optString("status", "idle"),
                            summary = sub.optString("summary", ""),
                            startedAt = offsetIso(nowMs, sub.optLong("startedOffsetSec", -60L))
                        )
                    )
                }
            }
        }
        val changesObj = obj.optJSONObject("changes")
        val changes = changesObj?.let { c ->
            val files = buildList {
                val fa = c.optJSONArray("files")
                if (fa != null) {
                    for (i in 0 until fa.length()) {
                        val f = fa.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedFileItem(f.optString("path"), f.optString("basename"), f.optString("op", "edit"), f.optInt("count", 1)))
                    }
                }
            }
            val commits = buildList {
                val ca = c.optJSONArray("commits")
                if (ca != null) {
                    for (i in 0 until ca.length()) {
                        val cm = ca.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedCommitItem(cm.optString("sha"), cm.optString("summary")))
                    }
                }
            }
            val docs = buildList {
                val da = c.optJSONArray("docs")
                if (da != null) {
                    for (i in 0 until da.length()) {
                        val d = da.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedDocItem(d.optString("path"), d.optString("title")))
                    }
                }
            }
            RunProgressModels.RunChanges(files = files, commits = commits, docs = docs)
        }
        val goalObj = obj.optJSONObject("goal")?.let { parseRunGoal(it, nowMs) }
        val packPastGoals = buildList {
            val pa = obj.optJSONArray("pastGoals")
            if (pa != null) {
                for (i in 0 until pa.length()) {
                    pa.optJSONObject(i)?.let { add(parseRunGoal(it, nowMs)) }
                }
            }
        }
        val pastGoals = RunProgressModels.dedupePastGoals(
            packPastGoals + OfflineDemoShowcaseData.pastGoalsForSession(sessionId, isZh, nowMs),
            limit = 5
        )
        val focusText = obj.optString("focus", "").ifBlank {
            OfflineDemoShowcaseData.goalFocusForSession(sessionId, isZh)
        }.ifBlank { null }
        return RunProgressModels.RunProgressSnapshot(
            schemaVersion = 2,
            platform = obj.optString("platform", "codex"),
            turnId = obj.optString("turnId", ""),
            status = obj.optString("status", "running"),
            turnStartedAt = offsetIso(nowMs, obj.optLong("turnStartedOffsetSec", -30L)),
            activeStepStartedAt = if (obj.has("activeStepStartedOffsetSec")) offsetIso(nowMs, obj.optLong("activeStepStartedOffsetSec", -10L)) else "",
            lastEventAt = nowIso,
            updatedAt = nowIso,
            waitReason = obj.optString("waitReason", "").ifBlank { null },
            waitDetail = obj.optString("waitDetail", "").ifBlank { null },
            headline = obj.optString("headline", ""),
            phase = obj.optString("phase", "").ifBlank { null },
            goal = goalObj,
            pastGoals = pastGoals,
            focus = focusText,
            steps = steps,
            subagents = subagents,
            activities = parseLiveActivities(obj.optJSONArray("activities")),
            changes = changes,
            sessionId = sessionId,
            hasGoalField = goalObj != null
        )
    }

    fun buildPendingInteractions(pack: JSONObject): List<PendingInteraction> {
        val arr = pack.optJSONArray("pendingInteractions") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                runCatching { decodePendingCard(item) }.getOrNull()?.let(::add)
            }
        }
    }

    fun buildArchivedHosts(pack: JSONObject): List<ArchivedHostDescriptor> {
        val arr = pack.optJSONArray("archivedHosts") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val h = arr.optJSONObject(i) ?: continue
                val hostId = h.optString("hostId", "").trim()
                val gatewayId = h.optString("gatewayId", "").trim()
                if (hostId.isEmpty() || gatewayId.isEmpty()) continue
                add(
                    ArchivedHostDescriptor(
                        hostId = hostId,
                        gatewayId = gatewayId,
                        deviceBadge = h.optString("deviceBadge", "").trim(),
                        deviceName = h.optString("deviceName", "").trim().ifBlank { hostId },
                        isActiveHost = h.optBoolean("isActiveHost", i == 0),
                        slotNumber = h.optInt("slotNumber", i + 1),
                    )
                )
            }
        }
    }

    fun buildArchivedSessions(pack: JSONObject): List<ArchivedSessionEntry> {
        val arr = pack.optJSONArray("archivedSessions") ?: return emptyList()
        val hosts = buildArchivedHosts(pack)
        if (hosts.isEmpty()) return emptyList()
        val hostsById = hosts.associateBy { it.hostId }
        val fallbackHost = hosts.first()
        val nowMs = System.currentTimeMillis()
        val isZh = pack.optString("locale", "en") == "zh"
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val src = arr.optJSONObject(i) ?: continue
                val host = hostsById[src.optString("hostId", "").trim()] ?: fallbackHost
                val normalized = JSONObject(src.toString()).apply {
                    put("archived", true)
                    put("writable", false)
                    if (!has("capabilities")) {
                        put("capabilities", JSONArray(listOf("read", "unarchive")))
                    }
                }
                val item = parseSessionObject(normalized, nowMs, isZh)
                if (item.id.isBlank()) continue
                val targetSessionKey = if (item.id.startsWith("fixture:demo:")) {
                    "demo:${item.id.removePrefix("fixture:demo:")}"
                } else {
                    item.id
                }
                val target = runCatching { DeviceSessionTarget(host.gatewayId, targetSessionKey) }.getOrNull()
                    ?: continue
                add(
                    ArchivedSessionEntry(
                        target = target,
                        hostId = host.hostId,
                        deviceBadge = host.deviceBadge,
                        deviceName = host.deviceName,
                        isActiveHost = host.isActiveHost,
                        item = item,
                    )
                )
            }
        }
    }
}
