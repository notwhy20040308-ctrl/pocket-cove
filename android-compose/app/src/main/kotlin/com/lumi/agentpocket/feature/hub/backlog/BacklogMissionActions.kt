package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogBatchMissionParser.computeMissionSummary
import com.lumi.agentpocket.BacklogBatchMissionParser.parseMissionItem
import com.lumi.agentpocket.BacklogJson.optBoolNullable
import com.lumi.agentpocket.BacklogJson.optIntAny
import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogModels.MissionActionItemResult
import com.lumi.agentpocket.BacklogModels.MissionCounts
import com.lumi.agentpocket.BacklogModels.MissionHaltReceipt
import com.lumi.agentpocket.BacklogModels.MissionItem
import com.lumi.agentpocket.BacklogModels.MissionSettleReceipt
import com.lumi.agentpocket.BacklogModels.MissionSummary
import com.lumi.agentpocket.BacklogModels.MissionsSnapshot
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object BacklogMissionActions {
    private fun parseActionItems(arr: JSONArray?, defaultStatus: String): List<MissionActionItemResult> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val memberId = optStr(obj, "member_id", optStr(obj, "memberId", optStr(obj, "id")))
                val title = optStr(obj, "title")
                    .ifBlank { optStr(obj, "label") }
                    .ifBlank { optStr(obj, "member_title", optStr(obj, "memberTitle")) }
                val status = optStr(obj, "status")
                    .ifBlank { optStr(obj, "outcome") }
                    .ifBlank { defaultStatus }
                    .lowercase(Locale.ROOT)
                val code = optStr(obj, "code", optStr(obj, "error_code", optStr(obj, "errorCode")))
                val message = optStr(obj, "message")
                    .ifBlank { optStr(obj, "detail") }
                    .ifBlank { optStr(obj, "reason") }
                    .ifBlank { optStr(obj, "error") }
                if (memberId.isNotBlank() || title.isNotBlank() || code.isNotBlank() || message.isNotBlank()) {
                    add(
                        MissionActionItemResult(
                            memberId = memberId,
                            title = title,
                            status = status,
                            code = code,
                            message = message
                        )
                    )
                }
            }
        }
    }

    fun parseMissionSettleReceipt(res: JSONObject): MissionSettleReceipt {
        val settledArr = res.optJSONArray("settled")
        val failedArr = res.optJSONArray("failed")
        val skippedArr = res.optJSONArray("skipped")
        val settledItems = parseActionItems(settledArr, "settled")
        val failedItems = parseActionItems(failedArr, "failed")
        val skippedItems = parseActionItems(skippedArr, "skipped")
        val settledCount = settledArr?.length() ?: optIntAny(res, "settled_count", "settledCount", default = 0)
        val failedCount = failedArr?.length() ?: optIntAny(res, "failed_count", "failedCount", default = 0)
        val skippedCount = skippedArr?.length() ?: optIntAny(res, "skipped_count", "skippedCount", default = 0)
        val failedDetails = failedItems.mapNotNull { item ->
            item.message
                .ifBlank { item.code }
                .ifBlank { item.memberId }
                .takeIf { it.isNotBlank() }
        }
        val failedSummary = failedDetails.joinToString("；")
            .ifBlank { optStr(res, "failed_summary", optStr(res, "failedSummary", optStr(res, "message"))) }
        val rawStatus = optStr(res, "status").lowercase(Locale.ROOT)
        val partial = optBoolNullable(res, "partial")
            ?: (rawStatus == "partial" || (settledCount > 0 && failedCount > 0))
        val status = when {
            rawStatus.isNotEmpty() -> rawStatus
            partial -> "partial"
            settledCount == 0 && failedCount == 0 && skippedCount > 0 -> "already_settled"
            failedCount > 0 -> "failed"
            else -> "settled"
        }
        val mission = res.optJSONObject("mission")?.let { parseMissionItem(it) }
        return MissionSettleReceipt(
            status = status,
            partial = partial,
            settledCount = settledCount,
            failedCount = failedCount,
            skippedCount = skippedCount,
            failedSummary = failedSummary,
            settledItems = settledItems,
            failedItems = failedItems,
            skippedItems = skippedItems,
            mission = mission
        )
    }

    fun parseMissionHaltReceipt(res: JSONObject): MissionHaltReceipt {
        val ok = res.optBoolean("ok", true)
        val itemsArr = res.optJSONArray("results") ?: res.optJSONArray("halted")
        var firstUnconfirmed: JSONObject? = null
        var anyItemUnconfirmed = false
        var validItemCount = 0
        var explicitConfirmedCount = 0
        if (itemsArr != null) {
            for (i in 0 until itemsArr.length()) {
                val item = itemsArr.optJSONObject(i) ?: continue
                validItemCount++
                val itemConfirmed = optBoolNullable(item, "stop_confirmed", "stopConfirmed")
                val itemReason = optStr(item, "state_reason", optStr(item, "stateReason")).lowercase(Locale.ROOT)
                when {
                    itemConfirmed == false || itemReason == "stop_pending" -> {
                        anyItemUnconfirmed = true
                        if (firstUnconfirmed == null) firstUnconfirmed = item
                    }
                    itemConfirmed == true -> {
                        explicitConfirmedCount++
                    }
                    else -> {
                        // Confirmation field omitted on item: never assume confirmed.
                        anyItemUnconfirmed = true
                        if (firstUnconfirmed == null) firstUnconfirmed = item
                    }
                }
            }
        }
        val rawStateReason = optStr(res, "state_reason", optStr(res, "stateReason")).lowercase(Locale.ROOT)
            .ifBlank { firstUnconfirmed?.let { optStr(it, "state_reason", optStr(it, "stateReason")).lowercase(Locale.ROOT) }.orEmpty() }
        val topStopConfirmed = optBoolNullable(res, "stop_confirmed", "stopConfirmed")
        val stopConfirmed = when {
            !ok || rawStateReason == "stop_pending" -> false
            topStopConfirmed != null -> topStopConfirmed && !anyItemUnconfirmed
            validItemCount > 0 -> !anyItemUnconfirmed && explicitConfirmedCount == validItemCount
            else -> false
        }
        val effective = optStr(res, "effective")
            .ifBlank { firstUnconfirmed?.let { optStr(it, "effective") }.orEmpty() }
        val state = optStr(res, "state").lowercase(Locale.ROOT)
            .ifBlank { firstUnconfirmed?.let { optStr(it, "state").lowercase(Locale.ROOT) }.orEmpty() }
        val detail = optStr(res, "detail")
            .ifBlank { optStr(res, "message") }
            .ifBlank { optStr(res, "error") }
            .ifBlank {
                firstUnconfirmed?.let {
                    optStr(it, "detail").ifBlank { optStr(it, "message") }.ifBlank { optStr(it, "error") }
                }.orEmpty()
            }
        val mission = res.optJSONObject("mission")?.let { parseMissionItem(it) }
        return MissionHaltReceipt(
            ok = ok,
            stopConfirmed = stopConfirmed,
            effective = effective,
            state = state,
            stateReason = rawStateReason,
            detail = detail,
            mission = mission
        )
    }

    /**
     * Guards stale GET /api/workbench/missions responses from overwriting newer local write receipts
     * (e.g. settle/halt applied while the GET was still in flight).
     */
    fun resolveMissionsForRefresh(
        currentMissions: List<MissionItem>,
        currentSummary: MissionSummary?,
        fetchedSnapshot: MissionsSnapshot?,
        refreshEpoch: Long,
        latestEpoch: Long
    ): Pair<List<MissionItem>, MissionSummary?> {
        if (fetchedSnapshot == null || refreshEpoch != latestEpoch) {
            return currentMissions to currentSummary
        }
        return fetchedSnapshot.missions to fetchedSnapshot.summary
    }

    /**
     * Immediate local fallback when halt returns stopConfirmed=false without an embedded mission projection:
     * transitions targeted members to attention/stop_pending and recomputes mission counts & summary.
     */
    fun applyLocalHaltStopPending(
        missions: List<MissionItem>,
        missionId: String,
        memberIds: List<String>,
        detail: String = ""
    ): Pair<List<MissionItem>, MissionSummary> {
        val targetIds = memberIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (missionId.isBlank() || targetIds.isEmpty()) {
            return missions to computeMissionSummary(missions)
        }
        val updatedMissions = missions.map { mission ->
            if (mission.missionId != missionId) return@map mission
            var changed = false
            val updatedMembers = mission.members.map { member ->
                if (member.memberId !in targetIds) return@map member
                changed = true
                val nextActions = member.actions
                    .filterNot { it.equals("halt", ignoreCase = true) || it.equals("settle", ignoreCase = true) }
                    .let { list -> if (list.any { it.equals("retry_halt", ignoreCase = true) }) list else list + "retry_halt" }
                member.copy(
                    state = "attention",
                    stateReason = "stop_pending",
                    headline = member.headline?.takeIf { it.isNotBlank() }
                        ?: detail.ifBlank { "已发急停，等待平台确认停止" },
                    actions = nextActions
                )
            }
            if (!changed) return@map mission
            val nextCounts = MissionCounts(
                total = updatedMembers.size,
                working = updatedMembers.count { it.state.equals("working", ignoreCase = true) },
                standby = updatedMembers.count { it.state.equals("standby", ignoreCase = true) },
                attention = updatedMembers.count { it.state.equals("attention", ignoreCase = true) },
                ended = updatedMembers.count { it.state.equals("ended", ignoreCase = true) }
            )
            val nextState = when {
                nextCounts.attention > 0 -> "attention"
                nextCounts.working > 0 -> "working"
                nextCounts.standby > 0 -> "standby"
                else -> "ended"
            }
            val nextEligible = updatedMembers.count {
                it.state.equals("standby", ignoreCase = true) && it.hasAction("settle")
            }
            val nextCanSettleAll = nextCounts.working == 0 &&
                nextCounts.attention == 0 &&
                nextEligible > 0 &&
                nextEligible == nextCounts.standby
            mission.copy(
                state = nextState,
                counts = nextCounts,
                eligibleSettleCount = nextEligible,
                canSettleAll = nextCanSettleAll,
                members = updatedMembers
            )
        }
        return updatedMissions to computeMissionSummary(updatedMissions)
    }

    fun filterMissions(missions: List<MissionItem>, filter: String): List<MissionItem> = when (filter.trim().lowercase(Locale.ROOT)) {
        "active" -> missions.filter { !it.isEnded }
        "working" -> missions.filter { m ->
            !m.isEnded && (m.counts.working > 0 || m.members.any { it.state.equals("working", ignoreCase = true) })
        }
        "standby" -> missions.filter { m ->
            !m.isEnded && (m.counts.standby > 0 || m.members.any { it.state.equals("standby", ignoreCase = true) })
        }
        "attention" -> missions.filter { m ->
            !m.isEnded && (m.counts.attention > 0 || m.members.any { it.state.equals("attention", ignoreCase = true) })
        }
        "ended" -> missions.filter { it.isEnded }
        else -> missions
    }
}
