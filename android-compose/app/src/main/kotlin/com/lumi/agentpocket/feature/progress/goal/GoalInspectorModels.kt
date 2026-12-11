package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private val GOAL_SLASH_PREFIX = Regex("^/goal(?:\\s+|$)", RegexOption.IGNORE_CASE)
private val PAST_GOAL_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

internal enum class GoalStartDisabledReason {
    NONE,
    OFFLINE,
    READ_ONLY
}

/**
 * Pure extractor for the objective body passed to `/goal` from the inline inspector composer (P-1QC).
 * Strips outer whitespace and a redundant leading `/goal` command token; returns `null` when blank.
 */
internal fun extractGoalCommandObjective(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val cleaned = GOAL_SLASH_PREFIX.replaceFirst(trimmed, "").trim()
    return cleaned.ifEmpty { null }
}

/**
 * Composes a normalized `/goal <objective>` command string for chat-send dispatch (P-1QC).
 * Returns `null` when [raw] has no non-blank objective text.
 */
internal fun formatGoalSlashCommand(raw: String): String? {
    val objective = extractGoalCommandObjective(raw) ?: return null
    return "/goal $objective"
}

/**
 * Pure merger resolving past goals for [GoalInspectorSheet] (P-1QC):
 * - Combines session-level `pastGoals`, `runProgress.pastGoals`, and any completed/terminal
 *   current goal (fallback for older gateways that omit `pastGoals`).
 * - Excludes any goal currently displayed as active, deduplicates newest-first, and caps at 5.
 */
internal fun resolveGoalInspectorPastGoals(
    activeGoalMode: Boolean,
    sessionGoal: RunProgressModels.RunGoal?,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    sessionPastGoals: List<RunProgressModels.RunGoal>,
    limit: Int = 5
): List<RunProgressModels.RunGoal> {
    val liveGoal = if (activeGoalMode) (sessionGoal ?: runProgress?.goal?.takeIf(::isSessionLongGoal)) else null
    val combined = buildList {
        val currentTerminal = listOfNotNull(sessionGoal, runProgress?.goal)
            .firstOrNull { isServerGoalTerminal(it) }
        if (!activeGoalMode && currentTerminal != null) {
            add(
                currentTerminal.copy(
                    status = "completed",
                    mode = currentTerminal.mode.ifBlank { "long_goal" },
                    completedAt = currentTerminal.completedAt.ifBlank { currentTerminal.updatedAt }
                )
            )
        }
        addAll(sessionPastGoals)
        addAll(runProgress?.pastGoals.orEmpty())
    }
    val filtered = if (liveGoal != null) {
        combined.filterNot { RunProgressModels.isSameGoalRecord(it, liveGoal) }
    } else {
        combined
    }
    return RunProgressModels.dedupePastGoals(filtered, limit = limit)
}

internal fun formatPastGoalTimestamp(iso: String?, zoneId: ZoneId = ZoneId.systemDefault()): String {
    val trimmed = iso?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        PAST_GOAL_TIME_FMT.format(Instant.parse(trimmed).atZone(zoneId))
    }.getOrDefault("")
}

internal data class GoalInspectorVisualSpec(
    val paper: Boolean,
    val accentColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val insetBg: Color,
    val dividerColor: Color,
    val doneColor: Color,
    val activeColor: Color,
    val dangerColor: Color,
    val stopBg: Color,
    val stopInk: Color,
    val primaryCtaBg: Color,
    val primaryCtaInk: Color,
    val cornerRadiusDp: Float,
    val noteBg: Color = cardBg,
)

/**
 * Pure dual-skin visual token resolver for [GoalInspectorSheet] (P-1Q3 / P-1QC):
 * - Liquid Glass: crisp warm amber goal highlights over adaptive frosted sheet cards.
 * - Paper Journal: warm vermilion margin seal + archival note stock, 6dp corners,
 *   strictly zero backdrop / zero surfaceVariant / zero emoji.
 */
internal fun resolveGoalInspectorVisualSpec(
    tokens: UiSkinTokens,
    theme: UiSkinTokens,
): GoalInspectorVisualSpec {
    val accent = tokens.colors.sealAccent
    return GoalInspectorVisualSpec(
        paper = !tokens.capabilities.floatingChrome,
        accentColor = accent,
        badgeBg = tokens.colors.softTint(accent),
        badgeInk = accent,
        cardBg = tokens.colors.cardBg,
        cardBorder = tokens.colors.divider,
        insetBg = tokens.colors.insetBg,
        dividerColor = tokens.colors.divider,
        doneColor = tokens.colors.live,
        activeColor = accent,
        dangerColor = tokens.colors.danger,
        stopBg = tokens.colors.danger,
        stopInk = tokens.colors.onAccent,
        primaryCtaBg = accent,
        primaryCtaInk = tokens.colors.onAccent,
        cornerRadiusDp = if (tokens.capabilities.floatingChrome) 16f else 6f,
        noteBg = tokens.colors.badgeBacking,
    )
}

internal fun resolveGoalInspectorVisualSpec(
    paper: Boolean,
    night: Boolean,
    theme: UiSkinTokens
): GoalInspectorVisualSpec {
    val useEditorialSkin = paper
    val provider = BuiltInSkinsBootstrap.resolveProvider(if (useEditorialSkin) "paper_journal" else "liquid_glass")
    val tokens = provider.resolveTokens(night = night, palette = theme.palette)
    return resolveGoalInspectorVisualSpec(tokens = tokens, theme = theme)
}
