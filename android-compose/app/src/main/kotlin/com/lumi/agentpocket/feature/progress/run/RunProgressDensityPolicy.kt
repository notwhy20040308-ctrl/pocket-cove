package com.lumi.agentpocket

import java.util.Locale

/**
 * Three-tier Dynamic-Island density policy for the bottom runtime/background progress bar
 * and active `/goal` card (P-67P):
 * - [MICRO_PILL] (L1, default): narrow content-wrapping floating pill (~28dp tall) showing live
 *   pulse dot, compact step/task badge, and tabular timer without blocking horizontal chat width.
 * - [SUMMARY_BAR] (L2): full-width 1-line live summary bar (headline + timer + steps + actions).
 * - [INLINE_EXPANDED] (L3): full inline scrollable preview of steps, tools, subagents, and changes.
 *
 * Mirrors [ChatTopBarDensityTier] gesture direction: because the runtime pill docks at the bottom
 * above the composer, swiping UP expands (`L1 -> L2 -> L3`) and swiping DOWN collapses (`L3 -> L2 -> L1`).
 * Persisted locally per session; attention-needed states auto-elevate to at least [SUMMARY_BAR]
 * without overwriting the user's preferred rest tier.
 */
enum class RunProgressDensityTier(val storedValue: String) {
    MICRO_PILL("l1"),
    SUMMARY_BAR("l2"),
    INLINE_EXPANDED("l3");

    fun stepExpand(): RunProgressDensityTier = when (this) {
        MICRO_PILL -> SUMMARY_BAR
        SUMMARY_BAR -> INLINE_EXPANDED
        INLINE_EXPANDED -> INLINE_EXPANDED
    }

    fun stepCollapse(): RunProgressDensityTier = when (this) {
        MICRO_PILL -> MICRO_PILL
        SUMMARY_BAR -> MICRO_PILL
        INLINE_EXPANDED -> SUMMARY_BAR
    }

    companion object {
        val DEFAULT: RunProgressDensityTier = MICRO_PILL
        const val DRAG_STEP_THRESHOLD_DP = 22f

        fun fromStored(raw: String?): RunProgressDensityTier {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.storedValue == clean } ?: DEFAULT
        }

        /**
         * Mirror symmetry with top bar:
         * - Swipe UP (negative Y delta) expands toward [INLINE_EXPANDED].
         * - Swipe DOWN (positive Y delta) collapses toward [MICRO_PILL].
         */
        fun resolveVerticalDragTarget(
            current: RunProgressDensityTier,
            totalDragDeltaPx: Float,
            thresholdPx: Float,
        ): RunProgressDensityTier {
            val safeThreshold = thresholdPx.coerceAtLeast(8f)
            return when {
                totalDragDeltaPx <= -safeThreshold -> current.stepExpand()
                totalDragDeltaPx >= safeThreshold -> current.stepCollapse()
                else -> current
            }
        }

        /**
         * Resolves the effective display tier given attention urgency and expandable content availability:
         * - Attention states (pending approval, disconnect/error, stale wait, blocked goal) auto-surface
         *   at least [SUMMARY_BAR] so actionable alerts are never hidden inside [MICRO_PILL].
         * - When there is no inline detail drawer to expand, [INLINE_EXPANDED] clamps cleanly to [SUMMARY_BAR].
         */
        fun resolveEffectiveTier(
            preferred: RunProgressDensityTier,
            needsAttention: Boolean,
            hasExpandableContent: Boolean,
        ): RunProgressDensityTier {
            val elevated = if (needsAttention && preferred == MICRO_PILL) SUMMARY_BAR else preferred
            return if (!hasExpandableContent && elevated == INLINE_EXPANDED) SUMMARY_BAR else elevated
        }

        private fun storageKey(sessionId: String): String =
            "run_progress_tier:${sessionId.trim()}"

        fun readForSession(store: PocketStore, sessionId: String): RunProgressDensityTier {
            if (sessionId.isBlank()) return DEFAULT
            return fromStored(store.get(storageKey(sessionId), ""))
        }

        fun writeForSession(store: PocketStore, sessionId: String, tier: RunProgressDensityTier) {
            if (sessionId.isBlank()) return
            store.put(storageKey(sessionId), tier.storedValue)
        }

        /**
         * Formats elapsed duration concisely for the fused L1 top-lip hairline:
         * - `< 1h`: `MM:SS` (e.g. `00:33`, `14:08`)
         * - `1h .. < 24h`: `XhYYm` (e.g. `2h15m`)
         * - `>= 24h`: `Xd Yh` (e.g. `2d 10h`, replacing noisy `58:31:15`)
         */
        fun formatCompactRunElapsed(startIso: String?, nowMs: Long): String {
            val startMs = PocketModels.parseIsoMs(startIso)
            if (startMs <= 0L || nowMs < startMs) return ""
            return formatCompactRunElapsedSeconds(((nowMs - startMs) / 1000L).coerceAtLeast(0L))
        }

        fun formatCompactRunElapsedSeconds(totalSec: Long): String {
            if (totalSec < 0L) return ""
            val days = totalSec / 86_400L
            val hours = (totalSec % 86_400L) / 3600L
            val mins = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            return when {
                days > 0L && hours > 0L -> "${days}d ${hours}h"
                days > 0L -> "${days}d"
                totalSec >= 3600L -> String.format(Locale.US, "%dh%02dm", totalSec / 3600L, mins)
                else -> String.format(Locale.US, "%02d:%02d", mins, secs)
            }
        }
    }
}
