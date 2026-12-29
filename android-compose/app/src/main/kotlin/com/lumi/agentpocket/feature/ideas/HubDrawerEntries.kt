package com.lumi.agentpocket

import androidx.annotation.StringRes
import com.lumi.agentpocket.R

internal enum class HubDrawerTab(val storeValue: String, @StringRes val labelRes: Int) {
    Issues(BacklogModels.SECTION_ISSUES, R.string.hub_page_issues),
    Ideas(BacklogModels.SECTION_IDEAS, R.string.hub_page_ideas),
    Docs("docs", R.string.hub_page_docs);

    companion object {
        fun fromStored(value: String): HubDrawerTab? = when (value) {
            "progress", "history" -> Issues
            else -> entries.firstOrNull { it.storeValue == value }
        }
    }
}

private val machineReference = Regex(
    """(?i)\b(?:native--[\w-]+|(?!https?:|file:|mailto:)[a-z][a-z0-9_-]{1,23}:[^\s，。；）)\]<>]+|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\b"""
)

internal fun drawerDisplayText(text: String): String = machineReference.replace(text, "").trim()

internal fun drawerProjectDisplayName(project: String, label: String): String {
    val standard = ProjectCoordinatorStore.projectDisplayName(project)
    val candidate = drawerDisplayText(label)
    return when {
        project == "agent-pocket" -> standard
        candidate.isNotBlank() && !candidate.equals(project, ignoreCase = true) -> candidate
        else -> drawerDisplayText(standard).replace('-', ' ')
    }
}

internal data class HubDrawerEntry(
    val id: String,
    val title: String,
    val status: String,
    val summary: String = "",
    val date: String = "",
    @StringRes val statusRes: Int = 0,
    val aliases: List<String> = emptyList()
) {
    val metadata: String
        get() = listOf(status, date.take(10)).filter(String::isNotBlank).joinToString(" · ")
    val takeText: String
        get() = listOf("$id $title".trim(), summary).filter(String::isNotBlank).joinToString("\n")

    fun matches(query: String): Boolean =
        (listOf(id, title, summary, status, date) + aliases).any { it.contains(query, ignoreCase = true) }
}

private enum class DrawerIssueStage(val label: String, @StringRes val labelRes: Int) {
    AwaitingAcceptance("待验收", R.string.hub_status_pending_acceptance),
    Active("进行中", R.string.hub_drawer_stage_active),
    Closed("已关闭", R.string.hub_drawer_stage_closed)
}

private fun BacklogModels.IssueItem.drawerStage() = when {
    status == "pending_acceptance" -> DrawerIssueStage.AwaitingAcceptance
    status.trim().equals("verified", ignoreCase = true) || !isActiveWork() -> DrawerIssueStage.Closed
    else -> DrawerIssueStage.Active
}

private fun BacklogModels.IssueItem.toHubDrawerEntry(stage: DrawerIssueStage): HubDrawerEntry {
    val cleanTitle = drawerDisplayText(title).ifBlank { "工程问题" }
    val description = drawerDisplayText(description.trim().lineSequence().firstOrNull().orEmpty())
    val summary = description.takeUnless { it == cleanTitle }.orEmpty()
        .let { if (it.length > 360) it.take(359).trimEnd() + "…" else it }
    val date = (if (stage == DrawerIssueStage.Closed) closedAt else "").ifBlank { updatedAt.ifBlank { createdAt } }
    return HubDrawerEntry(displayKey(), cleanTitle, stage.label, summary, date, stage.labelRes, listOf(id, legacyId))
}

private fun BacklogModels.IdeaItem.toHubDrawerEntry(): HubDrawerEntry {
    val cleanTitle = drawerDisplayText(title).ifBlank { "项目灵感" }
    val original = drawerDisplayText(originalText.orEmpty()).takeUnless { it == cleanTitle }.orEmpty()
    val norm = status.trim().lowercase()
    val label = when (norm) {
        "pending_acceptance" -> "待验收"
        "inbox" -> "收件箱"
        "planned" -> "已规划"
        "shipped" -> "已落地"
        else -> statusLabel()
    }
    val statusRes = when (norm) {
        "pending_acceptance" -> R.string.hub_status_pending_acceptance
        "inbox" -> R.string.hub_drawer_idea_inbox
        "planned" -> R.string.hub_drawer_idea_planned
        "shipped" -> R.string.hub_idea_stage_delivered
        "parked" -> R.string.hub_status_shelved
        "exploring" -> R.string.hub_idea_stage_pending
        else -> 0
    }
    return HubDrawerEntry(drawerDisplayText(id), cleanTitle, label, original, updatedAt.ifBlank { createdAt }, statusRes)
}

internal data class HubDrawerGroup(val label: String, val entries: List<HubDrawerEntry>, @StringRes val labelRes: Int = 0)

internal fun BacklogModels.ProjectHubState.drawerGroups(tab: HubDrawerTab, query: String): List<HubDrawerGroup> {
    val keyword = query.trim()
    fun List<HubDrawerEntry>.chronological() =
        filter { it.matches(keyword) }.sortedByDescending { PocketModels.parseIsoMs(it.date) }

    return when (tab) {
        HubDrawerTab.Ideas -> listOf(HubDrawerGroup("", ideas.map { it.toHubDrawerEntry() }.chronological()))
        HubDrawerTab.Issues -> {
            val groups = issues.groupBy { it.drawerStage() }
            DrawerIssueStage.entries.map { stage ->
                HubDrawerGroup(stage.label, groups[stage].orEmpty().map { it.toHubDrawerEntry(stage) }.chronological(), stage.labelRes)
            }
        }
        HubDrawerTab.Docs -> emptyList()
    }.filter { it.entries.isNotEmpty() }
}

internal fun BacklogModels.ProjectHubState.forDrawerProject(
    project: String,
    projectKey: (String) -> String?
): BacklogModels.ProjectHubState {
    val missions = missions.filter { projectKey(it.project) == project }
    val missionIds = missions.mapTo(hashSetOf()) { it.missionId }
    val scopedTopics = collabTopics.filter { projectKey(it.project) == project }
    return copy(
        issues = issues.filter { projectKey(it.project) == project },
        ideas = ideas.filter { projectKey(it.project) == project },
        batches = batches.filter { projectKey(it.project) == project },
        missions = missions,
        missionSummary = null,
        lastMissionReceipts = lastMissionReceipts.filterKeys { it in missionIds },
        collabTopics = scopedTopics,
        collabCounts = CollabParser.computeCounts(scopedTopics),
    )
}

internal fun submitHubDrawerInsert(bus: UiIntentBus, id: B0RequestId, text: String, expectedDraft: String): B0Receipt =
    bus.submit(id, B0Intent.Insert(B0Payload.Text(text), expectedDraft))
