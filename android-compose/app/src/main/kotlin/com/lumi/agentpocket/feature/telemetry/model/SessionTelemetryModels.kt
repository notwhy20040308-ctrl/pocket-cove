package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import kotlinx.serialization.Serializable
import org.json.JSONObject

/**
 * Session-level detailed telemetry domain models and facade delegating formatting,
 * Map/JSON parsing, pagination merging, and fixture builders to cohesive sibling files.
 * Aligned with docs/designs/session-telemetry-panel-spec-20261125.md
 */
object SessionTelemetryModels {

    enum class MetricTier {
        MUTED, GOOD, INFO, WARN, DANGER
    }

    @Serializable
    data class TelemetryCalls(
        val total: Int,
        val main: Int,
        val subagent: Int? = null,
        val compaction: Int? = null,
        val failedOrRetried: Int? = null
    )

    @Serializable
    data class TelemetryPerformance(
        val tokPerSec: Double? = null,
        val avgTokPerSec: Double? = null,
        val speedBasis: String? = null,       // generation | request_total | turn_single_call
        val speedSamples: Int? = null,
        val ttfbMs: Long? = null,
        val avgTtftMs: Long? = null,
        val ttftBasis: String? = null,        // native | turn_ttft
        val acceptLatencyMs: Long? = null,
        val charsPerSec: Double? = null,
        val totalTokPerSec: Double? = null,
        val generationMs: Long? = null,
        val turnDurationMs: Long? = null
    )

    @Serializable
    data class TelemetryCache(
        val latestPct: Double? = null,
        val sessionPct: Double? = null
    )

    @Serializable
    data class TelemetryTotals(
        val prompt: Long,
        val cached: Long? = null,
        val output: Long,
        val thinking: Long? = null
    )

    @Serializable
    data class TelemetryCost(
        val sessionUsd: Double? = null,
        val latestStepUsd: Double? = null,
        val basis: String,                    // provider | catalog_estimate
        val unpricedCalls: Int? = null,
        val apiEstimate: ApiTokenEstimate? = null
    )

    @Serializable
    data class TelemetryAvailability(
        val buckets: ObservationStatus = ObservationStatus.UNAVAILABLE,
        val steps: ObservationStatus = ObservationStatus.UNAVAILABLE,
        val subagents: ObservationStatus = ObservationStatus.UNSUPPORTED,
        val cost: ObservationStatus = ObservationStatus.UNAVAILABLE
    )

    @Serializable
    data class TelemetryEnvironment(
        val workspace: String? = null,
        val branch: String? = null,
        val worktree: Boolean = false,
        val mode: String? = null,                // default | plan
        val permission: String? = null,          // readonly | workspace | approval | full
        val permissionSource: String? = null,    // owner | rollout | creation | ide_global | gateway_global | unknown
        val permissionEffective: String? = null, // next_turn | last_turn | active_turn | at_creation | unknown
        val permissionScope: String? = null,     // session | platform
        val terminalAutoExecution: String? = null, // off | auto | sandbox | eager
        val artifactReviewMode: String? = null,  // always | auto | turbo
        val personaRevision: Int? = null
    ) {
        fun toCompactChips(english: Boolean = shouldUseEnglishModelLabels()): List<String> =
            SessionTelemetryFormatting.environmentCompactChips(this, english)

        fun toCompactChips(context: Context): List<String> =
            SessionTelemetryFormatting.environmentCompactChips(this, context)
    }

    @Serializable
    data class TelemetryAlert(
        val code: String,
        val label: String,
        val severity: String = "warn"      // warn | danger
    )

    @Serializable
    data class ContextBucketChild(
        val id: String,
        val label: String,
        val tokens: Long
    )

    @Serializable
    data class ContextBucketItem(
        val key: String,
        val label: String,
        val tokens: Long,
        val percent: Double,
        val children: List<ContextBucketChild> = emptyList()
    )

    @Serializable
    data class ContextBucketsSection(
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val alignedToTokens: Long? = null,
        val windowTokens: Long? = null,
        val compactionLimitTokens: Long? = null,
        val postCompactionInherited: Boolean = false,
        val items: List<ContextBucketItem> = emptyList()
    )

    @Serializable
    data class TelemetryStepAnomaly(
        val count: Int,
        val primaryKind: String,
        val severity: String,                 // warn | danger
        val totalDelaySec: Double? = null,
        val excerpt: String? = null
    )

    @Serializable
    data class TelemetryStepItem(
        val stepId: String,
        val stepIndex: Int,
        val turnIndex: Int? = null,
        val turnPromptPreview: String? = null,
        val createdAt: String,
        val agentId: String,
        val agentLabel: String,
        val agentKind: String,                // main | subagent | swarm_worker | side_question
        val purpose: String,                  // chat | compaction | background
        val modelId: String,
        val modelLabel: String,
        val responseModel: String? = null,
        val thinkingEffort: String? = null,
        val status: String,                   // done | error | canceled | interrupted | running
        val promptTokens: Long,
        val freshInputTokens: Long? = null,
        val cachedInputTokens: Long? = null,
        val outputTokens: Long,
        val thinkingTokens: Long? = null,
        val cacheHitPct: Double? = null,
        val durationMs: Long? = null,
        val ttftMs: Long? = null,
        val tokPerSec: Double? = null,
        val speedBasis: String? = null,
        val speedEligible: Boolean = false,
        val speedReason: String? = null,
        val costUsd: Double? = null,
        val costBasis: String? = null,
        val hasToolCalls: Boolean = false,
        val anomaly: TelemetryStepAnomaly? = null,
        val isSubagent: Boolean = isTelemetryChildKind(agentKind),
        val subagentRole: String? = null,
        val generationMs: Long? = null,
        val totalTokPerSec: Double? = null,
        val turnDurationMs: Long? = null,
        val turnTtftMs: Long? = null
    ) {
        val subagentBadge: String?
            get() = subagentBadge(shouldUseEnglishModelLabels())

        fun subagentBadge(english: Boolean): String? =
            SessionTelemetryFormatting.stepSubagentBadge(this, english)

        fun subagentBadge(context: Context): String? =
            SessionTelemetryFormatting.stepSubagentBadge(this, context)
    }

    @Serializable
    data class TelemetryStepsPage(
        val status: ObservationStatus,
        val totalCount: Int,
        val returnedCount: Int,
        val hasMore: Boolean,
        val nextBeforeStep: String? = null,
        val items: List<TelemetryStepItem> = emptyList(),
        // A cursor after the last cached step of each disconnected newer segment.
        val gaps: Map<String, String> = emptyMap()
    ) {
        val loadCursor: String? get() = gaps.values.firstOrNull() ?: nextBeforeStep.takeIf { hasMore }
    }

    @Serializable
    data class TelemetryAgentSummary(
        val agentId: String,
        val agentKind: String,
        val shortLabel: String,
        val role: String? = null,
        val status: String,
        val callCount: Int,
        val promptTokens: Long,
        val outputTokens: Long,
        val avgTokPerSec: Double? = null,
        val costUsd: Double? = null,
        val lastActiveAt: String? = null
    )

    @Serializable
    data class TelemetryModelSummary(
        val modelId: String,
        val modelLabel: String,
        val responseModel: String? = null,
        val callCount: Int,
        val promptTokens: Long,
        val cachedInputTokens: Long? = null,
        val outputTokens: Long,
        val avgTokPerSec: Double? = null,
        val costUsd: Double? = null
    )

    @Serializable
    data class TelemetryRangeSummary(
        val callCount: Int,
        val avgCacheHitPct: Double? = null,
        val totalDurationMs: Long? = null,
        val totalOutputTokens: Long? = null,
        val totalCachedInputTokens: Long? = null,
        val totalUncachedInputTokens: Long? = null,
        val totalInputTokens: Long? = null
    )

    @Serializable
    data class TelemetryRangeSummaries(
        val today: TelemetryRangeSummary = TelemetryRangeSummary(0),
        val week: TelemetryRangeSummary = TelemetryRangeSummary(0),
        val all: TelemetryRangeSummary = TelemetryRangeSummary(0)
    )

    @Serializable
    data class SessionTelemetrySnapshot(
        val schemaVersion: Int = 2,
        val sessionId: String,
        val platform: String,
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val telemetryRevision: String,
        val agentScope: String = "all",
        val inputBasis: String = "unknown",
        val indexing: Boolean = false,
        val overview: SessionContextSnapshot? = null,
        val buckets: ContextBucketsSection? = null,
        val stepsPage: TelemetryStepsPage? = null,
        val rangeSummaries: TelemetryRangeSummaries? = null,
        val agents: List<TelemetryAgentSummary> = emptyList(),
        val models: List<TelemetryModelSummary> = emptyList(),
        val environment: TelemetryEnvironment? = null,
        val alerts: List<TelemetryAlert> = emptyList(),
        val isFixture: Boolean = false
    )

    data class DisplayRate(val value: Double, val label: String)

    // ---- Formatting & Tier Classifier Delegates ----

    fun classifySpeedTier(tokPerSec: Double?): MetricTier =
        SessionTelemetryFormatting.classifySpeedTier(tokPerSec)

    fun classifyCacheTier(hitPct: Double?): MetricTier =
        SessionTelemetryFormatting.classifyCacheTier(hitPct)

    fun classifyTtftTier(ttftMs: Long?): MetricTier =
        SessionTelemetryFormatting.classifyTtftTier(ttftMs)

    fun classifyStepCostTier(costUsd: Double?): MetricTier =
        SessionTelemetryFormatting.classifyStepCostTier(costUsd)

    fun formatCostUsd(costUsd: Double?): String =
        SessionTelemetryFormatting.formatCostUsd(costUsd)

    fun formatDurationMs(ms: Long?): String =
        SessionTelemetryFormatting.formatDurationMs(ms)

    fun formatSummaryDuration(ms: Long?): String =
        SessionTelemetryFormatting.formatSummaryDuration(ms)

    fun formatSpeedTps(tps: Double?): String =
        SessionTelemetryFormatting.formatSpeedTps(tps)

    fun displayRate(
        tokPerSec: Double?,
        totalTokPerSec: Double?,
        basis: String?,
        english: Boolean = shouldUseEnglishModelLabels()
    ): DisplayRate? = SessionTelemetryFormatting.displayRate(tokPerSec, totalTokPerSec, basis, english)

    fun displayRate(context: Context, tokPerSec: Double?, totalTokPerSec: Double?, basis: String?): DisplayRate? =
        SessionTelemetryFormatting.displayRate(context, tokPerSec, totalTokPerSec, basis)

    fun speedBasisLabel(basis: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.speedBasisLabel(basis, english)

    fun speedBasisLabel(context: Context, basis: String?): String =
        SessionTelemetryFormatting.speedBasisLabel(context, basis)

    fun costBasisLabel(basis: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.costBasisLabel(basis, english)

    fun costBasisLabel(context: Context, basis: String?): String =
        SessionTelemetryFormatting.costBasisLabel(context, basis)

    fun speedReasonLabel(reason: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.speedReasonLabel(reason, english)

    fun speedReasonLabel(context: Context, reason: String?): String =
        SessionTelemetryFormatting.speedReasonLabel(context, reason)

    internal fun canonicalThinkingEffort(effort: String?): String =
        SessionTelemetryFormatting.canonicalThinkingEffort(effort)

    fun thinkingEffortLabel(effort: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.thinkingEffortLabel(effort, english)

    fun thinkingEffortLabel(context: Context, effort: String?): String =
        SessionTelemetryFormatting.thinkingEffortLabel(context, effort)

    fun formatTabCountBadge(count: Int?): String =
        SessionTelemetryFormatting.formatTabCountBadge(count)

    fun formatReroutedModelBadge(actualModelId: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.formatReroutedModelBadge(actualModelId, english)

    fun formatReroutedModelBadge(context: Context, actualModelId: String?): String =
        SessionTelemetryFormatting.formatReroutedModelBadge(context, actualModelId)

    fun formatModelDisplayName(modelLabel: String?, modelId: String?): String =
        SessionTelemetryFormatting.formatModelDisplayName(modelLabel, modelId)

    fun resolveReroutedResponseLabel(displayName: String, modelId: String?, responseModel: String?): String? =
        SessionTelemetryFormatting.resolveReroutedResponseLabel(displayName, modelId, responseModel)

    fun resolveContextReroutedBadge(ctx: SessionContextSnapshot?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.resolveContextReroutedBadge(ctx, english)

    fun resolveContextReroutedBadge(context: Context, ctx: SessionContextSnapshot?): String =
        SessionTelemetryFormatting.resolveContextReroutedBadge(context, ctx)

    fun formatStepModelMeta(step: TelemetryStepItem, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.formatStepModelMeta(step, english)

    fun stepPurposeBadgeLabel(purpose: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.stepPurposeBadgeLabel(purpose, english)

    fun stepPurposeBadgeLabel(context: Context, purpose: String?): String =
        SessionTelemetryFormatting.stepPurposeBadgeLabel(context, purpose)

    fun stepStatusBadgeLabel(status: String?, english: Boolean = shouldUseEnglishModelLabels()): String =
        SessionTelemetryFormatting.stepStatusBadgeLabel(status, english)

    fun stepStatusBadgeLabel(context: Context, status: String?): String =
        SessionTelemetryFormatting.stepStatusBadgeLabel(context, status)

    // ---- Parser Delegates ----

    fun parseCallsMap(map: Map<String, Any?>?): TelemetryCalls? = SessionTelemetryParsers.parseCallsMap(map)
    fun parsePerformanceMap(map: Map<String, Any?>?): TelemetryPerformance? = SessionTelemetryParsers.parsePerformanceMap(map)
    fun parseCacheMap(map: Map<String, Any?>?): TelemetryCache? = SessionTelemetryParsers.parseCacheMap(map)
    fun parseTotalsMap(map: Map<String, Any?>?): TelemetryTotals? = SessionTelemetryParsers.parseTotalsMap(map)
    fun parseCostMap(map: Map<String, Any?>?): TelemetryCost? = SessionTelemetryParsers.parseCostMap(map)
    fun parseAvailabilityMap(map: Map<String, Any?>?): TelemetryAvailability? = SessionTelemetryParsers.parseAvailabilityMap(map)
    fun parseEnvironmentMap(map: Map<String, Any?>?): TelemetryEnvironment? = SessionTelemetryParsers.parseEnvironmentMap(map)

    fun parseAlertsList(list: List<Any?>?, english: Boolean = shouldUseEnglishModelLabels()): List<TelemetryAlert> =
        SessionTelemetryParsers.parseAlertsList(list, english)

    fun parseRangeSummaryMap(map: Map<String, Any?>?): TelemetryRangeSummary? = SessionTelemetryParsers.parseRangeSummaryMap(map)
    fun parseRangeSummariesMap(map: Map<String, Any?>?): TelemetryRangeSummaries? = SessionTelemetryParsers.parseRangeSummariesMap(map)
    fun parseSessionTelemetry(json: JSONObject): SessionTelemetrySnapshot = SessionTelemetryParsers.parseSessionTelemetry(json)
    fun parseSessionTelemetryMap(json: Map<String, Any?>): SessionTelemetrySnapshot = SessionTelemetryParsers.parseSessionTelemetryMap(json)

    // ---- Pagination Merger & Fixture Delegates ----

    fun mergeNewerTelemetryHead(
        existing: SessionTelemetrySnapshot?,
        incoming: SessionTelemetrySnapshot
    ): SessionTelemetrySnapshot = SessionTelemetryFixtures.mergeNewerTelemetryHead(existing, incoming)

    fun mergeOlderSteps(
        existing: SessionTelemetrySnapshot?,
        incomingPage: TelemetryStepsPage
    ): SessionTelemetrySnapshot? = SessionTelemetryFixtures.mergeOlderSteps(existing, incomingPage)

    fun fixtureTelemetry(
        scenario: WorkbenchModels.FixtureScenario,
        sessionId: String,
        platform: String,
        currentModelId: String? = null
    ): SessionTelemetrySnapshot = SessionTelemetryFixtures.fixtureTelemetry(scenario, sessionId, platform, currentModelId)
}
