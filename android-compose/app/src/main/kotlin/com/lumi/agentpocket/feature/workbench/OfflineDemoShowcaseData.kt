package com.lumi.agentpocket

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Curated, zero-leak bilingual (ZH & EN) offline showcase data for:
 * - Engineering Hub (`ProjectHubState`: ideas, issues, batches, missions)
 * - Goal focus / steps / past-goal history enrichment across demo sessions
 * - `/` Slash Command catalog (`SlashSnapshot`) & simulated local execution replies
 * - Demo workspaces & sandbox metrics for end-to-end offline showcase interaction
 */
internal object OfflineDemoShowcaseData {

    const val DEMO_PROJECT_GATEWAY = "pocket-cove-gateway"
    const val DEMO_PROJECT_UI = "mobile-ui-kit"
    const val DEMO_PROJECT_AUTH = "auth-service"

    val DEMO_PROJECT_HANDLE_KEYS: List<String> = listOf(
        DEMO_PROJECT_GATEWAY,
        DEMO_PROJECT_UI,
        DEMO_PROJECT_AUTH
    )

    val DEMO_WORKSPACES: List<String> = listOf(
        "~/workspace/pocket-cove-gateway",
        "~/workspace/mobile-ui-kit",
        "~/workspace/auth-service"
    )

    private fun formatIsoUtc(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    private fun offsetIso(nowMs: Long, offsetSec: Long): String =
        formatIsoUtc(nowMs + offsetSec * 1000L)

    // Structured bilingual tables (pipe-delimited plain UTF-8 lines for clean maintenance & i18n parity).
    private val ZH_COPY: Map<String, String> by lazy { parseKeyValueTable(ZH_COPY_TABLE) }
    private val EN_COPY: Map<String, String> by lazy { parseKeyValueTable(EN_COPY_TABLE) }

    private fun parseKeyValueTable(table: String): Map<String, String> = buildMap {
        table.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val sep = line.indexOf('|')
            if (sep <= 0) return@forEach
            val key = line.substring(0, sep).trim()
            val value = line.substring(sep + 1).replace("\\n", "\n")
            if (key.isNotEmpty()) put(key, value)
        }
    }

    private fun copy(isZh: Boolean, key: String): String {
        val primary = if (isZh) ZH_COPY else EN_COPY
        return primary[key] ?: EN_COPY[key].orEmpty()
    }

    private fun copyList(isZh: Boolean, key: String): List<String> =
        copy(isZh, key).split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun projectHub(isZh: Boolean, nowMs: Long = System.currentTimeMillis()): BacklogModels.ProjectHubState {
        val ideas = listOf(
            BacklogModels.IdeaItem(
                id = "IDEA-101",
                project = DEMO_PROJECT_GATEWAY,
                title = copy(isZh, "idea.101.title"),
                notes = copy(isZh, "idea.101.notes"),
                tags = copyList(isZh, "idea.101.tags"),
                status = "planned",
                createdAt = offsetIso(nowMs, -14_400L),
                updatedAt = offsetIso(nowMs, -900L)
            ),
            BacklogModels.IdeaItem(
                id = "IDEA-102",
                project = DEMO_PROJECT_GATEWAY,
                title = copy(isZh, "idea.102.title"),
                notes = copy(isZh, "idea.102.notes"),
                tags = copyList(isZh, "idea.102.tags"),
                status = "inbox",
                createdAt = offsetIso(nowMs, -7_200L),
                updatedAt = offsetIso(nowMs, -1_800L)
            ),
            BacklogModels.IdeaItem(
                id = "IDEA-103",
                project = DEMO_PROJECT_UI,
                title = copy(isZh, "idea.103.title"),
                notes = copy(isZh, "idea.103.notes"),
                tags = copyList(isZh, "idea.103.tags"),
                status = "exploring",
                createdAt = offsetIso(nowMs, -10_800L),
                updatedAt = offsetIso(nowMs, -600L)
            ),
            BacklogModels.IdeaItem(
                id = "IDEA-104",
                project = DEMO_PROJECT_UI,
                title = copy(isZh, "idea.104.title"),
                notes = copy(isZh, "idea.104.notes"),
                tags = copyList(isZh, "idea.104.tags"),
                status = BacklogModels.PENDING_ACCEPTANCE,
                createdAt = offsetIso(nowMs, -18_000L),
                updatedAt = offsetIso(nowMs, -300L)
            ),
            BacklogModels.IdeaItem(
                id = "IDEA-105",
                project = DEMO_PROJECT_AUTH,
                title = copy(isZh, "idea.105.title"),
                notes = copy(isZh, "idea.105.notes"),
                tags = copyList(isZh, "idea.105.tags"),
                status = "shipped",
                promotedTo = "ISS-204",
                createdAt = offsetIso(nowMs, -86_400L),
                updatedAt = offsetIso(nowMs, -3_600L)
            )
        )

        val issues = listOf(
            BacklogModels.IssueItem(
                id = "ISS-201",
                project = DEMO_PROJECT_GATEWAY,
                title = copy(isZh, "issue.201.title"),
                description = copy(isZh, "issue.201.desc"),
                severity = "p0",
                module = "gateway/failover",
                status = "in_batch",
                batchId = "BATCH-04",
                coordinatorSessionId = WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID,
                coordinatorLabel = copy(isZh, "coord.gateway"),
                assigneeSessionId = WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID,
                assigneeLabel = "Codex",
                dispatchState = "in_progress",
                createdAt = offsetIso(nowMs, -5_400L),
                updatedAt = offsetIso(nowMs, -60L)
            ),
            BacklogModels.IssueItem(
                id = "ISS-202",
                project = DEMO_PROJECT_UI,
                title = copy(isZh, "issue.202.title"),
                description = copy(isZh, "issue.202.desc"),
                severity = "p1",
                module = "ui/dual-skin",
                status = BacklogModels.PENDING_ACCEPTANCE,
                batchId = "BATCH-04",
                coordinatorSessionId = WorkbenchFixtures.DEMO_AGY_SESSION_ID,
                coordinatorLabel = copy(isZh, "coord.ui"),
                assigneeSessionId = WorkbenchFixtures.DEMO_AGY_SESSION_ID,
                assigneeLabel = "Antigravity",
                dispatchState = "assigned",
                createdAt = offsetIso(nowMs, -9_000L),
                updatedAt = offsetIso(nowMs, -240L)
            ),
            BacklogModels.IssueItem(
                id = "ISS-203",
                project = DEMO_PROJECT_UI,
                title = copy(isZh, "issue.203.title"),
                description = copy(isZh, "issue.203.desc"),
                severity = "p2",
                module = "reader/markdown",
                status = "open",
                coordinatorSessionId = WorkbenchFixtures.DEMO_READER_SESSION_ID,
                coordinatorLabel = copy(isZh, "coord.reader"),
                dispatchState = "unassigned",
                createdAt = offsetIso(nowMs, -12_600L),
                updatedAt = offsetIso(nowMs, -1_200L)
            ),
            BacklogModels.IssueItem(
                id = "ISS-204",
                project = DEMO_PROJECT_AUTH,
                title = copy(isZh, "issue.204.title"),
                description = copy(isZh, "issue.204.desc"),
                severity = "p1",
                module = "auth/refresh",
                status = "verified",
                batchId = "BATCH-03",
                fixedCommit = "7e4c19a",
                coordinatorSessionId = WorkbenchFixtures.DEMO_CODEX_SESSION_ID,
                coordinatorLabel = copy(isZh, "coord.auth"),
                assigneeSessionId = WorkbenchFixtures.DEMO_CODEX_SESSION_ID,
                assigneeLabel = "Codex",
                dispatchState = "assigned",
                createdAt = offsetIso(nowMs, -43_200L),
                updatedAt = offsetIso(nowMs, -2_400L)
            )
        )

        val batches = listOf(
            BacklogModels.BatchTrainItem(
                id = "BATCH-04",
                project = DEMO_PROJECT_GATEWAY,
                title = copy(isZh, "batch.04.title"),
                status = "verifying",
                issueIds = listOf("ISS-201", "ISS-202"),
                l1PassedCount = 2,
                l2Status = "reviewing",
                l2ReviewVerdict = "pass",
                l3Status = "pending",
                updatedAt = offsetIso(nowMs, -120L)
            ),
            BacklogModels.BatchTrainItem(
                id = "BATCH-03",
                project = DEMO_PROJECT_AUTH,
                title = copy(isZh, "batch.03.title"),
                status = "released",
                issueIds = listOf("ISS-204"),
                l1PassedCount = 1,
                l2Status = "passed",
                l2ReviewVerdict = "pass",
                l3Status = "released",
                l3ReleaseVersion = "v1.4.2",
                updatedAt = offsetIso(nowMs, -21_600L)
            )
        )

        val mission1Members = listOf(
            BacklogModels.MissionMemberItem(
                memberId = "mem-demo-audit",
                missionId = "MISSION-DEMO-01",
                title = copy(isZh, "mission.01.mem1.title"),
                role = "reviewer",
                origin = "native_subagent",
                platform = "antigravity",
                sessionKey = "${WorkbenchFixtures.DEMO_AGY_SESSION_ID}:sub-1",
                state = "working",
                stateReason = "running",
                outcome = "in_progress",
                headline = copy(isZh, "mission.01.mem1.headline"),
                tokensUsed = 36_200L,
                maxTokens = 128_000L,
                callsTotal = 8,
                model = "gemini-3.5-flash",
                thinking = "medium",
                actions = listOf("halt"),
                sessionStatus = "running",
                branch = "audit/paper-contrast",
                writeScope = listOf("ui/theme/")
            ),
            BacklogModels.MissionMemberItem(
                memberId = "mem-demo-motion",
                missionId = "MISSION-DEMO-01",
                title = copy(isZh, "mission.01.mem2.title"),
                role = "worker",
                origin = "native_subagent",
                platform = "antigravity",
                sessionKey = "${WorkbenchFixtures.DEMO_AGY_SESSION_ID}:sub-2",
                state = "standby",
                stateReason = "awaiting_settle",
                outcome = "delivered",
                headline = copy(isZh, "mission.01.mem2.headline"),
                artifactRef = "docs/DESIGN_NOTES.md",
                tokensUsed = 32_200L,
                maxTokens = 128_000L,
                callsTotal = 6,
                model = "gemini-3.5-pro",
                thinking = "high",
                actions = listOf("settle"),
                sessionStatus = "idle",
                branch = "feat/dual-skin-motion",
                writeScope = listOf("ui/motion/")
            )
        )

        val mission2Members = listOf(
            BacklogModels.MissionMemberItem(
                memberId = "mem-demo-failover",
                missionId = "MISSION-DEMO-02",
                title = copy(isZh, "mission.02.mem1.title"),
                role = "worker",
                origin = "native_subagent",
                platform = "codex",
                sessionKey = WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID,
                state = "ended",
                stateReason = "completed",
                outcome = "completed",
                headline = copy(isZh, "mission.02.mem1.headline"),
                tokensUsed = 41_850L,
                maxTokens = 128_000L,
                callsTotal = 9,
                model = "gpt-5.4",
                thinking = "high",
                sessionStatus = "idle",
                branch = "fix/sse-failover-mutex",
                writeScope = listOf("gateway/http/")
            )
        )

        val missions = listOf(
            BacklogModels.MissionItem(
                missionId = "MISSION-DEMO-01",
                title = copy(isZh, "mission.01.title"),
                project = DEMO_PROJECT_UI,
                coordinatorSessionKey = WorkbenchFixtures.DEMO_AGY_SESSION_ID,
                state = "working",
                counts = BacklogModels.MissionCounts(total = 2, working = 1, standby = 1, attention = 0, ended = 0),
                totalTokens = 68_400L,
                totalCalls = 14,
                canSettleAll = true,
                eligibleSettleCount = 1,
                updatedAt = offsetIso(nowMs, -90L),
                members = mission1Members
            ),
            BacklogModels.MissionItem(
                missionId = "MISSION-DEMO-02",
                title = copy(isZh, "mission.02.title"),
                project = DEMO_PROJECT_GATEWAY,
                coordinatorSessionKey = WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID,
                state = "ended",
                counts = BacklogModels.MissionCounts(total = 1, working = 0, standby = 0, attention = 0, ended = 1),
                totalTokens = 41_850L,
                totalCalls = 9,
                canSettleAll = false,
                eligibleSettleCount = 0,
                updatedAt = offsetIso(nowMs, -3_600L),
                members = mission2Members
            )
        )

        return BacklogModels.ProjectHubState(
            issues = issues,
            ideas = ideas,
            batches = batches,
            missions = missions,
            missionSummary = BacklogModels.computeMissionSummary(missions),
            swarmAlerts = emptyList(),
            sectionErrors = emptyMap(),
            sectionSyncedMs = mapOf(
                BacklogModels.SECTION_ISSUES to nowMs,
                BacklogModels.SECTION_IDEAS to nowMs,
                BacklogModels.SECTION_BATCHES to nowMs,
                BacklogModels.SECTION_MISSIONS to nowMs
            ),
            issueDraft = BacklogModels.IssueDraft(project = DEMO_PROJECT_GATEWAY),
            ideaDraft = BacklogModels.IdeaDraft(project = DEMO_PROJECT_GATEWAY),
            loading = false,
            remoteAvailable = true,
            statusHint = "",
            lastSyncedMs = nowMs
        )
    }

    fun slashSnapshot(sessionId: String, isZh: Boolean): SlashSnapshot {
        val platformKey = if (sessionId.contains("agy", ignoreCase = true)) "antigravity" else "codex"
        val commands = listOf(
            SlashCommand(
                id = "session.model",
                name = "model",
                description = copy(isZh, "slash.model.desc"),
                source = "builtin",
                kind = "client_local",
                revision = "demo-r1",
                args = "none",
                aliases = copyList(isZh, "slash.model.aliases")
            ),
            SlashCommand(
                id = "chat.outline",
                name = "outline",
                description = copy(isZh, "slash.outline.desc"),
                source = "builtin",
                kind = "client_local",
                revision = "demo-r1",
                args = "none",
                aliases = copyList(isZh, "slash.outline.aliases")
            ),
            SlashCommand(
                id = "demo.plan",
                name = "plan",
                description = copy(isZh, "slash.plan.desc"),
                source = "builtin",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "text",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.plan.aliases")
            ),
            SlashCommand(
                id = "demo.goal",
                name = "goal",
                description = copy(isZh, "slash.goal.desc"),
                source = "builtin",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "text",
                required = true,
                confirm = false,
                aliases = copyList(isZh, "slash.goal.aliases")
            ),
            SlashCommand(
                id = "demo.compact",
                name = "compact",
                description = copy(isZh, "slash.compact.desc"),
                source = "builtin",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "none",
                required = false,
                confirm = true,
                aliases = copyList(isZh, "slash.compact.aliases")
            ),
            SlashCommand(
                id = "demo.review",
                name = "review",
                description = copy(isZh, "slash.review.desc"),
                source = "builtin",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "text",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.review.aliases")
            ),
            SlashCommand(
                id = "demo.status",
                name = "status",
                description = copy(isZh, "slash.status.desc"),
                source = "builtin",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "none",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.status.aliases")
            ),
            SlashCommand(
                id = "demo.diff",
                name = "diff",
                description = copy(isZh, "slash.diff.desc"),
                source = "skill",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "none",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.diff.aliases")
            ),
            SlashCommand(
                id = "demo.test",
                name = "test",
                description = copy(isZh, "slash.test.desc"),
                source = "workflow",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "text",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.test.aliases")
            ),
            SlashCommand(
                id = "demo.brainstorm",
                name = "brainstorm",
                description = copy(isZh, "slash.brainstorm.desc"),
                source = "prompt",
                kind = "rpc_action",
                revision = "demo-r1",
                args = "text",
                required = false,
                confirm = false,
                aliases = copyList(isZh, "slash.brainstorm.aliases")
            )
        )
        return SlashSnapshot(
            scope = "demo:$platformKey",
            revision = "demo-slash-v1",
            etag = "W/\"demo-slash-$platformKey-v1\"",
            rows = commands
        )
    }

    fun slashCommandReply(commandName: String, argsText: String, isZh: Boolean): String {
        val norm = commandName.trim().lowercase(Locale.ROOT)
        val template = copy(isZh, "slash.reply.$norm").ifBlank { copy(isZh, "slash.reply.default") }
        val cleanArgs = argsText.trim().take(120)
        return template
            .replace("{cmd}", "/$norm")
            .replace("{args}", cleanArgs.ifEmpty { copy(isZh, "slash.reply.default_scope") })
    }

    fun goalFocusForSession(sessionId: String, isZh: Boolean): String = when (sessionId) {
        WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID -> copy(isZh, "goal.focus.live")
        WorkbenchFixtures.DEMO_AGY_SESSION_ID -> copy(isZh, "goal.focus.agy")
        else -> ""
    }

    fun goalStepsForSession(sessionId: String, isZh: Boolean): List<RunProgressModels.RunStepItem> = when (sessionId) {
        WorkbenchFixtures.DEMO_AGY_SESSION_ID -> listOf(
            RunProgressModels.RunStepItem("agy-s1", copy(isZh, "goal.agy.step1"), "done"),
            RunProgressModels.RunStepItem("agy-s2", copy(isZh, "goal.agy.step2"), "done"),
            RunProgressModels.RunStepItem("agy-s3", copy(isZh, "goal.agy.step3"), "in_progress"),
            RunProgressModels.RunStepItem("agy-s4", copy(isZh, "goal.agy.step4"), "pending")
        )
        else -> emptyList()
    }

    fun newDemoGoalSteps(objective: String, isZh: Boolean): List<RunProgressModels.RunStepItem> {
        val shortObj = objective.trim().take(48)
        return listOf(
            RunProgressModels.RunStepItem(
                id = "demo-goal-s1",
                title = copy(isZh, "goal.new.step1").replace("{obj}", shortObj),
                status = "done"
            ),
            RunProgressModels.RunStepItem(
                id = "demo-goal-s2",
                title = copy(isZh, "goal.new.step2").replace("{obj}", shortObj),
                status = "in_progress"
            ),
            RunProgressModels.RunStepItem(
                id = "demo-goal-s3",
                title = copy(isZh, "goal.new.step3"),
                status = "pending"
            )
        )
    }

    fun pastGoalsForSession(
        sessionId: String,
        isZh: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<RunProgressModels.RunGoal> = when (sessionId) {
        WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID -> listOf(
            RunProgressModels.RunGoal(
                id = "goal-demo-quic-paused",
                title = copy(isZh, "goal.past.live.paused.title"),
                detail = copy(isZh, "goal.past.live.paused.detail"),
                status = "paused",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -19_200L),
                updatedAt = offsetIso(nowMs, -16_800L),
                completedAt = offsetIso(nowMs, -16_800L),
                source = "demo_goal"
            )
        )
        WorkbenchFixtures.DEMO_AGY_SESSION_ID -> listOf(
            RunProgressModels.RunGoal(
                id = "goal-demo-agy-tokens",
                title = copy(isZh, "goal.past.agy.done.title"),
                detail = copy(isZh, "goal.past.agy.done.detail"),
                status = "completed",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -10_800L),
                updatedAt = offsetIso(nowMs, -6_400L),
                completedAt = offsetIso(nowMs, -6_400L),
                source = "demo_goal"
            ),
            RunProgressModels.RunGoal(
                id = "goal-demo-agy-foldable",
                title = copy(isZh, "goal.past.agy.paused.title"),
                detail = copy(isZh, "goal.past.agy.paused.detail"),
                status = "paused",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -24_000L),
                updatedAt = offsetIso(nowMs, -20_400L),
                completedAt = offsetIso(nowMs, -20_400L),
                source = "demo_goal"
            )
        )
        WorkbenchFixtures.DEMO_CODEX_SESSION_ID -> listOf(
            RunProgressModels.RunGoal(
                id = "goal-demo-auth-mutex",
                title = copy(isZh, "goal.past.auth.done.title"),
                detail = copy(isZh, "goal.past.auth.done.detail"),
                status = "completed",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -7_200L),
                updatedAt = offsetIso(nowMs, -1_200L),
                completedAt = offsetIso(nowMs, -1_200L),
                source = "demo_goal"
            ),
            RunProgressModels.RunGoal(
                id = "goal-demo-auth-revoke",
                title = copy(isZh, "goal.past.auth.paused.title"),
                detail = copy(isZh, "goal.past.auth.paused.detail"),
                status = "paused",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -18_000L),
                updatedAt = offsetIso(nowMs, -14_400L),
                completedAt = offsetIso(nowMs, -14_400L),
                source = "demo_goal"
            )
        )
        WorkbenchFixtures.DEMO_READER_SESSION_ID -> listOf(
            RunProgressModels.RunGoal(
                id = "goal-demo-reader-export",
                title = copy(isZh, "goal.past.reader.paused.title"),
                detail = copy(isZh, "goal.past.reader.paused.detail"),
                status = "paused",
                mode = "long_goal",
                startedAt = offsetIso(nowMs, -15_000L),
                updatedAt = offsetIso(nowMs, -12_000L),
                completedAt = offsetIso(nowMs, -12_000L),
                source = "demo_goal"
            )
        )
        else -> emptyList()
    }

    fun demoMetricsSummary(isZh: Boolean): String = copy(isZh, "metrics.summary")

    private val EN_COPY_TABLE = """
idea.101.title|Adaptive LAN/Relay probe hysteresis
idea.101.notes|Require two consecutive healthy LAN probes before switching back from Relay so edge Wi-Fi jitter never causes ping-pong reconnects.
idea.101.tags|gateway,sse,reliability
idea.102.title|Structured JSON reconnect diagnostics export
idea.102.notes|Emit compact reconnect epoch and Last-Event-ID handoff summaries for one-tap troubleshooting.
idea.102.tags|observability,diagnostics
idea.103.title|Paper Journal editorial reading scale presets
idea.103.notes|Provide Comfortable and Compact serif line-height scales while preserving WCAG AA ink contrast.
idea.103.tags|design,typography,dual-skin
idea.104.title|Collapsible unchanged hunks in 64KiB Diff Reader
idea.104.notes|Fold long unchanged context lines by default and expand on tap for faster mobile patch reviews.
idea.104.tags|reader,diff
idea.105.title|Single-flight token refresh mutex with skew guard
idea.105.notes|Coalesce parallel refresh callers under one mutex and renew 30 seconds before expiry.
idea.105.tags|auth,concurrency
issue.201.title|Concurrent route probes reset SSE cursor on handover
issue.201.desc|When switching from Wi-Fi to cellular, an older LAN probe resolves out of order and resets Last-Event-ID to seq 0. Guarded with monotonic routeEpoch and single-flight failover lock.
issue.202.title|Verify dual-skin contrast and 360dp narrow layout
issue.202.desc|Confirm Liquid Glass frosted sheets and Paper Journal cards pass WCAG AA contrast and show zero clipping at 360dp width with 1.15x font scale.
issue.203.title|Preserve scroll anchor across Rendered/Raw Markdown toggle
issue.203.desc|Switching between Rendered and Raw views in FileAndDiffReaderSheet should retain approximate reading offset for long design notes.
issue.204.title|Pre-expiry skew prevents concurrent 401 refresh storms
issue.204.desc|Verified with 64-way concurrency tests; only one upstream refresh request executes per expiry boundary.
coord.gateway|Gateway Failover Coordinator
coord.ui|Dual-Skin UI Coordinator
coord.reader|Native Reader Coordinator
coord.auth|Auth Service Coordinator
batch.04.title|Route Failover & Dual-Skin Polish Train
batch.03.title|Auth Single-Flight Stability Release
mission.01.title|Dual-Skin Contrast Audit & 60fps Motion Verification
mission.01.mem1.title|Token & Contrast Auditor
mission.01.mem1.headline|Auditing 42 dual-skin components for WCAG AA contrast and surface hygiene
mission.01.mem2.title|Motion & Scroll Profiler
mission.01.mem2.headline|200-turn fast scroll and bottom sheet spring verified at 0 dropped frames
mission.02.title|Gateway Route Failover Hardening
mission.02.mem1.title|Failover Mutex Worker
mission.02.mem1.headline|Landed monotonic routeEpoch lock and 24 SSE reconnect regression cases
slash.model.desc|Switch model and reasoning effort for the next turn
slash.model.aliases|model,reasoning,thinking,effort
slash.outline.desc|Open hierarchical session outline and jump anchors
slash.outline.aliases|outline,toc,jump,nav
slash.plan.desc|Draft a step-by-step implementation plan before editing files
slash.plan.aliases|plan,design,steps,roadmap
slash.goal.desc|Start a cross-turn long-goal mission with checklist tracking
slash.goal.aliases|goal,target,mission,objective
slash.compact.desc|Compact conversation history while preserving key decisions
slash.compact.aliases|compact,compress,summarize,context
slash.review.desc|Review current changes for regressions, edge cases, and tests
slash.review.aliases|review,audit,check,diff
slash.status.desc|Summarize active task status, changed files, and open checks
slash.status.aliases|status,summary,progress
slash.diff.desc|Inspect workspace diff stats and recently modified files
slash.diff.aliases|diff,changes,patch,git
slash.test.desc|Run targeted unit tests and summarize pass/fail evidence
slash.test.aliases|test,verify,unit,check
slash.brainstorm.desc|Compare architecture trade-offs and alternative approaches
slash.brainstorm.aliases|brainstorm,options,ideas,tradeoff
slash.reply.default_scope|current demo workspace
slash.reply.plan|**[Offline Demo · /plan]** Drafted implementation steps for **{args}**:\n\n1. Inspect touched modules and confirm state contracts.\n2. Apply minimal root-cause patch with bilingual & dual-skin parity.\n3. Run targeted unit tests and verify zero regressions.
slash.reply.review|**[Offline Demo · /review]** Checked **{args}**:\n\n- **Correctness**: Monotonic epoch guard prevents stale probe overwrite.\n- **Regression Risk**: Low — 24/24 failover tests green, ETag 304 preserved.\n- **Suggestion**: Keep structured reconnect metrics behind a bounded ring buffer.
slash.reply.status|**[Offline Demo · /status]** Sandbox snapshot:\n\n- **Branch**: `fix/sse-failover-mutex`\n- **Changed Files**: `RouteFailoverGuard.mjs`, `SseReconnectTest.mjs`\n- **Checks**: 19/24 failover cases passed, 3 follow-ups queued.
slash.reply.diff|**[Offline Demo · /diff]** Workspace summary:\n\n- `gateway/http/RouteFailoverGuard.mjs` (`+13 -2`)\n- `tests/SseReconnectTest.mjs` (`+16 -0`)\n- Tap any tool card in chat to open the bounded 64KiB native Diff Reader.
slash.reply.test|**[Offline Demo · /test]** Ran demo suite for **{args}**:\n\n- `RouteFailoverGuardTest`: 12/12 passed\n- `SseReconnectTest`: 12/12 passed\n- Total duration: `1.4s` (0 failures).
slash.reply.brainstorm|**[Offline Demo · /brainstorm]** Options for **{args}**:\n\n- **Option A (Recommended)**: Single-flight lock + 2-probe hysteresis — minimal surface, deterministic recovery.\n- **Option B**: Dual active sockets — faster cutover, higher battery and duplicate-event complexity.
slash.reply.compact|**[Offline Demo · /compact]** Context compacted cleanly in local sandbox: preserved architecture decisions, active goal checklist, and verification status.
slash.reply.default|**[Offline Demo · {cmd}]** Executed locally in Offline Showcase sandbox ({args}).
goal.focus.live|Running 24-case failover & ETag 304 continuity suite (19/24 passed)
goal.focus.agy|Confirming Paper Journal density & WCAG AA ink contrast before release
goal.agy.step1|Audit Liquid Glass and Paper Journal surface tokens
goal.agy.step2|Benchmark 200-turn fast scroll and sheet springs at 60fps
goal.agy.step3|Verify 360dp narrow viewport and 1.15x font scale zero-clipping
goal.agy.step4|Publish dual-skin parity sign-off summary
goal.new.step1|Clarify scope and acceptance criteria for {obj}
goal.new.step2|Execute core changes and inspect edge cases for {obj}
goal.new.step3|Run verification suite and capture concise delivery summary
goal.past.live.paused.title|Prototype QUIC multiplexed stream transport
goal.past.live.paused.detail|Paused after benchmark showed HTTP/2 SSE + Relay failover already met mobile latency budget; kept design notes for v2.
goal.past.agy.done.title|Unify dual-skin semantic color & elevation tokens
goal.past.agy.done.detail|Consolidated Liquid Glass frosted surfaces and Paper Journal cotton cards behind AdaptiveSheetTokens with 100% test pass.
goal.past.agy.paused.title|Evaluate foldable tablet split-pane composer layout
goal.past.agy.paused.detail|Paused until phone portrait/landscape polish ships; initial breakpoint notes recorded.
goal.past.auth.done.title|Eliminate parallel token refresh race conditions
goal.past.auth.done.detail|Landed single-flight Mutex refresh with 30s pre-expiry skew and 18/18 passing concurrency tests.
goal.past.auth.paused.title|Add background device session revocation push
goal.past.auth.paused.detail|Paused pending push-channel contract sign-off; local token invalidation path already verified.
goal.past.reader.paused.title|Add side-by-side landscape split diff mode
goal.past.reader.paused.detail|Paused after unified vertical diff passed 360dp readability checks; scheduled for reader v2.
metrics.summary|Offline Showcase Sandbox · Uptime 4h 18m · Memory 84.2 MB RSS / 46.8 MB Heap · HTTP 142 reqs (avg 12 ms, p95 28 ms) · SSE 1 active · 63.4 chars/s · 0 dropped frames
""".trimIndent()

    private val ZH_COPY_TABLE = """
idea.101.title|局域网与中继探活防抖迟滞
idea.101.notes|从云中继切回局域网前要求连续 2 次健康探活通过，避免 Wi-Fi 边缘抖动导致频繁来回切路。
idea.101.tags|网关,流式重连,稳定性
idea.102.title|重连诊断日志结构化导出
idea.102.notes|切路时输出紧凑的 routeEpoch 与 Last-Event-ID 交接摘要，方便手机端一键排查问题。
idea.102.tags|可观测性,诊断
idea.103.title|纸质手账正文字号与行距档位
idea.103.notes|提供舒展与紧凑两档衬线排版节奏，同时严格守住 WCAG AA 墨色对比度。
idea.103.tags|视觉,排版,双皮肤
idea.104.title|64KiB 代码差异阅览器上下文折叠
idea.104.notes|默认折叠大段未改动上下文行，点按按需展开，提升移动端长补丁审阅效率。
idea.104.tags|阅览器,代码差异
idea.105.title|单飞令牌刷新互斥锁与提前续期窗口
idea.105.notes|并发刷新请求收敛进同一把互斥锁，并在过期前 30 秒提前触发续期。
idea.105.tags|鉴权,并发控制
issue.201.title|Wi-Fi 切蜂窝时并发探活重置 SSE 游标
issue.201.desc|弱网切路期间旧局域网探活乱序返回，导致 Last-Event-ID 被重置回 seq 0。已引入单调递增 routeEpoch 与单飞切换锁收口。
issue.202.title|双皮肤弹层对比度与 360dp 窄屏零裁切核验
issue.202.desc|核对液态玻璃磨砂弹层与纸质手账卡片达到 WCAG AA 对比度，并在 360dp 宽屏与 1.15 倍字体下零裁切。
issue.203.title|Markdown 渲染/源码切换时保留滚动锚点
issue.203.desc|在 FileAndDiffReaderSheet 中切换渲染态与源码态时，保留长设计文档的大致阅读位置。
issue.204.title|令牌过期提前量消除并发 401 风暴
issue.204.desc|64 路并发压测验证通过，每个过期边界仅发起 1 次上游刷新请求。
coord.gateway|网关热切换统筹
coord.ui|双皮肤体验统筹
coord.reader|原生阅览器统筹
coord.auth|鉴权服务统筹
batch.04.title|路由热切换与双皮肤体验批次
batch.03.title|令牌单飞稳定版发布
mission.01.title|双皮肤对比度审计与 60fps 动效核验
mission.01.mem1.title|令牌与对比度审计员
mission.01.mem1.headline|正在核查 42 个双皮肤组件的 WCAG AA 对比度与材质红线
mission.01.mem2.title|动效与滚动性能评估员
mission.01.mem2.headline|200 轮长对话快速滚动与底部面板弹簧全程 0 掉帧
mission.02.title|网关路由热切换竞态加固
mission.02.mem1.title|热切换互斥锁工蜂
mission.02.mem1.headline|已落地单调 routeEpoch 互斥锁与 24 项 SSE 重连回归测试
slash.model.desc|切换下一轮使用的模型与思考推理档位
slash.model.aliases|模型,推理,思考,model,thinking
slash.outline.desc|打开分层会话目录并快速跳转到关键锚点
slash.outline.aliases|目录,大纲,导航,outline,toc
slash.plan.desc|先梳理分步实施计划，确认边界后再动手改动
slash.plan.aliases|规划,计划,方案,plan,steps
slash.goal.desc|开启跨轮次长目标模式，持续跟踪步骤与验收标准
slash.goal.aliases|目标,长任务,任务,goal,target
slash.compact.desc|压缩对话历史上下文，保留关键结论与未完成项
slash.compact.aliases|压缩,精简,总结,compact,context
slash.review.desc|审查当前改动，排查回归风险、边界条件与测试缺口
slash.review.aliases|审查,评审,检查,review,audit
slash.status.desc|汇总当前任务进度、改动文件与待核验检查项
slash.status.aliases|状态,进度,摘要,status,progress
slash.diff.desc|查看当前工作区变更统计与最近修改的文件差异
slash.diff.aliases|差异,改动,补丁,diff,changes
slash.test.desc|运行对应模块的单元测试并汇总通过/失败定位
slash.test.aliases|测试,单测,验证,test,verify
slash.brainstorm.desc|围绕当前需求对比多种实现方案与架构取舍
slash.brainstorm.aliases|头脑风暴,方案对比,思路,brainstorm,ideas
slash.reply.default_scope|当前离线示例工作区
slash.reply.plan|**[离线体验 · /plan]** 已为 **{args}** 生成实施计划：\n\n1. 核对受影响模块与状态契约边界。\n2. 在根因处做最小完整改动，保持中英文与双皮肤一致。\n3. 执行针对性单元测试，确认零回归。
slash.reply.review|**[离线体验 · /review]** 已完成 **{args}** 审查：\n\n- **正确性**：单调递增 `routeEpoch` 互斥锁已消除旧探活覆盖风险。\n- **回归风险**：低 —— 24/24 项切路回归用例通过，ETag 304 复用正常。\n- **建议**：将重连诊断指标收敛在有界环形缓冲区内。
slash.reply.status|**[离线体验 · /status]** 本地沙盒快照：\n\n- **分支**：`fix/sse-failover-mutex`\n- **已改文件**：`RouteFailoverGuard.mjs`、`SseReconnectTest.mjs`\n- **当前校验**：19/24 项切路用例通过，下方托盘仍有 3 条排队后续指令。
slash.reply.diff|**[离线体验 · /diff]** 工作区差异摘要：\n\n- `gateway/http/RouteFailoverGuard.mjs`（`+13 -2`）\n- `tests/SseReconnectTest.mjs`（`+16 -0`）\n- 点开对话中的工具卡片即可用 64KiB 原生 Diff 阅览器查看逐行对比。
slash.reply.test|**[离线体验 · /test]** 已执行 **{args}** 示例测试套件：\n\n- `RouteFailoverGuardTest`：12/12 通过\n- `SseReconnectTest`：12/12 通过\n- 总耗时：`1.4s`（0 失败）。
slash.reply.brainstorm|**[离线体验 · /brainstorm]** 关于 **{args}** 的备选方案对比：\n\n- **方案 A（推荐）**：单飞切换锁 + 连续 2 次探活迟滞，改动收敛且状态机确定性强。\n- **方案 B**：双链路并行保活，切路更快但电量开销和事件去重复杂度更高。
slash.reply.compact|**[离线体验 · /compact]** 已在本地沙盒完成上下文压缩：完整保留架构决定、当前目标步骤与验收结论。
slash.reply.default|**[离线体验 · {cmd}]** 已在本地沙盒执行完成（{args}）。
goal.focus.live|正在运行 24 项切路与 ETag 304 续传回归测试（19/24 通过）
goal.focus.agy|正在确认纸质手账排版密度与 WCAG AA 墨色对比度
goal.agy.step1|核对液态玻璃与纸质手账表面令牌隔离
goal.agy.step2|压测 200 轮长对话滚动与面板弹簧 60fps 帧率
goal.agy.step3|校验 360dp 窄屏与 1.15 倍字体零裁切
goal.agy.step4|输出双皮肤一致性发布验收摘要
goal.new.step1|梳理「{obj}」的目标边界与验收标准
goal.new.step2|推进「{obj}」的核心改动并核对边界条件
goal.new.step3|运行验证套件并汇总精简交付结论
goal.past.live.paused.title|预研 QUIC 多路复用流式传输通道
goal.past.live.paused.detail|基准测试表明 HTTP/2 SSE + 中继热切换已满足移动端延迟目标，已暂停并保留 v2 备选笔记。
goal.past.agy.done.title|统一双皮肤语义色板与层级表面令牌
goal.past.agy.done.detail|已将液态玻璃磨砂底板与纸质手账棉纸卡片收敛到 AdaptiveSheetTokens，相关单测全绿。
goal.past.agy.paused.title|评估折叠屏与平板分栏输入布局
goal.past.agy.paused.detail|待手机端竖屏与横屏收尾后再继续，已沉淀初步断点笔记。
goal.past.auth.done.title|消除并发令牌刷新竞态与 401 风暴
goal.past.auth.done.detail|已落地单飞 Mutex 刷新锁与 30 秒过期提前量，18/18 项并发单测通过。
goal.past.auth.paused.title|补充多设备后台会话吊销推送
goal.past.auth.paused.detail|等待推送通道协议拍板后恢复，本地令牌失效链路已完成验证。
goal.past.reader.paused.title|支持横屏左右分栏代码差异对比
goal.past.reader.paused.detail|竖屏统一 Diff 已通过 360dp 可读性核验，分栏模式暂缓至阅览器 v2。
metrics.summary|离线体验沙盒 · 运行 4h 18m · 内存 84.2 MB RSS / 46.8 MB Heap · HTTP 142 次请求（均值 12 ms / p95 28 ms） · 活跃 SSE 1 路 · 63.4 字/秒 · 0 丢帧
""".trimIndent()
}
