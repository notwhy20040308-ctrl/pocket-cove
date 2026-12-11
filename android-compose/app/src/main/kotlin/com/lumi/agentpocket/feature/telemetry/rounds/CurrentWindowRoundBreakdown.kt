package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import kotlin.math.floor
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val CURRENT_WINDOW_BASE_BUCKET_KEYS = setOf(
    "system_prompt",
    "rules",
    "skills",
    "tools_schema",
    "memory_summary",
    "shared_overhead",
    "codex_schema",
    "codex_base",
    "codex_developer",
    "codex_project",
    "codex_skills",
    "codex_environment"
)

internal enum class CurrentWindowSegmentKind {
    BASE,
    TURN,
    BUFFER
}

internal const val CURRENT_WINDOW_BASE_KEY = "current-window-base"
internal const val CURRENT_WINDOW_BUFFER_KEY = "current-window-buffer"

/**
 * Pure expand/selection state for the compact per-turn ledger (P-1Q8):
 * - All active turns, archived turns, and the base/summary card start collapsed (`expandedKeys = emptySet()`).
 * - Tapping any row toggles its entry in [expandedKeys].
 * - Tapping any segment on the top 100% stacked bar selects it and auto-expands the target row.
 */
internal data class RoundBreakdownExpandState(
    val expandedKeys: Set<String> = emptySet(),
    val selectedSegmentKey: String? = null
)

internal fun toggleRoundExpandedState(
    state: RoundBreakdownExpandState,
    itemKey: String,
    segmentKey: String? = itemKey
): RoundBreakdownExpandState {
    val isOpen = itemKey in state.expandedKeys
    val nextExpanded = if (isOpen) state.expandedKeys - itemKey else state.expandedKeys + itemKey
    val nextSelected = when {
        segmentKey == null -> state.selectedSegmentKey
        isOpen && state.selectedSegmentKey == segmentKey -> null
        else -> segmentKey
    }
    return state.copy(expandedKeys = nextExpanded, selectedSegmentKey = nextSelected)
}

internal fun selectRoundBarSegmentState(
    state: RoundBreakdownExpandState,
    segmentKey: String
): Pair<RoundBreakdownExpandState, String?> {
    if (state.selectedSegmentKey == segmentKey) {
        return state.copy(selectedSegmentKey = null) to null
    }
    val targetRowKey = when (segmentKey) {
        "base" -> CURRENT_WINDOW_BASE_KEY
        "buffer" -> CURRENT_WINDOW_BUFFER_KEY
        else -> segmentKey
    }
    return RoundBreakdownExpandState(
        expandedKeys = state.expandedKeys + targetRowKey,
        selectedSegmentKey = segmentKey
    ) to targetRowKey
}

internal data class ContextWindowOccupancyBarMetrics(
    val usedRatio: Float,
    val remainingTokens: Long,
    val remainingPercent: Double
)

internal fun computeWindowOccupancyBarMetrics(
    usedTokens: Long,
    windowTokens: Long?
): ContextWindowOccupancyBarMetrics? {
    val limit = windowTokens?.takeIf { it > 0L } ?: return null
    val clampedUsed = usedTokens.coerceAtLeast(0L)
    val ratio = (clampedUsed.toDouble() / limit.toDouble()).coerceIn(0.0, 1.0).toFloat()
    val remaining = (limit - clampedUsed).coerceAtLeast(0L)
    val remPct = ((remaining.toDouble() / limit.toDouble()) * 100.0).coerceIn(0.0, 100.0)
    return ContextWindowOccupancyBarMetrics(
        usedRatio = ratio,
        remainingTokens = remaining,
        remainingPercent = remPct
    )
}

internal data class CurrentWindowBaseComponent(
    val key: String,
    val label: String,
    val tokens: Long
)

internal data class CurrentWindowTurnItem(
    val round: UsageRound,
    val shares: RoundContextCategoryShares,
    val rawTokens: Long,
    val windowTokens: Long,
    val shareOfWindow: Float,
    val percentOfWindow: Double?,
    val basis: RoundCategoryBasis,
    val pendingDispatch: Boolean,
    val colorIndex: Int
)

internal data class CurrentWindowBarSegment(
    val key: String,
    val kind: CurrentWindowSegmentKind,
    val tokens: Long,
    val shareFraction: Float,
    val colorIndex: Int = 0,
    val ordinal: Int? = null
)

internal data class CurrentWindowRoundBreakdown(
    val isMainScope: Boolean,
    val currentEpochId: String?,
    val currentOccupiedTokens: Long,
    val contextWindowTokens: Long?,
    val windowUsedPercent: Double?,
    val compactionCount: Int,
    val hasTelemetryAuthority: Boolean,
    val baseTokens: Long,
    val basePercentOfWindow: Double,
    val baseBasis: RoundCategoryBasis,
    val baseComponents: List<CurrentWindowBaseComponent>,
    val activeTurns: List<CurrentWindowTurnItem>,
    val unattributedBufferTokens: Long,
    val unattributedBufferPercentOfWindow: Double,
    val barSegments: List<CurrentWindowBarSegment>,
    val archivedRounds: List<UsageRound>,
    val archivedEpochs: List<RoundEpoch>
)

internal data class CurrentWindowBreakdownPalette(
    val baseColor: Color,
    val bufferColor: Color,
    val trackBg: Color,
    val turnColors: List<Color>
) {
    fun turnColor(colorIndex: Int): Color {
        if (turnColors.isEmpty()) return baseColor
        val idx = ((colorIndex % turnColors.size) + turnColors.size) % turnColors.size
        return turnColors[idx]
    }
}

/**
 * Dual-skin palette for the current-window per-turn breakdown bar (P-1PZ):
 * - Liquid Glass: neutral slate base + curated 6-hue turn palette.
 * - Paper Journal: warm muted ink base + archival stationery turn inks (0 neon, 0 surfaceVariant).
 */
internal fun resolveCurrentWindowBreakdownPalette(
    tokens: UiSkinTokens
): CurrentWindowBreakdownPalette {
    val night = tokens.night
    if (!tokens.capabilities.floatingChrome) {
        return CurrentWindowBreakdownPalette(
            baseColor = tokens.colors.inkSecondary,
            bufferColor = tokens.colors.divider,
            trackBg = tokens.colors.insetBg,
            turnColors = if (night) {
                listOf(
                    Color(0xFF6B93C4), // editorial indigo
                    Color(0xFF6FA88A), // botanical pine
                    Color(0xFFC99652), // archival ochre
                    Color(0xFFC96F63), // vermilion seal
                    Color(0xFFA282B8), // plum ink
                    Color(0xFF6AA3A8)  // slate teal
                )
            } else {
                listOf(
                    Color(0xFF2F5586), // editorial indigo
                    Color(0xFF2F6E52), // botanical pine
                    Color(0xFFA46920), // archival ochre
                    Color(0xFFAE4336), // vermilion seal
                    Color(0xFF6E4E86), // plum ink
                    Color(0xFF2D6B73)  // slate teal
                )
            }
        )
    }
    return CurrentWindowBreakdownPalette(
        baseColor = if (night) Color(0xFF7B8798) else Color(0xFF687587),
        bufferColor = if (night) Color(0xFF535E6E) else Color(0xFFB4BECB),
        trackBg = if (night) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
        turnColors = if (night) {
            listOf(
                Color(0xFF5A98F7), // cobalt
                Color(0xFF3EC4A0), // mint-teal
                Color(0xFFA478F4), // violet
                Color(0xFFE8A440), // amber
                Color(0xFFEC7496), // rose
                Color(0xFF58B9DC)  // sky
            )
        } else {
            listOf(
                Color(0xFF2B6FD6), // cobalt
                Color(0xFF1F9D7A), // mint-teal
                Color(0xFF7C4DDA), // violet
                Color(0xFFC97A16), // amber
                Color(0xFFD04A72), // rose
                Color(0xFF218BB5)  // sky
            )
        }
    )
}

internal fun resolveCurrentWindowBreakdownPalette(
    paper: Boolean,
    night: Boolean
): CurrentWindowBreakdownPalette = resolveCurrentWindowBreakdownPalette(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night)
)

private fun extractOptionalWindowOccupancyMetric(round: UsageRound): Pair<Long, RoundCategoryBasis>? {
    for (key in listOf("windowTokens", "occupiedTokens", "contextTokens")) {
        val metric = round.metrics[key] ?: continue
        val basis = RoundCategoryBasis.fromWire(metric.basis)
        val value = metric.value?.takeIf { it >= 0L }
        if (basis.isKnown && value != null) {
            return value to basis
        }
    }
    return null
}

/**
 * Largest-remainder proportional integer allocation so scaled turns sum strictly to [targetTotal]
 * with zero rounding drift.
 */
private fun allocateProportionallyExact(rawValues: List<Long>, targetTotal: Long): List<Long> {
    if (rawValues.isEmpty() || targetTotal <= 0L) return List(rawValues.size) { 0L }
    val rawSum = rawValues.fold(0L) { acc, v -> safeAddTokens(acc, v) }
    if (rawSum <= 0L) return List(rawValues.size) { 0L }
    val floors = LongArray(rawValues.size)
    val remainders = DoubleArray(rawValues.size)
    var floorSum = 0L
    for (i in rawValues.indices) {
        val exact = (rawValues[i].toDouble() / rawSum.toDouble()) * targetTotal.toDouble()
        val fl = floor(exact).toLong().coerceAtLeast(0L)
        floors[i] = fl
        remainders[i] = exact - fl.toDouble()
        floorSum += fl
    }
    var leftover = (targetTotal - floorSum).coerceAtLeast(0L)
    if (leftover > 0L) {
        val order = rawValues.indices
            .filter { rawValues[it] > 0L }
            .sortedByDescending { remainders[it] }
        for (idx in order) {
            if (leftover <= 0L) break
            floors[idx] += 1L
            leftover -= 1L
        }
    }
    return floors.toList()
}

private fun parseEpochStartedAt(raw: String?): java.time.Instant? =
    raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }

/**
 * Resolves the authoritative current compaction epoch ID (P1-2 + GPT P1):
 * 1. Explicit head-page [RoundUsagePage.currentEpochId] from gateway (immune to loading older history pages).
 * 2. Latest epoch in [RoundUsagePage.epochs] by `startedAt` timestamp (compaction epochs carry `startedAt`;
 *    falls back to the last entry in chronological `epochs` list when timestamps are absent).
 * 3. Fallback to `rounds.firstOrNull()?.epochId` only when `epochs` is empty.
 */
internal fun resolveCurrentRoundEpochId(page: RoundUsagePage): String? {
    page.currentEpochId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    if (page.epochs.isNotEmpty()) {
        val withTime = page.epochs.mapIndexedNotNull { idx, epoch ->
            parseEpochStartedAt(epoch.startedAt)?.let { ts -> Triple(ts, idx, epoch.epochId) }
        }
        if (withTime.isNotEmpty()) {
            return withTime.maxWith(compareBy<Triple<java.time.Instant, Int, String>> { it.first }.thenBy { it.second }).third
        }
        return page.epochs.last().epochId
    }
    return page.rounds.firstOrNull()?.epochId
}

/**
 * Pure projection combining main-session [telemetry] current window occupancy with active-epoch
 * [RoundUsagePage] turns into a 100%-reconciled breakdown (P-1PZ & P-1Q0 + P1-2 + GPT P1):
 * - Strictly isolates active-epoch turns from older compacted epochs ([archivedRounds]).
 * - Never fabricates per-turn numbers when a round has not yet received its next AI dispatch receipt
 *   ([CurrentWindowTurnItem.pendingDispatch] = true, `windowTokens = 0L`), including when only locally
 *   estimated user input exists with no upstream model/tool receipt.
 * - Accepts valid `0L` authoritative window occupancy and never impersonates window occupancy using
 *   `inputTokens` or summed buckets when `occupiedTokens` / `alignedToTokens` are absent.
 * - Reconciles `baseTokens + sum(activeTurns.windowTokens) + unattributedBufferTokens == currentOccupiedTokens`
 *   exactly so all pieces sum to 100% of current window occupancy.
 * - For subagent scopes (`isMainScope == false`), never applies main-session `telemetry.buckets`.
 */
internal fun buildCurrentWindowRoundBreakdown(
    page: RoundUsagePage,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    isMainScope: Boolean
): CurrentWindowRoundBreakdown {
    val currentEpochId = resolveCurrentRoundEpochId(page)
    val activeRounds = if (currentEpochId != null) {
        page.rounds.filter { it.epochId == currentEpochId }
    } else {
        emptyList()
    }
    val archivedRounds = if (currentEpochId != null) {
        page.rounds.filter { it.epochId != currentEpochId }
    } else {
        emptyList()
    }
    val archivedEpochIds = archivedRounds.mapTo(mutableSetOf()) { it.epochId }
    val archivedEpochs = page.epochs.filter { it.epochId in archivedEpochIds }
    val currentEpoch = currentEpochId?.let { id -> page.epochs.firstOrNull { it.epochId == id } }

    // 1. Main-session telemetry authority (never applied to subagent scopes; accepts valid 0L; never uses inputTokens/buckets sum)
    val mainTelemetry = if (isMainScope) telemetry else null
    val buckets = mainTelemetry?.buckets
    val overview = mainTelemetry?.overview
    val contextWindowTokens = buckets?.windowTokens?.takeIf { it > 0L }
        ?: overview?.contextWindowTokens?.takeIf { it > 0L }
    val telemetryOccupiedTokens = overview?.occupiedTokens?.takeIf { it >= 0L }
        ?: buckets?.alignedToTokens?.takeIf { it >= 0L }
    val hasTelemetryAuthority = telemetryOccupiedTokens != null

    // 2. Fixed base & compaction summary
    val bucketBaseItems = if (isMainScope && buckets != null) {
        buckets.items
            .filter { it.key in CURRENT_WINDOW_BASE_BUCKET_KEYS && it.tokens > 0L }
            .sortedByDescending { it.tokens }
            .map { CurrentWindowBaseComponent(key = it.key, label = it.label, tokens = it.tokens) }
    } else {
        emptyList()
    }
    val baseFromBuckets = bucketBaseItems.fold(0L) { acc, c -> safeAddTokens(acc, c.tokens) }
    val inheritedMetric = currentEpoch?.inheritedTokens
    val inheritedBasis = RoundCategoryBasis.fromWire(inheritedMetric?.basis)
    val inheritedTokens = inheritedMetric?.value?.takeIf { it >= 0L && inheritedBasis.isKnown }

    val rawBaseTokens: Long
    val baseBasis: RoundCategoryBasis
    when {
        baseFromBuckets > 0L -> {
            rawBaseTokens = baseFromBuckets
            val sourceLower = buckets?.source?.lowercase().orEmpty()
            baseBasis = if (sourceLower.contains("estimat") || sourceLower.contains("approx")) {
                RoundCategoryBasis.ESTIMATED
            } else {
                RoundCategoryBasis.MEASURED
            }
        }
        inheritedTokens != null -> {
            rawBaseTokens = inheritedTokens
            baseBasis = inheritedBasis
        }
        else -> {
            rawBaseTokens = 0L
            baseBasis = RoundCategoryBasis.UNKNOWN
        }
    }

    // 3. Extract active-epoch turn raw receipts (honest P-1Q0: pendingDispatch when no upstream dispatch receipt exists,
    // including turns that only carry locally estimated userTokens without any model/tool receipt)
    data class RawTurn(
        val round: UsageRound,
        val shares: RoundContextCategoryShares,
        val rawTokens: Long,
        val basis: RoundCategoryBasis,
        val pendingDispatch: Boolean
    )

    val rawTurns = activeRounds.map { round ->
        val shares = extractRoundCategoryShares(round)
        val explicitWindow = extractOptionalWindowOccupancyMetric(round)
        if (explicitWindow != null) {
            RawTurn(
                round = round,
                shares = shares,
                rawTokens = explicitWindow.first,
                basis = explicitWindow.second,
                pendingDispatch = false
            )
        } else {
            val onlyEstimatedUserInput = shares.userBasis == RoundCategoryBasis.ESTIMATED &&
                !shares.writeBasis.isKnown &&
                !shares.outputBasis.isKnown
            val hasUpstreamReceipt = shares.hasAnyKnownBasis && !onlyEstimatedUserInput
            RawTurn(
                round = round,
                shares = shares,
                rawTokens = if (hasUpstreamReceipt) shares.totalTokens else 0L,
                basis = if (hasUpstreamReceipt) shares.combinedBasis else RoundCategoryBasis.UNKNOWN,
                pendingDispatch = !hasUpstreamReceipt
            )
        }
    }
    val rawTurnsSum = rawTurns.fold(0L) { acc, t -> safeAddTokens(acc, t.rawTokens) }

    // 4. Reconcile base + active turns + unattributed buffer == currentOccupiedTokens (100% invariant)
    val currentOccupiedTokens = telemetryOccupiedTokens ?: safeAddTokens(rawBaseTokens, rawTurnsSum)
    val effectiveBaseTokens = if (currentOccupiedTokens > 0L) {
        rawBaseTokens.coerceAtMost(currentOccupiedTokens)
    } else {
        0L
    }
    val conversationPool = (currentOccupiedTokens - effectiveBaseTokens).coerceAtLeast(0L)

    val allocatedTurnTokens: List<Long>
    val unattributedBufferTokens: Long
    val scaledToFitPool: Boolean
    when {
        !hasTelemetryAuthority -> {
            allocatedTurnTokens = rawTurns.map { it.rawTokens }
            unattributedBufferTokens = 0L
            scaledToFitPool = false
        }
        conversationPool <= 0L -> {
            allocatedTurnTokens = List(rawTurns.size) { 0L }
            unattributedBufferTokens = 0L
            scaledToFitPool = rawTurnsSum > 0L
        }
        rawTurnsSum <= conversationPool -> {
            allocatedTurnTokens = rawTurns.map { it.rawTokens }
            unattributedBufferTokens = (conversationPool - rawTurnsSum).coerceAtLeast(0L)
            scaledToFitPool = false
        }
        else -> {
            allocatedTurnTokens = allocateProportionallyExact(rawTurns.map { it.rawTokens }, conversationPool)
            unattributedBufferTokens = 0L
            scaledToFitPool = true
        }
    }

    fun shareOf(tokens: Long): Float =
        if (currentOccupiedTokens > 0L && tokens > 0L) {
            (tokens.toDouble() / currentOccupiedTokens.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    fun percentOf(tokens: Long): Double =
        if (currentOccupiedTokens > 0L && tokens > 0L) {
            ((tokens.toDouble() / currentOccupiedTokens.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        } else {
            0.0
        }

    val activeTurns = rawTurns.mapIndexed { idx, raw ->
        val winTokens = if (raw.pendingDispatch) 0L else allocatedTurnTokens[idx]
        val effectiveBasis = when {
            raw.pendingDispatch -> RoundCategoryBasis.UNKNOWN
            scaledToFitPool -> RoundCategoryBasis.ESTIMATED
            else -> raw.basis
        }
        CurrentWindowTurnItem(
            round = raw.round,
            shares = raw.shares,
            rawTokens = raw.rawTokens,
            windowTokens = winTokens,
            shareOfWindow = shareOf(winTokens),
            percentOfWindow = if (raw.pendingDispatch || currentOccupiedTokens <= 0L) null else percentOf(winTokens),
            basis = effectiveBasis,
            pendingDispatch = raw.pendingDispatch,
            colorIndex = (raw.round.ordinal - 1).coerceAtLeast(0)
        )
    }

    val basePercent = percentOf(effectiveBaseTokens)
    val bufferPercent = percentOf(unattributedBufferTokens)

    // 5. Build chronological 100% stacked bar segments: Base -> T1 -> T2 -> ... -> TN -> Buffer
    val barSegments = buildList {
        if (effectiveBaseTokens > 0L) {
            add(
                CurrentWindowBarSegment(
                    key = "base",
                    kind = CurrentWindowSegmentKind.BASE,
                    tokens = effectiveBaseTokens,
                    shareFraction = shareOf(effectiveBaseTokens)
                )
            )
        }
        for (turn in activeTurns.reversed()) {
            if (!turn.pendingDispatch && turn.windowTokens > 0L) {
                add(
                    CurrentWindowBarSegment(
                        key = turn.round.key,
                        kind = CurrentWindowSegmentKind.TURN,
                        tokens = turn.windowTokens,
                        shareFraction = turn.shareOfWindow,
                        colorIndex = turn.colorIndex,
                        ordinal = turn.round.ordinal
                    )
                )
            }
        }
        if (unattributedBufferTokens > 0L) {
            add(
                CurrentWindowBarSegment(
                    key = "buffer",
                    kind = CurrentWindowSegmentKind.BUFFER,
                    tokens = unattributedBufferTokens,
                    shareFraction = shareOf(unattributedBufferTokens)
                )
            )
        }
    }

    val windowUsedPercent = when {
        currentOccupiedTokens >= 0L && hasTelemetryAuthority && contextWindowTokens != null && contextWindowTokens > 0L ->
            ((currentOccupiedTokens.toDouble() / contextWindowTokens.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        currentOccupiedTokens > 0L && contextWindowTokens != null && contextWindowTokens > 0L ->
            ((currentOccupiedTokens.toDouble() / contextWindowTokens.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        else -> overview?.occupancyPercent()
    }

    return CurrentWindowRoundBreakdown(
        isMainScope = isMainScope,
        currentEpochId = currentEpochId,
        currentOccupiedTokens = currentOccupiedTokens,
        contextWindowTokens = contextWindowTokens,
        windowUsedPercent = windowUsedPercent,
        compactionCount = overview?.compactionCount ?: 0,
        hasTelemetryAuthority = hasTelemetryAuthority,
        baseTokens = effectiveBaseTokens,
        basePercentOfWindow = basePercent,
        baseBasis = baseBasis,
        baseComponents = bucketBaseItems,
        activeTurns = activeTurns,
        unattributedBufferTokens = unattributedBufferTokens,
        unattributedBufferPercentOfWindow = bufferPercent,
        barSegments = barSegments,
        archivedRounds = archivedRounds,
        archivedEpochs = archivedEpochs
    )
}
