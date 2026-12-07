package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BacklogModelsTest {

    @Test
    fun issuesParseSortBySeverityAndSeparateClosedItems() {
        val payload = JSONObject().put(
            "items",
            JSONArray()
                .put(JSONObject().put("id", "ISS-002").put("project", "agent-pocket").put("title", "微调间距").put("severity", "p2").put("status", "open"))
                .put(JSONObject().put("id", "ISS-001").put("project", "agent-pocket").put("title", "Codex 子代理空条目").put("severity", "p0").put("status", "in_batch").put("batch_id", "BATCH-001"))
                .put(JSONObject().put("id", "ISS-003").put("project", "agent-pocket").put("title", "已修问题").put("severity", "p1").put("status", "closed"))
        )
        val parsed = BacklogModels.parseIssues(payload)
        assertEquals(3, parsed.size)

        val active = BacklogModels.filterAndSortIssues(parsed, "active")
        assertEquals(listOf("ISS-001", "ISS-002"), active.map { it.id })
        assertEquals("P0 阻断", active.first().severityLabel())
        assertEquals("已入批次", active.first().statusLabel())

        val closed = BacklogModels.filterAndSortIssues(parsed, "closed")
        assertEquals(listOf("ISS-003"), closed.map { it.id })
    }

    @Test
    fun ideasStaySeparateFromIssuesAndFilterCleanly() {
        val payload = JSONObject().put(
            "items",
            JSONArray()
                .put(JSONObject().put("id", "IDEA-001").put("project", "agent-pocket").put("title", "按段落折叠工具输出").put("status", "inbox").put("tags", JSONArray().put("阅读")))
                .put(JSONObject().put("id", "IDEA-002").put("project", "agent-pocket").put("title", "旧脑洞").put("status", "parked"))
        )
        val parsed = BacklogModels.parseIdeas(payload)
        assertEquals(2, parsed.size)
        assertEquals(listOf("IDEA-001"), BacklogModels.filterIdeas(parsed, "active").map { it.id })
        assertEquals(listOf("IDEA-002"), BacklogModels.filterIdeas(parsed, "parked").map { it.id })
        assertFalse(parsed[1].isActiveIdea())
    }

    @Test
    fun batchTrainComputesL1ProgressAndHubSummaryCounts() {
        val batchJson = JSONObject().put(
            "items",
            JSONArray().put(
                JSONObject()
                    .put("id", "BATCH-001")
                    .put("project", "agent-pocket")
                    .put("title", "重构后首轮修复列车")
                    .put("status", "developing")
                    .put("issue_ids", JSONArray().put("ISS-001").put("ISS-002"))
                    .put("l1_checks", JSONObject().put("ISS-001", JSONObject().put("passed", true)))
                    .put("l2_gate", JSONObject().put("status", "pending"))
            )
        )
        val batches = BacklogModels.parseBatches(batchJson)
        assertEquals(1, batches.size)
        assertEquals(0.5f, batches.first().l1ProgressRatio(), 0.001f)
        assertEquals("L2 待冻结触发", batches.first().l2Label())

        val missionsJson = JSONObject()
            .put(
                "missions",
                JSONArray().put(
                    JSONObject()
                        .put("mission_id", "swarm-1")
                        .put("title", "测试编队")
                        .put("state", "working")
                        .put(
                            "members",
                            JSONArray().put(
                                JSONObject()
                                    .put("member_id", "T-1")
                                    .put("title", "工蜂 1")
                                    .put("role", "worker")
                                    .put("platform", "codex")
                                    .put("state", "working")
                                    .put("usage", JSONObject().put("tokens_used", 100000).put("max_tokens", 500000))
                            )
                        )
                )
            )
            .put("alerts", JSONArray().put(JSONObject().put("alert_id", "A-1").put("kind", "pending_approval").put("severity", "warn").put("title", "等待审批").put("acked", false)))

        val snapshot = BacklogModels.parseMissionsResponse(missionsJson)
        val state = BacklogModels.ProjectHubState(
            issues = listOf(BacklogModels.IssueItem(id = "ISS-001", project = "agent-pocket", title = "Bug", severity = "p0", status = "open")),
            ideas = listOf(BacklogModels.IdeaItem(id = "IDEA-001", project = "agent-pocket", title = "Idea", status = "inbox")),
            batches = batches,
            missions = snapshot.missions,
            missionSummary = snapshot.summary,
            swarmAlerts = snapshot.alerts
        )
        val summary = state.summary()
        assertEquals(1, summary.openIssues)
        assertEquals(1, summary.p0Issues)
        assertEquals(1, summary.activeBatches)
        assertEquals(1, summary.activeIdeas)
        assertEquals(1, summary.activeSwarmWorkers)
        assertEquals(1, summary.workingMembers)
        assertEquals(1, summary.activeAlerts)
        assertTrue(state.missions.first().members.first().budgetRatio()!! in 0.19f..0.21f)
    }

    @Test
    fun pocketRelayPermitsFrozenWorkbenchPostRoutesAndExtractsOperationId() {
        val allowed = listOf(
            "/api/workbench/issues",
            "/api/workbench/ideas",
            "/api/workbench/batches",
            "/api/workbench/ideas/IDEA-001/promote",
            "/api/workbench/batches/BATCH-001/issues",
            "/api/workbench/batches/BATCH-001/l1",
            "/api/workbench/batches/BATCH-001/freeze",
            "/api/workbench/batches/BATCH-001/verify",
            "/api/workbench/batches/BATCH-001/release",
            "/api/workbench/missions/swarm-1/settle",
            "/api/workbench/missions/swarm-1/halt",
            "/api/agents/sessions/lumi%3Amain/stop",
            "/api/agents/sessions/lumi:main/stop",
            "/api/agents/sessions/codex%3A01a21222-fd31-7943-aad0-c5f5de4e1501/stop",
            "/api/agents/sessions/antigravity%3A7242ac81-ec9a-4667-b45c-dbb728f34b88/stop"
        )
        for (route in allowed) {
            assertTrue("Expected relay POST allowed for $route", PocketRelay.isAllowedPostTarget(route))
        }
        assertFalse(PocketRelay.isAllowedPostTarget("/api/workbench/swarm/abort"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/workbench/unknown"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/workbench/issues?x=1"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/workbench/swarm/spawn"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio%3Aabc/stop"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/lumi%3Amain/stop?x=1"))

        assertEquals("op-snake-1", PocketRelay.extractPostOperationId(JSONObject().put("operation_id", "op-snake-1")))
        assertEquals(
            "op-camel-1",
            PocketRelay.extractPostOperationId(
                JSONObject().put("operationId", "op-camel-1").put("operation_id", "op-snake-1")
            )
        )
    }

    @Test
    fun issuesParseSessionBindingsAndHonestlyReportUnassignedState() {
        val assigned = BacklogModels.parseIssue(
            JSONObject()
                .put("id", "ISS-011")
                .put("project", "agent-pocket")
                .put("title", "队列卡死")
                .put("status", "in_batch")
                .put("coordinator_session_id", "antigravity:7242ac81-ec9a-4667-b45c-dbb728f34b88")
                .put("coordinator_label", "统筹·主窗口")
                .put("assignee_session_id", "codex:01a21222-fd31-7943-aad0-c5f5de4e1501")
                .put("assignee_label", "Codex·网关")
                .put("dispatch_state", "in_progress")
        )!!
        assertEquals("antigravity:7242ac81-ec9a-4667-b45c-dbb728f34b88", assigned.coordinatorSessionId)
        assertEquals("codex:01a21222-fd31-7943-aad0-c5f5de4e1501", assigned.assigneeSessionId)
        assertEquals("in_progress", assigned.effectiveDispatchState())
        assertEquals("处理中", assigned.dispatchBadgeLabel())

        // Round-trip serialization preserves session bindings
        val roundTripped = BacklogModels.parseIssue(BacklogModels.issueToJson(assigned))!!
        assertEquals(assigned.coordinatorSessionId, roundTripped.coordinatorSessionId)
        assertEquals(assigned.assigneeSessionId, roundTripped.assigneeSessionId)
        assertEquals(assigned.dispatchState, roundTripped.dispatchState)

        // Missing assignee_session_id honestly falls back to unassigned even if dispatch_state claims assigned
        val unassigned = BacklogModels.parseIssue(
            JSONObject()
                .put("id", "ISS-099")
                .put("project", "agent-pocket")
                .put("title", "新发现的问题")
                .put("status", "open")
                .put("dispatch_state", "in_progress")
        )!!
        assertEquals("unassigned", unassigned.effectiveDispatchState())
        assertEquals("未分配 · 待接取", unassigned.dispatchBadgeLabel())

        assertEquals("AGY · 7242ac81", BacklogModels.shortSessionTag("antigravity:7242ac81-ec9a-4667-b45c-dbb728f34b88"))
        assertEquals("Codex · 01a21222", BacklogModels.shortSessionTag("codex:01a21222-fd31-7943-aad0-c5f5de4e1501"))
    }

    @Test
    fun fallbackSessionWritableAllowsAntigravityAndCodexWhileKeepingAiStudioReadOnly() {
        assertTrue(WorkbenchDirectoryController.isFallbackAgentWritable("antigravity"))
        assertTrue(WorkbenchDirectoryController.isFallbackAgentWritable("codex"))
        assertTrue(WorkbenchDirectoryController.isFallbackAgentWritable("lumi"))
        assertFalse(WorkbenchDirectoryController.isFallbackAgentWritable("aistudio"))
    }

    @Test
    fun stableOperationIdRoundTripsOnIssueAndIdea() {
        val issue = BacklogModels.IssueItem(
            id = "LOCAL-ISS-ABCD12",
            project = "agent-pocket",
            title = "离线快记问题",
            severity = "p1",
            status = "open",
            localPending = true,
            operationId = "mob-iss-0123456789abcdef"
        )
        val issueJson = BacklogModels.issueToJson(issue)
        assertEquals("mob-iss-0123456789abcdef", issueJson.optString("operation_id"))
        val parsedIssue = BacklogModels.parseIssue(issueJson)!!
        assertEquals("mob-iss-0123456789abcdef", parsedIssue.operationId)
        assertTrue(parsedIssue.localPending)

        // CamelCase operationId compatibility
        val camelIssue = BacklogModels.parseIssue(
            JSONObject()
                .put("id", "ISS-101")
                .put("title", "兼容字段")
                .put("operationId", "mob-iss-camel-1")
        )!!
        assertEquals("mob-iss-camel-1", camelIssue.operationId)

        val idea = BacklogModels.IdeaItem(
            id = "LOCAL-IDEA-EF9876",
            project = "agent-pocket",
            title = "离线快记灵感",
            notes = "先记下来",
            tags = listOf("蜂群"),
            status = "inbox",
            localPending = true,
            operationId = "mob-idea-fedcba9876543210"
        )
        val ideaJson = BacklogModels.ideaToJson(idea)
        assertEquals("mob-idea-fedcba9876543210", ideaJson.optString("operation_id"))
        val parsedIdea = BacklogModels.parseIdea(ideaJson)!!
        assertEquals("mob-idea-fedcba9876543210", parsedIdea.operationId)
        assertTrue(parsedIdea.localPending)
    }

    @Test
    fun swarmAlertsParseNestedPayloadAndCursor() {
        val root = JSONObject()
            .put("next_cursor", 51)
            .put(
                "alerts",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("alert_id", "A-NESTED")
                            .put("kind", "budget_warning")
                            .put("severity", "warn")
                            .put("change_id", "T-WD-1")
                            .put("created_at", "2026-11-26T08:01:00Z")
                            .put(
                                "payload",
                                JSONObject()
                                    .put("title", "[budget_warning] 工蜂1 (T-WD-1)")
                                    .put("detail", "Token 消耗已达 120000/400000")
                            )
                    )
                    .put(
                        JSONObject()
                            .put("alert_id", "A-MSG")
                            .put("kind", "stalled")
                            .put("created_at", "2026-11-26T08:02:00Z")
                            .put("payload", JSONObject().put("message", "运行静默已达 320s"))
                    )
                    .put(
                        JSONObject()
                            .put("alert_id", "A-REASON")
                            .put("kind", "session_lost")
                            .put("created_at", "2026-11-26T08:03:00Z")
                            .put("payload", JSONObject().put("reason", "连续 3 次不可达"))
                    )
                    .put(
                        JSONObject()
                            .put("alert_id", "A-TOP")
                            .put("kind", "pending_approval")
                            .put("title", "顶层标题")
                            .put("detail", "顶层详情")
                            .put("created_at", "2026-11-26T08:04:00Z")
                    )
            )

        assertEquals("51", BacklogModels.parseSwarmAlertsCursor(root))
        assertEquals("88", BacklogModels.parseSwarmAlertsCursor(JSONObject().put("nextCursor", "88")))
        assertNull(BacklogModels.parseSwarmAlertsCursor(JSONObject().put("next_cursor", JSONObject.NULL)))

        val alerts = BacklogModels.parseSwarmAlerts(root)
        assertEquals(4, alerts.size)
        assertEquals("[budget_warning] 工蜂1 (T-WD-1)", alerts[0].title)
        assertEquals("Token 消耗已达 120000/400000", alerts[0].detail)
        assertEquals("stalled", alerts[1].title)
        assertEquals("运行静默已达 320s", alerts[1].detail)
        assertEquals("连续 3 次不可达", alerts[2].detail)
        assertEquals("顶层标题", alerts[3].title)
        assertEquals("顶层详情", alerts[3].detail)
    }

    @Test
    fun mergeSwarmAlertsDeduplicatesSortsNewestFirstAndCapsAt200() {
        val existing = (1..150).map { i ->
            BacklogModels.SwarmAlertItem(
                alertId = "A-%03d".format(i),
                kind = "warn",
                title = "Old $i",
                createdAt = "2026-11-26T07:%02d:%02dZ".format(i / 60, i % 60),
                acked = false
            )
        }
        val incoming = (140..220).map { i ->
            BacklogModels.SwarmAlertItem(
                alertId = "A-%03d".format(i),
                kind = "warn",
                title = "New $i",
                createdAt = "2026-11-26T07:%02d:%02dZ".format(i / 60, i % 60),
                acked = (i == 145)
            )
        }
        val merged = BacklogModels.mergeSwarmAlerts(existing, incoming)
        assertEquals(200, merged.size)
        assertEquals("A-220", merged.first().alertId)
        assertEquals("A-021", merged.last().alertId)
        val updated145 = merged.first { it.alertId == "A-145" }
        assertEquals("New 145", updated145.title)
        assertTrue(updated145.acked)
    }

    @Test
    fun pocketRelayMissionsPostRoutesAllowSettleAndHaltAndRejectUnsafeOrLegacyTargets() {
        val allowed = listOf(
            "/api/workbench/missions/swarm-1/settle",
            "/api/workbench/missions/swarm-1/halt",
            "/api/workbench/missions/swarm-arch-review-20261126/settle",
            "/api/workbench/missions/native--antigravity--7242ac81/halt",
            "/api/workbench/missions/standalone--agent-pocket/settle",
            "/api/workbench/missions/m_123-ABC/halt"
        )
        for (route in allowed) {
            assertTrue("Expected relay POST allowed for $route", PocketRelay.isAllowedPostTarget(route))
        }

        val rejected = listOf(
            "/api/workbench/swarm/abort",
            "/api/workbench/missions/bad:id/halt",
            "/api/workbench/missions/standalone:agent-pocket/settle",
            "/api/workbench/missions/native:codex:1/halt",
            "/api/workbench/missions/swarm-arch/settle?archive=1",
            "/api/workbench/missions/swarm-arch/halt?force=true",
            "/api/workbench/missions/swarm-1/dispatch",
            "/api/workbench/missions/swarm-1/send",
            "/api/workbench/missions/swarm-arch/dispatch",
            "/api/workbench/missions/swarm-arch/send",
            "/api/workbench/missions/swarm-arch/members/w1/send",
            "/api/workbench/missions/swarm-arch/members/w1/halt"
        )
        for (route in rejected) {
            assertFalse("Expected relay POST rejected for $route", PocketRelay.isAllowedPostTarget(route))
        }
    }

    @Test
    fun formatCompactTokensFormatsRangesCleanly() {
        assertEquals("", BacklogModels.formatCompactTokens(0L))
        assertEquals("", BacklogModels.formatCompactTokens(-10L))
        assertEquals("850", BacklogModels.formatCompactTokens(850L))
        assertEquals("1k", BacklogModels.formatCompactTokens(1_000L))
        assertEquals("1.4k", BacklogModels.formatCompactTokens(1_400L))
        assertEquals("142k", BacklogModels.formatCompactTokens(142_000L))
        assertEquals("1.2M", BacklogModels.formatCompactTokens(1_200_000L))
        assertEquals("2M", BacklogModels.formatCompactTokens(2_000_000L))
    }

    @Test
    fun parseMissionsResponseParsesFourStatesHeadlineNullActionsAndSummary() {
        val payload = JSONObject()
            .put("next_cursor", "99")
            .put(
                "summary",
                JSONObject()
                    .put("working_members", 1)
                    .put("standby_members", 2)
                    .put("attention_members", 1)
                    .put("ended_missions", 1)
                    .put("total_tokens", 850_000L)
            )
            .put(
                "missions",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("mission_id", "swarm-arch-review-20261126")
                            .put("title", "全局架构重审")
                            .put("project", "agent-pocket")
                            .put("coordinator_session_key", "antigravity:coord-1")
                            .put("state", "standby")
                            .put("counts", JSONObject().put("total", 2).put("working", 0).put("standby", 2).put("attention", 0).put("ended", 0))
                            .put("total_tokens", 323_000L)
                            .put("total_calls", 42)
                            .put("can_settle_all", true)
                            .put("eligible_settle_count", 2)
                            .put("updated_at", "2026-11-26T08:40:00Z")
                            .put(
                                "members",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("member_id", "arch-1")
                                            .put("title", "架构师-1 · 分层边界")
                                            .put("role", "reviewer")
                                            .put("origin", "native_subagent")
                                            .put("platform", "antigravity")
                                            .put("session_key", "antigravity:sub-1")
                                            .put("state", "standby")
                                            .put("state_reason", "awaiting_settle")
                                            .put("outcome", "delivered")
                                            .put("headline", "已产出 arch-1-boundaries.md")
                                            .put("artifact_ref", "docs/tests/arch-1-boundaries.md")
                                            .put(
                                                "usage",
                                                JSONObject()
                                                    .put("tokens_used", 142_000L)
                                                    .put("max_tokens", 400_000L)
                                                    .put("calls_total", 19)
                                                    .put("model", "gemini-3-pro")
                                                    .put("thinking", "high")
                                            )
                                            .put("actions", JSONArray().put("view").put("send").put("settle"))
                                            .put(
                                                "technical",
                                                JSONObject()
                                                    .put("change_id", "arch-1")
                                                    .put("lease_status", "active")
                                                    .put("session_status", "idle")
                                                    .put("write_scope", JSONArray().put("docs/"))
                                            )
                                    )
                                    .put(
                                        JSONObject()
                                            .put("member_id", "arch-2")
                                            .put("title", "架构师-2 · 写锁")
                                            .put("role", "worker")
                                            .put("origin", "agentbus")
                                            .put("platform", "codex")
                                            .put("session_key", "codex:sub-2")
                                            .put("state", "standby")
                                            .put("state_reason", "awaiting_settle")
                                            .put("headline", JSONObject.NULL)
                                            .put("usage", JSONObject().put("tokens_used", 181_000L).put("max_tokens", 300_000L))
                                            .put("actions", JSONArray().put("view").put("send").put("settle"))
                                            .put("technical", JSONObject().put("branch", "swarm/arch-2"))
                                    )
                            )
                    )
                    .put(
                        JSONObject()
                            .put("mission_id", "native--codex--root1")
                            .put("title", "热修链路排查")
                            .put("state", "attention")
                            .put("counts", JSONObject().put("total", 2).put("working", 1).put("standby", 0).put("attention", 1).put("ended", 0))
                            .put("total_tokens", 21_000L)
                            .put("can_settle_all", false)
                            .put("updated_at", "2026-11-26T08:45:00Z")
                            .put(
                                "members",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("member_id", "fix-1")
                                            .put("title", "急停校验工蜂")
                                            .put("role", "worker")
                                            .put("state", "attention")
                                            .put("state_reason", "stop_pending")
                                            .put("headline", "已发急停，等待平台确认停止")
                                            .put("actions", JSONArray().put("view").put("retry_halt"))
                                    )
                                    .put(
                                        JSONObject()
                                            .put("member_id", "fix-2")
                                            .put("title", "日志追踪")
                                            .put("role", "subagent")
                                            .put("state", "working")
                                            .put("state_reason", "background_waiting")
                                            .put("headline", "等待后台定时或子代理返回")
                                            .put("actions", JSONArray().put("view").put("send").put("halt"))
                                    )
                            )
                    )
                    .put(
                        JSONObject()
                            .put("mission_id", "audit-20261125")
                            .put("title", "历史审计")
                            .put("state", "ended")
                            .put("counts", JSONObject().put("total", 3).put("working", 0).put("standby", 0).put("attention", 0).put("ended", 3))
                            .put("total_tokens", 506_000L)
                            .put("updated_at", "2026-11-25T10:00:00Z")
                            .put(
                                "members",
                                JSONArray().put(
                                    JSONObject()
                                        .put("member_id", "old-1")
                                        .put("title", "旧成员")
                                        .put("state", "ended")
                                        .put("state_reason", "completed")
                                        .put("actions", JSONArray().put("view"))
                                )
                            )
                    )
            )
            .put("alerts", JSONArray())

        val snapshot = BacklogModels.parseMissionsResponse(payload)
        assertEquals("99", snapshot.nextCursor)
        assertEquals(1, snapshot.summary.workingMembers)
        assertEquals(2, snapshot.summary.standbyMembers)
        assertEquals(1, snapshot.summary.attentionMembers)
        assertEquals(1, snapshot.summary.endedMissions)
        assertEquals(850_000L, snapshot.summary.totalTokens)
        assertEquals(3, snapshot.missions.size)

        // Sorted: attention -> standby -> ended
        assertEquals("native--codex--root1", snapshot.missions[0].missionId)
        assertEquals("swarm-arch-review-20261126", snapshot.missions[1].missionId)
        assertEquals("audit-20261125", snapshot.missions[2].missionId)
        assertTrue(snapshot.missions[2].isEnded)

        val standbyMission = snapshot.missions[1]
        assertTrue(standbyMission.canSettleAll)
        assertEquals(2, standbyMission.eligibleSettleCount)
        assertTrue(standbyMission.hasCodeWorkerToSettle())
        assertFalse(standbyMission.hasCodeWorkerToSettle(listOf("arch-1")))
        assertTrue(standbyMission.hasCodeWorkerToSettle(listOf("arch-2")))

        val m1 = standbyMission.members[0]
        assertEquals("已产出 arch-1-boundaries.md", m1.headline)
        assertEquals("待命", m1.stateLabel())
        assertEquals("可结项", m1.stateReasonLabel())
        assertEquals("独立评审", m1.roleLabel())
        assertEquals("原生子代理", m1.originLabel())
        assertFalse(m1.isCodeWorker())
        assertEquals(listOf("view", "send", "settle"), m1.actions)
        assertEquals(listOf("docs/"), m1.writeScope)

        val m2 = standbyMission.members[1]
        assertNull(m2.headline)
        assertTrue(m2.isCodeWorker())
        assertEquals("swarm/arch-2", m2.branch)
        assertTrue(m2.budgetRatio()!! in 0.60f..0.61f)

        val attnMember = snapshot.missions[0].members[0]
        assertEquals("需介入", attnMember.stateLabel())
        assertEquals("待停确认", attnMember.stateReasonLabel())
        assertTrue(attnMember.hasAction("retry_halt"))

        val workMember = snapshot.missions[0].members[1]
        assertEquals("工作中", workMember.stateLabel())
        assertEquals("后台待唤醒", workMember.stateReasonLabel())

        // ProjectHubState.summary() 4-state mapping
        val hubState = BacklogModels.ProjectHubState(
            missions = snapshot.missions,
            missionSummary = snapshot.summary
        )
        val hubSummary = hubState.summary()
        assertEquals(1, hubSummary.workingMembers)
        assertEquals(2, hubSummary.standbyMembers)
        assertEquals(1, hubSummary.attentionMembers)
        assertEquals(1, hubSummary.endedMissions)
        assertEquals(2, hubSummary.activeSwarmWorkers)
    }

    @Test
    fun parseMissionSettleAndHaltReceiptsHandlePartialAndUnconfirmedStop() {
        val partialSettleJson = JSONObject()
            .put("ok", true)
            .put("status", "partial")
            .put("partial", true)
            .put(
                "settled",
                JSONArray()
                    .put(JSONObject().put("member_id", "worker-1").put("outcome", "landed"))
                    .put(JSONObject().put("member_id", "reviewer-1").put("outcome", "completed"))
            )
            .put(
                "failed",
                JSONArray().put(
                    JSONObject()
                        .put("member_id", "worker-2")
                        .put("code", "merge_conflict")
                        .put("message", "合入冲突：apm/api/swarm_routes.py")
                )
            )
            .put("skipped", JSONArray())
            .put(
                "mission",
                JSONObject()
                    .put("mission_id", "swarm-arch-review-20261126")
                    .put("title", "全局架构重审")
                    .put("state", "attention")
                    .put("counts", JSONObject().put("total", 3).put("working", 0).put("standby", 0).put("attention", 1).put("ended", 2))
            )

        val settleReceipt = BacklogModels.parseMissionSettleReceipt(partialSettleJson)
        assertEquals("partial", settleReceipt.status)
        assertTrue(settleReceipt.partial)
        assertEquals(2, settleReceipt.settledCount)
        assertEquals(1, settleReceipt.failedCount)
        assertEquals(0, settleReceipt.skippedCount)
        assertEquals("合入冲突：apm/api/swarm_routes.py", settleReceipt.failedSummary)
        assertEquals("attention", settleReceipt.mission?.state)

        val haltUnconfirmedJson = JSONObject()
            .put("ok", true)
            .put("stop_confirmed", false)
            .put("effective", "queue_only")
            .put("state", "attention")
            .put("state_reason", "stop_pending")
            .put("detail", "antigravity stop is queue_only")
            .put(
                "mission",
                JSONObject()
                    .put("mission_id", "native--antigravity--root1")
                    .put("title", "原生蜂群")
                    .put("state", "attention")
            )

        val haltReceipt = BacklogModels.parseMissionHaltReceipt(haltUnconfirmedJson)
        assertTrue(haltReceipt.ok)
        assertFalse(haltReceipt.stopConfirmed)
        assertEquals("queue_only", haltReceipt.effective)
        assertEquals("attention", haltReceipt.state)
        assertEquals("stop_pending", haltReceipt.stateReason)
        assertEquals("antigravity stop is queue_only", haltReceipt.detail)
        assertEquals("native--antigravity--root1", haltReceipt.mission?.missionId)
    }

    @Test
    fun projectHubStateTracksPerSectionErrorsAndPreservesCachedSummary() {
        val cachedMission = BacklogModels.MissionItem(
            missionId = "swarm-1",
            title = "隔离验证编队",
            state = "attention",
            counts = BacklogModels.MissionCounts(total = 2, working = 1, standby = 0, attention = 1, ended = 0),
            totalTokens = 60_000L
        )
        val endedMission = BacklogModels.MissionItem(
            missionId = "swarm-0",
            title = "已结主题",
            state = "ended",
            counts = BacklogModels.MissionCounts(total = 1, working = 0, standby = 0, attention = 0, ended = 1),
            totalTokens = 20_000L
        )
        val hubState = BacklogModels.ProjectHubState(
            issues = listOf(
                BacklogModels.IssueItem(id = "ISS-1", project = "agent-pocket", title = "P0 缺陷", severity = "p0", status = "open")
            ),
            ideas = listOf(
                BacklogModels.IdeaItem(id = "IDEA-1", project = "agent-pocket", title = "新灵感", status = "inbox")
            ),
            missions = listOf(cachedMission, endedMission),
            sectionErrors = mapOf(
                BacklogModels.SECTION_MISSIONS to "本机 APM 服务(:8766)响应超时"
            ),
            sectionSyncedMs = mapOf(
                BacklogModels.SECTION_ISSUES to 1_700_000_000_000L,
                BacklogModels.SECTION_IDEAS to 1_700_000_000_000L,
                BacklogModels.SECTION_BATCHES to 1_700_000_000_000L
            ),
            remoteAvailable = true,
            statusHint = "部分模块同步失败：蜂群 · 本机 APM 服务(:8766)响应超时"
        )

        assertTrue(hubState.hasAnySectionError())
        assertEquals("本机 APM 服务(:8766)响应超时", hubState.sectionError(BacklogModels.SECTION_MISSIONS))
        assertNull(hubState.sectionError(BacklogModels.SECTION_ISSUES))
        assertNull(hubState.sectionError(BacklogModels.SECTION_IDEAS))
        assertNull(hubState.sectionError(BacklogModels.SECTION_BATCHES))
        assertEquals(2, hubState.effectiveMissions().size)

        val summary = hubState.summary()
        assertEquals(1, summary.openIssues)
        assertEquals(1, summary.p0Issues)
        assertEquals(1, summary.activeIdeas)
        assertEquals(1, summary.workingMembers)
        assertEquals(0, summary.standbyMembers)
        assertEquals(1, summary.attentionMembers)
        assertEquals(2, summary.activeSwarmWorkers)
        assertEquals(1, summary.endedMissions)
        assertEquals(80_000L, hubState.effectiveMissionSummary().totalTokens)
    }

    @Test
    fun parseMissionSettleReceiptPreservesStructuredPerMemberItems() {
        val res = JSONObject()
            .put("ok", true)
            .put("status", "partial")
            .put("partial", true)
            .put(
                "settled",
                JSONArray().put(
                    JSONObject()
                        .put("member_id", "worker-1")
                        .put("title", "工蜂-1")
                        .put("outcome", "landed")
                )
            )
            .put(
                "failed",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("member_id", "worker-2")
                            .put("title", "工蜂-2")
                            .put("code", "merge_conflict")
                            .put("message", "合入冲突：BacklogController.kt")
                    )
                    .put(
                        JSONObject()
                            .put("memberId", "worker-3")
                            .put("label", "工蜂-3")
                            .put("code", "dirty_worktree")
                            .put("detail", "工作区存在未提交改动")
                    )
            )
            .put(
                "skipped",
                JSONArray().put(
                    JSONObject()
                        .put("member_id", "reviewer-1")
                        .put("title", "评审-1")
                        .put("message", "已结项")
                )
            )

        val receipt = BacklogModels.parseMissionSettleReceipt(res)
        assertEquals("partial", receipt.status)
        assertTrue(receipt.partial)
        assertEquals(1, receipt.settledCount)
        assertEquals(2, receipt.failedCount)
        assertEquals(1, receipt.skippedCount)

        assertEquals(1, receipt.settledItems.size)
        assertEquals("worker-1", receipt.settledItems[0].memberId)
        assertEquals("工蜂-1", receipt.settledItems[0].title)
        assertEquals("landed", receipt.settledItems[0].status)

        assertEquals(2, receipt.failedItems.size)
        assertEquals("worker-2", receipt.failedItems[0].memberId)
        assertEquals("工蜂-2", receipt.failedItems[0].title)
        assertEquals("merge_conflict", receipt.failedItems[0].code)
        assertEquals("合入冲突：BacklogController.kt", receipt.failedItems[0].message)

        assertEquals("worker-3", receipt.failedItems[1].memberId)
        assertEquals("工蜂-3", receipt.failedItems[1].title)
        assertEquals("dirty_worktree", receipt.failedItems[1].code)
        assertEquals("工作区存在未提交改动", receipt.failedItems[1].message)

        assertEquals(1, receipt.skippedItems.size)
        assertEquals("reviewer-1", receipt.skippedItems[0].memberId)
        assertEquals("评审-1", receipt.skippedItems[0].title)
    }

    @Test
    fun parseMissionHaltReceiptDoesNotAssumeConfirmedWhenEvidenceIsAbsent() {
        // Both stop_confirmed and results/halted absent -> must be false
        val emptyOk = BacklogModels.parseMissionHaltReceipt(JSONObject().put("ok", true))
        assertFalse(emptyOk.stopConfirmed)

        // Empty results array without top-level stop_confirmed -> must be false
        val emptyResults = BacklogModels.parseMissionHaltReceipt(
            JSONObject().put("ok", true).put("results", JSONArray())
        )
        assertFalse(emptyResults.stopConfirmed)

        // Non-empty results item omitting stop_confirmed -> must be false
        val missingItemConfirm = BacklogModels.parseMissionHaltReceipt(
            JSONObject()
                .put("ok", true)
                .put("results", JSONArray().put(JSONObject().put("member_id", "w-1")))
        )
        assertFalse(missingItemConfirm.stopConfirmed)

        // Explicit top-level stop_confirmed=true -> true
        val explicitTop = BacklogModels.parseMissionHaltReceipt(
            JSONObject().put("ok", true).put("stop_confirmed", true)
        )
        assertTrue(explicitTop.stopConfirmed)

        // Explicit per-item stop_confirmed=true for all items -> true
        val explicitItems = BacklogModels.parseMissionHaltReceipt(
            JSONObject()
                .put("ok", true)
                .put(
                    "results",
                    JSONArray().put(JSONObject().put("member_id", "w-1").put("stop_confirmed", true))
                )
        )
        assertTrue(explicitItems.stopConfirmed)
    }

    @Test
    fun batchToJsonAndParseBatchRoundTripsL2VerdictAndL3ReleaseFields() {
        val serverPayload = JSONObject()
            .put("id", "BATCH-009")
            .put("project", "agent-pocket")
            .put("title", "R2 审查修复列车")
            .put("status", "failed")
            .put("issue_ids", JSONArray().put("ISS-101").put("ISS-102"))
            .put(
                "l1_checks",
                JSONObject()
                    .put("ISS-101", JSONObject().put("passed", true))
                    .put("ISS-102", JSONObject().put("passed", true))
            )
            .put("l2_gate", JSONObject().put("status", "passed").put("review_verdict", "approved"))
            .put("l3_smoke", JSONObject().put("status", "failed").put("release_version", "v1.4.2-rc1"))
            .put("updated_at", "2026-11-26T12:00:00Z")

        val parsed = BacklogModels.parseBatch(serverPayload)!!
        assertEquals("passed", parsed.l2Status)
        assertEquals("approved", parsed.l2ReviewVerdict)
        assertEquals("复审通过", parsed.l2VerdictLabel())
        assertEquals("failed", parsed.l3Status)
        assertEquals("v1.4.2-rc1", parsed.l3ReleaseVersion)
        assertEquals("L3 失败 (v1.4.2-rc1)", parsed.l3Label())

        val cachedJson = BacklogModels.batchToJson(parsed)
        assertEquals("approved", cachedJson.optString("l2_review_verdict"))
        assertEquals("failed", cachedJson.optString("l3_status"))
        assertEquals("v1.4.2-rc1", cachedJson.optString("l3_release_version"))

        val restored = BacklogModels.parseBatch(cachedJson)!!
        assertEquals(parsed.id, restored.id)
        assertEquals(parsed.l1PassedCount, restored.l1PassedCount)
        assertEquals(parsed.l2Status, restored.l2Status)
        assertEquals(parsed.l2ReviewVerdict, restored.l2ReviewVerdict)
        assertEquals(parsed.l3Status, restored.l3Status)
        assertEquals(parsed.l3ReleaseVersion, restored.l3ReleaseVersion)
    }

    @Test
    fun pendingIdeaStatusOverlayStaleMissionsEpochGuardAndLocalHaltFallbackWorkCleanly() {
        // 1. Pending Idea status overlay survives remote refresh & JSON cache round-trip
        val remoteIdeas = listOf(
            BacklogModels.IdeaItem(id = "IDEA-10", project = "agent-pocket", title = "语音快捷记事", status = "inbox"),
            BacklogModels.IdeaItem(id = "IDEA-11", project = "agent-pocket", title = "夜间主题", status = "exploring")
        )
        val pendingMap = mapOf("IDEA-10" to "parked")
        val cacheRoot = JSONObject().put(
            "pending_idea_status_updates",
            BacklogModels.pendingIdeaStatusUpdatesToJson(pendingMap)
        )
        val restoredPending = BacklogModels.parsePendingIdeaStatusUpdates(cacheRoot)
        assertEquals(pendingMap, restoredPending)

        val overlaid = BacklogModels.applyPendingIdeaStatusOverlay(remoteIdeas, restoredPending)
        assertEquals("parked", overlaid.first { it.id == "IDEA-10" }.status)
        assertEquals("exploring", overlaid.first { it.id == "IDEA-11" }.status)

        // 2. missionsEpoch stale-refresh guard keeps newer write-updated state when epoch moved
        val newerMission = BacklogModels.MissionItem(
            missionId = "swarm-1",
            title = "主任务",
            state = "attention",
            counts = BacklogModels.MissionCounts(total = 1, working = 0, standby = 0, attention = 1, ended = 0)
        )
        val newerSummary = BacklogModels.computeMissionSummary(listOf(newerMission))
        val staleSnapshot = BacklogModels.MissionsSnapshot(
            summary = BacklogModels.MissionSummary(workingMembers = 1),
            missions = listOf(
                BacklogModels.MissionItem(
                    missionId = "swarm-1",
                    title = "主任务",
                    state = "working",
                    counts = BacklogModels.MissionCounts(total = 1, working = 1, standby = 0, attention = 0, ended = 0)
                )
            ),
            alerts = emptyList(),
            nextCursor = "10"
        )
        val (keptMissions, keptSummary) = BacklogModels.resolveMissionsForRefresh(
            currentMissions = listOf(newerMission),
            currentSummary = newerSummary,
            fetchedSnapshot = staleSnapshot,
            refreshEpoch = 3L,
            latestEpoch = 4L
        )
        assertEquals("attention", keptMissions.first().state)
        assertEquals(1, keptSummary?.attentionMembers)

        // Matching epoch applies fresh snapshot
        val (appliedMissions, appliedSummary) = BacklogModels.resolveMissionsForRefresh(
            currentMissions = listOf(newerMission),
            currentSummary = newerSummary,
            fetchedSnapshot = staleSnapshot,
            refreshEpoch = 4L,
            latestEpoch = 4L
        )
        assertEquals("working", appliedMissions.first().state)
        assertEquals(1, appliedSummary?.workingMembers)

        // 3. Immediate local halt fallback marks targeted member attention/stop_pending with retry_halt
        val workingMission = BacklogModels.MissionItem(
            missionId = "swarm-2",
            title = "并发修复",
            state = "working",
            counts = BacklogModels.MissionCounts(total = 1, working = 1, standby = 0, attention = 0, ended = 0),
            members = listOf(
                BacklogModels.MissionMemberItem(
                    memberId = "w-1",
                    missionId = "swarm-2",
                    title = "工蜂-1",
                    state = "working",
                    actions = listOf("view", "halt")
                )
            )
        )
        val (haltedList, haltedSummary) = BacklogModels.applyLocalHaltStopPending(
            missions = listOf(workingMission),
            missionId = "swarm-2",
            memberIds = listOf("w-1"),
            detail = "等待平台确认停止"
        )
        assertEquals("attention", haltedList.first().state)
        assertEquals(1, haltedList.first().counts.attention)
        assertEquals(0, haltedList.first().counts.working)
        assertEquals("stop_pending", haltedList.first().members.first().stateReason)
        assertTrue(haltedList.first().members.first().hasAction("retry_halt"))
        assertFalse(haltedList.first().members.first().hasAction("halt"))
        assertEquals(1, haltedSummary.attentionMembers)
        assertEquals(0, haltedSummary.workingMembers)

        // 4. filterMissions separates active vs ended vs 4-state filters cleanly
        val endedMission = BacklogModels.MissionItem(missionId = "swarm-old", title = "已结", state = "ended")
        val all = listOf(haltedList.first(), workingMission.copy(missionId = "swarm-3"), endedMission)
        assertEquals(listOf("swarm-2", "swarm-3"), BacklogModels.filterMissions(all, "active").map { it.missionId })
        assertEquals(listOf("swarm-2"), BacklogModels.filterMissions(all, "attention").map { it.missionId })
        assertEquals(listOf("swarm-3"), BacklogModels.filterMissions(all, "working").map { it.missionId })
        assertEquals(listOf("swarm-old"), BacklogModels.filterMissions(all, "ended").map { it.missionId })
    }

    @Test
    fun prioritizeAndFilterMissionMembersHandles48SubagentsCleanly() {
        val members = buildList {
            for (i in 1..45) {
                add(
                    BacklogModels.MissionMemberItem(
                        memberId = "ended-$i",
                        missionId = "swarm-48",
                        title = "子代理 #$i",
                        state = "ended",
                        headline = if (i == 23) "分析大肥鱼流窜日志" else "已完成调研"
                    )
                )
            }
            add(BacklogModels.MissionMemberItem(memberId = "standby-1", missionId = "swarm-48", title = "待命工蜂", state = "standby"))
            add(BacklogModels.MissionMemberItem(memberId = "working-1", missionId = "swarm-48", title = "运行中工蜂", state = "working"))
            add(BacklogModels.MissionMemberItem(memberId = "attn-1", missionId = "swarm-48", title = "冲突工蜂", state = "attention"))
        }

        val prioritized = BacklogModels.prioritizeMissionMembers(members)
        assertEquals(48, prioritized.size)
        assertEquals("attn-1", prioritized[0].memberId)
        assertEquals("working-1", prioritized[1].memberId)
        assertEquals("standby-1", prioritized[2].memberId)
        assertEquals("ended-1", prioritized[3].memberId)

        val onlyWorking = BacklogModels.filterMissionMembers(members, stateFilter = "working", query = "")
        assertEquals(listOf("working-1"), onlyWorking.map { it.memberId })

        val searched = BacklogModels.filterMissionMembers(members, stateFilter = "all", query = "大肥鱼")
        assertEquals(listOf("ended-23"), searched.map { it.memberId })
    }

    @Test
    fun issueAndIdeaDraftsRoundTripAndDeduplicateAttachmentsCleanly() {
        val emptyIssue = BacklogModels.IssueDraft()
        assertFalse(emptyIssue.hasContent())

        val issueDraft = BacklogModels.IssueDraft(
            project = "cyberlife-pi",
            title = "  切出后草稿丢失  ",
            description = "第一行\n第二行  ",
            severity = "p0",
            module = "android/ui",
            attachments = listOf(
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-20261127-aaa",
                    name = "shot1.jpg",
                    mimeType = "image/jpeg",
                    size = 12345L,
                    isImage = true
                ),
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-20261127-aaa",
                    name = "dup.jpg",
                    mimeType = "image/jpeg",
                    size = 12345L,
                    isImage = true
                ),
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-20261127-bbb",
                    name = "trace.log",
                    mimeType = "text/plain",
                    size = 512L,
                    isImage = false
                )
            )
        )
        assertTrue(issueDraft.hasContent())
        val parsedIssue = BacklogModels.parseIssueDraft(BacklogModels.issueDraftToJson(issueDraft))
        assertEquals("cyberlife-pi", parsedIssue.project)
        assertEquals("  切出后草稿丢失  ", parsedIssue.title)
        assertEquals("第一行\n第二行  ", parsedIssue.description)
        assertEquals("p0", parsedIssue.severity)
        assertEquals("android/ui", parsedIssue.module)
        assertEquals(2, parsedIssue.attachments.size)
        assertEquals("att-20261127-aaa", parsedIssue.attachments[0].serverId)
        assertTrue(parsedIssue.attachments[0].isImage)
        assertEquals("att-20261127-bbb", parsedIssue.attachments[1].serverId)
        assertFalse(parsedIssue.attachments[1].isImage)

        val badSeverity = BacklogModels.parseIssueDraft(JSONObject().put("severity", "invalid"))
        assertEquals("p1", badSeverity.severity)
        assertEquals("agent-pocket", badSeverity.project)

        val emptyIdea = BacklogModels.IdeaDraft()
        assertFalse(emptyIdea.hasContent())

        val ideaDraft = BacklogModels.IdeaDraft(
            project = "AIProjectManager",
            title = "灵感草稿自动记忆",
            notes = "支持切出回看后再继续写\n保留换行",
            tags = "交互,视觉",
            attachments = listOf(
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-idea-001",
                    name = "mockup.png",
                    mimeType = "image/png",
                    size = 4096L,
                    isImage = true
                ),
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-idea-001",
                    name = "dup.png",
                    mimeType = "image/png",
                    size = 4096L,
                    isImage = true
                ),
                BacklogModels.IssueDraftAttachment(
                    serverId = "att-idea-002",
                    name = "spec.pdf",
                    mimeType = "application/pdf",
                    size = 8192L,
                    isImage = false
                )
            )
        )
        assertTrue(ideaDraft.hasContent())
        val parsedIdea = BacklogModels.parseIdeaDraft(BacklogModels.ideaDraftToJson(ideaDraft))
        assertEquals("AIProjectManager", parsedIdea.project)
        assertEquals("灵感草稿自动记忆", parsedIdea.title)
        assertEquals(2, parsedIdea.attachments.size)
        assertEquals("att-idea-001", parsedIdea.attachments[0].serverId)
        assertTrue(parsedIdea.attachments[0].isImage)
        assertEquals("att-idea-002", parsedIdea.attachments[1].serverId)
        assertFalse(parsedIdea.attachments[1].isImage)

        // Legacy IdeaDraft JSON without `attachments` stays backward-compatible
        val legacyIdeaJson = JSONObject()
            .put("project", "agent-pocket")
            .put("title", "旧版草稿")
            .put("notes", "只有文字")
            .put("tags", "视觉")
        val parsedLegacyIdea = BacklogModels.parseIdeaDraft(legacyIdeaJson)
        assertEquals("旧版草稿", parsedLegacyIdea.title)
        assertTrue(parsedLegacyIdea.attachments.isEmpty())

        // Attachment-only IdeaDraft still counts as having content
        val attOnlyIdea = BacklogModels.IdeaDraft(
            attachments = listOf(BacklogModels.IssueDraftAttachment("att-only-1", "shot.jpg", "image/jpeg", 100L, true))
        )
        assertTrue(attOnlyIdea.hasContent())

        assertEquals(BacklogModels.IdeaDraft(), BacklogModels.parseIdeaDraft(null))
        assertEquals(BacklogModels.IssueDraft(), BacklogModels.parseIssueDraft(null))
    }

    @Test
    fun ideaAttachmentsAppendStripParseAndCarryOverWhenPromotedToIssue() {
        val attachments = listOf(
            BacklogModels.IssueDraftAttachment("att-20261128-img1", "ui-sketch.png", "image/png", 2048L, true),
            BacklogModels.IssueDraftAttachment("att-20261128-doc2", "notes.pdf", "application/pdf", 1024L, false)
        )
        val composed = BacklogModels.appendAttachmentsToText("先记下双主题视觉想法", attachments)
        assertTrue(composed.contains("[附件证据]"))
        assertTrue(composed.contains("- ui-sketch.png (/api/attachments/att-20261128-img1)"))
        assertTrue(composed.contains("- notes.pdf (/api/attachments/att-20261128-doc2)"))

        val idea = BacklogModels.IdeaItem(
            id = "IDEA-011",
            project = "agent-pocket",
            title = "灵感支持上传截图",
            notes = composed,
            status = "exploring"
        )
        assertEquals("先记下双主题视觉想法", idea.cleanNotes())
        val refs = idea.attachmentRefs()
        assertEquals(2, refs.size)
        assertEquals("att-20261128-img1", refs[0].serverId)
        assertEquals("ui-sketch.png", refs[0].name)
        assertTrue(refs[0].isImage)
        assertEquals("att-20261128-doc2", refs[1].serverId)
        assertEquals("notes.pdf", refs[1].name)
        assertFalse(refs[1].isImage)

        // When promoted to Issue, notes land in Issue.description; IssueItem.attachmentIds still resolves them
        val promotedIssue = BacklogModels.IssueItem(
            id = "ISS-088",
            project = "agent-pocket",
            title = idea.title,
            description = idea.notes
        )
        assertEquals(listOf("att-20261128-img1", "att-20261128-doc2"), promotedIssue.attachmentIds())

        // Re-appending with empty list cleanly strips old attachment block
        assertEquals("先记下双主题视觉想法", BacklogModels.appendAttachmentsToText(composed, emptyList()))
    }

    @Test
    fun issueDispatchStageStepAndAssigneeResolutionHandleLabelOnlyAndLiveSessions() {
        // 1. assigneeLabel present without assigneeSessionId must NOT downgrade to unassigned
        val labelOnly = BacklogModels.IssueItem(
            id = "ISS-201",
            project = "agent-pocket",
            title = "仅有负责人名称的问题",
            status = "open",
            assigneeLabel = "Codex·网关",
            dispatchState = "in_progress"
        )
        assertEquals("in_progress", labelOnly.effectiveDispatchState())
        assertEquals(2 to "进行中", BacklogModels.issueStageStep(labelOnly))

        // 2. Simplified human-first stage mapping across all lifecycle states (no legacy Codex dispatch jargon)
        val waiting = BacklogModels.IssueItem(id = "ISS-202", project = "agent-pocket", title = "未分配", status = "open")
        assertEquals("unassigned", waiting.effectiveDispatchState())
        assertEquals(1 to "待办", BacklogModels.issueStageStep(waiting))

        val inBatch = waiting.copy(id = "ISS-202B", status = "in_batch")
        assertEquals(2 to "进行中", BacklogModels.issueStageStep(inBatch))

        val verifying = labelOnly.copy(id = "ISS-203", status = "fixed_unverified")
        assertEquals(2 to "进行中", BacklogModels.issueStageStep(verifying))

        val verified = labelOnly.copy(id = "ISS-204", status = "verified")
        assertEquals(2 to "进行中", BacklogModels.issueStageStep(verified))

        val closed = labelOnly.copy(id = "ISS-205", status = "closed")
        assertEquals(4 to "已完成", BacklogModels.issueStageStep(closed))

        val wontfix = labelOnly.copy(id = "ISS-206", status = "wontfix")
        assertEquals(0 to "已搁置", BacklogModels.issueStageStep(wontfix))

        val allLabels = listOf(waiting, labelOnly, inBatch, verifying, verified, closed, wontfix)
            .map { BacklogModels.issueStageStep(it).second }
        assertFalse(allLabels.contains("待接手"))
        assertFalse(allLabels.contains("待验收"))
        assertFalse(allLabels.contains("已闭环"))

        // 3. resolveIssueAssignee prefers live session displayTitle + working indicator
        val liveSession = PocketModels.SessionItem().apply {
            id = "codex:01a21dcb-9999"
            agent = "codex"
            displayTitle = "修复中继断点续传"
            status = "running"
        }
        val withSession = BacklogModels.IssueItem(
            id = "ISS-207",
            project = "agent-pocket",
            title = "中继重连",
            status = "in_batch",
            assigneeSessionId = "codex:01a21dcb-9999",
            assigneeLabel = "Codex·旧名",
            dispatchState = "in_progress"
        )
        val resolvedLive = BacklogModels.resolveIssueAssignee(withSession, listOf(liveSession))!!
        assertEquals("修复中继断点续传", resolvedLive.displayName)
        assertEquals("codex:01a21dcb-9999", resolvedLive.sessionId)
        assertTrue(resolvedLive.isWorking)

        // Falls back to assigneeLabel when session not in live list
        val resolvedFallback = BacklogModels.resolveIssueAssignee(withSession, emptyList())!!
        assertEquals("Codex·旧名", resolvedFallback.displayName)
        assertEquals("codex:01a21dcb-9999", resolvedFallback.sessionId)

        // Label-only assignee resolves without sessionId
        val resolvedLabelOnly = BacklogModels.resolveIssueAssignee(labelOnly, emptyList())!!
        assertEquals("Codex·网关", resolvedLabelOnly.displayName)
        assertNull(resolvedLabelOnly.sessionId)

        // Unassigned resolves to null
        assertNull(BacklogModels.resolveIssueAssignee(waiting, listOf(liveSession)))
    }

    @Test
    fun refreshGateThrottlesStaleCallsWhileManualRefreshAlwaysProceeds() {
        var nowMs = 10_000L
        val gate = BacklogRefreshGate(clock = { nowMs })

        // Cold start stale refresh acquires immediately
        assertTrue(gate.tryAcquireIfStale(minIntervalMs = 3_000L, silent = true))
        assertTrue(gate.isInFlight())
        assertNull(gate.finishRound(completedAtMs = 10_500L))
        assertFalse(gate.isInFlight())

        // Within minIntervalMs -> skipped
        nowMs = 12_000L
        assertFalse(gate.tryAcquireIfStale(minIntervalMs = 3_000L, silent = true))
        assertFalse(gate.isInFlight())

        // Manual refresh bypasses minIntervalMs immediately
        assertTrue(gate.tryAcquire(silent = false))
        assertTrue(gate.isInFlight())
        assertNull(gate.finishRound(completedAtMs = 12_400L))

        // Past minIntervalMs after completion -> acquires again
        nowMs = 15_400L
        assertTrue(gate.tryAcquireIfStale(minIntervalMs = 3_000L, silent = true))
        assertNull(gate.finishRound(completedAtMs = 15_800L))
    }

    @Test
    fun refreshGateCoalescesConcurrentTriggersAndPreservesNonSilentFlag() {
        var nowMs = 20_000L
        val gate = BacklogRefreshGate(clock = { nowMs })

        assertTrue(gate.tryAcquire(silent = true))
        // Multiple concurrent triggers coalesce into a single pending follow-up
        assertFalse(gate.tryAcquire(silent = true))
        assertFalse(gate.tryAcquire(silent = false))
        assertFalse(gate.tryAcquire(silent = true))
        assertTrue(gate.hasPendingRefresh())

        // Finishing round 1 yields silent=false because one coalesced caller requested non-silent feedback
        val nextSilent = gate.finishRound(completedAtMs = 20_300L)
        assertEquals(false, nextSilent)
        assertTrue(gate.isInFlight())
        assertFalse(gate.hasPendingRefresh())

        // Finishing the coalesced round releases inFlight
        assertNull(gate.finishRound(completedAtMs = 20_600L))
        assertFalse(gate.isInFlight())
    }

    @Test
    fun refreshGateSkipsFreshStaleTriggerInFlightQueuesSlowOneAndResetsOnAbort() {
        var nowMs = 30_000L
        val gate = BacklogRefreshGate(clock = { nowMs })

        assertTrue(gate.tryAcquireIfStale(minIntervalMs = 2_000L, silent = true))
        // Trigger arrives 500ms later while current round is still fresh -> do not queue redundant round
        nowMs = 30_500L
        assertFalse(gate.tryAcquireIfStale(minIntervalMs = 3_000L, silent = true))
        assertFalse(gate.hasPendingRefresh())

        // Trigger arrives after threshold elapsed during a slow in-flight round -> queues one follow-up
        nowMs = 33_500L
        assertFalse(gate.tryAcquireIfStale(minIntervalMs = 3_000L, silent = true))
        assertTrue(gate.hasPendingRefresh())

        // Abort resets all state cleanly (e.g., coroutine cancellation)
        gate.abort()
        assertFalse(gate.isInFlight())
        assertFalse(gate.hasPendingRefresh())
        assertTrue(gate.tryAcquire(silent = true))
        assertNull(gate.finishRound(completedAtMs = 34_000L))
    }

    @Test
    fun notifyCoordinatorDefaultsFalseRoundTripsAndPropagatesToSubmitAndOfflineReplay() {
        // 1. IssueDraft default & JSON round-trip (false / true / legacy missing field / camelCase)
        val defaultDraft = BacklogModels.IssueDraft()
        assertFalse(defaultDraft.notifyCoordinator)
        val defaultDraftJson = BacklogModels.issueDraftToJson(defaultDraft)
        assertTrue(defaultDraftJson.has("notify_coordinator"))
        assertFalse(defaultDraftJson.getBoolean("notify_coordinator"))
        assertFalse(BacklogModels.parseIssueDraft(defaultDraftJson).notifyCoordinator)

        val notifyDraft = BacklogModels.IssueDraft(
            project = "agent-pocket",
            title = "远程急修提醒",
            description = "需要统筹立刻派工",
            severity = "p0",
            module = "android/ui",
            notifyCoordinator = true
        )
        val notifyDraftJson = BacklogModels.issueDraftToJson(notifyDraft)
        assertTrue(notifyDraftJson.getBoolean("notify_coordinator"))
        val restoredNotifyDraft = BacklogModels.parseIssueDraft(notifyDraftJson)
        assertTrue(restoredNotifyDraft.notifyCoordinator)

        val legacyDraftJson = JSONObject()
            .put("project", "agent-pocket")
            .put("title", "旧草稿无开关字段")
            .put("severity", "p1")
        assertFalse(BacklogModels.parseIssueDraft(legacyDraftJson).notifyCoordinator)

        val camelDraftJson = JSONObject()
            .put("project", "agent-pocket")
            .put("title", "驼峰兼容草稿")
            .put("notifyCoordinator", true)
        assertTrue(BacklogModels.parseIssueDraft(camelDraftJson).notifyCoordinator)

        // 2. IssueItem default & JSON round-trip (false / true / legacy missing field / camelCase)
        val defaultIssue = BacklogModels.IssueItem(
            id = "LOCAL-ISS-000001",
            project = "agent-pocket",
            title = "默认静默入池",
            localPending = true,
            operationId = "mob-iss-default-false"
        )
        assertFalse(defaultIssue.notifyCoordinator)
        val defaultIssueJson = BacklogModels.issueToJson(defaultIssue)
        assertTrue(defaultIssueJson.has("notify_coordinator"))
        assertFalse(defaultIssueJson.getBoolean("notify_coordinator"))
        assertFalse(BacklogModels.parseIssue(defaultIssueJson)!!.notifyCoordinator)

        val notifyIssue = defaultIssue.copy(
            id = "LOCAL-ISS-000002",
            title = "离线暂存开启通知",
            module = "android/ui",
            evidenceRef = "att-20261128-abc",
            operationId = "mob-iss-notify-true",
            notifyCoordinator = true
        )
        val notifyIssueJson = BacklogModels.issueToJson(notifyIssue)
        assertTrue(notifyIssueJson.getBoolean("notify_coordinator"))
        val restoredNotifyIssue = BacklogModels.parseIssue(notifyIssueJson)!!
        assertTrue(restoredNotifyIssue.notifyCoordinator)
        assertTrue(restoredNotifyIssue.localPending)

        val legacyIssueJson = JSONObject()
            .put("id", "LOCAL-ISS-LEGACY")
            .put("project", "agent-pocket")
            .put("title", "旧缓存待同步问题")
            .put("localPending", true)
        val parsedLegacyIssue = BacklogModels.parseIssue(legacyIssueJson)!!
        assertFalse(parsedLegacyIssue.notifyCoordinator)

        val camelIssueJson = JSONObject()
            .put("id", "ISS-089")
            .put("title", "驼峰开关兼容")
            .put("notifyCoordinator", true)
        assertTrue(BacklogModels.parseIssue(camelIssueJson)!!.notifyCoordinator)

        // 3. Online submit POST body explicitly includes boolean notify_coordinator
        val submitFalseBody = BacklogEntryActions.buildCreateIssueBody(
            operationId = "mob-iss-submit-0",
            project = "agent-pocket",
            title = "顺手记待办",
            description = "不打扰统筹",
            severity = "p2",
            module = "",
            evidenceRef = null
        )
        assertTrue(submitFalseBody.has("notify_coordinator"))
        assertFalse(submitFalseBody.getBoolean("notify_coordinator"))

        val submitTrueBody = BacklogEntryActions.buildCreateIssueBody(
            operationId = "mob-iss-submit-1",
            project = "agent-pocket",
            title = "紧急缺陷",
            description = "立刻跟进",
            severity = "p0",
            module = "android/ui",
            evidenceRef = "att-1",
            notifyCoordinator = true
        )
        assertTrue(submitTrueBody.has("notify_coordinator"))
        assertTrue(submitTrueBody.getBoolean("notify_coordinator"))
        assertEquals("android/ui", submitTrueBody.getString("module"))
        assertEquals("att-1", submitTrueBody.getString("evidence_ref"))

        // 4. Offline pending queue replay POST body preserves notify_coordinator across JSON cache round-trip
        val replayTrueBody = BacklogPendingQueue.buildIssueReplayBody(restoredNotifyIssue)
        assertEquals("mob-iss-notify-true", replayTrueBody.getString("operation_id"))
        assertTrue(replayTrueBody.has("notify_coordinator"))
        assertTrue(replayTrueBody.getBoolean("notify_coordinator"))

        val replayFalseBody = BacklogPendingQueue.buildIssueReplayBody(parsedLegacyIssue)
        assertEquals("mob-iss-legacy-local-iss-legacy", replayFalseBody.getString("operation_id"))
        assertTrue(replayFalseBody.has("notify_coordinator"))
        assertFalse(replayFalseBody.getBoolean("notify_coordinator"))
    }

    @Test
    fun buildUpdateIssueBodySerializesEditableFieldsAttachmentsStatusAndNotifyCoordinatorFalse() {
        // 1. Full edit body with attachments and open/wontfix status
        val fullEdit = BacklogEntryActions.buildUpdateIssueBody(
            title = "优化问题卡片交互",
            description = "支持直接编辑和搁置\n\n[附件证据]\n- shot.png (/api/attachments/att-20261128-abc)",
            severity = "p0",
            module = "android/ui",
            evidenceRef = "att-20261128-abc",
            includeEvidenceRef = true,
            status = "wontfix",
            notifyCoordinator = false
        )
        assertEquals("优化问题卡片交互", fullEdit.getString("title"))
        assertTrue(fullEdit.getString("description").contains("att-20261128-abc"))
        assertEquals("p0", fullEdit.getString("severity"))
        assertEquals("android/ui", fullEdit.getString("module"))
        assertEquals("att-20261128-abc", fullEdit.getString("evidence_ref"))
        assertEquals("wontfix", fullEdit.getString("status"))
        assertTrue(fullEdit.has("notify_coordinator"))
        assertFalse(fullEdit.getBoolean("notify_coordinator"))

        // 2. Clearing attachments serializes explicit JSON null for evidence_ref and omits status when locked
        val lockedEditClearedAtt = BacklogEntryActions.buildUpdateIssueBody(
            title = "批次内问题改标题",
            description = "已移除旧截图",
            severity = "p1",
            module = "gateway/codex",
            evidenceRef = null,
            includeEvidenceRef = true,
            status = null,
            notifyCoordinator = false
        )
        assertTrue(lockedEditClearedAtt.has("evidence_ref"))
        assertTrue(lockedEditClearedAtt.isNull("evidence_ref"))
        assertFalse(lockedEditClearedAtt.has("status"))
        assertFalse(lockedEditClearedAtt.getBoolean("notify_coordinator"))

        // 3. Status-only toggle (open <-> wontfix) sends only status + notify_coordinator=false
        val reopenBody = BacklogEntryActions.buildUpdateIssueBody(
            status = "open",
            notifyCoordinator = false
        )
        assertEquals("open", reopenBody.getString("status"))
        assertFalse(reopenBody.getBoolean("notify_coordinator"))
        assertFalse(reopenBody.has("title"))
        assertFalse(reopenBody.has("evidence_ref"))
    }
}
