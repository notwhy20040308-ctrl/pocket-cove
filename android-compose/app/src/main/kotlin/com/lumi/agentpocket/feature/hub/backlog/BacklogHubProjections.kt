package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogIdeaParser.filterIdeas
import com.lumi.agentpocket.BacklogIdeaParser.ideaSimpleStage
import com.lumi.agentpocket.BacklogIssueParser.filterAndSortIssues
import com.lumi.agentpocket.BacklogIssueParser.issueStageStep
import com.lumi.agentpocket.BacklogModels.BatchTrainItem
import com.lumi.agentpocket.BacklogModels.HubOverview
import com.lumi.agentpocket.BacklogModels.IdeaItem
import com.lumi.agentpocket.BacklogModels.IdeaStage
import com.lumi.agentpocket.BacklogModels.IssueItem
import com.lumi.agentpocket.BacklogModels.ProjectHubState
import com.lumi.agentpocket.BacklogModels.ProjectHubSummary
import com.lumi.agentpocket.BacklogModels.ReleasedBatch

internal object BacklogHubProjections {
    fun hubIssues(
        issues: List<IssueItem>,
        filter: String,
        sortMode: HubIssueSortMode = HubIssueSortMode.RECENT
    ): List<IssueItem> =
        if (filter == "closed") {
            filterAndSortIssues(issues.filter { issueStageStep(it).first == 4 }, "closed", sortMode)
        } else {
            filterAndSortIssues(issues, filter, sortMode)
        }

    fun hubIdeas(ideas: List<IdeaItem>, filter: String): List<IdeaItem> =
        filterIdeas(ideas, filter)
            .filter { ideaSimpleStage(it) != null }
            .sortedByDescending { it.isPendingAcceptance() }

    fun hubOverview(issues: List<IssueItem>, ideas: List<IdeaItem>, batches: List<BatchTrainItem>): HubOverview {
        val (acceptanceIssues, activeIssues) = hubIssues(issues, "active").partition { it.isPendingAcceptance() }
        val (waiting, working) = activeIssues.partition { issueStageStep(it).first == 1 }
        val (acceptanceIdeas, activeIdeas) = hubIdeas(ideas, "active").partition { it.isPendingAcceptance() }
        val advancingIdeas = activeIdeas.count { ideaSimpleStage(it) == IdeaStage.Advancing }
        val issuesById = issues.associateBy { it.id }
        val releases = batches.filter { !it.isActive() }
            .sortedByDescending { PocketModels.parseIsoMs(it.updatedAt) }
            .take(5).map { batch ->
                ReleasedBatch(batch, batch.issueIds.distinct().map { id -> issuesById[id]?.let { "${it.displayKey()} · ${it.title}" } ?: id })
            }
        return HubOverview(
            workingIssues = working, waitingIssues = waiting, activeIdeas = activeIdeas,
            activeBatches = batches.filter { it.isActive() }, releases = releases,
            advancing = working.size + advancingIdeas,
            waiting = waiting.size + activeIdeas.size - advancingIdeas,
            delivered = issues.count { issueStageStep(it).first == 4 } + ideas.count { ideaSimpleStage(it) == IdeaStage.Delivered },
            acceptanceIssues = acceptanceIssues, acceptanceIdeas = acceptanceIdeas
        )
    }

    fun summary(hub: ProjectHubState): ProjectHubSummary = with(hub) {
        val ms = effectiveMissionSummary()
        val effectiveCollabCounts = if (collabTopics.isNotEmpty()) {
            CollabParser.computeCounts(collabTopics)
        } else {
            collabCounts
        }
        val topAttention = CollabParser.filterAndSortTopics(collabTopics, "all")
            .firstOrNull { it.effectiveHasConflict || it.waitingDirector }
        ProjectHubSummary(
            openIssues = issues.count { it.isActiveWork() },
            p0Issues = issues.count { it.isActiveWork() && it.severity.equals("p0", ignoreCase = true) },
            activeBatches = batches.count { it.isActive() },
            activeIdeas = ideas.count { it.isActiveIdea() },
            activeSwarmWorkers = ms.workingMembers + ms.attentionMembers,
            activeAlerts = swarmAlerts.count { !it.acked },
            workingMembers = ms.workingMembers,
            standbyMembers = ms.standbyMembers,
            attentionMembers = ms.attentionMembers,
            endedMissions = ms.endedMissions,
            collabAvailable = collabAvailable,
            collabActiveTopics = effectiveCollabCounts.active,
            collabConflicts = effectiveCollabCounts.conflicts,
            collabWaitingDirector = effectiveCollabCounts.waitingDirector,
            collabWaitingHandoff = effectiveCollabCounts.waitingHandoff,
            collabTopAttentionTitle = topAttention?.title.orEmpty(),
            collabTopAttentionProject = topAttention?.project.orEmpty()
        )
    }
}
