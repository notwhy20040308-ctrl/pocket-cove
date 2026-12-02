package com.lumi.agentpocket

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal class BacklogCacheStore(
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<BacklogModels.ProjectHubState>,
    target: WorkbenchTarget
) {
    private val owner = target.cacheOwner
    val defaultProject = target.defaultProject
    private val cacheKey = "project_hub_cache_v1:$owner"
    private val swarmCursorKey = "project_hub_swarm_alerts_cursor_v1:$owner"
    private val issueDraftKey = "project_hub_issue_draft_v1:$owner"
    private val ideaDraftKey = "project_hub_idea_draft_v1:$owner"
    private val draftIoLock = Any()

    val currentHub: BacklogModels.ProjectHubState get() = state.value

    fun savedCursor(): String = store.get(swarmCursorKey, "").trim()

    fun saveCursor(cursor: String) = store.put(swarmCursorKey, cursor)

    fun updateHub(
        persist: Boolean = true,
        transform: (BacklogModels.ProjectHubState) -> BacklogModels.ProjectHubState
    ): BacklogModels.ProjectHubState {
        val nextHub = state.updateAndGet(transform)
        if (persist) saveCache(nextHub)
        return nextHub
    }

    private fun loadSavedIssueDraft(): BacklogModels.IssueDraft {
        val raw = store.get(issueDraftKey, "").trim()
        if (raw.isEmpty()) return BacklogModels.IssueDraft(project = defaultProject)
        return runCatching { BacklogModels.parseIssueDraft(JSONObject(raw)) }
            .getOrElse { BacklogModels.IssueDraft(project = defaultProject) }
    }

    private fun loadSavedIdeaDraft(): BacklogModels.IdeaDraft {
        val raw = store.get(ideaDraftKey, "").trim()
        if (raw.isEmpty()) return BacklogModels.IdeaDraft(project = defaultProject)
        return runCatching { BacklogModels.parseIdeaDraft(JSONObject(raw)) }
            .getOrElse { BacklogModels.IdeaDraft(project = defaultProject) }
    }

    fun persistIssueDraftAsync() {
        scope.launch(Dispatchers.IO) {
            synchronized(draftIoLock) {
                runCatching {
                    val latest = state.value.issueDraft
                    val encoded = if (
                        latest.hasContent() ||
                            latest.project != defaultProject ||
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
                    val latest = state.value.ideaDraft
                    val encoded = if (latest.hasContent() || latest.project != defaultProject) {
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
        state.update { st -> st.copy(issueDraft = draft) }
        persistIssueDraftAsync()
    }

    fun clearIssueDraft() {
        updateIssueDraft(BacklogModels.IssueDraft(project = defaultProject))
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
            val cur = st.issueDraft
            val updated = if (cur.attachments.any { it.serverId == srvId }) {
                cur.attachments.map { if (it.serverId == srvId) nextAtt else it }
            } else {
                cur.attachments + nextAtt
            }
            st.copy(issueDraft = cur.copy(attachments = updated))
        }
        persistIssueDraftAsync()
    }

    fun updateIdeaDraft(draft: BacklogModels.IdeaDraft) {
        state.update { st -> st.copy(ideaDraft = draft) }
        persistIdeaDraftAsync()
    }

    fun clearIdeaDraft() {
        updateIdeaDraft(BacklogModels.IdeaDraft(project = defaultProject))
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
            val cur = st.ideaDraft
            val updated = if (cur.attachments.any { it.serverId == srvId }) {
                cur.attachments.map { if (it.serverId == srvId) nextAtt else it }
            } else {
                cur.attachments + nextAtt
            }
            st.copy(ideaDraft = cur.copy(attachments = updated))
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
                lastSyncedMs = root.optLong("lastSyncedMs", 0L)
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
                put("lastSyncedMs", hub.lastSyncedMs)
            }
            store.put(cacheKey, root.toString())
        }
    }
}
