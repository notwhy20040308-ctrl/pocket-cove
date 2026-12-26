package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Pure single-flight + staleness coalescing gate for Project Hub refreshes.
 * Ensures concurrent triggers never stack duplicate in-flight network requests,
 * never drop a trailing refresh, and throttle high-frequency navigation events.
 */
internal class BacklogRefreshGate(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private var inFlight = false
    private var pendingRefresh = false
    private var pendingSilent = true
    private var lastRefreshStartedMs = 0L
    private var lastRefreshCompletedMs = 0L

    @Synchronized
    fun tryAcquire(silent: Boolean): Boolean {
        val now = clock()
        if (inFlight) {
            pendingRefresh = true
            pendingSilent = pendingSilent && silent
            return false
        }
        inFlight = true
        lastRefreshStartedMs = now
        return true
    }

    @Synchronized
    fun tryAcquireIfStale(minIntervalMs: Long, silent: Boolean): Boolean {
        val now = clock()
        val threshold = minIntervalMs.coerceAtLeast(0L)
        if (inFlight) {
            if (now - lastRefreshStartedMs >= threshold) {
                pendingRefresh = true
                pendingSilent = pendingSilent && silent
            }
            return false
        }
        if (lastRefreshCompletedMs > 0L && (now - lastRefreshCompletedMs) < threshold) {
            return false
        }
        inFlight = true
        lastRefreshStartedMs = now
        return true
    }

    /**
     * Marks the active round completed.
     * Returns the `silent` flag for the coalesced follow-up round if one was queued,
     * or `null` when idle.
     */
    @Synchronized
    fun finishRound(completedAtMs: Long = clock()): Boolean? {
        lastRefreshCompletedMs = completedAtMs
        if (pendingRefresh) {
            val nextSilent = pendingSilent
            pendingRefresh = false
            pendingSilent = true
            lastRefreshStartedMs = completedAtMs
            return nextSilent
        }
        inFlight = false
        return null
    }

    @Synchronized
    fun abort() {
        inFlight = false
        pendingRefresh = false
        pendingSilent = true
    }

    @Synchronized
    fun isInFlight(): Boolean = inFlight

    @Synchronized
    fun hasPendingRefresh(): Boolean = pendingRefresh
}

/**
 * Controller for Project Hub: Separated Issues, Ideas, Batch Train, and Swarm Monitoring.
 * Offline-first: caches snapshots in PocketStore and preserves quick-captured local Issues/Ideas
 * until APM + BFF `/api/workbench/` routes are reachable, then auto-syncs cleanly.
 */
internal class BacklogController(
    private val appContext: Context,
    store: PocketStore,
    private val scope: CoroutineScope,
    state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    private val refreshGate = BacklogRefreshGate()
    private val cache = BacklogCacheStore(store, scope, state)
    private val remote = BacklogRemoteClient(appContext, store, cache)
    private val pending = BacklogPendingQueue(cache, remote)
    private val entries = BacklogEntryActions(appContext, scope, cache, remote, pending, showToast) { refreshAll() }
    private val missions = BacklogMissionCommands(appContext, scope, cache, remote, showToast) { refreshAll() }
    private val collab = CollabControllerActions(appContext, scope, cache, remote.collab, showToast) { refreshAll() }
    private val attachments = BacklogAttachmentUploader(appContext, store, scope, state, showToast)

    fun refreshAll(silent: Boolean = true) {
        if (!refreshGate.tryAcquire(silent)) {
            if (!silent) {
                cache.updateHub(persist = false) { it.copy(loading = true) }
            }
            return
        }
        launchRefreshLoop(initialSilent = silent)
    }

    fun refreshIfStale(minIntervalMs: Long = 3_000L, silent: Boolean = true) {
        if (!refreshGate.tryAcquireIfStale(minIntervalMs = minIntervalMs, silent = silent)) {
            if (!silent && refreshGate.isInFlight()) {
                cache.updateHub(persist = false) { it.copy(loading = true) }
            }
            return
        }
        launchRefreshLoop(initialSilent = silent)
    }

    private fun launchRefreshLoop(initialSilent: Boolean) {
        scope.launch(Dispatchers.IO) {
            var currentSilent = initialSilent
            var finishedCleanly = false
            try {
                while (true) {
                    executeRefreshRound(silent = currentSilent)
                    val nextSilent = refreshGate.finishRound()
                    if (nextSilent == null) {
                        finishedCleanly = true
                        break
                    }
                    currentSilent = nextSilent
                }
            } finally {
                if (!finishedCleanly) {
                    refreshGate.abort()
                    cache.updateHub(persist = false) { it.copy(loading = false) }
                }
            }
        }
    }

    private suspend fun executeRefreshRound(silent: Boolean) {
        val refreshStartedMs = System.currentTimeMillis()
        pending.pruneRecentConfirmed(refreshStartedMs)
        if (!silent) {
            cache.updateHub(persist = false) { it.copy(loading = true) }
        }

        val confirmed = pending.flush()

        // Capture missionsEpoch before firing parallel GETs so in-flight settle/halt writes are never overwritten.
        val refreshEpoch = missions.missionsEpoch.get()
        val fetched = remote.fetchAll()

        val remoteIssues = fetched.issues.first
        val issuesError = fetched.issues.second
        val remoteIdeas = fetched.ideas.first
        val ideasError = fetched.ideas.second
        val remoteBatches = fetched.batches.first
        val batchesError = fetched.batches.second
        val missionsSnapshot = fetched.missions.snapshot
        val fetchedAlerts = fetched.missions.fetchedAlerts
        val finalCursor = fetched.missions.finalCursor
        val savedCursor = fetched.missions.savedCursor
        val missionsError = fetched.missions.missionsError
        val missionsPagingError = fetched.missions.missionsPagingError

        val syncedNowMs = System.currentTimeMillis()
        val collabResult = fetched.collab
        val collabSupported = collabResult is CollabTopicsFetchResult.Supported
        val anyGetSuccess = remoteIssues != null || remoteIdeas != null || remoteBatches != null || missionsSnapshot != null || collabSupported
        val anySuccess = anyGetSuccess ||
            confirmed.issueOps.isNotEmpty() ||
            confirmed.ideaOps.isNotEmpty() ||
            confirmed.ideaStatusUpdates.isNotEmpty()

        val failedSectionErrors = LinkedHashMap<String, String>()
        val failedSectionLabels = mutableListOf<String>()
        if (remoteIssues == null) {
            failedSectionErrors[BacklogModels.SECTION_ISSUES] = PocketErrorHumanizer.format(issuesError ?: Exception(appContext.localizedString(R.string.hub_sync_err_issues)), appContext)
            failedSectionLabels.add(appContext.localizedString(R.string.hub_sync_sec_issues))
        }
        if (remoteIdeas == null) {
            failedSectionErrors[BacklogModels.SECTION_IDEAS] = PocketErrorHumanizer.format(ideasError ?: Exception(appContext.localizedString(R.string.hub_sync_err_ideas)), appContext)
            failedSectionLabels.add(appContext.localizedString(R.string.hub_sync_sec_ideas))
        }
        if (remoteBatches == null) {
            failedSectionErrors[BacklogModels.SECTION_BATCHES] = PocketErrorHumanizer.format(batchesError ?: Exception(appContext.localizedString(R.string.hub_sync_err_batches)), appContext)
            failedSectionLabels.add(appContext.localizedString(R.string.hub_sync_sec_batches))
        }
        if (missionsSnapshot == null) {
            failedSectionErrors[BacklogModels.SECTION_MISSIONS] = PocketErrorHumanizer.format(missionsError ?: Exception(appContext.localizedString(R.string.hub_sync_err_missions)), appContext)
            failedSectionLabels.add(appContext.localizedString(R.string.hub_sync_sec_missions))
        } else if (missionsPagingError != null) {
            failedSectionErrors[BacklogModels.SECTION_MISSIONS] = appContext.localizedString(
                R.string.hub_sync_err_alerts_paging,
                PocketErrorHumanizer.format(missionsPagingError, appContext)
            )
            failedSectionLabels.add(appContext.localizedString(R.string.hub_sync_sec_missions))
        }

        val primaryError = issuesError ?: ideasError ?: batchesError ?: missionsError ?: missionsPagingError
        val nextStatusHint = when {
            failedSectionErrors.isEmpty() -> ""
            !anyGetSuccess -> PocketErrorHumanizer.format(primaryError, scene = "workbench", context = appContext)
            else -> {
                val firstReason = failedSectionErrors.values.firstOrNull().orEmpty()
                val names = failedSectionLabels.joinToString(", ")
                if (firstReason.isNotBlank()) {
                    appContext.localizedString(R.string.hub_sync_partial_with_reason, names, firstReason)
                } else {
                    appContext.localizedString(R.string.hub_sync_partial_failed, names)
                }
            }
        }

        cache.updateHub(persist = true) { prev ->
            val mergedIssues = if (remoteIssues != null) {
                val remoteIds = remoteIssues.mapTo(HashSet()) { it.id }
                val remoteOpIds = remoteIssues.mapNotNullTo(HashSet()) { it.operationId }
                // Read the LATEST pending issues from prev inside state.update so concurrent captures are never overwritten.
                val latestPendingIssues = prev.issues.filter { item ->
                    item.localPending &&
                        item.id !in confirmed.issueLocalIds &&
                        item.id !in remoteIds &&
                        (item.operationId == null || (item.operationId !in confirmed.issueOps && item.operationId !in remoteOpIds))
                }
                val extraConfirmed = buildList {
                    val seen = HashSet(remoteIds)
                    for (item in confirmed.issuesById.values) {
                        if (seen.add(item.id)) add(item)
                    }
                    for ((ts, item) in pending.recentlyConfirmedIssues.values) {
                        if (ts >= refreshStartedMs && seen.add(item.id)) add(item)
                    }
                }
                val currentRemoteIssues = remoteIssues.map { item ->
                    val confirmedUpdate = pending.recentlyConfirmedIssues[item.id]
                    if (item.isPendingAcceptance() && confirmedUpdate != null && confirmedUpdate.first >= refreshStartedMs) {
                        confirmedUpdate.second
                    } else item
                }
                currentRemoteIssues + extraConfirmed + latestPendingIssues
            } else {
                prev.issues
            }

            val baseMergedIdeas = if (remoteIdeas != null) {
                val remoteIds = remoteIdeas.mapTo(HashSet()) { it.id }
                val remoteOpIds = remoteIdeas.mapNotNullTo(HashSet()) { it.operationId }
                val latestPendingIdeas = prev.ideas.filter { item ->
                    item.localPending &&
                        item.id !in confirmed.ideaLocalIds &&
                        item.id !in remoteIds &&
                        (item.operationId == null || (item.operationId !in confirmed.ideaOps && item.operationId !in remoteOpIds))
                }
                val extraConfirmed = buildList {
                    val seen = HashSet(remoteIds)
                    for (item in confirmed.ideasById.values) {
                        if (seen.add(item.id)) add(item)
                    }
                    for ((ts, item) in pending.recentlyConfirmedIdeas.values) {
                        if (ts >= refreshStartedMs && seen.add(item.id)) add(item)
                    }
                }
                val currentRemoteIdeas = remoteIdeas.map { item ->
                    val confirmedUpdate = pending.recentlyConfirmedIdeas[item.id]
                    if (item.isPendingAcceptance() && confirmedUpdate != null && confirmedUpdate.first >= refreshStartedMs) {
                        confirmedUpdate.second
                    } else item
                }
                currentRemoteIdeas + extraConfirmed + latestPendingIdeas
            } else {
                prev.ideas
            }
            val mergedIdeas = BacklogModels.applyPendingIdeaStatusOverlay(
                baseMergedIdeas,
                prev.pendingIdeaStatusUpdates
            )

            val mergedBatches = remoteBatches ?: prev.batches
            val (mergedMissions, mergedMissionSummary) = BacklogModels.resolveMissionsForRefresh(
                currentMissions = prev.missions,
                currentSummary = prev.missionSummary,
                fetchedSnapshot = missionsSnapshot,
                refreshEpoch = refreshEpoch,
                latestEpoch = missions.missionsEpoch.get()
            )
            val mergedAlerts = if (missionsSnapshot != null) {
                BacklogModels.mergeSwarmAlerts(prev.swarmAlerts, fetchedAlerts)
            } else {
                prev.swarmAlerts
            }
            val nextAlertCursor = if (missionsSnapshot != null && !finalCursor.isNullOrBlank()) {
                finalCursor
            } else {
                prev.swarmAlertCursor
            }
            val allSections = listOf(
                BacklogModels.SECTION_ISSUES,
                BacklogModels.SECTION_IDEAS,
                BacklogModels.SECTION_BATCHES,
                BacklogModels.SECTION_MISSIONS
            )
            val nextSectionErrors = prev.sectionErrors.toMutableMap().apply {
                for (key in allSections) {
                    val errMsg = failedSectionErrors[key]
                    if (errMsg == null) remove(key) else put(key, errMsg)
                }
            }
            val nextSectionSyncedMs = prev.sectionSyncedMs.toMutableMap().apply {
                if (remoteIssues != null) put(BacklogModels.SECTION_ISSUES, syncedNowMs)
                if (remoteIdeas != null) put(BacklogModels.SECTION_IDEAS, syncedNowMs)
                if (remoteBatches != null) put(BacklogModels.SECTION_BATCHES, syncedNowMs)
                if (missionsSnapshot != null) put(BacklogModels.SECTION_MISSIONS, syncedNowMs)
                if (collabResult is CollabTopicsFetchResult.Supported) put(BacklogModels.SECTION_COLLAB, syncedNowMs)
            }
            val nextCollabAvailable = when (collabResult) {
                is CollabTopicsFetchResult.Supported -> true
                CollabTopicsFetchResult.Unsupported -> false
                is CollabTopicsFetchResult.Offline -> prev.collabAvailable || prev.collabTopics.isNotEmpty()
            }
            val nextCollabOffline = when (collabResult) {
                is CollabTopicsFetchResult.Supported -> false
                CollabTopicsFetchResult.Unsupported -> false
                is CollabTopicsFetchResult.Offline -> nextCollabAvailable
            }
            val nextCollabTopics = when (collabResult) {
                is CollabTopicsFetchResult.Supported -> collabResult.snapshot.topics
                CollabTopicsFetchResult.Unsupported -> emptyList()
                is CollabTopicsFetchResult.Offline -> prev.collabTopics
            }
            val nextCollabCounts = when (collabResult) {
                is CollabTopicsFetchResult.Supported -> collabResult.snapshot.counts
                CollabTopicsFetchResult.Unsupported -> CollabCounts()
                is CollabTopicsFetchResult.Offline -> prev.collabCounts
            }
            prev.copy(
                issues = mergedIssues,
                coordinators = fetched.coordinators,
                ideas = mergedIdeas,
                batches = mergedBatches,
                missions = mergedMissions,
                missionSummary = mergedMissionSummary,
                swarmAlerts = mergedAlerts,
                swarmAlertCursor = nextAlertCursor,
                sectionErrors = nextSectionErrors,
                sectionSyncedMs = nextSectionSyncedMs,
                loading = false,
                remoteAvailable = anySuccess,
                statusHint = nextStatusHint,
                lastSyncedMs = if (anySuccess) syncedNowMs else prev.lastSyncedMs,
                collabAvailable = nextCollabAvailable,
                collabOffline = nextCollabOffline,
                collabTopics = nextCollabTopics,
                collabCounts = nextCollabCounts,
            )
        }
        // Persist standalone cursor mirror strictly AFTER backlog_cache (which already stores swarmAlertCursor atomically).
        if (missionsSnapshot != null && !finalCursor.isNullOrBlank() && finalCursor != savedCursor) {
            cache.saveCursor(finalCursor)
        }
        if (!silent) {
            if (!anySuccess) {
                showToast(nextStatusHint.ifBlank { appContext.localizedString(R.string.hub_sync_failed_cached) })
            } else if (failedSectionErrors.isNotEmpty()) {
                showToast(nextStatusHint)
            }
        }
    }

    fun updateIssueDraft(draft: BacklogModels.IssueDraft) =
        cache.updateIssueDraft(draft)

    fun clearIssueDraft() =
        cache.clearIssueDraft()

    fun appendIssueDraftAttachment(item: PendingAttachmentItem) =
        cache.appendIssueDraftAttachment(item)

    fun updateIdeaDraft(draft: BacklogModels.IdeaDraft) =
        cache.updateIdeaDraft(draft)

    fun clearIdeaDraft() =
        cache.clearIdeaDraft()

    fun appendIdeaDraftAttachment(item: PendingAttachmentItem) =
        cache.appendIdeaDraftAttachment(item)

    fun loadInitialCache(): BacklogModels.ProjectHubState =
        cache.loadInitialCache()

    fun uploadIssueAttachment(
        uri: Uri,
        preferImage: Boolean,
        onProgress: (Int) -> Unit = {},
        onDone: (PendingAttachmentItem?, String?) -> Unit
    ) =
        attachments.uploadIssueAttachment(uri, preferImage, onProgress, onDone)

    fun createIssue(
        project: String,
        title: String,
        description: String,
        severity: String,
        module: String,
        evidenceRef: String? = null,
        notifyCoordinator: Boolean = false
    ) =
        entries.createIssue(project, title, description, severity, module, evidenceRef, notifyCoordinator)

    fun updateIssueStatus(issueId: String, nextStatus: String) =
        entries.updateIssueStatus(issueId, nextStatus)

    fun updateIssue(
        issueId: String,
        title: String,
        description: String,
        severity: String,
        module: String,
        status: String?,
        evidenceRef: String?
    ) =
        entries.updateIssue(issueId, title, description, severity, module, status, evidenceRef)

    fun createIdea(
        project: String,
        title: String,
        notes: String,
        tagsRaw: String
    ) =
        entries.createIdea(project, title, notes, tagsRaw)

    fun updateIdeaStatus(ideaId: String, nextStatus: String) =
        entries.updateIdeaStatus(ideaId, nextStatus)

    fun updateIdea(
        ideaId: String,
        title: String,
        notes: String,
        tagsRaw: String,
        nextStatus: String
    ) =
        entries.updateIdea(ideaId, title, notes, tagsRaw, nextStatus)

    fun promoteIdeaToIssue(idea: BacklogModels.IdeaItem) =
        entries.promoteIdeaToIssue(idea)

    fun settleMission(
        missionId: String,
        memberIds: List<String>? = null,
        archiveSession: Boolean = false
    ) =
        missions.settleMission(missionId, memberIds, archiveSession)

    fun haltMission(
        missionId: String,
        memberIds: List<String>,
        mode: String = "pause",
        reason: String = "手机端操作急停"
    ) =
        missions.haltMission(missionId, memberIds, mode, reason)

    fun loadCollabTopicDetail(
        topicId: String,
        onResult: (CollabTopicDetail?, String?) -> Unit,
    ) = collab.loadTopicDetail(topicId, onResult)

    fun resolveCollabConflict(
        topicId: String,
        scopeKey: String,
        expectedHeadEntryId: String,
        expectedCandidateIds: List<String>,
        winningEntryId: String?,
        summary: String,
        onDone: (Boolean) -> Unit = {},
    ) = collab.resolveConflict(topicId, scopeKey, expectedHeadEntryId, expectedCandidateIds, winningEntryId, summary, onDone)

    fun acceptCollabHandoff(
        topicId: String,
        handoffId: String,
        handoffVersion: Int,
        summary: String = "",
        onDone: (Boolean) -> Unit = {},
    ) = collab.acceptHandoff(topicId, handoffId, handoffVersion, summary, onDone)

    fun rejectCollabHandoff(
        topicId: String,
        handoffId: String,
        handoffVersion: Int,
        reason: String,
        nextStep: String,
        onDone: (Boolean) -> Unit = {},
    ) = collab.rejectHandoff(topicId, handoffId, handoffVersion, reason, nextStep, onDone)

    fun setCollabDecision(
        topicId: String,
        scopeKey: String,
        summary: String,
        baseEntryId: String? = null,
        onDone: (Boolean) -> Unit = {},
    ) = collab.setDecision(topicId, scopeKey, summary, baseEntryId, onDone)

    fun withdrawCollabDecision(
        topicId: String,
        scopeKey: String,
        baseEntryId: String,
        reason: String = "",
        onDone: (Boolean) -> Unit = {},
    ) = collab.withdrawDecision(topicId, scopeKey, baseEntryId, reason, onDone)

    fun postCollabNote(
        topicId: String,
        summary: String,
        onDone: (Boolean) -> Unit = {},
    ) = collab.postNote(topicId, summary, onDone)
}
