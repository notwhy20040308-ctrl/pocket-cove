package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun ChronologicalProcessHeader(
    totalSteps: Int,
    muted: Color,
    windowRange: IntRange? = null,
    modifier: Modifier = Modifier,
    knownTotalSteps: Int? = totalSteps,
    hasAbsoluteOrdinals: Boolean = true,
    visibleSubwindowCount: Int? = null
) {
    if (totalSteps <= 0) return
    val label = when {
        knownTotalSteps != null && hasAbsoluteOrdinals -> when {
            windowRange != null && (windowRange.first > 1 || windowRange.last < knownTotalSteps) ->
                stringResource(R.string.chat_process_live_window_header, windowRange.first, windowRange.last, knownTotalSteps)
            totalSteps < knownTotalSteps ->
                stringResource(R.string.chat_process_observed_recent_header, totalSteps, knownTotalSteps)
            knownTotalSteps == 1 -> stringResource(R.string.chat_process_chronological_header_one)
            else -> stringResource(R.string.chat_process_chronological_header, knownTotalSteps)
        }
        visibleSubwindowCount != null && visibleSubwindowCount in 1 until totalSteps ->
            stringResource(R.string.chat_process_recent_subwindow_header, visibleSubwindowCount, totalSteps)
        totalSteps == 1 -> stringResource(R.string.chat_process_recent_window_header_one)
        else -> stringResource(R.string.chat_process_recent_window_header, totalSteps)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
    ) {
        Canvas(Modifier.size(11.dp)) {
            val sw = 1.35.dp.toPx()
            val cx = size.width * 0.50f
            drawLine(
                color = muted,
                start = Offset(cx, size.height * 0.14f),
                end = Offset(cx, size.height * 0.78f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            val arrow = Path().apply {
                moveTo(size.width * 0.24f, size.height * 0.54f)
                lineTo(cx, size.height * 0.82f)
                lineTo(size.width * 0.76f, size.height * 0.54f)
            }
            drawPath(arrow, muted, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = muted,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun TimelineStepBadge(
    stepLabel: String,
    visualState: TimelineStepVisualState,
    colors: TimelineNodeColors,
    nodeSize: Dp = 19.dp
) {
    val running = visualState == TimelineStepVisualState.RUNNING
    val motion = rememberVisibleDecorativeMotion(active = running)
    val haloAlphaState = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = 1300,
        initialValue = 0.16f,
        targetValue = 0.44f,
    )
    val isRange = stepLabel.length >= 3
    val badgeShape = if (isRange) RoundedCornerShape(nodeSize / 2) else CircleShape
    val boxSize = nodeSize + 5.dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(boxSize)
            .widthIn(min = boxSize)
            .graphicsLayer {}
            .then(motion.modifier)
            .drawBehind {
                val haloAlpha = haloAlphaState?.value ?: if (running) 0.28f else 0f
                if (haloAlpha > 0f) {
                    val radius = size.minDimension * 0.5f
                    drawCircle(
                        color = colors.haloColor.copy(alpha = haloAlpha * 0.42f),
                        radius = radius
                    )
                    drawCircle(
                        color = colors.haloColor.copy(alpha = haloAlpha),
                        radius = radius - 0.5.dp.toPx(),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(nodeSize)
                .widthIn(min = nodeSize)
                .clip(badgeShape)
                .background(colors.nodeFill)
                .border(0.9.dp, colors.nodeBorder, badgeShape)
                .padding(horizontal = if (isRange) 3.5.dp else 0.dp)
        ) {
            Text(
                text = stepLabel,
                fontSize = if (isRange) 7.5.sp else 9.5.sp,
                lineHeight = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = colors.numberInk,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

internal fun Modifier.timelineVerticalRail(
    railColor: Color,
    isFirst: Boolean,
    isLast: Boolean,
    railCenterX: Dp = 12.dp,
    nodeCenterY: Dp = 15.dp,
    nodeGapRadius: Dp = 10.5.dp
): Modifier = drawBehind {
    val cx = railCenterX.toPx()
    val strokePx = 1.dp.toPx()
    val centerY = nodeCenterY.toPx()
    val gap = nodeGapRadius.toPx()
    if (!isFirst) {
        val topEnd = (centerY - gap).coerceAtLeast(0f)
        if (topEnd > 0.5f) {
            drawLine(
                color = railColor,
                start = Offset(cx, 0f),
                end = Offset(cx, topEnd),
                strokeWidth = strokePx,
                cap = StrokeCap.Butt
            )
        }
    }
    if (!isLast) {
        val bottomStart = (centerY + gap).coerceAtMost(size.height)
        if (size.height - bottomStart > 0.5f) {
            drawLine(
                color = railColor,
                start = Offset(cx, bottomStart),
                end = Offset(cx, size.height),
                strokeWidth = strokePx,
                cap = StrokeCap.Butt
            )
        }
    }
}

@Composable
internal fun ToolOriginBadge(row: LiveToolActivity, ink: Color) {
    if (!row.isSubagent) return
    val label = row.subagentRole?.let { stringResource(R.string.chat_tool_subagent_badge_named, it) }
        ?: stringResource(R.string.chat_tool_subagent_badge)
    Text(
        label,
        modifier = Modifier
            .background(ink.copy(alpha = 0.07f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        color = ink,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun TimelineGroupSummaryRow(
    group: ChronologicalActivityGroup,
    open: Boolean,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    onToggle: () -> Unit
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val groupColors = resolveTimelineNodeColors(
        visualState = TimelineStepVisualState.COMPLETED,
        ink = ink,
        muted = muted,
        tokens = skinTokens
    )
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .timelineVerticalRail(
                railColor = groupColors.railColor,
                isFirst = group.isFirst,
                isLast = group.isLast && !open
            )
            .clickable(onClick = onToggle)
            .padding(top = 3.dp, bottom = 5.dp)
    ) {
        TimelineStepBadge(
            stepLabel = if (group.hasAbsoluteOrdinals) "${group.startStep}–${group.endStep}" else "×${group.rows.size}",
            visualState = TimelineStepVisualState.COMPLETED,
            colors = groupColors
        )
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ToolOriginBadge(group.rows.first(), ink)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (group.hasAbsoluteOrdinals) {
                        "#${group.startStep}–#${group.endStep} · ${localizedGroupLabel(group.rows)}"
                    } else {
                        localizedGroupLabel(group.rows)
                    },
                    color = ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (open) "\u25BE" else "\u25B8",
                    color = muted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

internal fun Modifier.subagentLinkSurface(tokens: UiSkinTokens): Modifier =
    if (!tokens.capabilities.floatingChrome) {
        val shape = RoundedCornerShape(4.dp)
        clip(shape).background(tokens.colors.insetBg, shape)
    } else {
        val shape = RoundedCornerShape(10.dp)
        val fill = resolveGlassMaterialSpec(
            GlassMaterialTier.INLAY_CONTROL,
            tokens.night,
            tokens.palette
        ).inlayFill
        clip(shape).glassInlay(fill, shape)
    }

internal fun Modifier.subagentLinkSurface(paper: Boolean, night: Boolean, palette: String): Modifier =
    subagentLinkSurface(
        BuiltInSkinsBootstrap.resolveSkinTokens(
            editorialSurface = paper,
            night = night,
            palette = palette
        )
    )

internal fun Modifier.timelineCardSideBorders(cardBg: Color, borderColor: Color): Modifier =
    fillMaxWidth()
        .background(cardBg)
        .drawBehind {
            val stroke = 0.85.dp.toPx()
            val half = stroke / 2f
            drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), stroke)
            drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), stroke)
        }
        .padding(horizontal = 15.dp)

@Composable
internal fun TimelineSectionHeaderContent(
    totalSteps: Int,
    ink: Color,
    muted: Color,
    dividerColor: Color,
    night: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    knownTotalSteps: Int? = totalSteps,
    hasAbsoluteOrdinals: Boolean = true,
    loadingFullTurn: Boolean = false,
    partialHint: Boolean = false,
) {
    val skinTokens = LocalUiSkinTokens.current
    val countPillShape = if (skinTokens.capabilities.floatingChrome) CircleShape else RoundedCornerShape(5.dp)
    val pillText = when {
        knownTotalSteps == null -> stringResource(R.string.chat_progress_recent_pill, totalSteps)
        totalSteps < knownTotalSteps -> "$totalSteps / $knownTotalSteps"
        else -> "$knownTotalSteps"
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.chat_progress_tool_activities),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            color = ink,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .clip(countPillShape)
                .background(muted.copy(alpha = if (night) 0.16f else 0.10f))
                .padding(horizontal = 7.5.dp, vertical = 2.dp)
        ) {
            Text(
                text = pillText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = muted,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
    }
    ChronologicalProcessHeader(
        totalSteps = totalSteps,
        muted = muted,
        knownTotalSteps = knownTotalSteps,
        hasAbsoluteOrdinals = hasAbsoluteOrdinals
    )
    if (loadingFullTurn) {
        Text(
            text = stringResource(R.string.chat_progress_loading_full_turn),
            fontSize = 10.5.sp,
            color = muted,
            modifier = Modifier.padding(top = 1.dp)
        )
    } else if (partialHint) {
        Text(
            text = stringResource(R.string.chat_progress_partial_hint),
            fontSize = 10.5.sp,
            color = muted,
            modifier = Modifier.padding(top = 1.dp)
        )
    }
    HorizontalDivider(
        color = dividerColor,
        thickness = 0.6.dp,
        modifier = Modifier.padding(top = 4.dp)
    )
}
