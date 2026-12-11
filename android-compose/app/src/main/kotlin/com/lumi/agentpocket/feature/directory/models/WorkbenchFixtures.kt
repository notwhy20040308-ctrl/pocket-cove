package com.lumi.agentpocket

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.BillingInfo
import com.lumi.agentpocket.WorkbenchModels.CreditsInfo
import com.lumi.agentpocket.WorkbenchModels.FixtureScenario
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.PlanInfo
import com.lumi.agentpocket.WorkbenchModels.PlanStepItem
import com.lumi.agentpocket.WorkbenchModels.PlatformScheduleItem
import com.lumi.agentpocket.WorkbenchModels.QuotaPool
import com.lumi.agentpocket.WorkbenchModels.QuotaWindow
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import com.lumi.agentpocket.WorkbenchModels.SharedChangeItem
import com.lumi.agentpocket.WorkbenchModels.deduplicatePools

internal object WorkbenchFixtures {
    val offlineCreatePlatforms = listOf(
        PlatformDescriptor("codex", "Codex", "codex", null, "windowed", "demo:codex", true, setOf("canCreate"), createPolicySupported = true),
        PlatformDescriptor("antigravity", "Antigravity", "antigravity", null, "bucketed", "demo:antigravity", true, setOf("canCreate"), requiresInitialMessage = true),
    )

    const val OFFLINE_DEMO_PREFIX = "fixture:demo:"
    const val DEMO_LIVE_QUEUE_SESSION_ID = "fixture:demo:codex-live-queue"
    const val DEMO_CODEX_SESSION_ID = "fixture:demo:codex-auth"
    const val DEMO_AGY_SESSION_ID = "fixture:demo:agy-dualskin"
    const val DEMO_READER_SESSION_ID = "fixture:demo:agy-reader"

    fun isOfflineDemoSessionId(sessionId: String?): Boolean =
        sessionId?.startsWith(OFFLINE_DEMO_PREFIX) == true

    fun offlineDemoSessions(isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.sessions(isZh)

    fun offlineDemoSessions(context: Context): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.sessions(context)

    fun offlineDemoProjects(sessions: List<PocketModels.SessionItem>): List<TimelineModel.ProjectGroup> {
        val arr = JSONArray()
        sessions.forEach { session ->
            session.raw?.let(arr::put)
        }
        return TimelineModel.buildFallback(arr)
    }

    fun offlineDemoDirectoryAccounts(isZh: Boolean): Map<String, AccountQuotaOverview> =
        OfflineDemoPackRepository.accounts(isZh)

    fun offlineDemoDirectoryAccounts(context: Context): Map<String, AccountQuotaOverview> =
        OfflineDemoPackRepository.accounts(context)

    fun offlineDemoMessages(sessionId: String, isZh: Boolean): List<JSONObject> =
        OfflineDemoPackRepository.messages(sessionId, isZh)

    fun offlineDemoMessages(sessionId: String, context: Context): List<JSONObject> =
        OfflineDemoPackRepository.messages(sessionId, context)

    fun offlineDemoTurnProcess(sessionId: String, turnId: String, isZh: Boolean): TurnProcessDetail =
        OfflineDemoPackRepository.turnProcess(sessionId, isZh)

    fun offlineDemoTurnProcess(sessionId: String, turnId: String, context: Context): TurnProcessDetail =
        OfflineDemoPackRepository.turnProcess(sessionId, context)

    fun offlineDemoActivityDetail(sessionId: String, activityId: String, isZh: Boolean): ToolActivityDetail =
        OfflineDemoPackRepository.activityDetail(sessionId, activityId, isZh)

    fun offlineDemoActivityDetail(sessionId: String, activityId: String, context: Context): ToolActivityDetail =
        OfflineDemoPackRepository.activityDetail(sessionId, activityId, context)

    fun offlineDemoInitialQueuedOperations(sessionId: String, isZh: Boolean): List<QueuedOperationItem> =
        OfflineDemoPackRepository.initialQueuedOperations(sessionId, isZh)

    fun offlineDemoInitialQueuedOperations(sessionId: String, context: Context): List<QueuedOperationItem> =
        OfflineDemoPackRepository.initialQueuedOperations(sessionId, context)

    fun offlineDemoRunProgress(sessionId: String, isZh: Boolean): RunProgressModels.RunProgressSnapshot? =
        OfflineDemoPackRepository.runProgress(sessionId, isZh)

    fun offlineDemoRunProgress(sessionId: String, context: Context): RunProgressModels.RunProgressSnapshot? =
        OfflineDemoPackRepository.runProgress(sessionId, context)

    fun offlineDemoPendingInteractions(isZh: Boolean): List<PendingInteraction> =
        OfflineDemoPackRepository.pendingInteractions(isZh)

    fun offlineDemoPendingInteractions(context: Context): List<PendingInteraction> =
        OfflineDemoPackRepository.pendingInteractions(context)

    fun offlineDemoSubagentSessions(parentSessionId: String, isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.subagentSessions(parentSessionId, isZh)

    fun offlineDemoSubagentSessions(parentSessionId: String, context: Context): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.subagentSessions(parentSessionId, context)

    fun offlineDemoContextSnapshot(
        sessionId: String,
        agent: String,
        modelId: String? = null
    ): SessionContextSnapshot =
        OfflineDemoPackRepository.contextSnapshot(sessionId, agent, modelId)

    fun offlineDemoTelemetry(
        sessionId: String,
        agent: String,
        modelId: String? = null,
        isZh: Boolean = false
    ): SessionTelemetryModels.SessionTelemetrySnapshot =
        OfflineDemoPackRepository.telemetry(sessionId, agent, modelId, isZh)

    fun offlineDemoTelemetry(
        sessionId: String,
        agent: String,
        modelId: String? = null,
        context: Context
    ): SessionTelemetryModels.SessionTelemetrySnapshot =
        OfflineDemoPackRepository.telemetry(sessionId, agent, modelId, context)

    fun offlineDemoRoundUsage(
        sessionId: String,
        part: RoundUsagePart,
        agentScope: String,
        isZh: Boolean
    ): RoundUsageResponse =
        OfflineDemoPackRepository.roundUsage(sessionId, part, agentScope, isZh)

    fun offlineDemoRoundUsage(
        sessionId: String,
        part: RoundUsagePart,
        agentScope: String,
        context: Context
    ): RoundUsageResponse =
        OfflineDemoPackRepository.roundUsage(sessionId, part, agentScope, context)

    fun offlineDemoUsageHeatmap(days: Int = 28, isZh: Boolean = false): UsageHeatmapSnapshot =
        OfflineDemoPackRepository.usageHeatmap(days, isZh)

    fun offlineDemoUsageHeatmap(days: Int = 28, context: Context): UsageHeatmapSnapshot =
        OfflineDemoPackRepository.usageHeatmap(days, context)

    fun offlineDemoUsageRecap(period: String, isZh: Boolean): UsageRecapSnapshot =
        OfflineDemoPackRepository.usageRecap(period, isZh)

    fun offlineDemoUsageRecap(period: String, context: Context): UsageRecapSnapshot =
        OfflineDemoPackRepository.usageRecap(period, context)

    fun offlineDemoModelSettings(
        sessionId: String,
        agent: String,
        isZh: Boolean = false
    ): SessionCapabilities.ModelSettingsState =
        OfflineDemoPackRepository.modelSettings(sessionId, agent, isZh)

    fun offlineDemoModelSettings(
        sessionId: String,
        agent: String,
        context: Context
    ): SessionCapabilities.ModelSettingsState =
        OfflineDemoPackRepository.modelSettings(sessionId, agent, context)

    fun offlineDemoCodexPermissions(): CodexSessionPermissionsSnapshot =
        OfflineDemoPackRepository.codexPermissions()

    fun offlineDemoAntigravityPermissions(): AntigravityPlatformPermissionsSnapshot =
        OfflineDemoPackRepository.antigravityPermissions()

    fun offlineDemoSimulatedReply(sessionId: String, agent: String, userText: String, isZh: Boolean): String =
        OfflineDemoPackRepository.simulatedReply(sessionId, agent, userText, isZh)

    fun offlineDemoSimulatedReply(sessionId: String, agent: String, userText: String, context: Context): String =
        OfflineDemoPackRepository.simulatedReply(sessionId, agent, userText, context)

    fun offlineDemoSearchSessions(query: String, isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.searchSessions(query, isZh)

    fun offlineDemoSearchSessions(query: String, context: Context): List<PocketModels.SessionItem> =
        OfflineDemoPackRepository.searchSessions(query, context)

    fun offlineDemoSearchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        isZh: Boolean
    ): ChatRemoteSearchState = OfflineDemoPackRepository.searchMessages(sessionId, query, limit, isZh)

    fun offlineDemoSearchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        context: Context,
        extraMessages: List<JSONObject>? = null
    ): ChatRemoteSearchState = OfflineDemoPackRepository.searchMessages(sessionId, query, limit, context, extraMessages)

    fun fixtureAccountOverview(scenario: FixtureScenario, platform: String = "codex"): AccountQuotaOverview {
        val nowSec = System.currentTimeMillis() / 1000L
        val obsIso = PocketModels.nowIsoUtc()
        return when (scenario) {
            FixtureScenario.DUAL_WINDOW -> AccountQuotaOverview(
                accountRef = "acct_codex_desktop_01",
                platform = platform.ifBlank { "codex" },
                accountAlias = "主工作账号 (Codex Desktop)",
                loginState = "已登录",
                status = ObservationStatus.AVAILABLE,
                source = "fixture:codex-app-server",
                observedAt = obsIso,
                plan = PlanInfo(type = "Pro", expiresAtSec = nowSec + 18L * 86400L, billingCycle = "月付"),
                quotaPools = deduplicatePools(
                    listOf(
                        QuotaPool(
                            id = "codex-primary",
                            name = "标准与推理共享池",
                            modelIds = listOf("gpt-5.4", "gpt-5.3-codex", "gpt-6.2-sol"),
                            windows = listOf(
                                QuotaWindow(
                                    durationSeconds = 18000L,
                                    usedPercent = 42.0,
                                    resetsAtSec = nowSec + 9420L,
                                    limit = 100.0,
                                    remaining = 58.0,
                                    unit = "次"
                                ),
                                QuotaWindow(
                                    durationSeconds = 604800L,
                                    usedPercent = 18.0,
                                    resetsAtSec = nowSec + 374400L
                                )
                            )
                        ),
                        QuotaPool(
                            id = "codex-spark",
                            name = "轻量模型独立池",
                            modelIds = listOf("gpt-5.3-mini", "gemini-3.8-flash"),
                            windows = listOf(
                                QuotaWindow(
                                    durationSeconds = 18000L,
                                    usedPercent = 12.0,
                                    resetsAtSec = nowSec + 10800L
                                )
                            )
                        )
                    )
                ),
                credits = CreditsInfo(available = 12.5, resetAmount = 20.0, expiresAtSec = nowSec + 18L * 86400L, unit = "USD", source = "fixture:platform"),
                billing = BillingInfo(amount = 20.0, currency = "USD", period = "本月", source = "fixture:platform"),
                isFixture = true
            )

            FixtureScenario.UNKNOWN_EXPIRY_ZERO -> AccountQuotaOverview(
                accountRef = "acct_codex_plus_02",
                platform = platform.ifBlank { "codex" },
                accountAlias = "备选 Plus 账号",
                loginState = "已登录",
                status = ObservationStatus.AVAILABLE,
                source = "fixture:account-rateLimits",
                observedAt = obsIso,
                // expiresAt intentionally omitted (null) -> UI omits expiry row cleanly
                plan = PlanInfo(type = "Plus", expiresAtSec = null, billingCycle = null),
                quotaPools = listOf(
                    QuotaPool(
                        id = "plus-shared",
                        name = "Plus 主额度池",
                        modelIds = listOf("gpt-5.4", "gpt-5.3-codex"),
                        windows = listOf(
                            QuotaWindow(
                                durationSeconds = 18000L,
                                usedPercent = 100.0,
                                resetsAtSec = nowSec + 4200L,
                                limit = 50.0,
                                remaining = 0.0, // Numeric 0 MUST render as "0 / 50 次" and "剩 0%"
                                unit = "次"
                            ),
                            QuotaWindow(
                                durationSeconds = 604800L,
                                usedPercent = 64.0,
                                resetsAtSec = nowSec + 259200L
                            )
                        )
                    )
                ),
                // Numeric 0 credits preserved literally; billing omitted because upstream doesn't report it
                credits = CreditsInfo(available = 0.0, resetAmount = 0.0, expiresAtSec = null, unit = "点数", source = "fixture:platform"),
                billing = null,
                limitReason = "5 小时额度已用尽，等待下一次窗口重置",
                isFixture = true
            )

            FixtureScenario.OFFLINE_STALE -> AccountQuotaOverview(
                accountRef = "acct_relay_cache_03",
                platform = platform.ifBlank { "codex" },
                accountAlias = "家中 PC 缓存快照",
                loginState = "节点离线",
                status = ObservationStatus.STALE,
                source = "relay_cache",
                observedAt = "2026-11-23T02:15:00Z",
                plan = PlanInfo(type = "Pro", expiresAtSec = null),
                quotaPools = listOf(
                    QuotaPool(
                        id = "cached-main",
                        name = "最近观测主池",
                        modelIds = emptyList(),
                        windows = listOf(
                            QuotaWindow(durationSeconds = 18000L, usedPercent = 35.0, resetsAtSec = nowSec + 5400L),
                            QuotaWindow(durationSeconds = 604800L, usedPercent = 22.0, resetsAtSec = nowSec + 432000L)
                        ),
                        status = ObservationStatus.STALE,
                        source = "relay_cache",
                        observedAt = "2026-11-23T02:15:00Z"
                    ),
                    QuotaPool(
                        id = "extra-pool",
                        name = "扩展模型池",
                        modelIds = listOf("o4-pro"),
                        windows = emptyList(),
                        status = ObservationStatus.UNAVAILABLE,
                        source = "relay_cache",
                        observedAt = "2026-11-23T02:15:00Z"
                    )
                ),
                credits = null,
                billing = null,
                isFixture = true
            )

            FixtureScenario.PARTIAL_CAPABILITIES -> AccountQuotaOverview(
                accountRef = "acct_multi_platform_04",
                platform = platform.ifBlank { "antigravity" },
                accountAlias = "跨平台部分能力示例",
                loginState = "已登录",
                status = ObservationStatus.UNSUPPORTED,
                source = "fixture:platform-probe",
                observedAt = obsIso,
                plan = PlanInfo(type = "Workspace", expiresAtSec = null),
                quotaPools = emptyList(),
                credits = null,
                billing = null,
                isFixture = true
            )

            FixtureScenario.LIVE -> AccountQuotaOverview(
                accountRef = "",
                platform = platform,
                status = ObservationStatus.UNAVAILABLE,
                source = "gateway",
                observedAt = obsIso,
                isFixture = false
            )
        }
    }

    fun fixtureContextSnapshot(scenario: FixtureScenario, currentModelId: String? = null): SessionContextSnapshot {
        val obsIso = PocketModels.nowIsoUtc()
        return when (scenario) {
            FixtureScenario.DUAL_WINDOW -> SessionContextSnapshot(
                status = ObservationStatus.AVAILABLE,
                source = "fixture:thread-tokenUsage",
                observedAt = obsIso,
                inputTokens = 48_640L,
                cachedInputTokens = 31_200L,
                outputTokens = 4_120L,
                contextWindowTokens = 128_000L,
                compactionCount = 1,
                lastCompactedAt = obsIso,
                scope = "latest_request",
                ttfbMs = 420L,
                charsPerSec = 58.4,
                requestedModelId = currentModelId ?: "gpt-5.4",
                actualModelId = currentModelId ?: "gpt-5.4",
                isFixture = true
            )

            FixtureScenario.UNKNOWN_EXPIRY_ZERO -> SessionContextSnapshot(
                status = ObservationStatus.AVAILABLE,
                source = "fixture:thread-tokenUsage",
                observedAt = obsIso,
                inputTokens = 112_800L,
                cachedInputTokens = 0L, // Numeric 0 cache tokens preserved literally
                outputTokens = 2_950L,
                contextWindowTokens = 128_000L,
                compactionCount = 0, // Numeric 0 compactions preserved literally
                scope = "latest_request",
                requestedModelId = "gpt-5.4",
                actualModelId = "gpt-5.3-codex",
                rerouteReason = "5 小时额度到达上限，平台自动切换至备选路由",
                isFixture = true
            )

            FixtureScenario.OFFLINE_STALE -> SessionContextSnapshot(
                status = ObservationStatus.STALE,
                source = "relay_cache",
                observedAt = "2026-11-23T02:15:00Z",
                inputTokens = 32_100L,
                cachedInputTokens = 18_000L,
                outputTokens = 1_850L,
                contextWindowTokens = 128_000L,
                scope = "latest_request",
                isFixture = true
            )

            FixtureScenario.PARTIAL_CAPABILITIES -> SessionContextSnapshot(
                status = ObservationStatus.UNAVAILABLE,
                source = "fixture:platform-probe",
                observedAt = obsIso,
                scope = "latest_request",
                isFixture = true
            )

            FixtureScenario.LIVE -> SessionContextSnapshot(
                status = ObservationStatus.UNAVAILABLE,
                source = "gateway",
                observedAt = obsIso,
                isFixture = false
            )
        }
    }

    fun fixtureModelSettings(scenario: FixtureScenario, sessionId: String): SessionCapabilities.ModelSettingsState {
        val opts = listOf(
            SessionCapabilities.ModelOption(
                id = "gpt-5.4",
                label = "GPT-5.4",
                thinking = listOf(
                    SessionCapabilities.ThinkingOption("low", "低"),
                    SessionCapabilities.ThinkingOption("medium", "中"),
                    SessionCapabilities.ThinkingOption("high", "高")
                ),
                defaultThinking = "high"
            ),
            SessionCapabilities.ModelOption(
                id = "gpt-5.3-codex",
                label = "GPT-5.3-Codex",
                thinking = listOf(
                    SessionCapabilities.ThinkingOption("low", "低"),
                    SessionCapabilities.ThinkingOption("high", "高")
                ),
                defaultThinking = "high"
            ),
            SessionCapabilities.ModelOption(
                id = "gpt-5.3-mini",
                label = "GPT-5.3-Mini",
                thinking = listOf(SessionCapabilities.ThinkingOption("low", "低")),
                defaultThinking = "low"
            )
        )
        return SessionCapabilities.ModelSettingsState(
            sessionId = sessionId,
            revision = "fixture-r1",
            scope = "session",
            effective = "next_turn",
            provider = "Codex Desktop (联调示例)",
            currentModelId = "gpt-5.4",
            currentThinking = "high",
            options = opts,
            writable = scenario != FixtureScenario.OFFLINE_STALE && scenario != FixtureScenario.PARTIAL_CAPABILITIES
        )
    }

    fun fixturePlanSteps(): List<PlanStepItem> = listOf(
        PlanStepItem("step-1", "核对工作台能力契约与字段归属", "completed"),
        PlanStepItem("step-2", "同步双额度窗与上下文占用投影", "in_progress"),
        PlanStepItem("step-3", "验证插入当前轮与 409 轮次冲突回执", "pending")
    )

    fun fixturePlatformSchedules(): List<PlatformScheduleItem> {
        val nowSec = System.currentTimeMillis() / 1000L
        return listOf(
            PlatformScheduleItem(
                id = "sched-assistant-morning",
                platform = "antigravity",
                kind = "wakeup",
                title = "早安工作台状态巡检与日程提醒",
                scheduleExpr = "每天 08:30",
                nextRunAtSec = nowSec + 18 * 3600L,
                status = "active",
                editable = false
            ),
            PlatformScheduleItem(
                id = "sched-codex-check",
                platform = "codex",
                kind = "schedule",
                title = "网关 mTLS 证书巡检",
                scheduleExpr = "每周一 03:00",
                nextRunAtSec = nowSec + 3 * 86400L,
                status = "active",
                editable = false
            )
        )
    }

    fun fixtureSharedChanges(): List<SharedChangeItem> = listOf(
        SharedChangeItem(
            id = "chg-p14-ui",
            projectId = "agent-pocket",
            resourceKey = "gateway/WORKBENCH-CONTRACT.md",
            revision = 4,
            state = "effective",
            facts = "P-14 账号视图统一使用 Unix 秒与双额度窗结构；UI 按能力分别展示排队与插入。",
            createdAt = PocketModels.nowIsoUtc()
        )
    )

    /**
     * Partial-capability fixture sessions demonstrating the 4 distinct capability combinations.
     */
    fun fixturePartialCapabilitySessions(): List<PocketModels.SessionItem> {
        val now = PocketModels.nowIsoUtc()
        val rawList = listOf(
            JSONObject().apply {
                put("id", "fixture:codex-full")
                put("agent", "codex")
                put("displayTitle", "Codex 完整能力（排队 + 插入 + 打断 + 撤回）")
                put("preview", "正在联调账号双额度窗与流式增量事件…")
                put("status", "running")
                put("currentTurnId", "turn-live-042")
                put("accountRef", "acct_codex_desktop_01")
                put("writable", true)
                put("updatedAt", now)
                put("capabilities", JSONArray(listOf("read", "observe", "send", "steer", "interruptTurn", "cancelQueued", "modelSettings", "sessionOutline")))
                put("project", JSONObject().put("id", "agent-pocket").put("name", "AgentPocket"))
            },
            JSONObject().apply {
                put("id", "fixture:companion-emergency")
                put("agent", "codex")
                put("displayTitle", "扩展会话（排队 + 全局急停 + 模型设置）")
                put("preview", "不含插入本轮与按轮打断，仅保留排队与急停")
                put("status", "running")
                put("accountRef", "acct_companion_01")
                put("writable", true)
                put("updatedAt", now)
                put("capabilities", JSONArray(listOf("read", "observe", "send", "emergencyStop", "modelSettings")))
                put("project", JSONObject().put("id", "agent-pocket").put("name", "AgentPocket"))
            },
            JSONObject().apply {
                put("id", "fixture:remote-queue")
                put("agent", "codex")
                put("displayTitle", "远端会话（仅排队发送）")
                put("preview", "仅声明 read / observe / send，不展示插入或打断按钮")
                put("status", "idle")
                put("writable", true)
                put("updatedAt", now)
                put("capabilities", JSONArray(listOf("read", "observe", "send")))
                put("project", JSONObject().put("id", "agent-pocket").put("name", "AgentPocket"))
            },
            JSONObject().apply {
                put("id", "fixture:agy-readonly")
                put("agent", "antigravity")
                put("displayTitle", "Antigravity（只读观察会话）")
                put("preview", "仅声明 read / observe，输入框与发送动作保持只读保护")
                put("status", "idle")
                put("writable", false)
                put("updatedAt", now)
                put("capabilities", JSONArray(listOf("read", "observe")))
                put("project", JSONObject().put("id", "agent-pocket").put("name", "AgentPocket"))
            }
        )
        return rawList.map { PocketModels.parseSession(it, null) }
    }
}
