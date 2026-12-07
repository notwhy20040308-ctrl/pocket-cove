package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class ScheduledTasksVisualSpec(
    val paper: Boolean,
    val accent: Color,
    val badgeFill: Color,
    val badgeBorder: Color,
    val badgeBorderWidthDp: Float,
    val labelColor: Color,
    val cornerRadiusDp: Float
)

/**
 * Cool slate-teal / cyan identity for Scheduled Tasks, intentionally orthogonal to Goal Mode's
 * warm amber / vermilion palette across both Liquid Glass and Paper Journal skins.
 */
internal fun resolveScheduledTasksVisualSpec(
    tokens: PocketSkinTokens
): ScheduledTasksVisualSpec = if (!tokens.floatingChrome) {
    val teal = if (tokens.night) Color(0xFF66C7D4) else Color(0xFF1F6B75)
    ScheduledTasksVisualSpec(
        paper = true,
        accent = teal,
        badgeFill = tokens.cardBg,
        badgeBorder = teal.copy(alpha = if (tokens.night) 0.68f else 0.58f),
        badgeBorderWidthDp = 0.85f,
        labelColor = teal,
        cornerRadiusDp = 4f
    )
} else {
    val teal = if (tokens.night) Color(0xFF38DFC8) else Color(0xFF0D9488)
    ScheduledTasksVisualSpec(
        paper = false,
        accent = teal,
        badgeFill = teal.copy(alpha = if (tokens.night) 0.13f else 0.09f),
        badgeBorder = teal.copy(alpha = if (tokens.night) 0.36f else 0.28f),
        badgeBorderWidthDp = 0.65f,
        labelColor = if (tokens.night) Color(0xFF6EECE0) else Color(0xFF0B6E66),
        cornerRadiusDp = 999f
    )
}

internal fun resolveScheduledTasksVisualSpec(
    paper: Boolean,
    night: Boolean
): ScheduledTasksVisualSpec = resolveScheduledTasksVisualSpec(
    tokens = PocketSkinRegistry.resolveLegacySkinTokens(editorialSurface = paper, night = night)
)

/**
 * Pure-Canvas cadence clock glyph for Scheduled Tasks (top telemetry bar, edge handle arc pill,
 * and dedicated bottom sheet). Distinct from Goal Mode's pennant flag and Context's % ring.
 */
@Composable
internal fun ScheduledClockIcon(
    tint: Color,
    sizeDp: Dp = 13.5.dp,
    strokeWidthDp: Dp = 1.3.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(sizeDp)) {
        val sw = strokeWidthDp.toPx()
        val inset = sw * 0.85f
        val diameter = (size.minDimension - inset * 2f).coerceAtLeast(1f)
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = diameter / 2f

        // Open 300-degree cadence arc + top-right beat dot
        drawArc(
            color = tint.copy(alpha = 0.92f),
            startAngle = -55f,
            sweepAngle = 295f,
            useCenter = false,
            topLeft = topLeft,
            size = Size(diameter, diameter),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawCircle(
            color = tint,
            radius = sw * 0.68f,
            center = Offset(center.x + radius * 0.66f, center.y - radius * 0.66f)
        )
        // Minimal 12 / 3 clock hands
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x, center.y - radius * 0.48f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x + radius * 0.42f, center.y + radius * 0.10f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun ScheduledTasksTopBadge(
    count: Int,
    stale: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (count <= 0) return
    val provider = LocalPocketSurfaceProvider.current
    val activeTokens = LocalPocketSkinTokens.current
    val skinTokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(provider, night, activeTokens.palette) {
            provider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val spec = remember(skinTokens) { resolveScheduledTasksVisualSpec(tokens = skinTokens) }
    val shape = skinTokens.badgeShape
    val desc = stringResource(R.string.session_tasks_top_badge_desc, count)
    val contentAlpha = if (stale) 0.68f else 1f

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .heightIn(min = pillHeight)
            .clip(shape)
            .background(spec.badgeFill.copy(alpha = spec.badgeFill.alpha * contentAlpha))
            .border(spec.badgeBorderWidthDp.dp, spec.badgeBorder.copy(alpha = spec.badgeBorder.alpha * contentAlpha), shape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (skinTokens.floatingChrome) 6.dp else 5.dp)
    ) {
        ScheduledClockIcon(
            tint = spec.accent.copy(alpha = contentAlpha),
            sizeDp = 12.5.dp,
            strokeWidthDp = 1.25.dp
        )
        Text(
            text = count.toString(),
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = spec.labelColor.copy(alpha = contentAlpha),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun ChatScheduledTasksSheetHost(
    state: ChatProjection,
    continuity: ChatContinuity
) {
    if (!continuity.showScheduledTasksSheet.value) return
    val snapshot = state.scheduledTasks
    LaunchedEffect(snapshot == null || snapshot.tasks.isEmpty()) {
        if (snapshot == null || snapshot.tasks.isEmpty()) {
            continuity.showScheduledTasksSheet.value = false
        }
    }
    if (snapshot == null || snapshot.tasks.isEmpty()) return
    SessionScheduledTasksSheet(
        snapshot = snapshot,
        night = state.nightMode,
        palette = state.themePalette,
        onDismiss = { continuity.showScheduledTasksSheet.value = false }
    )
}

@Composable
internal fun SessionScheduledTasksSheet(
    snapshot: SessionScheduledTasks,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val visual = remember(skinTokens) {
        resolveScheduledTasksVisualSpec(tokens = skinTokens)
    }
    val badgeShape = skinTokens.badgeShape

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = skinTokens.sheetTopCorner,
        peekFraction = 0.68f,
        fullBleedTop = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(skinTokens.controlShape)
                        .background(visual.accent.copy(alpha = if (night) 0.18f else 0.12f))
                        .border(0.75.dp, visual.accent.copy(alpha = 0.34f), skinTokens.controlShape),
                    contentAlignment = Alignment.Center
                ) {
                    ScheduledClockIcon(tint = visual.accent, sizeDp = 14.dp, strokeWidthDp = 1.35.dp)
                }
                Text(
                    text = stringResource(R.string.session_tasks_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = tokens.inkMain
                )
                Box(
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(visual.accent.copy(alpha = if (night) 0.20f else 0.13f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = snapshot.tasks.size.toString(),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = visual.labelColor
                    )
                }
                if (snapshot.stale) {
                    Box(
                        modifier = Modifier
                            .clip(badgeShape)
                            .background(tokens.inkSub.copy(alpha = if (night) 0.16f else 0.10f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.session_tasks_stale_tag),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.inkSub
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                AdaptiveSheetCloseButton(night = night, inkMain = tokens.inkMain, onClick = onDismiss)
            }

            Text(
                text = stringResource(
                    if (snapshot.stale) R.string.session_tasks_stale else R.string.session_tasks_sheet_subtitle
                ),
                fontSize = 12.sp,
                color = tokens.inkSub
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                snapshot.tasks.forEach { task ->
                    val isActive = task.state == "active"
                    val stateLabel = stringResource(
                        when (task.state) {
                            "active" -> R.string.session_task_active
                            "paused" -> R.string.session_task_paused
                            "recorded" -> R.string.session_task_recorded
                            else -> R.string.session_task_unknown
                        }
                    )
                    val stateTint = if (isActive) visual.labelColor else tokens.inkSub
                    val stateFill = if (isActive) {
                        visual.accent.copy(alpha = if (night) 0.18f else 0.11f)
                    } else {
                        tokens.inkSub.copy(alpha = if (night) 0.14f else 0.08f)
                    }
                    val cadence = task.cadence?.let {
                        val quantity = when (it.unit) {
                            "minute" -> R.plurals.session_task_minutes
                            "hour" -> R.plurals.session_task_hours
                            "day" -> R.plurals.session_task_days
                            "week" -> R.plurals.session_task_weeks
                            "month" -> R.plurals.session_task_months
                            else -> null
                        }
                        quantity?.let { res -> pluralStringResource(res, it.interval, it.interval) }
                    }
                    val nextRun = task.nextRunAtSec?.let {
                        stringResource(R.string.session_task_next, WorkbenchModels.formatUnixSecondsLocal(it))
                    }
                    val metaLine = listOfNotNull(cadence, nextRun).joinToString(" · ")
                    val itemMod = with(surfaceProvider) {
                        Modifier
                            .fillMaxWidth()
                            .cardSurface(
                                tokens = skinTokens,
                                note = true,
                                accentEdge = if (isActive) visual.accent else null,
                                stackedShadow = false,
                            )
                    }.padding(horizontal = 13.dp, vertical = 11.dp)

                    Column(
                        modifier = itemMod,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = task.name,
                                color = tokens.inkMain,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .background(stateFill)
                                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
                            ) {
                                Text(
                                    text = stateLabel,
                                    color = stateTint,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (metaLine.isNotEmpty()) {
                            Text(
                                text = metaLine,
                                color = tokens.inkSub,
                                fontSize = 12.5.sp,
                                fontFamily = skinTokens.metaFont
                            )
                        }
                    }
                }
            }
        }
    }
}
