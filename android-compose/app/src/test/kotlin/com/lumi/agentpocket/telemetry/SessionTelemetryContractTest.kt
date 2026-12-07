package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.SessionTelemetryModels.MetricTier
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTelemetryContractTest {

    @Test
    fun parsesAntigravityV2L1AndL2WithBucketsAndSteps() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "antigravity:0b892b5e",
            "platform" to "antigravity",
            "status" to "available",
            "source" to "antigravity.usage_monitor",
            "observedAt" to "2026-11-25T00:58:12.400Z",
            "telemetryRevision" to "7e4c1a9b2f0d8813",
            "agentScope" to "all",
            "inputBasis" to "excludes_cache_read",
            "overview" to mapOf(
                "status" to "available",
                "source" to "antigravity.usage_monitor",
                "observedAt" to "2026-11-25T00:58:12.400Z",
                "telemetryRevision" to "7e4c1a9b2f0d8813",
                "inputBasis" to "excludes_cache_read",
                "inputTokens" to 313038L,
                "freshInputTokens" to 3653L,
                "cachedInputTokens" to 309385L,
                "outputTokens" to 631L,
                "occupiedTokens" to 313669L,
                "contextWindowTokens" to 512000L,
                "usedPercent" to 61.3,
                "compactionLimitTokens" to 512000L,
                "compactionCount" to 0,
                "requestedModelId" to "MODEL_PLACEHOLDER_M532",
                "modelLabel" to "Gemini 4 Neon",
                "actualModelId" to "gemini-4-neon",
                "thinkingEffort" to "high",
                "calls" to mapOf("total" to 71, "main" to 71, "subagent" to 0, "compaction" to 0),
                "performance" to mapOf(
                    "tokPerSec" to 54.0,
                    "avgTokPerSec" to 89.5,
                    "speedBasis" to "request_total",
                    "speedSamples" to 58,
                    "ttfbMs" to 7012L,
                    "avgTtftMs" to 5820L,
                    "ttftBasis" to "native"
                ),
                "cache" to mapOf("latestPct" to 98.8, "sessionPct" to 96.4),
                "totals" to mapOf("prompt" to 6412300L, "cached" to 6181460L, "output" to 50422L, "thinking" to 18910L),
                "cost" to mapOf("sessionUsd" to 3.86, "latestStepUsd" to 0.0609, "basis" to "catalog_estimate", "unpricedCalls" to 0),
                "availability" to mapOf("buckets" to "available", "steps" to "available", "subagents" to "available", "cost" to "available")
            ),
            "buckets" to mapOf(
                "status" to "available",
                "source" to "antigravity.usage_monitor",
                "observedAt" to "2026-11-25T00:58:12.400Z",
                "alignedToTokens" to 313669L,
                "windowTokens" to 512000L,
                "postCompactionInherited" to false,
                "items" to listOf(
                    mapOf("key" to "tool_results", "label" to "工具结果", "tokens" to 204166L, "percent" to 65.1),
                    mapOf("key" to "memory_summary", "label" to "压缩摘要", "tokens" to 0L, "percent" to 0.0)
                )
            ),
            "stepsPage" to mapOf(
                "status" to "available",
                "totalCount" to 71,
                "returnedCount" to 1,
                "hasMore" to true,
                "nextBeforeStep" to "cursor-259",
                "items" to listOf(
                    mapOf(
                        "stepId" to "ag-259",
                        "stepIndex" to 259,
                        "turnIndex" to 19,
                        "createdAt" to "2026-11-21T17:02:17.692Z",
                        "agentId" to "main",
                        "agentLabel" to "主代理",
                        "agentKind" to "main",
                        "purpose" to "chat",
                        "modelId" to "MODEL_PLACEHOLDER_M532",
                        "modelLabel" to "Gemini 4 Neon (High)",
                        "responseModel" to "gemini-4-neon",
                        "status" to "done",
                        "promptTokens" to 313038L,
                        "cachedInputTokens" to 309385L,
                        "outputTokens" to 631L,
                        "thinkingTokens" to 185L,
                        "cacheHitPct" to 98.8,
                        "durationMs" to 11688L,
                        "ttftMs" to 7012L,
                        "tokPerSec" to 54.0,
                        "speedBasis" to "request_total",
                        "speedEligible" to true,
                        "costUsd" to 0.0609
                    )
                )
            )
        )

        val snap = SessionTelemetryModels.parseSessionTelemetryMap(raw)
        assertEquals("7e4c1a9b2f0d8813", snap.telemetryRevision)
        assertEquals(ObservationStatus.AVAILABLE, snap.status)
        val ov = snap.overview!!
        assertEquals("Gemini 4 Neon", ov.modelLabel)
        assertEquals("gemini-4-neon", ov.actualModelId)
        assertEquals(0, ov.compactionCount)
        assertEquals(0, ov.calls!!.subagent)
        assertEquals(89.5, ov.performance!!.avgTokPerSec!!, 0.01)
        assertNull(ov.charsPerSec) // tok/s must NOT leak into charsPerSec
        assertEquals(0, ov.cost!!.unpricedCalls)
        assertEquals(2, snap.buckets!!.items.size)
        assertEquals(0L, snap.buckets!!.items[1].tokens)
        assertTrue(snap.stepsPage!!.hasMore)
        assertEquals("ag-259", snap.stepsPage!!.items[0].stepId)
    }

    @Test
    fun codexUnsupportedBucketsAndLumiChildrenAndPaginationMerge() {
        val codexRaw = mapOf<String, Any?>(
            "sessionId" to "codex:abc",
            "platform" to "codex",
            "status" to "available",
            "source" to "codex.rollout",
            "observedAt" to "2026-11-25T01:03:53Z",
            "telemetryRevision" to "rev-codex",
            "buckets" to mapOf("status" to "unsupported", "items" to emptyList<Any>()),
            "stepsPage" to mapOf(
                "status" to "available",
                "totalCount" to 3,
                "returnedCount" to 1,
                "hasMore" to true,
                "nextBeforeStep" to "c-2",
                "items" to listOf(
                    mapOf(
                        "stepId" to "resp-3",
                        "stepIndex" to 3,
                        "createdAt" to "2026-11-25T01:03:53Z",
                        "modelId" to "gpt-6.2-sol",
                        "promptTokens" to 127452L,
                        "outputTokens" to 479L,
                        "speedEligible" to false,
                        "speedReason" to "multi_call_or_tool_turn"
                    )
                )
            )
        )
        val codex = SessionTelemetryModels.parseSessionTelemetryMap(codexRaw)
        assertEquals(ObservationStatus.UNSUPPORTED, codex.buckets!!.status)
        assertNull(codex.stepsPage!!.items[0].tokPerSec)
        assertEquals("多步/含工具轮", SessionTelemetryModels.speedReasonLabel(codex.stepsPage!!.items[0].speedReason))

        val nextPage = SessionTelemetryModels.TelemetryStepsPage(
            status = ObservationStatus.AVAILABLE,
            totalCount = 3,
            returnedCount = 2,
            hasMore = false,
            nextBeforeStep = null,
            items = listOf(
                codex.stepsPage!!.items[0], // duplicate should be deduped
                SessionTelemetryModels.TelemetryStepItem(
                    stepId = "resp-2",
                    stepIndex = 2,
                    createdAt = "2026-11-25T01:02:00Z",
                    agentId = "main",
                    agentLabel = "主代理",
                    agentKind = "main",
                    purpose = "chat",
                    modelId = "gpt-6.2-sol",
                    modelLabel = "gpt-6.2-sol",
                    status = "done",
                    promptTokens = 120000L,
                    outputTokens = 300L
                )
            )
        )
        val merged = SessionTelemetryModels.mergeOlderSteps(codex, nextPage)!!
        assertEquals(2, merged.stepsPage!!.items.size)
        assertFalse(merged.stepsPage!!.hasMore)

        // Display rule tier thresholds
        assertEquals(MetricTier.GOOD, SessionTelemetryModels.classifySpeedTier(62.0))
        assertEquals(MetricTier.INFO, SessionTelemetryModels.classifySpeedTier(40.0))
        assertEquals(MetricTier.WARN, SessionTelemetryModels.classifySpeedTier(25.0))
        assertEquals(MetricTier.DANGER, SessionTelemetryModels.classifySpeedTier(12.0))
        assertEquals(MetricTier.GOOD, SessionTelemetryModels.classifyCacheTier(95.0))
        assertEquals(MetricTier.DANGER, SessionTelemetryModels.classifyTtftTier(32_000L))
        assertEquals("$0.00", SessionTelemetryModels.formatCostUsd(0.0))
        assertEquals("<$0.001", SessionTelemetryModels.formatCostUsd(0.0004))
        assertEquals("上下文 61%(旧)", WorkbenchModels.formatTopBarContext(
            WorkbenchModels.SessionContextSnapshot(
                status = ObservationStatus.STALE,
                source = "relay_cache",
                observedAt = "2026-11-25T00:00:00Z",
                reportedUsedPercent = 61.3
            )
        ))
    }

    @Test
    fun parsesV11EnvironmentAnchorAndAlertMicroBadges() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "codex:01a17806",
            "platform" to "codex",
            "status" to "available",
            "source" to "codex.rollout",
            "observedAt" to "2026-11-25T02:10:00Z",
            "telemetryRevision" to "rev-env-1",
            "environment" to mapOf(
                "workspace" to "agent-pocket",
                "branch" to "candidate/session-telemetry-p46-20261125",
                "worktree" to true,
                "mode" to "plan",
                "permission" to "full",
                "personaRevision" to 20
            ),
            "alerts" to listOf(
                mapOf("code" to "near_compaction", "label" to "逼近压缩", "severity" to "warn"),
                mapOf("code" to "turn_aborted", "severity" to "danger")
            )
        )

        val l1 = WorkbenchModelParsers.parseSessionContextMap(raw)
        val env = l1.environment
        assertNotNull(env)
        assertEquals("agent-pocket", env?.workspace)
        assertTrue(env?.worktree == true)
        assertEquals(20, env?.personaRevision)
        assertEquals(
            listOf("agent-pocket", "worktree · candidate/session-telemetry-p46-20261125", "规划模式", "完全权限", "人格 v20"),
            env?.toCompactChips()
        )
        assertEquals(2, l1.alerts.size)
        assertEquals("逼近压缩", l1.alerts[0].label)
        assertEquals("轮次中断", l1.alerts[1].label)
        assertEquals("danger", l1.alerts[1].severity)

        val l2 = SessionTelemetryModels.parseSessionTelemetryMap(raw)
        assertEquals(env, l2.environment)
        assertEquals(2, l2.alerts.size)
    }

    @Test
    fun unifiesThinkingEffortLabelsAcrossGeminiCodexAndAiStudioBadges() {
        // Unified Chinese thinking effort labels
        assertEquals("关闭", SessionTelemetryModels.thinkingEffortLabel("off"))
        assertEquals("关闭", SessionTelemetryModels.thinkingEffortLabel("NONE"))
        assertEquals("极低", SessionTelemetryModels.thinkingEffortLabel("minimal"))
        assertEquals("极低", SessionTelemetryModels.thinkingEffortLabel("min"))
        assertEquals("低", SessionTelemetryModels.thinkingEffortLabel("low"))
        assertEquals("中", SessionTelemetryModels.thinkingEffortLabel("Medium"))
        assertEquals("中", SessionTelemetryModels.thinkingEffortLabel("med"))
        assertEquals("高", SessionTelemetryModels.thinkingEffortLabel("HIGH"))
        assertEquals("极高", SessionTelemetryModels.thinkingEffortLabel("xhigh"))
        assertEquals("最高", SessionTelemetryModels.thinkingEffortLabel("max"))
        assertEquals("自动", SessionTelemetryModels.thinkingEffortLabel("auto"))

        // Compact top-bar badge normalization across all platforms
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Neon (High)"))
        assertEquals("Gemini 4 Carbon · 中", SessionCapabilities.formatCompactModelBadge("Gemini 4 Carbon (Medium)"))
        assertEquals("Gemini 4 Flash · 极低", SessionCapabilities.formatCompactModelBadge("Gemini 4 Flash (Minimal)"))
        assertEquals("Gemini 4 Pro · 自动", SessionCapabilities.formatCompactModelBadge("Gemini 4 Pro (Auto)"))
        assertEquals("Gemini 2.5 Flash · 关闭", SessionCapabilities.formatCompactModelBadge("Gemini 2.5 Flash (Off)"))
        assertEquals("GPT-5.4 · 极高", SessionCapabilities.formatCompactModelBadge("GPT-5.4 (XHigh)"))
        assertEquals("Claude Opus · 最高", SessionCapabilities.formatCompactModelBadge("Claude Opus (Max)"))
        assertEquals("Gemini 2.5 Pro · 高", SessionCapabilities.formatCompactModelBadge("gemini-2.5-pro · HIGH"))
        assertEquals("Gemini 2.5 Pro · 中", SessionCapabilities.formatCompactModelBadge("gemini-2.5-pro · Med"))
        assertEquals("GPT-6.2-Sol · 高", SessionCapabilities.formatCompactModelBadge("GPT-6.2-Sol · 高"))
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Neon (High) · high"))
        assertEquals("Claude Opus 4.6 (Thinking)", SessionCapabilities.formatCompactModelBadge("Claude Opus 4.6 (Thinking)"))
        assertEquals("Gemini 4 Hydrogen · 极高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Xhigh · 高"))
        assertEquals("Gemini 4 Hydrogen · 极高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Xhigh"))
        assertEquals("Gemini 4 Hydrogen · 中", SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Medium"))
        assertEquals("Gemini 4 Hydrogen · 极低", SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Minimal · 低"))
        assertEquals("Gemini 4 Hydrogen · 极高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Extra High"))
    }

    @Test
    fun mapsAllCodexContextBucketColorsDistinctlyAndStripsEstimatedSuffix() {
        val fallbackAccent = Color(0xFF123456)
        val allCodexKeys = listOf(
            "codex_tool",
            "codex_assistant",
            "codex_user",
            "codex_schema",
            "codex_base",
            "codex_developer",
            "codex_project",
            "codex_skills",
            "codex_environment",
            "codex_subagent",
            "codex_summary",
            "codex_unknown"
        )

        // Every codex_* bucket must have an explicit, distinct non-fallback color
        val codexColors = allCodexKeys.map { key ->
            val col = bucketColor(key, fallbackAccent)
            assertNotEquals("Bucket $key should not fall back to accent", fallbackAccent, col)
            col
        }
        assertEquals("All 12 Codex bucket colors must be distinct", allCodexKeys.size, codexColors.toSet().size)

        // Semantic parity with Antigravity bucket palette
        val semanticPairs = listOf(
            "tool_results" to "codex_tool",
            "assistant_messages" to "codex_assistant",
            "user_messages" to "codex_user",
            "tools_schema" to "codex_schema",
            "system_prompt" to "codex_base",
            "rules" to "codex_project",
            "skills" to "codex_skills",
            "subagent" to "codex_subagent",
            "memory_summary" to "codex_summary",
            "shared_overhead" to "codex_unknown"
        )
        semanticPairs.forEach { (agyKey, codexKey) ->
            assertEquals(
                "Semantic color mismatch between $agyKey and $codexKey",
                bucketColor(agyKey, fallbackAccent),
                bucketColor(codexKey, fallbackAccent)
            )
        }

        // Trailing （推算） suffix stripped cleanly while keeping inner parentheses & Antigravity labels intact
        assertEquals("项目规则（AGENTS.md）", fullBucketLabel("codex_project", "项目规则（AGENTS.md）（推算）"))
        assertEquals("工具返回", fullBucketLabel("codex_tool", "工具返回（推算）"))
        assertEquals("模型回复与工具调用", fullBucketLabel("codex_assistant", "模型回复与工具调用（推算）"))
        assertEquals("未归因上下文", fullBucketLabel("codex_unknown", "未归因上下文"))
        assertEquals("开发者指令", fullBucketLabel("codex_developer", "codex_developer"))
        assertEquals("运行环境与权限", fullBucketLabel("codex_environment", ""))
        assertEquals("工具返回结果", fullBucketLabel("tool_results", "工具结果"))
    }

    @Test
    fun formatsTelemetryTabBadgesReroutedModelsAndStepMetaCleanly() {
        // Tab count badge capping for narrow 360dp segmented headers
        assertEquals("", SessionTelemetryModels.formatTabCountBadge(null))
        assertEquals("", SessionTelemetryModels.formatTabCountBadge(0))
        assertEquals("1", SessionTelemetryModels.formatTabCountBadge(1))
        assertEquals("28", SessionTelemetryModels.formatTabCountBadge(28))
        assertEquals("999", SessionTelemetryModels.formatTabCountBadge(999))
        assertEquals("999+", SessionTelemetryModels.formatTabCountBadge(1000))
        assertEquals("999+", SessionTelemetryModels.formatTabCountBadge(9993))

        // Top routing badge humanizes raw model slugs
        assertEquals("实际路由 · Gemini 4 Neon", SessionTelemetryModels.formatReroutedModelBadge("gemini-4-neon"))
        assertEquals("实际路由 · GPT-6.2 Astra", SessionTelemetryModels.formatReroutedModelBadge("gpt-6.2-astra"))
        assertEquals("实际路由 · Claude Opus 4.6", SessionTelemetryModels.formatReroutedModelBadge("claude-opus-4-6"))
        assertEquals("", SessionTelemetryModels.formatReroutedModelBadge("   "))
        assertEquals("", SessionTelemetryModels.formatReroutedModelBadge(null))

        // Model display names & redundant placeholder-response suppression
        assertEquals("Gemini 4 Neon · 高", SessionTelemetryModels.formatModelDisplayName("Gemini 4 Neon (High)", "MODEL_PLACEHOLDER_M532"))
        assertEquals("GPT-6.2 Sol", SessionTelemetryModels.formatModelDisplayName("", "gpt-6.2-sol"))
        assertNull(
            SessionTelemetryModels.resolveReroutedResponseLabel(
                displayName = "Gemini 4 Neon · 高",
                modelId = "MODEL_PLACEHOLDER_M532",
                responseModel = "gemini-4-neon"
            )
        )
        assertEquals(
            "Gemini 4 Flash",
            SessionTelemetryModels.resolveReroutedResponseLabel(
                displayName = "Gemini 4 Pro · 高",
                modelId = "gemini-4-pro",
                responseModel = "gemini-4-flash"
            )
        )
        // ISS-210: Same model with trailing English effort suffix must NOT report a false reroute
        assertEquals("Claude Opus 5.5 · 高", SessionCapabilities.formatCompactModelBadge("Claude Opus 5.5 High"))
        assertNull(
            SessionTelemetryModels.resolveReroutedResponseLabel(
                displayName = "Claude Opus 5.5 · 高",
                modelId = "claude-opus-5-5",
                responseModel = "Claude Opus 5.5 High"
            )
        )
        assertNull(
            SessionTelemetryModels.resolveReroutedResponseLabel(
                displayName = "Claude Opus 5.5 · 高",
                modelId = "MODEL_PLACEHOLDER_M55",
                responseModel = "claude-opus-5-5-high"
            )
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionTelemetryModels.resolveReroutedResponseLabel(
                displayName = "Gemini 4 Neon · 高",
                modelId = "gemini-4-neon",
                responseModel = "Gemini 4 Hydrogen Tiered Xhigh"
            )
        )
        val sameModelCtx = WorkbenchModels.SessionContextSnapshot(
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "antigravity",
            observedAt = "2026-11-30T07:00:00Z",
            modelLabel = "Claude Opus 5.5 (High)",
            requestedModelId = "MODEL_PLACEHOLDER_M55",
            actualModelId = "Claude Opus 5.5 High"
        )
        assertEquals("", SessionTelemetryModels.resolveContextReroutedBadge(sameModelCtx))
        val genuineRerouteCtx = sameModelCtx.copy(
            modelLabel = "Gemini 4 Neon (High)",
            requestedModelId = "gemini-4-neon",
            actualModelId = "Gemini 4 Hydrogen Tiered Xhigh"
        )
        assertEquals("实际路由 · Gemini 4 Hydrogen · 极高", SessionTelemetryModels.resolveContextReroutedBadge(genuineRerouteCtx))

        // Expanded step metadata avoids raw slugs and duplicate thinking suffix
        val sameModelStep = SessionTelemetryModels.TelemetryStepItem(
            stepId = "s-1",
            stepIndex = 9993,
            createdAt = "2026-11-28T05:19:00Z",
            agentId = "main",
            agentLabel = "主代理",
            agentKind = "main",
            purpose = "chat",
            modelId = "MODEL_PLACEHOLDER_M532",
            modelLabel = "Gemini 4 Neon (High)",
            responseModel = "gemini-4-neon",
            thinkingEffort = "high",
            status = "done",
            promptTokens = 1000L,
            outputTokens = 200L
        )
        assertEquals("Gemini 4 Neon · 高", SessionTelemetryModels.formatStepModelMeta(sameModelStep))

        val reroutedSubagentStep = sameModelStep.copy(
            stepId = "s-2",
            agentId = "sub-1",
            agentLabel = "界面审查员",
            agentKind = "subagent",
            modelId = "gemini-4-pro",
            modelLabel = "gemini-4-pro",
            responseModel = "gemini-4-flash",
            thinkingEffort = "medium"
        )
        assertEquals(
            "Gemini 4 Pro · 中 → Gemini 4 Flash · 界面审查员",
            SessionTelemetryModels.formatStepModelMeta(reroutedSubagentStep)
        )

        // Step purpose & status micro-tags
        assertEquals("压缩", SessionTelemetryModels.stepPurposeBadgeLabel("compaction"))
        assertEquals("后台", SessionTelemetryModels.stepPurposeBadgeLabel("background"))
        assertEquals("", SessionTelemetryModels.stepPurposeBadgeLabel("chat"))
        assertEquals("失败", SessionTelemetryModels.stepStatusBadgeLabel("error"))
        assertEquals("已取消", SessionTelemetryModels.stepStatusBadgeLabel("canceled"))
        assertEquals("已中断", SessionTelemetryModels.stepStatusBadgeLabel("interrupted"))
        assertEquals("进行中", SessionTelemetryModels.stepStatusBadgeLabel("running"))
        assertEquals("", SessionTelemetryModels.stepStatusBadgeLabel("done"))
    }

    @Test
    fun parsesRangeSummariesPreservesAcrossMergesAndFormatsCumulativeDuration() {
        val raw = mapOf<String, Any?>(
            "schemaVersion" to 2,
            "sessionId" to "antigravity:range-test",
            "platform" to "antigravity",
            "status" to "available",
            "source" to "antigravity.usage_monitor",
            "observedAt" to "2026-11-29T02:00:00Z",
            "telemetryRevision" to "rev-range-1",
            "agentScope" to "all",
            "rangeSummaries" to mapOf(
                "today" to mapOf("callCount" to 0),
                "week" to mapOf(
                    "callCount" to 12,
                    "avgCacheHitPct" to 0.0,
                    "totalDurationMs" to 0L,
                    "totalCachedInputTokens" to 0L,
                    "totalUncachedInputTokens" to 0L,
                    "totalInputTokens" to 0L,
                    "totalOutputTokens" to 0L
                ),
                "all" to mapOf(
                    "callCount" to 1842,
                    "avgCacheHitPct" to 96.4,
                    "totalDurationMs" to 41_040_000L,
                    "totalCachedInputTokens" to 61_814_600L,
                    "totalUncachedInputTokens" to 2_308_400L,
                    "totalInputTokens" to 64_123_000L,
                    "totalOutputTokens" to 1_120_000L
                )
            )
        )
        val parsed = SessionTelemetryModels.parseSessionTelemetryMap(raw)
        val summaries = parsed.rangeSummaries
        assertNotNull(summaries)
        assertEquals(0, summaries!!.today.callCount)
        assertNull(summaries.today.avgCacheHitPct)
        assertNull(summaries.today.totalInputTokens)
        assertEquals(12, summaries.week.callCount)
        assertEquals(0.0, summaries.week.avgCacheHitPct!!, 0.001)
        assertEquals(0L, summaries.week.totalDurationMs)
        assertEquals(0L, summaries.week.totalCachedInputTokens)
        assertEquals(0L, summaries.week.totalUncachedInputTokens)
        assertEquals(0L, summaries.week.totalInputTokens)
        assertEquals(0L, summaries.week.totalOutputTokens)
        assertEquals(1842, summaries.all.callCount)
        assertEquals(96.4, summaries.all.avgCacheHitPct!!, 0.001)
        assertEquals(41_040_000L, summaries.all.totalDurationMs)
        assertEquals(61_814_600L, summaries.all.totalCachedInputTokens)
        assertEquals(2_308_400L, summaries.all.totalUncachedInputTokens)
        assertEquals(64_123_000L, summaries.all.totalInputTokens)
        assertEquals(1_120_000L, summaries.all.totalOutputTokens)
        assertEquals(
            summaries.all.totalInputTokens,
            summaries.all.totalCachedInputTokens!! + summaries.all.totalUncachedInputTokens!!
        )

        // Parser enforces cached + uncached == totalInput when deriving or clamping
        val derived = SessionTelemetryModels.parseRangeSummaryMap(
            mapOf("callCount" to 3, "totalInputTokens" to 1000L, "totalCachedInputTokens" to 750L, "totalOutputTokens" to 120L)
        )!!
        assertEquals(750L, derived.totalCachedInputTokens)
        assertEquals(250L, derived.totalUncachedInputTokens)
        assertEquals(1000L, derived.totalInputTokens)

        val clamped = SessionTelemetryModels.parseRangeSummaryMap(
            mapOf("callCount" to 1, "totalInputTokens" to 100L, "totalCachedInputTokens" to 150L)
        )!!
        assertEquals(100L, clamped.totalCachedInputTokens)
        assertEquals(0L, clamped.totalUncachedInputTokens)
        assertEquals(100L, clamped.totalInputTokens)

        // Incremental head without rangeSummaries retains existing authoritative summaries
        val partialIncoming = parsed.copy(telemetryRevision = "rev-range-2", rangeSummaries = null)
        val merged = SessionTelemetryModels.mergeNewerTelemetryHead(parsed, partialIncoming)
        assertEquals(summaries, merged.rangeSummaries)

        // Cumulative duration formatting
        assertEquals("", SessionTelemetryModels.formatSummaryDuration(null))
        assertEquals("450ms", SessionTelemetryModels.formatSummaryDuration(450L))
        assertEquals("42.5s", SessionTelemetryModels.formatSummaryDuration(42_500L))
        assertEquals("18m20s", SessionTelemetryModels.formatSummaryDuration(1_100_000L))
        assertEquals("5m", SessionTelemetryModels.formatSummaryDuration(300_000L))
        assertEquals("3h53m", SessionTelemetryModels.formatSummaryDuration(13_988_000L))
        assertEquals("11h24m", SessionTelemetryModels.formatSummaryDuration(41_040_000L))
    }
}
