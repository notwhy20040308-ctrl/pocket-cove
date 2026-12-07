package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogModels.BatchTrainItem
import com.lumi.agentpocket.BacklogModels.IdeaItem
import com.lumi.agentpocket.BacklogModels.IdeaStage
import com.lumi.agentpocket.BacklogModels.IssueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HubOverviewTest {
    @Test fun warmOverviewSurvivesFreshCopiesAndTracksChangesWithinEachScope() {
        val cache = HubOverviewCache()
        val issue = IssueItem("ISS-1", "a", "Install")
        val other = issue.copy(project = "b", title = "Other")
        val all = BacklogModels.ProjectHubState(issues = listOf(issue, other))
        val scoped = all.copy(issues = listOf(issue))
        val global = cache.resolve(null, all)
        val prepared = cache.resolve("a", scoped)
        assertSame(prepared, cache.resolve("a", scoped.copy(issues = listOf(issue.copy()), loading = true)))
        assertSame(global, cache.resolve(null, all))

        val changed = scoped.copy(issues = listOf(issue.copy(title = "Fixed", status = "closed")))
        val refreshed = cache.resolve("a", changed)
        assertEquals(1, refreshed.delivered)
        assertEquals(0, refreshed.waitingIssues.size)
        val swapped = cache.resolve("b", all.copy(issues = listOf(other)))
        assertEquals(listOf(other), swapped.waitingIssues)
        assertEquals(1, cache.resolve("a", changed).delivered)
        assertSame(global, cache.resolve(null, all))
    }

    private fun idea(status: String, promoted: String? = null) =
        IdeaItem(status, "p", status, status = status, promotedTo = promoted)

    @Test fun ideasKeepWireStatusAndGiveTerminalStagesPrecedenceOverPromotion() {
        for ((raw, stage) in mapOf("inbox" to IdeaStage.Pending, "exploring" to IdeaStage.Pending,
            "planned" to IdeaStage.Advancing, "shipped" to IdeaStage.Delivered, "parked" to null)) {
            val original = idea(raw)
            assertEquals(stage, BacklogModels.ideaSimpleStage(original))
            assertEquals(raw, BacklogModels.parseIdea(BacklogModels.ideaToJson(original))!!.status)
            val linkedStage = if (stage == IdeaStage.Pending) IdeaStage.Advancing else stage
            assertEquals(linkedStage, BacklogModels.ideaSimpleStage(idea(raw, "ISS-42")))
        }
        assertEquals(IdeaStage.Pending, BacklogModels.ideaSimpleStage(idea("inbox", " ")))
    }

    @Test fun mainFiltersSeparateParkedIdeasAndKeepP0First() {
        val ideas = listOf("parked", "shipped", "inbox", "planned").map { idea(it) }
        assertEquals(listOf("inbox", "planned"), BacklogModels.hubIdeas(ideas, "active").map { it.id })
        assertEquals(listOf("shipped"), BacklogModels.hubIdeas(ideas, "shipped").map { it.id })
        assertEquals(3, BacklogModels.hubIdeas(ideas, "all").size)
        assertEquals(listOf("parked"), BacklogModels.filterIdeas(ideas, "parked").map { it.id })
        val issue = IssueItem("normal", "p", "标题")
        val issues = listOf(issue, issue.copy(id = "urgent", severity = "p0"), issue.copy(id = "done", status = "closed"),
            issue.copy(id = "deferred", status = "wontfix"))
        assertEquals(listOf("urgent", "normal"), BacklogModels.hubIssues(issues, "active").map { it.id })
        assertEquals(listOf("done"), BacklogModels.hubIssues(issues, "closed").map { it.id })
        assertEquals(4, BacklogModels.hubIssues(issues, "all").size)
    }

    @Test fun overviewIncludesAssignedAndAwaitingAcceptanceAndExcludesDeferredItems() {
        val issue = IssueItem("open", "p", "标题")
        val issues = listOf(issue, issue.copy(id = "working", assigneeLabel = "Codex"), issue.copy(id = "review", status = "verified"),
            issue.copy(id = "done", status = "closed"), issue.copy(id = "deferred", status = "wontfix"))
        val ideas = listOf(idea("inbox", "open"), idea("planned"), idea("exploring"), idea("parked"), idea("shipped"))
        val overview = BacklogModels.hubOverview(issues, ideas, emptyList())
        assertEquals(listOf("working", "review"), overview.workingIssues.map { it.id })
        assertEquals(listOf("open"), overview.waitingIssues.map { it.id })
        assertEquals("待办", BacklogModels.issueStageStep(overview.waitingIssues.first()).second)
        assertEquals(listOf("进行中", "进行中"), overview.workingIssues.map { BacklogModels.issueStageStep(it).second })
        assertEquals("已完成", BacklogModels.issueStageStep(issues.first { it.id == "done" }).second)
        assertEquals("已搁置", BacklogModels.issueStageStep(issues.first { it.id == "deferred" }).second)
        assertEquals(4, overview.advancing)
        assertEquals(2, overview.waiting)
        assertEquals(2, overview.delivered)
    }

    @Test fun acceptanceHasItsOwnFilterCountAndHumanTransitions() {
        val status = BacklogModels.PENDING_ACCEPTANCE
        val reviewIssue = IssueItem("ISS-9", "p", "看图", severity = "p2", status = status)
        val urgent = IssueItem("ISS-10", "p", "紧急", severity = "p0")
        val reviewIdea = idea(status, "ISS-9").copy(createdAt = "2026-10-01T00:00:00Z")
        val planned = idea("planned").copy(updatedAt = "2026-11-01T00:00:00Z")
        val issues = listOf(urgent, reviewIssue)
        val ideas = listOf(planned, reviewIdea)

        assertEquals("待验收", BacklogModels.parseIssue(BacklogModels.issueToJson(reviewIssue))?.statusLabel())
        assertEquals("待验收", BacklogModels.parseIdea(BacklogModels.ideaToJson(reviewIdea))?.statusLabel())
        assertEquals(3 to "待验收", BacklogModels.issueStageStep(reviewIssue))
        assertEquals(listOf(reviewIssue, urgent), BacklogModels.hubIssues(issues, "active"))
        assertEquals(listOf(reviewIssue), BacklogModels.hubIssues(issues, status))
        assertEquals(listOf(reviewIdea, planned), BacklogModels.hubIdeas(ideas, "active"))
        assertEquals(listOf(reviewIdea), BacklogModels.hubIdeas(ideas, status))

        val overview = BacklogModels.hubOverview(issues, ideas, emptyList())
        assertEquals(listOf(reviewIssue), overview.acceptanceIssues)
        assertEquals(listOf(reviewIdea), overview.acceptanceIdeas)
        assertEquals(1, overview.advancing)
        assertEquals(1, overview.waiting)
        assertEquals(0, overview.delivered)

        val workingOwner = BacklogModels.ResolvedAssignee("Codex", "codex:test", isWorking = true)
        val issuePlan = HubCardActionPolicy.resolveIssueActions(reviewIssue, workingOwner)
        val ideaPlan = HubCardActionPolicy.resolveIdeaActions(reviewIdea)
        assertEquals("待验收", issuePlan.badgeLabel)
        assertEquals("待验收", ideaPlan.badgeLabel)
        assertEquals("closed", issuePlan.primary.nextStatus)
        assertEquals("open", issuePlan.acceptance?.rejectedStatus)
        assertEquals("shipped", ideaPlan.primary.nextStatus)
        assertEquals("planned", ideaPlan.acceptance?.rejectedStatus)
    }

    @Test fun releasesUseNewestFiveBatchesAndResolveTitlesInBatchOrderAndProject() {
        val batches = (1..7).map { day ->
            BatchTrainItem("B$day", "p", "批次", status = "released", updatedAt = "2026-11-0${day}T12:00:00Z",
                issueIds = listOf("b", "a", "b", "missing"))
        } + BatchTrainItem("open", "p", "开发中")
        val issues = listOf(IssueItem("a", "p", "甲"), IssueItem("b", "p", "乙"), IssueItem("a", "other", "另一工程"))
        val overview = BacklogModels.hubOverview(issues, emptyList(), batches)
        assertEquals(listOf("open"), overview.activeBatches.map { it.id })
        assertEquals(listOf("B7", "B6", "B5", "B4", "B3"), overview.releases.map { it.batch.id })
        assertEquals(listOf("乙", "甲", "missing"), overview.releases.first().issueTitles)
    }

    @Test fun ideaPreviewSummaryFiltersLocalFilesystemPathsWithoutLosingHumanNotes() {
        assertEquals(
            "统一梳理弹窗与列表视觉层级",
            BacklogModels.cleanIdeaPreviewSummary("权威看板文档：C:/workspace/docs/ui-board.md\n- 统一梳理弹窗与列表视觉层级")
        )
        assertEquals(
            "",
            BacklogModels.cleanIdeaPreviewSummary("权威看板文档：C:/workspace/docs/ui-board.md")
        )
        assertEquals(
            "附 2 个附件",
            BacklogModels.cleanIdeaPreviewSummary("权威看板文档：C:/workspace/docs/ui-board.md", attachmentCount = 2)
        )
        assertEquals(
            "四路蜂群已完成并提交本地 main：W1 网络层重构",
            BacklogModels.cleanIdeaPreviewSummary("四路蜂群已完成并提交本地 main：W1 网络层重构")
        )
        assertEquals(
            "统一 4-Tab 视觉层级",
            BacklogModels.cleanIdeaPreviewSummary("参考文档：/Users/dev/docs/hub.md — 统一 4-Tab 视觉层级")
        )
    }
}
