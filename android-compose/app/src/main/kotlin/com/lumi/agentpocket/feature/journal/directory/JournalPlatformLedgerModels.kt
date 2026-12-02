package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt

internal enum class JournalQuotaSeverity {
    NORMAL,
    WARNING,
    CRITICAL,
    STALE
}

internal enum class JournalLedgerLayoutMode {
    NO_QUOTA,
    SINGLE_POOL_SINGLE_WINDOW,
    SINGLE_POOL_DUAL_WINDOW,
    MULTI_POOL_GRID
}

internal data class JournalWindowProjection(
    val label: String,
    val remainingPct: Double,
    val roundedPct: Int,
    val fillFraction: Float,
    val countdownCompact: String,
    val countdownVerbose: String,
    val severity: JournalQuotaSeverity,
    val isSecondary: Boolean,
    val isLongWindow: Boolean = isSecondary,
    val resetsAtSec: Long? = null
)

internal data class JournalPoolProjection(
    val title: String,
    val primary: JournalWindowProjection,
    val secondary: JournalWindowProjection? = null
) {
    val isDualWindow: Boolean get() = secondary != null
}

internal data class JournalPlatformLedgerRowModel(
    val platform: String,
    val sessionCount: Int,
    val runningCount: Int,
    val subtitle: String,
    val accountBadge: String,
    val stale: Boolean,
    val layoutMode: JournalLedgerLayoutMode,
    val pools: List<JournalPoolProjection>,
    val trailingBadge: String?,
    val account: WorkbenchModels.AccountQuotaOverview? = null,
    val hasStaleTrailingBadge: Boolean = false
)

internal object JournalQuotaBarSpec {
    const val DUAL_TOTAL_HEIGHT_DP = 12f
    const val DUAL_TOP_RAIL_DP = 5f
    const val DUAL_GAP_DP = 2f
    const val DUAL_BOTTOM_RAIL_DP = 5f
    const val SINGLE_TOTAL_HEIGHT_DP = 9f
    const val CORNER_RADIUS_DP = 4f
    const val BORDER_WIDTH_DP = 0.5f
    const val LEGEND_DOT_DP = 7.5f
    const val GRID_LEGEND_DOT_DP = 7f
}

internal object JournalPlatformLedgerModels {

    private const val MIN_NON_ZERO_FILL = 0.03f

    // Fresh light grass green (5h) paired with crisp fountain-pen cobalt blue (7d) on cotton paper (Day) & charcoal paper (Night).
    // Overrides can be pushed live via signed UiRemoteConfig (`colors` block) without rebuilding the APK.
    internal val DAY_SHORT_WINDOW_INK = Color(0xFF52B788)   // Fresh Light Grass Green (清透浅草绿, H ~152°)
    internal val NIGHT_SHORT_WINDOW_INK = Color(0xFF6EE7B7) // Soft Light Mint-Grass Green (柔和浅草绿, H ~156°)
    internal val DAY_LONG_WINDOW_INK = Color(0xFF2B5FC2)    // Crisp Fountain-Pen Cobalt Blue (清透钢笔蓝, H ~220°)
    internal val NIGHT_LONG_WINDOW_INK = Color(0xFF60A5FA)  // Luminous Sky-Cobalt Blue (晴空蓝, H ~213°)
    internal val DAY_WARNING_INK = Color(0xFFC4711E)        // Warm Ochre Amber (H ~30°)
    internal val NIGHT_WARNING_INK = Color(0xFFE6A14E)      // Luminous Amber (H ~33°)
    internal val DAY_CRITICAL_INK = Color(0xFFB83232)       // Vermilion Crimson (H ~0°)
    internal val NIGHT_CRITICAL_INK = Color(0xFFE86A6A)     // Coral Crimson (H ~0°)
    internal val DAY_STALE_INK = Color(0xFFB4651E)          // Aged Ochre
    internal val NIGHT_STALE_INK = Color(0xFFE5A454)        // Warm Ochre

    /**
     * Converts a 0..100 remaining percentage into a rail fill fraction:
     * - `<= 0%` (or non-finite) renders as an empty track (`0f`), never falsely filled
     * - tiny non-zero percentages (`> 0%`) retain a subtle visible floor (`0.03f`)
     * - `>= 100%` clamps cleanly to `1f`
     */
    fun fillFractionFor(remainingPct: Double): Float {
        if (!remainingPct.isFinite() || remainingPct <= 0.0) return 0f
        if (remainingPct >= 100.0) return 1f
        return (remainingPct / 100.0).toFloat().coerceIn(MIN_NON_ZERO_FILL, 1f)
    }

    fun severityFor(remainingPct: Double, stale: Boolean): JournalQuotaSeverity = when {
        stale -> JournalQuotaSeverity.STALE
        remainingPct <= 10.0 -> JournalQuotaSeverity.CRITICAL
        remainingPct <= 25.0 -> JournalQuotaSeverity.WARNING
        else -> JournalQuotaSeverity.NORMAL
    }

    /**
     * Archival ink colors for Paper Journal's dual-rail and single-window scale bars:
     * - Short window (`5h`): Fresh light grass green (day `#52B788` / night `#6EE7B7`)
     * - Long window (`7d`): Crisp cobalt/sky blue (day `#2B5FC2` / night `#60A5FA`)
     * - Both healthy colors can be hot-overridden via signed [UiRemoteConfig] (`colors`)
     * - Low quota / stale states override both rails to warm warning amber (`<=25%`) or crimson (`<=10%`)
     */
    fun railColor(
        severity: JournalQuotaSeverity,
        isSecondary: Boolean,
        night: Boolean,
        uiConfig: UiRemoteConfig = UiRemoteConfig()
    ): Color = when (severity) {
        JournalQuotaSeverity.STALE -> if (night) NIGHT_STALE_INK else DAY_STALE_INK
        JournalQuotaSeverity.CRITICAL -> if (night) NIGHT_CRITICAL_INK else DAY_CRITICAL_INK
        JournalQuotaSeverity.WARNING -> if (night) NIGHT_WARNING_INK else DAY_WARNING_INK
        JournalQuotaSeverity.NORMAL -> if (isSecondary) {
            uiConfig.paperQuotaLongColor(
                night = night,
                fallback = if (night) NIGHT_LONG_WINDOW_INK else DAY_LONG_WINDOW_INK
            )
        } else {
            uiConfig.paperQuotaShortColor(
                night = night,
                fallback = if (night) NIGHT_SHORT_WINDOW_INK else DAY_SHORT_WINDOW_INK
            )
        }
    }

    fun windowColor(
        window: JournalWindowProjection,
        night: Boolean,
        uiConfig: UiRemoteConfig = UiRemoteConfig()
    ): Color = railColor(
        severity = window.severity,
        isSecondary = window.isLongWindow,
        night = night,
        uiConfig = uiConfig
    )

    fun buildPlatformRow(
        platform: String,
        sessionCount: Int,
        runningCount: Int,
        account: WorkbenchModels.AccountQuotaOverview?,
        nowMs: Long,
        sessionsLabel: String = if (sessionCount == 1) "1 session" else "$sessionCount sessions",
        snapshotLabel: String = "Snapshot"
    ): JournalPlatformLedgerRowModel {
        val stale = account?.status == WorkbenchModels.ObservationStatus.STALE
        val rawBadge = compactAccountBadge(account)
        val gauges = extractPlatformPoolGauges(account)
        val pools = gauges.map { gauge ->
            JournalPoolProjection(
                title = gauge.displayName.ifBlank { gauge.poolName },
                primary = buildWindow(gauge.primary, stale = stale, isSecondary = false, nowMs = nowMs),
                secondary = gauge.secondary?.let {
                    buildWindow(it, stale = stale, isSecondary = true, nowMs = nowMs)
                }
            )
        }
        val layoutMode = when {
            pools.isEmpty() -> JournalLedgerLayoutMode.NO_QUOTA
            pools.size >= 2 -> JournalLedgerLayoutMode.MULTI_POOL_GRID
            pools[0].isDualWindow -> JournalLedgerLayoutMode.SINGLE_POOL_DUAL_WINDOW
            else -> JournalLedgerLayoutMode.SINGLE_POOL_SINGLE_WINDOW
        }
        val isStaleFallbackBadge = stale &&
            account.billing?.amount == null &&
            account.plan?.type.isNullOrBlank()
        val subtitleBadge = rawBadge.takeIf {
            it.isNotBlank() && !(isStaleFallbackBadge && layoutMode == JournalLedgerLayoutMode.MULTI_POOL_GRID)
        }
        val subtitle = if (subtitleBadge != null) {
            "$sessionsLabel · $subtitleBadge"
        } else {
            sessionsLabel
        }
        val hasStaleTrailingBadge = stale && layoutMode == JournalLedgerLayoutMode.MULTI_POOL_GRID
        val trailingBadge = when {
            hasStaleTrailingBadge -> snapshotLabel
            else -> null
        }
        return JournalPlatformLedgerRowModel(
            platform = platform,
            sessionCount = sessionCount,
            runningCount = runningCount,
            subtitle = subtitle,
            accountBadge = rawBadge,
            stale = stale,
            layoutMode = layoutMode,
            pools = pools,
            trailingBadge = trailingBadge,
            account = account,
            hasStaleTrailingBadge = hasStaleTrailingBadge
        )
    }

    private fun buildWindow(
        slice: QuotaWindowSlice,
        stale: Boolean,
        isSecondary: Boolean,
        nowMs: Long
    ): JournalWindowProjection {
        val rounded = slice.remainingPct.roundToInt().coerceIn(0, 100)
        return JournalWindowProjection(
            label = slice.label,
            remainingPct = slice.remainingPct,
            roundedPct = rounded,
            fillFraction = fillFractionFor(slice.remainingPct),
            countdownCompact = formatQuotaResetHint(slice.resetsAtSec, slice.remainingPct, nowMs, verbose = false),
            countdownVerbose = formatQuotaResetHint(slice.resetsAtSec, slice.remainingPct, nowMs, verbose = true),
            severity = severityFor(slice.remainingPct, stale),
            isSecondary = isSecondary,
            isLongWindow = slice.usesLongWindowTone(isSecondary),
            resetsAtSec = slice.resetsAtSec
        )
    }
}
