package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import org.json.JSONObject
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private val subagentSystemXmlBlockRegex = Regex(
    """<(environment_context|permissions instructions|collaboration_mode|AGENTS\.md|ADDITIONAL_METADATA)[^>]*>[\s\S]*?</\1>""",
    setOf(RegexOption.IGNORE_CASE)
)
private val subagentUserRequestWrapperRegex = Regex("""</?USER_REQUEST>""", RegexOption.IGNORE_CASE)
private val subagentMdHeadingPrefixRegex = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
private val subagentMdFenceLineRegex = Regex("""(?m)^\s{0,3}(?:`{3,}|~{3,})[^\n]*\r?\n?""")
private val subagentMdBlockquotePrefixRegex = Regex("""(?m)^\s{0,3}>\s?""")
private val subagentMdLinkRegex = Regex("""\[([^\[\]]+)]\([^)]+\)""")
private val subagentMdBoldOrStrikeRegex = Regex("""(\*\*|__|~~)(.+?)\1""")
private val subagentRunningStatuses = setOf("running", "streaming", "waiting")
private val subagentPreviewWhitespaceRegex = Regex("""\s+""")

internal fun subagentStripSystemInjection(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return subagentSystemXmlBlockRegex.replace(raw, "")
        .replace(subagentUserRequestWrapperRegex, "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
}

internal fun subagentExtractDetailView(messages: List<JSONObject>): SubagentInspectorModels.SubagentDetailView {
    val normalized = messages.mapNotNull { m ->
        val id = m.optString("id", "").ifBlank { "msg-${m.hashCode()}" }
        val role = m.optString("role", "assistant").lowercase()
        val rawText = m.optString("text", "")
        val cleaned = if (role == "user") subagentStripSystemInjection(rawText) else rawText.trim()
        if (cleaned.isEmpty()) null else SubagentInspectorModels.ProcessStep(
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
    return SubagentInspectorModels.SubagentDetailView(
        taskBrief = firstUser?.text.orEmpty(),
        finalConclusion = lastAssistant?.text.orEmpty(),
        finalConclusionTime = lastAssistant?.createdAt.orEmpty(),
        processSteps = middleSteps,
        totalMessages = normalized.size
    )
}

internal fun subagentFormatCompactCharCount(text: String): String {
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
internal fun subagentFormatCompactCharCountLocalized(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    val count = trimmed.codePointCount(0, trimmed.length)
    return if (count >= 1000) {
        stringResource(R.string.dialog_subagent_char_count_k, count / 1000.0)
    } else {
        stringResource(R.string.dialog_subagent_char_count, count)
    }
}

internal fun subagentCleanBriefSummary(raw: String?): String {
    val stripped = subagentStripSystemInjection(raw)
    if (stripped.isEmpty()) return ""
    return stripped
        .replace(subagentMdFenceLineRegex, "")
        .replace(subagentMdHeadingPrefixRegex, "")
        .replace(subagentMdBlockquotePrefixRegex, "")
        .replace(subagentMdLinkRegex, "$1")
        .replace(subagentMdBoldOrStrikeRegex, "$2")
        .replace("`", "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
}

internal fun subagentIsRunningStatus(status: String): Boolean = status in subagentRunningStatuses

internal fun subagentFormatHeaderSubtitle(activeCount: Int, totalCount: Int): String =
    if (activeCount > 0) {
        "$activeCount 个运行中 · 共 $totalCount 个 · 点卡片看结论"
    } else {
        "共 $totalCount 个 · 点卡片看结论"
    }

@Composable
internal fun subagentFormatHeaderSubtitleLocalized(activeCount: Int, totalCount: Int): String =
    if (activeCount > 0) {
        stringResource(R.string.dialog_subagent_subtitle_active, activeCount, totalCount)
    } else {
        stringResource(R.string.dialog_subagent_subtitle_idle, totalCount)
    }

internal fun subagentPrepareListPreview(raw: String?, maxChars: Int = 180): String {
    val stripped = subagentStripSystemInjection(raw)
    if (stripped.isEmpty()) return ""
    val compact = stripped.replace(subagentPreviewWhitespaceRegex, " ").trim()
    return if (compact.length > maxChars) compact.take(maxChars).trimEnd() + "…" else compact
}

internal fun subagentFormatRoleBadge(sub: PocketModels.SessionItem, fallbackName: String): String {
    val nick = sub.subagentNickname.orEmpty().trim()
    val role = sub.subagentRole.orEmpty().trim()
    return when {
        nick.isNotEmpty() && role.isNotEmpty() -> "$nick · $role"
        nick.isNotEmpty() -> nick
        role.isNotEmpty() -> role
        else -> sub.displayTitle.ifBlank { fallbackName }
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
    tokens: UiSkinTokens
): SubagentInspectorBottomBarSpec {
    val night = tokens.night
    if (!tokens.capabilities.floatingChrome) {
        val stamp = tokens.colors.accent
        return SubagentInspectorBottomBarSpec(
            readOnlyLabel = "只读审阅态",
            ctaLabel = "进入对话",
            ctaBgStart = stamp,
            ctaBgEnd = stamp,
            ctaInk = tokens.colors.onAccent,
            ctaBorder = if (night) Color(0xFFFFFCF3).copy(alpha = 0.09f) else stamp.copy(alpha = 0.28f),
            ctaBorderWidthDp = 0.75f,
            dividerColor = tokens.colors.divider.copy(alpha = 0.72f)
        )
    }
    val accent = tokens.colors.accent
    return SubagentInspectorBottomBarSpec(
        readOnlyLabel = "只读审阅态",
        ctaLabel = "进入对话",
        ctaBgStart = accent.copy(alpha = if (night) 0.90f else 0.94f),
        ctaBgEnd = lerp(accent, Color.White, if (night) 0.14f else 0.10f).copy(alpha = if (night) 0.84f else 0.88f),
        ctaInk = Color.White,
        ctaBorder = Color.White.copy(alpha = if (night) 0.34f else 0.56f),
        ctaBorderWidthDp = 0.8f,
        dividerColor = tokens.colors.divider.copy(alpha = 0.58f)
    )
}

internal fun resolveSubagentInspectorBottomBarSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): SubagentInspectorBottomBarSpec = resolveSubagentInspectorBottomBarSpec(
    BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night, palette = palette)
)

@StringRes
internal fun subagentStatusLabelRes(status: String): Int = when (status) {
    "running" -> R.string.status_running
    "unknown" -> R.string.settings_status_syncing
    "waiting" -> R.string.status_waiting
    "accepted" -> R.string.settings_status_accepted
    "queued" -> R.string.settings_status_queued
    "applied" -> R.string.settings_status_applied
    "uncertain" -> R.string.settings_status_uncertain
    "cancelled" -> R.string.settings_status_cancelled
    "rejected", "error" -> R.string.status_error
    "done", "verified", "completed" -> R.string.settings_status_completed
    else -> R.string.status_idle
}

internal enum class SubagentListPhase {
    SKELETON,
    ERROR,
    EMPTY,
    CONTENT,
}

internal data class SubagentRowDisplay(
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

internal fun filterSubagentInspectorItems(
    items: List<PocketModels.SessionItem>,
    filterMode: String,
    searchQuery: String,
    fallbackSubagentName: String,
): List<PocketModels.SessionItem> {
    val q = searchQuery.trim().lowercase(Locale.ROOT)
    return items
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
