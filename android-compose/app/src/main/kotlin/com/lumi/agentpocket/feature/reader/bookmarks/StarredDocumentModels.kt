package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class StarredDocumentRole {
    PLANNER,
    EXECUTOR,
    NONE,
}

@Immutable
internal data class DocumentSessionLink(
    val sessionId: String,
    val sessionTitle: String,
    val messageId: String,
    val refIndex: Int,
    val linkedAtMs: Long,
) {
    fun toMarkdownRequest(fileName: String, displayPath: String): ReaderSheetRequest.MessageMarkdownDoc =
        ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = sessionId,
            messageId = messageId,
            refIndex = refIndex,
            fileName = fileName,
            fallbackPath = displayPath,
        )

    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionId", sessionId)
        put("sessionTitle", sessionTitle)
        put("messageId", messageId)
        put("refIndex", refIndex)
        put("linkedAtMs", linkedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject?): DocumentSessionLink? {
            obj ?: return null
            val sid = obj.optString("sessionId", "").trim()
            val mid = obj.optString("messageId", "").trim()
            val refIdx = obj.optInt("refIndex", -1)
            if (sid.isEmpty() || mid.isEmpty() || refIdx < 0) return null
            return DocumentSessionLink(
                sessionId = sid,
                sessionTitle = obj.optString("sessionTitle", "").trim(),
                messageId = mid,
                refIndex = refIdx,
                linkedAtMs = obj.optLong("linkedAtMs", 0L).coerceAtLeast(0L),
            )
        }
    }
}

@Immutable
internal data class StarredDocumentRecord(
    val docKey: String,
    val fileName: String,
    val displayPath: String,
    val docKind: String = "markdown",
    val hasMermaid: Boolean = false,
    val projectKey: String = "",
    val starredAtMs: Long = 0L,
    val lastOpenedAtMs: Long = 0L,
    val plannerSession: DocumentSessionLink,
    val executorSessions: List<DocumentSessionLink> = emptyList(),
) {
    val isHtml: Boolean get() = docKind.equals("html", ignoreCase = true)

    fun roleOf(sessionId: String?): StarredDocumentRole {
        val clean = sessionId?.trim().orEmpty()
        if (clean.isEmpty()) return StarredDocumentRole.NONE
        if (plannerSession.sessionId == clean) return StarredDocumentRole.PLANNER
        if (executorSessions.any { it.sessionId == clean }) return StarredDocumentRole.EXECUTOR
        return StarredDocumentRole.NONE
    }

    fun linkForSession(sessionId: String?): DocumentSessionLink? {
        val clean = sessionId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (plannerSession.sessionId == clean) return plannerSession
        return executorSessions.firstOrNull { it.sessionId == clean }
    }

    fun toPreferredMarkdownRequest(preferredSessionId: String? = null): ReaderSheetRequest.MessageMarkdownDoc {
        val link = linkForSession(preferredSessionId) ?: plannerSession
        return link.toMarkdownRequest(fileName = fileName, displayPath = displayPath)
    }

    fun matchesQuery(rawQuery: String): Boolean {
        val q = rawQuery.trim()
        if (q.isEmpty()) return true
        if (fileName.contains(q, ignoreCase = true)) return true
        if (displayPath.contains(q, ignoreCase = true)) return true
        if (projectKey.contains(q, ignoreCase = true)) return true
        if (plannerSession.sessionTitle.contains(q, ignoreCase = true)) return true
        return executorSessions.any { it.sessionTitle.contains(q, ignoreCase = true) }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("docKey", docKey)
        put("fileName", fileName)
        put("displayPath", displayPath)
        put("docKind", docKind)
        put("hasMermaid", hasMermaid)
        put("projectKey", projectKey)
        put("starredAtMs", starredAtMs)
        put("lastOpenedAtMs", lastOpenedAtMs)
        put("plannerSession", plannerSession.toJson())
        val execs = JSONArray()
        executorSessions.forEach { execs.put(it.toJson()) }
        put("executorSessions", execs)
    }

    companion object {
        fun fromJson(obj: JSONObject?): StarredDocumentRecord? {
            obj ?: return null
            val key = obj.optString("docKey", "").trim()
            val name = obj.optString("fileName", "").trim()
            val planner = DocumentSessionLink.fromJson(obj.optJSONObject("plannerSession"))
            if (key.isEmpty() || name.isEmpty() || planner == null) return null
            val execArr = obj.optJSONArray("executorSessions")
            val execs = buildList {
                if (execArr != null) {
                    val seen = HashSet<String>()
                    seen.add(planner.sessionId)
                    for (i in 0 until execArr.length()) {
                        val link = DocumentSessionLink.fromJson(execArr.optJSONObject(i)) ?: continue
                        if (seen.add(link.sessionId)) add(link)
                    }
                }
            }
            return StarredDocumentRecord(
                docKey = key,
                fileName = name,
                displayPath = obj.optString("displayPath", "").trim(),
                docKind = obj.optString("docKind", "markdown").trim().ifEmpty { "markdown" },
                hasMermaid = obj.optBoolean("hasMermaid", false),
                projectKey = obj.optString("projectKey", "").trim(),
                starredAtMs = obj.optLong("starredAtMs", 0L).coerceAtLeast(0L),
                lastOpenedAtMs = obj.optLong("lastOpenedAtMs", 0L).coerceAtLeast(0L),
                plannerSession = planner,
                executorSessions = execs,
            )
        }
    }
}

@Immutable
internal data class SessionDocumentMention(
    val docKey: String,
    val fileName: String,
    val displayPath: String,
    val docKind: String,
    val sessionId: String,
    val sessionTitle: String,
    val projectKey: String,
    val messageId: String,
    val refIndex: Int,
    val timestampMs: Long,
) {
    fun toSessionLink(): DocumentSessionLink = DocumentSessionLink(
        sessionId = sessionId,
        sessionTitle = sessionTitle,
        messageId = messageId,
        refIndex = refIndex,
        linkedAtMs = timestampMs,
    )

    fun toMarkdownRequest(): ReaderSheetRequest.MessageMarkdownDoc =
        ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = sessionId,
            messageId = messageId,
            refIndex = refIndex,
            fileName = fileName,
            fallbackPath = displayPath,
        )

    fun matchesQuery(rawQuery: String): Boolean {
        val q = rawQuery.trim()
        if (q.isEmpty()) return true
        return fileName.contains(q, ignoreCase = true) ||
            displayPath.contains(q, ignoreCase = true) ||
            sessionTitle.contains(q, ignoreCase = true)
    }
}

internal fun normalizeStarredDocPath(rawPath: String?): String {
    val cleaned = rawPath.orEmpty()
        .trim()
        .replace('\\', '/')
        .substringBefore('#')
        .substringBefore('?')
        .trimStart('/')
        .replace(Regex("/+"), "/")
    return cleaned
}

internal fun buildStarredDocKey(
    displayPath: String?,
    fileName: String,
    sessionId: String,
): String {
    val normPath = normalizeStarredDocPath(displayPath)
    if (normPath.isNotEmpty() && normPath.contains('/')) {
        return "path:${normPath.lowercase(Locale.ROOT)}"
    }
    val base = extractFileBasename(normPath.ifEmpty { fileName }).trim().ifEmpty { fileName.trim() }
    val normBase = base.lowercase(Locale.ROOT)
    return if (normBase.isNotEmpty()) {
        "file:${sessionId.trim().lowercase(Locale.ROOT)}|$normBase"
    } else {
        "file:${sessionId.trim().lowercase(Locale.ROOT)}|unknown"
    }
}

internal fun collectSessionDocumentMentions(
    sessionId: String,
    sessionTitle: String,
    projectKey: String,
    turns: List<PocketModels.TurnNode>,
): List<SessionDocumentMention> {
    if (sessionId.isBlank() || turns.isEmpty()) return emptyList()
    val byKey = LinkedHashMap<String, SessionDocumentMention>()
    // Walk newest-first so each document carries its freshest message reference.
    val ordered = turns.sortedByDescending { it.timestampMs }
    for (turn in ordered) {
        val msgId = turn.id?.trim().orEmpty()
        if (msgId.isEmpty()) continue
        for (ref in turn.documentRefs) {
            val req = buildMarkdownDocRequestFromRef(sessionId, msgId, ref)
            val display = req.fallbackPath.trim().ifEmpty { req.fileName }
            val key = buildStarredDocKey(display, req.fileName, sessionId)
            if (key in byKey) continue
            val kind = if (
                ref.docKind.equals("html", ignoreCase = true) ||
                ref.ext.equals("html", ignoreCase = true) ||
                ref.ext.equals("htm", ignoreCase = true) ||
                req.fileName.endsWith(".html", ignoreCase = true) ||
                req.fileName.endsWith(".htm", ignoreCase = true)
            ) {
                "html"
            } else {
                "markdown"
            }
            byKey[key] = SessionDocumentMention(
                docKey = key,
                fileName = req.fileName,
                displayPath = display,
                docKind = kind,
                sessionId = sessionId,
                sessionTitle = sessionTitle.trim(),
                projectKey = projectKey.trim(),
                messageId = msgId,
                refIndex = ref.refIndex,
                timestampMs = turn.timestampMs,
            )
        }
    }
    return byKey.values.toList()
}

/**
 * Pure immutable reducer for the Planner (1) / Executor (0..N) Starred Documents index.
 */
internal object StarredDocumentReducer {
    private const val MAX_STARRED_RECORDS = 128
    private const val MAX_EXECUTORS_PER_DOC = 16

    fun findByKeyOrPath(
        records: List<StarredDocumentRecord>,
        docKey: String,
        displayPath: String = "",
    ): StarredDocumentRecord? {
        records.firstOrNull { it.docKey == docKey }?.let { return it }
        val norm = normalizeStarredDocPath(displayPath).lowercase(Locale.ROOT)
        if (norm.isNotEmpty() && norm.contains('/')) {
            return records.firstOrNull { normalizeStarredDocPath(it.displayPath).lowercase(Locale.ROOT) == norm }
        }
        return null
    }

    /**
     * Toggles star state for a document:
     * - If not starred: stars it with the current session automatically bound as its sole Planner.
     * - If already starred: removes the star cleanly.
     */
    fun toggleStar(
        records: List<StarredDocumentRecord>,
        mention: SessionDocumentMention,
        hasMermaid: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): List<StarredDocumentRecord> {
        val existing = findByKeyOrPath(records, mention.docKey, mention.displayPath)
        if (existing != null) {
            return records.filterNot { it.docKey == existing.docKey }
        }
        val cleanName = extractFileBasename(mention.fileName).ifBlank { mention.fileName.trim() }
        val created = StarredDocumentRecord(
            docKey = mention.docKey,
            fileName = cleanName,
            displayPath = normalizeStarredDocPath(mention.displayPath).ifEmpty { cleanName },
            docKind = mention.docKind.ifBlank { "markdown" },
            hasMermaid = hasMermaid,
            projectKey = mention.projectKey.trim(),
            starredAtMs = nowMs,
            lastOpenedAtMs = nowMs,
            plannerSession = mention.toSessionLink().copy(linkedAtMs = nowMs),
            executorSessions = emptyList(),
        )
        return (listOf(created) + records)
            .sortedByDescending { maxOf(it.lastOpenedAtMs, it.starredAtMs) }
            .take(MAX_STARRED_RECORDS)
    }

    /**
     * Passively attaches another session referencing an already-starred document as an Executor,
     * or refreshes the existing Planner/Executor link metadata (title, messageId, refIndex, mermaid flag).
     */
    fun observeMention(
        records: List<StarredDocumentRecord>,
        mention: SessionDocumentMention,
        hasMermaid: Boolean = false,
        markOpened: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): List<StarredDocumentRecord> {
        val existing = findByKeyOrPath(records, mention.docKey, mention.displayPath) ?: return records
        val incomingLink = mention.toSessionLink().copy(linkedAtMs = nowMs)
        val updatedPlanner: DocumentSessionLink
        val updatedExecutors: List<DocumentSessionLink>
        if (existing.plannerSession.sessionId == mention.sessionId) {
            updatedPlanner = existing.plannerSession.copy(
                sessionTitle = incomingLink.sessionTitle.ifBlank { existing.plannerSession.sessionTitle },
                messageId = incomingLink.messageId.ifBlank { existing.plannerSession.messageId },
                refIndex = incomingLink.refIndex,
                linkedAtMs = maxOf(existing.plannerSession.linkedAtMs, nowMs),
            )
            updatedExecutors = existing.executorSessions
        } else {
            updatedPlanner = existing.plannerSession
            val filtered = existing.executorSessions.filterNot { it.sessionId == mention.sessionId }
            val merged = existing.executorSessions.firstOrNull { it.sessionId == mention.sessionId }?.let { prev ->
                prev.copy(
                    sessionTitle = incomingLink.sessionTitle.ifBlank { prev.sessionTitle },
                    messageId = incomingLink.messageId.ifBlank { prev.messageId },
                    refIndex = incomingLink.refIndex,
                    linkedAtMs = maxOf(prev.linkedAtMs, nowMs),
                )
            } ?: incomingLink
            updatedExecutors = (listOf(merged) + filtered)
                .sortedByDescending { it.linkedAtMs }
                .take(MAX_EXECUTORS_PER_DOC)
        }
        val updated = existing.copy(
            displayPath = normalizeStarredDocPath(mention.displayPath).ifEmpty { existing.displayPath },
            hasMermaid = existing.hasMermaid || hasMermaid,
            projectKey = existing.projectKey.ifBlank { mention.projectKey.trim() },
            lastOpenedAtMs = if (markOpened) maxOf(existing.lastOpenedAtMs, nowMs) else existing.lastOpenedAtMs,
            plannerSession = updatedPlanner,
            executorSessions = updatedExecutors,
        )
        return records.map { if (it.docKey == existing.docKey) updated else it }
    }

    /**
     * Promotes an Executor session to become the sole Planner of [docKey];
     * the previous Planner gracefully demotes into the top of [executorSessions].
     */
    fun promoteExecutorToPlanner(
        records: List<StarredDocumentRecord>,
        docKey: String,
        executorSessionId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<StarredDocumentRecord> {
        val existing = records.firstOrNull { it.docKey == docKey } ?: return records
        if (existing.plannerSession.sessionId == executorSessionId) return records
        val target = existing.executorSessions.firstOrNull { it.sessionId == executorSessionId } ?: return records
        val nextPlanner = target.copy(linkedAtMs = maxOf(target.linkedAtMs, nowMs))
        val remainingExecutors = buildList {
            add(existing.plannerSession)
            existing.executorSessions.forEach { link ->
                if (link.sessionId != executorSessionId && link.sessionId != existing.plannerSession.sessionId) {
                    add(link)
                }
            }
        }.take(MAX_EXECUTORS_PER_DOC)
        val updated = existing.copy(
            plannerSession = nextPlanner,
            executorSessions = remainingExecutors,
        )
        return records.map { if (it.docKey == docKey) updated else it }
    }

    fun unstar(records: List<StarredDocumentRecord>, docKey: String): List<StarredDocumentRecord> =
        records.filterNot { it.docKey == docKey }

    fun serialize(records: List<StarredDocumentRecord>): String {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        val arr = JSONArray()
        records.forEach { arr.put(it.toJson()) }
        root.put("records", arr)
        return root.toString()
    }

    fun deserialize(raw: String?): List<StarredDocumentRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("records") ?: return emptyList()
            buildList {
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val rec = StarredDocumentRecord.fromJson(arr.optJSONObject(i)) ?: continue
                    if (seen.add(rec.docKey)) add(rec)
                }
            }
        }.getOrDefault(emptyList())
    }
}
