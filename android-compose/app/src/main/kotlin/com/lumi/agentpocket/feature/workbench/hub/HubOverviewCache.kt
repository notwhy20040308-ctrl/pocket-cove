package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogModels.HubOverview
import com.lumi.agentpocket.BacklogModels.ProjectHubState

/** The unfiltered overview and the most recently viewed project can both be warm. */
internal class HubOverviewCache {
    private class Entry(
        val project: String?,
        val issues: List<BacklogModels.IssueItem>,
        val ideas: List<BacklogModels.IdeaItem>,
        val batches: List<BacklogModels.BatchTrainItem>,
        val overview: HubOverview,
    )

    @Volatile private var all: Entry? = null
    @Volatile private var scoped: Entry? = null

    fun resolve(project: String?, hub: ProjectHubState): HubOverview {
        val entry = if (project == null) all else scoped
        if (entry != null && entry.project == project && entry.issues == hub.issues &&
            entry.ideas == hub.ideas && entry.batches == hub.batches) {
            return entry.overview
        }
        // Compute outside a lock so foreground input never blocks on a different idle snapshot.
        val overview = BacklogModels.hubOverview(hub.issues, hub.ideas, hub.batches)
        val next = Entry(project, hub.issues, hub.ideas, hub.batches, overview)
        if (project == null) all = next else scoped = next
        return overview
    }
}
