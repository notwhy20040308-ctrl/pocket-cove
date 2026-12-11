package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class RoundListEntry(val key: String, val round: UsageRound? = null, val epoch: RoundEpoch? = null)

internal fun roundListEntries(page: RoundUsagePage): List<RoundListEntry> {
    val epochs = page.epochs.associateBy { it.epochId }
    val boundaries = mutableSetOf<String>()
    val withRows = page.rounds.mapTo(mutableSetOf()) { it.epochId }
    fun RoundEpoch.isCompaction() = startedAt != null || inheritedTokens != null
    fun time(value: String?) = value?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val newestRound = page.rounds.firstOrNull()?.let { time(it.lastActiveAt) }
    return buildList {
        page.epochs.filter { epoch ->
            val startedAt = time(epoch.startedAt)
            epoch.epochId !in withRows && epoch.isCompaction() &&
                (page.rounds.isEmpty() || (newestRound != null && startedAt != null && startedAt > newestRound))
        }.sortedByDescending { time(it.startedAt) }.forEach { epoch ->
            add(RoundListEntry("epoch:${epoch.epochId}", epoch = epoch))
        }
        var previousEpoch: String? = null
        for (round in page.rounds) {
            if (previousEpoch != null && previousEpoch != round.epochId && boundaries.add(previousEpoch)) {
                val epoch = epochs[previousEpoch] ?: RoundEpoch(previousEpoch)
                add(RoundListEntry("epoch:${epoch.epochId}", epoch = epoch))
            }
            add(RoundListEntry(round.key, round = round))
            previousEpoch = round.epochId
        }
        val oldestVisible = previousEpoch?.let(epochs::get)
        if (oldestVisible != null && oldestVisible.isCompaction() && (page.next == null || page.rounds.last().ordinal == 1)) {
            add(RoundListEntry("epoch:${oldestVisible.epochId}", epoch = oldestVisible))
        }
    }
}

@Composable
internal fun rememberRoundFastScrollPreviews(
    hasOverview: Boolean,
    breakdown: CurrentWindowRoundBreakdown,
    archivedExpanded: Boolean,
    archivedEntries: List<RoundListEntry>
): List<FastScrollPreview> {
    val context = LocalContext.current
    val overviewTitle = stringResource(
        if (breakdown.isMainScope) R.string.chat_round_current_window_title
        else R.string.chat_round_subagent_usage_title
    )
    val baseShort = stringResource(R.string.chat_round_base_short)
    val baseTitle = stringResource(R.string.chat_round_base_title)
    val bufferShort = stringResource(R.string.chat_round_buffer_short)
    val bufferTitle = stringResource(R.string.chat_round_buffer_title)
    val noTitleText = stringResource(R.string.chat_round_no_title)
    val pendingShort = stringResource(R.string.chat_round_pending_short)
    val archivedBadgeText = stringResource(R.string.chat_round_archived_badge)
    val compactionLabel = stringResource(R.string.chat_round_compaction)
    return remember(
        hasOverview, breakdown, archivedExpanded, archivedEntries,
        overviewTitle, baseShort, baseTitle, bufferShort, bufferTitle,
        noTitleText, pendingShort, archivedBadgeText, compactionLabel, context
    ) {
        buildList {
            if (hasOverview) {
                add(
                    FastScrollPreview(
                        position = "100%",
                        title = overviewTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.currentOccupiedTokens)
                    )
                )
            }
            if (breakdown.baseTokens > 0L) {
                add(
                    FastScrollPreview(
                        position = baseShort,
                        title = baseTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.baseTokens)
                    )
                )
            }
            breakdown.activeTurns.forEach { turn ->
                val totalDetail = if (turn.pendingDispatch) {
                    pendingShort
                } else {
                    val compact = WorkbenchModels.formatTokensCompact(turn.windowTokens)
                    if (turn.basis == RoundCategoryBasis.ESTIMATED) "≈$compact" else compact
                }
                add(
                    FastScrollPreview(
                        position = "#${context.getString(R.string.chat_round_round_number, turn.round.ordinal)}",
                        title = turn.round.title.ifBlank { noTitleText },
                        detail = totalDetail
                    )
                )
            }
            if (breakdown.unattributedBufferTokens > 0L) {
                add(
                    FastScrollPreview(
                        position = bufferShort,
                        title = bufferTitle,
                        detail = WorkbenchModels.formatTokensCompact(breakdown.unattributedBufferTokens)
                    )
                )
            }
            if (breakdown.archivedRounds.isNotEmpty()) {
                add(
                    FastScrollPreview(
                        position = archivedBadgeText,
                        title = context.getString(R.string.chat_round_archived_header, breakdown.archivedRounds.size)
                    )
                )
                if (archivedExpanded) {
                    archivedEntries.forEach { entry ->
                        val round = entry.round
                        if (round != null) {
                            val shares = extractRoundCategoryShares(round)
                            val partialFmt: (String) -> String = { v -> context.getString(R.string.chat_round_partial_value, v) }
                            add(
                                FastScrollPreview(
                                    position = "#${context.getString(R.string.chat_round_round_number, round.ordinal)}",
                                    title = round.title.ifBlank { noTitleText },
                                    detail = formatRoundCategoryMetric(shares.totalTokens, shares.combinedBasis, partialFmt)
                                )
                            )
                        } else {
                            add(FastScrollPreview(position = archivedBadgeText, title = compactionLabel))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CurrentWindowOverviewCard(
    breakdown: CurrentWindowRoundBreakdown,
    palette: CurrentWindowBreakdownPalette,
    selectedKey: String?,
    onSelectSegment: (String) -> Unit,
    theme: UiSkinTokens,
    night: Boolean
) {
    val barShape = RoundedCornerShape(if (theme.capabilities.floatingChrome) 7.dp else 5.dp)
    val totalStr = WorkbenchModels.formatTokensCompact(breakdown.currentOccupiedTokens)
    val headlineStr = when {
        breakdown.contextWindowTokens != null && breakdown.windowUsedPercent != null -> stringResource(
            R.string.chat_round_window_total_of_limit,
            totalStr,
            WorkbenchModels.formatTokensCompact(breakdown.contextWindowTokens),
            String.format(Locale.US, "%.1f%%", breakdown.windowUsedPercent)
        )
        else -> stringResource(R.string.chat_round_window_total_only, totalStr)
    }

    val barMetrics = computeWindowOccupancyBarMetrics(
        usedTokens = breakdown.currentOccupiedTokens,
        windowTokens = breakdown.contextWindowTokens
    )
    val usedRatio = barMetrics?.usedRatio ?: 1f
    val trackBorder = if (!theme.capabilities.floatingChrome) theme.colors.divider else theme.colors.inkSecondary.copy(alpha = if (night) 0.24f else 0.18f)
    val hatchColor = if (!theme.capabilities.floatingChrome) theme.colors.divider.copy(alpha = 0.45f) else theme.colors.inkSecondary.copy(alpha = if (night) 0.12f else 0.09f)

    HubGroupCard(night = night, theme = theme) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(
                            if (breakdown.isMainScope) R.string.chat_round_current_window_title
                            else R.string.chat_round_subagent_usage_title
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = headlineStr,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = theme.colors.inkPrimary,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = stringResource(
                        if (breakdown.isMainScope) R.string.chat_round_dispatch_receipt_note
                        else R.string.chat_round_subagent_scope_note
                    ),
                    fontSize = 10.5.sp,
                    color = theme.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // True-to-window-limit stacked bar wrapped in a generous 44dp touch target (colored occupied on left, unused headroom on right)
            if (breakdown.barSegments.isNotEmpty()) {
                val barDesc = stringResource(R.string.chat_round_stacked_bar_desc)
                val density = LocalDensity.current
                val barGapPx = with(density) { 1.dp.toPx() }
                val minHairlinePx = with(density) { 1.5.dp.toPx() }
                val hatchStepPx = with(density) { 8.dp.toPx() }
                val hatchStrokePx = with(density) { 0.85.dp.toPx() }
                var barWidthPx by remember { mutableFloatStateOf(0f) }
                val latestSegments by rememberUpdatedState(breakdown.barSegments)
                val latestUsedRatio by rememberUpdatedState(usedRatio)
                val latestSelectedKey by rememberUpdatedState(selectedKey)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .semantics { contentDescription = barDesc }
                        .onSizeChanged { barWidthPx = it.width.toFloat() }
                        .pointerInput(Unit) {
                            detectTapGestures { tapOffset ->
                                val segs = latestSegments
                                val w = barWidthPx
                                if (segs.isEmpty() || w <= 0f) return@detectTapGestures
                                val occupiedW = (w * latestUsedRatio).coerceIn(minHairlinePx, w)
                                val x = tapOffset.x.coerceIn(0f, w)
                                if (x > occupiedW) {
                                    // Tapping unused headroom clears active segment highlight
                                    latestSelectedKey?.let { onSelectSegment(it) }
                                    return@detectTapGestures
                                }
                                var cursor = 0f
                                var hitKey = segs.last().key
                                for (idx in segs.indices) {
                                    val segW = (segs[idx].shareFraction * occupiedW).coerceAtLeast(minHairlinePx)
                                    val end = if (idx == segs.lastIndex) occupiedW else (cursor + segW)
                                    if (x <= end) {
                                        hitKey = segs[idx].key
                                        break
                                    }
                                    cursor = end
                                }
                                onSelectSegment(hitKey)
                            }
                        }
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(barShape)
                            .background(palette.trackBg)
                            .border(0.75.dp, trackBorder, barShape)
                    ) {
                        val occupiedW = (size.width * usedRatio).coerceIn(
                            if (usedRatio > 0f) minHairlinePx else 0f,
                            size.width
                        )
                        // Subtle diagonal micro-hatch over unused headroom
                        if (occupiedW < size.width - 2f) {
                            var hx = occupiedW - size.height
                            while (hx < size.width + size.height) {
                                val x1 = hx.coerceAtLeast(occupiedW)
                                val y1 = if (hx < occupiedW) (occupiedW - hx) else 0f
                                val x2 = (hx + size.height).coerceAtMost(size.width)
                                val y2 = size.height - ((hx + size.height - x2).coerceAtLeast(0f))
                                if (x2 > x1) {
                                    drawLine(
                                        color = hatchColor,
                                        start = Offset(x1, y1),
                                        end = Offset(x2, y2),
                                        strokeWidth = hatchStrokePx
                                    )
                                }
                                hx += hatchStepPx
                            }
                        }
                        val segs = breakdown.barSegments
                        val effectiveGap = if (occupiedW > segs.size * (minHairlinePx + barGapPx)) barGapPx else 0f
                        val totalGap = effectiveGap * (segs.size - 1).coerceAtLeast(0)
                        val availW = (occupiedW - totalGap).coerceAtLeast(1f)
                        var cursor = 0f
                        segs.forEachIndexed { idx, seg ->
                            val segColor = when (seg.kind) {
                                CurrentWindowSegmentKind.BASE -> palette.baseColor
                                CurrentWindowSegmentKind.TURN -> palette.turnColor(seg.colorIndex)
                                CurrentWindowSegmentKind.BUFFER -> palette.bufferColor
                            }
                            val isSelected = selectedKey == seg.key
                            val dimmed = selectedKey != null && !isSelected
                            val rawW = if (idx == segs.lastIndex) {
                                (occupiedW - cursor).coerceAtLeast(0f)
                            } else {
                                (seg.shareFraction * availW).coerceAtLeast(minHairlinePx).coerceAtMost((occupiedW - cursor).coerceAtLeast(0f))
                            }
                            if (rawW > 0f) {
                                drawRect(
                                    color = segColor.copy(alpha = if (dimmed) 0.42f else 0.96f),
                                    topLeft = Offset(cursor, 0f),
                                    size = Size(rawW, size.height)
                                )
                                cursor += rawW + effectiveGap
                            }
                        }
                    }
                }
            }

            // Compact summary legend
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (breakdown.baseTokens > 0L) {
                    LegendDotChip(
                        color = palette.baseColor,
                        text = "${stringResource(R.string.chat_round_base_short)} ${String.format(Locale.US, "%.0f%%", breakdown.basePercentOfWindow)}",
                        inkColor = theme.colors.inkSecondary
                    )
                }
                if (breakdown.activeTurns.isNotEmpty()) {
                    LegendDotChip(
                        color = palette.turnColor(0),
                        text = stringResource(R.string.chat_round_turns_legend, breakdown.activeTurns.size),
                        inkColor = theme.colors.inkSecondary
                    )
                }
                if (breakdown.unattributedBufferTokens > 0L) {
                    LegendDotChip(
                        color = palette.bufferColor,
                        text = "${stringResource(R.string.chat_round_buffer_short)} ${String.format(Locale.US, "%.0f%%", breakdown.unattributedBufferPercentOfWindow)}",
                        inkColor = theme.colors.inkSecondary
                    )
                }
                if (barMetrics != null && barMetrics.remainingTokens > 0L) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(palette.trackBg)
                                .border(1.dp, trackBorder, CircleShape)
                        )
                        Text(
                            text = stringResource(
                                R.string.chat_ctx_free_legend,
                                WorkbenchModels.formatTokensCompact(barMetrics.remainingTokens),
                                String.format(Locale.US, "%.0f%%", barMetrics.remainingPercent)
                            ),
                            fontSize = 10.5.sp,
                            color = theme.colors.inkSecondary,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendDotChip(color: Color, text: String, inkColor: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.size(6.5.dp).clip(CircleShape).background(color))
        Text(
            text = text,
            fontSize = 10.5.sp,
            color = inkColor,
            style = TabularNumStyle,
            maxLines = 1,
            softWrap = false
        )
    }
}
