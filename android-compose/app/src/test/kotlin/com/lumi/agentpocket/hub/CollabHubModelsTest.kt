package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollabHubModelsTest {

    private fun sampleListJson(): JSONObject = JSONObject(
        """
        {
          "ok": true,
          "counts": {
            "total": 2,
            "active": 2,
            "conflicts": 1,
            "waiting_handoff": 1,
            "waiting_director": 1
          },
          "items": [
            {
              "id": "TOP-002",
              "project": "agent-pocket",
              "title": "常规同步",
              "lifecycle": "active",
              "has_conflict": false,
              "open_handoff_count": 0,
              "waiting_director": false,
              "latest_seq": 2,
              "updated_at": "2026-12-27T02:00:00Z",
              "active_decisions": [],
              "conflict_scopes": [],
              "handoffs": [],
              "members": [],
              "allowed_actions": ["note"]
            },
            {
              "id": "TOP-001",
              "project": "Backlund",
              "title": "双王表演",
              "linked_kind": "idea",
              "linked_id": "IDEA-075",
              "visibility_scope": "project",
              "lifecycle": "active",
              "has_conflict": true,
              "open_handoff_count": 2,
              "waiting_director": true,
              "latest_seq": 8,
              "updated_at": "2026-12-27T01:30:00Z",
              "active_decisions": [
                {
                  "entry_id": "ENT-001",
                  "scope_key": "black_king.entity",
                  "summary": "黑王实体沿用。",
                  "author_session_id": "antigravity:gem-1",
                  "author_role": "Gemini 副统筹",
                  "source_anchor": {
                    "gatewayId": "gw-home",
                    "sessionId": "antigravity:gem-1",
                    "messageRef": "P-6J0",
                    "label": "P-6J0"
                  },
                  "seq": 2,
                  "created_at": "2026-12-27T01:00:00Z"
                }
              ],
              "conflict_scopes": [
                {
                  "scope_key": "black_king.vfx_ribbon",
                  "head_entry_id": "ENT-005",
                  "head_summary": "撤回体外紫金丝带。",
                  "head_author_role": "Gemini 副统筹",
                  "candidates": [
                    {
                      "entry_id": "ENT-006",
                      "summary": "保留局部紫金丝带光晕。",
                      "author_session_id": "codex:gpt-1",
                      "author_role": "Codex 主统筹",
                      "created_at": "2026-12-27T01:20:00Z"
                    }
                  ]
                }
              ],
              "handoffs": [
                {
                  "handoff_id": "HO-001",
                  "title": "黑白王同框动效",
                  "version": 2,
                  "state": "delivered",
                  "assignee_gateway_id": "gw-home",
                  "assignee_session_id": "antigravity:gem-1",
                  "assignee_role": "Gemini 副统筹",
                  "input_decision_ids": ["ENT-001"],
                  "stale_decision_ids": [],
                  "artifacts": [
                    {
                      "path": "D:/workspace/Backlund/.evidence/dual-kings/clip.mp4",
                      "label": "同框短片 v2",
                      "kind": "video",
                      "sha256": "abc123",
                      "sha256_status": "changed_on_disk"
                    }
                  ],
                  "live_assignee": {
                    "platform": "antigravity",
                    "status": "running",
                    "writable": true,
                    "title": "贝克兰德 · 双王设计"
                  }
                }
              ],
              "members": [
                {
                  "gateway_id": "gw-home",
                  "session_id": "antigravity:gem-1",
                  "role_tier": "coordinator",
                  "role_label": "Gemini 副统筹",
                  "last_read_seq": 8,
                  "acked_decisions": { "black_king.entity": "ENT-001" },
                  "live_status": "running",
                  "live_writable": true,
                  "platform": "antigravity",
                  "title": "贝克兰德 · 双王设计"
                }
              ],
              "allowed_actions": ["conflict_resolve", "handoff_accept", "handoff_reject", "decision_set", "decision_withdraw", "note"]
            }
          ]
        }
        """.trimIndent()
    )

    @Test
    fun parsesB0TopicsSnapshotSortsConflictsFirstAndHonorsAllowedActionsAndShaStatus() {
        val snapshot = CollabParser.parseTopicsSnapshot(sampleListJson())
        assertEquals(2, snapshot.topics.size)
        assertEquals(1, snapshot.counts.conflicts)
        assertEquals(1, snapshot.counts.waitingDirector)

        val sorted = CollabParser.filterAndSortTopics(snapshot.topics, "all")
        assertEquals(listOf("TOP-001", "TOP-002"), sorted.map { it.id })

        val top1 = sorted.first()
        assertTrue(top1.effectiveHasConflict)
        assertEquals("IDEA-075", top1.linkedBadge())
        assertTrue(top1.can("conflict_resolve"))
        assertTrue(top1.can("handoff_accept"))
        assertFalse(top1.can("review_submit"))

        val decision = top1.activeDecisions.single()
        val jump = decision.sourceAnchor?.toJumpTarget()
        assertNotNull(jump)
        assertEquals("gw-home", jump?.gatewayId)
        assertEquals("antigravity:gem-1", jump?.sessionId)
        assertEquals("P-6J0", jump?.messageRef)

        val handoff = top1.handoffs.single()
        assertTrue(handoff.isDelivered())
        assertTrue(handoff.liveAssignee?.isRunning() == true)
        assertTrue(handoff.artifacts.single().isChangedOnDisk())
        assertFalse(handoff.artifacts.single().isVerified())

        // Round-trip JSON cache serialization keeps full collab summary intact.
        val roundTripped = CollabParser.parseTopicSummary(CollabParser.topicSummaryToJson(top1))
        assertNotNull(roundTripped)
        assertEquals(top1.id, roundTripped?.id)
        assertEquals(top1.conflictScopes.size, roundTripped?.conflictScopes?.size)
        assertEquals(top1.handoffs.size, roundTripped?.handoffs?.size)
    }

    @Test
    fun projectHubSummaryAndProjectScopeFilteringReflectCollabAttention() {
        val snapshot = CollabParser.parseTopicsSnapshot(sampleListJson())
        val rawHub = BacklogModels.ProjectHubState(
            collabAvailable = true,
            collabTopics = snapshot.topics,
            collabCounts = snapshot.counts,
        )

        val globalSummary = rawHub.summary()
        assertTrue(globalSummary.collabAvailable)
        assertEquals(2, globalSummary.collabActiveTopics)
        assertEquals(1, globalSummary.collabConflicts)
        assertEquals(1, globalSummary.collabWaitingDirector)
        assertEquals("双王表演", globalSummary.collabTopAttentionTitle)
        assertEquals("Backlund", globalSummary.collabTopAttentionProject)

        val backlundHub = rawHub.forDrawerProject("backlund") { it.trim().lowercase() }
        assertEquals(1, backlundHub.collabTopics.size)
        assertEquals("TOP-001", backlundHub.collabTopics.single().id)
        assertEquals(1, backlundHub.summary().collabConflicts)

        val pocketHub = rawHub.forDrawerProject("agent-pocket") { it.trim().lowercase() }
        assertEquals(1, pocketHub.collabTopics.size)
        assertEquals("TOP-002", pocketHub.collabTopics.single().id)
        assertEquals(0, pocketHub.summary().collabConflicts)
        assertEquals(0, pocketHub.summary().collabWaitingDirector)
    }

    @Test
    fun pocketRelayAllowsCollabWorkbenchPostsAndExtractsOperationId() {
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab/TOP-001/resolve"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab/TOP-001/accept"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab/TOP-001/reject"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab/TOP-001/decisions"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/workbench/collab/TOP-001/withdraw"))
        val body = JSONObject().put("operation_id", "mob-collab-resolve-123")
        assertEquals("mob-collab-resolve-123", PocketRelay.extractPostOperationId(body))
    }

    @Test
    fun wirePayloadsAndGroupedDecisionHistoryMatchM1ApmContract() {
        val keepHead = CollabRemoteClient.buildResolveConflictPayload(
            scopeKey = "black_king.entity",
            expectedHeadEntryId = "ENT-1",
            expectedCandidateIds = listOf("ENT-2"),
            winningEntryId = "ENT-1",
            summary = "保留现行",
        )
        assertEquals("ENT-1", keepHead.getString("current_head_id"))
        assertEquals("keep_head", keepHead.getString("resolution_mode"))
        assertEquals(1, keepHead.getJSONArray("candidate_ids").length())

        val pickCand = CollabRemoteClient.buildResolveConflictPayload(
            scopeKey = "black_king.entity",
            expectedHeadEntryId = "ENT-1",
            expectedCandidateIds = listOf("ENT-2"),
            winningEntryId = "ENT-2",
            summary = "选候选",
        )
        assertEquals("pick_candidate", pickCand.getString("resolution_mode"))
        assertEquals("ENT-2", pickCand.getString("picked_entry_id"))

        val newSummary = CollabRemoteClient.buildResolveConflictPayload(
            scopeKey = "black_king.entity",
            expectedHeadEntryId = "ENT-1",
            expectedCandidateIds = listOf("ENT-2"),
            winningEntryId = null,
            summary = "新裁决",
        )
        assertEquals("new_summary", newSummary.getString("resolution_mode"))
        assertEquals("新裁决", newSummary.getString("summary"))

        val acc = CollabRemoteClient.buildAcceptHandoffPayload("HO-001", 2, "通过")
        assertEquals(2, acc.getInt("expected_delivery_version"))
        val rej = CollabRemoteClient.buildRejectHandoffPayload("HO-001", 2, "偏暗", "提亮")
        assertEquals(2, rej.getInt("expected_delivery_version"))
        val wd = CollabRemoteClient.buildWithdrawDecisionPayload("black_king.vfx_ribbon", "ENT-2", "")
        assertTrue(wd.getString("reason").isNotBlank())

        val pausedHandoff = CollabHandoff(handoffId = "HO-1", title = "丝带", state = "paused_stale_input")
        assertTrue(pausedHandoff.isPaused())
        assertTrue(pausedHandoff.hasStaleInputs())

        val groupedDetail = JSONObject(
            """
            {
              "ok": true,
              "topic": {
                "id": "TOP-001",
                "project": "Backlund",
                "title": "双王表演",
                "decision_history": [
                  {
                    "scope_key": "black_king.vfx_ribbon",
                    "head_entry_id": "ENT-W",
                    "head_state": "withdrawn",
                    "has_conflict": false,
                    "entries": [
                      { "id": "ENT-2", "entry_type": "decision", "scope_key": "black_king.vfx_ribbon", "summary": "加紫金丝带", "superseded_by": "ENT-W" },
                      { "id": "ENT-W", "entry_type": "decision_withdraw", "scope_key": "black_king.vfx_ribbon", "summary": "撤回丝带" }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val parsedDetail = CollabParser.parseTopicDetail(groupedDetail)
        assertNotNull(parsedDetail)
        assertEquals(2, parsedDetail?.decisionHistory?.size)
        assertTrue(parsedDetail!!.decisionHistory.any { it.entryId == "ENT-2" && it.isSuperseded() })
        assertTrue(parsedDetail.decisionHistory.any { it.entryId == "ENT-W" && it.isWithdrawn() })
    }
}
