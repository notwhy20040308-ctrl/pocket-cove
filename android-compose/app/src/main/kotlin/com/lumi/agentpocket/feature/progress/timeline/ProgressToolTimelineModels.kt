package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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
    tokens: UiSkinTokens
): TimelineNodeColors {
    val night = tokens.night
    val railColor = if (!tokens.capabilities.floatingChrome) {
        tokens.colors.divider.copy(alpha = if (night) 0.85f else 0.90f)
    } else {
        muted.copy(alpha = if (night) 0.24f else 0.22f)
    }
    val completedTone = tokens.colors.live
    val failedTone = tokens.colors.danger
    val runningTone = tokens.colors.accent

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

internal fun resolveTimelineNodeColors(
    visualState: TimelineStepVisualState,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    paper: Boolean
): TimelineNodeColors = resolveTimelineNodeColors(
    visualState = visualState,
    ink = ink,
    muted = muted,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette
    )
)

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

internal data class ActivityGroup(val rows: List<LiveToolActivity>)

@Composable
internal fun localizedGroupLabel(rows: List<LiveToolActivity>): String {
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

internal fun buildActivityDetailPath(
    sessionId: String,
    activityId: String,
    includeOutput: Boolean = false,
    outputStream: String? = null,
    outputOffset: Long? = null,
): String {
    val encodedSession = URLEncoder.encode(sessionId, "UTF-8")
    val encodedActivity = URLEncoder.encode(activityId, "UTF-8")
    val sb = StringBuilder("/api/agents/sessions/")
        .append(encodedSession)
        .append("/messages?view=activity&activityId=")
        .append(encodedActivity)
    if (includeOutput) {
        sb.append("&includeOutput=1")
        val cleanStream = outputStream?.trim()?.takeIf(String::isNotEmpty)
        if (cleanStream != null) {
            sb.append("&outputStream=").append(URLEncoder.encode(cleanStream, "UTF-8"))
        }
        if (outputOffset != null && outputOffset >= 0L) {
            sb.append("&outputOffset=").append(outputOffset)
        }
    }
    return sb.toString()
}

internal suspend fun fetchActivityDetail(
    context: Context,
    sessionId: String,
    id: String,
    includeOutput: Boolean = false,
    outputStream: String? = null,
    outputOffset: Long? = null,
): ToolActivityDetail =
    activityDetailRequests.withPermit {
        if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
            return@withPermit WorkbenchFixtures.offlineDemoActivityDetail(sessionId, id, context)
        }
        withContext(Dispatchers.IO) {
            val path = buildActivityDetailPath(
                sessionId = sessionId,
                activityId = id,
                includeOutput = includeOutput,
                outputStream = outputStream,
                outputOffset = outputOffset,
            )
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

internal class ActivityImageResources(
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
