package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

internal sealed interface CollabTopicsFetchResult {
    data class Supported(val snapshot: CollabTopicsSnapshot) : CollabTopicsFetchResult
    data object Unsupported : CollabTopicsFetchResult
    data class Offline(val error: Throwable) : CollabTopicsFetchResult
}

internal class CollabRemoteClient(
    private val appContext: Context,
    private val store: PocketStore,
) {
    private fun nextOpId(prefix: String): String =
        "mob-collab-$prefix-${UUID.randomUUID().toString().replace("-", "").take(14)}"

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value.trim(), "UTF-8")

    fun fetchTopics(includeSettled: Boolean = false): CollabTopicsFetchResult {
        val path = if (includeSettled) {
            "/api/workbench/collab?include_settled=1"
        } else {
            "/api/workbench/collab"
        }
        return try {
            val body = PocketHttp.request(appContext, store, "GET", path, null)
            CollabTopicsFetchResult.Supported(CollabParser.parseTopicsSnapshot(body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PocketHttp.ApiError) {
            if (e.status == 501 || e.status == 404 || e.code == "WORKBENCH_CAPABILITY_UNSUPPORTED") {
                CollabTopicsFetchResult.Unsupported
            } else {
                CollabTopicsFetchResult.Offline(e)
            }
        } catch (t: Throwable) {
            CollabTopicsFetchResult.Offline(t)
        }
    }

    fun fetchTopicDetail(topicId: String): CollabTopicDetail {
        val body = PocketHttp.request(
            appContext,
            store,
            "GET",
            "/api/workbench/collab/${encodeSegment(topicId)}",
            null,
        )
        return requireNotNull(CollabParser.parseTopicDetail(body)) {
            "Invalid collab topic detail payload for $topicId"
        }
    }

    fun postAction(topicId: String, verb: String, payload: JSONObject): JSONObject {
        if (!payload.has("operation_id")) {
            payload.put("operation_id", nextOpId(verb))
        }
        return PocketHttp.request(
            appContext,
            store,
            "POST",
            "/api/workbench/collab/${encodeSegment(topicId)}/${encodeSegment(verb)}",
            payload,
        )
    }

    fun resolveConflict(
        topicId: String,
        scopeKey: String,
        expectedHeadEntryId: String,
        expectedCandidateIds: List<String>,
        winningEntryId: String?,
        summary: String,
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "resolve",
        payload = buildResolveConflictPayload(
            scopeKey = scopeKey,
            expectedHeadEntryId = expectedHeadEntryId,
            expectedCandidateIds = expectedCandidateIds,
            winningEntryId = winningEntryId,
            summary = summary,
        ),
    )

    fun acceptHandoff(
        topicId: String,
        handoffId: String,
        expectedDeliveryVersion: Int,
        summary: String = "",
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "accept",
        payload = buildAcceptHandoffPayload(handoffId, expectedDeliveryVersion, summary),
    )

    fun rejectHandoff(
        topicId: String,
        handoffId: String,
        expectedDeliveryVersion: Int,
        reason: String,
        nextStep: String,
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "reject",
        payload = buildRejectHandoffPayload(handoffId, expectedDeliveryVersion, reason, nextStep),
    )

    fun setDecision(
        topicId: String,
        scopeKey: String,
        summary: String,
        baseEntryId: String? = null,
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "decisions",
        payload = JSONObject().apply {
            put("scope_key", scopeKey.trim())
            put("summary", summary.trim())
            if (baseEntryId.isNullOrBlank()) {
                put("base_entry_id", JSONObject.NULL)
            } else {
                put("base_entry_id", baseEntryId.trim())
                put("supersedes_entry_id", baseEntryId.trim())
            }
        },
    )

    fun withdrawDecision(
        topicId: String,
        scopeKey: String,
        baseEntryId: String,
        reason: String = "",
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "withdraw",
        payload = buildWithdrawDecisionPayload(scopeKey, baseEntryId, reason),
    )

    companion object {
        internal fun buildResolveConflictPayload(
            scopeKey: String,
            expectedHeadEntryId: String,
            expectedCandidateIds: List<String>,
            winningEntryId: String?,
            summary: String,
        ): JSONObject {
            val cleanHead = expectedHeadEntryId.trim()
            val cleanWin = winningEntryId?.trim()?.ifBlank { null }
            val mode = when {
                cleanWin == null -> "new_summary"
                cleanWin == cleanHead -> "keep_head"
                else -> "pick_candidate"
            }
            return JSONObject().apply {
                put("scope_key", scopeKey.trim())
                put("current_head_id", cleanHead)
                put("candidate_ids", JSONArray(expectedCandidateIds.map { it.trim() }.filter { it.isNotEmpty() }))
                put("resolution_mode", mode)
                if (mode == "pick_candidate") {
                    put("picked_entry_id", cleanWin)
                }
                if (summary.isNotBlank()) {
                    put("summary", summary.trim())
                }
            }
        }

        internal fun buildAcceptHandoffPayload(
            handoffId: String,
            expectedDeliveryVersion: Int,
            summary: String = "",
        ): JSONObject = JSONObject().apply {
            put("handoff_id", handoffId.trim())
            put("expected_delivery_version", expectedDeliveryVersion.coerceAtLeast(1))
            if (summary.isNotBlank()) put("summary", summary.trim())
        }

        internal fun buildRejectHandoffPayload(
            handoffId: String,
            expectedDeliveryVersion: Int,
            reason: String,
            nextStep: String,
        ): JSONObject = JSONObject().apply {
            put("handoff_id", handoffId.trim())
            put("expected_delivery_version", expectedDeliveryVersion.coerceAtLeast(1))
            put("reason", reason.trim())
            put("next_step", nextStep.trim())
        }

        internal fun buildWithdrawDecisionPayload(
            scopeKey: String,
            baseEntryId: String,
            reason: String = "",
        ): JSONObject = JSONObject().apply {
            put("scope_key", scopeKey.trim())
            put("base_entry_id", baseEntryId.trim())
            put("reason", reason.trim().ifBlank { "导演撤回" })
        }
    }

    fun postNote(
        topicId: String,
        summary: String,
    ): JSONObject = postAction(
        topicId = topicId,
        verb = "notes",
        payload = JSONObject().apply {
            put("summary", summary.trim())
        },
    )
}
