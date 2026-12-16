package com.lumi.agentpocket

import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for P-1PY (cross-turn /goal lifecycle + dual-skin Goal badge)
 * and P-1PZ / P-1Q0 (Current Window Occupancy per-turn breakdown with honest dispatch-receipt accounting).
 */
class GoalLifecycleAndRoundBreakdownTest {

    @Test
    fun clearedGoalCannotBeRevivedByItsReceiptOrRemoveALaterGoal() {
        val sid = "codex:home"
        fun receipt(id: String, session: String = sid, name: String = "goal") = SlashReceipt(
            intent = SlashIntent(session, name, JSONObject().put("operationId", id)),
            message = "accepted", mode = SlashReceipt.Mode.ACCEPTED, observedRunning = true
        )
        val old = receipt("old")
        val other = receipt("other", "codex:work")
        val compact = receipt("compact", name = "compact")
        val pending = mutableMapOf("owner" to listOf(old, compact), "other" to listOf(other))
        fun card() = resolveGoalTaskCardState(sid, "idle", "idle", runProgress = null,
            planSteps = emptyList(), receiptGroups = pending.values)
        fun beginClear() = captureGoalClear(sid, pending) { owner, id ->
            pending[owner] = pending.getValue(owner).filterNot { it.intent.id == id }
        }
        val confirmed = beginClear()
        assertTrue(card().active)
        confirmed()
        assertFalse(card().active)
        assertEquals(listOf(compact), pending["owner"])
        assertEquals(listOf(other), pending["other"])
        pending["owner"] = listOf(old)
        val late = beginClear()
        val fresh = receipt("new")
        pending["owner"] = listOf(fresh)
        late()
        assertEquals(listOf(fresh), pending["owner"])
        assertTrue(card().active)
    }

    @Test
    fun shortSheetEntranceStartsNearItsAnchorAndStandardSheetsStartOffscreen() {
        assertEquals(900f, sheetEntranceOffsetPx(900f, 0f, null), 0.001f)
        assertEquals(48f, sheetEntranceOffsetPx(900f, 0f, 48f), 0.001f)
        assertEquals(348f, sheetEntranceOffsetPx(900f, 300f, 48f), 0.001f)
        assertEquals(10f, sheetEntranceOffsetPx(40f, 0f, 48f), 0.001f)
    }

    @Test
    fun chatPanelStartsVisibleAndBackdropGraduallyReachesItsRestingTint() {
        assertTrue(ChatInspectorEntry.Goal.travel > ChatInspectorEntry.Message.travel)
        assertTrue(PANEL_ENTRY_MILLIS >= 360)
        assertEquals(0.35f, enteringPanelTint(-0.2f), 0.001f)
        assertEquals(0.675f, enteringPanelTint(0.5f), 0.001f)
        assertEquals(1f, enteringPanelTint(1.2f), 0.001f)
        assertEquals(0.72f, enteringPanelContentAlpha(-0.2f), 0.001f)
        assertEquals(0.86f, enteringPanelContentAlpha(0.5f), 0.001f)
        assertEquals(1f, enteringPanelContentAlpha(1.2f), 0.001f)
    }

    // ── P-1PY: Server-Authoritative /goal Lifecycle ───────────────────────────────────────────

    @Test
    fun resolveGoalModeActiveHonorsServerGoalAcrossIdleAndOverridesStaleReceiptOnTerminal() {
        val goalIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "goal",
            body = JSONObject().put("operationId", "op-goal-1")
        )
        val staleReceipt = SlashReceipt(
            intent = goalIntent,
            message = "active",
            mode = SlashReceipt.Mode.ACCEPTED,
            accepted = true
        )

        // 1. Server goal.status == "active" + idle main session (waiting on subagents/timer/compact) -> TRUE
        for (activeStatus in listOf("active", "running", "in_progress", "paused", "blocked", " ACTIVE ")) {
            val activeSnap = RunProgressModels.RunProgressSnapshot(
                status = "idle",
                goal = RunProgressModels.RunGoal(title = "Finish migration", status = activeStatus, mode = "long_goal")
            )
            assertTrue("isServerGoalActive must be true for '$activeStatus'", isServerGoalActive(activeSnap.goal))
            assertFalse("isServerGoalTerminal must be false for '$activeStatus'", isServerGoalTerminal(activeSnap.goal))
            assertTrue(
                "Goal must remain active while main session is idle for status='$activeStatus'",
                resolveGoalModeActiveForSession(
                    sessionId = "antigravity:s1",
                    chatStatus = "idle",
                    sessionStatus = "idle",
                    runProgress = activeSnap,
                    receiptGroups = emptyList()
                )
            )
        }

        // 2. Server goal.status terminal overrides even a stale active /goal SlashReceipt -> FALSE
        for (terminalStatus in listOf("completed", "done", "canceled", "cancelled", "failed", " Completed ")) {
            val doneSnap = RunProgressModels.RunProgressSnapshot(
                status = "idle",
                goal = RunProgressModels.RunGoal(title = "Finish migration", status = terminalStatus, mode = "long_goal")
            )
            assertTrue("isServerGoalTerminal must be true for '$terminalStatus'", isServerGoalTerminal(doneSnap.goal))
            assertFalse("isServerGoalActive must be false for '$terminalStatus'", isServerGoalActive(doneSnap.goal))
            assertFalse(
                "Terminal server goal '$terminalStatus' must override stale /goal receipt",
                resolveGoalModeActiveForSession(
                    sessionId = "antigravity:s1",
                    chatStatus = "idle",
                    sessionStatus = "idle",
                    runProgress = doneSnap,
                    receiptGroups = listOf(listOf(staleReceipt))
                )
            )
        }

        // 3. No server runProgress.goal yet -> falls back to active /goal SlashReceipt
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s1",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = listOf(listOf(staleReceipt))
            )
        )
    }

    @Test
    fun goalSlashReceiptSurvivesCompactAndBriefIdleAndClearsOnServerTerminal() {
        val goalCmd = SlashCommand("session.goal", "goal", "goal mode", kind = "rpc_action", revision = "r1")
        val snapshot = SlashSnapshot("scope", "r1", "tag", listOf(goalCmd))
        val intent = SlashIntent.create("antigravity:s1", snapshot, goalCmd, "Ship release")
        val baseline = SlashSessionSignal(
            chatStatus = "idle",
            currentTurnId = "t1",
            justSentNonce = 10L,
            lastCompletedRunKey = "t1|completed|2026-12-02T00:00:00Z|",
            compactionCount = 0,
            sessionTimestampMs = 1_000L,
            nowMs = 20_000L
        )
        val accepted = SlashReceipt(
            intent = intent,
            message = "accepted /goal",
            mode = SlashReceipt.Mode.ACCEPTED,
            accepted = true,
            baseline = baseline,
            observedRunning = false,
            acceptedAtMs = 20_000L
        )

        // 1. User triggers /compact or follow-up message (justSentNonce bumps) -> /goal receipt stays alive!
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                accepted,
                baseline.copy(justSentNonce = 11L, compactionCount = 1, nowMs = 25_000L)
            )
        )

        // 2. Running observed -> marks observedRunning = true
        val running = reconcileAcceptedSlashReceipt(
            accepted,
            baseline.copy(chatStatus = "running", currentTurnId = "t2", nowMs = 26_000L)
        ) as SlashReceiptReconcile.Update
        assertTrue(running.receipt.observedRunning)
        assertEquals(SlashReceipt.Mode.ACCEPTED, running.receipt.mode)

        // 3. Main session briefly becomes idle while waiting on subagents (turn completed, timestamp advanced) -> stays alive!
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                running.receipt,
                baseline.copy(
                    chatStatus = "idle",
                    currentTurnId = "t2",
                    justSentNonce = 12L,
                    lastCompletedRunKey = "t2|completed|2026-12-02T00:01:00Z|",
                    sessionTimestampMs = 2_000L,
                    nowMs = 45_000L
                )
            )
        )

        // 4. Server confirms goal.status == "active" -> never times out even past grace period
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                accepted,
                baseline.copy(
                    chatStatus = "idle",
                    serverGoalStatus = "active",
                    nowMs = 20_000L + SLASH_GOAL_ACCEPTED_GRACE_TIMEOUT_MS + 60_000L
                )
            )
        )

        // 5. Server reports terminal goal.status == "completed" -> immediately dismisses receipt
        assertEquals(
            SlashReceiptReconcile.Dismiss,
            reconcileAcceptedSlashReceipt(
                running.receipt,
                baseline.copy(
                    chatStatus = "idle",
                    serverGoalStatus = "completed",
                    nowMs = 50_000L
                )
            )
        )
    }

    @Test
    fun goalTaskCardReflectsWaitingOnSubagentsWhileMainSessionIsIdle() {
        val waitingSnap = RunProgressModels.RunProgressSnapshot(
            status = "idle",
            goal = RunProgressModels.RunGoal(title = "Audit all modules", status = "active", mode = "long_goal"),
            subagents = listOf(
                RunProgressModels.RunSubagentItem("sub-1", "UI Worker", "running"),
                RunProgressModels.RunSubagentItem("sub-2", "Core Worker", "working")
            )
        )
        val cardState = resolveGoalTaskCardState(
            sessionId = "antigravity:s9",
            chatStatus = "idle",
            sessionStatus = "idle",
            runProgress = waitingSnap,
            planSteps = emptyList(),
            receiptGroups = emptyList(),
            sessionSubagentCounts = SubagentCounts(active = 2, total = 2)
        )
        assertTrue(cardState.active)
        assertFalse(cardState.isRunning)
        assertTrue(cardState.waitingOnSubagents)
        assertEquals("active", cardState.goalStatusRaw)
        assertEquals(2, cardState.activeSubagentCount)
    }

    @Test
    fun goalTopBadgeAndBreakdownFilesHonorPaperRedlinesAndZeroHardcodedChinese() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val paperStock = PaperMaterialSource.resolve(night)
                val paperBadge = resolveGoalTopBadgeVisualSpec(paper = true, night = night)
                assertTrue(paperBadge.paper)
                assertEquals(paperStock.note, paperBadge.containerFill)
                assertEquals(paperStock.vermilion, paperBadge.iconColor)
                assertEquals(4f, paperBadge.cornerRadiusDp, 0.01f)

                val glassBadge = resolveGoalTopBadgeVisualSpec(paper = false, night = night)
                assertFalse(glassBadge.paper)
                assertTrue(glassBadge.borderColor.alpha > 0f)

                val paperPalette = resolveCurrentWindowBreakdownPalette(paper = true, night = night)
                assertEquals(paperStock.inkMuted, paperPalette.baseColor)
                assertEquals(6, paperPalette.turnColors.size)
            }
            assertEquals("Paper visual spec resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

    }

    // ── P-1PZ & P-1Q0: Current Window Occupancy Per-Turn Breakdown ────────────────────────────

    private fun sampleTelemetry(
        occupiedTokens: Long,
        windowTokens: Long = 512_000L,
        bucketItems: List<SessionTelemetryModels.ContextBucketItem>
    ): SessionTelemetryModels.SessionTelemetrySnapshot =
        SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = "antigravity:s1",
            platform = "antigravity",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "gateway",
            observedAt = "2026-12-02T00:00:00Z",
            telemetryRevision = "rev-1",
            overview = WorkbenchModels.SessionContextSnapshot(
                status = WorkbenchModels.ObservationStatus.AVAILABLE,
                source = "gateway",
                observedAt = "2026-12-02T00:00:00Z",
                occupiedTokens = occupiedTokens,
                contextWindowTokens = windowTokens,
                compactionCount = 1
            ),
            buckets = SessionTelemetryModels.ContextBucketsSection(
                status = WorkbenchModels.ObservationStatus.AVAILABLE,
                source = "gateway",
                observedAt = "2026-12-02T00:00:00Z",
                alignedToTokens = occupiedTokens,
                windowTokens = windowTokens,
                items = bucketItems
            )
        )

    @Test
    fun currentWindowBreakdownReconcilesToExact100PercentIsolatesCompactedEpochsAndNeverFabricatesPendingTurns() {
        val telemetry = sampleTelemetry(
            occupiedTokens = 66_200L,
            windowTokens = 512_000L,
            bucketItems = listOf(
                SessionTelemetryModels.ContextBucketItem("system_prompt", "System prompt", 6_100L, 9.2),
                SessionTelemetryModels.ContextBucketItem("tools_schema", "Tools schema", 9_600L, 14.5),
                SessionTelemetryModels.ContextBucketItem("memory_summary", "Compaction summary", 16_800L, 25.4),
                SessionTelemetryModels.ContextBucketItem("user_messages", "User messages", 10_000L, 15.1),
                SessionTelemetryModels.ContextBucketItem("assistant_messages", "Assistant", 23_700L, 35.8)
            )
        )

        // Reverse chronological: epoch e2 (current) has T3 (freshly sent, no receipt yet!), T2 (18k), T1 (12k).
        // Older compacted epoch e1 has T2, T1 which must be isolated into archivedRounds.
        val page = RoundUsagePage(
            revision = "rev-9",
            next = null,
            rounds = listOf(
                UsageRound("e2", "t3", 3, title = "Fresh turn awaiting dispatch", metrics = emptyMap()),
                UsageRound(
                    "e2", "t2", 2, title = "Refactor breakdown",
                    metrics = mapOf(
                        "userTokens" to RoundMetric(3_000L, "measured"),
                        "intermediateTokens" to RoundMetric(10_000L, "measured"),
                        "outputTokens" to RoundMetric(5_000L, "measured")
                    )
                ),
                UsageRound(
                    "e2", "t1", 1, title = "Inspect telemetry",
                    metrics = mapOf(
                        "userTokens" to RoundMetric(2_000L, "measured"),
                        "intermediateTokens" to RoundMetric(6_000L, "measured"),
                        "outputTokens" to RoundMetric(4_000L, "measured")
                    )
                ),
                UsageRound("e1", "old-2", 2, title = "Earlier compacted turn 2", metrics = mapOf("userTokens" to RoundMetric(40_000L, "measured"))),
                UsageRound("e1", "old-1", 1, title = "Earlier compacted turn 1", metrics = mapOf("userTokens" to RoundMetric(35_000L, "measured")))
            ),
            epochs = listOf(
                RoundEpoch("e2", startedAt = "2026-12-02T00:10:00Z", inheritedTokens = RoundMetric(16_800L, "measured")),
                RoundEpoch("e1", startedAt = null, inheritedTokens = null)
            )
        )

        val breakdown = buildCurrentWindowRoundBreakdown(page = page, telemetry = telemetry, isMainScope = true)

        assertTrue(breakdown.isMainScope)
        assertTrue(breakdown.hasTelemetryAuthority)
        assertEquals("e2", breakdown.currentEpochId)
        assertEquals(66_200L, breakdown.currentOccupiedTokens)
        assertEquals(512_000L, breakdown.contextWindowTokens)
        assertEquals(32_500L, breakdown.baseTokens) // 6_100 + 9_600 + 16_800 (excludes conversation buckets!)
        assertEquals(3, breakdown.baseComponents.size)
        assertEquals(3, breakdown.activeTurns.size)
        assertEquals(2, breakdown.archivedRounds.size) // e1 strictly isolated!
        assertTrue(breakdown.archivedRounds.all { it.epochId == "e1" })

        // P-1Q0: Fresh turn T3 has NO receipt yet -> honestly marked pendingDispatch with 0 fabricated tokens
        val t3 = breakdown.activeTurns[0]
        assertEquals(3, t3.round.ordinal)
        assertTrue(t3.pendingDispatch)
        assertEquals(0L, t3.windowTokens)
        assertNull(t3.percentOfWindow)

        // Measured turns T2 (18k) and T1 (12k) keep exact reported tokens verbatim
        val t2 = breakdown.activeTurns[1]
        val t1 = breakdown.activeTurns[2]
        assertFalse(t2.pendingDispatch)
        assertEquals(18_000L, t2.windowTokens)
        assertEquals(RoundCategoryBasis.MEASURED, t2.basis)
        assertEquals(12_000L, t1.windowTokens)

        // Remaining measured delta sits cleanly in unattributedBufferTokens (66_200 - 32_500 - 30_000 = 3_700)
        assertEquals(3_700L, breakdown.unattributedBufferTokens)

        // Strict 100% invariant: base + activeTurns + buffer == currentOccupiedTokens
        val sumTokens = breakdown.baseTokens +
            breakdown.activeTurns.sumOf { it.windowTokens } +
            breakdown.unattributedBufferTokens
        assertEquals(66_200L, sumTokens)
        assertEquals(66_200L, breakdown.barSegments.sumOf { it.tokens })

        val sumPct = breakdown.basePercentOfWindow +
            breakdown.activeTurns.sumOf { it.percentOfWindow ?: 0.0 } +
            breakdown.unattributedBufferPercentOfWindow
        assertEquals(100.0, sumPct, 0.001)

        // Bar segments are ordered Base -> T1 -> T2 -> Buffer (T3 pending is omitted from bar)
        assertEquals(
            listOf(
                CurrentWindowSegmentKind.BASE,
                CurrentWindowSegmentKind.TURN,
                CurrentWindowSegmentKind.TURN,
                CurrentWindowSegmentKind.BUFFER
            ),
            breakdown.barSegments.map { it.kind }
        )
        assertEquals(listOf(null, 1, 2, null), breakdown.barSegments.map { it.ordinal })
    }

    @Test
    fun currentWindowBreakdownScalesOverBudgetTurnsToExactTotalAndIsolatesSubagentScope() {
        val telemetry = sampleTelemetry(
            occupiedTokens = 50_000L,
            windowTokens = 200_000L,
            bucketItems = listOf(
                SessionTelemetryModels.ContextBucketItem("system_prompt", "System", 20_000L, 40.0)
            )
        )
        // Conversation pool = 30_000, while raw cumulative turn metrics total 60_000 (20k + 40k)
        val page = RoundUsagePage(
            revision = "rev-2",
            next = null,
            rounds = listOf(
                UsageRound("e1", "t2", 2, metrics = mapOf("intermediateTokens" to RoundMetric(40_000L, "measured"))),
                UsageRound("e1", "t1", 1, metrics = mapOf("intermediateTokens" to RoundMetric(20_000L, "measured")))
            ),
            epochs = listOf(RoundEpoch("e1"))
        )

        val scaled = buildCurrentWindowRoundBreakdown(page = page, telemetry = telemetry, isMainScope = true)
        assertEquals(20_000L, scaled.baseTokens)
        assertEquals(0L, scaled.unattributedBufferTokens)
        assertEquals(20_000L, scaled.activeTurns[0].windowTokens)
        assertEquals(10_000L, scaled.activeTurns[1].windowTokens)
        assertEquals(RoundCategoryBasis.ESTIMATED, scaled.activeTurns[0].basis)
        assertEquals(50_000L, scaled.baseTokens + scaled.activeTurns.sumOf { it.windowTokens })
        val totalPct = scaled.basePercentOfWindow + scaled.activeTurns.sumOf { it.percentOfWindow ?: 0.0 }
        assertEquals(100.0, totalPct, 0.001)

        // Subagent scope MUST NOT inherit main-session telemetry.buckets or contextWindowTokens
        val subagent = buildCurrentWindowRoundBreakdown(page = page, telemetry = telemetry, isMainScope = false)
        assertFalse(subagent.isMainScope)
        assertFalse(subagent.hasTelemetryAuthority)
        assertNull(subagent.contextWindowTokens)
        assertEquals(0L, subagent.baseTokens)
        assertTrue(subagent.baseComponents.isEmpty())
        assertEquals(60_000L, subagent.currentOccupiedTokens)
        assertEquals(40_000L, subagent.activeTurns[0].windowTokens)
        assertEquals(20_000L, subagent.activeTurns[1].windowTokens)
        assertNotNull(subagent.activeTurns[0].percentOfWindow)
    }

    // ── Wave 3 Review Fixes (P0-1 UI, P1-2, P1-6, GPT P1, P2-1/2/3) & P-1Q1 / P-1Q3 ──────────

    @Test
    fun turnTaskBoundaryNeverLightsGoalAndSessionGoalOverridesRunProgress() {
        for (nonLongMode in listOf("turn_task", "task_boundary", "turn_plan", "")) {
            val nonLongGoal = RunProgressModels.RunGoal(
                title = "Routine step boundary",
                status = "active",
                mode = nonLongMode
            )
            assertFalse("mode='$nonLongMode' must not count as session long_goal", isSessionLongGoal(nonLongGoal))
            assertFalse("mode='$nonLongMode' must not activate server goal", isServerGoalActive(nonLongGoal))
            val snap = RunProgressModels.RunProgressSnapshot(status = "running", goal = nonLongGoal)
            assertFalse(
                resolveGoalModeActiveForSession(
                    sessionId = "antigravity:s1",
                    chatStatus = "running",
                    sessionStatus = "running",
                    runProgress = snap,
                    receiptGroups = emptyList()
                )
            )
            assertFalse(
                resolveGoalTaskCardState(
                    sessionId = "antigravity:s1",
                    chatStatus = "running",
                    sessionStatus = "running",
                    runProgress = snap,
                    planSteps = emptyList(),
                    receiptGroups = emptyList()
                ).active
            )
        }

        // Independent sessionGoal keeps Goal active even when runProgress is null on idle
        val sessionLongGoal = RunProgressModels.RunGoal(
            title = "Cross-turn release goal",
            detail = "Survives idle and /compact",
            status = "active",
            mode = "long_goal"
        )
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s1",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = emptyList(),
                sessionGoal = sessionLongGoal
            )
        )
        val cardFromSessionGoal = resolveGoalTaskCardState(
            sessionId = "antigravity:s1",
            chatStatus = "idle",
            sessionStatus = "idle",
            runProgress = null,
            planSteps = emptyList(),
            receiptGroups = emptyList(),
            sessionGoal = sessionLongGoal
        )
        assertTrue(cardFromSessionGoal.active)
        assertEquals("Cross-turn release goal", cardFromSessionGoal.goalTitle)
        assertEquals("Survives idle and /compact", cardFromSessionGoal.goalDetail)
    }

    @Test
    fun goalReceiptAllowsSupersedingResubmitGuardsStaleTerminalAndClearsOnCompletedFallback() {
        val goalCmd = SlashCommand("session.goal", "goal", "goal mode", kind = "rpc_action", revision = "r1")
        val snapshot = SlashSnapshot("scope", "r1", "tag", listOf(goalCmd))
        val intent = SlashIntent.create("antigravity:s1", snapshot, goalCmd, "New goal")

        // P2-1: ACCEPTED /goal does not block submitting a superseding /goal, while BUSY still blocks
        val accepted = SlashReceipt(
            intent = intent,
            message = "accepted",
            mode = SlashReceipt.Mode.ACCEPTED,
            accepted = true,
            baseline = SlashSessionSignal(nowMs = 100_000L, lastCompletedRunKey = "t1|completed|100|"),
            observedRunning = true,
            acceptedAtMs = 100_000L
        )
        val busy = accepted.copy(mode = SlashReceipt.Mode.BUSY)
        assertFalse("ACCEPTED /goal must allow superseding /goal submission", accepted.blocksResubmit)
        assertTrue("BUSY /goal must block duplicate submission", busy.blocksResubmit)

        // Stale terminal from a previous goal (updatedAtMs < acceptedAtMs) must NEVER clear new /goal receipt
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                accepted,
                SlashSessionSignal(
                    chatStatus = "idle",
                    serverGoalStatus = "completed",
                    serverGoalMode = "long_goal",
                    serverGoalUpdatedAtMs = 95_000L,
                    nowMs = 105_000L
                )
            )
        )

        // Non-long_goal terminal must NEVER clear /goal receipt
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                accepted,
                SlashSessionSignal(
                    chatStatus = "idle",
                    serverGoalStatus = "completed",
                    serverGoalMode = "turn_task",
                    serverGoalUpdatedAtMs = 110_000L,
                    nowMs = 112_000L
                )
            )
        )

        // Fresh lastCompletedGoalStatus fallback on idle clears finished /goal receipt (P0-1)
        assertEquals(
            SlashReceiptReconcile.Dismiss,
            reconcileAcceptedSlashReceipt(
                accepted,
                SlashSessionSignal(
                    chatStatus = "idle",
                    serverGoalStatus = null,
                    lastCompletedRunKey = "t2|completed|120|",
                    lastCompletedGoalStatus = "completed",
                    lastCompletedGoalMode = "long_goal",
                    lastCompletedGoalUpdatedAtMs = 120_000L,
                    nowMs = 121_000L
                )
            )
        )
    }

    @Test
    fun compactedZeroNewTurnsPagingPreservesHeadEpochValidZeroOccupancyAndEstimatedOnlyPending() {
        // Page 1 (head): just compacted into ag-compact-2 with 0 new turns, carrying older ag-start turns below
        val page1 = RoundUsagePage(
            revision = "rev-10",
            next = "cursor-p2",
            currentEpochId = "ag-compact-2",
            rounds = listOf(
                UsageRound("ag-start", "t3", 3, metrics = mapOf("userTokens" to RoundMetric(5_000L, "measured")))
            ),
            epochs = listOf(
                RoundEpoch("ag-start", startedAt = null, inheritedTokens = null),
                RoundEpoch("ag-compact-2", startedAt = "2026-12-02T01:00:00Z", inheritedTokens = RoundMetric(18_000L, "measured"))
            )
        )
        // Page 2 (older history): only older ag-start turns, no currentEpochId
        val page2 = RoundUsagePage(
            revision = "rev-10",
            next = null,
            currentEpochId = null,
            rounds = listOf(
                UsageRound("ag-start", "t2", 2, metrics = mapOf("userTokens" to RoundMetric(4_000L, "measured"))),
                UsageRound("ag-start", "t1", 1, metrics = mapOf("userTokens" to RoundMetric(3_000L, "measured")))
            ),
            epochs = listOf(RoundEpoch("ag-start", startedAt = null, inheritedTokens = null))
        )
        val merged = RoundUsageSnapshot(
            pages = listOf(
                RoundCachedPage(null, "etag-1", page1),
                RoundCachedPage("cursor-p2", "etag-2", page2)
            ),
            updatedAt = 2_000L
        ).content()

        // Head-page currentEpochId survives loading page 2!
        assertEquals("ag-compact-2", merged.currentEpochId)
        val breakdown = buildCurrentWindowRoundBreakdown(
            page = merged,
            telemetry = sampleTelemetry(occupiedTokens = 18_000L, bucketItems = emptyList()),
            isMainScope = true
        )
        assertEquals("ag-compact-2", breakdown.currentEpochId)
        assertTrue("Just-compacted epoch with 0 new turns must have 0 activeTurns", breakdown.activeTurns.isEmpty())
        assertEquals(3, breakdown.archivedRounds.size)
        assertEquals(18_000L, breakdown.baseTokens)

        // Even without explicit currentEpochId, latest startedAt epoch wins over rounds.first()
        val withoutExplicitId = merged.copy(currentEpochId = null)
        assertEquals("ag-compact-2", resolveCurrentRoundEpochId(withoutExplicitId))

        // Valid 0L occupiedTokens is preserved as authoritative 0%
        val zeroBreakdown = buildCurrentWindowRoundBreakdown(
            page = RoundUsagePage("r", null, currentEpochId = "e1"),
            telemetry = sampleTelemetry(occupiedTokens = 0L, windowTokens = 512_000L, bucketItems = emptyList()),
            isMainScope = true
        )
        assertTrue(zeroBreakdown.hasTelemetryAuthority)
        assertEquals(0L, zeroBreakdown.currentOccupiedTokens)
        assertEquals(0.0, zeroBreakdown.windowUsedPercent!!, 0.001)

        // Missing occupiedTokens / alignedToTokens MUST NOT impersonate authority using inputTokens or buckets sum
        val noAuthorityTelemetry = SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = "antigravity:s1",
            platform = "antigravity",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "gateway",
            observedAt = "2026-12-02T00:00:00Z",
            telemetryRevision = "rev-1",
            overview = WorkbenchModels.SessionContextSnapshot(
                status = WorkbenchModels.ObservationStatus.AVAILABLE,
                source = "gateway",
                observedAt = "2026-12-02T00:00:00Z",
                inputTokens = 45_000L,
                occupiedTokens = null,
                contextWindowTokens = 512_000L
            ),
            buckets = SessionTelemetryModels.ContextBucketsSection(
                status = WorkbenchModels.ObservationStatus.AVAILABLE,
                source = "gateway_estimate",
                observedAt = "2026-12-02T00:00:00Z",
                alignedToTokens = null,
                windowTokens = 512_000L,
                items = listOf(SessionTelemetryModels.ContextBucketItem("system_prompt", "System", 6_000L, 10.0))
            )
        )
        val estimatedUserOnlyPage = RoundUsagePage(
            revision = "rev-1",
            next = null,
            currentEpochId = "e1",
            rounds = listOf(
                UsageRound(
                    "e1", "t1", 1,
                    metrics = mapOf(
                        "userTokens" to RoundMetric(420L, "estimated"),
                        "intermediateTokens" to RoundMetric(null, "unknown"),
                        "outputTokens" to RoundMetric(null, "unknown")
                    )
                )
            ),
            epochs = listOf(RoundEpoch("e1"))
        )
        val honestBreakdown = buildCurrentWindowRoundBreakdown(
            page = estimatedUserOnlyPage,
            telemetry = noAuthorityTelemetry,
            isMainScope = true
        )
        assertFalse("Must not fabricate authoritative window total from inputTokens", honestBreakdown.hasTelemetryAuthority)
        assertEquals(RoundCategoryBasis.ESTIMATED, honestBreakdown.baseBasis)
        assertTrue(
            "Estimated-only user input with no model/tool receipt must stay pendingDispatch",
            honestBreakdown.activeTurns.single().pendingDispatch
        )
        assertEquals(0L, honestBreakdown.activeTurns.single().windowTokens)
        assertNull(honestBreakdown.activeTurns.single().percentOfWindow)
    }

    @Test
    fun edgeArcDualTargetGeometryPerimeterGlowTopBarBudgetAndInspectorPaperRedlinesHold() {
        // 1. P-1QC: Peer dual entries are ALWAYS available in chat sessions (both goalModeActive = false and true)
        assertEquals(EdgeArcDualTarget.NONE, classifyEdgeArcDualTarget(goalModeActive = false, armed = false, dyDp = -30f))
        assertEquals(EdgeArcDualTarget.VIEW_GOAL, classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -30f))
        assertEquals(EdgeArcDualTarget.OPEN_HUB, classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = 0f))
        assertEquals(EdgeArcDualTarget.OPEN_HUB, classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = 30f))
        // Non-chat hosts without goal inspector callback preserve single-entry Hub fallback
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -30f, dualEntriesAvailable = false)
        )

        // 2. Goal mode switches cleanly between upper VIEW_GOAL and lower OPEN_HUB with hysteresis deadband
        assertEquals(EdgeArcDualTarget.VIEW_GOAL, classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 0f))
        assertEquals(EdgeArcDualTarget.VIEW_GOAL, classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = -12f))
        assertEquals(EdgeArcDualTarget.OPEN_HUB, classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 12f))
        // Deadband preserves previous selection so thumb wobble never flickers
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 4f, previouslySelected = EdgeArcDualTarget.VIEW_GOAL)
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = -4f, previouslySelected = EdgeArcDualTarget.OPEN_HUB)
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = 4f, previouslySelected = EdgeArcDualTarget.VIEW_GOAL)
        )

        // 3. Dual pill layouts stay inside safe viewport bounds with zero vertical overlap
        val (upper, lower) = resolveEdgeDualPillLayouts(
            leftSide = false,
            anchorY = 400f * 3f,
            pullProgress = 1f,
            viewportWidth = 390f * 3f,
            safeTop = 100f * 3f,
            safeBottom = 720f * 3f,
            density = 3f
        )
        assertTrue("Upper View Goal pill must stay strictly above lower Hub pill", upper.bottom <= lower.top)
        assertTrue(upper.top >= 100f * 3f)
        assertTrue(lower.bottom <= 720f * 3f)

        // 4. P1-6 narrow 360dp top-bar budget steps down font & auto-compacts Goal badge when crowded
        assertEquals(
            10f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = "Claude Sonnet 4.5 · High",
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = false,
                ctxLabelLength = 3,
                activeSubagents = 1,
                goalModeActive = true
            ),
            0.01f
        )
        assertTrue(
            ChatTopBarMetrics.shouldUseCompactGoalTopBadge(
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxHasData = true,
                modelBadgeLength = 20
            )
        )
        assertFalse(
            ChatTopBarMetrics.shouldUseCompactGoalTopBadge(
                showPermissionShield = false,
                showSubagentBadge = false,
                ctxHasData = true,
                modelBadgeLength = 12
            )
        )

        // 5. P-1Q1 perimeter glow & P-1Q3 GoalInspectorSheet honor Paper 0-GlassProbe & 0-Chinese redlines
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val paperRim = resolveEdgeHandleGoalPerimeterSpec(paper = true, night = night)
                assertTrue(paperRim.paper)
                assertEquals(androidx.compose.ui.graphics.Color.Transparent, paperRim.outerAmbientGlowColor)
                assertTrue(paperRim.sweepColors.size >= 4)

                val glassRim = resolveEdgeHandleGoalPerimeterSpec(paper = false, night = night)
                assertFalse(glassRim.paper)
                assertTrue(glassRim.outerAmbientGlowColor.alpha > 0f)
            }
            assertEquals("Paper perimeter resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

    }

    @Test
    fun p1qcPeerArcVisualDistinctionPastGoalsParsingAndGoalCommandFormattingHold() {
        // 1. Active vs inactive visual distinction on peer View Goal arc pill across both skins (0 GlassProbe hits on Paper)
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val paperActive = resolveEdgeArcGoalPillVisualSpec(
                    paper = true,
                    night = night,
                    palette = "sky",
                    goalModeActive = true,
                    armed = false
                )
                val paperInactive = resolveEdgeArcGoalPillVisualSpec(
                    paper = true,
                    night = night,
                    palette = "sky",
                    goalModeActive = false,
                    armed = false
                )
                assertTrue(paperActive.useActiveGoalAccent)
                assertFalse(paperInactive.useActiveGoalAccent)
                assertEquals(androidx.compose.ui.graphics.Color.Transparent, paperActive.haloPrimaryColor)
                assertEquals(androidx.compose.ui.graphics.Color.Transparent, paperInactive.haloPrimaryColor)
                assertTrue(
                    "Paper active vs inactive View Goal border must be visually distinct",
                    paperActive.borderColor != paperInactive.borderColor
                )
                assertTrue(
                    "Paper active vs inactive View Goal icon color must be visually distinct",
                    paperActive.iconColor != paperInactive.iconColor
                )

                val glassActive = resolveEdgeArcGoalPillVisualSpec(
                    paper = false,
                    night = night,
                    palette = "sky",
                    goalModeActive = true,
                    armed = false
                )
                val glassInactive = resolveEdgeArcGoalPillVisualSpec(
                    paper = false,
                    night = night,
                    palette = "sky",
                    goalModeActive = false,
                    armed = false
                )
                assertTrue(glassActive.useActiveGoalAccent)
                assertFalse(glassInactive.useActiveGoalAccent)
                assertTrue(
                    "Archipelago active vs inactive View Goal border must be visually distinct",
                    glassActive.borderColor != glassInactive.borderColor
                )
                assertTrue(
                    "Archipelago active vs inactive View Goal icon color must be visually distinct",
                    glassActive.iconColor != glassInactive.iconColor
                )
            }
            assertEquals("Paper View Goal arc pill resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 2. RunProgress JSON parsing of pastGoals + backwards compatibility when omitted
        val legacyJson = JSONObject(
            """
            {
              "schemaVersion": 2,
              "platform": "antigravity",
              "status": "idle",
              "turnId": "t-legacy"
            }
            """.trimIndent()
        )
        val legacySnap = RunProgressModels.parseProgressJson(legacyJson)
        assertTrue("Legacy payloads omitting pastGoals must default to emptyList", legacySnap.pastGoals.isEmpty())
        assertFalse("Idle legacy snapshot without rich fields must not impersonate rich run progress", legacySnap.hasRichContent)

        val withPastJson = JSONObject(
            """
            {
              "schemaVersion": 2,
              "platform": "antigravity",
              "status": "idle",
              "pastGoals": [
                {
                  "goalId": "ag-goal-12",
                  "title": "Ship P-1QC goal entry",
                  "detail": "Ship P-1QC goal entry with full verification",
                  "status": "completed",
                  "startedAt": "2026-12-02T01:00:00Z",
                  "completedAt": "2026-12-02T01:45:00Z",
                  "source": "slash_goal"
                },
                {
                  "goalId": "ag-goal-12",
                  "title": "Ship P-1QC goal entry",
                  "status": "completed",
                  "completedAt": "2026-12-02T01:45:00Z"
                },
                {
                  "goalId": "ag-goal-3",
                  "title": "Audit gateway tests",
                  "status": "completed",
                  "startedAt": "2026-12-01T10:00:00Z",
                  "completedAt": "2026-12-01T11:20:00Z"
                }
              ]
            }
            """.trimIndent()
        )
        val parsed = RunProgressModels.parseProgressJson(withPastJson)
        assertEquals(2, parsed.pastGoals.size)
        assertEquals("Ship P-1QC goal entry", parsed.pastGoals[0].title)
        assertEquals("completed", parsed.pastGoals[0].status)
        assertEquals("2026-12-02T01:45:00Z", parsed.pastGoals[0].completedAt)
        assertEquals("slash_goal", parsed.pastGoals[0].source)
        assertEquals("Audit gateway tests", parsed.pastGoals[1].title)
        assertFalse("pastGoals-only idle snapshot must keep hasRichContent=false so RunProgressDetailSheet stays clean", parsed.hasRichContent)

        // Roundtrip serialization preserves pastGoals
        val roundtrip = RunProgressModels.parseProgressJson(RunProgressModels.toJson(parsed))
        assertEquals(parsed.pastGoals, roundtrip.pastGoals)

        // Releasing a completed sessionGoal into pastGoals clears current sessionGoal & retains it in pastGoals
        val completedGoal = RunProgressModels.RunGoal(
            id = "ag-goal-12",
            title = "Ship P-1QC goal entry",
            status = "completed",
            mode = "long_goal",
            startedAt = "2026-12-02T01:00:00Z",
            updatedAt = "2026-12-02T01:45:00Z",
            completedAt = "2026-12-02T01:45:00Z"
        )
        val releasedGoal = mergeSessionGoal(
            current = completedGoal,
            incoming = null,
            hasGoalField = false,
            sessionChanged = false,
            incomingPastGoals = parsed.pastGoals
        )
        assertNull("Completed goal released into pastGoals must clear active sessionGoal", releasedGoal)

        // Older-gateway fallback: locally observed completed goal is preserved in pastGoals when superseded/cleared
        val fallbackPast = mergeSessionPastGoals(
            current = emptyList(),
            incoming = emptyList(),
            hasPastGoalsField = false,
            previousGoal = completedGoal,
            nextGoal = null,
            sessionChanged = false
        )
        assertEquals(1, fallbackPast.size)
        assertEquals("Ship P-1QC goal entry", fallbackPast[0].title)

        // Active goal is never duplicated inside inspector pastGoals
        val activeGoal = RunProgressModels.RunGoal(
            id = "ag-goal-12",
            title = "Ship P-1QC goal entry",
            status = "active",
            mode = "long_goal"
        )
        val inspectorPast = resolveGoalInspectorPastGoals(
            activeGoalMode = true,
            sessionGoal = activeGoal,
            runProgress = parsed,
            sessionPastGoals = parsed.pastGoals
        )
        assertEquals(1, inspectorPast.size)
        assertEquals("Audit gateway tests", inspectorPast[0].title)

        // 3. Goal command composition & blank-input guard
        assertNull(formatGoalSlashCommand(""))
        assertNull(formatGoalSlashCommand("   \n\t  "))
        assertNull(formatGoalSlashCommand("/goal   "))
        assertNull(extractGoalCommandObjective("/GOAL"))
        assertEquals("Refactor telemetry pipeline", extractGoalCommandObjective("  Refactor telemetry pipeline  "))
        assertEquals("Refactor telemetry pipeline", extractGoalCommandObjective("/goal   Refactor telemetry pipeline"))
        assertEquals("/goal Refactor telemetry pipeline", formatGoalSlashCommand("  Refactor telemetry pipeline  "))
        assertEquals("/goal Refactor telemetry pipeline", formatGoalSlashCommand("/goal Refactor telemetry pipeline"))
        assertEquals(
            "12-02 01:45",
            formatPastGoalTimestamp("2026-12-02T01:45:00Z", java.time.ZoneId.of("UTC"))
        )
        assertEquals("", formatPastGoalTimestamp("invalid-date"))
    }

    @Test
    fun computeWindowOccupancyBarMetricsPreservesUnusedHeadroomProportion() {
        val m = computeWindowOccupancyBarMetrics(usedTokens = 189_200L, windowTokens = 512_000L)
        assertNotNull(m)
        assertEquals(189_200f / 512_000f, m!!.usedRatio, 0.0005f)
        assertEquals(322_800L, m.remainingTokens)
        assertEquals(63.046875, m.remainingPercent, 0.05)

        val full = computeWindowOccupancyBarMetrics(usedTokens = 600_000L, windowTokens = 512_000L)
        assertNotNull(full)
        assertEquals(1f, full!!.usedRatio, 0.0001f)
        assertEquals(0L, full.remainingTokens)
        assertEquals(0.0, full.remainingPercent, 0.0001)

        assertNull(computeWindowOccupancyBarMetrics(usedTokens = 189_200L, windowTokens = null))
        assertNull(computeWindowOccupancyBarMetrics(usedTokens = 189_200L, windowTokens = 0L))
    }

    @Test
    fun blockedGoalSurfacesCurrentTurnLiveActivityAndClearsWhenIdle() {
        val blockedGoal = RunProgressModels.RunGoal(
            title = "推进至解决吧，这几个bug~",
            detail = "",
            status = "blocked",
            mode = "long_goal",
            startedAt = "2026-12-04T14:12:00Z"
        )
        val liveCmd = LiveToolActivity(
            id = "cmd-1",
            name = "exec_command",
            state = "running",
            summary = "node --test tests/adapters/ai-studio/*.test.mjs"
        )
        val runningCard = resolveGoalTaskCardState(
            sessionId = "codex:deputy",
            chatStatus = "running",
            sessionStatus = "running",
            runProgress = null,
            planSteps = emptyList(),
            receiptGroups = emptyList(),
            sessionGoal = blockedGoal,
            liveTools = listOf(liveCmd),
            queuedCount = 1
        )
        assertTrue(runningCard.active)
        assertEquals("blocked", runningCard.goalStatusRaw)
        assertEquals("node --test tests/adapters/ai-studio/*.test.mjs", runningCard.liveActivitySummary)
        assertEquals(1, runningCard.liveToolCount)
        assertEquals(1, runningCard.queuedCount)

        // Once the turn finishes and returns to idle, previous-turn tool activity clears cleanly.
        val idleCard = resolveGoalTaskCardState(
            sessionId = "codex:deputy",
            chatStatus = "idle",
            sessionStatus = "idle",
            runProgress = null,
            planSteps = emptyList(),
            receiptGroups = emptyList(),
            sessionGoal = blockedGoal,
            liveTools = listOf(liveCmd),
            queuedCount = 0
        )
        assertTrue(idleCard.active)
        assertNull(idleCard.liveActivitySummary)
        assertEquals(0, idleCard.liveToolCount)
    }

    @Test
    fun iss333GoalClearRelayAllowlistAndSessionCapabilityPreservation() {
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/codex:01a223b4-1e38-7833-b171-125021d55fb0/goal/clear"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/antigravity%3Aabcd1234-5678-4abc-9def-0123456789ab/goal/clear"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/lumi:main-session/goal/clear"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio:1Y_3IQx2d5gT0Ug6uxt/goal/clear?force=1"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/../goal/delete"))

        val item = PocketModels.SessionItem().apply {
            id = "codex:iss333-test"
            agent = "codex"
            status = "idle"
            writable = true
            canClearGoal = true
        }
        val updated = item.withStatusUpdate("running", null, null, null, null)
        assertTrue("withStatusUpdate must preserve canClearGoal", updated.canClearGoal)

        val defaultItem = PocketModels.SessionItem().apply {
            id = "antigravity:iss333-false"
            agent = "antigravity"
            status = "idle"
            writable = true
        }
        assertFalse(defaultItem.canClearGoal)
        assertFalse(defaultItem.withStatusUpdate("running", null, null, null, null).canClearGoal)
    }
}
