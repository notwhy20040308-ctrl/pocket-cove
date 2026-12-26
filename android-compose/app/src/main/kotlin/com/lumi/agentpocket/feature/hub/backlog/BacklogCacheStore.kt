package com.lumi.agentpocket

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal class BacklogCacheStore(
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>
) {
    private val cacheKey = "project_hub_cache_v1"
    private val swarmCursorKey = "project_hub_swarm_alerts_cursor_v1"
    private val issueDraftKey = "project_hub_issue_draft_v1"
    private val ideaDraftKey = "project_hub_idea_draft_v1"
    private val draftIoLock = Any()

    val currentHub: BacklogModels.ProjectHubState get() = state.value.projectHub

    fun savedCursor(): String = store.get(swarmCursorKey, "").trim()

    fun saveCursor(cursor: String) = store.put(swarmCursorKey, cursor)

    fun updateHub(
        persist: Boolean = true,
        transform: (BacklogModels.ProjectHubState) -> BacklogModels.ProjectHubState
    ): BacklogModels.ProjectHubState {
        var nextHub = state.value.projectHub
        state.update { st ->
            val updated = transform(st.projectHub)
            nextHub = updated
            st.copy(projectHub = updated)
        }
        if (persist) saveCache(nextHub)
        return nextHub
    }

    private fun loadSavedIssueDraft(): BacklogModels.IssueDraft {
        val raw = store.get(issueDraftKey, "").trim()
        if (raw.isEmpty()) return BacklogModels.IssueDraft()
        return runCatching { BacklogModels.parseIssueDraft(JSONObject(raw)) }
            .getOrElse { BacklogModels.IssueDraft() }
    }

    private fun loadSavedIdeaDraft(): BacklogModels.IdeaDraft {
        val raw = store.get(ideaDraftKey, "").trim()
        if (raw.isEmpty()) return BacklogModels.IdeaDraft()
        return runCatching { BacklogModels.parseIdeaDraft(JSONObject(raw)) }
            .getOrElse { BacklogModels.IdeaDraft() }
    }

    fun persistIssueDraftAsync() {
        scope.launch(Dispatchers.IO) {
            synchronized(draftIoLock) {
                runCatching {
                    val latest = state.value.projectHub.issueDraft
                    val encoded = if (
                        latest.hasContent() ||
                            latest.project != "agent-pocket" ||
                            latest.severity != "p1" ||
                            latest.notifyCoordinator
                    ) {
                        BacklogModels.issueDraftToJson(latest).toString()
                    } else {
                        ""
                    }
                    store.put(issueDraftKey, encoded)
                }
            }
        }
    }

    fun persistIdeaDraftAsync() {
        scope.launch(Dispatchers.IO) {
            synchronized(draftIoLock) {
                runCatching {
                    val latest = state.value.projectHub.ideaDraft
                    val encoded = if (latest.hasContent() || latest.project != "agent-pocket") {
                        BacklogModels.ideaDraftToJson(latest).toString()
                    } else {
                        ""
                    }
                    store.put(ideaDraftKey, encoded)
                }
            }
        }
    }

    fun updateIssueDraft(draft: BacklogModels.IssueDraft) {
        state.update { st -> st.copy(projectHub = st.projectHub.copy(issueDraft = draft)) }
        persistIssueDraftAsync()
    }

    fun clearIssueDraft() {
        updateIssueDraft(BacklogModels.IssueDraft())
    }

    fun appendIssueDraftAttachment(item: PendingAttachmentItem) {
        val srvId = item.serverId.trim()
        if (srvId.isEmpty()) return
        val nextAtt = BacklogModels.IssueDraftAttachment(
            serverId = srvId,
            name = item.name.ifBlank { srvId },
            mimeType = item.mimeType.ifBlank { "application/octet-stream" },
            size = item.size.coerceAtLeast(0L),
            isImage = item.isImage
        )
        state.update { st ->
            val cur = st.projectHub.issueDraft
            val updated = if (cur.attachments.any { it.serverId == srvId }) {
                cur.attachments.map { if (it.serverId == srvId) nextAtt else it }
            } else {
                cur.attachments + nextAtt
            }
            st.copy(projectHub = st.projectHub.copy(issueDraft = cur.copy(attachments = updated)))
        }
        persistIssueDraftAsync()
    }

    fun updateIdeaDraft(draft: BacklogModels.IdeaDraft) {
        state.update { st -> st.copy(projectHub = st.projectHub.copy(ideaDraft = draft)) }
        persistIdeaDraftAsync()
    }

    fun clearIdeaDraft() {
        updateIdeaDraft(BacklogModels.IdeaDraft())
    }

    fun appendIdeaDraftAttachment(item: PendingAttachmentItem) {
        val srvId = item.serverId.trim()
        if (srvId.isEmpty()) return
        val nextAtt = BacklogModels.IssueDraftAttachment(
            serverId = srvId,
            name = item.name.ifBlank { srvId },
            mimeType = item.mimeType.ifBlank { "application/octet-stream" },
            size = item.size.coerceAtLeast(0L),
            isImage = item.isImage
        )
        state.update { st ->
            val cur = st.projectHub.ideaDraft
            val updated = if (cur.attachments.any { it.serverId == srvId }) {
                cur.attachments.map { if (it.serverId == srvId) nextAtt else it }
            } else {
                cur.attachments + nextAtt
            }
            st.copy(projectHub = st.projectHub.copy(ideaDraft = cur.copy(attachments = updated)))
        }
        persistIdeaDraftAsync()
    }

    fun loadInitialCache(): BacklogModels.ProjectHubState {
        val savedIssueDraft = loadSavedIssueDraft()
        val savedIdeaDraft = loadSavedIdeaDraft()
        val raw = store.get(cacheKey, "").trim()
        if (raw.isEmpty()) {
            return BacklogModels.ProjectHubState(
                issueDraft = savedIssueDraft,
                ideaDraft = savedIdeaDraft
            )
        }
        return runCatching {
            val root = JSONObject(raw)
            val cachedMissionsSnapshot = if (root.has("missions")) BacklogModels.parseMissionsResponse(root) else null
            val pendingIdeaStatusUpdates = BacklogModels.parsePendingIdeaStatusUpdates(root)
            val cachedIdeas = BacklogModels.applyPendingIdeaStatusOverlay(
                BacklogModels.parseIdeas(root),
                pendingIdeaStatusUpdates
            )
            val cachedCursor = root.optString("swarmAlertCursor", "").trim()
                .ifBlank { savedCursor() }
                .ifBlank { null }
            val cachedCollabSnapshot = if (root.has("collab_topics")) {
                CollabParser.parseTopicsSnapshot(
                    JSONObject().apply {
                        put("items", root.optJSONArray("collab_topics") ?: JSONArray())
                        root.optJSONObject("collab_counts")?.let { put("counts", it) }
                    }
                )
            } else {
                CollabTopicsSnapshot()
            }
            BacklogModels.ProjectHubState(
                issues = BacklogModels.parseIssues(root),
                ideas = cachedIdeas,
                batches = BacklogModels.parseBatches(root),
                missions = cachedMissionsSnapshot?.missions.orEmpty(),
                missionSummary = cachedMissionsSnapshot?.summary,
                swarmAlerts = BacklogModels.parseSwarmAlerts(root),
                swarmAlertCursor = cachedCursor,
                pendingIdeaStatusUpdates = pendingIdeaStatusUpdates,
                issueDraft = savedIssueDraft,
                ideaDraft = savedIdeaDraft,
                lastSyncedMs = root.optLong("lastSyncedMs", 0L),
                collabAvailable = root.optBoolean("collab_available", cachedCollabSnapshot.topics.isNotEmpty()),
                collabTopics = cachedCollabSnapshot.topics,
                collabCounts = cachedCollabSnapshot.counts,
            )
        }.getOrElse {
            BacklogModels.ProjectHubState(
                issueDraft = savedIssueDraft,
                ideaDraft = savedIdeaDraft
            )
        }
    }

    fun saveCache(hub: BacklogModels.ProjectHubState) {
        runCatching {
            val root = JSONObject().apply {
                put("issues", JSONArray().apply { hub.issues.forEach { put(BacklogModels.issueToJson(it)) } })
                put("ideas", JSONArray().apply { hub.ideas.forEach { put(BacklogModels.ideaToJson(it)) } })
                put("batches", JSONArray().apply {
                    hub.batches.forEach { b -> put(BacklogModels.batchToJson(b)) }
                })
                if (hub.missions.isNotEmpty()) {
                    put("missions", JSONArray().apply { hub.missions.forEach { put(BacklogModels.missionToJson(it)) } })
                }
                hub.missionSummary?.let { put("summary", BacklogModels.missionSummaryToJson(it)) }
                put("alerts", JSONArray().apply {
                    hub.swarmAlerts.take(200).forEach { put(BacklogModels.swarmAlertToJson(it)) }
                })
                if (!hub.swarmAlertCursor.isNullOrBlank()) {
                    put("swarmAlertCursor", hub.swarmAlertCursor)
                }
                if (hub.pendingIdeaStatusUpdates.isNotEmpty()) {
                    put("pending_idea_status_updates", BacklogModels.pendingIdeaStatusUpdatesToJson(hub.pendingIdeaStatusUpdates))
                }
                put("collab_available", hub.collabAvailable)
                if (hub.collabTopics.isNotEmpty()) {
                    put("collab_topics", JSONArray().apply { hub.collabTopics.forEach { put(CollabParser.topicSummaryToJson(it)) } })
                    put("collab_counts", CollabParser.countsToJson(hub.collabCounts))
                }
                put("lastSyncedMs", hub.lastSyncedMs)
            }
            store.put(cacheKey, root.toString())
        }
    }
}
