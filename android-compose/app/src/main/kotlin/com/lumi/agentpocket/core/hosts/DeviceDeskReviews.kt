package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class ReviewStatus { UNKNOWN, CURRENT, PARTIAL, CACHED, UNAVAILABLE, NOT_CONFIGURED }

internal data class DeskReviewList(
    val count: Int? = null,
    val preview: String? = null,
    val status: ReviewStatus = ReviewStatus.UNKNOWN,
    val etag: String? = null,
) {
    fun onFailure(configured: Boolean = true): DeskReviewList = when {
        !configured -> DeskReviewList(status = ReviewStatus.NOT_CONFIGURED)
        count != null -> copy(status = ReviewStatus.CACHED)
        else -> DeskReviewList(status = ReviewStatus.UNAVAILABLE)
    }

    fun onResponse(body: JSONObject, tag: String?): DeskReviewList {
        val items = body.optJSONArray("items")
        if (!body.optBoolean("ok") || items == null) return onFailure()
        val partial = body.optBoolean("partial") || body.optBoolean("hasMore") ||
            body.optInt("total", items.length()) > items.length()
        return parse(items, partial, tag)
    }

    private fun parse(items: JSONArray, partial: Boolean, tag: String?): DeskReviewList {
        var incomplete = partial
        var first: String? = null
        val ids = hashSetOf<String>()
        for (i in 0 until items.length()) {
            val row = items.optJSONObject(i)
            val id = row?.optString("id").orEmpty().trim()
            if (row == null || id.isBlank() || row.isNull("id") || row.isNull("status") ||
                row.optString("status").isBlank()
            ) {
                incomplete = true
                continue
            }
            if (!row.optString("status").trim().equals(BacklogModels.PENDING_ACCEPTANCE, true)) continue
            ids.add(id)
            if (first == null) first = "$id " + row.optString("title").trim().take(64)
        }
        if (incomplete && ids.isEmpty()) return onFailure()
        return DeskReviewList(
            ids.size, first,
            if (incomplete) ReviewStatus.PARTIAL else ReviewStatus.CURRENT,
            tag?.takeIf { !incomplete && it.isNotBlank() },
        )
    }

    companion object {
        fun fromHub(items: JSONArray?): DeskReviewList {
            if (items == null) return DeskReviewList()
            val cached = DeskReviewList().parse(items, false, null)
            return if ((cached.count ?: 0) > 0) cached.copy(status = ReviewStatus.CACHED) else DeskReviewList()
        }
    }
}

internal data class DeskReviews(
    val issues: DeskReviewList = DeskReviewList(),
    val ideas: DeskReviewList = DeskReviewList(),
) {
    companion object {
        fun fromHub(store: PocketStore): DeskReviews {
            val root = runCatching { JSONObject(store.get("project_hub_cache_v1", "")) }.getOrNull()
            return DeskReviews(
                DeskReviewList.fromHub(root?.optJSONArray("issues")),
                DeskReviewList.fromHub(root?.optJSONArray("ideas")),
            )
        }
    }
}

internal suspend fun readDeskReviews(
    context: Context,
    host: HostEntry,
    prior: DeskReviews,
): DeskReviews = withContext(Dispatchers.IO) {
    PocketStore(context, host.hostId).use { store ->
        fun read(collection: String, previous: DeskReviewList): DeskReviewList = try {
            val path = "/api/workbench/$collection?status=" + BacklogModels.PENDING_ACCEPTANCE
            val response = PocketHttp.requestWithEtag(context, store, path, previous.etag)
            val gateway = PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
            when {
                gateway.isNotBlank() && !gateway.equals(host.gatewayId, true) -> previous.onFailure()
                response.notModified && previous.etag != null -> previous.copy(status = ReviewStatus.CURRENT)
                else -> previous.onResponse(requireNotNull(response.body), response.etag)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: PocketHttp.ApiError) {
            previous.onFailure(error.status != 501 && error.code != "APM_NOT_CONFIGURED")
        } catch (_: Exception) {
            previous.onFailure()
        }
        DeskReviews(read("issues", prior.issues), read("ideas", prior.ideas))
    }
}
