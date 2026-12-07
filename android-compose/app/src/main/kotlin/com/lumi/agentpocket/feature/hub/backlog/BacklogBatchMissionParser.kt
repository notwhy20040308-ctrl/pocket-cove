package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogJson.optBoolNullable
import com.lumi.agentpocket.BacklogJson.optIntAny
import com.lumi.agentpocket.BacklogJson.optLongAny
import com.lumi.agentpocket.BacklogJson.optNullableStr
import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogJson.parseStringList
import com.lumi.agentpocket.BacklogModels.BatchTrainItem
import com.lumi.agentpocket.BacklogModels.MissionCounts
import com.lumi.agentpocket.BacklogModels.MissionItem
import com.lumi.agentpocket.BacklogModels.MissionMemberItem
import com.lumi.agentpocket.BacklogModels.MissionSummary
import com.lumi.agentpocket.BacklogModels.MissionsSnapshot
import com.lumi.agentpocket.BacklogSwarmAlerts.parseSwarmAlerts
import com.lumi.agentpocket.BacklogSwarmAlerts.parseSwarmAlertsCursor
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object BacklogBatchMissionParser {
    fun formatCompactTokens(tokens: Long): String {
        if (tokens <= 0L) return ""
        return when {
            tokens >= 1_000_000L -> {
                val m = tokens / 1_000_000.0
                if (tokens >= 10_000_000L) {
                    String.format(Locale.US, "%.0fM", m)
                } else {
                    String.format(Locale.US, "%.1fM", m).replace(".0M", "M")
                }
            }
            tokens >= 10_000L -> "${tokens / 1_000L}k"
            tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0).replace(".0k", "k")
            else -> tokens.toString()
        }
    }

    private fun stateSortRank(state: String): Int = when (state.trim().lowercase(Locale.ROOT)) {
        "attention" -> 0
        "working" -> 1
        "standby" -> 2
        "ended" -> 3
        else -> 4
    }

    fun computeMissionSummary(missions: List<MissionItem>): MissionSummary {
        var working = 0
        var standby = 0
        var attention = 0
        var endedMissions = 0
        var totalTokens = 0L
        for (m in missions) {
            totalTokens += m.totalTokens
            if (m.isEnded) {
                endedMissions++
            } else {
                working += m.counts.working
                standby += m.counts.standby
                attention += m.counts.attention
            }
        }
        return MissionSummary(
            workingMembers = working,
            standbyMembers = standby,
            attentionMembers = attention,
            endedMissions = endedMissions,
            totalTokens = totalTokens
        )
    }

    fun parseMissionMember(m: JSONObject, defaultMissionId: String = ""): MissionMemberItem? {
        val memberId = optStr(m, "member_id", optStr(m, "memberId", optStr(m, "id")))
        if (memberId.isEmpty()) return null
        val missionId = optStr(m, "mission_id", optStr(m, "missionId", defaultMissionId))
        val usage = m.optJSONObject("usage")
        val tech = m.optJSONObject("technical")
        val tokensUsed = if (usage != null && (usage.has("tokens_used") || usage.has("tokensUsed"))) {
            optLongAny(usage, "tokens_used", "tokensUsed", default = 0L)
        } else {
            optLongAny(m, "tokens_used", "tokensUsed", "total_tokens", "totalTokens", default = 0L)
        }
        val maxTokens = if (usage != null && (usage.has("max_tokens") || usage.has("maxTokens"))) {
            optLongAny(usage, "max_tokens", "maxTokens", default = 0L)
        } else {
            optLongAny(m, "max_tokens", "maxTokens", "max_total_tokens", "maxTotalTokens", default = 0L)
        }
        val callsTotal = if (usage != null && (usage.has("calls_total") || usage.has("callsTotal"))) {
            optIntAny(usage, "calls_total", "callsTotal", default = 0)
        } else {
            optIntAny(m, "calls_total", "callsTotal", default = 0)
        }
        val model = usage?.let { optStr(it, "model") }.orEmpty().ifBlank { optStr(m, "model") }
        val thinking = usage?.let { optStr(it, "thinking") }.orEmpty().ifBlank { optStr(m, "thinking") }
        val writeScopeArr = tech?.optJSONArray("write_scope")
            ?: tech?.optJSONArray("writeScope")
            ?: m.optJSONArray("write_scope")
            ?: m.optJSONArray("writeScope")

        return MissionMemberItem(
            memberId = memberId,
            missionId = missionId,
            title = optStr(m, "title").ifBlank { memberId },
            role = optStr(m, "role", "worker").lowercase(Locale.ROOT),
            origin = optStr(m, "origin", "agentbus").lowercase(Locale.ROOT),
            platform = optStr(m, "platform", optStr(m, "agent_platform", optStr(m, "agentPlatform"))),
            sessionKey = optStr(m, "session_key", optStr(m, "sessionKey")),
            state = optStr(m, "state", "standby").lowercase(Locale.ROOT),
            stateReason = optStr(m, "state_reason", optStr(m, "stateReason")).lowercase(Locale.ROOT),
            outcome = optStr(m, "outcome", "pending").lowercase(Locale.ROOT),
            headline = optNullableStr(m, "headline"),
            artifactRef = optNullableStr(m, "artifact_ref") ?: optNullableStr(m, "artifactRef"),
            tokensUsed = tokensUsed,
            maxTokens = maxTokens,
            callsTotal = callsTotal,
            model = model,
            thinking = thinking,
            actions = parseStringList(m.optJSONArray("actions")),
            leaseId = tech?.let { optStr(it, "lease_id", optStr(it, "leaseId")) }.orEmpty()
                .ifBlank { optStr(m, "lease_id", optStr(m, "leaseId")) },
            changeId = tech?.let { optStr(it, "change_id", optStr(it, "changeId")) }.orEmpty()
                .ifBlank { optStr(m, "change_id", optStr(m, "changeId")) },
            leaseStatus = tech?.let { optStr(it, "lease_status", optStr(it, "leaseStatus")) }.orEmpty()
                .ifBlank { optStr(m, "lease_status", optStr(m, "leaseStatus")) },
            sessionStatus = tech?.let { optStr(it, "session_status", optStr(it, "sessionStatus")) }.orEmpty()
                .ifBlank { optStr(m, "session_status", optStr(m, "sessionStatus")) },
            branch = tech?.let { optStr(it, "branch") }.orEmpty().ifBlank { optStr(m, "branch") },
            worktreePath = tech?.let { optStr(it, "worktree_path", optStr(it, "worktreePath")) }.orEmpty()
                .ifBlank { optStr(m, "worktree_path", optStr(m, "worktreePath")) },
            writeScope = parseStringList(writeScopeArr)
        )
    }

    fun parseMissionItem(o: JSONObject): MissionItem? {
        val missionId = optStr(o, "mission_id", optStr(o, "missionId", optStr(o, "id")))
        if (missionId.isEmpty()) return null
        val membersArr = o.optJSONArray("members")
        val members = buildList {
            if (membersArr != null) {
                for (i in 0 until membersArr.length()) {
                    membersArr.optJSONObject(i)?.let { parseMissionMember(it, missionId)?.let(::add) }
                }
            }
        }
        val countsObj = o.optJSONObject("counts")
        val counts = if (countsObj != null) {
            MissionCounts(
                total = optIntAny(countsObj, "total", default = members.size),
                working = optIntAny(countsObj, "working", default = members.count { it.state == "working" }),
                standby = optIntAny(countsObj, "standby", default = members.count { it.state == "standby" }),
                attention = optIntAny(countsObj, "attention", default = members.count { it.state == "attention" }),
                ended = optIntAny(countsObj, "ended", default = members.count { it.state == "ended" })
            )
        } else {
            MissionCounts(
                total = members.size,
                working = members.count { it.state == "working" },
                standby = members.count { it.state == "standby" },
                attention = members.count { it.state == "attention" },
                ended = members.count { it.state == "ended" }
            )
        }
        val derivedEligible = members.count { it.state == "standby" && it.hasAction("settle") }
        val eligibleSettleCount = optIntAny(o, "eligible_settle_count", "eligibleSettleCount", default = derivedEligible)
        val canSettleAll = optBoolNullable(o, "can_settle_all", "canSettleAll")
            ?: (counts.working == 0 && counts.attention == 0 && eligibleSettleCount > 0 && eligibleSettleCount == counts.standby)
        val rawState = optStr(o, "state").lowercase(Locale.ROOT)
        val state = rawState.ifBlank {
            when {
                counts.attention > 0 -> "attention"
                counts.working > 0 -> "working"
                counts.standby > 0 -> "standby"
                else -> "ended"
            }
        }
        val totalTokens = optLongAny(o, "total_tokens", "totalTokens", default = members.sumOf { it.tokensUsed })
        val totalCalls = optIntAny(o, "total_calls", "totalCalls", default = members.sumOf { it.callsTotal })
        return MissionItem(
            missionId = missionId,
            title = optStr(o, "title").ifBlank { missionId },
            project = optStr(o, "project"),
            coordinatorSessionKey = optNullableStr(o, "coordinator_session_key") ?: optNullableStr(o, "coordinatorSessionKey"),
            state = state,
            counts = counts,
            totalTokens = totalTokens,
            totalCalls = totalCalls,
            canSettleAll = canSettleAll,
            eligibleSettleCount = eligibleSettleCount,
            updatedAt = optStr(o, "updated_at", optStr(o, "updatedAt")),
            members = members
        )
    }

    fun parseMissionsResponse(root: JSONObject): MissionsSnapshot {
        val arr = root.optJSONArray("missions")
        val missions = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { parseMissionItem(it)?.let(::add) }
                }
            }
        }.sortedWith(
            compareBy<MissionItem> { it.isEnded }
                .thenBy { stateSortRank(it.state) }
                .thenByDescending { it.updatedAt }
        )
        val computed = computeMissionSummary(missions)
        val sumObj = root.optJSONObject("summary")
        val summary = if (sumObj != null) {
            MissionSummary(
                workingMembers = optIntAny(sumObj, "working_members", "workingMembers", default = computed.workingMembers),
                standbyMembers = optIntAny(sumObj, "standby_members", "standbyMembers", default = computed.standbyMembers),
                attentionMembers = optIntAny(sumObj, "attention_members", "attentionMembers", default = computed.attentionMembers),
                endedMissions = optIntAny(sumObj, "ended_missions", "endedMissions", default = computed.endedMissions),
                totalTokens = optLongAny(sumObj, "total_tokens", "totalTokens", default = computed.totalTokens)
            )
        } else {
            computed
        }
        val alerts = parseSwarmAlerts(root)
        val nextCursor = parseSwarmAlertsCursor(root)
        return MissionsSnapshot(
            summary = summary,
            missions = missions,
            alerts = alerts,
            nextCursor = nextCursor
        )
    }

    fun missionToJson(item: MissionItem): JSONObject = JSONObject().apply {
        put("mission_id", item.missionId)
        put("title", item.title)
        put("project", item.project)
        if (!item.coordinatorSessionKey.isNullOrBlank()) put("coordinator_session_key", item.coordinatorSessionKey)
        put("state", item.state)
        put("counts", JSONObject().apply {
            put("total", item.counts.total)
            put("working", item.counts.working)
            put("standby", item.counts.standby)
            put("attention", item.counts.attention)
            put("ended", item.counts.ended)
        })
        put("total_tokens", item.totalTokens)
        put("total_calls", item.totalCalls)
        put("can_settle_all", item.canSettleAll)
        put("eligible_settle_count", item.eligibleSettleCount)
        put("updated_at", item.updatedAt)
        put("members", JSONArray().apply {
            item.members.forEach { m ->
                put(JSONObject().apply {
                    put("member_id", m.memberId)
                    put("mission_id", m.missionId)
                    put("title", m.title)
                    put("role", m.role)
                    put("origin", m.origin)
                    put("platform", m.platform)
                    put("session_key", m.sessionKey)
                    put("state", m.state)
                    put("state_reason", m.stateReason)
                    put("outcome", m.outcome)
                    put("headline", m.headline ?: JSONObject.NULL)
                    if (!m.artifactRef.isNullOrBlank()) put("artifact_ref", m.artifactRef)
                    put("usage", JSONObject().apply {
                        put("tokens_used", m.tokensUsed)
                        put("max_tokens", m.maxTokens)
                        put("calls_total", m.callsTotal)
                        put("model", m.model)
                        put("thinking", m.thinking)
                    })
                    put("actions", JSONArray(m.actions))
                    put("technical", JSONObject().apply {
                        put("lease_id", m.leaseId)
                        put("change_id", m.changeId)
                        put("lease_status", m.leaseStatus)
                        put("session_status", m.sessionStatus)
                        put("branch", m.branch)
                        put("worktree_path", m.worktreePath)
                        put("write_scope", JSONArray(m.writeScope))
                    })
                })
            }
        })
    }

    fun missionSummaryToJson(summary: MissionSummary): JSONObject = JSONObject().apply {
        put("working_members", summary.workingMembers)
        put("standby_members", summary.standbyMembers)
        put("attention_members", summary.attentionMembers)
        put("ended_missions", summary.endedMissions)
        put("total_tokens", summary.totalTokens)
    }

    fun parseBatch(obj: JSONObject): BatchTrainItem? {
        val id = optStr(obj, "id")
        val title = optStr(obj, "title")
        if (id.isEmpty()) return null
        val idsArr = obj.optJSONArray("issue_ids") ?: obj.optJSONArray("issueIds")
        val ids = buildList {
            if (idsArr != null) {
                for (i in 0 until idsArr.length()) {
                    val v = idsArr.optString(i, "").trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
        val l1Obj = obj.optJSONObject("l1_checks") ?: obj.optJSONObject("l1Checks")
        var l1Passed = 0
        if (l1Obj != null) {
            val keys = l1Obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (l1Obj.optJSONObject(k)?.optBoolean("passed", false) == true) l1Passed++
            }
        } else {
            l1Passed = obj.optInt("l1PassedCount", 0)
        }
        val l2Obj = obj.optJSONObject("l2_gate") ?: obj.optJSONObject("l2Gate")
        val l3Obj = obj.optJSONObject("l3_smoke") ?: obj.optJSONObject("l3Smoke")
        return BatchTrainItem(
            id = id,
            project = optStr(obj, "project", "agent-pocket"),
            title = title.ifBlank { id },
            status = optStr(obj, "status", "collecting").lowercase(Locale.ROOT),
            issueIds = ids,
            l1PassedCount = l1Passed,
            l2Status = l2Obj?.let { optStr(it, "status", "pending") }
                ?: optStr(obj, "l2_status", optStr(obj, "l2Status", "pending")),
            l2ReviewVerdict = l2Obj?.let { optNullableStr(it, "review_verdict") ?: optNullableStr(it, "reviewVerdict") }
                ?: optNullableStr(obj, "l2_review_verdict")
                ?: optNullableStr(obj, "l2ReviewVerdict"),
            l3Status = l3Obj?.let { optStr(it, "status", "pending") }
                ?: optStr(obj, "l3_status", optStr(obj, "l3Status", "pending")),
            l3ReleaseVersion = l3Obj?.let { optNullableStr(it, "release_version") ?: optNullableStr(it, "releaseVersion") }
                ?: optNullableStr(obj, "l3_release_version")
                ?: optNullableStr(obj, "l3ReleaseVersion"),
            updatedAt = optStr(obj, "updated_at", optStr(obj, "updatedAt"))
        )
    }

    fun batchToJson(item: BatchTrainItem): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("project", item.project)
        put("title", item.title)
        put("status", item.status)
        put("issue_ids", JSONArray(item.issueIds))
        put("l1PassedCount", item.l1PassedCount)
        put("l2Status", item.l2Status)
        put("l2_status", item.l2Status)
        if (!item.l2ReviewVerdict.isNullOrBlank()) put("l2_review_verdict", item.l2ReviewVerdict)
        put("l3Status", item.l3Status)
        put("l3_status", item.l3Status)
        if (!item.l3ReleaseVersion.isNullOrBlank()) put("l3_release_version", item.l3ReleaseVersion)
        put("updated_at", item.updatedAt)
    }

    fun parseBatches(root: JSONObject): List<BatchTrainItem> {
        val arr = root.optJSONArray("items") ?: root.optJSONArray("batches") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { parseBatch(it)?.let(::add) }
            }
        }
    }

    private fun memberStatePriority(state: String): Int = when (state.trim().lowercase(Locale.ROOT)) {
        "attention" -> 0
        "working" -> 1
        "standby" -> 2
        else -> 3
    }

    /**
     * Sorts mission members so attention/working/standby workers always surface above ended archives
     * (preserving relative order within each state bucket).
     */
    fun prioritizeMissionMembers(members: List<MissionMemberItem>): List<MissionMemberItem> {
        if (members.size <= 1) return members
        return members.sortedBy { memberStatePriority(it.state) }
    }

    /** Filters large swarms while keeping members who need attention first. */
    fun filterMissionMembers(
        members: List<MissionMemberItem>,
        stateFilter: String = "all",
        query: String = ""
    ): List<MissionMemberItem> {
        val normFilter = stateFilter.trim().lowercase(Locale.ROOT)
        val normQuery = query.trim().lowercase(Locale.ROOT)
        return prioritizeMissionMembers(members).filter { m ->
            val stOk = normFilter.isEmpty() || normFilter == "all" || m.state.trim().equals(normFilter, ignoreCase = true)
            if (!stOk) return@filter false
            if (normQuery.isEmpty()) return@filter true
            m.title.lowercase(Locale.ROOT).contains(normQuery) ||
                m.headline.orEmpty().lowercase(Locale.ROOT).contains(normQuery) ||
                m.role.lowercase(Locale.ROOT).contains(normQuery) ||
                m.changeId.lowercase(Locale.ROOT).contains(normQuery) ||
                m.branch.lowercase(Locale.ROOT).contains(normQuery) ||
                m.memberId.lowercase(Locale.ROOT).contains(normQuery)
        }
    }

    fun statusLabel(status: String): String = when (status.trim().lowercase(Locale.ROOT)) {
        "collecting" -> "攒批收集中"
        "developing" -> "批次开发中"
        "frozen" -> "已冻结待全测"
        "verifying" -> "L2 全量回归中"
        "released" -> "已发版闭环"
        "failed" -> "回归打回"
        else -> status
    }

    fun l2Label(l2Status: String): String = when (l2Status.trim().lowercase(Locale.ROOT)) {
        "passed" -> "L2 全测通过"
        "running" -> "L2 全测中"
        "failed" -> "L2 发现回归"
        else -> "L2 待冻结触发"
    }

    fun stateLabel(state: String): String = when (state.trim().lowercase(Locale.ROOT)) {
        "working" -> "工作中"
        "standby" -> "待命"
        "attention" -> "需介入"
        "ended" -> "已结束"
        else -> state
    }

    fun stateReasonLabel(stateReason: String): String = when (stateReason.trim().lowercase(Locale.ROOT)) {
        "pending_approval" -> "待审批"
        "stop_pending" -> "待停确认"
        "spawn_uncertain", "uncertain" -> "派工待核对"
        "merge_conflict" -> "合入冲突"
        "budget_exceeded" -> "预算超限"
        "session_lost" -> "会话失联"
        "stalled" -> "进度停滞"
        "delivery_uncertain" -> "投递待核对"
        "task_blocked" -> "任务阻塞"
        "paused" -> "已暂停"
        "execution_error" -> "执行异常"
        "background_waiting" -> "后台待唤醒"
        "queued_input" -> "指令排队中"
        "starting_unobserved" -> "启动中"
        "provisioning" -> "准备中"
        "landing" -> "合入中"
        "running" -> "运行中"
        "awaiting_settle", "awaiting_review" -> "可结项"
        "awaiting_acceptance" -> "待验收"
        "idle_ready" -> "已停待命"
        "landed" -> "已合入"
        "completed" -> "已完成"
        "aborted" -> "已中止"
        "archived" -> "已归档"
        else -> stateReason
    }

    fun roleLabel(role: String): String = when (role.trim().lowercase(Locale.ROOT)) {
        "worker" -> "工蜂"
        "reviewer" -> "独立评审"
        "subagent" -> "子代理"
        else -> role.ifBlank { "成员" }
    }

    fun originLabel(origin: String): String = when (origin.trim().lowercase(Locale.ROOT)) {
        "native_subagent" -> "原生子代理"
        "agentbus" -> "跨平台"
        "manual" -> "手动"
        else -> origin.ifBlank { "未知" }
    }

    fun l2VerdictLabel(l2ReviewVerdict: String?): String {
        val raw = l2ReviewVerdict?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return when (raw.lowercase(Locale.ROOT)) {
            "approved", "pass", "passed" -> "复审通过"
            "rejected", "failed", "changes_requested" -> "复审打回"
            "pending", "in_review", "reviewing" -> "待复审"
            else -> "复审：$raw"
        }
    }

    fun l3Label(l3Status: String, l3ReleaseVersion: String?): String {
        val ver = l3ReleaseVersion?.trim().orEmpty()
        return when (l3Status.trim().lowercase(Locale.ROOT)) {
            "released", "passed" -> if (ver.isNotEmpty()) "L3 已发布 $ver" else "L3 冒烟通过"
            "running" -> "L3 冒烟中"
            "failed" -> if (ver.isNotEmpty()) "L3 失败 ($ver)" else "L3 冒烟失败"
            else -> if (ver.isNotEmpty()) "L3 待放行 ($ver)" else "L3 待放行"
        }
    }

    fun hasCodeWorkerToSettle(members: List<MissionMemberItem>, targetMemberIds: List<String>?): Boolean {
        val targets = if (targetMemberIds.isNullOrEmpty()) {
            val eligible = members.filter { it.state.equals("standby", ignoreCase = true) && it.hasAction("settle") }
            eligible.ifEmpty { members.filter { !it.state.equals("ended", ignoreCase = true) } }
        } else {
            val idSet = targetMemberIds.toSet()
            members.filter { it.memberId in idSet }
        }
        return targets.any { it.isCodeWorker() }
    }
}
