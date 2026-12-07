package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.Locale

internal enum class TimelineStepVisualState {
    COMPLETED,
    RUNNING,
    FAILED,
    PENDING
}

internal enum class ActivityCountAuthority {
    COMPLETE_TURN,
    OBSERVED_WINDOW,
    RECENT_WINDOW_ONLY
}

internal data class ActivityWindowMeta(
    val visibleCount: Int,
    val knownTotalCount: Int?,
    val authority: ActivityCountAuthority,
    val hasAbsoluteOrdinals: Boolean
)

internal fun resolveActivityWindowMeta(
    activities: List<LiveToolActivity>,
    observedActivityCount: Int? = null,
    hasCompleteTurnSource: Boolean = false
): ActivityWindowMeta {
    val validObserved = observedActivityCount?.takeIf { it > 0 }
    if (activities.isEmpty()) {
        return ActivityWindowMeta(
            visibleCount = 0,
            knownTotalCount = validObserved,
            authority = if (hasCompleteTurnSource) ActivityCountAuthority.COMPLETE_TURN else ActivityCountAuthority.RECENT_WINDOW_ONLY,
            hasAbsoluteOrdinals = hasCompleteTurnSource
        )
    }
    val allHaveOrdinals = activities.all { it.activityOrdinal != null && it.activityOrdinal > 0 }
    val maxOrdinal = activities.mapNotNull { it.activityOrdinal?.takeIf { o -> o > 0 } }.maxOrNull()
    if (hasCompleteTurnSource) {
        val total = listOfNotNull(validObserved, maxOrdinal, activities.size).maxOrNull() ?: activities.size
        return ActivityWindowMeta(
            visibleCount = activities.size,
            knownTotalCount = total,
            authority = ActivityCountAuthority.COMPLETE_TURN,
            hasAbsoluteOrdinals = true
        )
    }
    if (validObserved != null && allHaveOrdinals) {
        val total = maxOf(validObserved, maxOrdinal ?: activities.size)
        val complete = RunProgressModels.isCompleteTurnActivities(activities, total)
        return ActivityWindowMeta(
            visibleCount = activities.size,
            knownTotalCount = total,
            authority = if (complete) ActivityCountAuthority.COMPLETE_TURN else ActivityCountAuthority.OBSERVED_WINDOW,
            hasAbsoluteOrdinals = true
        )
    }
    return ActivityWindowMeta(
        visibleCount = activities.size,
        knownTotalCount = null,
        authority = ActivityCountAuthority.RECENT_WINDOW_ONLY,
        hasAbsoluteOrdinals = allHaveOrdinals
    )
}

internal data class IndexedActivityStep(
    val stepNumber: Int,
    val isFirst: Boolean,
    val isLast: Boolean,
    val activity: LiveToolActivity,
    val absoluteOrdinal: Int? = stepNumber.takeIf { it > 0 }
)

internal data class ChronologicalActivityGroup(
    val startStep: Int,
    val endStep: Int,
    val isFirst: Boolean,
    val isLast: Boolean,
    val rows: List<LiveToolActivity>,
    val hasAbsoluteOrdinals: Boolean = true
)

internal data class TimelineNodeColors(
    val railColor: Color,
    val nodeFill: Color,
    val nodeBorder: Color,
    val numberInk: Color,
    val haloColor: Color,
    val statusBadgeColor: Color
)

internal fun resolveTimelineStepVisualState(
    state: String,
    exitCode: Int?,
    historical: Boolean = false
): TimelineStepVisualState {
    val norm = state.trim().lowercase(Locale.ROOT)
    return when {
        norm in setOf("failed", "error") || (exitCode != null && exitCode != 0) -> TimelineStepVisualState.FAILED
        !historical && norm in setOf("running", "in_progress") -> TimelineStepVisualState.RUNNING
        norm in setOf("returned", "completed", "done", "succeeded", "success") ||
            exitCode == 0 ||
            (historical && norm in setOf("running", "in_progress")) -> TimelineStepVisualState.COMPLETED
        else -> TimelineStepVisualState.PENDING
    }
}

internal fun buildChronologicalSteps(
    activities: List<LiveToolActivity>,
    allowImplicitOrdinals: Boolean = true
): List<IndexedActivityStep> =
    activities.mapIndexed { index, activity ->
        val ordinal = activity.activityOrdinal?.takeIf { it > 0 } ?: if (allowImplicitOrdinals) index + 1 else null
        IndexedActivityStep(
            stepNumber = ordinal ?: (index + 1),
            isFirst = index == 0,
            isLast = index == activities.lastIndex,
            activity = activity,
            absoluteOrdinal = ordinal
        )
    }

internal fun buildChronologicalActivityGroups(
    activities: List<LiveToolActivity>,
    allowImplicitOrdinals: Boolean = true
): List<ChronologicalActivityGroup> {
    if (activities.isEmpty()) return emptyList()
    val rawGroups = groupToolActivities(activities)
    var cursor = 1
    return rawGroups.mapIndexed { idx, group ->
        val explicitOrdinals = group.rows.all { it.activityOrdinal != null && it.activityOrdinal > 0 }
        val hasAbsolute = allowImplicitOrdinals || explicitOrdinals
        val start = if (explicitOrdinals) group.rows.first().activityOrdinal!! else cursor
        val end = if (explicitOrdinals) group.rows.last().activityOrdinal!! else cursor + group.rows.size - 1
        cursor += group.rows.size
        ChronologicalActivityGroup(
            startStep = start,
            endStep = end,
            isFirst = idx == 0,
            isLast = idx == rawGroups.lastIndex,
            rows = group.rows,
            hasAbsoluteOrdinals = hasAbsolute
        )
    }
}

internal fun resolveTimelineNodeColors(
    visualState: TimelineStepVisualState,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    paper: Boolean
): TimelineNodeColors {
    val railColor = if (paper) {
        JournalPaper.rule(night).copy(alpha = if (night) 0.85f else 0.90f)
    } else {
        muted.copy(alpha = if (night) 0.24f else 0.22f)
    }
    val completedTone = if (paper) JournalPaper.pine(night) else DreamColors.Live
    val failedTone = if (paper) JournalPaper.margin(night) else DreamColors.Danger
    val runningTone = if (paper) JournalPaper.stamp(palette, night) else DreamColors.themeAccent(palette, night)

    return when (visualState) {
        TimelineStepVisualState.COMPLETED -> TimelineNodeColors(
            railColor = railColor,
            nodeFill = completedTone.copy(alpha = if (night) 0.14f else 0.10f),
            nodeBorder = completedTone.copy(alpha = if (night) 0.40f else 0.34f),
            numberInk = ink.copy(alpha = 0.90f),
            haloColor = Color.Transparent,
            statusBadgeColor = completedTone
        )
        TimelineStepVisualState.FAILED -> TimelineNodeColors(
            railColor = railColor,
            nodeFill = failedTone.copy(alpha = if (night) 0.18f else 0.11f),
            nodeBorder = failedTone.copy(alpha = if (night) 0.56f else 0.48f),
            numberInk = failedTone,
            haloColor = Color.Transparent,
            statusBadgeColor = failedTone
        )
        TimelineStepVisualState.RUNNING -> TimelineNodeColors(
            railColor = railColor,
            nodeFill = runningTone.copy(alpha = if (night) 0.22f else 0.14f),
            nodeBorder = runningTone.copy(alpha = if (night) 0.82f else 0.72f),
            numberInk = runningTone,
            haloColor = runningTone,
            statusBadgeColor = runningTone
        )
        TimelineStepVisualState.PENDING -> TimelineNodeColors(
            railColor = railColor,
            nodeFill = Color.Transparent,
            nodeBorder = muted.copy(alpha = if (night) 0.34f else 0.30f),
            numberInk = muted,
            haloColor = Color.Transparent,
            statusBadgeColor = muted
        )
    }
}

private val REDUNDANT_STATUS_TOKENS: Set<String> = setOf(
    // English tautological status echoes
    "succeeded", "success", "completed", "complete", "done", "ok",
    "returned", "called", "running", "in progress", "scheduled", "queued",
    "failed", "failure", "error", "command succeeded", "command failed",
    "tool succeeded", "tool failed", "execution succeeded", "execution failed",
    // Chinese tautological status echoes (encoded as Unicode escapes to keep UI-copy ratchet strict)
    "\u6267\u884c\u6210\u529f", // 执行成功
    "\u6210\u529f",             // 成功
    "\u5df2\u5b8c\u6210",       // 已完成
    "\u5b8c\u6210",             // 完成
    "\u5df2\u8fd4\u56de",       // 已返回
    "\u5df2\u8c03\u7528",       // 已调用
    "\u8c03\u7528\u6210\u529f", // 调用成功
    "\u6267\u884c\u5b8c\u6210", // 执行完成
    "\u8fd0\u884c\u4e2d",       // 运行中
    "\u6b63\u5728\u8fd0\u884c", // 正在运行
    "\u6267\u884c\u4e2d",       // 执行中
    "\u5df2\u8c03\u5ea6",       // 已调度
    "\u7b49\u5f85\u4e2d",       // 等待中
    "\u6267\u884c\u5931\u8d25", // 执行失败
    "\u5931\u8d25",             // 失败
    "\u5f02\u5e38",             // 异常
    "\u8c03\u7528\u5931\u8d25", // 调用失败
    "\u51fa\u9519",             // 出错
    "\u547d\u4ee4\u6210\u529f", // 命令成功
    "\u547d\u4ee4\u5931\u8d25"  // 命令失败
)

private val EXIT_CODE_ECHO_REGEX = Regex(
    """^(?:\u9000\u51fa\u7801|exit(?:\s+code)?|exited\s+with(?:\s+code)?)\s*[:=\uFF1A]?\s*(-?\d+)$""",
    RegexOption.IGNORE_CASE
)

private val DURATION_ONLY_REGEX = Regex("""^\d+(?:\.\d+)?(?:ms|s|m\d+s)$""", RegexOption.IGNORE_CASE)
private val SEGMENT_SPLIT_REGEX = Regex("""\s*(?:[\u00B7\u2022|]|\u2014|--)\s*""")
private val TRAILING_PAREN_REGEX = Regex("""^(.+?)\s*[(（]([^()（）]+)[)）]$""")

private fun normalizeSubtitleToken(raw: String): String =
    raw.trim()
        .trimStart('\u2713', '\u2714', '\u2717', '\u2715', '\u2716', '\u00D7', '\u2022', '\u00B7', '-', ' ')
        .trimEnd('.', '\u3002', '!', '\uFF01', ' ')
        .trim()
        .lowercase(Locale.ROOT)

private fun isRedundantSubtitleAtom(atom: String, normalizedStatus: String, exitCode: Int?): Boolean {
    val norm = normalizeSubtitleToken(atom)
    if (norm.isEmpty()) return true
    if (norm in REDUNDANT_STATUS_TOKENS) return true
    if (DURATION_ONLY_REGEX.matches(norm)) return true
    val exitMatch = EXIT_CODE_ECHO_REGEX.matchEntire(norm)
    if (exitMatch != null) {
        val code = exitMatch.groupValues[1].toIntOrNull()
        if (code != null) {
            val statusImpliesZero = normalizedStatus in setOf("returned", "completed", "done", "succeeded", "success", "")
            if (code == 0 && (exitCode == 0 || statusImpliesZero)) return true
            if (exitCode != null && code == exitCode) return true
        }
    }
    return false
}

/**
 * Strips tautological tool execution subtitles (e.g. "执行成功", "执行失败 · 退出码 1",
 * "Completed", "Failed", "Succeeded", "Returned") when the right-side status badge already
 * communicates that exact status, while preserving meaningful diagnostics, diffs, or command snippets.
 */
internal fun filterRedundantToolSubtitle(
    summary: String?,
    status: String,
    exitCode: Int?
): String? {
    val trimmed = summary?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    val normalizedStatus = status.trim().lowercase(Locale.ROOT)
    val atoms = buildList {
        for (segment in trimmed.split(SEGMENT_SPLIT_REGEX)) {
            val clean = segment.trim()
            if (clean.isEmpty()) continue
            val paren = TRAILING_PAREN_REGEX.matchEntire(clean)
            if (paren != null) {
                add(paren.groupValues[1])
                add(paren.groupValues[2])
            } else {
                add(clean)
            }
        }
    }
    if (atoms.isEmpty()) return null
    return if (atoms.all { isRedundantSubtitleAtom(it, normalizedStatus, exitCode) }) null else trimmed
}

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
    val reduceMotion = LocalReduceMotion.current
    val staticHaloState = remember(visualState) {
        mutableFloatStateOf(if (visualState == TimelineStepVisualState.RUNNING) 0.28f else 0f)
    }
    val haloAlphaState: State<Float> = if (visualState == TimelineStepVisualState.RUNNING && !reduceMotion) {
        val inf = rememberInfiniteTransition(label = "timelineStepHalo")
        inf.animateFloat(
            initialValue = 0.16f,
            targetValue = 0.44f,
            animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "timelineStepHaloAlpha"
        )
    } else {
        staticHaloState
    }
    val isRange = stepLabel.length >= 3
    val badgeShape = if (isRange) RoundedCornerShape(nodeSize / 2) else CircleShape
    val boxSize = nodeSize + 5.dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(boxSize)
            .widthIn(min = boxSize)
            .drawBehind {
                val haloAlpha = haloAlphaState.value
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

internal data class ActivityGroup(val rows: List<LiveToolActivity>)

@Composable
private fun localizedGroupLabel(rows: List<LiveToolActivity>): String {
    if (rows.first().toolKind == "search") {
        return stringResource(R.string.chat_tool_group_search, rows.size)
    }
    val distinct = rows.map { it.target }.filter(String::isNotBlank).distinct().size
    return if (distinct == rows.size) {
        stringResource(R.string.chat_tool_group_read_files, distinct)
    } else {
        stringResource(R.string.chat_tool_group_read_times, rows.size)
    }
}

internal fun groupToolActivities(newestFirst: List<LiveToolActivity>): List<ActivityGroup> {
    val groups = mutableListOf<ActivityGroup>()
    var start = 0
    while (start < newestFirst.size) {
        val first = newestFirst[start]
        var end = start + 1
        if (first.toolKind in setOf("read", "search") && first.state == "returned") {
            while (end < newestFirst.size && newestFirst[end].toolKind == first.toolKind &&
                newestFirst[end].isSubagent == first.isSubagent && newestFirst[end].subagentRole == first.subagentRole &&
                newestFirst[end].state == "returned") end++
        }
        val rows = newestFirst.subList(start, end)
        if (rows.size >= 3) groups.add(ActivityGroup(rows))
        else rows.forEach { groups.add(ActivityGroup(listOf(it))) }
        start = end
    }
    return groups
}

private val activityDetailRequests = Semaphore(2)

private suspend fun fetchActivityDetail(context: Context, sessionId: String, id: String): ToolActivityDetail =
    activityDetailRequests.withPermit {
        if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
            return@withPermit WorkbenchFixtures.offlineDemoActivityDetail(sessionId, id, context)
        }
        withContext(Dispatchers.IO) {
            val path = "/api/agents/sessions/${URLEncoder.encode(sessionId, "UTF-8")}/messages?view=activity&activityId=${URLEncoder.encode(id, "UTF-8")}"
            val response = PocketStore(context).use { PocketHttp.request(context, it, "GET", path, null) }
            parseToolActivityDetail(response, sessionId, id, context)
        }
    }

@Composable
internal fun localizedToolActivityStatus(
    row: LiveToolActivity,
    historical: Boolean
): String {
    val norm = row.state.trim().lowercase(Locale.ROOT)
    return when {
        norm in setOf("failed", "error") ->
            row.exitCode?.let { stringResource(R.string.chat_tool_status_exit_code_failed, it) }
                ?: stringResource(R.string.chat_tool_status_failed)
        historical && norm in setOf("running", "in_progress") -> stringResource(R.string.chat_tool_status_called)
        row.exitCode == 0 -> stringResource(R.string.chat_tool_status_succeeded)
        norm in setOf("running", "in_progress") -> stringResource(R.string.chat_tool_status_running)
        norm in setOf("returned", "completed", "done", "succeeded", "success") -> stringResource(R.string.chat_tool_status_returned)
        norm in setOf("scheduled", "queued") -> stringResource(R.string.chat_tool_status_scheduled)
        else -> RunProgressModels.activityStateLabel(row.state)
    }
}

@Composable
private fun TimelineGroupSummaryRow(
    group: ChronologicalActivityGroup,
    open: Boolean,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onToggle: () -> Unit
) {
    val groupColors = resolveTimelineNodeColors(
        visualState = TimelineStepVisualState.COMPLETED,
        ink = ink,
        muted = muted,
        night = night,
        palette = palette,
        paper = paper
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

/**
 * LazyColumn-native timeline emitter so large expanded groups in [RunProgressDetailSheet]
 * compose only visible rows rather than eagerly laying out every activity inside a Column.
 */
internal fun LazyListScope.progressToolTimelineItems(
    groups: List<ChronologicalActivityGroup>,
    totalSteps: Int,
    expandedGroupKeys: Set<String>,
    onToggleGroup: (String) -> Unit,
    sessionId: String,
    ink: Color,
    muted: Color,
    cardBg: Color,
    borderColor: Color,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    knownTotalSteps: Int? = totalSteps,
    hasAbsoluteOrdinals: Boolean = true,
    loadingFullTurn: Boolean = false,
    partialHint: Boolean = false
) {
    val cornerRadius = if (paper) 6.dp else 18.dp
    val topShape = if (paper) {
        RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
    } else {
        ContinuousRoundedRectangle(topStart = cornerRadius, topEnd = cornerRadius, bottomStart = 0.dp, bottomEnd = 0.dp)
    }
    val bottomShape = if (paper) {
        RoundedCornerShape(bottomStart = cornerRadius, bottomEnd = cornerRadius)
    } else {
        ContinuousRoundedRectangle(topStart = 0.dp, topEnd = 0.dp, bottomStart = cornerRadius, bottomEnd = cornerRadius)
    }
    val countPillShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val dividerColor = if (paper) JournalPaper.rule(night).copy(alpha = 0.72f) else borderColor.copy(alpha = 0.65f)

    item(key = "timeline_section_header") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(topShape)
                .background(cardBg)
                .drawBehind {
                    val stroke = 0.85.dp.toPx()
                    val half = stroke / 2f
                    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width / 2f, size.height))
                    val p = Path().apply {
                        moveTo(half, size.height)
                        lineTo(half, r + half)
                        arcTo(Rect(half, half, half + 2f * r, half + 2f * r), 180f, 90f, false)
                        lineTo(size.width - r - half, half)
                        arcTo(Rect(size.width - half - 2f * r, half, size.width - half, half + 2f * r), 270f, 90f, false)
                        lineTo(size.width - half, size.height)
                    }
                    drawPath(p, color = borderColor, style = Stroke(width = stroke))
                }
                .padding(start = 15.dp, end = 15.dp, top = 13.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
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
    }

    groups.forEach { group ->
        val groupKey = "${sessionId}:grp:${group.rows.first().id}"
        val isOpen = group.rows.size == 1 || groupKey in expandedGroupKeys
        if (group.rows.size > 1) {
            item(key = groupKey) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardBg)
                        .drawBehind {
                            val stroke = 0.85.dp.toPx()
                            val half = stroke / 2f
                            drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), stroke)
                            drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), stroke)
                        }
                        .padding(horizontal = 15.dp)
                ) {
                    TimelineGroupSummaryRow(
                        group = group,
                        open = isOpen,
                        ink = ink,
                        muted = muted,
                        night = night,
                        palette = palette,
                        paper = paper,
                        onToggle = { onToggleGroup(groupKey) }
                    )
                }
            }
        }
        if (isOpen) {
            group.rows.forEachIndexed { localIdx, row ->
                val stepNumber = if (group.hasAbsoluteOrdinals) {
                    row.activityOrdinal ?: (group.startStep + localIdx)
                } else null
                val rowIsFirst = group.rows.size == 1 && group.isFirst
                val rowIsLast = group.isLast && localIdx == group.rows.lastIndex
                item(key = "${sessionId}:act:${row.id}") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cardBg)
                            .drawBehind {
                                val stroke = 0.85.dp.toPx()
                                val half = stroke / 2f
                                drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), stroke)
                                drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), stroke)
                            }
                            .padding(horizontal = 15.dp)
                    ) {
                        ToolActivityRow(
                            row = row,
                            sessionId = sessionId,
                            ink = ink,
                            muted = muted,
                            night = night,
                            palette = palette,
                            historical = false,
                            stepNumber = stepNumber,
                            showTimelineRail = true,
                            isFirst = rowIsFirst,
                            isLast = rowIsLast,
                            paper = paper,
                            onOpenFileDiff = onOpenFileDiff
                        )
                    }
                }
            }
        }
    }

    item(key = "timeline_section_footer") {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (paper) 10.dp else 18.dp)
                .clip(bottomShape)
                .background(cardBg)
                .drawBehind {
                    val stroke = 0.85.dp.toPx()
                    val half = stroke / 2f
                    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width / 2f, size.height - half))
                    val p = Path().apply {
                        moveTo(half, 0f)
                        lineTo(half, size.height - r - half)
                        arcTo(Rect(half, size.height - half - 2f * r, half + 2f * r, size.height - half), 180f, -90f, false)
                        lineTo(size.width - r - half, size.height - half)
                        arcTo(Rect(size.width - half - 2f * r, size.height - half - 2f * r, size.width - half, size.height - half), 90f, -90f, false)
                        lineTo(size.width - half, 0f)
                    }
                    drawPath(p, color = borderColor, style = Stroke(width = stroke))
                }
        )
    }
}

@Composable
internal fun ProgressToolTimeline(
    activities: List<LiveToolActivity>,
    sessionId: String,
    turnId: String,
    ink: Color,
    muted: Color,
    divider: Color,
    night: Boolean,
    palette: String,
    paper: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null,
    observedActivityCount: Int? = null,
    hasCompleteTurnSource: Boolean = false
) {
    val windowMeta = remember(activities, observedActivityCount, hasCompleteTurnSource) {
        resolveActivityWindowMeta(activities, observedActivityCount, hasCompleteTurnSource)
    }
    val groups = remember(activities, hasCompleteTurnSource) {
        buildChronologicalActivityGroups(activities, allowImplicitOrdinals = hasCompleteTurnSource)
    }
    key(sessionId, turnId) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ChronologicalProcessHeader(
                totalSteps = activities.size,
                muted = muted,
                modifier = Modifier.padding(bottom = 8.dp),
                knownTotalSteps = windowMeta.knownTotalCount,
                hasAbsoluteOrdinals = windowMeta.hasAbsoluteOrdinals
            )
            groups.forEach { group ->
                key(group.rows.first().id, group.rows.size > 1) {
                    var open by remember { mutableStateOf(false) }
                    if (group.rows.size > 1) {
                        TimelineGroupSummaryRow(
                            group = group,
                            open = open,
                            ink = ink,
                            muted = muted,
                            night = night,
                            palette = palette,
                            paper = paper,
                            onToggle = { open = !open }
                        )
                    }
                    if (open || group.rows.size == 1) {
                        group.rows.forEachIndexed { localIdx, row ->
                            val stepNumber = if (group.hasAbsoluteOrdinals) {
                                row.activityOrdinal ?: (group.startStep + localIdx)
                            } else null
                            val rowIsFirst = group.rows.size == 1 && group.isFirst
                            val rowIsLast = group.isLast && localIdx == group.rows.lastIndex
                            key(row.id) {
                                ToolActivityRow(
                                    row = row,
                                    sessionId = sessionId,
                                    ink = ink,
                                    muted = muted,
                                    night = night,
                                    palette = palette,
                                    historical = false,
                                    stepNumber = stepNumber,
                                    showTimelineRail = true,
                                    isFirst = rowIsFirst,
                                    isLast = rowIsLast,
                                    paper = paper,
                                    onOpenFileDiff = onOpenFileDiff
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ToolActivityRow(
    row: LiveToolActivity,
    sessionId: String,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    historical: Boolean = false,
    stepNumber: Int? = null,
    showTimelineRail: Boolean = stepNumber != null,
    isFirst: Boolean = true,
    isLast: Boolean = true,
    paper: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null
) {
    val context = LocalContext.current.applicationContext
    var open by remember { mutableStateOf(false) }
    var detail by remember(sessionId, row.id, row.state, row.exitCode) { mutableStateOf<ToolActivityDetail?>(null) }
    var error by remember(sessionId, row.id) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val sessionResources = LocalToolChatResources.current?.takeIf { it.parentSessionId == sessionId }
    val resources = remember(sessionId, row.id, sessionResources) {
        sessionResources?.let { ActivityImageResources(it) { fetchActivityDetail(context, sessionId, row.id) } }
    }
    var opened by remember(sessionId, row.id) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val available = row.detailAvailable && row.id.isNotBlank() && sessionId.isNotBlank()
    val preview = historical && resources != null && row.hasImagePreviewHint()
    val loadDetail = available && (open || preview)
    LaunchedEffect(open, loadDetail, sessionId, row.id, attempt, row.state, row.exitCode) {
        if (loadDetail && (detail == null || detail?.images.orEmpty().any { it.isExpired(System.currentTimeMillis()) })) {
            error = false
            try { detail = fetchActivityDetail(context, sessionId, row.id) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = true }
        }
    }
    val visualState = remember(row.state, row.exitCode, historical) {
        resolveTimelineStepVisualState(row.state, row.exitCode, historical)
    }
    val nodeColors = remember(visualState, ink, muted, night, palette, paper) {
        resolveTimelineNodeColors(visualState, ink, muted, night, palette, paper)
    }
    val status = localizedToolActivityStatus(row, historical)
    val badgeColor = when (visualState) {
        TimelineStepVisualState.FAILED -> nodeColors.statusBadgeColor
        TimelineStepVisualState.RUNNING -> nodeColors.statusBadgeColor
        TimelineStepVisualState.COMPLETED -> if (row.exitCode == 0) nodeColors.statusBadgeColor else muted
        TimelineStepVisualState.PENDING -> muted
    }
    val title = row.detailSummary.ifBlank { row.name }
    val filteredSubtitle = remember(row.summary, row.state, row.exitCode, title) {
        filterRedundantToolSubtitle(row.summary, row.state, row.exitCode)
            ?.takeIf { it != title }
    }
    val duration = RunProgressModels.formatDurationCompact(row.durationMs)
    val badgeText = listOf(status, duration).filter(String::isNotBlank).joinToString(" \u00B7 ")

    val bodyContent: @Composable ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = available) { open = !open }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                ToolOriginBadge(row, ink)
                Text(
                    text = title,
                    color = ink,
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 1.dp)
            ) {
                if (badgeText.isNotEmpty()) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (available) {
                    Text(
                        text = if (open) "\u25BE" else "\u25B8",
                        color = muted,
                        fontSize = 11.sp
                    )
                }
            }
        }
        if (!open && filteredSubtitle != null) {
            Text(
                text = filteredSubtitle,
                color = muted,
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (loadDetail) {
            val content = detail
            when {
                error -> Text(
                    stringResource(if (open) R.string.chat_tool_detail_load_failed else R.string.chat_tool_preview_load_failed),
                    Modifier.clickable { attempt++ }.padding(vertical = 5.dp),
                    color = if (paper) JournalPaper.margin(night) else DreamColors.Danger,
                    fontSize = 12.sp
                )
                content == null -> {
                    if (open) Text(stringResource(R.string.chat_tool_detail_loading), color = muted, fontSize = 12.sp, lineHeight = 17.sp)
                    else LinearProgressIndicator(Modifier.width(92.dp).height(2.dp), color = muted)
                }
                else -> {
                    if (resources != null) {
                        RichMediaImageGallery(sessionId, row.id, content.images, resources, night, palette, { opened = it })
                    }
                    if (open) {
                        if (content.text.isNotBlank() && (content.children.isEmpty() || content.text != row.detailSummary)) {
                            Text(content.text, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                        if (content.children.isNotEmpty()) {
                            Column(
                                Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 3.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                content.children.forEach { child ->
                                    key(child.id) {
                                        val childLabel = formatToolActivityChildLabel(child)
                                        val childStatus = formatToolActivityChildStatus(child)
                                        val childFailColor = if (paper) JournalPaper.margin(night) else DreamColors.Danger
                                        val canOpenDiff = onOpenFileDiff != null && child.isDiffInspectable()
                                        val openDiffDesc = if (canOpenDiff) {
                                            stringResource(
                                                R.string.chat_reader_open_diff_desc,
                                                extractFileBasename(child.target.orEmpty().ifBlank { childLabel })
                                            )
                                        } else {
                                            null
                                        }
                                        val diffRowBg = if (paper) {
                                            JournalPaper.inset(night)
                                        } else {
                                            resolveGlassMaterialSpec(
                                                tier = GlassMaterialTier.INLAY_CONTROL,
                                                night = night,
                                                palette = palette
                                            ).inlayFill
                                        }
                                        val diffRowBorder = if (paper) {
                                            JournalPaper.rule(night).copy(alpha = 0.72f)
                                        } else {
                                            DreamColors.glassBorder(night).copy(alpha = 0.65f)
                                        }
                                        val diffRowShape = RoundedCornerShape(if (paper) 5.dp else 8.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (canOpenDiff) {
                                                        Modifier
                                                            .heightIn(min = 40.dp)
                                                            .clip(diffRowShape)
                                                            .background(diffRowBg, diffRowShape)
                                                            .border(0.7.dp, diffRowBorder, diffRowShape)
                                                            .semantics {
                                                                if (openDiffDesc != null) contentDescription = openDiffDesc
                                                            }
                                                            .clickable(role = Role.Button) {
                                                                onOpenFileDiff.invoke(row.id, child)
                                                            }
                                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                                    } else {
                                                        Modifier
                                                    }
                                                ),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                childLabel,
                                                Modifier.weight(1f),
                                                color = ink,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                            Text(
                                                childStatus,
                                                color = if (child.failed) childFailColor else muted,
                                                fontSize = 11.sp,
                                                lineHeight = 16.sp,
                                                style = TextStyle(fontFeatureSettings = "tnum")
                                            )
                                            if (canOpenDiff) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                                    contentDescription = null,
                                                    tint = muted.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (content.childrenTruncated) {
                                    Text(stringResource(R.string.chat_tool_children_more), color = muted, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTimelineRail) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .timelineVerticalRail(
                    railColor = nodeColors.railColor,
                    isFirst = isFirst,
                    isLast = isLast,
                    nodeCenterY = 17.dp
                )
                .padding(top = 5.dp, bottom = if (isLast) 2.dp else 8.dp)
        ) {
            TimelineStepBadge(
                stepLabel = stepNumber?.toString() ?: "\u2022",
                visualState = visualState,
                colors = nodeColors
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = bodyContent
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = bodyContent
        )
    }
    if (resources != null) opened?.let { RichMediaLightboxDialog(it, resources) { opened = null } }
}

@Composable
private fun formatToolActivityChildLabel(child: ToolActivityChild): String = when (child.kind) {
    ToolActivityChildKind.Command -> {
        val command = child.command ?: stringResource(R.string.chat_tool_child_command_fallback)
        listOfNotNull(command, child.target).joinToString(" \u00B7 ")
    }
    ToolActivityChildKind.File -> {
        val name = child.target ?: stringResource(R.string.chat_tool_child_file_fallback)
        when (child.fileOp) {
            ToolActivityChildFileOp.Add -> stringResource(R.string.chat_tool_child_file_add, name)
            ToolActivityChildFileOp.Update -> stringResource(R.string.chat_tool_child_file_update, name)
            ToolActivityChildFileOp.Delete -> stringResource(R.string.chat_tool_child_file_delete, name)
            ToolActivityChildFileOp.Move -> {
                val movedTo = child.movedTo
                if (!movedTo.isNullOrBlank()) stringResource(R.string.chat_tool_child_file_move_to, name, movedTo)
                else stringResource(R.string.chat_tool_child_file_move, name)
            }
            ToolActivityChildFileOp.Unknown -> name
        }
    }
}

@Composable
private fun formatToolActivityChildStatus(child: ToolActivityChild): String = when (child.statusKind) {
    ToolActivityChildStatusKind.ExitCode -> stringResource(R.string.chat_tool_child_exit_code, child.exitCode ?: 0)
    ToolActivityChildStatusKind.FailedUnknownExitCode -> stringResource(R.string.chat_tool_child_failed_unknown_exit)
    ToolActivityChildStatusKind.Running -> stringResource(R.string.chat_tool_child_running)
    ToolActivityChildStatusKind.Declined -> stringResource(R.string.chat_tool_child_declined)
    ToolActivityChildStatusKind.UnknownExitCode -> stringResource(R.string.chat_tool_child_unknown_exit)
    ToolActivityChildStatusKind.FileDiffCounts -> "+${child.added ?: 0} / \u2212${child.removed ?: 0}"
    ToolActivityChildStatusKind.FileDiffUnknown -> stringResource(R.string.chat_tool_child_file_diff_unknown)
    ToolActivityChildStatusKind.FileResultUnknown -> stringResource(R.string.chat_tool_child_file_result_unknown)
}

private class ActivityImageResources(
    private val delegate: ChatResources,
    private val reload: suspend () -> ToolActivityDetail
) : ChatResources by delegate {
    override suspend fun richMediaThumb(messageId: String, ref: PocketModels.RichMediaRef) =
        loadActivityImage(messageId, ref, delegate::richMediaThumb)

    override suspend fun richMediaFull(messageId: String, ref: PocketModels.RichMediaRef) =
        loadActivityImage(messageId, ref, delegate::richMediaFull)

    private suspend fun loadActivityImage(
        activityId: String,
        ref: PocketModels.RichMediaRef,
        load: suspend (String, PocketModels.RichMediaRef) -> Pair<Bitmap?, RichMediaOutcome>
    ): Pair<Bitmap?, RichMediaOutcome> {
        val result = if (ref.isExpired(System.currentTimeMillis())) {
            null to RichMediaOutcome.Expired()
        } else {
            load(activityId, ref)
        }
        if (result.second !is RichMediaOutcome.Expired && result.second !is RichMediaOutcome.GoneOrNotFound) return result
        val renewed = try {
            reload().images.firstOrNull { it.revision == ref.revision && it.mediaId != ref.mediaId }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        return if (renewed == null) result else load(activityId, renewed)
    }
}
