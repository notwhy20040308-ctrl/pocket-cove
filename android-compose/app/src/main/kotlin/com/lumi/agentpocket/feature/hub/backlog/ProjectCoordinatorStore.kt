package com.lumi.agentpocket

import java.util.Locale
import java.util.WeakHashMap
import org.json.JSONObject

internal data class ProjectCoordinatorBinding(
    val projectId: String,
    val sessionId: String,
    val sessionTitle: String,
    val updatedAtMs: Long = 0L
)

internal data class ResolvedProjectCoordinator(
    val projectId: String,
    val sessionId: String,
    val displayTitle: String,
    val isExplicitBinding: Boolean,
    val isLiveInSessions: Boolean
)

internal data class CoordinatorCandidate(
    val session: PocketModels.SessionItem,
    val isBound: Boolean,
    val isSameProject: Boolean,
    val isActive: Boolean
)

internal interface ProjectCoordinatorBacking {
    fun get(key: String, fallback: String): String
    fun put(key: String, value: String)
}

internal class PocketStoreCoordinatorBacking(
    internal val store: PocketStore
) : ProjectCoordinatorBacking {
    override fun get(key: String, fallback: String): String = store.get(key, fallback)
    override fun put(key: String, value: String) = store.put(key, value)
}

/**
 * Per-project default coordinator persistence, candidate ranking, and safe draft-only handoff formatting.
 * Never auto-sends messages: tapping "交给统筹" / "找统筹聊聊" only opens the bound coordinator window
 * and prefills a concise draft for the user to inspect or refine before sending.
 */
internal object ProjectCoordinatorStore {
    const val STORAGE_KEY = "project_coordinator_bindings_v1"

    private val cacheLock = Any()
    private val bindingsCache = WeakHashMap<Any, Map<String, ProjectCoordinatorBinding>>()
    private var cacheEpoch = 0L

    private fun cacheKey(backing: ProjectCoordinatorBacking): Any =
        if (backing is PocketStoreCoordinatorBacking) backing.store else backing

    fun invalidateCache(backing: ProjectCoordinatorBacking) {
        synchronized(cacheLock) {
            cacheEpoch++
            bindingsCache.remove(cacheKey(backing))
        }
    }

    fun invalidateCache(store: PocketStore) {
        synchronized(cacheLock) {
            cacheEpoch++
            bindingsCache.remove(store)
        }
    }

    internal fun clearCacheForTest() {
        synchronized(cacheLock) {
            cacheEpoch++
            bindingsCache.clear()
        }
    }

    fun normalizeProjectKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "agent-pocket"
        val lastSegment = trimmed.replace('\\', '/').trimEnd('/').substringAfterLast('/')
        val candidate = lastSegment.ifBlank { trimmed }.lowercase(Locale.ROOT)
        return when (candidate) {
            "agent-pocket", "agentpocket" -> "agent-pocket"
            "aiprojectmanager", "apm" -> "aiprojectmanager"
            "cyberlife-pi", "cyberlife" -> "cyberlife-pi"
            "fridgeledger", "fridge-ledger" -> "fridgeledger"
            else -> candidate
        }
    }

    fun projectDisplayName(projectId: String?): String = when (normalizeProjectKey(projectId)) {
        "agent-pocket" -> "AgentPocket"
        "aiprojectmanager" -> "APM"
        "cyberlife-pi" -> "CyberLife"
        "fridgeledger" -> "FridgeLedger"
        else -> projectId?.trim()?.takeIf { it.isNotEmpty() } ?: "AgentPocket"
    }

    fun parseBindings(raw: String?): Map<String, ProjectCoordinatorBinding> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyMap()
        return runCatching {
            val root = JSONObject(text)
            val out = LinkedHashMap<String, ProjectCoordinatorBinding>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val obj = root.optJSONObject(rawKey) ?: continue
                val sid = obj.optString("sessionId", "").trim()
                if (sid.isEmpty()) continue
                val projectKey = normalizeProjectKey(obj.optString("projectId", rawKey))
                val title = obj.optString("sessionTitle", "").trim()
                val updatedAtMs = obj.optLong("updatedAtMs", 0L)
                out[projectKey] = ProjectCoordinatorBinding(
                    projectId = projectKey,
                    sessionId = sid,
                    sessionTitle = title,
                    updatedAtMs = updatedAtMs
                )
            }
            out
        }.getOrElse { emptyMap() }
    }

    fun encodeBindings(bindings: Map<String, ProjectCoordinatorBinding>): String {
        val root = JSONObject()
        for ((k, binding) in bindings) {
            val sid = binding.sessionId.trim()
            if (sid.isEmpty()) continue
            val projectKey = normalizeProjectKey(binding.projectId.ifBlank { k })
            root.put(
                projectKey,
                JSONObject().apply {
                    put("projectId", projectKey)
                    put("sessionId", sid)
                    put("sessionTitle", binding.sessionTitle.trim())
                    put("updatedAtMs", binding.updatedAtMs)
                }
            )
        }
        return root.toString()
    }

    fun readAll(backing: ProjectCoordinatorBacking): Map<String, ProjectCoordinatorBinding> {
        val key = cacheKey(backing)
        val readEpoch: Long
        synchronized(cacheLock) {
            bindingsCache[key]?.let { return it }
            readEpoch = cacheEpoch
        }
        val loaded = parseBindings(backing.get(STORAGE_KEY, ""))
        synchronized(cacheLock) {
            if (cacheEpoch == readEpoch) {
                bindingsCache[key] = loaded
            }
            return bindingsCache[key] ?: loaded
        }
    }

    fun readAll(store: PocketStore): Map<String, ProjectCoordinatorBinding> =
        readAll(PocketStoreCoordinatorBacking(store))

    fun get(backing: ProjectCoordinatorBacking, projectId: String?): ProjectCoordinatorBinding? =
        readAll(backing)[normalizeProjectKey(projectId)]

    fun get(store: PocketStore, projectId: String?): ProjectCoordinatorBinding? =
        get(PocketStoreCoordinatorBacking(store), projectId)

    fun save(
        backing: ProjectCoordinatorBacking,
        projectId: String?,
        sessionId: String,
        sessionTitle: String,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, ProjectCoordinatorBinding> {
        val cleanSid = sessionId.trim()
        if (cleanSid.isEmpty()) return readAll(backing)
        val projectKey = normalizeProjectKey(projectId)
        val next = readAll(backing).toMutableMap()
        next[projectKey] = ProjectCoordinatorBinding(
            projectId = projectKey,
            sessionId = cleanSid,
            sessionTitle = sessionTitle.trim().ifBlank { BacklogModels.shortSessionTag(cleanSid) },
            updatedAtMs = nowMs
        )
        val snapshot = LinkedHashMap(next)
        backing.put(STORAGE_KEY, encodeBindings(snapshot))
        synchronized(cacheLock) {
            cacheEpoch++
            bindingsCache[cacheKey(backing)] = snapshot
        }
        return snapshot
    }

    fun save(
        store: PocketStore,
        projectId: String?,
        sessionId: String,
        sessionTitle: String,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, ProjectCoordinatorBinding> =
        save(PocketStoreCoordinatorBacking(store), projectId, sessionId, sessionTitle, nowMs)

    fun clear(
        backing: ProjectCoordinatorBacking,
        projectId: String?
    ): Map<String, ProjectCoordinatorBinding> {
        val projectKey = normalizeProjectKey(projectId)
        val next = readAll(backing).toMutableMap()
        if (next.remove(projectKey) != null) {
            val snapshot = LinkedHashMap(next)
            backing.put(STORAGE_KEY, encodeBindings(snapshot))
            synchronized(cacheLock) {
                cacheEpoch++
                bindingsCache[cacheKey(backing)] = snapshot
            }
            return snapshot
        }
        return next
    }

    fun clear(store: PocketStore, projectId: String?): Map<String, ProjectCoordinatorBinding> =
        clear(PocketStoreCoordinatorBacking(store), projectId)

    fun resolveOverviewProjectId(
        activeSession: PocketModels.SessionItem?,
        issues: List<BacklogModels.IssueItem>,
        ideas: List<BacklogModels.IdeaItem>,
        draftProject: String?
    ): String {
        val activeProj = activeSession
            ?.takeIf { !it.id.orEmpty().startsWith("fixture:") }
            ?.projectId
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) && !it.equals("general", ignoreCase = true) }
        if (activeProj != null) return normalizeProjectKey(activeProj)

        val activeProjects = issues.filter { it.isActiveWork() }.map { normalizeProjectKey(it.project) } +
            ideas.filter { it.isActiveIdea() }.map { normalizeProjectKey(it.project) }
        val topProject = activeProjects
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        if (!topProject.isNullOrBlank()) return topProject

        return normalizeProjectKey(draftProject)
    }

    fun resolveCoordinator(
        projectId: String?,
        bindings: Map<String, ProjectCoordinatorBinding>,
        sessions: List<PocketModels.SessionItem>,
        fallbackCoordinatorSessionId: String? = null,
        fallbackCoordinatorLabel: String? = null,
        missions: List<BacklogModels.MissionItem> = emptyList()
    ): ResolvedProjectCoordinator? {
        val projectKey = normalizeProjectKey(projectId)
        val sessionsById = sessions.associateBy { it.id.orEmpty() }

        fun buildResolved(
            sid: String,
            storedTitle: String?,
            explicit: Boolean
        ): ResolvedProjectCoordinator {
            val matched = sessionsById[sid]
            val liveTitle = matched?.displayTitle?.trim()?.takeIf { it.isNotEmpty() && it != sid }
            val title = liveTitle
                ?: storedTitle?.trim()?.takeIf { it.isNotEmpty() }
                ?: BacklogModels.shortSessionTag(sid).ifBlank { sid }
            return ResolvedProjectCoordinator(
                projectId = projectKey,
                sessionId = sid,
                displayTitle = title,
                isExplicitBinding = explicit,
                isLiveInSessions = matched != null
            )
        }

        val explicit = bindings[projectKey]?.takeIf { it.sessionId.isNotBlank() }
        if (explicit != null) {
            return buildResolved(explicit.sessionId, explicit.sessionTitle, explicit = true)
        }

        val itemCoordSid = fallbackCoordinatorSessionId?.trim()?.takeIf { it.isNotEmpty() }
        if (itemCoordSid != null) {
            return buildResolved(itemCoordSid, fallbackCoordinatorLabel, explicit = false)
        }

        val projectMissionCoord = missions
            .asSequence()
            .filter { !it.isEnded && !it.coordinatorSessionKey.isNullOrBlank() }
            .sortedByDescending { normalizeProjectKey(it.project) == projectKey }
            .firstOrNull { normalizeProjectKey(it.project) == projectKey || it.project.isBlank() }
            ?.coordinatorSessionKey
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (projectMissionCoord != null) {
            return buildResolved(projectMissionCoord, null, explicit = false)
        }

        return null
    }

    fun rankCoordinatorCandidates(
        sessions: List<PocketModels.SessionItem>,
        projectId: String?,
        currentBoundSessionId: String?,
        query: String = ""
    ): List<CoordinatorCandidate> {
        val projectKey = normalizeProjectKey(projectId)
        val cleanQuery = query.trim().lowercase(Locale.ROOT)
        val boundSid = currentBoundSessionId?.trim().orEmpty()

        return sessions
            .asSequence()
            .filter { s ->
                val sid = s.id?.trim().orEmpty()
                sid.isNotEmpty() && !sid.startsWith("fixture:")
            }
            .distinctBy { it.id }
            .filter { s ->
                if (cleanQuery.isEmpty()) return@filter true
                val title = s.displayTitle.orEmpty().lowercase(Locale.ROOT)
                val proj = s.projectName.orEmpty().lowercase(Locale.ROOT)
                val projId = s.projectId.orEmpty().lowercase(Locale.ROOT)
                val agent = s.agent.orEmpty().lowercase(Locale.ROOT)
                val sid = s.id.orEmpty().lowercase(Locale.ROOT)
                cleanQuery in title || cleanQuery in proj || cleanQuery in projId || cleanQuery in agent || cleanQuery in sid
            }
            .map { s ->
                val isBound = boundSid.isNotEmpty() && s.id == boundSid
                val isSameProject = !s.projectId.isNullOrBlank() && normalizeProjectKey(s.projectId) == projectKey
                val statusLower = s.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val isActive = statusLower in setOf("running", "streaming", "working")
                CoordinatorCandidate(
                    session = s,
                    isBound = isBound,
                    isSameProject = isSameProject,
                    isActive = isActive
                )
            }
            .sortedWith(
                compareByDescending<CoordinatorCandidate> { it.isBound }
                    .thenByDescending { it.isSameProject }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.session.agent.equals("antigravity", ignoreCase = true) }
                    .thenByDescending { it.session.timestampMs }
            )
            .toList()
    }

    fun formatIssueHandoffDraft(
        issue: BacklogModels.IssueItem,
        owner: BacklogModels.ResolvedAssignee? = null
    ): String {
        val cleanDesc = BacklogModels.stripAttachmentSection(issue.description)
        val attRefs = issue.attachmentRefs()
        val factLabel = HubCardActionPolicy.resolveIssueFactState(issue, owner).badgeLabel
        return buildString {
            append("请统筹跟进 [${issue.id}] ${issue.title.trim()}（${issue.shortSeverityLabel()} · $factLabel）")
            if (issue.module.isNotBlank()) {
                append("\n模块：${issue.module.trim()}")
            }
            if (cleanDesc.isNotEmpty()) {
                append("\n说明：")
                append(if (cleanDesc.length > 260) cleanDesc.take(260) + "…" else cleanDesc)
            }
            if (attRefs.isNotEmpty()) {
                append("\n附件：")
                append(attRefs.joinToString("、") { "${it.name} (/api/attachments/${it.serverId})" })
            }
        }
    }

    fun formatIdeaHandoffDraft(idea: BacklogModels.IdeaItem): String {
        val cleanNotes = idea.cleanNotes()
        val attRefs = idea.attachmentRefs()
        return buildString {
            append("想聊聊这条灵感 [${idea.id}] ${idea.title.trim()}")
            if (cleanNotes.isNotEmpty()) {
                append("\n想法：")
                append(if (cleanNotes.length > 260) cleanNotes.take(260) + "…" else cleanNotes)
            }
            val visibleTags = idea.tags.map { it.trim() }.filter { it.isNotEmpty() }
            if (visibleTags.isNotEmpty()) {
                append("\n标签：")
                append(visibleTags.joinToString(" ") { "#$it" })
            }
            if (attRefs.isNotEmpty()) {
                append("\n附件：")
                append(attRefs.joinToString("、") { "${it.name} (/api/attachments/${it.serverId})" })
            }
        }
    }

    fun mergeDraftSnippet(existingDraft: String, itemId: String, snippet: String): String {
        val trimmedExisting = existingDraft.trim()
        val trimmedSnippet = snippet.trim()
        if (trimmedExisting.isEmpty()) return trimmedSnippet
        if (trimmedSnippet.isEmpty()) return trimmedExisting
        if (trimmedExisting.contains(trimmedSnippet)) return trimmedExisting
        if (itemId.isNotBlank() && trimmedExisting.contains("[$itemId]")) return trimmedExisting
        return "$trimmedExisting\n\n$trimmedSnippet"
    }
}
