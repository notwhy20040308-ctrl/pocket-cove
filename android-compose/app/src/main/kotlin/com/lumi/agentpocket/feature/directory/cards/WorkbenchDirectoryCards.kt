package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import java.util.Locale
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Workbench directory card index and shared quota/bento helpers.
 *
 * UI modules under `feature/directory/`:
 * - [UnifiedHomeSessionsSection] (`unified/UnifiedHomeSessions.kt`, unified 3-tab `置顶 | 最近 | 运行中` pager card)
 * - [HomeSessionsTabsProjection] (`directory/HomeSessionsTabsModel.kt`)
 * - [PlatformQuotaGridTile] (`directory/HomePlatformQuotaCards.kt`)
 * - [PoolDualGaugeTile] / [DualWindowGaugeContent] (`directory/HomeDirectoryWidgets.kt`)
 * - [AccountPanel] (`directory/HomeAccountQuotaPanel.kt`)
 */
internal data class QuotaWindowSlice(
    val label: String,
    val durationSeconds: Long,
    val remainingPct: Double,
    val resetsAtSec: Long?
)

internal data class PoolDualGauge(
    val poolName: String,
    val primary: QuotaWindowSlice,
    val secondary: QuotaWindowSlice? = null,
    val displayName: String = poolName
)

internal sealed interface PlatformBentoRow {
    data class Wide(val platform: String) : PlatformBentoRow
    data class PairRow(val left: String, val right: String? = null) : PlatformBentoRow
}

internal fun extractPlatformPoolGauges(account: WorkbenchModels.AccountQuotaOverview?): List<PoolDualGauge> {
    if (account == null) return emptyList()
    return account.quotaPools.mapNotNull { pool ->
        val valid = pool.windows
            .mapNotNull { win ->
                val rem = win.remainingPercent() ?: return@mapNotNull null
                QuotaWindowSlice(
                    label = WorkbenchModels.formatCompactWindowDuration(win.durationSeconds),
                    durationSeconds = win.durationSeconds,
                    remainingPct = rem,
                    resetsAtSec = win.resetsAtSec
                )
            }
            .sortedBy { it.durationSeconds }
        if (valid.isEmpty()) return@mapNotNull null
        PoolDualGauge(
            poolName = shortPoolLabel(pool.name),
            primary = valid.first(),
            secondary = if (valid.size >= 2) valid.last() else null,
            displayName = displayPoolLabel(pool.name)
        )
    }
}

internal fun buildPlatformBentoRows(
    platforms: List<String>,
    isWide: (String) -> Boolean
): List<PlatformBentoRow> {
    val rows = mutableListOf<PlatformBentoRow>()
    val pendingCompact = ArrayDeque<String>()
    val deferredWide = mutableListOf<String>()

    // Pair compact tiles cleanly into balanced 2-column rows while preserving full-width multi-pool Bento cards.
    // When no unpaired compact tile is buffered, emit Wide immediately so a running multi-pool platform stays on Row 1.
    for (p in platforms) {
        if (isWide(p)) {
            if (pendingCompact.isEmpty()) {
                rows.add(PlatformBentoRow.Wide(p))
            } else {
                deferredWide.add(p)
            }
        } else {
            pendingCompact.addLast(p)
            if (pendingCompact.size == 2) {
                rows.add(PlatformBentoRow.PairRow(pendingCompact.removeFirst(), pendingCompact.removeFirst()))
                while (deferredWide.isNotEmpty()) {
                    rows.add(PlatformBentoRow.Wide(deferredWide.removeAt(0)))
                }
            }
        }
    }
    while (deferredWide.isNotEmpty()) {
        rows.add(PlatformBentoRow.Wide(deferredWide.removeAt(0)))
    }
    while (pendingCompact.isNotEmpty()) {
        val left = pendingCompact.removeFirst()
        val right = if (pendingCompact.isNotEmpty()) pendingCompact.removeFirst() else null
        rows.add(PlatformBentoRow.PairRow(left, right))
    }
    return rows
}

internal val LIQUID_GLASS_SHORT_WINDOW_DAY = Color(0xFF40C48E)   // Fresh Light Grass Green (清透浅草绿, H ~155°)
internal val LIQUID_GLASS_SHORT_WINDOW_NIGHT = Color(0xFF6EE7B7) // Soft Light Mint-Grass Green (柔和浅草绿, H ~156°)
internal val LIQUID_GLASS_LONG_WINDOW_DAY = Color(0xFF2563EB)    // Crisp Cobalt Blue (清透钴蓝, H ~221°)
internal val LIQUID_GLASS_LONG_WINDOW_NIGHT = Color(0xFF60A5FA)  // Luminous Sky-Cobalt Blue (晴空蓝, H ~213°)

/**
 * Whether a quota window belongs to the long-horizon (`7d` / multi-day) crisp cobalt-blue slot.
 * - Dual-window pools map shorter (`5h`) to fresh light grass green and longer (`7d`) to crisp blue.
 * - Single-window pools map multi-day windows (`> 24h`, e.g. Codex `7d`) to the same long-window
 *   blue tone so `7d` stays visually consistent across platforms.
 */
internal fun QuotaWindowSlice.usesLongWindowTone(isSecondarySlot: Boolean): Boolean =
    isSecondarySlot || durationSeconds > 86_400L

private val DefaultQuotaSkinTokens: UiSkinTokens by lazy {
    BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = false, palette = "mint")
}

internal fun quotaWindowRingColor(
    remainingPercent: Double,
    stale: Boolean,
    isSecondaryRing: Boolean,
    night: Boolean,
    warnColor: Color = DefaultQuotaSkinTokens.colors.warn,
    dangerColor: Color = DefaultQuotaSkinTokens.colors.danger,
): Color = when {
    stale -> warnColor
    remainingPercent <= 10.0 -> dangerColor
    remainingPercent <= 25.0 -> warnColor
    isSecondaryRing -> if (night) LIQUID_GLASS_LONG_WINDOW_NIGHT else LIQUID_GLASS_LONG_WINDOW_DAY
    else -> if (night) LIQUID_GLASS_SHORT_WINDOW_NIGHT else LIQUID_GLASS_SHORT_WINDOW_DAY
}

internal fun quotaWindowRingColor(
    slice: QuotaWindowSlice,
    stale: Boolean,
    isSecondarySlot: Boolean,
    night: Boolean,
    warnColor: Color = DefaultQuotaSkinTokens.colors.warn,
    dangerColor: Color = DefaultQuotaSkinTokens.colors.danger,
): Color = quotaWindowRingColor(
    remainingPercent = slice.remainingPct,
    stale = stale,
    isSecondaryRing = slice.usesLongWindowTone(isSecondarySlot),
    night = night,
    warnColor = warnColor,
    dangerColor = dangerColor,
)

internal fun quotaBarColor(
    remainingPercent: Double,
    stale: Boolean,
    warnColor: Color = DefaultQuotaSkinTokens.colors.warn,
    dangerColor: Color = DefaultQuotaSkinTokens.colors.danger,
    liveColor: Color = DefaultQuotaSkinTokens.colors.live,
): Color = when {
    stale -> warnColor
    remainingPercent <= 10.0 -> dangerColor
    remainingPercent <= 25.0 -> warnColor
    else -> liveColor
}

internal fun shortPoolLabel(raw: String): String = when {
    raw.contains("Claude", ignoreCase = true) -> "Claude"
    raw.contains("Gemini", ignoreCase = true) -> raw.replace(" 模型池", "").trim()
    else -> raw.replace(" 模型池", "").trim()
}

/**
 * Full human-readable pool label for multi-pool headers (e.g. keeps `Claude & GPT` intact
 * instead of collapsing to `Claude`, while stripping redundant ` 模型池` suffixes).
 */
internal fun displayPoolLabel(raw: String): String =
    raw.replace(" 模型池", "")
        .replace(Regex("\\s+"), " ")
        .trim()

/**
 * Shared reset countdown hint across Paper Journal and Liquid Glass skins:
 * - Prevents awkward `"即将重置后重置"` phrasing when reset is imminent
 * - Shows `"满额"` when remaining is 100% with no active reset timer
 */
internal fun formatQuotaResetHint(
    resetsAtSec: Long?,
    remainingPct: Double,
    nowMs: Long,
    verbose: Boolean = false
): String {
    val countdown = WorkbenchModels.formatResetCountdown(resetsAtSec, nowMs)
    if (countdown.isNotEmpty()) {
        return when {
            !verbose -> countdown
            countdown == "即将重置" -> countdown
            else -> "${countdown}后重置"
        }
    }
    val pct = remainingPct.roundToInt().coerceIn(0, 100)
    return if (pct >= 100) "满额" else ""
}

internal fun compactAccountBadge(account: WorkbenchModels.AccountQuotaOverview?): String {
    if (account == null) return ""
    if (account.status == WorkbenchModels.ObservationStatus.UNAVAILABLE) return ""
    account.billing?.amount?.let { amt ->
        val cur = account.billing.currency.orEmpty()
        return "今日 ${WorkbenchModels.formatNumberClean(amt)}$cur"
    }
    val plan = account.plan?.type?.trim().orEmpty()
    if (plan.isNotEmpty()) {
        return when (plan.lowercase(Locale.ROOT)) {
            "prolite" -> "Pro Lite"
            "pro" -> "Pro"
            "plus" -> "Plus"
            else -> plan
        }
    }
    return if (account.status == WorkbenchModels.ObservationStatus.STALE) "快照" else ""
}

@Composable
internal fun localizedQuotaResetHint(
    resetsAtSec: Long?,
    remainingPct: Double,
    nowMs: Long,
    verbose: Boolean = false
): String {
    if (resetsAtSec != null && resetsAtSec > 0L) {
        val diffSec = resetsAtSec - (nowMs / 1000L)
        if (diffSec <= 0L) {
            return stringResource(
                if (verbose) R.string.home_quota_reset_soon else R.string.home_quota_reset_soon_compact
            )
        }
        val countdown = when {
            diffSec < 3600L -> "${(diffSec / 60L).coerceAtLeast(1L)}m"
            diffSec < 86_400L -> {
                val hours = diffSec / 3600L
                val mins = (diffSec % 3600L) / 60L
                if (mins >= 5L) "${hours}h${mins}m" else "${hours}h"
            }
            else -> {
                val days = diffSec / 86_400L
                val hours = (diffSec % 86_400L) / 3600L
                if (hours > 0L) {
                    stringResource(R.string.home_quota_days_hours, days, hours)
                } else {
                    stringResource(R.string.home_quota_days, days)
                }
            }
        }
        return if (verbose) stringResource(R.string.home_quota_resets_in, countdown) else countdown
    }
    val pct = remainingPct.roundToInt().coerceIn(0, 100)
    return if (pct >= 100) stringResource(R.string.home_quota_full) else ""
}

@Composable
internal fun localizedCompactAccountBadge(account: WorkbenchModels.AccountQuotaOverview?): String {
    if (account == null) return ""
    if (account.isSignedOut ||
        account.status == WorkbenchModels.ObservationStatus.UNAVAILABLE ||
        account.status == WorkbenchModels.ObservationStatus.UNSUPPORTED
    ) return ""
    account.billing?.amount?.let { amt ->
        val cur = account.billing.currency.orEmpty()
        return stringResource(R.string.home_account_today_billing, WorkbenchModels.formatNumberClean(amt), cur)
    }
    val plan = account.plan?.type?.trim().orEmpty()
    if (plan.isNotEmpty()) {
        return when (plan.lowercase(Locale.ROOT)) {
            "prolite" -> "Pro Lite"
            "pro" -> "Pro"
            "plus" -> "Plus"
            else -> localizedQuotaPlanType(plan)
        }
    }
    return if (account.status == WorkbenchModels.ObservationStatus.STALE) {
        stringResource(R.string.home_quota_snapshot)
    } else ""
}
