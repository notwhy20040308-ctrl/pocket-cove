package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContextBucketsTabContent(
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    loading: Boolean,
    error: String?,
    night: Boolean,
    palette: String
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val dividerCol = hubDividerColor(night, theme)
    val pillShape = if (theme.paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val barShape = if (theme.paper) RoundedCornerShape(5.dp) else ContinuousRoundedRectangle(7.dp)
    val buckets = telemetry?.buckets
    var showZeroBuckets by remember { mutableStateOf(false) }
    var expandedKeys by remember(telemetry?.sessionId) { mutableStateOf(setOf<String>()) }

    HubGroupCard(night = night, theme = theme) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
            when {
                loading && buckets == null -> {
                    Text(stringResource(R.string.chat_ctx_loading), fontSize = 12.sp, color = inkSub)
                }
                buckets == null -> {
                    Text(
                        text = error ?: stringResource(R.string.chat_ctx_unavailable),
                        fontSize = 12.sp,
                        color = if (error != null) (if (theme.paper) JournalPaper.warn(night) else DreamColors.Warn) else inkSub
                    )
                }
                buckets.status == WorkbenchModels.ObservationStatus.UNSUPPORTED -> {
                    Text(stringResource(R.string.chat_ctx_unsupported), fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
                }
                buckets.items.isEmpty() -> {
                    Text(stringResource(R.string.chat_ctx_empty), fontSize = 12.sp, color = inkSub)
                }
                else -> {
                    val aligned = buckets.alignedToTokens ?: buckets.items.sumOf { it.tokens }
                    val winPct = buckets.windowTokens?.takeIf { it > 0L }?.let {
                        ((aligned.toDouble() / it.toDouble()) * 100.0).coerceIn(0.0, 100.0)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.chat_ctx_window_title),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = inkMain
                            )
                            val alignedStr = WorkbenchModels.formatTokensCompact(aligned)
                            val capLine = when {
                                buckets.windowTokens != null && winPct != null -> stringResource(
                                    R.string.chat_ctx_total_of_window_pct,
                                    alignedStr,
                                    WorkbenchModels.formatTokensCompact(buckets.windowTokens),
                                    String.format(Locale.US, "%.1f%%", winPct)
                                )
                                buckets.windowTokens != null -> stringResource(
                                    R.string.chat_ctx_total_of_window,
                                    alignedStr,
                                    WorkbenchModels.formatTokensCompact(buckets.windowTokens)
                                )
                                else -> stringResource(R.string.chat_ctx_total_only, alignedStr)
                            }
                            Text(
                                text = capLine,
                                fontSize = 11.5.sp,
                                color = inkSub,
                                style = TabularNumStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (buckets.postCompactionInherited) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background(accent.copy(alpha = 0.14f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.chat_ctx_post_compaction),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    // True-to-window-limit horizontal stacked bar (colored used segments on left, recessed unused headroom on right)
                    val positiveItems = buckets.items.filter { it.tokens > 0L }.sortedByDescending { it.tokens }
                    val zeroItems = buckets.items.filter { it.tokens <= 0L }
                    val sumTokens = positiveItems.sumOf { it.tokens }.coerceAtLeast(1L)
                    val barMetrics = computeWindowOccupancyBarMetrics(aligned, buckets.windowTokens)
                    val usedRatio = barMetrics?.usedRatio ?: 1f
                    if (positiveItems.isNotEmpty()) {
                        val barDesc = stringResource(R.string.chat_ctx_bar_desc)
                        val trackBg = if (theme.paper) JournalPaper.inset(night) else inkSub.copy(alpha = if (night) 0.11f else 0.08f)
                        val trackBorder = if (theme.paper) JournalPaper.rule(night) else inkSub.copy(alpha = if (night) 0.24f else 0.18f)
                        val hatchColor = if (theme.paper) JournalPaper.rule(night).copy(alpha = 0.45f) else inkSub.copy(alpha = if (night) 0.12f else 0.09f)
                        val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
                        val minSegPx = with(androidx.compose.ui.platform.LocalDensity.current) { 1.5.dp.toPx() }
                        val hatchStepPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
                        val hatchStrokePx = with(androidx.compose.ui.platform.LocalDensity.current) { 0.85.dp.toPx() }
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            androidx.compose.foundation.Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(14.dp)
                                    .clip(barShape)
                                    .background(trackBg)
                                    .border(0.75.dp, trackBorder, barShape)
                                    .semantics { contentDescription = barDesc }
                            ) {
                                val occupiedW = (size.width * usedRatio).coerceIn(
                                    if (usedRatio > 0f) minSegPx else 0f,
                                    size.width
                                )
                                // Subtle diagonal micro-hatch over unused capacity so free headroom reads unmistakably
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
                                                start = androidx.compose.ui.geometry.Offset(x1, y1),
                                                end = androidx.compose.ui.geometry.Offset(x2, y2),
                                                strokeWidth = hatchStrokePx
                                            )
                                        }
                                        hx += hatchStepPx
                                    }
                                }
                                val effectiveGap = if (occupiedW > positiveItems.size * (minSegPx + gapPx)) gapPx else 0f
                                val totalGap = effectiveGap * (positiveItems.size - 1).coerceAtLeast(0)
                                val availW = (occupiedW - totalGap).coerceAtLeast(1f)
                                var cursor = 0f
                                positiveItems.forEachIndexed { idx, item ->
                                    val share = item.tokens.toFloat() / sumTokens.toFloat()
                                    val segW = if (idx == positiveItems.lastIndex) {
                                        (occupiedW - cursor).coerceAtLeast(0f)
                                    } else {
                                        (share * availW).coerceAtLeast(minSegPx).coerceAtMost((occupiedW - cursor).coerceAtLeast(0f))
                                    }
                                    if (segW > 0f) {
                                        drawRect(
                                            color = bucketColor(item.key, accent),
                                            topLeft = androidx.compose.ui.geometry.Offset(cursor, 0f),
                                            size = androidx.compose.ui.geometry.Size(segW, size.height)
                                        )
                                        cursor += segW + effectiveGap
                                    }
                                }
                            }
                            // Compact readable legend for top buckets + unused headroom
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                positiveItems.take(4).forEach { item ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.5.dp)
                                                .clip(CircleShape)
                                                .background(bucketColor(item.key, accent))
                                        )
                                        Text(
                                            text = "${localizedBucketLabel(item.key, item.label)} ${String.format(Locale.US, "%.0f%%", item.percent)}",
                                            fontSize = 10.5.sp,
                                            color = inkSub,
                                            style = TabularNumStyle,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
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
                                                .background(trackBg)
                                                .border(1.dp, trackBorder, CircleShape)
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.chat_ctx_free_legend,
                                                WorkbenchModels.formatTokensCompact(barMetrics.remainingTokens),
                                                String.format(Locale.US, "%.0f%%", barMetrics.remainingPercent)
                                            ),
                                            fontSize = 10.5.sp,
                                            color = inkSub,
                                            style = TabularNumStyle,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = dividerCol, thickness = 0.6.dp)

                    val visibleItems = if (showZeroBuckets) positiveItems + zeroItems else positiveItems
                    val childShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(10.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        visibleItems.forEach { item ->
                            val col = bucketColor(item.key, accent)
                            val nonZeroChildren = item.children.filter { it.tokens > 0L }.sortedByDescending { it.tokens }
                            val hasChildren = nonZeroChildren.isNotEmpty()
                            val isExpanded = item.key in expandedKeys
                            Column(
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (hasChildren) {
                                            Modifier
                                                .clip(childShape)
                                                .clickable {
                                                    expandedKeys = if (isExpanded) expandedKeys - item.key else expandedKeys + item.key
                                                }
                                                .padding(vertical = 2.dp)
                                        } else Modifier
                                    )
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(col))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = localizedBucketLabel(item.key, item.label),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (item.tokens > 0L) inkMain else inkSub,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (hasChildren) {
                                        Text(
                                            text = if (isExpanded) {
                                                stringResource(R.string.chat_ctx_collapse_children)
                                            } else {
                                                stringResource(R.string.chat_ctx_expand_children, nonZeroChildren.size)
                                            },
                                            fontSize = 10.sp,
                                            color = accent,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(end = 8.dp)
                                        )
                                    }
                                    Text(
                                        text = WorkbenchModels.formatTokensCompact(item.tokens),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (item.tokens > 0L) inkMain else inkSub,
                                        style = TabularNumStyle,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = String.format(Locale.US, "%.1f%%", item.percent),
                                        fontSize = 11.sp,
                                        color = inkSub,
                                        style = TabularNumStyle,
                                        textAlign = TextAlign.End,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.widthIn(min = 42.dp)
                                    )
                                }
                                // Subtle per-bucket proportion bar
                                if (item.tokens > 0L) {
                                    val barFill = (item.tokens.toFloat() / sumTokens.toFloat()).coerceIn(0.02f, 1f)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(ContinuousCapsule)
                                            .background(inkSub.copy(alpha = 0.10f))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(barFill)
                                                .fillMaxHeight()
                                                .clip(ContinuousCapsule)
                                                .background(col.copy(alpha = 0.85f))
                                        )
                                    }
                                }
                                // Expandable child buckets (e.g. tools_schema -> built-in / MCP tools)
                                val reduceMotion = LocalReduceMotion.current
                                AnimatedVisibility(
                                    visible = hasChildren && isExpanded,
                                    enter = if (reduceMotion) EnterTransition.None else expandVertically(tween(180)) + fadeIn(tween(150)),
                                    exit = if (reduceMotion) ExitTransition.None else shrinkVertically(tween(150)) + fadeOut(tween(120))
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, top = 2.dp)
                                            .clip(childShape)
                                            .background(theme.insetBg)
                                            .border(0.6.dp, dividerCol, childShape)
                                            .padding(horizontal = 10.dp, vertical = 7.dp)
                                    ) {
                                        nonZeroChildren.forEach { child ->
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(
                                                    text = child.label,
                                                    fontSize = 11.sp,
                                                    color = inkSub,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    text = WorkbenchModels.formatTokensCompact(child.tokens),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = inkMain,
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
                    }

                    if (zeroItems.isNotEmpty()) {
                        Text(
                            text = if (showZeroBuckets) {
                                stringResource(R.string.chat_ctx_hide_zero_buckets)
                            } else {
                                stringResource(R.string.chat_ctx_show_zero_buckets, zeroItems.size)
                            },
                            fontSize = 11.sp,
                            color = inkSub,
                            modifier = Modifier
                                .clip(pillShape)
                                .clickable { showZeroBuckets = !showZeroBuckets }
                                .padding(vertical = 2.dp)
                        )
                    }

                    Text(
                        text = stringResource(R.string.chat_ctx_estimate_footnote),
                        fontSize = 10.5.sp,
                        color = inkSub.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}
