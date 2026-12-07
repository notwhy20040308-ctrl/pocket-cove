package com.lumi.agentpocket.ui.contract.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Semantic tone roles for telemetry / KPI metric values (v3.1 B0 Color Budget Contract).
 * Business screens MUST bind metrics to semantic roles rather than arbitrary hex/tint colors
 * so context occupancy, throughput, cache hit rate, and call counts remain calm monochrome ink
 * while [UiColorTokens.warn] and [UiColorTokens.danger] stay strictly reserved for genuinely
 * actionable errors.
 */
public enum class UiMetricTone {
    /** High-contrast primary data value (`tokens.colors.inkPrimary`). */
    NEUTRAL_PRIMARY,
    /** Secondary / metadata data value (`tokens.colors.inkSecondary`). */
    NEUTRAL_SECONDARY,
}

/**
 * Semantic tone roles for status chips and badges (v3.1 B0 Color Budget Contract).
 * Informational badges (live sync, permissions entry, cache hit, context %) MUST use [NEUTRAL].
 */
public enum class UiStatusTone {
    /** Calm neutral chip (`insetBg` + hairline border + primary/secondary ink). */
    NEUTRAL,
    /** Selected tab / active filter state (single restrained theme accent per sheet). */
    SELECTED_ACCENT,
    /** Reserved strictly for genuinely actionable errors (send failed, offline, permission write failed). */
    ACTIONABLE_ERROR,
}

/**
 * Hot-reloadable visual noise-reduction policy (v3.1 B0).
 * Carried inside `layout.visualPolicy` (already covered by canonical `contentSha256`) and gated
 * by host capability `visual_policy_v1` so older hosts safely keep their last complete screen.
 */
@Immutable
public data class UiVisualPolicy(
    val contextNeutralOnly: Boolean = true,
    val monochromeTelemetryMetrics: Boolean = true,
    val suppressedAlertCodes: Set<String> = DEFAULT_SUPPRESSED_ALERT_CODES,
    val maxAccentRolesPerSheet: Int = 1,
) {
    public fun isAlertSuppressed(code: String): Boolean =
        code.trim().lowercase(java.util.Locale.ROOT) in suppressedAlertCodes

    public companion object {
        public const val CAPABILITY_ID: String = "visual_policy_v1"
        public val DEFAULT_SUPPRESSED_ALERT_CODES: Set<String> = setOf("cache_drop", "near_compaction")
        public val DEFAULT: UiVisualPolicy = UiVisualPolicy()
    }
}

public object UiColorBudgetPolicy {
    public fun resolveMetricColor(tone: UiMetricTone, tokens: UiSkinTokens): Color = when (tone) {
        UiMetricTone.NEUTRAL_PRIMARY -> tokens.colors.inkPrimary
        UiMetricTone.NEUTRAL_SECONDARY -> tokens.colors.inkSecondary
    }

    public fun resolveStatusInk(tone: UiStatusTone, tokens: UiSkinTokens): Color = when (tone) {
        UiStatusTone.NEUTRAL -> tokens.colors.inkPrimary
        UiStatusTone.SELECTED_ACCENT -> tokens.colors.accent
        UiStatusTone.ACTIONABLE_ERROR -> tokens.colors.danger
    }

    public fun resolveContextProgressFill(tokens: UiSkinTokens): Color =
        tokens.colors.inkPrimary.copy(alpha = if (tokens.night) 0.72f else 0.62f)

    public fun resolveContextProgressTrack(tokens: UiSkinTokens): Color =
        tokens.colors.inkSecondary.copy(alpha = 0.15f)

    public fun resolveContextThresholdTick(tokens: UiSkinTokens): Color =
        tokens.colors.inkSecondary.copy(alpha = 0.48f)
}
