package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class BacklogMissionCommands(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val cache: BacklogCacheStore,
    private val remote: BacklogRemoteClient,
    private val showToast: (String) -> Unit,
    private val refresh: () -> Unit
) {
    val missionsEpoch = AtomicLong(0L)
    private val inFlightMissionOps = ConcurrentHashMap.newKeySet<String>()

    private fun applyMissionUpdate(
        updatedMission: BacklogModels.MissionItem,
        receiptItems: List<BacklogModels.MissionActionItemResult>? = null,
        clearReceipt: Boolean = false
    ) {
        missionsEpoch.incrementAndGet()
        val nowMs = System.currentTimeMillis()
        cache.updateHub(persist = true) { prev ->
            val current = prev.effectiveMissions()
            val exists = current.any { it.missionId == updatedMission.missionId }
            val nextMissions = if (exists) {
                current.map { if (it.missionId == updatedMission.missionId) updatedMission else it }
            } else {
                listOf(updatedMission) + current
            }
            val nextReceipts = when {
                receiptItems != null -> prev.lastMissionReceipts + (updatedMission.missionId to receiptItems)
                clearReceipt -> prev.lastMissionReceipts - updatedMission.missionId
                else -> prev.lastMissionReceipts
            }
            prev.copy(
                missions = nextMissions,
                missionSummary = BacklogModels.computeMissionSummary(nextMissions),
                lastMissionReceipts = nextReceipts,
                sectionErrors = prev.sectionErrors - BacklogModels.SECTION_MISSIONS,
                sectionSyncedMs = prev.sectionSyncedMs + (BacklogModels.SECTION_MISSIONS to nowMs),
                remoteAvailable = true
            )
        }
    }

    fun settleMission(
        missionId: String,
        memberIds: List<String>? = null,
        archiveSession: Boolean = false
    ) {
        val cleanMissionId = missionId.trim()
        if (cleanMissionId.isEmpty()) return
        val opKey = "settle:$cleanMissionId:${memberIds?.sorted()?.joinToString(",").orEmpty()}"
        if (!inFlightMissionOps.add(opKey)) return

        scope.launch(Dispatchers.IO) {
            try {
                val body = JSONObject().apply {
                    put("operation_id", "mob-settle-${UUID.randomUUID().toString().replace("-", "").take(16)}")
                    if (!memberIds.isNullOrEmpty()) put("member_ids", JSONArray(memberIds))
                    put("archive_session", archiveSession)
                    put("source_ref", "android-project-hub")
                }
                val result = runCatching {
                    remote.settleMission(cleanMissionId, body)
                }
                val res = result.getOrNull()
                if (res != null) {
                    val receipt = BacklogModels.parseMissionSettleReceipt(res)
                    val knownMission = receipt.mission
                        ?: cache.currentHub.missions.firstOrNull { it.missionId == cleanMissionId }
                    val memberTitles = knownMission?.members?.associate { it.memberId to it.title }.orEmpty()
                    val enrichedFailedItems = receipt.failedItems.map { item ->
                        if (item.title.isBlank() && item.memberId.isNotBlank()) {
                            item.copy(title = memberTitles[item.memberId].orEmpty())
                        } else {
                            item
                        }
                    }
                    val hasFailure = receipt.partial || receipt.status == "partial" || receipt.status == "failed"
                    val failureReceipts = if (hasFailure) {
                        enrichedFailedItems.ifEmpty {
                            listOf(
                                BacklogModels.MissionActionItemResult(
                                    memberId = "",
                                    title = appContext.localizedString(R.string.hub_mission_settle_incomplete_title),
                                    status = "failed",
                                    message = receipt.failedSummary.ifBlank { appContext.localizedString(R.string.hub_mission_settle_precheck_failed) }
                                )
                            )
                        }
                    } else {
                        null
                    }
                    if (receipt.mission != null) {
                        applyMissionUpdate(
                            updatedMission = receipt.mission,
                            receiptItems = failureReceipts,
                            clearReceipt = !hasFailure
                        )
                    } else {
                        missionsEpoch.incrementAndGet()
                        cache.updateHub(persist = false) { prev ->
                            val nextReceipts = if (failureReceipts != null) {
                                prev.lastMissionReceipts + (cleanMissionId to failureReceipts)
                            } else {
                                prev.lastMissionReceipts - cleanMissionId
                            }
                            prev.copy(lastMissionReceipts = nextReceipts)
                        }
                    }
                    val msg = when {
                        receipt.status == "already_settled" -> appContext.localizedString(R.string.hub_mission_already_settled)
                        receipt.partial || receipt.status == "partial" -> {
                            val detail = receipt.failedSummary.ifBlank { appContext.localizedString(R.string.hub_mission_some_attention) }
                            appContext.localizedString(R.string.hub_mission_partial_settled, receipt.settledCount, receipt.failedCount, detail)
                        }
                        receipt.status == "failed" -> {
                            val detail = receipt.failedSummary.ifBlank { appContext.localizedString(R.string.hub_mission_settle_precheck_failed) }
                            if (receipt.failedCount > 0) {
                                appContext.localizedString(R.string.hub_mission_settle_failed_count, receipt.failedCount, detail)
                            } else {
                                appContext.localizedString(R.string.hub_mission_settle_failed_detail, detail)
                            }
                        }
                        else -> {
                            if (receipt.settledCount > 0) {
                                appContext.localizedString(R.string.hub_mission_settled_count, receipt.settledCount)
                            } else {
                                appContext.localizedString(R.string.hub_mission_settle_confirmed)
                            }
                        }
                    }
                    showToast(msg)
                    refresh()
                } else {
                    val err = result.exceptionOrNull()
                    showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    if (err is PocketHttp.ApiError && err.status == 409) {
                        refresh()
                    }
                }
            } finally {
                inFlightMissionOps.remove(opKey)
            }
        }
    }

    fun haltMission(
        missionId: String,
        memberIds: List<String>,
        mode: String = "pause",
        reason: String = "手机端操作急停"
    ) {
        val cleanMissionId = missionId.trim()
        val cleanMemberIds = memberIds.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanMissionId.isEmpty() || cleanMemberIds.isEmpty()) return
        val opKey = "halt:$cleanMissionId:${cleanMemberIds.sorted().joinToString(",")}"
        if (!inFlightMissionOps.add(opKey)) return

        scope.launch(Dispatchers.IO) {
            try {
                // Strictly NEVER send force=true from mobile (Carbon M-06)
                val body = JSONObject().apply {
                    put("operation_id", "mob-halt-${UUID.randomUUID().toString().replace("-", "").take(16)}")
                    put("member_ids", JSONArray(cleanMemberIds))
                    put("mode", mode)
                    put("reason", reason)
                    put("source_ref", "android-project-hub")
                }
                val result = runCatching {
                    remote.haltMission(cleanMissionId, body)
                }
                val res = result.getOrNull()
                if (res != null) {
                    val receipt = BacklogModels.parseMissionHaltReceipt(res)
                    if (receipt.mission != null) {
                        applyMissionUpdate(receipt.mission)
                    } else if (!receipt.stopConfirmed) {
                        missionsEpoch.incrementAndGet()
                        val nowMs = System.currentTimeMillis()
                        cache.updateHub(persist = true) { prev ->
                            val (nextMissions, nextSummary) = BacklogModels.applyLocalHaltStopPending(
                                missions = prev.effectiveMissions(),
                                missionId = cleanMissionId,
                                memberIds = cleanMemberIds,
                                detail = receipt.detail
                            )
                            prev.copy(
                                missions = nextMissions,
                                missionSummary = nextSummary,
                                sectionErrors = prev.sectionErrors - BacklogModels.SECTION_MISSIONS,
                                sectionSyncedMs = prev.sectionSyncedMs + (BacklogModels.SECTION_MISSIONS to nowMs),
                                remoteAvailable = true
                            )
                        }
                    } else {
                        missionsEpoch.incrementAndGet()
                    }
                    if (!receipt.stopConfirmed) {
                        val hint = listOf(receipt.effective, receipt.detail)
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(" / ")
                            .ifBlank { appContext.localizedString(R.string.hub_mission_halt_no_receipt) }
                        showToast(appContext.localizedString(R.string.hub_mission_halt_locked_unconfirmed, hint))
                    } else {
                        showToast(appContext.localizedString(R.string.hub_mission_halted_locked))
                    }
                    refresh()
                } else {
                    val err = result.exceptionOrNull()
                    showToast(PocketErrorHumanizer.format(err, scene = "workbench", context = appContext))
                    refresh()
                }
            } finally {
                inFlightMissionOps.remove(opKey)
            }
        }
    }
}
