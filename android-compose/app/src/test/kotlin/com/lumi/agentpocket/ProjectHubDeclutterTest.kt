package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectHubDeclutterTest {

    private class InMemoryCoordinatorBacking : ProjectCoordinatorBacking {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String, fallback: String): String = map[key] ?: fallback
        override fun put(key: String, value: String) {
            map[key] = value
        }
    }

    private fun session(
        id: String,
        title: String,
        agent: String = "antigravity",
        projectId: String = "agent-pocket",
        status: String = "idle",
        timestampMs: Long = 1_000L
    ): PocketModels.SessionItem = PocketModels.SessionItem().apply {
        this.id = id
        this.displayTitle = title
        this.agent = agent
        this.projectId = projectId
        this.projectName = ProjectCoordinatorStore.projectDisplayName(projectId)
        this.status = status
        this.timestampMs = timestampMs
    }

    @Test
    fun issueCardAdvancingFactStateJumpsDirectlyFromPrimaryAndGreenBadge() {
        val issue = BacklogModels.IssueItem(
            id = "ISS-122",
            project = "agent-pocket",
            title = "梳理并重构项目归类逻辑",
            status = "open",
            assigneeSessionId = "codex:worker-1",
            coordinatorSessionId = "antigravity:coord-1"
        )
        val runningOwner = BacklogModels.ResolvedAssignee(
            displayName = "Codex Worker",
            sessionId = "codex:worker-1",
            isWorking = true
        )

        val plan = HubCardActionPolicy.resolveIssueActions(issue, runningOwner)
        assertEquals(HubIssueFactState.ADVANCING, plan.factState)
        assertEquals("推进中", plan.badgeLabel)
        assertEquals(HubCardPrimaryKind.JUMP_SESSION, plan.primary.kind)
        assertEquals("进入会话", plan.primary.label)
        assertEquals("codex:worker-1", plan.primary.sessionId)
        assertEquals("codex:worker-1", plan.badgeAction.directJumpSessionId)
        assertTrue(plan.badgeAction.menu.isEmpty())

        val labels = plan.overflow.map { it.label }
        assertEquals(listOf("编辑", "交给统筹", "进入统筹会话", "暂停搁置"), labels)
        assertEquals(labels.size, labels.distinct().size)
        assertFalse(plan.overflow.any { it.kind == HubCardMenuKind.JUMP_ASSIGNEE_SESSION })
    }

    @Test
    fun issueCardUnassignedShelvedAndCompletedUseIntentActionsWithNoFakeInProgress() {
        val openIssue = BacklogModels.IssueItem(
            id = "ISS-128",
            project = "agent-pocket",
            title = "重塑工程中枢交互",
            status = "open"
        )
        val openPlan = HubCardActionPolicy.resolveIssueActions(openIssue, null)
        assertEquals(HubIssueFactState.UNASSIGNED, openPlan.factState)
        assertEquals("待安排", openPlan.badgeLabel)
        assertEquals(HubCardPrimaryKind.HANDOFF_COORDINATOR, openPlan.primary.kind)
        assertEquals("交给统筹", openPlan.primary.label)
        assertEquals(listOf("交给统筹", "先搁置", "已自行解决"), openPlan.badgeAction.menu.map { it.label })
        assertEquals(listOf("编辑", "已自行解决", "先搁置"), openPlan.overflow.map { it.label })
        val allOpenLabels = openPlan.badgeAction.menu.map { it.label } + openPlan.overflow.map { it.label }
        assertFalse(allOpenLabels.any { "进行中" in it || "开始推进" in it })

        val shelvedIssue = openIssue.copy(status = "wontfix")
        val shelvedPlan = HubCardActionPolicy.resolveIssueActions(shelvedIssue, null)
        assertEquals(HubIssueFactState.SHELVED, shelvedPlan.factState)
        assertEquals("已搁置", shelvedPlan.badgeLabel)
        assertEquals(HubCardPrimaryKind.UPDATE_STATUS, shelvedPlan.primary.kind)
        assertEquals("恢复待办", shelvedPlan.primary.label)
        assertEquals("open", shelvedPlan.primary.nextStatus)
        assertEquals(listOf("恢复待办", "交给统筹"), shelvedPlan.badgeAction.menu.map { it.label })
        assertEquals(listOf("编辑", "交给统筹"), shelvedPlan.overflow.map { it.label })

        val closedIssue = openIssue.copy(status = "closed")
        val closedPlan = HubCardActionPolicy.resolveIssueActions(closedIssue, null)
        assertEquals(HubIssueFactState.COMPLETED, closedPlan.factState)
        assertEquals("已完成", closedPlan.badgeLabel)
        assertEquals(HubCardPrimaryKind.UPDATE_STATUS, closedPlan.primary.kind)
        assertEquals("重新打开", closedPlan.primary.label)
        assertEquals("open", closedPlan.primary.nextStatus)
        assertEquals(listOf("重新打开", "交给统筹"), closedPlan.badgeAction.menu.map { it.label })
    }

    @Test
    fun ideaCardDropsFakeStateMachineAndFocusesOnCoordinatorChat() {
        val pendingIdea = BacklogModels.IdeaItem(
            id = "IDEA-010",
            project = "agent-pocket",
            title = "给工程中枢增加统筹窗口绑定",
            status = "inbox"
        )
        val pendingPlan = HubCardActionPolicy.resolveIdeaActions(pendingIdea)
        assertEquals(HubCardPrimaryKind.HANDOFF_COORDINATOR, pendingPlan.primary.kind)
        assertEquals("找统筹聊聊", pendingPlan.primary.label)
        assertEquals(listOf("编辑", "转为问题", "标为已落地", "搁置"), pendingPlan.overflow.map { it.label })
        assertFalse(pendingPlan.overflow.any { it.label.contains("开始推进") })
        assertEquals(listOf("找统筹聊聊", "转为问题", "标为已落地", "搁置"), pendingPlan.badgeAction.menu.map { it.label })

        val promotedIdea = pendingIdea.copy(status = "planned", promotedTo = "ISS-128")
        val promotedPlan = HubCardActionPolicy.resolveIdeaActions(promotedIdea)
        assertEquals(listOf("编辑", "标为已落地", "搁置"), promotedPlan.overflow.map { it.label })

        val parkedIdea = pendingIdea.copy(status = "parked")
        val parkedPlan = HubCardActionPolicy.resolveIdeaActions(parkedIdea)
        assertEquals("找统筹聊聊", parkedPlan.primary.label)
        assertEquals(listOf("编辑", "重新打开"), parkedPlan.overflow.map { it.label })
    }

    @Test
    fun projectCoordinatorStorePersistsPerProjectResolvesPriorityRanksAndFormatsDrafts() {
        val backing = InMemoryCoordinatorBacking()

        // Persistence round-trip + project key normalization + multi-project isolation
        ProjectCoordinatorStore.save(
            backing = backing,
            projectId = "/workspace/agent-pocket",
            sessionId = "antigravity:coord-main",
            sessionTitle = "统筹新会话等待接手",
            nowMs = 1_700_000_000_000L
        )
        ProjectCoordinatorStore.save(
            backing = backing,
            projectId = "demo-project",
            sessionId = "codex:demo-coord",
            sessionTitle = "Demo Project 总控",
            nowMs = 1_700_000_001_000L
        )
        val apBinding = ProjectCoordinatorStore.get(backing, "AgentPocket")
        assertNotNull(apBinding)
        assertEquals("antigravity:coord-main", apBinding!!.sessionId)
        assertEquals("统筹新会话等待接手", apBinding.sessionTitle)
        assertEquals("codex:demo-coord", ProjectCoordinatorStore.get(backing, "demo-project")?.sessionId)
        assertNull(ProjectCoordinatorStore.get(backing, "AIProjectManager"))

        // Resolution priority: explicit binding overrides issue/mission fallback; live title overrides cached title
        val liveSessions = listOf(
            session("antigravity:coord-main", "AgentPocket 统筹主控", status = "running", timestampMs = 5000L),
            session("codex:other", "其他工程对话", agent = "codex", projectId = "demo-project", timestampMs = 9000L),
            session("fixture:demo", "联调示例", projectId = "agent-pocket", timestampMs = 99999L),
            session("antigravity:ap-idle", "AgentPocket 闲置窗口", projectId = "agent-pocket", timestampMs = 3000L)
        )
        val bindings = ProjectCoordinatorStore.readAll(backing)
        val resolvedExplicit = ProjectCoordinatorStore.resolveCoordinator(
            projectId = "agent-pocket",
            bindings = bindings,
            sessions = liveSessions,
            fallbackCoordinatorSessionId = "antigravity:ap-idle"
        )
        assertNotNull(resolvedExplicit)
        assertEquals("antigravity:coord-main", resolvedExplicit!!.sessionId)
        assertEquals("AgentPocket 统筹主控", resolvedExplicit.displayTitle)
        assertTrue(resolvedExplicit.isExplicitBinding)

        // When unbound, falls back to issue coordinatorSessionId, then active mission coordinator, else null
        ProjectCoordinatorStore.clear(backing, "agent-pocket")
        val afterClear = ProjectCoordinatorStore.readAll(backing)
        val resolvedFromIssue = ProjectCoordinatorStore.resolveCoordinator(
            projectId = "agent-pocket",
            bindings = afterClear,
            sessions = liveSessions,
            fallbackCoordinatorSessionId = "antigravity:ap-idle"
        )
        assertEquals("antigravity:ap-idle", resolvedFromIssue?.sessionId)
        assertFalse(resolvedFromIssue!!.isExplicitBinding)
        assertNull(ProjectCoordinatorStore.resolveCoordinator("agent-pocket", afterClear, liveSessions))

        // Candidate ranking: excludes fixture, puts bound > same project > active > timestamp
        val ranked = ProjectCoordinatorStore.rankCoordinatorCandidates(
            sessions = liveSessions,
            projectId = "agent-pocket",
            currentBoundSessionId = "antigravity:ap-idle"
        )
        assertFalse(ranked.any { it.session.id.startsWith("fixture:") })
        assertEquals(
            listOf("antigravity:ap-idle", "antigravity:coord-main", "codex:other"),
            ranked.map { it.session.id }
        )

        val searched = ProjectCoordinatorStore.rankCoordinatorCandidates(
            sessions = liveSessions,
            projectId = "agent-pocket",
            currentBoundSessionId = null,
            query = "主控"
        )
        assertEquals(listOf("antigravity:coord-main"), searched.map { it.session.id })

        // Draft formatting + deduplicated merge
        val issue = BacklogModels.IssueItem(
            id = "ISS-128",
            project = "agent-pocket",
            title = "工程中枢重塑",
            description = "单击 0ms 瞬开\n\n[附件证据]\n- shot.jpg (/api/attachments/att-1234)",
            severity = "p0",
            module = "android/ui"
        )
        val issueDraft = ProjectCoordinatorStore.formatIssueHandoffDraft(issue)
        assertTrue(issueDraft.startsWith("请统筹跟进 [ISS-128] 工程中枢重塑（P0 · 待安排）"))
        assertTrue(issueDraft.contains("模块：android/ui"))
        assertTrue(issueDraft.contains("说明：单击 0ms 瞬开"))
        assertTrue(issueDraft.contains("att-1234"))

        val mergedOnce = ProjectCoordinatorStore.mergeDraftSnippet("我先补充一点背景", "ISS-128", issueDraft)
        assertTrue(mergedOnce.startsWith("我先补充一点背景\n\n请统筹跟进 [ISS-128]"))
        assertEquals(mergedOnce, ProjectCoordinatorStore.mergeDraftSnippet(mergedOnce, "ISS-128", issueDraft))

        val idea = BacklogModels.IdeaItem(
            id = "IDEA-022",
            project = "agent-pocket",
            title = "统筹选择器支持搜索",
            notes = "优先展示当前项目活跃窗口",
            tags = listOf("交互", "视觉")
        )
        val ideaDraft = ProjectCoordinatorStore.formatIdeaHandoffDraft(idea)
        assertTrue(ideaDraft.startsWith("想聊聊这条灵感 [IDEA-022] 统筹选择器支持搜索"))
        assertTrue(ideaDraft.contains("想法：优先展示当前项目活跃窗口"))
        assertTrue(ideaDraft.contains("#交互 #视觉"))
    }

    @Test
    fun hubCardsEliminateDoubleClickDelayAndKeepPaperJournalZeroGlassProbeHits() {
        val hubDir = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/hub")
        val detailCardsSource = File(hubDir, "HubDetailCards.kt").readText()
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val strippedDetail = detailCardsSource.replace(comments, "")
        assertFalse("HubDetailCards.kt must not register onDoubleClick (causes ~300ms single-tap lag)", strippedDetail.contains("onDoubleClick"))
        assertTrue("HubDetailCards.kt must retain haptic onLongClick quick edit", strippedDetail.contains("onLongClick"))

        val hubFiles = listOf(
            "HubDetailCards.kt",
            "HubCoordinatorPickerSheet.kt",
            "HubComposerPrimitives.kt",
            "HubIssueEditorSheets.kt",
            "HubIssuesSection.kt",
            "HubIdeasSection.kt",
            "HubOverviewSection.kt"
        ).map { File(hubDir, it) }
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        for (file in hubFiles) {
            assertTrue("Missing expected file ${file.name}", file.exists())
            assertFalse(
                "Direct glass call found in ${file.name}",
                glassCall.containsMatchIn(file.readText().replace(comments, ""))
            )
        }

        val previous = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                AdaptiveMenuTokens.resolve(paper = true, night = night, palette = "mint")
                AdaptiveMenuTokens.resolve(paper = true, night = night, palette = "cream")
            }
            assertTrue("Paper Journal menu tokens must trigger 0 GlassProbe hits: $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    @Test
    fun modelSheetCopyStripsDefensiveJargonAndTruncatedProviderStrings() {
        val antigravityState = SessionCapabilities.ModelSettingsState(
            sessionId = "antigravity:abc",
            revision = "1",
            scope = "gateway",
            effective = "next_gateway_turn",
            provider = "Antigravity IDE · 仅 AgentPocket 发信",
            currentModelId = "gemini-4-neon-high",
            currentThinking = "",
            options = emptyList(),
            writable = true
        )

        val subtitle = SessionCapabilities.formatModelSheetSubtitle("antigravity", antigravityState)
        assertEquals("Antigravity", subtitle)
        assertFalse(subtitle.contains("AgentPocket"))
        assertFalse(subtitle.contains("发信"))
        assertEquals("Antigravity · 只读", SessionCapabilities.formatModelSheetSubtitle("antigravity", antigravityState.copy(writable = false)))
        assertEquals("Codex", SessionCapabilities.formatModelSheetSubtitle("codex", antigravityState))
        assertEquals("AI Studio", SessionCapabilities.formatModelSheetSubtitle("aistudio", antigravityState))

        val platforms = listOf("antigravity", "codex", "aistudio", "unknown")
        val scopes = listOf("gateway", "session", "runtime")
        for (agent in platforms) {
            val renderer = PlatformRendererRegistry.resolve(agent)
            for (scope in scopes) {
                val hint = renderer.modelScopeHint(scope)
                assertTrue("hint for $agent/$scope should be non-blank", hint.isNotBlank())
                assertFalse("hint for $agent/$scope leaked defensive jargon: $hint", hint.contains("不改电脑"))
                assertFalse("hint for $agent/$scope leaked verbose prefix: $hint", hint.contains("仅手机端"))
            }
        }
        assertFalse(SessionCapabilities.scopeDescription("gateway").contains("不改电脑"))
    }
}
