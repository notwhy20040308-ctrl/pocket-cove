package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.net.URLEncoder

internal fun fetchProjectCoordinators(context: Context, store: PocketStore): ProjectCoordinators {
    val path = "/api/workbench/projects?include_coordinators=1"
    return ProjectCoordinators.parse(PocketHttp.request(context, store, "GET", path, null))
}

internal class ConditionalBacklogList<T>(private val parse: (JSONObject) -> List<T>) {
    private data class Snapshot<T>(val etag: String, val items: List<T>)
    @Volatile private var snapshot: Snapshot<T>? = null

    fun read(request: (String?) -> PocketHttp.ConditionalResult): List<T> {
        val previous = snapshot
        val response = request(previous?.etag)
        if (response.notModified) return checkNotNull(previous).items

        val items = parse(checkNotNull(response.body))
        snapshot = if (response.etag.isEmpty()) null else Snapshot(response.etag, items)
        return items
    }
}

internal class BacklogRemoteClient(
    private val appContext: Context,
    private val store: PocketStore,
    private val cache: BacklogCacheStore
) {
    data class MissionsFetchResult(
        val snapshot: BacklogModels.MissionsSnapshot?,
        val fetchedAlerts: List<BacklogModels.SwarmAlertItem>,
        val finalCursor: String?,
        val savedCursor: String,
        val missionsError: Throwable?,
        val missionsPagingError: Throwable?
    )

    data class RemoteFetchBundle(
        val issues: Pair<List<BacklogModels.IssueItem>?, Throwable?>,
        val ideas: Pair<List<BacklogModels.IdeaItem>?, Throwable?>,
        val batches: Pair<List<BacklogModels.BatchTrainItem>?, Throwable?>,
        val missions: MissionsFetchResult,
        val coordinators: ProjectCoordinators,
        val collab: CollabTopicsFetchResult = CollabTopicsFetchResult.Unsupported,
    )

    val collab = CollabRemoteClient(appContext, store)

    private fun fetchMissionsSnapshot(): MissionsFetchResult {
        val savedCursor = cache.currentHub.swarmAlertCursor?.trim().orEmpty()
            .ifBlank { cache.savedCursor() }
        var cursor: String? = if (savedCursor.isNotEmpty() && cache.currentHub.swarmAlerts.isNotEmpty()) {
            savedCursor
        } else {
            null
        }
        var missionsSnapshot: BacklogModels.MissionsSnapshot? = null
        val fetchedAlerts = mutableListOf<BacklogModels.SwarmAlertItem>()
        var latestCursor: String? = cursor
        var missionsError: Throwable? = null
        var missionsPagingError: Throwable? = null
        val maxMissionsPages = 4

        for (page in 0 until maxMissionsPages) {
            val activeCursor = cursor
            val path = if (!activeCursor.isNullOrBlank()) {
                "/api/workbench/missions?include_ended=true&after=${URLEncoder.encode(activeCursor, "UTF-8")}&limit=50"
            } else {
                "/api/workbench/missions?include_ended=true&limit=50"
            }
            val res = try {
                PocketHttp.request(appContext, store, "GET", path, null)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (page == 0) {
                    missionsError = t
                } else {
                    missionsPagingError = t
                }
                break
            }
            val parsed = BacklogModels.parseMissionsResponse(res)
            missionsSnapshot = parsed
            fetchedAlerts.addAll(parsed.alerts)
            val nextCursor = parsed.nextCursor
            if (!nextCursor.isNullOrBlank()) {
                latestCursor = nextCursor
            }
            if (parsed.alerts.size < 50 || nextCursor.isNullOrBlank() || nextCursor == cursor) {
                break
            }
            cursor = nextCursor
        }
        return MissionsFetchResult(
            snapshot = missionsSnapshot,
            fetchedAlerts = fetchedAlerts,
            finalCursor = latestCursor,
            savedCursor = savedCursor,
            missionsError = missionsError,
            missionsPagingError = missionsPagingError
        )
    }

    private val issues = ConditionalBacklogList(BacklogModels::parseIssues)
    private val ideas = ConditionalBacklogList(BacklogModels::parseIdeas)
    private val batches = ConditionalBacklogList(BacklogModels::parseBatches)

    private fun <T> fetchList(path: String, list: ConditionalBacklogList<T>): Pair<List<T>?, Throwable?> =
        try {
            list.read { etag -> PocketHttp.requestWithEtag(appContext, store, path, etag) } to null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            null to t
        }

    suspend fun fetchAll(): RemoteFetchBundle = coroutineScope {
        val issuesDeferred = async(Dispatchers.IO) {
            fetchList("/api/workbench/issues", issues)
        }
        val ideasDeferred = async(Dispatchers.IO) {
            fetchList("/api/workbench/ideas", ideas)
        }
        val batchesDeferred = async(Dispatchers.IO) {
            fetchList("/api/workbench/batches", batches)
        }
        val missionsDeferred = async(Dispatchers.IO) {
            fetchMissionsSnapshot()
        }
        val coordinators = async(Dispatchers.IO) {
            try {
                fetchProjectCoordinators(appContext, store)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ProjectCoordinators.Unavailable
            }
        }
        val collabDeferred = async(Dispatchers.IO) {
            collab.fetchTopics(includeSettled = true)
        }
        RemoteFetchBundle(
            issues = issuesDeferred.await(),
            ideas = ideasDeferred.await(),
            batches = batchesDeferred.await(),
            missions = missionsDeferred.await(),
            coordinators = coordinators.await(),
            collab = collabDeferred.await(),
        )
    }

    fun postIssue(body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "POST", "/api/workbench/issues", body)

    fun patchIssue(id: String, body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "PATCH", "/api/workbench/issues/${URLEncoder.encode(id, "UTF-8")}", body)

    fun postIdea(body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "POST", "/api/workbench/ideas", body)

    fun patchIdea(id: String, body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "PATCH", "/api/workbench/ideas/${URLEncoder.encode(id, "UTF-8")}", body)

    fun promoteIdea(id: String, body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "POST", "/api/workbench/ideas/${URLEncoder.encode(id, "UTF-8")}/promote", body)

    fun settleMission(id: String, body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "POST", "/api/workbench/missions/${URLEncoder.encode(id, "UTF-8")}/settle", body)

    fun haltMission(id: String, body: JSONObject): JSONObject =
        PocketHttp.request(appContext, store, "POST", "/api/workbench/missions/${URLEncoder.encode(id, "UTF-8")}/halt", body)
}
