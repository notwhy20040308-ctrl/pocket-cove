package com.lumi.agentpocket

import com.lumi.agentpocket.SessionTelemetryModels.ContextBucketItem
import com.lumi.agentpocket.SessionTelemetryModels.ContextBucketsSection
import com.lumi.agentpocket.SessionTelemetryModels.SessionTelemetrySnapshot
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummaries
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummary
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepItem
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepsPage
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus

internal object SessionTelemetryFixtures {

    fun mergeNewerTelemetryHead(
        existing: SessionTelemetrySnapshot?,
        incoming: SessionTelemetrySnapshot
    ): SessionTelemetrySnapshot {
        val matching = existing?.takeIf { it.sessionId == incoming.sessionId && it.agentScope == incoming.agentScope }
        val old = matching?.stepsPage
        val summaries = incoming.rangeSummaries ?: matching?.rangeSummaries
        val head = incoming.stepsPage ?: return incoming.copy(stepsPage = old, rangeSummaries = summaries)
        return incoming.copy(stepsPage = stitchPage(emptyList(), head, old), rangeSummaries = summaries)
    }

    /** Prefix is already contiguous. Insert one network page before the cached suffix. */
    private fun stitchPage(
        prefix: List<TelemetryStepItem>,
        fresh: TelemetryStepsPage,
        suffix: TelemetryStepsPage?
    ): TelemetryStepsPage {
        val old = suffix?.items.orEmpty()
        val rows = (prefix + fresh.items + old).distinctBy { it.stepId }
        if (old.isEmpty() || suffix == null) {
            return fresh.copy(items = rows, returnedCount = rows.size)
        }
        val fetched = fresh.items.mapTo(hashSetOf()) { it.stepId }
        val last = fresh.items.lastOrNull()?.stepId
        val deepestMatch = old.indexOfLast { it.stepId in fetched }
        val endsInCache = last != null && old.any { it.stepId == last }
        val crossedBoundary = deepestMatch >= 0 && old[deepestMatch].stepId in suffix.gaps
        val endsInHole = deepestMatch < 0 || (!endsInCache && crossedBoundary)
        val gaps = buildMap {
            if (endsInHole && last != null && fresh.hasMore && fresh.nextBeforeStep != null) {
                put(last, fresh.nextBeforeStep)
            }
            // A page ending on a cached boundary still needs that boundary's cursor.
            suffix.gaps.filterKeys { it !in fetched || it == last }.forEach { (id, cursor) -> put(id, cursor) }
        }
        val extendedTail = prefix.isNotEmpty() && old.last().stepId in fetched && !endsInCache
        val tail = if (extendedTail) fresh else suffix
        return fresh.copy(
            items = rows,
            returnedCount = rows.size,
            gaps = gaps,
            hasMore = tail.hasMore,
            nextBeforeStep = tail.nextBeforeStep
        )
    }

    fun mergeOlderSteps(
        existing: SessionTelemetrySnapshot?,
        incomingPage: TelemetryStepsPage
    ): SessionTelemetrySnapshot? {
        if (existing == null) return null
        val old = existing.stepsPage ?: return existing.copy(stepsPage = incomingPage)
        val gap = old.gaps.entries.firstOrNull()
        val end = if (gap == null) old.items.size else old.items.indexOfFirst { it.stepId == gap.key } + 1
        val suffix = gap?.let { old.copy(items = old.items.drop(end), gaps = old.gaps - it.key) }
        val merged = stitchPage(old.items.take(end), incomingPage, suffix)
        require(merged.loadCursor == null || merged.loadCursor != old.loadCursor) { "Gateway returned duplicate pagination cursor" }
        return existing.copy(stepsPage = merged)
    }

    fun fixtureTelemetry(
        scenario: WorkbenchModels.FixtureScenario,
        sessionId: String,
        platform: String,
        currentModelId: String? = null
    ): SessionTelemetrySnapshot {
        val obs = PocketModels.nowIsoUtc()
        val overview = WorkbenchFixtures.fixtureContextSnapshot(scenario, currentModelId)
        val isAntigravity = platform.equals("antigravity", ignoreCase = true)
        val buckets = if (platform.equals("codex", ignoreCase = true)) {
            ContextBucketsSection(
                status = ObservationStatus.UNSUPPORTED,
                source = "fixture:codex.rollout",
                observedAt = obs,
                items = emptyList()
            )
        } else {
            ContextBucketsSection(
                status = ObservationStatus.AVAILABLE,
                source = if (isAntigravity) "fixture:antigravity.usage_monitor" else "fixture:session.sqlite",
                observedAt = obs,
                alignedToTokens = 48_640L,
                windowTokens = 128_000L,
                compactionLimitTokens = 128_000L,
                items = listOf(
                    ContextBucketItem("tool_results", "工具结果", 22_400L, 46.1),
                    ContextBucketItem("assistant_messages", "助手历史", 12_100L, 24.9),
                    ContextBucketItem("tools_schema", "工具定义", 6_240L, 12.8),
                    ContextBucketItem("system_prompt", "系统提示词", 4_100L, 8.4),
                    ContextBucketItem("user_messages", "用户输入", 3_800L, 7.8)
                )
            )
        }
        val steps = TelemetryStepsPage(
            status = ObservationStatus.AVAILABLE,
            totalCount = 2,
            returnedCount = 2,
            hasMore = false,
            items = listOf(
                TelemetryStepItem(
                    stepId = "fix-step-2",
                    stepIndex = 12,
                    turnIndex = 4,
                    createdAt = obs,
                    agentId = "main",
                    agentLabel = "主代理",
                    agentKind = "main",
                    purpose = "chat",
                    modelId = currentModelId ?: "gemini-4-neon",
                    modelLabel = "Gemini 4 Neon (High)",
                    responseModel = "gemini-4-neon",
                    thinkingEffort = "high",
                    status = "done",
                    promptTokens = 48_640L,
                    freshInputTokens = 17_440L,
                    cachedInputTokens = 31_200L,
                    outputTokens = 640L,
                    thinkingTokens = 180L,
                    cacheHitPct = 64.1,
                    durationMs = 9_850L,
                    ttftMs = 4_210L,
                    tokPerSec = 65.0,
                    speedBasis = "request_total",
                    speedEligible = true,
                    costUsd = 0.048,
                    costBasis = "catalog_estimate"
                )
            )
        )
        return SessionTelemetrySnapshot(
            sessionId = sessionId,
            platform = platform,
            status = overview.status,
            source = overview.source,
            observedAt = obs,
            telemetryRevision = "fixture-${scenario.key}",
            agentScope = "all",
            inputBasis = if (isAntigravity) "excludes_cache_read" else "includes_cache_read",
            overview = overview,
            buckets = buckets,
            stepsPage = steps,
            rangeSummaries = TelemetryRangeSummaries(
                today = TelemetryRangeSummary(
                    callCount = 1,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                ),
                week = TelemetryRangeSummary(
                    callCount = 1,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                ),
                all = TelemetryRangeSummary(
                    callCount = 2,
                    avgCacheHitPct = 64.1,
                    totalDurationMs = 9_850L,
                    totalOutputTokens = 640L,
                    totalCachedInputTokens = 31_200L,
                    totalUncachedInputTokens = 17_440L,
                    totalInputTokens = 48_640L
                )
            ),
            isFixture = true
        )
    }
}
