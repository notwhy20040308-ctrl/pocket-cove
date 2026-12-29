package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class BacklogEntryActions(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val cache: BacklogCacheStore,
    private val remote: BacklogRemoteClient,
    private val pending: BacklogPendingQueue,
    private val showToast: (String) -> Unit,
    private val refresh: () -> Unit
) {
    private val inFlightPromoteIds = ConcurrentHashMap.newKeySet<String>()

    companion object {
        internal fun buildCreateIssueBody(
            operationId: String,
            project: String,
            title: String,
            description: String,
            severity: String,
            module: String,
            evidenceRef: String?,
            sourceRef: String = "mobile",
            notifyCoordinator: Boolean = false
        ): JSONObject = JSONObject().apply {
            put("operation_id", operationId)
            put("project", project)
            put("title", title)
            put("description", description)
            put("severity", severity)
            if (module.isNotBlank()) put("module", module)
            if (!evidenceRef.isNullOrBlank()) put("evidence_ref", evidenceRef)
            put("source_ref", sourceRef)
            put("notify_coordinator", notifyCoordinator)
        }

        internal fun buildUpdateIssueBody(
            title: String? = null,
            description: String? = null,
            severity: String? = null,
            module: String? = null,
            evidenceRef: String? = null,
            includeEvidenceRef: Boolean = false,
            status: String? = null,
            notifyCoordinator: Boolean = false
        ): JSONObject = JSONObject().apply {
            if (title != null) put("title", title)
            if (description != null) put("description", description)
            if (severity != null) put("severity", severity)
            if (module != null) put("module", module)
            if (includeEvidenceRef) {
                put("evidence_ref", evidenceRef?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
            }
            if (status != null) put("status", status)
            put("notify_coordinator", notifyCoordinator)
        }
    }

    fun createIssue(
        project: String,
        title: String,
        description: String,
        severity: String,
        module: String,
        evidenceRef: String? = null,
        notifyCoordinator: Boolean = false
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        val cleanProject = project.ifBlank { "agent-pocket" }
        val cleanDesc = description.trim()
        val cleanSeverity = severity.ifBlank { "p1" }
        val cleanModule = module.trim()
        val cleanEvidence = evidenceRef?.trim()?.takeIf { it.isNotEmpty() }
        val nowIso = PocketModels.nowIsoUtc()
        val opId = "mob-iss-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val localId = "LOCAL-ISS-${UUID.randomUUID().toString().replace("-", "").take(6).uppercase(Locale.ROOT)}"
        val pendingItem = BacklogModels.IssueItem(
            id = localId,
            project = cleanProject,
            title = cleanTitle,
            description = cleanDesc,
            severity = cleanSeverity,
            module = cleanModule,
            status = "open",
            evidenceRef = cleanEvidence,
            sourceRef = "mobile",
            createdAt = nowIso,
            updatedAt = nowIso,
            localPending = true,
            operationId = opId,
            notifyCoordinator = notifyCoordinator
        )

        // Add local pending entry into state immediately and clear the submitted Issue draft.
        cache.updateHub(persist = false) { prev ->
            prev.copy(
                issues = listOf(pendingItem) + prev.issues.filterNot { it.id == localId || it.operationId == opId },
                issueDraft = BacklogModels.IssueDraft()
            )
        }
        cache.persistIssueDraftAsync()

        scope.launch(Dispatchers.IO) {
            // Persist pending entry to disk cache BEFORE firing HTTP POST so process kill cannot lose it.
            cache.saveCache(cache.currentHub)

            val body = buildCreateIssueBody(
                operationId = opId,
                project = cleanProject,
                title = cleanTitle,
                description = cleanDesc,
                severity = cleanSeverity,
                module = cleanModule,
                evidenceRef = cleanEvidence,
                sourceRef = "mobile",
                notifyCoordinator = notifyCoordinator
            )

            pending.inFlightOps.add(opId)
            val created = try {
                runCatching {
                    val res = remote.postIssue(body)
                    BacklogModels.parseIssue(res.optJSONObject("issue") ?: res)
                }.getOrNull()
            } finally {
                pending.inFlightOps.remove(opId)
            }

            if (created != null) {
                val normalized = created.copy(localPending = false, operationId = opId)
                pending.recentlyConfirmedIssues[normalized.id] = System.currentTimeMillis() to normalized
                cache.updateHub(persist = true) { prev ->
                    val remaining = prev.issues.filterNot {
                        it.id == localId || it.id == normalized.id || (it.localPending && it.operationId == opId)
                    }
                    prev.copy(
                        issues = listOf(normalized) + remaining,
                        remoteAvailable = true
                    )
                }
                showToast(appContext.localizedString(R.string.hub_toast_issue_logged, normalized.displayKey()))
            } else {
                showToast(appContext.localizedString(R.string.hub_toast_issue_cached))
            }
        }
    }

    fun updateIssueStatus(issueId: String, nextStatus: String) {
        val cleanStatus = nextStatus.trim().lowercase(Locale.ROOT)
        // Only factual human-owned transitions are permitted: open / wontfix / closed (never fake in_progress).
        if (issueId.isBlank() || cleanStatus !in setOf("open", "wontfix", "closed")) return
        val existingIssue = cache.currentHub.issues.firstOrNull { it.id == issueId }
        val prevStatus = existingIssue?.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isAcceptance = prevStatus == BacklogModels.PENDING_ACCEPTANCE
        val isLocalOnly = issueId.startsWith("LOCAL-") || existingIssue?.localPending == true
        val opKey = "issue-status:$issueId"
        if (!isLocalOnly && !pending.inFlightOps.add(opKey)) return
        val nowIso = PocketModels.nowIsoUtc()

        cache.updateHub(persist = true) { prev ->
            prev.copy(
                issues = prev.issues.map { issue ->
                    if (issue.id == issueId) issue.copy(status = cleanStatus, updatedAt = nowIso) else issue
                }
            )
        }
        val localToast = appContext.localizedString(
            when (cleanStatus) {
                "wontfix" -> R.string.hub_toast_local_issue_shelved
                "closed" -> R.string.hub_toast_local_issue_closed
                else -> if (prevStatus == "wontfix") R.string.hub_toast_local_issue_restored else R.string.hub_toast_local_issue_reopened
            }
        )
        val remoteToast = appContext.localizedString(
            when (cleanStatus) {
                "wontfix" -> R.string.hub_toast_issue_shelved
                "closed" -> if (isAcceptance) R.string.hub_toast_issue_approved else R.string.hub_toast_issue_closed
                else -> when (prevStatus) {
                    BacklogModels.PENDING_ACCEPTANCE -> R.string.hub_toast_issue_rejected
                    "wontfix" -> R.string.hub_toast_issue_restored
                    else -> R.string.hub_toast_issue_reopened
                }
            },
            issueId
        )
        if (isLocalOnly) {
            showToast(localToast)
            return
        }

        scope.launch(Dispatchers.IO) {
            try {
                val body = buildUpdateIssueBody(
                    status = cleanStatus,
                    notifyCoordinator = false
                )
                val attempt = runCatching {
                    remote.patchIssue(issueId, body)
                }
                val res = attempt.getOrNull()
                if (res != null) {
                    val patched = BacklogModels.parseIssue(res.optJSONObject("issue") ?: res)
                    if (patched != null) {
                        pending.recentlyConfirmedIssues[patched.id] = System.currentTimeMillis() to patched
                    }
                    cache.updateHub(persist = true) { prev ->
                        val nextIssues = if (patched != null) {
                            prev.issues.map { if (it.id == issueId) patched else it }
                        } else {
                            prev.issues
                        }
                        prev.copy(
                            issues = nextIssues,
                            remoteAvailable = true
                        )
                    }
                    showToast(remoteToast)
                } else {
                    val err = attempt.exceptionOrNull()
                    val isDefinite4xx = err is PocketHttp.ApiError && err.status in 400..499
                    if ((isDefinite4xx || isAcceptance) && existingIssue != null) {
                        cache.updateHub(persist = true) { prev ->
                            prev.copy(issues = prev.issues.map {
                                if (it.id == issueId && it.status == cleanStatus && it.updatedAt == nowIso) existingIssue else it
                            })
                        }
                        showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    } else {
                        showToast(appContext.localizedString(R.string.hub_toast_local_status_updated))
                    }
                }
            } finally {
                pending.inFlightOps.remove(opKey)
            }
        }
    }

    fun updateIssue(
        issueId: String,
        title: String,
        description: String,
        severity: String,
        module: String,
        status: String?,
        evidenceRef: String?
    ) {
        val cleanTitle = title.trim()
        if (issueId.isBlank() || cleanTitle.isEmpty()) return
        val existingIssue = cache.currentHub.issues.firstOrNull { it.id == issueId }
        val cleanDesc = description.trim()
        val cleanSeverity = severity.trim().lowercase(Locale.ROOT)
            .takeIf { it in setOf("p0", "p1", "p2") }
            ?: existingIssue?.severity
            ?: "p1"
        val cleanModule = module.trim()
        val cleanEvidence = evidenceRef?.trim()?.takeIf { it.isNotEmpty() }
        val existingStatus = existingIssue?.status?.trim()?.lowercase(Locale.ROOT)
        val canChangeStatus = existingStatus == null || existingStatus in setOf("open", "wontfix", "closed")
        val cleanStatus = if (canChangeStatus) {
            status?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in setOf("open", "wontfix", "closed") }
        } else {
            null
        }
        val effectiveStatus = cleanStatus ?: existingIssue?.status ?: "open"
        val isLocalOnly = issueId.startsWith("LOCAL-") || existingIssue?.localPending == true
        val nowIso = PocketModels.nowIsoUtc()

        cache.updateHub(persist = true) { prev ->
            prev.copy(
                issues = prev.issues.map { issue ->
                    if (issue.id == issueId) {
                        issue.copy(
                            title = cleanTitle,
                            description = cleanDesc,
                            severity = cleanSeverity,
                            module = cleanModule,
                            status = effectiveStatus,
                            evidenceRef = cleanEvidence,
                            updatedAt = nowIso
                        )
                    } else {
                        issue
                    }
                }
            )
        }
        if (isLocalOnly) {
            showToast(appContext.localizedString(R.string.hub_toast_local_issue_updated))
            return
        }

        scope.launch(Dispatchers.IO) {
            val opKey = "issue-edit:$issueId"
            pending.inFlightOps.add(opKey)
            try {
                val body = buildUpdateIssueBody(
                    title = cleanTitle,
                    description = cleanDesc,
                    severity = cleanSeverity,
                    module = cleanModule,
                    evidenceRef = cleanEvidence,
                    includeEvidenceRef = true,
                    status = cleanStatus,
                    notifyCoordinator = false
                )
                val attempt = runCatching {
                    remote.patchIssue(issueId, body)
                }
                val res = attempt.getOrNull()
                if (res != null) {
                    val patched = BacklogModels.parseIssue(res.optJSONObject("issue") ?: res)
                    if (patched != null) {
                        pending.recentlyConfirmedIssues[patched.id] = System.currentTimeMillis() to patched
                    }
                    cache.updateHub(persist = true) { prev ->
                        val nextIssues = if (patched != null) {
                            prev.issues.map { if (it.id == issueId) patched else it }
                        } else {
                            prev.issues
                        }
                        prev.copy(
                            issues = nextIssues,
                            remoteAvailable = true
                        )
                    }
                    showToast(appContext.localizedString(R.string.hub_toast_entry_saved, patched?.displayKey() ?: existingIssue?.displayKey() ?: issueId))
                } else {
                    val err = attempt.exceptionOrNull()
                    val isDefinite4xx = err is PocketHttp.ApiError && err.status in 400..499
                    if (isDefinite4xx && existingIssue != null) {
                        cache.updateHub(persist = true) { prev ->
                            prev.copy(
                                issues = prev.issues.map { if (it.id == issueId) existingIssue else it }
                            )
                        }
                        showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    } else {
                        showToast(appContext.localizedString(R.string.hub_toast_local_edit_saved))
                    }
                }
            } finally {
                pending.inFlightOps.remove(opKey)
            }
        }
    }

    fun createIdea(
        project: String,
        title: String,
        notes: String,
        tagsRaw: String
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        val cleanProject = project.ifBlank { "agent-pocket" }
        val cleanNotes = notes.trim()
        val tags = tagsRaw.split(',', '，', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(5)
        val nowIso = PocketModels.nowIsoUtc()
        val opId = "mob-idea-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val localId = "LOCAL-IDEA-${UUID.randomUUID().toString().replace("-", "").take(6).uppercase(Locale.ROOT)}"
        val pendingItem = BacklogModels.IdeaItem(
            id = localId,
            project = cleanProject,
            title = cleanTitle,
            notes = cleanNotes,
            tags = tags,
            status = "inbox",
            sourceRef = "mobile",
            createdAt = nowIso,
            updatedAt = nowIso,
            localPending = true,
            operationId = opId
        )

        cache.updateHub(persist = false) { prev ->
            prev.copy(
                ideas = listOf(pendingItem) + prev.ideas.filterNot { it.id == localId || it.operationId == opId },
                ideaDraft = BacklogModels.IdeaDraft()
            )
        }
        cache.persistIdeaDraftAsync()

        scope.launch(Dispatchers.IO) {
            cache.saveCache(cache.currentHub)

            val body = JSONObject().apply {
                put("operation_id", opId)
                put("project", cleanProject)
                put("title", cleanTitle)
                put("notes", cleanNotes)
                put("tags", JSONArray(tags))
                put("source_ref", "mobile")
            }

            pending.inFlightOps.add(opId)
            val created = try {
                runCatching {
                    val res = remote.postIdea(body)
                    BacklogModels.parseIdea(res.optJSONObject("idea") ?: res)
                }.getOrNull()
            } finally {
                pending.inFlightOps.remove(opId)
            }

            if (created != null) {
                val normalized = created.copy(localPending = false, operationId = opId)
                pending.recentlyConfirmedIdeas[normalized.id] = System.currentTimeMillis() to normalized
                cache.updateHub(persist = true) { prev ->
                    val remaining = prev.ideas.filterNot {
                        it.id == localId || it.id == normalized.id || (it.localPending && it.operationId == opId)
                    }
                    prev.copy(
                        ideas = listOf(normalized) + remaining,
                        remoteAvailable = true
                    )
                }
                showToast(appContext.localizedString(R.string.hub_toast_idea_logged, normalized.id))
            } else {
                showToast(appContext.localizedString(R.string.hub_toast_idea_cached))
            }
        }
    }

    fun updateIdeaStatus(ideaId: String, nextStatus: String) {
        val cleanStatus = nextStatus.trim().lowercase(Locale.ROOT)
        if (ideaId.isBlank() || cleanStatus.isEmpty()) return
        val existingIdea = cache.currentHub.ideas.firstOrNull { it.id == ideaId }
        val previousStatus = existingIdea?.status
        val isLocalOnly = ideaId.startsWith("LOCAL-") || existingIdea?.localPending == true
        val nowIso = PocketModels.nowIsoUtc()

        if (isLocalOnly) {
            cache.updateHub(persist = true) { prev ->
                prev.copy(
                    ideas = prev.ideas.map { idea ->
                        if (idea.id == ideaId) idea.copy(status = cleanStatus, updatedAt = nowIso) else idea
                    }
                )
            }
            return
        }

        val opKey = "idea-status:$ideaId"
        if (!pending.inFlightOps.add(opKey)) return

        // Optimistically apply status + record pending offline update before firing PATCH.
        cache.updateHub(persist = true) { prev ->
            prev.copy(
                ideas = prev.ideas.map { idea ->
                    if (idea.id == ideaId) idea.copy(status = cleanStatus, updatedAt = nowIso) else idea
                },
                pendingIdeaStatusUpdates = prev.pendingIdeaStatusUpdates + (ideaId to cleanStatus)
            )
        }

        scope.launch(Dispatchers.IO) {
            try {
                val attempt = runCatching {
                    remote.patchIdea(ideaId, JSONObject().put("status", cleanStatus))
                }
                val res = attempt.getOrNull()
                if (res != null) {
                    val patched = BacklogModels.parseIdea(res.optJSONObject("idea") ?: res)
                    if (patched != null) pending.recentlyConfirmedIdeas[patched.id] = System.currentTimeMillis() to patched
                    cache.updateHub(persist = true) { prev ->
                        val stillMatches = prev.pendingIdeaStatusUpdates[ideaId] == cleanStatus
                        val nextPending = if (stillMatches) {
                            prev.pendingIdeaStatusUpdates - ideaId
                        } else {
                            prev.pendingIdeaStatusUpdates
                        }
                        val nextIdeas = if (stillMatches && patched != null) {
                            prev.ideas.map { if (it.id == ideaId) patched else it }
                        } else {
                            prev.ideas
                        }
                        prev.copy(
                            ideas = nextIdeas,
                            pendingIdeaStatusUpdates = nextPending,
                            remoteAvailable = true
                        )
                    }
                } else {
                    val err = attempt.exceptionOrNull()
                    val isDefinite4xx = err is PocketHttp.ApiError && err.status in setOf(400, 404, 409, 422)
                    if (isDefinite4xx) {
                        cache.updateHub(persist = true) { prev ->
                            val stillMatches = prev.pendingIdeaStatusUpdates[ideaId] == cleanStatus
                            if (!stillMatches) return@updateHub prev
                            prev.copy(
                                ideas = prev.ideas.map { idea ->
                                    if (idea.id == ideaId && !previousStatus.isNullOrBlank()) {
                                        idea.copy(status = previousStatus)
                                    } else {
                                        idea
                                    }
                                },
                                pendingIdeaStatusUpdates = prev.pendingIdeaStatusUpdates - ideaId
                            )
                        }
                        showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    } else {
                        showToast(appContext.localizedString(R.string.hub_toast_local_idea_status))
                    }
                }
            } finally {
                pending.inFlightOps.remove(opKey)
            }
        }
    }

    fun updateIdea(
        ideaId: String,
        title: String,
        notes: String,
        tagsRaw: String,
        nextStatus: String
    ) {
        val cleanTitle = title.trim()
        val cleanNotes = notes.trim()
        val cleanStatus = nextStatus.trim().lowercase(Locale.ROOT).ifBlank { "inbox" }
        if (ideaId.isBlank() || cleanTitle.isEmpty()) return
        val tags = tagsRaw.split(',', '，', ' ')
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(5)
        val existingIdea = cache.currentHub.ideas.firstOrNull { it.id == ideaId }
        val isLocalOnly = ideaId.startsWith("LOCAL-") || existingIdea?.localPending == true
        val nowIso = PocketModels.nowIsoUtc()

        cache.updateHub(persist = true) { prev ->
            prev.copy(
                ideas = prev.ideas.map { idea ->
                    if (idea.id == ideaId) {
                        idea.copy(
                            title = cleanTitle,
                            notes = cleanNotes,
                            tags = tags,
                            status = cleanStatus,
                            updatedAt = nowIso
                        )
                    } else {
                        idea
                    }
                }
            )
        }
        if (isLocalOnly) {
            showToast(appContext.localizedString(R.string.hub_toast_local_idea_updated))
            return
        }

        scope.launch(Dispatchers.IO) {
            val opKey = "idea-edit:$ideaId"
            pending.inFlightOps.add(opKey)
            try {
                val body = JSONObject().apply {
                    put("title", cleanTitle)
                    put("notes", cleanNotes)
                    put("tags", JSONArray(tags))
                    put("status", cleanStatus)
                }
                val attempt = runCatching {
                    remote.patchIdea(ideaId, body)
                }
                val res = attempt.getOrNull()
                if (res != null) {
                    val patched = BacklogModels.parseIdea(res.optJSONObject("idea") ?: res)
                    cache.updateHub(persist = true) { prev ->
                        val nextIdeas = if (patched != null) {
                            prev.ideas.map { if (it.id == ideaId) patched else it }
                        } else {
                            prev.ideas
                        }
                        prev.copy(
                            ideas = nextIdeas,
                            pendingIdeaStatusUpdates = prev.pendingIdeaStatusUpdates - ideaId,
                            remoteAvailable = true
                        )
                    }
                    showToast(appContext.localizedString(R.string.hub_toast_entry_saved, ideaId))
                } else {
                    val err = attempt.exceptionOrNull()
                    val isDefinite4xx = err is PocketHttp.ApiError && err.status in setOf(400, 404, 409, 422)
                    if (isDefinite4xx && existingIdea != null) {
                        cache.updateHub(persist = true) { prev ->
                            prev.copy(
                                ideas = prev.ideas.map { if (it.id == ideaId) existingIdea else it }
                            )
                        }
                        showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    } else {
                        // Record at least status change for offline replay
                        cache.updateHub(persist = true) { prev ->
                            prev.copy(pendingIdeaStatusUpdates = prev.pendingIdeaStatusUpdates + (ideaId to cleanStatus))
                        }
                        showToast(appContext.localizedString(R.string.hub_toast_local_edit_saved))
                    }
                }
            } finally {
                pending.inFlightOps.remove(opKey)
            }
        }
    }

    fun promoteIdeaToIssue(idea: BacklogModels.IdeaItem) {
        val currentIdea = cache.currentHub.ideas.firstOrNull { it.id == idea.id } ?: idea
        if (!currentIdea.promotedTo.isNullOrBlank()) {
            showToast(appContext.localizedString(R.string.hub_toast_idea_already_promoted, cache.currentHub.issues.find { it.id == currentIdea.promotedTo }?.displayKey() ?: currentIdea.promotedTo))
            return
        }
        if (currentIdea.localPending || currentIdea.id.startsWith("LOCAL-")) {
            showToast(appContext.localizedString(R.string.hub_toast_idea_not_synced))
            return
        }
        if (!inFlightPromoteIds.add(currentIdea.id)) return

        scope.launch(Dispatchers.IO) {
            try {
                val result = runCatching {
                    remote.promoteIdea(
                        currentIdea.id,
                        JSONObject()
                            .put("operation_id", "mob-promote-${UUID.randomUUID().toString().replace("-", "").take(16)}")
                            .put("target", "issue")
                            .put("severity", "p1")
                    )
                }
                val res = result.getOrNull()
                if (res != null) {
                    val promotedIssue = res.optJSONObject("issue")?.let { BacklogModels.parseIssue(it) }
                    val promotedIdea = res.optJSONObject("idea")?.let { BacklogModels.parseIdea(it) }
                    if (promotedIssue != null) {
                        pending.recentlyConfirmedIssues[promotedIssue.id] = System.currentTimeMillis() to promotedIssue
                        cache.updateHub(persist = true) { prev ->
                            val nextIdeas = prev.ideas.map { item ->
                                if (item.id == currentIdea.id) {
                                    promotedIdea ?: item.copy(
                                        status = "planned",
                                        promotedTo = promotedIssue.id,
                                        updatedAt = PocketModels.nowIsoUtc()
                                    )
                                } else {
                                    item
                                }
                            }
                            prev.copy(
                                issues = listOf(promotedIssue) + prev.issues.filterNot { it.id == promotedIssue.id },
                                ideas = nextIdeas,
                                remoteAvailable = true
                            )
                        }
                        showToast(appContext.localizedString(R.string.hub_toast_idea_promoted, promotedIssue.displayKey()))
                    } else if (promotedIdea != null) {
                        cache.updateHub(persist = true) { prev ->
                            prev.copy(
                                ideas = prev.ideas.map { if (it.id == currentIdea.id) promotedIdea else it },
                                remoteAvailable = true
                            )
                        }
                        showToast(appContext.localizedString(R.string.hub_toast_idea_refreshing))
                        refresh()
                    } else {
                        showToast(appContext.localizedString(R.string.hub_toast_promote_missing_id))
                        refresh()
                    }
                } else {
                    val err = result.exceptionOrNull()
                    val isConflict = err is PocketHttp.ApiError && (
                        err.status == 409 ||
                            err.code.equals("already_promoted", ignoreCase = true) ||
                            err.message?.contains("already_promoted", ignoreCase = true) == true
                        )
                    if (isConflict) {
                        showToast(appContext.localizedString(R.string.hub_toast_idea_already_promoted_refresh))
                        refresh()
                    } else if (err is PocketHttp.ApiError) {
                        val reason = err.message?.takeIf { it.isNotBlank() } ?: err.code.ifBlank { appContext.localizedString(R.string.hub_err_request_rejected) }
                        showToast(appContext.localizedString(R.string.hub_toast_promote_failed, err.status, reason))
                    } else {
                        showToast(appContext.localizedString(R.string.hub_toast_promote_timeout))
                    }
                }
            } finally {
                inFlightPromoteIds.remove(currentIdea.id)
            }
        }
    }
}
