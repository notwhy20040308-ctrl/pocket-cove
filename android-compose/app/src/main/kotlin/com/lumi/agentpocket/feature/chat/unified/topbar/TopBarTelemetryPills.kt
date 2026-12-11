package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun TopBarModelSelectorPill(
    modelBadge: String,
    modelFontSize: TextUnit,
    canSwitchModel: Boolean,
    pillHeight: Dp,
    description: String,
    tokens: UiSkinTokens,
    horizontalPadding: Dp,
    maxWidth: Dp = Dp.Unspecified,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = pillHeight)
            .then(if (maxWidth != Dp.Unspecified) Modifier.widthIn(max = maxWidth) else Modifier)
            .clip(tokens.shapes.chip)
            .semantics { contentDescription = description }
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
    ) {
        SculptedStarburstIcon(
            tint = tokens.colors.inkSecondary,
            modifier = Modifier.size(10.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = modelBadge,
            fontSize = modelFontSize,
            lineHeight = 14.sp,
            letterSpacing = (-0.15).sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (canSwitchModel) {
            Spacer(Modifier.width(2.dp))
            Text(
                text = "\u25BE",
                fontSize = 9.5.sp,
                lineHeight = 14.sp,
                color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
internal fun TopBarSecondaryStatusBadges(
    state: ChatProjection,
    session: SessionProjection,
    tokens: UiSkinTokens,
    subagents: SubagentCounts,
    secondarySessionRunning: Boolean,
    showPermissionShield: Boolean,
    showSubagentBadge: Boolean,
    goalModeActive: Boolean,
    compactGoalBadge: Boolean,
    showScheduledTasksBadge: Boolean,
    scheduledTaskSummary: ScheduleCountSummary,
    pillHeight: Dp,
    inlineWithDividers: Boolean,
    onOpenPermissions: (() -> Unit)?,
    onOpenSubagents: () -> Unit,
    onOpenGoalStatus: (() -> Unit)?,
    onOpenContextPanel: () -> Unit,
    onOpenScheduledTasks: (() -> Unit)?,
) {
    val paperChrome = !tokens.capabilities.floatingChrome
    val night = tokens.night
    val palette = tokens.palette
    val inkMain = tokens.colors.inkPrimary
    val telemetry = state.sessionTelemetry
    val ctx = state.sessionContext

    if (showPermissionShield && onOpenPermissions != null) {
        if (inlineWithDividers) UnifiedTelemetryVerticalRule(tokens = tokens)
        ChatHeaderPermissionShieldButton(
            session = session,
            environment = telemetry?.environment ?: ctx?.environment,
            online = state.connMeta.online,
            paper = paperChrome,
            night = night,
            palette = palette,
            pillHeight = pillHeight,
            onClick = onOpenPermissions,
        )
    }

    if (showSubagentBadge) {
        val subagentHierarchy = resolveSubagentIconHierarchy(session)
        val subagentSurface = SubagentRatioDisplay.resolveSurfaceSpec(
            counts = subagents,
            night = night,
            paper = paperChrome,
            ink = inkMain,
            secondarySessionRunning = secondarySessionRunning,
        )
        val isLeafSubagentIconOnly = subagentHierarchy == SubagentIconHierarchy.SECONDARY && subagents.total == 0
        val badgeHorizontalPadding = SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(
            hasActiveEmphasis = subagentSurface.hasActiveEmphasis,
            isIconOnly = isLeafSubagentIconOnly,
            paper = paperChrome,
        ).dp
        if (inlineWithDividers) UnifiedTelemetryVerticalRule(tokens = tokens)
        SubagentRatioText(
            counts = subagents,
            night = night,
            ink = inkMain,
            paper = paperChrome,
            fontFamily = tokens.typography.metaFont,
            hierarchy = subagentHierarchy,
            secondarySessionRunning = secondarySessionRunning,
            modifier = Modifier
                .heightIn(min = pillHeight)
                .clip(tokens.shapes.chip)
                .then(
                    if (subagentSurface.containerFill.alpha > 0f) {
                        Modifier.background(subagentSurface.containerFill)
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (subagentSurface.borderWidthDp > 0f) {
                        Modifier.border(
                            width = subagentSurface.borderWidthDp.dp,
                            color = subagentSurface.borderColor,
                            shape = tokens.shapes.chip,
                        )
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onOpenSubagents)
                .padding(horizontal = badgeHorizontalPadding),
        )
    }

    if (goalModeActive) {
        if (inlineWithDividers) UnifiedTelemetryVerticalRule(tokens = tokens)
        GoalTopStatusBadge(
            paper = paperChrome,
            night = night,
            pillHeight = pillHeight,
            compactIconOnly = inlineWithDividers && compactGoalBadge,
            onClick = onOpenGoalStatus ?: onOpenContextPanel,
        )
    }

    if (showScheduledTasksBadge && onOpenScheduledTasks != null) {
        if (inlineWithDividers) UnifiedTelemetryVerticalRule(tokens = tokens)
        ScheduledTasksTopBadge(
            summary = scheduledTaskSummary,
            stale = state.scheduledTasks?.stale == true,
            paper = paperChrome,
            night = night,
            pillHeight = pillHeight,
            onClick = onOpenScheduledTasks,
        )
    }
}

internal data class TopBarContextAlertDotSpec(
    val showDot: Boolean,
    val isDanger: Boolean,
)

/**
 * Resolves whether the top-bar context percentage pill (`○ 100%`) shows an alert dot (v3.1 Phase 2a).
 * Under default [UiVisualPolicy.contextNeutralOnly] = true, never displays an amber/red alarm dot.
 */
internal fun resolveTopBarContextAlertDot(
    ctxHasData: Boolean,
    ctxPct: Double?,
    ctxColor: Color,
    ctxElevated: Boolean,
    hasAnyAlert: Boolean,
    hasDangerAlert: Boolean,
    warnColor: Color,
    dangerColor: Color,
    compactPadIsland: Boolean = false,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): TopBarContextAlertDotSpec {
    if (visualPolicy.contextNeutralOnly || compactPadIsland || !ctxHasData || ctxPct == null) {
        return TopBarContextAlertDotSpec(showDot = false, isDanger = false)
    }
    if (ctxPct >= CONTEXT_DANGER_THRESHOLD_PCT && (ctxElevated || ctxColor == dangerColor || hasDangerAlert)) {
        return TopBarContextAlertDotSpec(showDot = true, isDanger = true)
    }
    if (ctxPct >= CONTEXT_WARN_THRESHOLD_PCT && (ctxColor == warnColor || ctxColor == dangerColor || hasAnyAlert)) {
        return TopBarContextAlertDotSpec(showDot = true, isDanger = hasDangerAlert || ctxColor == dangerColor)
    }
    return TopBarContextAlertDotSpec(showDot = false, isDanger = false)
}

@Composable
internal fun TopBarContextStatusPill(
    ctxHasData: Boolean,
    ctxPct: Double?,
    ctxLabel: String,
    ctxColor: Color,
    ctxRingColor: Color,
    ctxElevated: Boolean,
    hasAnyAlert: Boolean,
    hasDangerAlert: Boolean,
    stripSurface: ChatTopSummaryStripSurfaceSpec,
    compactPadIsland: Boolean,
    pillHeight: Dp,
    description: String,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
) {
    val horizontalPadding = if (compactPadIsland) {
        4.dp
    } else {
        ChatTopBarMetrics.resolveGlassContextPillHorizontalPaddingDp(
            ctxElevated = ctxElevated,
            ctxHasData = ctxHasData,
        ).dp
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .heightIn(min = pillHeight)
            .widthIn(min = if (ctxHasData) 0.dp else 32.dp)
            .clip(tokens.shapes.chip)
            .then(
                if (stripSurface.contextContainerFill.alpha > 0f) {
                    Modifier.background(stripSurface.contextContainerFill)
                } else {
                    Modifier
                },
            )
            .then(
                if (!compactPadIsland && stripSurface.contextBorderWidthDp > 0f) {
                    Modifier.border(
                        width = stripSurface.contextBorderWidthDp.dp,
                        color = stripSurface.contextBorderColor,
                        shape = tokens.shapes.chip,
                    )
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = description }
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
    ) {
        if (ctxHasData && ctxPct != null) {
            val sweep = ((ctxPct / 100.0).toFloat().coerceIn(0f, 1f)) * 360f
            val trackColor = if (tokens.capabilities.showEditorialDoubleRules) {
                tokens.colors.divider
            } else {
                ctxRingColor.copy(alpha = 0.22f)
            }
            Canvas(modifier = Modifier.size(11.5.dp)) {
                val strokeW = (if (!compactPadIsland && tokens.capabilities.showEditorialDoubleRules) 1.6.dp else 1.9.dp).toPx()
                if (compactPadIsland) {
                    drawCircle(color = trackColor, style = Stroke(width = strokeW))
                    drawArc(
                        color = ctxRingColor,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round),
                    )
                } else {
                    val inset = strokeW / 2f
                    val arcSize = Size(size.width - strokeW, size.height - strokeW)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round),
                    )
                    if (sweep > 0f) {
                        drawArc(
                            color = ctxRingColor,
                            startAngle = -90f,
                            sweepAngle = sweep.coerceAtLeast(10f),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round),
                        )
                    }
                }
            }
            Text(
                text = ctxLabel,
                fontSize = 10.5.sp,
                lineHeight = if (compactPadIsland) 13.sp else 14.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = ctxColor,
                maxLines = 1,
                softWrap = false,
                style = if (compactPadIsland) TextStyle.Default else TextStyle(fontFeatureSettings = "tnum"),
            )
        } else if (compactPadIsland) {
            Text(
                text = stringResource(R.string.chat_topbar_session_status),
                fontSize = 10.5.sp,
                fontFamily = tokens.typography.metaFont,
                color = tokens.colors.inkSecondary,
                maxLines = 1,
            )
        } else {
            Canvas(modifier = Modifier.size(14.dp)) {
                val sw = 1.5.dp.toPx()
                val pulse = Path().apply {
                    moveTo(size.width * 0.08f, size.height * 0.54f)
                    lineTo(size.width * 0.28f, size.height * 0.54f)
                    lineTo(size.width * 0.42f, size.height * 0.20f)
                    lineTo(size.width * 0.58f, size.height * 0.80f)
                    lineTo(size.width * 0.72f, size.height * 0.44f)
                    lineTo(size.width * 0.92f, size.height * 0.44f)
                }
                drawPath(
                    path = pulse,
                    color = ctxColor,
                    style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        val visualPolicy = UiVisualPolicy.DEFAULT
        val alertDot = resolveTopBarContextAlertDot(
            ctxHasData = ctxHasData,
            ctxPct = ctxPct,
            ctxColor = ctxColor,
            ctxElevated = ctxElevated,
            hasAnyAlert = hasAnyAlert,
            hasDangerAlert = hasDangerAlert,
            warnColor = tokens.colors.warn,
            dangerColor = tokens.colors.danger,
            compactPadIsland = compactPadIsland,
            visualPolicy = visualPolicy,
        )
        if (alertDot.showDot) {
            val alertColor = if (alertDot.isDanger) tokens.colors.danger else tokens.colors.warn
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(alertColor),
            )
        }
    }
}
