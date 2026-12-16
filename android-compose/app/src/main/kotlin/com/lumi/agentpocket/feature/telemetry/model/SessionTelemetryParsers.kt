package com.lumi.agentpocket

import com.lumi.agentpocket.SessionTelemetryModels.ContextBucketChild
import com.lumi.agentpocket.SessionTelemetryModels.ContextBucketItem
import com.lumi.agentpocket.SessionTelemetryModels.ContextBucketsSection
import com.lumi.agentpocket.SessionTelemetryModels.SessionTelemetrySnapshot
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryAgentSummary
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryAlert
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryAvailability
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryCache
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryCalls
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryCost
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryEnvironment
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryModelSummary
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryPerformance
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummaries
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryRangeSummary
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepAnomaly
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepItem
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepsPage
import com.lumi.agentpocket.SessionTelemetryModels.TelemetryTotals
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import org.json.JSONObject
import java.util.Locale

internal fun isTelemetryChildKind(value: String?): Boolean =
    when (value?.trim()?.lowercase(Locale.ROOT)) {
        "subagent", "swarm_worker" -> true
        else -> false
    }

internal object SessionTelemetryParsers {

    // ---- Pure Map & JSON Parsers (JVM unit-testable, preserving numeric 0, omitting missing) ----

    private fun Map<String, Any?>.optDouble(key: String): Double? {
        val raw = this[key] ?: return null
        val d = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return if (d == null || d.isNaN()) null else d
    }

    private fun Map<String, Any?>.rate(key: String): Double? =
        optDouble(key)?.takeIf { it.isFinite() && it >= 0.0 }

    private fun Map<String, Any?>.milliseconds(key: String): Long? = optLong(key)?.takeIf { it >= 0 }

    private fun Map<String, Any?>.optLong(key: String): Long? {
        val raw = this[key] ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
    }

    private fun Map<String, Any?>.optInt(key: String): Int? = optLong(key)?.toInt()

    private fun Map<String, Any?>.optBool(key: String, default: Boolean = false): Boolean {
        val raw = this[key] ?: return default
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            else -> default
        }
    }

    private fun Map<String, Any?>.optStr(key: String): String? {
        val raw = this[key] ?: return null
        val s = raw.toString().trim()
        return s.ifEmpty { null }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optMap(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.optList(key: String): List<Any?>? = this[key] as? List<Any?>

    private val genericActorRoles = setOf("assistant", "user", "system", "developer", "tool", "main", "agent")

    private fun Map<String, Any?>.roleText(key: String): String? =
        (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

    fun parseCallsMap(map: Map<String, Any?>?): TelemetryCalls? {
        if (map == null) return null
        val total = map.optInt("total") ?: return null
        val main = map.optInt("main") ?: total
        return TelemetryCalls(
            total = total,
            main = main,
            subagent = map.optInt("subagent"),
            compaction = map.optInt("compaction"),
            failedOrRetried = map.optInt("failedOrRetried")
        )
    }

    fun parsePerformanceMap(map: Map<String, Any?>?): TelemetryPerformance? {
        if (map == null) return null
        val perf = TelemetryPerformance(
            tokPerSec = map.rate("tokPerSec") ?: map.rate("latestTokPerSec"),
            avgTokPerSec = map.rate("avgTokPerSec"),
            totalTokPerSec = map.rate("totalTokPerSec"),
            turnDurationMs = map.milliseconds("turnDurationMs") ?: map.milliseconds("durationMs"),
            generationMs = map.milliseconds("generationMs"),
            speedBasis = map.optStr("speedBasis"),
            speedSamples = map.optInt("speedSamples") ?: map.optInt("speedSampleCount"),
            ttfbMs = map.milliseconds("ttftMs") ?: map.milliseconds("ttfbMs")
                ?: map.milliseconds("latestTtftMs") ?: map.milliseconds("turnTtftMs"),
            avgTtftMs = map.milliseconds("avgTtftMs"),
            ttftBasis = map.optStr("ttftBasis"),
            acceptLatencyMs = map.optLong("acceptLatencyMs"),
            charsPerSec = map.optDouble("charsPerSec")
        )
        return if (perf.tokPerSec != null || perf.avgTokPerSec != null || perf.ttfbMs != null ||
            perf.avgTtftMs != null || perf.acceptLatencyMs != null || perf.charsPerSec != null ||
            perf.totalTokPerSec != null || perf.turnDurationMs != null || perf.generationMs != null || perf.speedBasis != null
        ) perf else null
    }

    fun parseCacheMap(map: Map<String, Any?>?): TelemetryCache? {
        if (map == null) return null
        val latest = map.optDouble("latestPct") ?: map.optDouble("latestHitPct")
        val session = map.optDouble("sessionPct") ?: map.optDouble("sessionHitPct")
        return if (latest != null || session != null) TelemetryCache(latest, session) else null
    }

    fun parseTotalsMap(map: Map<String, Any?>?): TelemetryTotals? {
        if (map == null) return null
        val prompt = map.optLong("prompt") ?: map.optLong("promptTokens") ?: return null
        val output = map.optLong("output") ?: map.optLong("outputTokens") ?: 0L
        return TelemetryTotals(
            prompt = prompt,
            cached = map.optLong("cached") ?: map.optLong("cachedInputTokens"),
            output = output,
            thinking = map.optLong("thinking") ?: map.optLong("thinkingTokens")
        )
    }

    fun parseCostMap(map: Map<String, Any?>?): TelemetryCost? {
        if (map == null) return null
        val sessionUsd = map.optDouble("sessionUsd")
        val latestUsd = map.optDouble("latestStepUsd")
        val unpriced = map.optInt("unpricedCalls")
        val estimate = ApiTokenEstimate.parse(map.optMap("apiEstimate")?.let { org.json.JSONObject(it) })
        if (sessionUsd == null && latestUsd == null && unpriced == null && estimate == null) return null
        return TelemetryCost(
            sessionUsd = sessionUsd,
            latestStepUsd = latestUsd,
            basis = map.optStr("basis") ?: "catalog_estimate",
            unpricedCalls = unpriced,
            apiEstimate = estimate
        )
    }

    fun parseAvailabilityMap(map: Map<String, Any?>?): TelemetryAvailability? {
        if (map == null) return null
        return TelemetryAvailability(
            buckets = ObservationStatus.parse(map.optStr("buckets")),
            steps = ObservationStatus.parse(map.optStr("steps")),
            subagents = ObservationStatus.parse(map.optStr("subagents") ?: "unsupported"),
            cost = ObservationStatus.parse(map.optStr("cost"))
        )
    }

    fun parseEnvironmentMap(map: Map<String, Any?>?): TelemetryEnvironment? {
        if (map == null) return null
        val env = TelemetryEnvironment(
            workspace = map.optStr("workspace"),
            branch = map.optStr("branch"),
            worktree = map.optBool("worktree", false),
            mode = map.optStr("mode"),
            permission = map.optStr("permission"),
            permissionSource = map.optStr("permissionSource"),
            permissionEffective = map.optStr("permissionEffective"),
            permissionScope = map.optStr("permissionScope"),
            terminalAutoExecution = map.optStr("terminalAutoExecution"),
            artifactReviewMode = map.optStr("artifactReviewMode"),
            personaRevision = map.optInt("personaRevision")
        )
        return if (env.workspace != null || env.branch != null || env.worktree ||
            env.mode != null || env.permission != null || env.permissionSource != null ||
            env.permissionEffective != null || env.permissionScope != null ||
            env.terminalAutoExecution != null || env.artifactReviewMode != null ||
            env.personaRevision != null
        ) env else null
    }

    @Suppress("UNCHECKED_CAST")
    fun parseAlertsList(
        list: List<Any?>?,
        english: Boolean
    ): List<TelemetryAlert> {
        if (list.isNullOrEmpty()) return emptyList()
        return list.mapNotNull { entry ->
            val am = entry as? Map<String, Any?> ?: return@mapNotNull null
            val code = am.optStr("code") ?: return@mapNotNull null
            val defaultLabel = when (code) {
                "cache_drop" -> if (english) "Cache drop" else "缓存跌落"
                "near_compaction" -> if (english) "Near compaction" else "逼近压缩"
                "model_rerouted" -> if (english) "Model rerouted" else "模型改路由"
                "turn_aborted" -> if (english) "Turn aborted" else "轮次中断"
                else -> code
            }
            TelemetryAlert(
                code = code,
                label = am.optStr("label") ?: defaultLabel,
                severity = am.optStr("severity") ?: if (code == "turn_aborted") "danger" else "warn"
            )
        }.take(3)
    }

    fun parseRangeSummaryMap(map: Map<String, Any?>?): TelemetryRangeSummary? {
        if (map == null) return null
        val callCount = map.optInt("callCount")?.takeIf { it >= 0 } ?: return null
        val rawInput = map.optLong("totalInputTokens")?.takeIf { it >= 0L }
        val rawCached = map.optLong("totalCachedInputTokens")?.takeIf { it >= 0L }
        val rawUncached = map.optLong("totalUncachedInputTokens")?.takeIf { it >= 0L }
        val resolvedInput = rawInput ?: if (rawCached != null && rawUncached != null) rawCached + rawUncached else null
        val resolvedCached: Long?
        val resolvedUncached: Long?
        when {
            resolvedInput != null && rawCached != null -> {
                val clamped = rawCached.coerceAtMost(resolvedInput)
                resolvedCached = clamped
                resolvedUncached = resolvedInput - clamped
            }
            resolvedInput != null && rawUncached != null -> {
                val clamped = rawUncached.coerceAtMost(resolvedInput)
                resolvedUncached = clamped
                resolvedCached = resolvedInput - clamped
            }
            else -> {
                resolvedCached = null
                resolvedUncached = null
            }
        }
        return TelemetryRangeSummary(
            callCount = callCount,
            avgCacheHitPct = map.optDouble("avgCacheHitPct")?.takeIf { it in 0.0..100.0 },
            totalDurationMs = map.milliseconds("totalDurationMs"),
            totalOutputTokens = map.optLong("totalOutputTokens")?.takeIf { it >= 0L },
            totalCachedInputTokens = resolvedCached,
            totalUncachedInputTokens = resolvedUncached,
            totalInputTokens = resolvedInput
        )
    }

    fun parseRangeSummariesMap(map: Map<String, Any?>?): TelemetryRangeSummaries? {
        if (map == null) return null
        val today = parseRangeSummaryMap(map.optMap("today"))
        val week = parseRangeSummaryMap(map.optMap("week"))
        val all = parseRangeSummaryMap(map.optMap("all"))
        if (today == null && week == null && all == null) return null
        return TelemetryRangeSummaries(
            today = today ?: TelemetryRangeSummary(0),
            week = week ?: TelemetryRangeSummary(0),
            all = all ?: TelemetryRangeSummary(0)
        )
    }

    fun parseSessionTelemetry(json: JSONObject): SessionTelemetrySnapshot =
        parseSessionTelemetryMap(WorkbenchModelParsers.jsonObjectToMap(json))

    @Suppress("UNCHECKED_CAST")
    fun parseSessionTelemetryMap(json: Map<String, Any?>): SessionTelemetrySnapshot {
        val overviewMap = json.optMap("overview")
        val overview = overviewMap?.let { WorkbenchModelParsers.parseSessionContextMap(it) }

        val bucketsMap = json.optMap("buckets")
        val buckets = bucketsMap?.let { bm ->
            val items = bm.optList("items").orEmpty().mapNotNull { entry ->
                val item = entry as? Map<String, Any?> ?: return@mapNotNull null
                val key = item.optStr("key") ?: return@mapNotNull null
                val tokens = item.optLong("tokens") ?: return@mapNotNull null
                val children = item.optList("children").orEmpty().mapNotNull { cEntry ->
                    val cm = cEntry as? Map<String, Any?> ?: return@mapNotNull null
                    val cid = cm.optStr("id") ?: return@mapNotNull null
                    val ctok = cm.optLong("tokens") ?: return@mapNotNull null
                    ContextBucketChild(cid, cm.optStr("label") ?: cid, ctok)
                }
                ContextBucketItem(
                    key = key,
                    label = item.optStr("label") ?: key,
                    tokens = tokens,
                    percent = item.optDouble("percent") ?: 0.0,
                    children = children
                )
            }
            ContextBucketsSection(
                status = ObservationStatus.parse(bm.optStr("status")),
                source = bm.optStr("source") ?: json.optStr("source") ?: "gateway",
                observedAt = bm.optStr("observedAt") ?: json.optStr("observedAt").orEmpty(),
                alignedToTokens = bm.optLong("alignedToTokens"),
                windowTokens = bm.optLong("windowTokens"),
                compactionLimitTokens = bm.optLong("compactionLimitTokens"),
                postCompactionInherited = bm.optBool("postCompactionInherited", false),
                items = items
            )
        }

        val stepsMap = json.optMap("stepsPage")
        val stepsPage = stepsMap?.let { sm ->
            val items = sm.optList("items").orEmpty().mapNotNull { entry ->
                val item = entry as? Map<String, Any?> ?: return@mapNotNull null
                val stepId = item.optStr("stepId") ?: return@mapNotNull null
                val anomalyMap = item.optMap("anomaly")
                val anomaly = anomalyMap?.let { am ->
                    val cnt = am.optInt("count") ?: 0
                    if (cnt > 0) {
                        TelemetryStepAnomaly(
                            count = cnt,
                            primaryKind = am.optStr("primaryKind") ?: "error",
                            severity = am.optStr("severity") ?: "warn",
                            totalDelaySec = am.optDouble("totalDelaySec"),
                            excerpt = am.optStr("excerpt")
                        )
                    } else null
                }
                val sourceText = item.roleText("source")
                val source = item.optMap("source") ?: sourceText?.takeIf { it.startsWith("{") }?.let {
                    runCatching { WorkbenchModelParsers.jsonObjectToMap(JSONObject(it)) }.getOrNull()
                }
                val child = item.optMap("subagent") ?: source?.optMap("subagent")
                val role = item.roleText("subagentRole") ?: child?.roleText("role")
                    ?: child?.optMap("thread_spawn")?.roleText("agent_role")
                    ?: item.optMap("subagentMeta")?.roleText("role")
                val actorRole = item.roleText("actorRole")
                val kind = item.optStr("agentKind")
                val legacyChild = isTelemetryChildKind(kind) || isTelemetryChildKind(sourceText) ||
                    isTelemetryChildKind(actorRole) || item.optBool("subagent") ||
                    !child.isNullOrEmpty() || role != null
                val isSubagent = item.optBool("isSubagent", legacyChild)
                TelemetryStepItem(
                    stepId = stepId,
                    stepIndex = item.optInt("stepIndex") ?: 0,
                    turnIndex = item.optInt("turnIndex"),
                    turnPromptPreview = item.optStr("turnPromptPreview"),
                    createdAt = item.optStr("createdAt").orEmpty(),
                    agentId = item.optStr("agentId") ?: "main",
                    agentLabel = item.optStr("agentLabel") ?: if (isSubagent) {
                        if (shouldUseEnglishModelLabels()) "Subagent" else "子代理"
                    } else {
                        if (shouldUseEnglishModelLabels()) "Main" else "主代理"
                    },
                    agentKind = when {
                        !isSubagent && isTelemetryChildKind(kind) -> "main"
                        kind != null -> kind
                        isSubagent -> "subagent"
                        else -> "main"
                    },
                    isSubagent = isSubagent,
                    subagentRole = if (isSubagent) role ?: actorRole?.takeUnless {
                        isTelemetryChildKind(it) || it.lowercase(Locale.ROOT) in genericActorRoles
                    } else null,
                    purpose = item.optStr("purpose") ?: "chat",
                    modelId = item.optStr("modelId").orEmpty(),
                    modelLabel = item.optStr("modelLabel") ?: item.optStr("modelId").orEmpty(),
                    responseModel = item.optStr("responseModel"),
                    thinkingEffort = item.optStr("thinkingEffort"),
                    status = item.optStr("status") ?: "done",
                    promptTokens = item.optLong("promptTokens") ?: 0L,
                    freshInputTokens = item.optLong("freshInputTokens"),
                    cachedInputTokens = item.optLong("cachedInputTokens"),
                    outputTokens = item.optLong("outputTokens") ?: 0L,
                    thinkingTokens = item.optLong("thinkingTokens"),
                    cacheHitPct = item.optDouble("cacheHitPct"),
                    durationMs = item.milliseconds("durationMs"),
                    ttftMs = item.milliseconds("ttftMs"),
                    generationMs = item.milliseconds("generationMs"),
                    turnDurationMs = item.milliseconds("turnDurationMs"),
                    turnTtftMs = item.milliseconds("turnTtftMs"),
                    totalTokPerSec = item.rate("totalTokPerSec"),
                    tokPerSec = item.rate("tokPerSec"),
                    speedBasis = item.optStr("speedBasis"),
                    speedEligible = item.optBool("speedEligible", false),
                    speedReason = item.optStr("speedReason"),
                    costUsd = item.optDouble("costUsd"),
                    costBasis = item.optStr("costBasis"),
                    hasToolCalls = item.optBool("hasToolCalls", false),
                    anomaly = anomaly
                )
            }
            TelemetryStepsPage(
                status = ObservationStatus.parse(sm.optStr("status")),
                totalCount = sm.optInt("totalCount") ?: items.size,
                returnedCount = sm.optInt("returnedCount") ?: items.size,
                hasMore = sm.optBool("hasMore", false),
                nextBeforeStep = sm.optStr("nextBeforeStep"),
                items = items
            )
        }

        val agents = json.optList("agents").orEmpty().mapNotNull { entry ->
            val am = entry as? Map<String, Any?> ?: return@mapNotNull null
            val aid = am.optStr("agentId") ?: return@mapNotNull null
            TelemetryAgentSummary(
                agentId = aid,
                agentKind = am.optStr("agentKind") ?: "main",
                shortLabel = am.optStr("shortLabel") ?: aid,
                role = am.optStr("role"),
                status = am.optStr("status") ?: "idle",
                callCount = am.optInt("callCount") ?: 0,
                promptTokens = am.optLong("promptTokens") ?: 0L,
                outputTokens = am.optLong("outputTokens") ?: 0L,
                avgTokPerSec = am.optDouble("avgTokPerSec"),
                costUsd = am.optDouble("costUsd"),
                lastActiveAt = am.optStr("lastActiveAt")
            )
        }

        val models = json.optList("models").orEmpty().mapNotNull { entry ->
            val mm = entry as? Map<String, Any?> ?: return@mapNotNull null
            val mid = mm.optStr("modelId") ?: return@mapNotNull null
            TelemetryModelSummary(
                modelId = mid,
                modelLabel = mm.optStr("modelLabel") ?: mid,
                responseModel = mm.optStr("responseModel"),
                callCount = mm.optInt("callCount") ?: 0,
                promptTokens = mm.optLong("promptTokens") ?: 0L,
                cachedInputTokens = mm.optLong("cachedInputTokens"),
                outputTokens = mm.optLong("outputTokens") ?: 0L,
                avgTokPerSec = mm.optDouble("avgTokPerSec"),
                costUsd = mm.optDouble("costUsd")
            )
        }

        val rangeSummaries = parseRangeSummariesMap(json.optMap("rangeSummaries"))
        val topEnvironment = parseEnvironmentMap(json.optMap("environment")) ?: overview?.environment
        val topAlerts = parseAlertsList(json.optList("alerts"), shouldUseEnglishModelLabels())
            .ifEmpty { overview?.alerts.orEmpty() }

        return SessionTelemetrySnapshot(
            schemaVersion = json.optInt("schemaVersion") ?: 2,
            sessionId = json.optStr("sessionId").orEmpty(),
            platform = json.optStr("platform").orEmpty(),
            status = ObservationStatus.parse(json.optStr("status") ?: "unavailable"),
            source = json.optStr("source") ?: "gateway",
            observedAt = json.optStr("observedAt").orEmpty(),
            telemetryRevision = json.optStr("telemetryRevision").orEmpty(),
            agentScope = json.optStr("agentScope") ?: "all",
            inputBasis = json.optStr("inputBasis") ?: "unknown",
            indexing = json.optBool("indexing", false),
            overview = overview,
            buckets = buckets,
            stepsPage = stepsPage,
            rangeSummaries = rangeSummaries,
            agents = agents,
            models = models,
            environment = topEnvironment,
            alerts = topAlerts,
            isFixture = false
        )
    }
}
