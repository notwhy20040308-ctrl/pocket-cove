package com.lumi.agentpocket

import java.util.Locale

/**
 * Three-tier Dynamic-Island density policy for the phone chat top bar (P-67A / P-67C / P-67G):
 * - [MINIMAL_NUMERIC] (L1, default): 42dp slim pill showing pure numeric telemetry only.
 * - [COMPACT_SINGLE] (L2): 46dp single-line title (never wraps to 2 lines) + percentage badge.
 * - [FULL_EXPANDED] (L3): full 2-row controls (title, model picker, permissions, subagents, context).
 *
 * Persisted locally per session so expanding one session never clutters others.
 */
internal enum class ChatTopBarDensityTier(val storedValue: String) {
    MINIMAL_NUMERIC("l1"),
    COMPACT_SINGLE("l2"),
    FULL_EXPANDED("l3");

    fun stepExpand(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> COMPACT_SINGLE
        COMPACT_SINGLE -> FULL_EXPANDED
        FULL_EXPANDED -> FULL_EXPANDED
    }

    fun stepCollapse(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> MINIMAL_NUMERIC
        COMPACT_SINGLE -> MINIMAL_NUMERIC
        FULL_EXPANDED -> COMPACT_SINGLE
    }

    fun cycleNext(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> COMPACT_SINGLE
        COMPACT_SINGLE -> FULL_EXPANDED
        FULL_EXPANDED -> MINIMAL_NUMERIC
    }

    companion object {
        val DEFAULT: ChatTopBarDensityTier = MINIMAL_NUMERIC
        const val DRAG_STEP_THRESHOLD_DP = 24f

        fun fromStored(raw: String?): ChatTopBarDensityTier {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.storedValue == clean } ?: DEFAULT
        }

        fun resolveVerticalDragTarget(
            current: ChatTopBarDensityTier,
            totalDragDeltaPx: Float,
            thresholdPx: Float,
        ): ChatTopBarDensityTier {
            val safeThreshold = thresholdPx.coerceAtLeast(8f)
            return when {
                totalDragDeltaPx >= safeThreshold -> current.stepExpand()
                totalDragDeltaPx <= -safeThreshold -> current.stepCollapse()
                else -> current
            }
        }

        private fun storageKey(sessionId: String): String =
            "chat_topbar_tier:${sessionId.trim()}"

        fun readForSession(store: PocketStore, sessionId: String): ChatTopBarDensityTier {
            if (sessionId.isBlank()) return DEFAULT
            return fromStored(store.get(storageKey(sessionId), ""))
        }

        fun writeForSession(store: PocketStore, sessionId: String, tier: ChatTopBarDensityTier) {
            if (sessionId.isBlank()) return
            store.put(storageKey(sessionId), tier.storedValue)
        }
    }
}
