package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class LiveToolPreviewWindow(
    val totalSteps: Int,
    val startStep: Int,
    val endStep: Int,
    val steps: List<IndexedActivityStep>,
    val knownTotalSteps: Int? = totalSteps.takeIf { it > 0 },
    val hasAbsoluteOrdinals: Boolean = true,
    val windowCount: Int = totalSteps
)

internal fun resolveLiveToolPreviewWindow(
    effectiveTools: List<LiveToolActivity>,
    maxVisible: Int = 3,
    observedActivityCount: Int? = null,
    allowImplicitOrdinals: Boolean = true
): LiveToolPreviewWindow {
    if (effectiveTools.isEmpty()) {
        return LiveToolPreviewWindow(
            totalSteps = 0,
            startStep = 0,
            endStep = 0,
            steps = emptyList(),
            knownTotalSteps = observedActivityCount?.takeIf { it > 0 },
            hasAbsoluteOrdinals = allowImplicitOrdinals,
            windowCount = 0
        )
    }
    val allSteps = buildChronologicalSteps(effectiveTools, allowImplicitOrdinals = allowImplicitOrdinals)
    val startIdx = (allSteps.size - maxVisible.coerceAtLeast(1)).coerceAtLeast(0)
    val window = allSteps.drop(startIdx).mapIndexed { localIdx, step ->
        step.copy(
            isFirst = localIdx == 0,
            isLast = localIdx == (allSteps.size - startIdx - 1)
        )
    }
    val windowMeta = resolveActivityWindowMeta(
        activities = effectiveTools,
        observedActivityCount = observedActivityCount,
        hasCompleteTurnSource = allowImplicitOrdinals && observedActivityCount == null &&
            effectiveTools.none { it.activityOrdinal != null }
    )
    val resolvedTotal = windowMeta.knownTotalCount ?: allSteps.size
    return LiveToolPreviewWindow(
        totalSteps = resolvedTotal,
        startStep = window.first().stepNumber,
        endStep = window.last().stepNumber,
        steps = window,
        knownTotalSteps = windowMeta.knownTotalCount,
        hasAbsoluteOrdinals = windowMeta.hasAbsoluteOrdinals,
        windowCount = allSteps.size
    )
}

@NonRestartableComposable
@Composable
internal fun RunProgressActivityPreview(
    effectiveSteps: List<RunProgressModels.RunStepItem>,
    subagents: List<RunProgressModels.RunSubagentItem>,
    changes: RunProgressModels.RunChanges?,
    effectiveTools: List<LiveToolActivity>,
    nowMs: Long,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onOpenFullSheet: () -> Unit,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    palette: String = "mint",
    observedActivityCount: Int? = null
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skin = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val editorial = !skin.capabilities.floatingChrome
    val cardBg = if (editorial) skin.colors.badgeBacking else skin.colors.cardBg
    val cardBorder = if (editorial) skin.colors.divider else glassEdge
    val pillShape = if (editorial) RoundedCornerShape(6.dp) else CircleShape
    val cardShape = RoundedCornerShape(if (editorial) 6.dp else 10.dp)
    val doneTone = skin.colors.live
    val failTone = skin.colors.danger

    // C. Steps Checklist
    if (effectiveSteps.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            effectiveSteps.forEach { step ->
                val (glyph, col) = when {
                    step.isDone -> "\u2713" to doneTone
                    step.isInProgress -> "\u25CF" to accent
                    step.isFailed -> "\u2715" to failTone
                    step.isSkipped -> "\u2013" to inkSub
                    else -> "\u25CB" to inkSub
                }
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenFullSheet)
                ) {
                    if (step.isInProgress) RuntimeIndicator(col, true, modifier = Modifier.padding(top = 2.dp))
                    else Text(glyph, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = col)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = step.title,
                        fontSize = 11.5.sp,
                        fontWeight = if (step.isInProgress) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (step.isDone || step.isSkipped) inkSub else inkMain,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.5.sp
                    )
                }
            }
        }
    }

    // D. Concurrent Subagents Pills
    if (subagents.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(subagents, key = { it.id }) { sub ->
                val col = if (sub.isWorking) accent else inkSub
                val subElapsed = if (sub.isWorking) RunProgressModels.formatElapsedCompact(sub.startedAt, nowMs) else ""
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(pillShape)
                        .background(cardBg)
                        .border(0.7.dp, cardBorder, pillShape)
                        .clickable(onClick = onOpenFullSheet)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    RuntimeIndicator(col, sub.isWorking)
                    Text(
                        text = if (subElapsed.isNotEmpty()) "${sub.label} \u00B7 $subElapsed" else sub.label,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkMain,
                        maxLines = 1
                    )
                }
            }
        }
    }

    // D2. Compact Changes Pill
    if (changes != null) {
        val chipLabel = changes.summaryChipLabel()
        if (chipLabel.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(cardBg)
                    .border(0.7.dp, cardBorder, cardShape)
                    .clickable(onClick = onOpenFullSheet)
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text(chipLabel, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = inkMain, modifier = Modifier.weight(1f))
                Text("\u203A", fontSize = 13.sp, color = inkSub)
            }
        }
    }

    // E. Recent 3 Tool Activities in chronological downward order (#1 -> #3 / #5 -> #7; active frontier at bottom)
    if (effectiveTools.isNotEmpty()) {
        val window = remember(effectiveTools, observedActivityCount) {
            resolveLiveToolPreviewWindow(
                effectiveTools = effectiveTools,
                maxVisible = 3,
                observedActivityCount = observedActivityCount,
                allowImplicitOrdinals = false
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            ChronologicalProcessHeader(
                totalSteps = window.windowCount,
                muted = inkSub,
                windowRange = if (window.hasAbsoluteOrdinals) window.startStep..window.endStep else null,
                modifier = Modifier.padding(bottom = 5.dp),
                knownTotalSteps = window.knownTotalSteps,
                hasAbsoluteOrdinals = window.hasAbsoluteOrdinals,
                visibleSubwindowCount = window.steps.size
            )
            window.steps.forEach { step ->
                val t = step.activity
                val visualState = resolveTimelineStepVisualState(t.state, t.exitCode, historical = false)
                val nodeColors = resolveTimelineNodeColors(
                    visualState = visualState,
                    ink = inkMain,
                    muted = inkSub,
                    tokens = skin
                )
                val stLabel = localizedToolActivityStatus(t, historical = false)
                val dur = RunProgressModels.formatDurationCompact(t.durationMs)
                val badgeText = listOf(stLabel, dur).filter(String::isNotBlank).joinToString(" \u00B7 ")
                val stCol = when (visualState) {
                    TimelineStepVisualState.FAILED -> nodeColors.statusBadgeColor
                    TimelineStepVisualState.RUNNING -> nodeColors.statusBadgeColor
                    TimelineStepVisualState.COMPLETED -> if (t.exitCode == 0) nodeColors.statusBadgeColor else inkSub
                    TimelineStepVisualState.PENDING -> inkSub
                }
                val title = t.detailSummary.ifBlank { t.name }
                val subtitle = filterRedundantToolSubtitle(t.summary, t.state, t.exitCode)
                    ?.takeIf { it != title }

                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxWidth()
                        .timelineVerticalRail(
                            railColor = nodeColors.railColor,
                            isFirst = step.isFirst,
                            isLast = step.isLast,
                            railCenterX = 11.5.dp,
                            nodeCenterY = 13.5.dp,
                            nodeGapRadius = 10.dp
                        )
                        .clickable(onClick = onOpenFullSheet)
                        .padding(top = 2.dp, bottom = if (step.isLast) 1.dp else 5.dp)
                ) {
                    TimelineStepBadge(
                        stepLabel = step.absoluteOrdinal?.toString() ?: "\u2022",
                        visualState = visualState,
                        colors = nodeColors,
                        nodeSize = 18.dp
                    )
                    Spacer(Modifier.width(7.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(1.5.dp)
                    ) {
                        ToolOriginBadge(t, inkMain)
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = title,
                                fontSize = 11.5.sp,
                                fontWeight = if (visualState == TimelineStepVisualState.RUNNING) FontWeight.Bold else FontWeight.SemiBold,
                                color = inkMain,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 15.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (badgeText.isNotEmpty()) {
                                Text(
                                    text = badgeText,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = stCol,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        t.subagentLink?.let { link ->
                            SubagentLinkRow(link, inkMain, inkSub, !skin.capabilities.floatingChrome, night, palette)
                        }
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                fontSize = 10.5.sp,
                                color = inkSub,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
