package com.lumi.agentpocket

internal data class SessionCacheEntry(
    val sessionId: String,
    val lastOpenedMs: Long,
    val sizeBytes: Long,
    val pinned: Boolean = false
)

/**
 * Mobile local session cache retention policy (ISS-272 / P-1NG / P-3EI):
 * - Local cache ceiling: 800 session headers (pinned protected), 500 bodies (48 MiB cap) & 500 skeletons (16 MiB cap).
 * - Only prunes unpinned sessions that have NOT been opened within the configured retention window;
 *   pinned sessions are exempt from age eviction and only evicted last if hard row/byte caps are still exceeded.
 * - Options: 7d / 14d (default) / 30d / Unlimited (0 = never prune by age).
 */
internal enum class SessionCacheRetention(val days: Int) {
    DAYS_7(7),
    DAYS_14(14),
    DAYS_30(30),
    UNLIMITED(0);

    val maxAgeMs: Long
        get() = if (days <= 0) 0L else days.toLong() * DAY_MS

    companion object {
        const val STORE_KEY = "session_cache_retention_days"
        const val DAY_MS = 86_400_000L
        const val MAX_SESSION_HEADERS_CACHE = 800
        const val SAFETY_MAX_SESSIONS = 500
        const val MAX_BODY_CACHE_BYTES = 48L * 1024L * 1024L
        const val MAX_SKELETON_CACHE_BYTES = 16L * 1024L * 1024L
        const val MAX_PERSISTED_MESSAGES_PER_SESSION = 80
        val DEFAULT = DAYS_14

        fun fromDays(days: Int): SessionCacheRetention = when (days) {
            7 -> DAYS_7
            14 -> DAYS_14
            30 -> DAYS_30
            0 -> UNLIMITED
            else -> if (days < 0) UNLIMITED else DEFAULT
        }

        fun parse(raw: String?): SessionCacheRetention {
            val parsed = raw?.trim()?.toIntOrNull() ?: return DEFAULT
            return fromDays(parsed)
        }

        fun cutoffEpochMs(nowMs: Long, retentionDays: Int): Long? {
            val tier = fromDays(retentionDays)
            if (tier == UNLIMITED) return null
            return (nowMs - tier.maxAgeMs).coerceAtLeast(0L)
        }

        fun shouldEvictByAge(lastOpenedMs: Long, nowMs: Long, retentionDays: Int): Boolean {
            val cutoff = cutoffEpochMs(nowMs, retentionDays) ?: return false
            return lastOpenedMs < cutoff
        }

        /**
         * Pure reference selector mirroring [PocketStore]'s eviction semantics:
         * 1. When [retentionDays] > 0, evicts entries whose `lastOpenedMs < nowMs - retentionDays * DAY_MS`.
         *    Entries opened within the retention window are NEVER evicted by age.
         * 2. If surviving entries still exceed [maxEntries] (safety cap), drops oldest beyond [maxEntries].
         */
        fun selectSessionsToPrune(
            lastOpenedBySession: Map<String, Long>,
            nowMs: Long,
            retentionDays: Int,
            maxEntries: Int = SAFETY_MAX_SESSIONS
        ): Set<String> {
            val entries = lastOpenedBySession.entries.map { (sid, ts) ->
                SessionCacheEntry(sessionId = sid, lastOpenedMs = ts, sizeBytes = 0L, pinned = false)
            }
            return selectSessionsToPruneByBudget(
                entries = entries,
                nowMs = nowMs,
                retentionDays = retentionDays,
                maxEntries = maxEntries,
                maxBytes = Long.MAX_VALUE
            )
        }

        /**
         * Pure reference selector mirroring [PocketStore]'s bounded disk LRU semantics:
         * 1. When [retentionDays] > 0, evicts unpinned entries whose `lastOpenedMs < nowMs - retentionDays * DAY_MS`.
         *    Pinned entries are EXEMPT from age eviction.
         * 2. Enforces BOTH [maxEntries] row ceiling AND [maxBytes] byte ceiling:
         *    evicts oldest unpinned entries first, and only evicts oldest pinned entries if the hard
         *    row/byte ceiling is still exceeded after all unpinned entries have been evicted.
         */
        fun selectSessionsToPruneByBudget(
            entries: List<SessionCacheEntry>,
            nowMs: Long,
            retentionDays: Int,
            maxEntries: Int = SAFETY_MAX_SESSIONS,
            maxBytes: Long = MAX_BODY_CACHE_BYTES
        ): Set<String> {
            if (entries.isEmpty()) return emptySet()
            val safeCap = maxEntries.coerceAtLeast(1)
            val safeMaxBytes = maxBytes.coerceAtLeast(1L)
            val cutoff = cutoffEpochMs(nowMs, retentionDays)
            val evicted = LinkedHashSet<String>()
            val survivors = ArrayList<SessionCacheEntry>(entries.size)
            var totalBytes = 0L
            for (entry in entries) {
                if (cutoff != null && !entry.pinned && entry.lastOpenedMs < cutoff) {
                    evicted.add(entry.sessionId)
                } else {
                    survivors.add(entry)
                    totalBytes += entry.sizeBytes.coerceAtLeast(0L)
                }
            }
            if (survivors.size <= safeCap && totalBytes <= safeMaxBytes) {
                return evicted
            }
            survivors.sortWith(
                compareBy<SessionCacheEntry> { it.pinned }
                    .thenBy { it.lastOpenedMs }
                    .thenBy { it.sessionId }
            )
            var remaining = survivors.size
            for (candidate in survivors) {
                if (remaining <= safeCap && totalBytes <= safeMaxBytes) {
                    break
                }
                evicted.add(candidate.sessionId)
                remaining--
                totalBytes -= candidate.sizeBytes.coerceAtLeast(0L)
            }
            return evicted
        }
    }
}
