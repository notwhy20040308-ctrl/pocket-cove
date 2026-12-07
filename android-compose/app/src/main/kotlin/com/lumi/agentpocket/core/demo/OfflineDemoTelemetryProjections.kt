package com.lumi.agentpocket

import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * Telemetry, context snapshot, round usage, heatmap, and usage recap projections for Offline Demo Mode.
 */
internal object OfflineDemoTelemetryProjections {

    fun buildContextSnapshot(
        pack: JSONObject,
        sessionId: String,
        agent: String,
        modelId: String?
    ): SessionContextSnapshot {
        val obsIso = PocketModels.nowIsoUtc()
        val nowMs = System.currentTimeMillis()
        val bySession = pack.optJSONObject("contextBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: JSONObject()
        val resolvedModel = modelId?.takeIf { it.isNotBlank() }
            ?: obj.optString("modelId", "").ifBlank { if (agent.equals("antigravity", true)) "gemini-3.5-pro" else "gpt-5.4" }
        val env = SessionTelemetryModels.TelemetryEnvironment(
            workspace = obj.optString("workspace", "~/workspace/project"),
            branch = obj.optString("branch", "main"),
            worktree = false,
            mode = "default",
            permission = "workspace",
            permissionSource = obj.optString("permissionSource", "owner"),
            permissionEffective = "next_turn",
            permissionScope = obj.optString("permissionScope", "session"),
            terminalAutoExecution = obj.optString("terminalAutoExecution", "").ifBlank { null },
            artifactReviewMode = obj.optString("artifactReviewMode", "").ifBlank { null }
        )
        return SessionContextSnapshot(
            status = ObservationStatus.AVAILABLE,
            source = "demo:sandbox",
            observedAt = obsIso,
            inputTokens = obj.optLong("inputTokens", 28_400L),
            cachedInputTokens = obj.optLong("cachedInputTokens", 19_600L),
            outputTokens = obj.optLong("outputTokens", 2_640L),
            contextWindowTokens = obj.optLong("contextWindowTokens", 128_000L),
            compactionCount = obj.optInt("compactionCount", 0),
            lastCompactedAt = if (obj.has("lastCompactedOffsetSec")) {
                OfflineDemoSessionParser.offsetIso(nowMs, obj.optLong("lastCompactedOffsetSec", -120L))
            } else null,
            scope = "latest_request",
            ttfbMs = obj.optLong("ttfbMs", 360L),
            charsPerSec = obj.optDouble("charsPerSec", 64.0),
            requestedModelId = resolvedModel,
            actualModelId = resolvedModel,
            modelLabel = obj.optString("modelLabel", resolvedModel),
            environment = env,
            isFixture = true
        )
    }

    fun buildTelemetry(
        pack: JSONObject,
        sessionId: String,
        agent: String,
        modelId: String?
    ): SessionTelemetryModels.SessionTelemetrySnapshot {
        val obsIso = PocketModels.nowIsoUtc()
        val overview = buildContextSnapshot(pack, sessionId, agent, modelId)
        val bySession = pack.optJSONObject("telemetryBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: JSONObject()
        val platform = obj.optString("platform", agent.ifBlank { "codex" })
        val bucketsArr = obj.optJSONArray("buckets")
        val bucketItems = buildList {
            if (bucketsArr != null) {
                for (i in 0 until bucketsArr.length()) {
                    val b = bucketsArr.optJSONObject(i) ?: continue
                    add(SessionTelemetryModels.ContextBucketItem(b.optString("id"), b.optString("label"), b.optLong("tokens"), b.optDouble("pct")))
                }
            }
        }
        val stepsArr = obj.optJSONArray("steps")
        val steps = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    add(
                        SessionTelemetryModels.TelemetryStepItem(
                            stepId = s.optString("stepId", "$sessionId:step-$i"),
                            stepIndex = s.optInt("stepIndex", i + 1),
                            turnIndex = s.optInt("turnIndex", i + 1),
                            turnPromptPreview = s.optString("turnPromptPreview", ""),
                            createdAt = obsIso,
                            agentId = "main",
                            agentLabel = if (platform == "antigravity") "Antigravity" else "Codex",
                            agentKind = "main",
                            purpose = "chat",
                            modelId = s.optString("modelId", overview.actualModelId.orEmpty()),
                            modelLabel = s.optString("modelLabel", overview.modelLabel.orEmpty()),
                            thinkingEffort = s.optString("thinkingEffort", "high"),
                            status = s.optString("status", "done"),
                            promptTokens = s.optLong("promptTokens", 0L),
                            freshInputTokens = s.optLong("freshInputTokens", 0L),
                            cachedInputTokens = s.optLong("cachedInputTokens", 0L),
                            outputTokens = s.optLong("outputTokens", 0L),
                            cacheHitPct = s.optDouble("cacheHitPct", 0.0),
                            durationMs = s.optLong("durationMs", 0L),
                            ttftMs = s.optLong("ttftMs", 0L),
                            tokPerSec = s.optDouble("tokPerSec", 0.0),
                            speedBasis = "generation",
                            speedEligible = true,
                            costUsd = s.optDouble("costUsd", 0.0),
                            costBasis = "catalog_estimate",
                            hasToolCalls = s.optBoolean("hasToolCalls", false)
                        )
                    )
                }
            }
        }
        val totalPrompt = steps.sumOf { it.promptTokens ?: 0L }
        val totalCached = steps.sumOf { it.cachedInputTokens ?: 0L }
        val totalFresh = steps.sumOf { it.freshInputTokens ?: 0L }
        val totalOut = steps.sumOf { it.outputTokens ?: 0L }
        val totalDur = steps.sumOf { it.durationMs ?: 0L }
        val totalCost = steps.sumOf { it.costUsd ?: 0.0 }
        val avgCache = if (totalPrompt > 0L) (totalCached * 100.0) / totalPrompt else 0.0
        val range = SessionTelemetryModels.TelemetryRangeSummary(
            callCount = steps.size,
            avgCacheHitPct = avgCache,
            totalDurationMs = totalDur,
            totalOutputTokens = totalOut,
            totalCachedInputTokens = totalCached,
            totalUncachedInputTokens = totalFresh,
            totalInputTokens = totalPrompt
        )
        return SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = sessionId,
            platform = platform,
            status = ObservationStatus.AVAILABLE,
            source = "demo:sandbox",
            observedAt = obsIso,
            telemetryRevision = "demo-rev-1",
            agentScope = "all",
            inputBasis = "includes_cache_read",
            overview = overview,
            buckets = SessionTelemetryModels.ContextBucketsSection(
                status = ObservationStatus.AVAILABLE,
                source = "demo:sandbox",
                observedAt = obsIso,
                alignedToTokens = overview.inputTokens,
                windowTokens = overview.contextWindowTokens,
                items = bucketItems
            ),
            stepsPage = SessionTelemetryModels.TelemetryStepsPage(
                status = ObservationStatus.AVAILABLE,
                totalCount = steps.size,
                returnedCount = steps.size,
                hasMore = false,
                items = steps
            ),
            rangeSummaries = SessionTelemetryModels.TelemetryRangeSummaries(today = range, week = range, all = range),
            models = listOf(
                SessionTelemetryModels.TelemetryModelSummary(
                    modelId = overview.actualModelId.orEmpty(),
                    modelLabel = overview.modelLabel.orEmpty(),
                    callCount = steps.size,
                    promptTokens = totalPrompt,
                    cachedInputTokens = totalCached,
                    outputTokens = totalOut,
                    avgTokPerSec = overview.charsPerSec ?: 62.0,
                    costUsd = totalCost
                )
            ),
            environment = overview.environment,
            isFixture = true
        )
    }

    fun buildRoundUsage(
        pack: JSONObject,
        sessionId: String,
        part: RoundUsagePart,
        agentScope: String
    ): RoundUsageResponse {
        val nowMs = System.currentTimeMillis()
        val bySession = pack.optJSONObject("roundUsageBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: return RoundUsageResponse(RoundPageStatus.Unavailable)
        if (part == RoundUsagePart.Agents) {
            val arr = obj.optJSONArray("agents")
            val agents = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        add(
                            RoundAgent(
                                agentId = a.optString("agentId", MAIN_ROUND_AGENT),
                                kind = a.optString("kind", "main"),
                                label = a.optString("label", "Main"),
                                lastActiveAt = OfflineDemoSessionParser.offsetIso(nowMs, a.optLong("offsetSec", -30L))
                            )
                        )
                    }
                }
            }
            return RoundUsageResponse(
                status = RoundPageStatus.Ready,
                page = RoundUsagePage(revision = "demo-rounds-r1", next = null, agents = agents),
                etag = "demo-agents-$sessionId"
            )
        }
        val epochsArr = obj.optJSONArray("epochs")
        val epochs = buildList {
            if (epochsArr != null) {
                for (i in 0 until epochsArr.length()) {
                    val e = epochsArr.optJSONObject(i) ?: continue
                    val inh = e.optJSONObject("inheritedTokens")?.let {
                        RoundMetric(it.optLong("value"), it.optString("basis", "measured"))
                    }
                    add(
                        RoundEpoch(
                            e.optString("epochId", "epoch-1"),
                            OfflineDemoSessionParser.offsetIso(nowMs, e.optLong("offsetSec", -300L)),
                            inh
                        )
                    )
                }
            }
        }
        val roundsArr = obj.optJSONArray("rounds")
        val rounds = buildList {
            if (roundsArr != null) {
                for (i in 0 until roundsArr.length()) {
                    val r = roundsArr.optJSONObject(i) ?: continue
                    val mObj = r.optJSONObject("metrics")
                    val metrics = buildMap {
                        if (mObj != null) {
                            val mk = mObj.keys()
                            while (mk.hasNext()) {
                                val key = mk.next()
                                val mv = mObj.optJSONObject(key) ?: continue
                                put(key, RoundMetric(mv.optLong("value"), mv.optString("basis", "measured")))
                            }
                        }
                    }
                    add(
                        UsageRound(
                            epochId = r.optString("epochId", "epoch-1"),
                            turnId = r.optString("turnId", "turn-$i"),
                            ordinal = r.optInt("ordinal", roundsArr.length() - i),
                            continuation = r.optBoolean("continuation", false),
                            title = r.optString("title", ""),
                            lastActiveAt = OfflineDemoSessionParser.offsetIso(nowMs, r.optLong("offsetSec", -60L)),
                            status = r.optString("status", "done"),
                            metrics = metrics
                        )
                    )
                }
            }
        }
        return RoundUsageResponse(
            status = RoundPageStatus.Ready,
            page = RoundUsagePage(
                revision = "demo-rounds-r1",
                next = null,
                rounds = rounds,
                epochs = epochs,
                currentEpochId = obj.optString("currentEpochId", epochs.firstOrNull()?.epochId ?: "epoch-1")
            ),
            etag = "demo-rounds-$sessionId-$agentScope"
        )
    }

    fun buildUsageHeatmap(pack: JSONObject, days: Int): UsageHeatmapSnapshot {
        val safeDays = days.coerceIn(7, 90)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val fromDate = today.minusDays((safeDays - 1).toLong())
        val obsIso = PocketModels.nowIsoUtc()
        val hm = pack.optJSONObject("usageHeatmap") ?: JSONObject()

        fun readLongs(arr: JSONArray?, fallback: LongArray): LongArray {
            if (arr == null || arr.length() == 0) return fallback
            return LongArray(arr.length()) { arr.optLong(it, 0L) }
        }

        val codexPattern = readLongs(hm.optJSONArray("codexDailyRequests"), longArrayOf(8, 16, 21, 14, 24, 10, 6))
        val agyPattern = readLongs(hm.optJSONArray("antigravityDailyRequests"), longArrayOf(5, 11, 15, 9, 18, 7, 4))

        fun buildPoints(pattern: LongArray, mult: Long): List<UsageHeatmapPoint> = (0 until safeDays).map { idx ->
            val d = fromDate.plusDays(idx.toLong())
            val req = pattern[idx % pattern.size]
            val input = req * mult * 1_450L
            UsageHeatmapPoint(
                date = d.toString(),
                requests = req,
                measuredRequests = req,
                inputTokens = input,
                cachedInputTokens = (input * 68L) / 100L,
                outputTokens = req * mult * 140L
            )
        }

        return UsageHeatmapSnapshot(
            schemaVersion = 1,
            granularity = "day",
            timeZone = zone.id,
            from = fromDate.toString(),
            to = today.toString(),
            series = listOf(
                UsageHeatmapSeries("codex", "demo:sandbox", "local_measurements", "includes_cache_read", "available", buildPoints(codexPattern, 12L), obsIso),
                UsageHeatmapSeries("antigravity", "demo:sandbox", "local_measurements", "includes_cache_read", "available", buildPoints(agyPattern, 10L), obsIso)
            )
        )
    }

    fun buildUsageRecap(pack: JSONObject, period: String): UsageRecapSnapshot {
        val safePeriod = if (period in setOf("day", "week", "month")) period else "day"
        val isZh = pack.optString("locale", "en") == "zh"
        val recapMeta = pack.optJSONObject("usageRecapByPeriod")?.optJSONObject(safePeriod) ?: JSONObject()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val obsIso = PocketModels.nowIsoUtc()
        val factor = recapMeta.optLong("factor", 1L).coerceAtLeast(1L)
        val totalDays = recapMeta.optInt("totalDays", 1).coerceAtLeast(1)
        val activeDays = recapMeta.optInt("activeDays", 1).coerceAtLeast(1)
        val codexReqs = 28L * factor
        val agyReqs = 22L * factor
        val totalReqs = codexReqs + agyReqs

        val codexPlat = RecapPlatformItem("codex", codexReqs, codexReqs.toDouble() / totalReqs, 684_000L * factor, 478_800L * factor, 48_200L * factor, 16_400L * factor, 0.70, 2, "includes_cache_read")
        val agyPlat = RecapPlatformItem("antigravity", agyReqs, agyReqs.toDouble() / totalReqs, 512_000L * factor, 337_920L * factor, 39_600L * factor, 12_800L * factor, 0.66, 2, "includes_cache_read")
        val hourly = listOf(0L, 0L, 0L, 0L, 0L, 0L, 0L, 1L, 3L, 6L, 9L, 7L, 2L, 4L, 8L, 10L, 9L, 5L, 3L, 4L, 7L, 6L, 2L, 0L).map { it * factor }
        val dailySeries = (0 until totalDays).map { idx ->
            RecapDailyPoint(today.minusDays((totalDays - 1 - idx).toLong()).toString(), 32L + ((idx * 7) % 24).toLong())
        }
        val demoSessions = OfflineDemoSessionParser.buildSessions(pack)
        val topSessions = demoSessions.take(3).mapIndexed { idx, s ->
            RecapSessionItem(
                sessionId = s.id,
                agent = s.agent,
                title = s.displayTitle,
                requests = (16L - idx * 2L).coerceAtLeast(4L) * factor,
                outputTokens = (28_400L - idx * 4_200L).coerceAtLeast(8_000L) * factor,
                lastActiveAt = obsIso,
                topModel = if (s.agent == "antigravity") "Gemini 3.5 Pro" else "GPT-5.4",
                topEffort = "high",
                projectHint = s.projectName
            )
        }
        val topModels = listOf(
            RecapModelItem("gpt-5.4", "GPT-5.4", codexReqs, codexPlat.share, codexPlat.outputTokens, listOf("codex")),
            RecapModelItem("gemini-3.5-pro", "Gemini 3.5 Pro", agyReqs, agyPlat.share, agyPlat.outputTokens, listOf("antigravity"))
        )
        val efforts = listOf(
            RecapEffortItem("high", if (isZh) "高" else "High", (totalReqs * 72L) / 100L, 0.72, listOf("codex", "antigravity")),
            RecapEffortItem("medium", if (isZh) "中" else "Medium", (totalReqs * 28L) / 100L, 0.28, listOf("codex", "antigravity"))
        )
        val overall = RecapSlice(
            summary = RecapSummary(
                title = recapMeta.optString("title", "Pocket Cove"),
                badge = recapMeta.optString("badge", ""),
                oneLiner = recapMeta.optString("oneLiner", ""),
                totalRequests = totalReqs,
                activeSessions = demoSessions.size,
                activeDays = activeDays,
                totalDays = totalDays,
                peakHour = 15,
                peakHourRequests = 10L * factor,
                cacheHitRate = 0.68,
                deltaRequestsPct = 14.5
            ),
            platforms = listOf(codexPlat, agyPlat),
            topModels = topModels,
            thinkingEfforts = efforts,
            thinkingCoverage = RecapThinkingCoverage(totalReqs, totalReqs),
            hourly = hourly,
            dailySeries = dailySeries,
            topSessions = topSessions
        )
        val key = today.toString()
        return UsageRecapSnapshot(
            schemaVersion = 1,
            period = safePeriod,
            key = key,
            label = key,
            from = today.minusDays((totalDays - 1).toLong()).toString(),
            to = key,
            timeZone = zone.id,
            status = "live",
            generatedAt = obsIso,
            availableKeys = RecapAvailableKeys(listOf(key), listOf(key), listOf(key)),
            overall = overall,
            byPlatform = mapOf(
                "codex" to overall.copy(
                    summary = overall.summary.copy(totalRequests = codexReqs, activeSessions = demoSessions.count { it.agent == "codex" }, cacheHitRate = 0.70),
                    platforms = listOf(codexPlat.copy(share = 1.0)),
                    topModels = listOf(topModels[0].copy(share = 1.0)),
                    topSessions = topSessions.filter { it.agent == "codex" }
                ),
                "antigravity" to overall.copy(
                    summary = overall.summary.copy(totalRequests = agyReqs, activeSessions = demoSessions.count { it.agent == "antigravity" }, cacheHitRate = 0.66),
                    platforms = listOf(agyPlat.copy(share = 1.0)),
                    topModels = listOf(topModels[1].copy(share = 1.0)),
                    topSessions = topSessions.filter { it.agent == "antigravity" }
                )
            )
        )
    }
}
