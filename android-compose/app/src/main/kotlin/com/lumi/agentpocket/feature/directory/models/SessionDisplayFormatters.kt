package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure presentation formatters & classifiers for session directory rows and timeline stamps.
 * Kept strictly separated from signed remote UI config verification (`UiConfigStore`).
 */
object SessionDisplayFormatters {
    private val autoSubagentTitle = Regex("^(Antigravity|Codex)\\s*[·•\\-]\\s*[0-9a-fA-F]{6,}.*$")
    private val leadingMdNoise = Regex("^(#+\\s+|>+\\s+|[-*•]\\s+)+")
    private val inlineMdNoise = Regex("[`*_~]+")

    /**
     * Strips noisy raw Markdown prefixes (`###`, `**`, backticks, quotes) from 1-line session previews.
     */
    fun cleanSessionPreview(raw: String): String {
        if (raw.isBlank()) return ""
        val firstLine = raw.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return firstLine
            .replace(leadingMdNoise, "")
            .replace(inlineMdNoise, "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Compact relative session time for uncluttered list rows:
     * - Today -> `HH:mm`
     * - Yesterday -> [yesterdayLabel] (defaults to ZH for JVM unit test compatibility)
     * - Earlier -> `MM-dd`
     */
    fun compactRelativeTime(
        isoOrMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault(),
        yesterdayLabel: String = "昨天"
    ): String {
        if (isoOrMs <= 0L) return ""
        val calNow = Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        val calThen = Calendar.getInstance(tz).apply { timeInMillis = isoOrMs }
        val sameYear = calNow.get(Calendar.YEAR) == calThen.get(Calendar.YEAR)
        val dayDiff = calNow.get(Calendar.DAY_OF_YEAR) - calThen.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }.format(Date(isoOrMs))
            sameYear && dayDiff == 1 -> yesterdayLabel
            else -> SimpleDateFormat("MM-dd", Locale.US).apply { timeZone = tz }.format(Date(isoOrMs))
        }
    }

    fun compactRelativeTime(
        context: Context,
        isoOrMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault()
    ): String = compactRelativeTime(
        isoOrMs = isoOrMs,
        nowMs = nowMs,
        tz = tz,
        yesterdayLabel = context.getString(R.string.home_card_yesterday)
    )

    @Composable
    fun localizedCompactRelativeTime(
        isoOrMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault()
    ): String = compactRelativeTime(
        isoOrMs = isoOrMs,
        nowMs = nowMs,
        tz = tz,
        yesterdayLabel = stringResource(R.string.home_card_yesterday)
    )

    /**
     * Detects auto-spawned helper/subagent sessions (e.g. `Antigravity · e003d7f` / `Done and sent to parent agent.`)
     * so they can be folded cleanly into a collapsible bottom section without cluttering primary conversations.
     */
    fun isSubagentOrAutoSession(title: String, preview: String, status: String): Boolean {
        if (status == "running" || status == "streaming") return false
        val t = title.trim()
        val p = preview.trim()
        if (autoSubagentTitle.matches(t)) return true
        if (p.startsWith("Done and sent to parent agent", ignoreCase = true)) return true
        return false
    }
}
