package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val GROUPS_PATH = "/api/agents/session-groups"

@Immutable
internal data class SessionGroup(
    val id: String, val name: String, val pinned: Boolean, val order: Int,
    val colorToken: String = "accent", val leadId: String = "", val runningCount: Int = 0,
    val pendingCount: Int = 0, val totalCount: Int = 0, val focusPreview: String = "",
    val workerIds: Set<String> = emptySet(), val audience: String = "human",
)

@Immutable
internal class DeckMember(
    val id: String, val title: String, val preview: String, val active: Boolean, val pending: Boolean,
    val pendingTitle: String, val progress: String, val goal: String, val pinned: Boolean,
    val children: Int, val parent: String, val updatedAt: String, val raw: JSONObject,
    val projection: SessionProjection? = null, val operatorKind: String = "human",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeckMember) return false
        return id == other.id && title == other.title && preview == other.preview &&
            active == other.active && pending == other.pending && pendingTitle == other.pendingTitle &&
            progress == other.progress && goal == other.goal && pinned == other.pinned &&
            children == other.children && parent == other.parent && updatedAt == other.updatedAt &&
            operatorKind == other.operatorKind
    }

    override fun hashCode(): Int {
        var r = id.hashCode()
        r = 31 * r + title.hashCode()
        r = 31 * r + preview.hashCode()
        r = 31 * r + active.hashCode()
        r = 31 * r + pending.hashCode()
        r = 31 * r + pendingTitle.hashCode()
        r = 31 * r + progress.hashCode()
        r = 31 * r + goal.hashCode()
        r = 31 * r + pinned.hashCode()
        r = 31 * r + children
        r = 31 * r + parent.hashCode()
        r = 31 * r + updatedAt.hashCode()
        r = 31 * r + operatorKind.hashCode()
        return r
    }
}

private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)

private fun resolveAudience(name: String, explicit: String): String {
    if (explicit == "ai" || explicit == "human") return explicit
    val trimmed = name.trim()
    return if (trimmed.startsWith("AI 后台") || trimmed.startsWith("AI 工蜂") || trimmed.startsWith("AI 测试") || trimmed == "测试与探针") "ai" else "human"
}

@Immutable
internal data class GroupDirectory(
    val revision: Long = -1,
    val groups: List<SessionGroup> = emptyList(),
    val assignments: Map<String, String> = emptyMap(),
    val canUndo: Boolean = false,
    val members: Map<String, DeckMember> = emptyMap(),
    val partial: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): GroupDirectory {
            val rows = json.getJSONArray("groups")
            val groups = List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val workers = row.optJSONArray("workerSessionIds")
                val groupName = row.getString("name")
                SessionGroup(row.getString("groupId"), groupName, row.getBoolean("pinned"), row.getInt("sortOrder"),
                    row.optString("colorToken", "accent"), row.text("leadSessionId"), row.optInt("runningCount"),
                    row.optInt("pendingCount"), row.optInt("totalCount"), row.text("focusPreview"),
                    (0 until (workers?.length() ?: 0)).map { workers!!.getString(it) }.toSet(),
                    resolveAudience(groupName, row.text("audience")))
            }.sortedWith(compareByDescending<SessionGroup> { it.pinned }.thenBy { it.order })
            val ids = json.getJSONObject("assignments")
            val facts = json.optJSONObject("members") ?: JSONObject()
            val members = facts.keys().asSequence().associateWith { id ->
                val row = facts.getJSONObject(id)
                // Pre-parse SessionProjection on IO thread so Compose never parses JSONObject on the main thread.
                val preParsed = runCatching { PocketModels.parseSession(row, null).forTheme() }.getOrNull()
                DeckMember(id, row.text("title"), row.text("summary").ifBlank { row.text("preview") }, row.optBoolean("active"),
                    row.optBoolean("pending"), row.text("pendingTitle"), row.text("runHeadline"), row.text("goalTitle"), row.optBoolean("pinned"),
                    row.optInt("activeSubagentCount"), row.text("parentSessionId"), row.text("updatedAt"), row, preParsed,
                    row.text("operatorKind").ifBlank { "human" })
            }
            return GroupDirectory(json.getLong("revision"), groups, ids.keys().asSequence().associateWith(ids::getString),
                json.getBoolean("canUndo"), members, json.optBoolean("partial"))
        }
    }
}

internal object GroupDirectoryCache {
    const val complete = "session_groups"
    const val partial = "session_groups_partial"

    fun updates(snapshot: GroupDirectory, json: String): Map<String, String> =
        if (snapshot.partial) mapOf(partial to json) else mapOf(complete to json, partial to "")
}

internal class SessionGroups(private val context: Context, private val store: PocketStore) {
    suspend fun request(method: String, suffix: String = "", input: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) { PocketHttp.request(context, store, method, GROUPS_PATH + suffix, input) }

    private var serverTag: String? = null
    private var lastDirectory: GroupDirectory? = null
    suspend fun cached(): GroupDirectory? = withContext(Dispatchers.IO) {
        val latest = store.get(GroupDirectoryCache.partial, "").ifBlank { store.get(GroupDirectoryCache.complete, "") }
        runCatching { GroupDirectory.parse(JSONObject(latest)) }.getOrNull()?.also {
            if (lastDirectory == null) lastDirectory = it
        }
    }

    suspend fun directory(): GroupDirectory = withContext(Dispatchers.IO) {
        val result = PocketHttp.requestWithEtag(context, store, GROUPS_PATH, serverTag)
        if (result.notModified) return@withContext lastDirectory ?: GroupDirectory()
        val json = requireNotNull(result.body)
        val parsed = GroupDirectory.parse(json)
        if (parsed != lastDirectory) {
            store.putAll(GroupDirectoryCache.updates(parsed, json.toString()))
            lastDirectory = parsed
        }
        serverTag = result.etag.takeUnless { parsed.partial }
        lastDirectory ?: parsed
    }

    fun revisions() = callbackFlow<Long> {
        val handle = PocketStreamClient.StreamHandle()
        launch(Dispatchers.IO) {
            PocketStreamClient.streamGroups(context, store, handle, object : PocketStreamClient.SseListener {
                override fun onEvent(type: String, id: String, payload: JSONObject) {
                    if (type == "sessionGroups") trySend(payload.getLong("revision"))
                }
                override fun onCursorExpired(latest: String?) { trySend(-1) }
                override fun onStatus(status: String) {}
                override fun onError(message: String) {}
            })
        }
        awaitClose { handle.close() }
    }.conflate()
}
