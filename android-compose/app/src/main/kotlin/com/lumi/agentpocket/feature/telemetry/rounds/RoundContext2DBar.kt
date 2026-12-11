package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Overflow-safe saturating addition for non-negative token counts.
 */
internal fun safeAddTokens(a: Long, b: Long): Long {
    val ca = a.coerceAtLeast(0L)
    val cb = b.coerceAtLeast(0L)
    return if (Long.MAX_VALUE - ca < cb) Long.MAX_VALUE else ca + cb
}

/**
 * Epoch-local turn parity bound strictly to the turn's [ordinal] (not array index),
 * so prepending older turns never flips colors of already-visible turns.
 */
internal fun isRoundOddTurn(ordinal: Int): Boolean = ((ordinal - 1).coerceAtLeast(0) % 2) == 1

internal enum class RoundCategoryBasis {
    MEASURED,
    ESTIMATED,
    PARTIAL,
    UNKNOWN;

    val isKnown: Boolean get() = this != UNKNOWN

    companion object {
        fun fromWire(raw: String?): RoundCategoryBasis = when (raw) {
            "measured" -> MEASURED
            "estimated" -> ESTIMATED
            "partial" -> PARTIAL
            else -> UNKNOWN
        }

        fun combine(bases: List<RoundCategoryBasis>): RoundCategoryBasis {
            if (bases.isEmpty()) return UNKNOWN
            val known = bases.filter { it.isKnown }
            if (known.isEmpty()) return UNKNOWN
            if (known.size < bases.size || known.any { it == PARTIAL }) return PARTIAL
            if (known.any { it == ESTIMATED }) return ESTIMATED
            return MEASURED
        }
    }
}

/**
 * Pure 3-category token breakdown for a single turn (ISS-277) with explicit measurement basis:
 * - [userTokens]: direct user input (`userTokens`)
 * - [writeTokens]: mid-turn / tool writes & subagent reports (`intermediateTokens` or sum of tool/report/other)
 * - [outputTokens]: model output (`outputTokens` or sum of final/process)
 */
internal data class RoundContextCategoryShares(
    val userTokens: Long,
    val writeTokens: Long,
    val outputTokens: Long,
    val userBasis: RoundCategoryBasis = RoundCategoryBasis.MEASURED,
    val writeBasis: RoundCategoryBasis = RoundCategoryBasis.MEASURED,
    val outputBasis: RoundCategoryBasis = RoundCategoryBasis.MEASURED
) {
    val totalTokens: Long
        get() = safeAddTokens(safeAddTokens(userTokens, writeTokens), outputTokens)

    val combinedBasis: RoundCategoryBasis
        get() = RoundCategoryBasis.combine(listOf(userBasis, writeBasis, outputBasis))

    val hasAnyKnownBasis: Boolean
        get() = userBasis.isKnown || writeBasis.isKnown || outputBasis.isKnown

    val userFraction: Float
        get() = if (totalTokens > 0L) (userTokens.toDouble() / totalTokens.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    val writeFraction: Float
        get() = if (totalTokens > 0L) (writeTokens.toDouble() / totalTokens.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    val outputFraction: Float
        get() = if (totalTokens > 0L) (outputTokens.toDouble() / totalTokens.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

internal fun formatRoundCategoryMetric(
    tokens: Long,
    basis: RoundCategoryBasis,
    partialFormatter: (String) -> String,
    unknownLabel: String = "—"
): String {
    if (!basis.isKnown) return unknownLabel
    val compact = WorkbenchModels.formatTokensCompact(tokens.coerceAtLeast(0L))
    return when (basis) {
        RoundCategoryBasis.MEASURED -> compact
        RoundCategoryBasis.ESTIMATED -> "≈$compact"
        RoundCategoryBasis.PARTIAL -> partialFormatter(compact)
        RoundCategoryBasis.UNKNOWN -> unknownLabel
    }
}

/**
 * Loaded turns grouped by compaction epoch in reverse-chronological order (index 0 = current cycle).
 */
internal data class RoundContextEpochGroup(
    val epochId: String,
    val epochIndex: Int,
    val isCurrentEpoch: Boolean,
    val rounds: List<UsageRound>
)

internal fun groupRoundsByEpoch(rounds: List<UsageRound>): List<RoundContextEpochGroup> {
    if (rounds.isEmpty()) return emptyList()
    val orderedEpochIds = LinkedHashSet<String>()
    for (round in rounds) orderedEpochIds.add(round.epochId)
    return orderedEpochIds.mapIndexed { idx, eid ->
        RoundContextEpochGroup(
            epochId = eid,
            epochIndex = idx + 1,
            isCurrentEpoch = idx == 0,
            rounds = rounds.filter { it.epochId == eid }
        )
    }
}

/**
 * Pure 2D turn slice in chronological order (`Tfirst -> Tlast`) scoped to a single compaction epoch.
 */
internal data class RoundContext2DBarSlice(
    val roundKey: String,
    val epochId: String,
    val ordinal: Int,
    val startFraction: Float,
    val widthFraction: Float,
    val isOddTurn: Boolean,
    val shares: RoundContextCategoryShares,
    val hasMeasuredData: Boolean
)

/**
 * Shared pixel-space column layout used by BOTH Canvas drawing and pointer hit-testing.
 */
internal data class RoundBarColumnLayout(
    val slice: RoundContext2DBarSlice,
    val left: Float,
    val right: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val centerX: Float get() = left + width * 0.5f
}

internal data class RoundContextBarPalette(
    val userEven: Color,
    val userOdd: Color,
    val writeEven: Color,
    val writeOdd: Color,
    val outputEven: Color,
    val outputOdd: Color,
    val trackBg: Color,
    val emptySliceBg: Color,
    val gapColor: Color,
    val selectionRing: Color
) {
    fun userColor(isOddTurn: Boolean): Color = if (isOddTurn) userOdd else userEven
    fun writeColor(isOddTurn: Boolean): Color = if (isOddTurn) writeOdd else writeEven
    fun outputColor(isOddTurn: Boolean): Color = if (isOddTurn) outputOdd else outputEven
}

/**
 * Dual-skin palette for the 2D turn-by-turn context bar (ISS-277):
 * - Liquid Glass: crisp Cobalt (User) / Amber (Mid-turn & Tool) / Violet (Model Output)
 * - Paper Journal: curated archival inks — Editorial Indigo / Ochre / Pine (0 neon, 0 GlassProbe, 0 surfaceVariant)
 * - Consecutive turns alternate with a subtle tone shift bound to epoch-local ordinal.
 */
internal fun resolveRoundContextBarPalette(
    tokens: UiSkinTokens,
    accent: Color = tokens.colors.accent
): RoundContextBarPalette {
    val night = tokens.night
    val shiftTarget = if (night) Color(0xFFF6F2EA) else Color(0xFF141821)
    if (!tokens.capabilities.floatingChrome) {
        val shiftAmt = 0.14f
        val userBase = if (night) Color(0xFF6B93C4) else Color(0xFF2F5586)
        val writeBase = if (night) Color(0xFFC99652) else Color(0xFFA46920)
        val outputBase = tokens.colors.live
        return RoundContextBarPalette(
            userEven = userBase,
            userOdd = lerp(userBase, shiftTarget, shiftAmt),
            writeEven = writeBase,
            writeOdd = lerp(writeBase, shiftTarget, shiftAmt),
            outputEven = outputBase,
            outputOdd = lerp(outputBase, shiftTarget, shiftAmt),
            trackBg = tokens.colors.insetBg,
            emptySliceBg = tokens.colors.divider.copy(alpha = if (night) 0.55f else 0.45f),
            gapColor = tokens.colors.cardBg,
            selectionRing = tokens.colors.inkPrimary
        )
    }
    val shiftAmt = 0.15f
    val userBase = if (night) Color(0xFF4F8FF7) else Color(0xFF2B6FD6)
    val writeBase = if (night) Color(0xFFE69F38) else Color(0xFFC97A16)
    val outputBase = if (night) Color(0xFF9B6EF3) else Color(0xFF7C4DDA)
    return RoundContextBarPalette(
        userEven = userBase,
        userOdd = lerp(userBase, shiftTarget, shiftAmt),
        writeEven = writeBase,
        writeOdd = lerp(writeBase, shiftTarget, shiftAmt),
        outputEven = outputBase,
        outputOdd = lerp(outputBase, shiftTarget, shiftAmt),
        trackBg = if (night) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
        emptySliceBg = if (night) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.12f),
        gapColor = if (night) Color(0xFF111827) else Color(0xFFF3F6FB),
        selectionRing = accent
    )
}

internal fun resolveRoundContextBarPalette(
    paper: Boolean,
    night: Boolean,
    accent: Color = Color.Unspecified
): RoundContextBarPalette {
    val tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night)
    val resolvedAccent = if (accent == Color.Unspecified) tokens.colors.accent else accent
    return resolveRoundContextBarPalette(tokens = tokens, accent = resolvedAccent)
}

private fun resolveMetricEntry(round: UsageRound, key: String): Pair<Long, RoundCategoryBasis> {
    val metric = round.metrics[key] ?: return 0L to RoundCategoryBasis.UNKNOWN
    val basis = RoundCategoryBasis.fromWire(metric.basis)
    val value = metric.value?.takeIf { it >= 0L }
    if (!basis.isKnown || value == null) return 0L to RoundCategoryBasis.UNKNOWN
    return value to basis
}

private fun resolveCompositeMetric(
    round: UsageRound,
    primaryKey: String,
    fallbackKeys: List<String>
): Pair<Long, RoundCategoryBasis> {
    val primary = round.metrics[primaryKey]
    if (primary != null) {
        val basis = RoundCategoryBasis.fromWire(primary.basis)
        val value = primary.value?.takeIf { it >= 0L }
        if (basis.isKnown && value != null) return value to basis
    }
    val presentFallbacks = fallbackKeys.mapNotNull { key ->
        round.metrics[key]?.let { metric ->
            val basis = RoundCategoryBasis.fromWire(metric.basis)
            val value = metric.value?.takeIf { it >= 0L }
            if (basis.isKnown && value != null) value to basis else 0L to RoundCategoryBasis.UNKNOWN
        }
    }
    if (presentFallbacks.isEmpty()) return 0L to RoundCategoryBasis.UNKNOWN
    val total = presentFallbacks.fold(0L) { acc, (v, _) -> safeAddTokens(acc, v) }
    val combinedBasis = RoundCategoryBasis.combine(presentFallbacks.map { it.second })
    return if (combinedBasis.isKnown) total to combinedBasis else 0L to RoundCategoryBasis.UNKNOWN
}

internal fun extractRoundCategoryShares(round: UsageRound): RoundContextCategoryShares {
    val (user, userBasis) = resolveMetricEntry(round, "userTokens")
    val (write, writeBasis) = resolveCompositeMetric(
        round = round,
        primaryKey = "intermediateTokens",
        fallbackKeys = listOf("toolTokens", "agentReportTokens", "otherInputTokens")
    )
    val (output, outputBasis) = resolveCompositeMetric(
        round = round,
        primaryKey = "outputTokens",
        fallbackKeys = listOf("finalTokens", "processTokens")
    )
    return RoundContextCategoryShares(
        userTokens = user.coerceAtLeast(0L),
        writeTokens = write.coerceAtLeast(0L),
        outputTokens = output.coerceAtLeast(0L),
        userBasis = userBasis,
        writeBasis = writeBasis,
        outputBasis = outputBasis
    )
}

/**
 * Pure deterministic layout math for the 2D multi-turn context growth bar:
 * - Scopes strictly to a single compaction epoch ([epochId], defaulting to the newest/current epoch)
 *   so pre-compaction and post-compaction turns are never mixed in the same bar.
 * - Reverses reverse-chronological gateway rows into left-to-right chronological order.
 * - Binds alternating turn tone to epoch-local [UsageRound.ordinal] (never array index).
 * - Applies water-filling minimum slice width clamping and overflow-safe Long summation.
 */
internal fun computeRoundContext2DBarSlices(
    rounds: List<UsageRound>,
    minSliceFraction: Float = 0.055f,
    epochId: String? = null
): List<RoundContext2DBarSlice> {
    if (rounds.isEmpty()) return emptyList()
    val targetEpochId = epochId ?: rounds.first().epochId
    val scoped = rounds.filter { it.epochId == targetEpochId }
    if (scoped.isEmpty()) return emptyList()

    val chronological = scoped.reversed()
    val count = chronological.size
    val sharesList = chronological.map(::extractRoundCategoryShares)
    val totalAll = sharesList.fold(0L) { acc, s -> safeAddTokens(acc, s.totalTokens) }

    val widths = DoubleArray(count)
    if (totalAll <= 0L) {
        val equal = 1.0 / count.toDouble()
        for (i in 0 until count) widths[i] = equal
    } else {
        val effectiveMin = min(minSliceFraction.coerceAtLeast(0f).toDouble(), 0.72 / count.toDouble())
        val raw = DoubleArray(count) { idx ->
            sharesList[idx].totalTokens.toDouble() / totalAll.toDouble()
        }
        val floored = BooleanArray(count)
        var changed = true
        while (changed) {
            changed = false
            var flooredCount = 0
            var freeRawSum = 0.0
            for (i in 0 until count) {
                if (floored[i]) flooredCount++ else freeRawSum += raw[i]
            }
            val remaining = (1.0 - flooredCount * effectiveMin).coerceAtLeast(0.0)
            for (i in 0 until count) {
                if (floored[i]) {
                    widths[i] = effectiveMin
                } else {
                    val candidate = if (freeRawSum > 0.0) {
                        (raw[i] / freeRawSum) * remaining
                    } else {
                        remaining / (count - flooredCount).coerceAtLeast(1)
                    }
                    if (candidate < effectiveMin) {
                        floored[i] = true
                        widths[i] = effectiveMin
                        changed = true
                    } else {
                        widths[i] = candidate
                    }
                }
            }
        }
        val sum = widths.sum().takeIf { it > 0.0 } ?: 1.0
        for (i in 0 until count) {
            widths[i] = (widths[i] / sum).coerceIn(0.0, 1.0)
        }
    }

    var cursor = 0f
    return chronological.mapIndexed { idx, round ->
        val w = if (idx == count - 1) (1f - cursor).coerceAtLeast(0f) else widths[idx].toFloat().coerceIn(0f, 1f - cursor)
        val slice = RoundContext2DBarSlice(
            roundKey = round.key,
            epochId = round.epochId,
            ordinal = round.ordinal,
            startFraction = cursor,
            widthFraction = w,
            isOddTurn = isRoundOddTurn(round.ordinal),
            shares = sharesList[idx],
            hasMeasuredData = sharesList[idx].totalTokens > 0L
        )
        cursor = (cursor + w).coerceIn(0f, 1f)
        slice
    }
}

/**
 * Scales inter-turn visual gap smoothly down to `0f` when dense turn counts make each cell
 * narrower than [minCellWidthPx] (e.g. `4.dp`), preventing crowding/overlap on 100+ turn sessions.
 */
internal fun computeAdaptiveBarGapPx(
    sliceCount: Int,
    widthPx: Float,
    baseGapPx: Float,
    minCellWidthPx: Float
): Float {
    if (sliceCount <= 1 || widthPx <= 0f || baseGapPx <= 0f) return 0f
    val cellPx = widthPx / sliceCount.toFloat()
    if (cellPx <= minCellWidthPx) return 0f
    val fullGapThreshold = minCellWidthPx * 2f
    val factor = ((cellPx - minCellWidthPx) / (fullGapThreshold - minCellWidthPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
    return baseGapPx * factor
}

/**
 * Precomputes pixel column rectangles shared identically by Canvas drawing and tap hit-testing.
 */
internal fun computeRoundBarColumnRects(
    slices: List<RoundContext2DBarSlice>,
    widthPx: Float,
    baseGapPx: Float,
    minCellWidthPx: Float
): List<RoundBarColumnLayout> {
    if (slices.isEmpty() || widthPx <= 0f) return emptyList()
    val gapPx = computeAdaptiveBarGapPx(slices.size, widthPx, baseGapPx, minCellWidthPx)
    val lastIdx = slices.lastIndex
    return slices.mapIndexed { idx, slice ->
        val rawLeft = slice.startFraction * widthPx
        val rawRight = (slice.startFraction + slice.widthFraction) * widthPx
        val left = if (idx == 0) rawLeft else rawLeft + gapPx * 0.5f
        val right = if (idx == lastIdx) rawRight else rawRight - gapPx * 0.5f
        RoundBarColumnLayout(
            slice = slice,
            left = left.coerceIn(0f, widthPx),
            right = right.coerceAtLeast(left).coerceAtMost(widthPx)
        )
    }
}

/**
 * Pure tap hit-tester operating directly on the precomputed pixel [columns] drawn by Canvas.
 */
internal fun hitTestRoundBarColumns(
    columns: List<RoundBarColumnLayout>,
    xPx: Float
): RoundContext2DBarSlice? {
    if (columns.isEmpty() || xPx.isNaN()) return null
    val clamped = xPx.coerceIn(columns.first().left, columns.last().right)
    columns.firstOrNull { clamped >= it.left && clamped <= it.right }?.let { return it.slice }
    // If the tap fell inside a narrow inter-column gap, select the closest column edge
    return columns.minByOrNull { col ->
        when {
            clamped < col.left -> col.left - clamped
            clamped > col.right -> clamped - col.right
            else -> 0f
        }
    }?.slice
}

/**
 * Pure tap hit-tester for the 2D bar given normalized horizontal coordinate [fractionX] in `[0f, 1f]`.
 */
internal fun hitTestRoundContext2DBar(
    slices: List<RoundContext2DBarSlice>,
    fractionX: Float
): RoundContext2DBarSlice? {
    if (slices.isEmpty() || fractionX.isNaN()) return null
    val clamped = fractionX.coerceIn(0f, 1f)
    return slices.firstOrNull { clamped >= it.startFraction && clamped <= it.startFraction + it.widthFraction }
        ?: slices.last()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoundContext2DBarCard(
    rounds: List<UsageRound>,
    selectedRoundKey: String?,
    onSelectRound: (String?) -> Unit,
    theme: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier
) {
    val epochGroups = remember(rounds) { groupRoundsByEpoch(rounds) }
    if (epochGroups.isEmpty()) return

    var activeEpochId by remember(epochGroups.first().epochId) {
        mutableStateOf(epochGroups.first().epochId)
    }
    LaunchedEffect(selectedRoundKey, epochGroups) {
        val selectedEpoch = selectedRoundKey?.let { key ->
            rounds.firstOrNull { it.key == key }?.epochId
        }
        if (selectedEpoch != null && epochGroups.any { it.epochId == selectedEpoch }) {
            activeEpochId = selectedEpoch
        } else if (epochGroups.none { it.epochId == activeEpochId }) {
            activeEpochId = epochGroups.first().epochId
        }
    }

    val slices = remember(rounds, activeEpochId) {
        computeRoundContext2DBarSlices(rounds = rounds, epochId = activeEpochId)
    }
    if (slices.isEmpty()) return

    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (theme.night == night) {
        theme
    } else {
        remember(provider, night, theme.palette) {
            provider.resolveTokens(night = night, palette = theme.palette)
        }
    }
    val barPalette = remember(skinTokens, theme.colors.accent) {
        resolveRoundContextBarPalette(tokens = skinTokens, accent = theme.colors.accent)
    }
    val selectedSlice = remember(slices, selectedRoundKey) {
        selectedRoundKey?.let { key -> slices.firstOrNull { it.roundKey == key } }
    }
    val totalTokens = remember(slices) {
        slices.fold(0L) { acc, s -> safeAddTokens(acc, s.shares.totalTokens) }
    }
    val overviewBasis = remember(slices) {
        RoundCategoryBasis.combine(slices.map { it.shares.combinedBasis })
    }

    val context = LocalContext.current
    val density = LocalDensity.current
    val baseGapPx = remember(density) { with(density) { 1.5.dp.toPx() } }
    val minCellPx = remember(density) { with(density) { 4.dp.toPx() } }
    val selectionStrokePx = remember(density) { with(density) { 1.5.dp.toPx() } }
    val caretHalfWidthPx = remember(density) { with(density) { 3.5.dp.toPx() } }

    var barWidthPx by remember { mutableFloatStateOf(0f) }
    val columnLayouts = remember(slices, barWidthPx, baseGapPx, minCellPx) {
        computeRoundBarColumnRects(
            slices = slices,
            widthPx = barWidthPx,
            baseGapPx = baseGapPx,
            minCellWidthPx = minCellPx
        )
    }
    val selectedColumn = remember(columnLayouts, selectedSlice) {
        selectedSlice?.let { sel -> columnLayouts.firstOrNull { it.slice.roundKey == sel.roundKey } }
    }
    val caretPath = remember { Path() }

    val barShape = RoundedCornerShape(if (skinTokens.capabilities.floatingChrome) 9.dp else 6.dp)
    val chipShape = skinTokens.shapes.chip
    val barDesc = stringResource(R.string.chat_round_growth_bar_desc)

    HubGroupCard(night = night, theme = theme, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header row: loaded-turns title + chronological span indicator
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.chat_round_growth_title),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(chipShape)
                        .background(theme.colors.insetBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.chat_round_growth_direction,
                            slices.first().ordinal,
                            slices.last().ordinal
                        ),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.inkSecondary,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Compact compaction-epoch selector when loaded turns span multiple compaction cycles
            if (epochGroups.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(epochGroups, key = { it.epochId }) { group ->
                        val isActiveEpoch = group.epochId == activeEpochId
                        val epochLabel = if (group.isCurrentEpoch) {
                            stringResource(R.string.chat_round_epoch_current)
                        } else {
                            stringResource(R.string.chat_round_epoch_earlier, group.epochIndex - 1)
                        }
                        val pillBg = if (isActiveEpoch) {
                            theme.colors.accent.copy(alpha = if (night) 0.18f else 0.12f)
                        } else {
                            theme.colors.insetBg
                        }
                        val pillBorder = if (isActiveEpoch) {
                            theme.colors.accent.copy(alpha = if (night) 0.55f else 0.45f)
                        } else {
                            hubContainerBorderColor(night, theme)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clickable(role = Role.Tab) {
                                    if (activeEpochId != group.epochId) {
                                        activeEpochId = group.epochId
                                        if (selectedSlice != null && selectedSlice.epochId != group.epochId) {
                                            onSelectRound(null)
                                        }
                                    }
                                }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(pillBg)
                                    .border(if (isActiveEpoch) 1.dp else 0.6.dp, pillBorder, chipShape)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = epochLabel,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (isActiveEpoch) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isActiveEpoch) theme.colors.accent else theme.colors.inkSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            // 2D Multi-Turn Stacked Bar (X = Turn Growth, Y = User / Mid-turn Tool / Model Output)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                        .clip(barShape)
                        .onSizeChanged { barWidthPx = it.width.toFloat() }
                        .semantics { contentDescription = barDesc }
                        .pointerInput(columnLayouts, slices, selectedRoundKey) {
                            detectTapGestures { offset ->
                                val hit = if (columnLayouts.isNotEmpty()) {
                                    hitTestRoundBarColumns(columnLayouts, offset.x)
                                } else {
                                    val w = size.width.toFloat()
                                    if (w > 0f) hitTestRoundContext2DBar(slices, offset.x / w) else null
                                }
                                if (hit != null) {
                                    onSelectRound(if (hit.roundKey == selectedRoundKey) null else hit.roundKey)
                                }
                            }
                        }
                ) {
                    val h = size.height
                    drawRect(color = barPalette.trackBg)

                    for (col in columnLayouts) {
                        val slice = col.slice
                        val left = col.left
                        val colW = col.width
                        val isSelected = selectedSlice != null && slice.roundKey == selectedSlice.roundKey
                        val dimAlpha = if (selectedSlice == null || isSelected) 1f else 0.44f

                        if (!slice.hasMeasuredData) {
                            drawRect(
                                color = barPalette.emptySliceBg.copy(alpha = barPalette.emptySliceBg.alpha * dimAlpha),
                                topLeft = Offset(left, 0f),
                                size = Size(colW, h)
                            )
                        } else {
                            val uH = slice.shares.userFraction * h
                            val wH = slice.shares.writeFraction * h
                            val oH = (h - uH - wH).coerceAtLeast(0f)
                            var yCursor = 0f
                            if (uH > 0.25f) {
                                drawRect(
                                    color = barPalette.userColor(slice.isOddTurn).copy(alpha = dimAlpha),
                                    topLeft = Offset(left, yCursor),
                                    size = Size(colW, uH)
                                )
                                yCursor += uH
                            }
                            if (wH > 0.25f) {
                                drawRect(
                                    color = barPalette.writeColor(slice.isOddTurn).copy(alpha = dimAlpha),
                                    topLeft = Offset(left, yCursor),
                                    size = Size(colW, wH)
                                )
                                yCursor += wH
                            }
                            if (oH > 0.25f) {
                                drawRect(
                                    color = barPalette.outputColor(slice.isOddTurn).copy(alpha = dimAlpha),
                                    topLeft = Offset(left, yCursor),
                                    size = Size(colW, (h - yCursor).coerceAtLeast(0f))
                                )
                            }
                        }

                        if (isSelected) {
                            drawRect(
                                color = barPalette.selectionRing,
                                topLeft = Offset(left + selectionStrokePx * 0.5f, selectionStrokePx * 0.5f),
                                size = Size(
                                    (colW - selectionStrokePx).coerceAtLeast(1f),
                                    (h - selectionStrokePx).coerceAtLeast(1f)
                                ),
                                style = Stroke(width = selectionStrokePx)
                            )
                        }
                    }
                }

                // Subtle pointer caret directly underneath selected turn slice (reused Path, 0 DrawScope allocs)
                if (selectedSlice != null) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                    ) {
                        val centerX = selectedColumn?.centerX
                            ?: ((selectedSlice.startFraction + selectedSlice.widthFraction * 0.5f) * size.width)
                        caretPath.reset()
                        caretPath.moveTo(centerX, 0f)
                        caretPath.lineTo((centerX - caretHalfWidthPx).coerceAtLeast(0f), size.height)
                        caretPath.lineTo((centerX + caretHalfWidthPx).coerceAtMost(size.width), size.height)
                        caretPath.close()
                        drawPath(caretPath, barPalette.selectionRing.copy(alpha = 0.85f))
                    }
                }
            }

            // Selected turn readout or aggregate summary line (honest basis, maxLines = 2 for 360dp EN)
            val unknownWord = stringResource(R.string.chat_round_metric_unknown)
            val partialFmt: (String) -> String = { v -> context.getString(R.string.chat_round_partial_value, v) }
            val summaryText = if (selectedSlice != null) {
                stringResource(
                    R.string.chat_round_selected_summary,
                    selectedSlice.ordinal,
                    formatRoundCategoryMetric(selectedSlice.shares.userTokens, selectedSlice.shares.userBasis, partialFmt),
                    formatRoundCategoryMetric(selectedSlice.shares.writeTokens, selectedSlice.shares.writeBasis, partialFmt),
                    formatRoundCategoryMetric(selectedSlice.shares.outputTokens, selectedSlice.shares.outputBasis, partialFmt)
                )
            } else {
                val totalLabel = formatRoundCategoryMetric(
                    tokens = totalTokens,
                    basis = overviewBasis,
                    partialFormatter = partialFmt,
                    unknownLabel = unknownWord
                )
                stringResource(
                    R.string.chat_round_overview_summary,
                    slices.size,
                    totalLabel
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(if (skinTokens.capabilities.floatingChrome) 8.dp else 5.dp))
                    .background(if (selectedSlice != null) theme.colors.accent.copy(alpha = if (night) 0.14f else 0.09f) else theme.colors.insetBg)
                    .padding(horizontal = 8.dp, vertical = 4.5.dp)
            ) {
                Text(
                    text = summaryText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = if (selectedSlice != null) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selectedSlice != null) theme.colors.inkPrimary else theme.colors.inkSecondary,
                    style = TabularNumStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Compact 3-category legend unified with turn card labels
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                RoundLegendDot(barPalette.userEven, stringResource(R.string.chat_round_legend_user), theme.colors.inkSecondary)
                RoundLegendDot(barPalette.writeEven, stringResource(R.string.chat_round_legend_write), theme.colors.inkSecondary)
                RoundLegendDot(barPalette.outputEven, stringResource(R.string.chat_round_legend_output), theme.colors.inkSecondary)
            }
        }
    }
}

@Composable
private fun RoundLegendDot(color: Color, label: String, textColor: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            fontSize = 10.5.sp,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

private data class MiniBarSegment(val fraction: Float, val color: Color)

/**
 * Slim 6dp proportional 3-segment mini bar rendered inside each Turn Card so the User / Tool / Output
 * balance is immediately legible without reading walls of numbers (0 DrawScope allocations).
 */
@Composable
internal fun RoundTurnMiniStackedBar(
    round: UsageRound,
    isOddTurn: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier
) {
    val shares = remember(round) { extractRoundCategoryShares(round) }
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (theme.night == night) {
        theme
    } else {
        remember(provider, night, theme.palette) {
            provider.resolveTokens(night = night, palette = theme.palette)
        }
    }
    val palette = remember(skinTokens, theme.colors.accent) {
        resolveRoundContextBarPalette(tokens = skinTokens, accent = theme.colors.accent)
    }
    val segments = remember(shares, isOddTurn, palette) {
        buildList(3) {
            if (shares.userTokens > 0L) add(MiniBarSegment(shares.userFraction, palette.userColor(isOddTurn)))
            if (shares.writeTokens > 0L) add(MiniBarSegment(shares.writeFraction, palette.writeColor(isOddTurn)))
            if (shares.outputTokens > 0L) add(MiniBarSegment(shares.outputFraction, palette.outputColor(isOddTurn)))
        }
    }
    val density = LocalDensity.current
    val gapPx = remember(density) { with(density) { 1.25.dp.toPx() } }
    val desc = stringResource(R.string.chat_round_mini_bar_desc, round.ordinal)
    val barShape = if (skinTokens.capabilities.floatingChrome) CircleShape else RoundedCornerShape(3.dp)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(barShape)
            .semantics { contentDescription = desc }
    ) {
        val r = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = palette.trackBg, cornerRadius = r)
        if (segments.isEmpty()) return@Canvas

        val totalGap = gapPx * (segments.size - 1).coerceAtLeast(0)
        val usableW = (size.width - totalGap).coerceAtLeast(1f)
        var x = 0f
        for (idx in segments.indices) {
            val seg = segments[idx]
            val segW = if (idx == segments.lastIndex) {
                (size.width - x).coerceAtLeast(1f)
            } else {
                (usableW * seg.fraction).coerceAtLeast(2f)
            }
            drawRect(
                color = seg.color,
                topLeft = Offset(x, 0f),
                size = Size(segW, size.height)
            )
            x += segW + gapPx
        }
    }
}
