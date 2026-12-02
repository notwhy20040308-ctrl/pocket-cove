package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class BacklogPendingQueue(
    private val cache: BacklogCacheStore,
    private val remote: BacklogRemoteClient
) {
    private val flushingPending = AtomicBoolean(false)
    val inFlightOps = ConcurrentHashMap.newKeySet<String>()
    val recentlyConfirmedIssues = ConcurrentHashMap<String, Pair<Long, BacklogModels.IssueItem>>()
    val recentlyConfirmedIdeas = ConcurrentHashMap<String, Pair<Long, BacklogModels.IdeaItem>>()

    fun pruneRecentConfirmed(nowMs: Long) {
        val cutoff = nowMs - 60_000L
        for ((k, v) in recentlyConfirmedIssues) {
            if (v.first < cutoff) recentlyConfirmedIssues.remove(k)
        }
        for ((k, v) in recentlyConfirmedIdeas) {
            if (v.first < cutoff) recentlyConfirmedIdeas.remove(k)
        }
    }

    companion object {
        internal fun resolveIssueOpId(item: BacklogModels.IssueItem): String =
            item.operationId?.takeIf { it.isNotBlank() }
                ?: "mob-iss-legacy-${item.id.lowercase(Locale.ROOT)}"

        internal fun buildIssueReplayBody(item: BacklogModels.IssueItem): JSONObject =
            BacklogEntryActions.buildCreateIssueBody(
                operationId = resolveIssueOpId(item),
                project = item.project,
                title = item.title,
                description = item.description,
                severity = item.severity,
                module = item.module,
                evidenceRef = item.evidenceRef,
                sourceRef = item.sourceRef ?: "mobile",
                notifyCoordinator = item.notifyCoordinator
            )
    }

    private fun resolveIdeaOpId(item: BacklogModels.IdeaItem): String =
        item.operationId?.takeIf { it.isNotBlank() }
            ?: "mob-idea-legacy-${item.id.lowercase(Locale.ROOT)}"

    class Confirmations {
        val issueOps = HashSet<String>()
        val issueLocalIds = HashSet<String>()
        val issuesById = LinkedHashMap<String, BacklogModels.IssueItem>()
        val ideaOps = HashSet<String>()
        val ideaLocalIds = HashSet<String>()
        val ideasById = LinkedHashMap<String, BacklogModels.IdeaItem>()
        val ideaStatusUpdates = LinkedHashMap<String, String>()
    }

    fun flush(): Confirmations {
        val confirmedWrites = Confirmations()
        // Serialize pending-queue flush so concurrent refreshAll calls never double-send the same item.
        if (flushingPending.compareAndSet(false, true)) {
            try {
                val pendingIssues = cache.currentHub.issues.filter { it.localPending }
                for (item in pendingIssues) {
                    val opId = resolveIssueOpId(item)
                    if (!inFlightOps.add(opId)) continue
                    try {
                        val body = buildIssueReplayBody(item)
                        val res = runCatching {
                            remote.postIssue(body)
                        }.getOrNull() ?: continue

                        val confirmed = BacklogModels.parseIssue(res.optJSONObject("issue") ?: res)
                        confirmedWrites.issueOps.add(opId)
                        confirmedWrites.issueLocalIds.add(item.id)
                        if (confirmed != null) {
                            val normalized = confirmed.copy(localPending = false, operationId = opId)
                            confirmedWrites.issuesById[normalized.id] = normalized
                            recentlyConfirmedIssues[normalized.id] = System.currentTimeMillis() to normalized
                        }
                        // Immediately dequeue confirmed pending item so follow-up GET failure never re-sends it.
                        cache.updateHub(persist = true) { prev ->
                            val remaining = prev.issues.filterNot {
                                it.id == item.id ||
                                    (it.localPending && it.operationId == opId) ||
                                    (confirmed != null && it.id == confirmed.id)
                            }
                            val nextList = if (confirmed != null) {
                                listOf(confirmed.copy(localPending = false, operationId = opId)) + remaining
                            } else {
                                remaining
                            }
                            prev.copy(issues = nextList, remoteAvailable = true)
                        }
                    } finally {
                        inFlightOps.remove(opId)
                    }
                }

                val pendingIdeas = cache.currentHub.ideas.filter { it.localPending }
                for (item in pendingIdeas) {
                    val opId = resolveIdeaOpId(item)
                    if (!inFlightOps.add(opId)) continue
                    try {
                        val cleanStatus = item.status.trim().lowercase(Locale.ROOT)
                        val body = JSONObject().apply {
                            put("operation_id", opId)
                            put("project", item.project)
                            put("title", item.title)
                            put("notes", item.notes)
                            put("tags", JSONArray(item.tags))
                            // Omit default "inbox" status to match APM canonical create contract and avoid 409 payload mismatch.
                            if (cleanStatus.isNotEmpty() && cleanStatus != "inbox") {
                                put("status", cleanStatus)
                            }
                            put("source_ref", item.sourceRef ?: "mobile")
                        }
                        val res = runCatching {
                            remote.postIdea(body)
                        }.getOrNull() ?: continue

                        val confirmed = BacklogModels.parseIdea(res.optJSONObject("idea") ?: res)
                        confirmedWrites.ideaOps.add(opId)
                        confirmedWrites.ideaLocalIds.add(item.id)
                        if (confirmed != null) {
                            val normalized = confirmed.copy(localPending = false, operationId = opId)
                            confirmedWrites.ideasById[normalized.id] = normalized
                            recentlyConfirmedIdeas[normalized.id] = System.currentTimeMillis() to normalized
                        }
                        cache.updateHub(persist = true) { prev ->
                            val remaining = prev.ideas.filterNot {
                                it.id == item.id ||
                                    (it.localPending && it.operationId == opId) ||
                                    (confirmed != null && it.id == confirmed.id)
                            }
                            val nextList = if (confirmed != null) {
                                listOf(confirmed.copy(localPending = false, operationId = opId)) + remaining
                            } else {
                                remaining
                            }
                            prev.copy(ideas = nextList, remoteAvailable = true)
                        }
                    } finally {
                        inFlightOps.remove(opId)
                    }
                }

                // Flush offline status updates for already-synced Ideas BEFORE merging remote Ideas.
                val pendingStatusUpdates = cache.currentHub.pendingIdeaStatusUpdates.toMap()
                for ((ideaId, targetStatus) in pendingStatusUpdates) {
                    if (ideaId.startsWith("LOCAL-")) continue
                    val opKey = "idea-status:$ideaId"
                    if (!inFlightOps.add(opKey)) continue
                    try {
                        val attempt = runCatching {
                            remote.patchIdea(ideaId, JSONObject().put("status", targetStatus))
                        }
                        val res = attempt.getOrNull()
                        if (res != null) {
                            confirmedWrites.ideaStatusUpdates[ideaId] = targetStatus
                            val patchedIdea = BacklogModels.parseIdea(res.optJSONObject("idea") ?: res)
                            cache.updateHub(persist = true) { prev ->
                                val stillMatches = prev.pendingIdeaStatusUpdates[ideaId] == targetStatus
                                val nextPending = if (stillMatches) {
                                    prev.pendingIdeaStatusUpdates - ideaId
                                } else {
                                    prev.pendingIdeaStatusUpdates
                                }
                                val nextIdeas = if (stillMatches && patchedIdea != null) {
                                    prev.ideas.map { if (it.id == ideaId) patchedIdea else it }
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
                                    val nextPending = if (prev.pendingIdeaStatusUpdates[ideaId] == targetStatus) {
                                        prev.pendingIdeaStatusUpdates - ideaId
                                    } else {
                                        prev.pendingIdeaStatusUpdates
                                    }
                                    prev.copy(pendingIdeaStatusUpdates = nextPending)
                                }
                            }
                        }
                    } finally {
                        inFlightOps.remove(opKey)
                    }
                }
            } finally {
                flushingPending.set(false)
            }
        }
        return confirmedWrites
    }
}
