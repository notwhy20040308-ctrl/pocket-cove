package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject

internal fun projectPlatformFilters(
    descriptors: Map<String, PlatformDescriptor>,
    sessions: List<PocketModels.SessionItem>,
    allLabel: String,
): List<Pair<String, String>> =
    listOf("all" to allLabel) + (descriptors.keys + sessions.map { it.agent })
        .asSequence().filter { it.isNotBlank() && it != "all" }.distinct()
        .map { it to (descriptors[it]?.label ?: platformName(it)) }.toList()

internal const val UNASSIGNED_NAME = "日常闲聊 / 未归类"

internal fun projectGroups(
    sessions: JSONArray,
    timeline: JSONObject?,
    catalogue: JSONObject?,
    scopedTimeline: JSONObject?
): List<TimelineModel.ProjectGroup> {
    val fallback = TimelineModel.buildFallback(sessions)
    val server = TimelineModel.fromServer(timeline)
    // Locally generated entries carry their original DTO. Rebuild those groups from the directory cache.
    val groups = server.filterNot { g -> g.entries.any { it.has("_session") } }.associateByTo(linkedMapOf()) { it.id }
    for (group in fallback) groups.putIfAbsent(group.id, group)
    for (group in TimelineModel.fromServer(scopedTimeline)) groups[group.id] = group
    for (summary in TimelineModel.fromServer(catalogue)) {
        val group = groups.getOrPut(summary.id) { summary }
        group.name = summary.name
        group.sessionCount = summary.sessionCount
        group.activeCount = summary.activeCount
        group.milestoneCount = summary.milestoneCount
        group.byPlatform = summary.byPlatform
        group.partial = summary.partial
    }
    val unassigned = groups.remove("") ?: TimelineModel.ProjectGroup().apply {
        id = ""
        name = UNASSIGNED_NAME
    }
    return groups.values + unassigned
}

internal fun projectMembers(
    group: TimelineModel.ProjectGroup,
    sessions: List<PocketModels.SessionItem>,
    platform: String?,
    parse: (JSONObject) -> PocketModels.SessionItem
): List<PocketModels.SessionItem> {
    val known = sessions.associateBy { it.id }
    val members = sessions.filter { it.projectId.orEmpty() == group.id }.toMutableList()
    for (entry in group.entries) {
        if (entry.optString("kind") != "session") continue
        val id = entry.optString("sessionId")
        if (id.isBlank() || id in known) continue
        val agent = entry.optString("agent")
        val raw = entry.optJSONObject("_session") ?: JSONObject().apply {
            put("id", id)
            put("agent", agent)
            put("projectId", if (entry.has("projectId")) entry.get("projectId") else group.id)
            put("projectName", group.name)
            put("projectSource", entry.opt("projectSource"))
            put("title", entry.optString("title"))
            put("preview", entry.optString("summary"))
            put("updatedAt", entry.optString("time"))
            put("status", entry.optString("status"))
            put("writable", entry.optBoolean("writable"))
            put("capabilities", entry.optJSONArray("capabilities"))
        }
        parse(raw).takeIf { it.projectId.orEmpty() == group.id }?.let(members::add)
    }
    return members.distinctBy { it.id }.filter { platform == null || platform == "all" || it.agent == platform }
        .sortedWith(compareByDescending<PocketModels.SessionItem> { it.timestampMs }.thenBy { it.id })
}

internal fun TimelineModel.ProjectGroup.visibleCount(platform: String, members: Int): Int =
    if (platform == "all") sessionCount else byPlatform?.optJSONObject(platform)?.optInt("sessionCount") ?: members

internal fun classificationReceipt(raw: JSONObject, receipt: JSONObject): JSONObject {
    if (receipt.optBoolean("replayed")) return raw
    require(receipt.optString("sessionId") == raw.optString("id") && receipt.has("projectId"))
    return JSONObject(raw.toString()).apply {
        remove("projectName")
        for (key in listOf("projectId", "project", "projectSource", "projectReason", "projectRevision")) {
            put(key, receipt.opt(key))
        }
    }
}

internal fun moveProjectCounts(
    snapshot: JSONObject?, old: PocketModels.SessionItem, new: PocketModels.SessionItem, receipt: JSONObject
): JSONObject? {
    if (snapshot == null) return null
    val result = JSONObject(snapshot.toString())
    result.put("projectRevision", receipt.opt("projectRevision") ?: receipt.opt("revision"))
    if (old.projectId == new.projectId) return result
    val groups = result.optJSONArray("projects") ?: return result
    val active = new.status in setOf("running", "waiting", "queued", "streaming", "in_progress")
    fun adjust(counts: JSONObject, delta: Int) {
        counts.put("sessionCount", (counts.optInt("sessionCount") + delta).coerceAtLeast(0))
        if (active) counts.put("activeSessionCount", (counts.optInt("activeSessionCount") + delta).coerceAtLeast(0))
    }
    for (i in 0 until groups.length()) {
        val g = groups.getJSONObject(i)
        val id = if (g.isNull("id")) "" else g.getString("id")
        val delta = when (id) {
            old.projectId -> -1
            new.projectId -> 1
            else -> continue
        }
        adjust(g, delta)
        g.optJSONObject("byPlatform")?.let { platforms ->
            val counts = platforms.optJSONObject(new.agent) ?: JSONObject()
            adjust(counts, delta)
            platforms.put(new.agent, counts)
        }
        val entries = g.optJSONArray("entries") ?: continue
        for (j in entries.length() - 1 downTo 0) {
            val entry = entries.optJSONObject(j) ?: continue
            if (entry.optString("kind") == "session" && entry.optString("sessionId") == new.id) entries.remove(j)
        }
    }
    return result
}

internal fun projectOperation(action: String, target: String?, previous: String): JSONObject {
    val last = runCatching { JSONObject(previous) }.getOrNull()
    if (last?.optString("action") == action && last.opt("projectId") == target && last.optString("operationId").isNotBlank()) return last
    return JSONObject().put("action", action).put("projectId", target)
        .put("operationId", java.util.UUID.randomUUID().toString())
}

internal fun revisionsAgree(revisions: List<String>): Boolean =
    revisions.filter(String::isNotBlank).distinct().size <= 1

// Project services may lag or be offline while the session directory is live.
internal fun shouldKeepProjectSnapshot(consistent: Boolean, timeline: JSONObject?, catalogue: JSONObject?): Boolean =
    !consistent || (timeline?.optBoolean("apmAvailable", true) == false && catalogue?.optBoolean("apmAvailable", true) == true)

internal fun sessionsWithCachedProjects(fresh: JSONArray, cached: JSONArray): JSONArray {
    val oldById = (0 until cached.length()).mapNotNull { cached.optJSONObject(it) }.associateBy { it.optString("id") }
    val projectFields = listOf("projectId", "projectName", "project", "projectSource", "projectReason", "projectRevision")
    for (i in 0 until fresh.length()) {
        val row = fresh.optJSONObject(i) ?: continue
        val old = oldById[row.optString("id")]
        for (field in projectFields) row.put(field, old?.opt(field))
    }
    return fresh
}
