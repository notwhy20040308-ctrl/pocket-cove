package com.lumi.agentpocket

import org.json.JSONObject
import java.util.Locale

/**
 * Public Project Hub models and parser entry points. Domain implementations live in workbench/backlog.
 */
object BacklogModels {

    const val SECTION_ISSUES = "issues"
    const val SECTION_IDEAS = "ideas"
    const val SECTION_BATCHES = "batches"
    const val SECTION_MISSIONS = "missions"
    const val SECTION_COLLAB = "collab"
    const val PENDING_ACCEPTANCE = "pending_acceptance"
    const val PENDING_ACCEPTANCE_LABEL = "待验收"

    data class IssueItem(
        val id: String,
        val project: String,
        val title: String,
        val description: String = "",
        val severity: String = "p1", // p0 | p1 | p2
        val module: String = "",
        val status: String = "open", // open | in_batch | fixed_unverified | verified | pending_acceptance | closed | wontfix
        val batchId: String? = null,
        val evidenceRef: String? = null,
        val sourceRef: String? = null,
        val fixedCommit: String? = null,
        val coordinatorSessionId: String? = null,
        val coordinatorLabel: String? = null,
        val assigneeSessionId: String? = null,
        val assigneeLabel: String? = null,
        val dispatchState: String = "", // unassigned | pending_pickup | assigned | in_progress
        val reopenCount: Int = 0,
        val createdAt: String = "",
        val updatedAt: String = "",
        val localPending: Boolean = false,
        val operationId: String? = null,
        val notifyCoordinator: Boolean = false,
        val closedAt: String = "",
        val handoffSessionId: String? = null,
        val displayId: String = "",
        val legacyId: String = "",
        val keyPrefix: String = "",
        val issueNumber: Long? = null
    ) {
        fun displayKey(): String = displayId.ifBlank { id }

        fun effectiveKeyPrefix(): String = keyPrefix.ifBlank {
            val k = displayKey().trim()
            val dash = k.indexOf('-')
            if (dash > 0) k.substring(0, dash).uppercase(Locale.ROOT) else ""
        }

        fun effectiveIssueNumber(): Long? = issueNumber ?: BacklogIssueParser.extractIssueNumber(displayKey())

        fun severityRank(): Int = BacklogIssueParser.severityRank(severity)

        fun severityLabel(): String = BacklogIssueParser.severityLabel(severity)

        fun shortSeverityLabel(): String = BacklogIssueParser.shortSeverityLabel(severity)

        fun statusLabel(): String = BacklogIssueParser.statusLabel(status)

        fun isPendingAcceptance(): Boolean = status.trim().equals(PENDING_ACCEPTANCE, ignoreCase = true)

        fun isActiveWork(): Boolean = status.trim().lowercase(Locale.ROOT) !in setOf("closed", "wontfix")

        fun effectiveDispatchState(): String = BacklogIssueParser.effectiveDispatchState(this)

        fun dispatchBadgeLabel(): String = when (effectiveDispatchState()) {
            "unassigned" -> "未分配 · 待接取"
            "pending_pickup" -> "已派单 · 待接取"
            "in_progress" -> "处理中"
            "assigned" -> "已分配"
            else -> ""
        }

        fun attachmentIds(): List<String> = parseAttachmentIds(
            listOfNotNull(evidenceRef, description.takeIf { it.isNotBlank() }).joinToString("\n")
        )

        fun attachmentRefs(): List<ParsedAttachmentRef> = parseAttachmentRefsFromText(
            listOfNotNull(description.takeIf { it.isNotBlank() }, evidenceRef).joinToString("\n")
        )
    }

    data class ResolvedAssignee(
        val displayName: String,
        val sessionId: String?,
        val isWorking: Boolean
    )

    fun issueStageStep(issue: IssueItem): Pair<Int, String> = BacklogIssueParser.issueStageStep(issue)

    fun resolveIssueAssignee(
        issue: IssueItem,
        sessions: List<PocketModels.SessionItem>
    ): ResolvedAssignee? =
        BacklogIssueParser.resolveIssueAssignee(issue, sessions)

    fun shortSessionTag(sessionId: String?): String = BacklogIssueParser.shortSessionTag(sessionId)

    data class ParsedAttachmentRef(
        val serverId: String,
        val name: String,
        val isImage: Boolean
    )

    fun isImageFileName(name: String): Boolean = BacklogIssueParser.isImageFileName(name)

    fun guessMimeTypeFromName(name: String, isImage: Boolean = isImageFileName(name)): String =
        BacklogIssueParser.guessMimeTypeFromName(name, isImage)

    fun parseAttachmentIds(evidenceRef: String?): List<String> = BacklogIssueParser.parseAttachmentIds(evidenceRef)

    fun parseAttachmentRefsFromText(text: String?): List<ParsedAttachmentRef> =
        BacklogIssueParser.parseAttachmentRefsFromText(text)

    fun stripAttachmentSection(text: String?): String = BacklogIssueParser.stripAttachmentSection(text)

    fun cleanIdeaPreviewSummary(cleanNotes: String, attachmentCount: Int = 0): String =
        BacklogIdeaParser.cleanIdeaPreviewSummary(cleanNotes, attachmentCount)

    fun appendAttachmentsToText(body: String, attachments: List<IssueDraftAttachment>): String =
        BacklogIssueParser.appendAttachmentsToText(body, attachments)

    data class IdeaItem(
        val id: String,
        val project: String,
        val title: String,
        val notes: String = "",
        val tags: List<String> = emptyList(),
        val status: String = "inbox", // inbox | exploring | planned | pending_acceptance | shipped | parked
        val promotedTo: String? = null,
        val sourceRef: String? = null,
        val createdAt: String = "",
        val updatedAt: String = "",
        val localPending: Boolean = false,
        val operationId: String? = null,
        val originalText: String? = null,
        val handoffSessionId: String? = null
    ) {
        fun statusLabel(): String = BacklogIdeaParser.statusLabel(status)

        fun isPendingAcceptance(): Boolean = status.trim().equals(PENDING_ACCEPTANCE, ignoreCase = true)

        fun isActiveIdea(): Boolean = status.trim().lowercase(Locale.ROOT) !in setOf("shipped", "parked")

        fun attachmentRefs(): List<ParsedAttachmentRef> = parseAttachmentRefsFromText(notes)

        fun attachmentIds(): List<String> = parseAttachmentIds(notes)

        fun cleanNotes(): String = stripAttachmentSection(notes)
    }

    enum class IdeaStage(val label: String) {
        Pending("待定"), Advancing("推进中"), Delivered("已落地")
    }

    fun ideaSimpleStage(idea: IdeaItem): IdeaStage? = BacklogIdeaParser.ideaSimpleStage(idea)

    @JvmOverloads
    fun hubIssues(
        issues: List<IssueItem>,
        filter: String,
        sortMode: HubIssueSortMode = HubIssueSortMode.RECENT
    ): List<IssueItem> =
        BacklogHubProjections.hubIssues(issues, filter, sortMode)

    fun hubIdeas(ideas: List<IdeaItem>, filter: String): List<IdeaItem> = BacklogHubProjections.hubIdeas(ideas, filter)

    data class ReleasedBatch(val batch: BatchTrainItem, val issueTitles: List<String>)

    data class HubOverview(
        val workingIssues: List<IssueItem>,
        val waitingIssues: List<IssueItem>,
        val activeIdeas: List<IdeaItem>,
        val activeBatches: List<BatchTrainItem>,
        val releases: List<ReleasedBatch>,
        val advancing: Int,
        val waiting: Int,
        val delivered: Int,
        val acceptanceIssues: List<IssueItem> = emptyList(),
        val acceptanceIdeas: List<IdeaItem> = emptyList()
    )

    fun hubOverview(issues: List<IssueItem>, ideas: List<IdeaItem>, batches: List<BatchTrainItem>): HubOverview =
        BacklogHubProjections.hubOverview(issues, ideas, batches)

    data class BatchTrainItem(
        val id: String,
        val project: String,
        val title: String,
        val status: String = "collecting", // collecting | developing | frozen | verifying | released | failed
        val issueIds: List<String> = emptyList(),
        val l1PassedCount: Int = 0,
        val l2Status: String = "pending",
        val l2ReviewVerdict: String? = null,
        val l3Status: String = "pending",
        val l3ReleaseVersion: String? = null,
        val updatedAt: String = ""
    ) {
        fun statusLabel(): String = BacklogBatchMissionParser.statusLabel(status)

        fun l1ProgressRatio(): Float {
            if (issueIds.isEmpty()) return 0f
            return (l1PassedCount.toFloat() / issueIds.size.toFloat()).coerceIn(0f, 1f)
        }

        fun l2Label(): String = BacklogBatchMissionParser.l2Label(l2Status)

        fun l2VerdictLabel(): String = BacklogBatchMissionParser.l2VerdictLabel(l2ReviewVerdict)

        fun l3Label(): String = BacklogBatchMissionParser.l3Label(l3Status, l3ReleaseVersion)

        fun isActive(): Boolean = status.trim().lowercase(Locale.ROOT) != "released"
    }

    data class SwarmAlertItem(
        val alertId: String,
        val kind: String = "", // pending_approval | stalled | budget_warning | budget_exceeded | session_lost
        val severity: String = "warn", // warn | danger | info
        val changeId: String = "",
        val sessionKey: String = "",
        val title: String = "",
        val detail: String = "",
        val createdAt: String = "",
        val acked: Boolean = false
    ) {
        fun kindLabel(): String = BacklogSwarmAlerts.kindLabel(kind)
    }

    data class MissionCounts(
        val total: Int = 0,
        val working: Int = 0,
        val standby: Int = 0,
        val attention: Int = 0,
        val ended: Int = 0
    )

    data class MissionSummary(
        val workingMembers: Int = 0,
        val standbyMembers: Int = 0,
        val attentionMembers: Int = 0,
        val endedMissions: Int = 0,
        val totalTokens: Long = 0L
    )

    data class MissionMemberItem(
        val memberId: String,
        val missionId: String,
        val title: String,
        val role: String = "worker", // worker | reviewer | subagent
        val origin: String = "agentbus", // native_subagent | agentbus | manual
        val platform: String = "",
        val sessionKey: String = "",
        val state: String = "standby", // working | standby | attention | ended
        val stateReason: String = "",
        val outcome: String = "pending", // pending | in_progress | delivered | landed | completed | aborted
        val headline: String? = null,
        val artifactRef: String? = null,
        val tokensUsed: Long = 0L,
        val maxTokens: Long = 0L,
        val callsTotal: Int = 0,
        val model: String = "",
        val thinking: String = "",
        val actions: List<String> = emptyList(),
        val leaseId: String = "",
        val changeId: String = "",
        val leaseStatus: String = "",
        val sessionStatus: String = "",
        val branch: String = "",
        val worktreePath: String = "",
        val writeScope: List<String> = emptyList()
    ) {
        fun stateLabel(): String = BacklogBatchMissionParser.stateLabel(state)

        fun stateReasonLabel(): String = BacklogBatchMissionParser.stateReasonLabel(stateReason)

        fun roleLabel(): String = BacklogBatchMissionParser.roleLabel(role)

        fun originLabel(): String = BacklogBatchMissionParser.originLabel(origin)

        fun budgetRatio(): Float? {
            if (maxTokens <= 0L) return null
            return (tokensUsed.toDouble() / maxTokens.toDouble()).toFloat().coerceIn(0f, 1f)
        }

        fun isCodeWorker(): Boolean = role.equals("worker", ignoreCase = true) || branch.isNotBlank()

        fun hasAction(action: String): Boolean = actions.any { it.equals(action, ignoreCase = true) }
    }

    data class MissionItem(
        val missionId: String,
        val title: String,
        val project: String = "",
        val coordinatorSessionKey: String? = null,
        val state: String = "standby", // working | standby | attention | ended
        val counts: MissionCounts = MissionCounts(),
        val totalTokens: Long = 0L,
        val totalCalls: Int = 0,
        val canSettleAll: Boolean = false,
        val eligibleSettleCount: Int = 0,
        val updatedAt: String = "",
        val members: List<MissionMemberItem> = emptyList()
    ) {
        val isEnded: Boolean get() = state.equals("ended", ignoreCase = true)

        fun hasCodeWorkerToSettle(targetMemberIds: List<String>? = null): Boolean =
            BacklogBatchMissionParser.hasCodeWorkerToSettle(members, targetMemberIds)
    }

    data class MissionsSnapshot(
        val summary: MissionSummary,
        val missions: List<MissionItem>,
        val alerts: List<SwarmAlertItem>,
        val nextCursor: String?
    )

    data class MissionActionItemResult(
        val memberId: String,
        val title: String = "",
        val status: String = "",
        val code: String = "",
        val message: String = ""
    ) {
        fun displayLabel(): String = title.ifBlank { memberId }.ifBlank { "成员" }
    }

    data class MissionSettleReceipt(
        val status: String, // settled | already_settled | partial | failed
        val partial: Boolean = false,
        val settledCount: Int = 0,
        val failedCount: Int = 0,
        val skippedCount: Int = 0,
        val failedSummary: String = "",
        val settledItems: List<MissionActionItemResult> = emptyList(),
        val failedItems: List<MissionActionItemResult> = emptyList(),
        val skippedItems: List<MissionActionItemResult> = emptyList(),
        val mission: MissionItem? = null
    )

    data class MissionHaltReceipt(
        val ok: Boolean = true,
        val stopConfirmed: Boolean = true,
        val effective: String = "",
        val state: String = "",
        val stateReason: String = "",
        val detail: String = "",
        val mission: MissionItem? = null
    )

    fun formatCompactTokens(tokens: Long): String = BacklogBatchMissionParser.formatCompactTokens(tokens)

    data class ProjectHubSummary(
        val openIssues: Int = 0,
        val p0Issues: Int = 0,
        val activeBatches: Int = 0,
        val activeIdeas: Int = 0,
        val activeSwarmWorkers: Int = 0,
        val activeAlerts: Int = 0,
        val workingMembers: Int = 0,
        val standbyMembers: Int = 0,
        val attentionMembers: Int = 0,
        val endedMissions: Int = 0,
        val collabAvailable: Boolean = false,
        val collabActiveTopics: Int = 0,
        val collabConflicts: Int = 0,
        val collabWaitingDirector: Int = 0,
        val collabWaitingHandoff: Int = 0,
        val collabTopAttentionTitle: String = "",
        val collabTopAttentionProject: String = ""
    )

    data class IssueDraftAttachment(
        val serverId: String,
        val name: String,
        val mimeType: String = "application/octet-stream",
        val size: Long = 0L,
        val isImage: Boolean = false
    )

    data class IssueDraft(
        val project: String = "agent-pocket",
        val title: String = "",
        val description: String = "",
        val severity: String = "p1",
        val module: String = "",
        val attachments: List<IssueDraftAttachment> = emptyList(),
        val notifyCoordinator: Boolean = false
    ) {
        fun hasContent(): Boolean =
            title.isNotBlank() ||
                description.isNotBlank() ||
                module.isNotBlank() ||
                attachments.isNotEmpty()
    }

    data class IdeaDraft(
        val project: String = "agent-pocket",
        val title: String = "",
        val notes: String = "",
        val tags: String = "",
        val attachments: List<IssueDraftAttachment> = emptyList()
    ) {
        fun hasContent(): Boolean =
            title.isNotBlank() ||
                notes.isNotBlank() ||
                tags.isNotBlank() ||
                attachments.isNotEmpty()
    }

    data class ProjectHubState(
        val issues: List<IssueItem> = emptyList(),
        val ideas: List<IdeaItem> = emptyList(),
        val batches: List<BatchTrainItem> = emptyList(),
        val missions: List<MissionItem> = emptyList(),
        val missionSummary: MissionSummary? = null,
        val swarmAlerts: List<SwarmAlertItem> = emptyList(),
        val swarmAlertCursor: String? = null,
        val pendingIdeaStatusUpdates: Map<String, String> = emptyMap(),
        val lastMissionReceipts: Map<String, List<MissionActionItemResult>> = emptyMap(),
        val sectionErrors: Map<String, String> = emptyMap(),
        val sectionSyncedMs: Map<String, Long> = emptyMap(),
        val issueDraft: IssueDraft = IssueDraft(),
        val ideaDraft: IdeaDraft = IdeaDraft(),
        val loading: Boolean = false,
        val remoteAvailable: Boolean = true,
        val statusHint: String = "",
        val lastSyncedMs: Long = 0L,
        val coordinators: ProjectCoordinators = ProjectCoordinators.Unavailable,
        val collabAvailable: Boolean = false,
        val collabOffline: Boolean = false,
        val collabTopics: List<CollabTopicSummary> = emptyList(),
        val collabCounts: CollabCounts = CollabCounts()
    ) {
        fun effectiveMissions(): List<MissionItem> = missions

        fun effectiveMissionSummary(): MissionSummary = missionSummary ?: computeMissionSummary(missions)

        fun sectionError(section: String): String? = sectionErrors[section]?.takeIf { it.isNotBlank() }

        fun hasAnySectionError(): Boolean = sectionErrors.values.any { it.isNotBlank() }

        fun summary(): ProjectHubSummary = BacklogHubProjections.summary(this)
    }

    fun computeMissionSummary(missions: List<MissionItem>): MissionSummary =
        BacklogBatchMissionParser.computeMissionSummary(missions)

    fun parseMissionMember(m: JSONObject, defaultMissionId: String = ""): MissionMemberItem? =
        BacklogBatchMissionParser.parseMissionMember(m, defaultMissionId)

    fun parseMissionItem(o: JSONObject): MissionItem? = BacklogBatchMissionParser.parseMissionItem(o)

    fun parseMissionsResponse(root: JSONObject): MissionsSnapshot =
        BacklogBatchMissionParser.parseMissionsResponse(root)

    fun missionToJson(item: MissionItem): JSONObject = BacklogBatchMissionParser.missionToJson(item)

    fun missionSummaryToJson(summary: MissionSummary): JSONObject =
        BacklogBatchMissionParser.missionSummaryToJson(summary)

    fun parseMissionSettleReceipt(res: JSONObject): MissionSettleReceipt =
        BacklogMissionActions.parseMissionSettleReceipt(res)

    fun parseMissionHaltReceipt(res: JSONObject): MissionHaltReceipt =
        BacklogMissionActions.parseMissionHaltReceipt(res)

    fun resolveMissionsForRefresh(
        currentMissions: List<MissionItem>,
        currentSummary: MissionSummary?,
        fetchedSnapshot: MissionsSnapshot?,
        refreshEpoch: Long,
        latestEpoch: Long
    ): Pair<List<MissionItem>, MissionSummary?> =
        BacklogMissionActions.resolveMissionsForRefresh(currentMissions, currentSummary, fetchedSnapshot, refreshEpoch, latestEpoch)

    fun applyLocalHaltStopPending(
        missions: List<MissionItem>,
        missionId: String,
        memberIds: List<String>,
        detail: String = ""
    ): Pair<List<MissionItem>, MissionSummary> =
        BacklogMissionActions.applyLocalHaltStopPending(missions, missionId, memberIds, detail)

    fun filterMissions(missions: List<MissionItem>, filter: String): List<MissionItem> =
        BacklogMissionActions.filterMissions(missions, filter)

    fun parsePendingIdeaStatusUpdates(root: JSONObject): Map<String, String> =
        BacklogIdeaParser.parsePendingIdeaStatusUpdates(root)

    fun pendingIdeaStatusUpdatesToJson(updates: Map<String, String>): JSONObject =
        BacklogIdeaParser.pendingIdeaStatusUpdatesToJson(updates)

    fun applyPendingIdeaStatusOverlay(
        ideas: List<IdeaItem>,
        pendingStatusUpdates: Map<String, String>
    ): List<IdeaItem> =
        BacklogIdeaParser.applyPendingIdeaStatusOverlay(ideas, pendingStatusUpdates)

    fun parseIssue(obj: JSONObject): IssueItem? = BacklogIssueParser.parseIssue(obj)

    fun issueToJson(item: IssueItem): JSONObject = BacklogIssueParser.issueToJson(item)

    fun parseIssues(root: JSONObject): List<IssueItem> = BacklogIssueParser.parseIssues(root)

    fun parseIdea(obj: JSONObject): IdeaItem? = BacklogIdeaParser.parseIdea(obj)

    fun ideaToJson(item: IdeaItem): JSONObject = BacklogIdeaParser.ideaToJson(item)

    fun parseIdeas(root: JSONObject): List<IdeaItem> = BacklogIdeaParser.parseIdeas(root)

    fun parseBatch(obj: JSONObject): BatchTrainItem? = BacklogBatchMissionParser.parseBatch(obj)

    fun batchToJson(item: BatchTrainItem): JSONObject = BacklogBatchMissionParser.batchToJson(item)

    fun parseBatches(root: JSONObject): List<BatchTrainItem> = BacklogBatchMissionParser.parseBatches(root)

    fun parseSwarmAlerts(root: JSONObject): List<SwarmAlertItem> = BacklogSwarmAlerts.parseSwarmAlerts(root)

    fun parseSwarmAlertsCursor(root: JSONObject): String? = BacklogSwarmAlerts.parseSwarmAlertsCursor(root)

    fun swarmAlertToJson(item: SwarmAlertItem): JSONObject = BacklogSwarmAlerts.swarmAlertToJson(item)

    fun mergeSwarmAlerts(
        existing: List<SwarmAlertItem>,
        incoming: List<SwarmAlertItem>,
        maxSize: Int = 200
    ): List<SwarmAlertItem> =
        BacklogSwarmAlerts.mergeSwarmAlerts(existing, incoming, maxSize)

    @JvmOverloads
    fun filterAndSortIssues(
        issues: List<IssueItem>,
        filter: String,
        sortMode: HubIssueSortMode = HubIssueSortMode.RECENT
    ): List<IssueItem> =
        BacklogIssueParser.filterAndSortIssues(issues, filter, sortMode)

    fun filterIdeas(ideas: List<IdeaItem>, filter: String): List<IdeaItem> =
        BacklogIdeaParser.filterIdeas(ideas, filter)

    const val MISSION_LARGE_MEMBER_THRESHOLD = 6
    const val MISSION_INLINE_PREVIEW_LIMIT = 5
    const val MISSION_INLINE_PAGE_STEP = 10

    fun prioritizeMissionMembers(members: List<MissionMemberItem>): List<MissionMemberItem> =
        BacklogBatchMissionParser.prioritizeMissionMembers(members)

    fun issueDraftToJson(draft: IssueDraft): JSONObject = BacklogDraftCodec.issueDraftToJson(draft)

    fun parseIssueDraft(obj: JSONObject?): IssueDraft = BacklogDraftCodec.parseIssueDraft(obj)

    fun ideaDraftToJson(draft: IdeaDraft): JSONObject = BacklogDraftCodec.ideaDraftToJson(draft)

    fun parseIdeaDraft(obj: JSONObject?): IdeaDraft = BacklogDraftCodec.parseIdeaDraft(obj)

    fun filterMissionMembers(
        members: List<MissionMemberItem>,
        stateFilter: String = "all",
        query: String = ""
    ): List<MissionMemberItem> =
        BacklogBatchMissionParser.filterMissionMembers(members, stateFilter, query)
}
