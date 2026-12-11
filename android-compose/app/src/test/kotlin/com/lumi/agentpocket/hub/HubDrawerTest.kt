package com.lumi.agentpocket

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class HubDrawerTest {
    private val values = mutableMapOf<String, String>()
    private fun preferences() = IdeaPanelPreferences({ key, fallback -> values[key] ?: fallback }, { key, value -> values[key] = value })

    @Test fun defaultsToIssuesAndRemembersLastClosedTab() {
        values["hub_sidebar_last_tab:agent-pocket"] = "ideas"
        assertEquals(HubDrawerTab.Issues, preferences().lastTab())
        preferences().saveLastTab(HubDrawerTab.Ideas)
        assertEquals(HubDrawerTab.Ideas, preferences().lastTab())
        preferences().saveLastTab(HubDrawerTab.Issues)
        assertEquals(HubDrawerTab.Issues, preferences().lastTab())
    }

    @Test fun legacyProgressAndHistorySelectionsOpenTheIssuesTab() {
        values["hub_sidebar_last_tab"] = "history"
        values["hub_sidebar_session_tab:codex:first"] = "progress"
        assertEquals(HubDrawerTab.Issues, preferences().lastTab("codex:first"))
        assertEquals(HubDrawerTab.Issues, preferences().lastTab("codex:second"))
        values["hub_sidebar_last_tab"] = "ideas"
        assertEquals(HubDrawerTab.Issues, preferences().lastTab("codex:first"))
    }

    @Test fun reopeningRestoresSessionProjectAndUsesGlobalProjectWhenNeeded() {
        val writer = preferences()
        writer.saveProject("codex:first", "agent-pocket")
        writer.saveProject("codex:second", "sample-project")

        val reopened = preferences()
        val both = setOf("agent-pocket", "sample-project")
        assertEquals("agent-pocket", reopened.recentProjects("codex:first").restoreDrawerProject(both, "default"))
        assertEquals("sample-project", reopened.recentProjects("codex:other").restoreDrawerProject(both, "default"))
        assertEquals("sample-project", reopened.recentProjects("codex:first").restoreDrawerProject(setOf("sample-project"), "default"))
        assertEquals("default", reopened.recentProjects("codex:first").restoreDrawerProject(setOf("default"), "default"))
        assertEquals("agent-pocket", reopened.recentProjects("codex:first").restoreDrawerProject(both, "default"))
    }

    @Test fun tabAndSearchStateRestoreIndependentlyForEachSession() {
        val writer = preferences()
        writer.saveLastTab(HubDrawerTab.Issues, "codex:first")
        writer.saveSearchExpanded("codex:first", true)
        writer.saveLastTab(HubDrawerTab.Ideas, "codex:second")

        val reopened = preferences()
        assertEquals(HubDrawerTab.Issues, reopened.lastTab("codex:first"))
        assertEquals(HubDrawerTab.Ideas, reopened.lastTab("codex:second"))
        assertEquals(HubDrawerTab.Ideas, reopened.lastTab("codex:new"))
        assertTrue(reopened.searchExpanded("codex:first"))
        assertFalse(reopened.searchExpanded("codex:second"))
        reopened.saveSearchExpanded("codex:first", false)
        assertFalse(preferences().searchExpanded("codex:first"))
    }

    @Test fun scrollIndexAndOffsetRestorePerSessionProjectAndTab() {
        val writer = preferences()
        val project = "agent-pocket"
        val session = "codex:first"
        for ((i, tab) in HubDrawerTab.entries.withIndex()) {
            writer.saveScrollPosition(session, project, tab, HubDrawerScrollPosition(4 + i, 11 + i))
        }
        writer.saveScrollPosition(session, "sample-project", HubDrawerTab.Issues, HubDrawerScrollPosition(2, 30))
        writer.saveScrollPosition("codex:second", project, HubDrawerTab.Issues, HubDrawerScrollPosition(1, 21))

        val reopened = preferences()
        for ((i, tab) in HubDrawerTab.entries.withIndex()) {
            assertEquals(HubDrawerScrollPosition(4 + i, 11 + i), reopened.scrollPosition(session, project, tab))
        }
        assertEquals(HubDrawerScrollPosition(2, 30), reopened.scrollPosition(session, "sample-project", HubDrawerTab.Issues))
        assertEquals(HubDrawerScrollPosition(1, 21), reopened.scrollPosition("codex:second", project, HubDrawerTab.Issues))
        assertEquals(HubDrawerScrollPosition(), reopened.scrollPosition("codex:new", project, HubDrawerTab.Issues))
        reopened.saveScrollPosition(session, project, HubDrawerTab.Issues, HubDrawerScrollPosition())
        assertEquals(HubDrawerScrollPosition(), preferences().scrollPosition(session, project, HubDrawerTab.Issues))
    }

    @Test fun missingOrMalformedScrollRecordsStartAtTheTop() {
        for (raw in listOf("", "7", "7,-2", "-1,12", "NaN,12", "4,2,1")) {
            val prefs = IdeaPanelPreferences({ _, _ -> raw }, { _, _ -> })
            assertEquals(HubDrawerScrollPosition(), prefs.scrollPosition("local", "agent-pocket", HubDrawerTab.Issues))
        }
    }

    @Test fun multilineQuickCaptureDraftsSurviveReopenAndStayWithTheirSessionAndProject() {
        val writer = preferences()
        val original = "第一行记点想法\n第二行保留原样  "
        writer.saveCaptureDraft("codex:first", "agent-pocket", original)
        writer.saveCaptureDraft("codex:first", "sample-project", "另一个项目的想法")
        writer.saveCaptureDraft("codex:second", "agent-pocket", "另一个会话的想法")

        val reopened = preferences()
        assertEquals(original, reopened.captureDraft("codex:first", "agent-pocket"))
        assertEquals("另一个项目的想法", reopened.captureDraft("codex:first", "sample-project"))
        assertEquals("另一个会话的想法", reopened.captureDraft("codex:second", "agent-pocket"))
        assertEquals("", reopened.captureDraft("codex:new", "agent-pocket"))
        reopened.saveCaptureDraft("codex:first", "agent-pocket", "")
        assertEquals("", preferences().captureDraft("codex:first", "agent-pocket"))
        assertEquals("另一个项目的想法", preferences().captureDraft("codex:first", "sample-project"))
    }

    @Test fun issuesGroupPendingAcceptanceBeforeActiveAndClosedForTheSelectedProject() {
        val hub = BacklogModels.ProjectHubState(
            issues = listOf(
                BacklogModels.IssueItem("ISS-1", "AgentPocket", "已关闭问题", status = "closed",
                    closedAt = "2026-11-26T01:00:00Z", updatedAt = "2026-11-30T01:00:00Z"),
                BacklogModels.IssueItem("ISS-2", "AgentPocket", "新增问题", createdAt = "2026-11-29T01:00:00Z"),
                BacklogModels.IssueItem("ISS-3", "AgentPocket", "已验证问题", status = "verified", updatedAt = "2026-11-28T01:00:00Z"),
                BacklogModels.IssueItem("ISS-4", "Elsewhere", "其他项目", status = "pending_acceptance"),
                BacklogModels.IssueItem("ISS-5", "AgentPocket", "待确认成果", status = "pending_acceptance",
                    updatedAt = "2026-11-25T01:00:00Z")
            ),
            ideas = listOf(BacklogModels.IdeaItem("IDEA-1", "AgentPocket", "灵感已实现", status = "shipped")),
            batches = listOf(BacklogModels.BatchTrainItem("BATCH-1", "AgentPocket", "正式发布", status = "released"))
        ).forDrawerProject("agent-pocket") { ProjectCoordinatorStore.normalizeProjectKey(it) }
        val groups = hub.drawerGroups(HubDrawerTab.Issues, "")
        assertEquals(listOf("待验收", "进行中", "已关闭"), groups.map { it.label })
        assertEquals(listOf(listOf("ISS-5"), listOf("ISS-2"), listOf("ISS-3", "ISS-1")),
            groups.map { group -> group.entries.map { it.id } })
        assertEquals("待验收", groups.first().entries.single().status)
        assertEquals("ISS-5", hub.drawerGroups(HubDrawerTab.Issues, "待验收").single().entries.single().id)
    }

    @Test fun ideasKeepAllStatesWithLocalizedBadgesAndSearch() {
        val hub = BacklogModels.ProjectHubState(
            ideas = listOf("pending_acceptance", "inbox", "planned", "shipped", "exploring", "parked")
                .mapIndexed { i, status -> BacklogModels.IdeaItem("IDEA-$i", "project", "想法 $i", status = status) }
        )
        val entries = hub.drawerGroups(HubDrawerTab.Ideas, "").single().entries.associateBy { it.id }
        assertEquals(6, entries.size)
        assertEquals(listOf("待验收", "收件箱", "已规划", "已落地"),
            (0..3).map { entries.getValue("IDEA-$it").status })
        assertEquals("IDEA-1", hub.drawerGroups(HubDrawerTab.Ideas, " 收件箱 ").single().entries.single().id)
        assertTrue(hub.drawerGroups(HubDrawerTab.Issues, "").isEmpty())
    }

    @Test fun localizedProjectNamesKeepTheirLedgerIdentity() {
        val known = setOf("sample-project", "agent-pocket")
        val labels = mapOf("sample-project" to "示例工程", "workspace-agent-pocket" to "AgentPocket")
        assertEquals("sample-project", hubDrawerProjectKey("sample-project", labels, known, "示例工程"))
        assertEquals("aiprojectmanager", hubDrawerProjectKey("apm", labels, emptySet(), "APM"))
        assertEquals("agent-pocket", hubDrawerProjectKey("workspace-agent-pocket", labels, known))
        assertEquals("AgentPocket", drawerProjectDisplayName("agent-pocket", "agent-pocket"))
        assertEquals("示例工程", drawerProjectDisplayName("sample-project", "示例工程"))
    }

    @Test fun crossProjectCaptureAndInsertUseSelectionAndLiveChatScope() {
        val raw = "native--antigravity--7242ac81-ec9a-4667-b45c-dbb728f34b88"
        val hub = BacklogModels.ProjectHubState(issues = listOf(
            BacklogModels.IssueItem("ISS-176", "agent-pocket", "抽屉透字 $raw", "底层聊天文字 codex:machine")
        ))
        val entry = hub.drawerGroups(HubDrawerTab.Issues, "").single().entries.single()
        assertEquals("ISS-176 抽屉透字\n底层聊天文字", entry.takeText)
        val scope = B0Scope("agent-pocket", "lumi:current", 1)
        var live = scope
        var captured = ""
        var draft = TextFieldValue("保留旧字", TextRange(2,4))
        val bus = ScopedUiIntentBus(scope, { live }, { true }, { draft.text }, {
            draft = insertIdea(draft, it)
            true
        }, { project, title, _, _ -> captured = "$project/$title"; true })
        assertTrue(bus.submit(B0RequestId("capture"), B0Intent.QuickCaptureIdea("记录")) is B0Receipt.Applied)
        assertEquals("agent-pocket/记录", captured)
        assertTrue(submitHubDrawerInsert(bus, B0RequestId("insert"), entry.takeText, "保留旧字") is B0Receipt.Applied)
        assertEquals("保留${entry.takeText}", draft.text)
        live = scope.copy(project = "another")
        assertEquals(B0Receipt.Rejected(B0Refusal.STALE_SCOPE),
            submitHubDrawerInsert(bus, B0RequestId("stale"), entry.takeText, draft.text))
    }
}
