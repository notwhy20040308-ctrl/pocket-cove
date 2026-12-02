package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * Pure data models & cleaning helpers for the Subagent Execution Inspector (ISS-012).
 * Strips system-injected XML blocks and promotes the final assistant conclusion to the top
 * so mobile users review subagent outcomes like a task report instead of a noisy chat log.
 */
internal object SubagentInspectorModels {
    private val systemXmlBlockRegex = Regex(
        """<(environment_context|permissions instructions|collaboration_mode|AGENTS\.md|ADDITIONAL_METADATA)[^>]*>[\s\S]*?</\1>""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val userRequestWrapperRegex = Regex("""</?USER_REQUEST>""", RegexOption.IGNORE_CASE)

    data class ProcessStep(
        val id: String,
        val role: String,
        val text: String,
        val createdAt: String
    )

    data class SubagentDetailView(
        val taskBrief: String,
        val finalConclusion: String,
        val finalConclusionTime: String,
        val processSteps: List<ProcessStep>,
        val totalMessages: Int
    )

    fun stripSystemInjection(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = systemXmlBlockRegex.replace(raw, "")
            .replace(userRequestWrapperRegex, "")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return cleaned
    }

    fun extractDetailView(messages: List<JSONObject>): SubagentDetailView {
        val normalized = messages.mapNotNull { m ->
            val id = m.optString("id", "").ifBlank { "msg-${m.hashCode()}" }
            val role = m.optString("role", "assistant").lowercase()
            val rawText = m.optString("text", "")
            val cleaned = if (role == "user") stripSystemInjection(rawText) else rawText.trim()
            if (cleaned.isEmpty()) null else ProcessStep(
                id = id,
                role = role,
                text = cleaned,
                createdAt = m.optString("createdAt", "")
            )
        }
        val firstUser = normalized.firstOrNull { it.role == "user" }
        val lastAssistant = normalized.lastOrNull { it.role == "assistant" }
        val middleSteps = normalized.filter { step ->
            step.id != lastAssistant?.id && step.id != firstUser?.id
        }
        return SubagentDetailView(
            taskBrief = firstUser?.text.orEmpty(),
            finalConclusion = lastAssistant?.text.orEmpty(),
            finalConclusionTime = lastAssistant?.createdAt.orEmpty(),
            processSteps = middleSteps,
            totalMessages = normalized.size
        )
    }

    const val BRIEF_EXPANDED_MAX_HEIGHT_DP = 260

    private val mdHeadingPrefixRegex = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
    private val mdFenceLineRegex = Regex("""(?m)^\s{0,3}(?:`{3,}|~{3,})[^\n]*\r?\n?""")
    private val mdBlockquotePrefixRegex = Regex("""(?m)^\s{0,3}>\s?""")
    private val mdLinkRegex = Regex("""\[([^\[\]]+)]\([^)]+\)""")
    private val mdBoldOrStrikeRegex = Regex("""(\*\*|__|~~)(.+?)\1""")

    fun formatCompactCharCount(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val count = trimmed.codePointCount(0, trimmed.length)
        return if (count >= 1000) {
            String.format(Locale.US, "约 %.1fk 字", count / 1000.0)
        } else {
            "约 ${count} 字"
        }
    }

    @Composable
    fun formatCompactCharCountLocalized(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val count = trimmed.codePointCount(0, trimmed.length)
        return if (count >= 1000) {
            stringResource(R.string.dialog_subagent_char_count_k, count / 1000.0)
        } else {
            stringResource(R.string.dialog_subagent_char_count, count)
        }
    }

    /**
     * Produces a clean multi-line preview for collapsed task briefs by stripping raw Markdown
     * headings (`###`), code fences, inline backticks, bold/strike wrappers, and link URLs.
     */
    fun cleanBriefSummary(raw: String?): String {
        val stripped = stripSystemInjection(raw)
        if (stripped.isEmpty()) return ""
        return stripped
            .replace(mdFenceLineRegex, "")
            .replace(mdHeadingPrefixRegex, "")
            .replace(mdBlockquotePrefixRegex, "")
            .replace(mdLinkRegex, "$1")
            .replace(mdBoldOrStrikeRegex, "$2")
            .replace("`", "")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private val runningStatuses = setOf("running", "streaming", "waiting")
    private val previewWhitespaceRegex = Regex("""\s+""")

    fun isRunningStatus(status: String): Boolean = status in runningStatuses

    /**
     * Compact single-line header subtitle for the subagent execution board (ISS-217),
     * kept concise so mobile headers stay cleanly on one line without orphan-character wraps.
     */
    fun formatHeaderSubtitle(activeCount: Int, totalCount: Int): String =
        if (activeCount > 0) {
            "$activeCount 个运行中 · 共 $totalCount 个 · 点卡片看结论"
        } else {
            "共 $totalCount 个 · 点卡片看结论"
        }

    @Composable
    fun formatHeaderSubtitleLocalized(activeCount: Int, totalCount: Int): String =
        if (activeCount > 0) {
            stringResource(R.string.dialog_subagent_subtitle_active, activeCount, totalCount)
        } else {
            stringResource(R.string.dialog_subagent_subtitle_idle, totalCount)
        }

    /**
     * Pre-cleans and bounds subagent card previews so 50+ card LazyColumn frames never re-parse multi-KB
     * system XML or markdown noise during scrolling.
     */
    fun prepareListPreview(raw: String?, maxChars: Int = 180): String {
        val stripped = stripSystemInjection(raw)
        if (stripped.isEmpty()) return ""
        val compact = stripped.replace(previewWhitespaceRegex, " ").trim()
        return if (compact.length > maxChars) compact.take(maxChars).trimEnd() + "…" else compact
    }

    fun formatRoleBadge(sub: PocketModels.SessionItem, fallbackName: String = "子代理"): String {
        val nick = sub.subagentNickname.orEmpty().trim()
        val role = sub.subagentRole.orEmpty().trim()
        return when {
            nick.isNotEmpty() && role.isNotEmpty() -> "$nick · $role"
            nick.isNotEmpty() -> nick
            role.isNotEmpty() -> role
            else -> sub.displayTitle.ifBlank { fallbackName }
        }
    }
}

/**
 * Lightweight bounded in-memory LRU cache for subagent list & detail views (ISS-217).
 * Enables frame-0 hydration when reopening a session's execution board (zero empty-shell flash or
 * two-stage height jump) while capping retention at [MAX_SESSIONS] sessions.
 */
internal object SubagentInspectorCache {
    internal const val MAX_SESSIONS = 16
    internal const val MAX_DETAILS = 24
    internal const val PRELOAD_GATE_TIMEOUT_MS = 120L

    internal data class Entry(
        val items: List<PocketModels.SessionItem>,
        val updatedAtMs: Long,
    )

    internal data class DetailEntry(
        val detail: SubagentInspectorModels.SubagentDetailView,
        val updatedAtMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>(MAX_SESSIONS + 1, 0.75f, true)
    private val detailEntries = LinkedHashMap<String, DetailEntry>(MAX_DETAILS + 1, 0.75f, true)

    @Synchronized
    fun get(parentSessionId: String): Entry? {
        if (parentSessionId.isBlank()) return null
        return entries[parentSessionId]
    }

    @Synchronized
    fun put(
        parentSessionId: String,
        items: List<PocketModels.SessionItem>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (parentSessionId.isBlank()) return
        entries[parentSessionId] = Entry(items = items.toList(), updatedAtMs = nowMs)
        while (entries.size > MAX_SESSIONS) {
            val eldestKey = entries.entries.firstOrNull()?.key ?: break
            entries.remove(eldestKey)
        }
    }

    @Synchronized
    fun getDetail(childSessionId: String): DetailEntry? {
        if (childSessionId.isBlank()) return null
        return detailEntries[childSessionId]
    }

    @Synchronized
    fun putDetail(
        childSessionId: String,
        detail: SubagentInspectorModels.SubagentDetailView,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (childSessionId.isBlank()) return
        detailEntries[childSessionId] = DetailEntry(detail = detail, updatedAtMs = nowMs)
        while (detailEntries.size > MAX_DETAILS) {
            val eldestKey = detailEntries.entries.firstOrNull()?.key ?: break
            detailEntries.remove(eldestKey)
        }
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun snapshotKeys(): List<String> = entries.keys.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        detailEntries.clear()
    }
}

internal data class SubagentInspectorBottomBarSpec(
    val readOnlyLabel: String,
    val ctaLabel: String,
    val ctaBgStart: Color,
    val ctaBgEnd: Color,
    val ctaInk: Color,
    val ctaBorder: Color,
    val ctaBorderWidthDp: Float,
    val dividerColor: Color,
    @StringRes val readOnlyLabelRes: Int = R.string.dialog_subagent_readonly_badge,
    @StringRes val ctaLabelRes: Int = R.string.dialog_subagent_enter_chat
)

internal fun resolveSubagentInspectorBottomBarSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): SubagentInspectorBottomBarSpec {
    if (paper) {
        val stamp = JournalPaper.stamp(palette, night)
        return SubagentInspectorBottomBarSpec(
            readOnlyLabel = "只读审阅态",
            ctaLabel = "进入对话",
            ctaBgStart = stamp,
            ctaBgEnd = stamp,
            ctaInk = JournalPaper.onSeal(night),
            ctaBorder = if (night) JournalPaper.cutLight(true) else stamp.copy(alpha = 0.28f),
            ctaBorderWidthDp = 0.75f,
            dividerColor = JournalPaper.rule(night).copy(alpha = 0.72f)
        )
    }
    val accent = DreamColors.themeAccent(palette, night)
    return SubagentInspectorBottomBarSpec(
        readOnlyLabel = "只读审阅态",
        ctaLabel = "进入对话",
        ctaBgStart = accent.copy(alpha = if (night) 0.90f else 0.94f),
        ctaBgEnd = lerp(accent, Color.White, if (night) 0.14f else 0.10f).copy(alpha = if (night) 0.84f else 0.88f),
        ctaInk = Color.White,
        ctaBorder = Color.White.copy(alpha = if (night) 0.34f else 0.56f),
        ctaBorderWidthDp = 0.8f,
        dividerColor = DreamColors.glassBorder(night).copy(alpha = 0.58f)
    )
}

@Composable
private fun SubagentReadOnlyEyeIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(
            width = 1.25.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
        val lid = Path().apply {
            moveTo(w * 0.10f, h * 0.50f)
            cubicTo(w * 0.28f, h * 0.18f, w * 0.72f, h * 0.18f, w * 0.90f, h * 0.50f)
            cubicTo(w * 0.72f, h * 0.82f, w * 0.28f, h * 0.82f, w * 0.10f, h * 0.50f)
            close()
        }
        drawPath(path = lid, color = tint, style = stroke)
        drawCircle(
            color = tint,
            radius = minOf(w, h) * 0.16f,
            center = Offset(w * 0.50f, h * 0.50f)
        )
    }
}

@Composable
private fun SubagentEnterArrowIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(
            width = 1.55.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.16f, h * 0.50f),
            end = Offset(w * 0.80f, h * 0.50f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round
        )
        val head = Path().apply {
            moveTo(w * 0.54f, h * 0.22f)
            lineTo(w * 0.84f, h * 0.50f)
            lineTo(w * 0.54f, h * 0.78f)
        }
        drawPath(path = head, color = tint, style = stroke)
    }
}

private enum class SubagentListPhase {
    SKELETON,
    ERROR,
    EMPTY,
    CONTENT,
}

private data class SubagentRowDisplay(
    val isRunning: Boolean,
    val badgeTitle: String,
    val cleanedPreview: String,
    val compactTime: String,
    val shortModelId: String,
)

internal data class ParentSubagentSignal(
    val sessionId: String = "",
    val activeSubagentCount: Int = 0,
    val subagentCount: Int = 0
)

internal val LocalParentSubagentSignal = compositionLocalOf { ParentSubagentSignal() }

internal const val SUBAGENT_COUNT_SYNC_COALESCE_MS = 180L

internal fun shouldRefreshSubagentListOnParentCountChange(
    previous: Pair<Int, Int>?,
    current: Pair<Int, Int>?
): Boolean = previous != null && current != null && previous != current

/**
 * Dedicated mobile Execution Inspector Sheet for internal subagents (ISS-012 / ISS-217).
 * View 1: Subagent Task Cards with cache-first hydration, 120ms preload gate, running/all filter,
 *         single-line header subtitle, and 50+ card smooth LazyColumn rendering.
 * View 2: Read-only Conclusion-First Inspector with matching stable height and cached instant open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubagentInspectorSheet(
    parentSessionId: String,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    onOpenAsChat: (PocketModels.SessionItem) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    parentActiveSubagentCount: Int? = null,
    parentSubagentCount: Int? = null
) {
    val ctx = LocalContext.current
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val parentSignal = LocalParentSubagentSignal.current
    val observedParentCounts: Pair<Int, Int>? = when {
        parentActiveSubagentCount != null || parentSubagentCount != null ->
            (parentActiveSubagentCount ?: 0) to (parentSubagentCount ?: 0)
        parentSignal.sessionId == parentSessionId ->
            parentSignal.activeSubagentCount to parentSignal.subagentCount
        else -> null
    }

    val cachedEntry = remember(parentSessionId) { SubagentInspectorCache.get(parentSessionId) }
    var refreshNonce by remember(parentSessionId) { mutableIntStateOf(0) }
    var lastObservedCounts by remember(parentSessionId) { mutableStateOf(observedParentCounts) }
    var items by remember(parentSessionId) { mutableStateOf(cachedEntry?.items.orEmpty()) }
    var hasHydrated by remember(parentSessionId) { mutableStateOf(cachedEntry != null) }
    var readyToPresent by remember(parentSessionId) { mutableStateOf(cachedEntry != null) }
    var loading by remember(parentSessionId) { mutableStateOf(cachedEntry == null) }
    var refreshing by remember(parentSessionId) { mutableStateOf(true) }
    var error by remember(parentSessionId) { mutableStateOf<String?>(null) }
    var filterMode by remember(parentSessionId) { mutableStateOf("all") } // all | running
    var selectedSub by remember(parentSessionId) { mutableStateOf<PocketModels.SessionItem?>(null) }

    // While the sheet is open, observe changes in the parent session's (activeSubagentCount, subagentCount)
    // and trigger a single coalesced child-list refresh (zero background polling when sheet is closed).
    LaunchedEffect(parentSessionId, observedParentCounts) {
        val prev = lastObservedCounts
        if (prev == null && observedParentCounts != null) {
            lastObservedCounts = observedParentCounts
            return@LaunchedEffect
        }
        if (shouldRefreshSubagentListOnParentCountChange(prev, observedParentCounts)) {
            delay(SUBAGENT_COUNT_SYNC_COALESCE_MS)
            lastObservedCounts = observedParentCounts
            refreshNonce++
        }
    }

    // 120ms fallback gate: fast LAN responses populate BEFORE sheet mount so frame 1 already has all cards;
    // slower responses still open cleanly at 120ms with a fixed-height 0.84f skeleton and smooth Crossfade.
    LaunchedEffect(parentSessionId) {
        if (!readyToPresent) {
            delay(SubagentInspectorCache.PRELOAD_GATE_TIMEOUT_MS)
            readyToPresent = true
        }
    }

    LaunchedEffect(parentSessionId, refreshNonce) {
        refreshing = true
        if (!hasHydrated) loading = true
        error = null
        val res = withContext(Dispatchers.IO) {
            runCatching {
                resources.children()
            }
        }
        res.onSuccess { fetched ->
            SubagentInspectorCache.put(parentSessionId, fetched)
            items = fetched
            hasHydrated = true
            readyToPresent = true
        }.onFailure { err ->
            if (!hasHydrated) {
                error = err.message ?: ctx.getString(R.string.dialog_subagent_load_list_failed)
            }
            readyToPresent = true
        }
        loading = false
        refreshing = false
    }

    if (!readyToPresent) return

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        val inspecting = selectedSub
        if (inspecting == null) {
            SubagentListPanel(
                items = items,
                loading = loading,
                refreshing = refreshing,
                hasHydrated = hasHydrated,
                error = error,
                filterMode = filterMode,
                onFilterChange = { filterMode = it },
                onRefresh = { refreshNonce++ },
                onInspect = { selectedSub = it },
                onDismiss = onDismiss,
                night = night,
                palette = palette,
                tokens = tokens
            )
        } else {
            SubagentReadOnlyDetailPanel(
                sub = inspecting,
                resources = resources,
                night = night,
                palette = palette,
                tokens = tokens,
                onBack = { selectedSub = null },
                onOpenAsChat = { onOpenAsChat(inspecting) },
                onToast = onToast,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun SubagentListPanel(
    items: List<PocketModels.SessionItem>,
    loading: Boolean,
    refreshing: Boolean,
    hasHydrated: Boolean,
    error: String?,
    filterMode: String,
    onFilterChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onInspect: (PocketModels.SessionItem) -> Unit,
    onDismiss: () -> Unit,
    night: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens
) {
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge
    val pillIdleBg = tokens.pillIdleBg
    val filterIdleBg = tokens.insetBg
    val fallbackSubagentName = stringResource(R.string.dialog_subagent_fallback_name)
    val runningCount = remember(items) { items.count { SubagentInspectorModels.isRunningStatus(it.status) } }
    var searchQuery by remember { mutableStateOf("") }
    val denseMode = items.size > 12
    val filtered = remember(items, filterMode, searchQuery, fallbackSubagentName) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        items
            .asSequence()
            .filter { sub ->
                val isRun = SubagentInspectorModels.isRunningStatus(sub.status)
                val modeOk = filterMode != "running" || isRun
                if (!modeOk) return@filter false
                if (q.isEmpty()) return@filter true
                SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName).lowercase(Locale.ROOT).contains(q) ||
                    sub.displayTitle.lowercase(Locale.ROOT).contains(q) ||
                    sub.preview.lowercase(Locale.ROOT).contains(q) ||
                    sub.modelId.lowercase(Locale.ROOT).contains(q)
            }
            .sortedBy { if (SubagentInspectorModels.isRunningStatus(it.status)) 0 else 1 }
            .toList()
    }
    val subtitleText = if (loading && !hasHydrated) {
        stringResource(R.string.dialog_subagent_syncing)
    } else {
        SubagentInspectorModels.formatHeaderSubtitleLocalized(activeCount = runningCount, totalCount = items.size)
    }
    val listPhase = when {
        loading && !hasHydrated -> SubagentListPhase.SKELETON
        error != null && items.isEmpty() -> SubagentListPhase.ERROR
        filtered.isEmpty() -> SubagentListPhase.EMPTY
        else -> SubagentListPhase.CONTENT
    }
    val filterTabs = listOf(
        "all" to stringResource(R.string.dialog_subagent_filter_all, items.size),
        "running" to stringResource(R.string.dialog_subagent_filter_running, runningCount)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.84f)
            .padding(horizontal = 16.dp)
            .padding(bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(R.string.dialog_subagent_board_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitleText,
                    fontSize = 11.sp,
                    color = if (runningCount > 0) DreamColors.Live else inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(pillIdleBg)
                    .border(0.8.dp, glassEdge, CircleShape)
                    .clickable(enabled = !refreshing, onClick = onRefresh)
            ) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = accent)
                } else {
                    Icon(
                        Icons.Rounded.Refresh,
                        stringResource(R.string.dialog_subagent_refresh_desc),
                        tint = inkMain,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filterTabs.forEach { (key, label) ->
                val active = filterMode == key
                Box(
                    modifier = Modifier
                        .clip(ContinuousCapsule)
                        .background(if (active) accent else filterIdleBg)
                        .border(0.75.dp, if (active) Color.Transparent else glassEdge, ContinuousCapsule)
                        .clickable { onFilterChange(key) }
                        .padding(horizontal = 11.dp, vertical = 5.5.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Color.White else inkMain,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        if (items.size > 8) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        stringResource(R.string.dialog_subagent_search_placeholder, items.size),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                shape = ContinuousRoundedRectangle(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        Crossfade(
            targetState = listPhase,
            animationSpec = tween(durationMillis = 180),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "subagentListPhase"
        ) { phase ->
            when (phase) {
                SubagentListPhase.SKELETON -> SubagentListSkeleton(
                    night = night,
                    tokens = tokens,
                )
                SubagentListPhase.ERROR -> Box(
                    modifier = Modifier.fillMaxSize().padding(vertical = 12.dp),
                    contentAlignment = Alignment.TopStart
                ) {
                    Text(error.orEmpty(), fontSize = 12.5.sp, color = DreamColors.Danger)
                }
                SubagentListPhase.EMPTY -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .adaptiveThemeCard(night = night, glassShape = ContinuousRoundedRectangle(18.dp), paperCorner = 6.dp)
                        .padding(18.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (filterMode == "running") R.string.dialog_subagent_empty_running
                            else R.string.dialog_subagent_empty_all
                        ),
                        fontSize = 12.5.sp,
                        color = inkSub
                    )
                }
                SubagentListPhase.CONTENT -> {
                    val listState = rememberLazyListState()
                    val showRail by remember(listState, filtered.size) {
                        derivedStateOf { listState.showOverflowFastScroller(filtered.size, minItems = 3) }
                    }
                    val runningLabel = stringResource(R.string.status_running)
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                            contentPadding = PaddingValues(end = if (showRail) 12.dp else 0.dp, bottom = 12.dp)
                        ) {
                    items(
                        items = filtered,
                        key = { it.id },
                        contentType = { if (SubagentInspectorModels.isRunningStatus(it.status)) "subagent_running" else "subagent_idle" }
                    ) { sub ->
                        val row = remember(
                            sub.id,
                            sub.status,
                            sub.preview,
                            sub.subagentNickname,
                            sub.subagentRole,
                            sub.displayTitle,
                            sub.timestampMs,
                            sub.updatedAt,
                            sub.modelId,
                            fallbackSubagentName
                        ) {
                            val running = SubagentInspectorModels.isRunningStatus(sub.status)
                            SubagentRowDisplay(
                                isRunning = running,
                                badgeTitle = SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName),
                                cleanedPreview = SubagentInspectorModels.prepareListPreview(sub.preview),
                                compactTime = SessionDisplayFormatters.compactRelativeTime(sub.timestampMs)
                                    .ifEmpty { PocketModels.shortTime(sub.updatedAt) },
                                shortModelId = sub.modelId.take(18),
                            )
                        }
                        val railColor = if (row.isRunning) DreamColors.Live else accent.copy(alpha = 0.55f)
                        val modelPillBg = tokens.insetBg

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .adaptiveThemeCard(
                                    night = night,
                                    glassShape = ContinuousRoundedRectangle(18.dp),
                                    paperCorner = 6.dp,
                                    tint = if (row.isRunning) DreamColors.Live else Color.Unspecified
                                )
                                .clickable { onInspect(sub) }
                                .padding(horizontal = 12.dp, vertical = 11.dp)
                                .drawBehind {
                                    val barW = 3.5.dp.toPx()
                                    val barPadY = 2.dp.toPx()
                                    val barH = (size.height - barPadY * 2f).coerceAtLeast(10.dp.toPx())
                                    drawRoundRect(
                                        color = railColor,
                                        topLeft = Offset(0f, barPadY),
                                        size = Size(barW, barH),
                                        cornerRadius = CornerRadius(barW * 0.5f),
                                    )
                                }
                                .padding(start = 13.5.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        Modifier
                                            .size(6.5.dp)
                                            .clip(CircleShape)
                                            .background(if (row.isRunning) DreamColors.Live else inkSub.copy(alpha = 0.45f))
                                    )
                                    Text(
                                        text = row.badgeTitle,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = inkMain,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (row.shortModelId.isNotBlank()) {
                                        Text(
                                            text = row.shortModelId,
                                            fontSize = 9.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = inkSub,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .clip(ContinuousCapsule)
                                                .background(modelPillBg)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = if (row.isRunning) {
                                            stringResource(R.string.status_running)
                                        } else {
                                            row.compactTime.ifBlank { stringResource(DreamColors.statusLabelRes(sub.status)) }
                                        },
                                        fontSize = 10.5.sp,
                                        fontWeight = if (row.isRunning) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (row.isRunning) DreamColors.Live else inkSub,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                if (row.cleanedPreview.isNotBlank()) {
                                    Text(
                                        text = rememberPreviewMarkdown(row.cleanedPreview, night, inkMain),
                                        fontSize = if (denseMode && !row.isRunning) 11.5.sp else 12.sp,
                                        color = inkSub,
                                        maxLines = if (denseMode && !row.isRunning) 1 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = if (denseMode && !row.isRunning) 15.sp else 16.5.sp
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.dialog_subagent_card_cta),
                                        fontSize = 11.5.sp,
                                        color = accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                        }
                        if (showRail && filtered.isNotEmpty()) {
                            ListFastScroller(
                                rowCount = filtered.size,
                                description = stringResource(
                                    R.string.common_fast_scroll_named,
                                    stringResource(R.string.dialog_subagent_board_title)
                                ),
                                previewAt = { idx ->
                                    filtered.getOrNull(idx)?.let { sub ->
                                        val isRun = SubagentInspectorModels.isRunningStatus(sub.status)
                                        FastScrollPreview(
                                            position = "${idx + 1} / ${filtered.size}",
                                            title = SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName),
                                            detail = if (isRun) runningLabel else ""
                                        )
                                    }
                                },
                                listState = listState,
                                hasHeaderRow = false,
                                paper = tokens.paper,
                                night = night,
                                palette = palette,
                                ink = inkMain,
                                secondary = inkSub,
                                accent = accent,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentListSkeleton(
    night: Boolean,
    tokens: AdaptiveSheetTokens,
) {
    val barColor = if (tokens.paper) {
        tokens.edge.copy(alpha = if (night) 0.48f else 0.55f)
    } else {
        tokens.insetBg.copy(alpha = if (night) 0.85f else 0.92f)
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        repeat(5) { idx ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .adaptiveThemeCard(
                        night = night,
                        glassShape = ContinuousRoundedRectangle(18.dp),
                        paperCorner = 6.dp,
                    )
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .height(13.dp)
                                .fillMaxWidth(if (idx % 2 == 0) 0.46f else 0.38f)
                                .clip(ContinuousCapsule)
                                .background(barColor)
                        )
                        Spacer(Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(11.dp)
                                .clip(ContinuousCapsule)
                                .background(barColor.copy(alpha = barColor.alpha * 0.72f))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(11.dp)
                            .fillMaxWidth(if (idx % 2 == 0) 0.86f else 0.74f)
                            .clip(ContinuousCapsule)
                            .background(barColor.copy(alpha = barColor.alpha * 0.65f))
                    )
                }
            }
        }
    }
}

@Composable
private fun SubagentReadOnlyDetailPanel(
    sub: PocketModels.SessionItem,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens,
    onBack: () -> Unit,
    onOpenAsChat: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge
    val pillIdleBg = tokens.pillIdleBg
    val cachedDetail = remember(sub.id) { SubagentInspectorCache.getDetail(sub.id) }
    var refreshNonce by remember(sub.id) { mutableIntStateOf(0) }
    var loading by remember(sub.id) { mutableStateOf(cachedDetail == null) }
    var refreshing by remember(sub.id) { mutableStateOf(true) }
    var error by remember(sub.id) { mutableStateOf<String?>(null) }
    var detail by remember(sub.id) { mutableStateOf(cachedDetail?.detail) }
    var briefExpanded by remember(sub.id) { mutableStateOf(false) }
    var stepsExpanded by remember(sub.id) { mutableStateOf(false) }
    val isRunning = SubagentInspectorModels.isRunningStatus(sub.status)
    val fallbackSubagentName = stringResource(R.string.dialog_subagent_fallback_name)
    val roleBadge = remember(sub.id, sub.subagentNickname, sub.subagentRole, sub.displayTitle, fallbackSubagentName) {
        SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName)
    }
    val backToListDesc = stringResource(R.string.dialog_subagent_back_desc)
    val openFullChatDesc = stringResource(R.string.dialog_subagent_open_chat_desc)

    LaunchedEffect(sub.id, refreshNonce) {
        refreshing = true
        if (detail == null) loading = true
        error = null
        val res = withContext(Dispatchers.IO) {
            runCatching {
                resources.childDetail(sub.id)
            }
        }
        res.onSuccess { fetched ->
            SubagentInspectorCache.putDetail(sub.id, fetched)
            detail = fetched
        }.onFailure { err ->
            if (detail == null) {
                error = err.message ?: ctx.getString(R.string.dialog_subagent_load_detail_failed)
            }
        }
        loading = false
        refreshing = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.84f)
            .padding(horizontal = 16.dp)
            .padding(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Detail Header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(pillIdleBg)
                    .border(0.8.dp, glassEdge, CircleShape)
                    .semantics { contentDescription = backToListDesc }
                    .clickable(onClick = onBack)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = inkMain, modifier = Modifier.size(16.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(roleBadge, fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = listOfNotNull(
                        if (isRunning) stringResource(R.string.status_running) else stringResource(DreamColors.statusLabelRes(sub.status)),
                        sub.modelId.takeIf { it.isNotBlank() },
                        stringResource(R.string.dialog_subagent_readonly_view)
                    ).joinToString(" · "),
                    fontSize = 11.sp,
                    color = if (isRunning) DreamColors.Live else inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(pillIdleBg)
                    .border(0.8.dp, glassEdge, CircleShape)
                    .clickable(enabled = !refreshing) { refreshNonce++ }
            ) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = accent)
                } else {
                    Icon(
                        Icons.Rounded.Refresh,
                        stringResource(R.string.dialog_subagent_refresh_detail_desc),
                        tint = inkMain,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
        }

        val detailPhase = when {
            loading && detail == null -> 0
            error != null && detail == null -> 1
            else -> 2
        }
        Crossfade(
            targetState = detailPhase,
            animationSpec = tween(durationMillis = 160),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "subagentDetailPhase"
        ) { phase ->
            when (phase) {
                0 -> SubagentListSkeleton(night = night, tokens = tokens)
                1 -> Box(Modifier.fillMaxSize()) {
                    Text(error.orEmpty(), fontSize = 12.5.sp, color = DreamColors.Danger)
                }
                else -> {
                val view = detail
                val detailScroll = rememberScrollState()
                val showDetailRail by remember(detailScroll) {
                    derivedStateOf { ScrollStateFastScrollMath.shouldShow(detailScroll.maxValue) }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(detailScroll)
                        .padding(end = if (showDetailRail) 12.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Section 1: Final Conclusion FIRST (highlighted at top)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .adaptiveThemeCard(
                                night = night,
                                glassShape = ContinuousRoundedRectangle(18.dp),
                                paperCorner = 6.dp,
                                tint = if (isRunning) DreamColors.Live else accent
                            )
                            .padding(14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = stringResource(
                                        if (isRunning) R.string.dialog_subagent_latest_output
                                        else R.string.dialog_subagent_final_conclusion
                                    ),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isRunning) DreamColors.Live else accent,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!view?.finalConclusion.isNullOrBlank()) {
                                    Text(
                                        text = stringResource(R.string.dialog_subagent_copy_conclusion),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent,
                                        modifier = Modifier
                                            .clip(ContinuousCapsule)
                                            .background(accent.copy(alpha = if (night) 0.18f else 0.10f))
                                            .clickable {
                                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText("subagent-conclusion", view?.finalConclusion.orEmpty()))
                                                onToast(ctx.getString(R.string.dialog_subagent_copied_conclusion))
                                            }
                                            .padding(horizontal = 9.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (view?.finalConclusion.isNullOrBlank()) {
                                Text(
                                    text = stringResource(
                                        if (isRunning) R.string.dialog_subagent_running_placeholder
                                        else R.string.dialog_subagent_empty_conclusion
                                    ),
                                    fontSize = 12.5.sp,
                                    color = inkSub,
                                    lineHeight = 18.sp
                                )
                            } else {
                                CompositionLocalProvider(LocalContentColor provides inkMain) {
                                    ChatMarkdown(
                                        content = view!!.finalConclusion,
                                        nightMode = night,
                                        accent = accent,
                                        stableKey = "sub-final-${sub.id}",
                                        isStreaming = false
                                    )
                                }
                            }
                        }
                    }

                    // Section 2: Task Brief (bounded scrollable Markdown when expanded; cleaned 3-line summary when collapsed)
                    val brief = view?.taskBrief.orEmpty()
                    if (brief.isNotBlank()) {
                        val briefCardShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(16.dp)
                        val briefCardBg = tokens.insetBg
                        val briefCountLabel = SubagentInspectorModels.formatCompactCharCountLocalized(brief)
                        val briefSummary = remember(brief) { SubagentInspectorModels.cleanBriefSummary(brief) }
                        val actionPillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(briefCardShape)
                                .background(briefCardBg)
                                .border(0.75.dp, glassEdge, briefCardShape)
                                .padding(13.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { briefExpanded = !briefExpanded }
                                ) {
                                    Text(
                                        text = stringResource(R.string.dialog_subagent_task_brief),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkSub,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    if (briefCountLabel.isNotEmpty()) {
                                        Text(
                                            text = "· $briefCountLabel",
                                            fontSize = 10.5.sp,
                                            color = inkSub.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                    if (briefExpanded) {
                                        Text(
                                            text = stringResource(R.string.common_copy),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .clip(actionPillShape)
                                                .background(accent.copy(alpha = if (night) 0.18f else 0.10f))
                                                .clickable {
                                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    cm.setPrimaryClip(ClipData.newPlainText("subagent-brief", brief))
                                                    onToast(ctx.getString(R.string.dialog_subagent_copied_brief))
                                                }
                                                .padding(horizontal = 8.dp, vertical = 2.5.dp)
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier
                                            .clip(actionPillShape)
                                            .background(accent.copy(alpha = if (night) 0.14f else 0.08f))
                                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (briefExpanded) R.string.common_collapse else R.string.common_expand
                                            ),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier
                                                .size(13.dp)
                                                .graphicsLayer { rotationZ = if (briefExpanded) 180f else 0f }
                                        )
                                    }
                                }
                                if (briefExpanded) {
                                    HorizontalDivider(thickness = 0.6.dp, color = glassEdge.copy(alpha = 0.45f))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = SubagentInspectorModels.BRIEF_EXPANDED_MAX_HEIGHT_DP.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        CompositionLocalProvider(LocalContentColor provides inkMain) {
                                            ChatMarkdown(
                                                content = brief,
                                                nightMode = night,
                                                accent = accent,
                                                onAccentSurface = false,
                                                stableKey = "sub-brief-${sub.id}",
                                                isStreaming = false
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        text = briefSummary,
                                        fontSize = 12.sp,
                                        color = inkMain.copy(alpha = 0.90f),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = 17.5.sp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { briefExpanded = true }
                                    )
                                }
                            }
                        }
                    }

                    // Section 3: Collapsible Process Timeline
                    val steps = view?.processSteps.orEmpty()
                    if (steps.isNotEmpty()) {
                        val stepsShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(16.dp)
                        val stepsBg = tokens.insetBg
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(stepsShape)
                                .background(stepsBg)
                                .border(0.75.dp, glassEdge, stepsShape)
                                .padding(13.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().clickable { stepsExpanded = !stepsExpanded }
                                ) {
                                    Text(
                                        text = stringResource(R.string.dialog_subagent_process_steps, steps.size),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkMain,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = inkSub,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .graphicsLayer { rotationZ = if (stepsExpanded) 180f else 0f }
                                    )
                                }
                                AnimatedVisibility(visible = stepsExpanded) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        steps.forEachIndexed { idx, step ->
                                            HorizontalDivider(thickness = 0.6.dp, color = glassEdge.copy(alpha = 0.45f))
                                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(
                                                    text = stringResource(
                                                        R.string.dialog_subagent_step_header,
                                                        idx + 1,
                                                        stringResource(
                                                            if (step.role == "user") R.string.dialog_subagent_step_user
                                                            else R.string.dialog_subagent_step_output
                                                        )
                                                    ),
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = accent
                                                )
                                                Text(
                                                    text = step.text,
                                                    fontSize = 12.sp,
                                                    color = inkSub,
                                                    lineHeight = 17.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                ScrollStateFastScroller(
                    scrollState = detailScroll,
                    description = stringResource(R.string.common_fast_scroll_named, roleBadge),
                    paper = paper,
                    night = night,
                    secondary = inkSub,
                    accent = accent,
                    modifier = Modifier.fillMaxSize()
                )
                }
            }
        }
        }

        // Refined Bottom Bar: hairline divider + calm left status + single-line primary capsule CTA
        val barSpec = remember(paper, night, palette) {
            resolveSubagentInspectorBottomBarSpec(paper = paper, night = night, palette = palette)
        }
        val ctaShape = ContinuousCapsule
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.6.dp, color = barSpec.dividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    SubagentReadOnlyEyeIcon(
                        tint = inkSub.copy(alpha = 0.78f),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(barSpec.readOnlyLabelRes),
                        fontSize = 11.5.sp,
                        color = inkSub.copy(alpha = 0.84f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(ctaShape)
                        .background(
                            brush = Brush.horizontalGradient(
                                listOf(barSpec.ctaBgStart, barSpec.ctaBgEnd)
                            ),
                            shape = ctaShape
                        )
                        .border(barSpec.ctaBorderWidthDp.dp, barSpec.ctaBorder, ctaShape)
                        .semantics { contentDescription = openFullChatDesc }
                        .clickable(role = Role.Button, onClick = onOpenAsChat)
                        .padding(horizontal = 15.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = stringResource(barSpec.ctaLabelRes),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = barSpec.ctaInk,
                            maxLines = 1,
                            softWrap = false
                        )
                        SubagentEnterArrowIcon(
                            tint = barSpec.ctaInk,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}
