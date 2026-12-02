package com.lumi.agentpocket

/**
 * Mobile local session cache retention policy (ISS-272 / P-1NG):
 * - Relaxes mobile local cache ceiling (300 headers / 500 bodies & skeletons safety cap).
 * - Only prunes sessions that have NOT been opened within the configured retention window.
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
        const val MAX_SESSION_HEADERS_CACHE = 300
        const val SAFETY_MAX_SESSIONS = 500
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
            val safeCap = maxEntries.coerceAtLeast(1)
            val cutoff = cutoffEpochMs(nowMs, retentionDays)
            val evicted = LinkedHashSet<String>()
            val survivors = ArrayList<Map.Entry<String, Long>>(lastOpenedBySession.size)
            for (entry in lastOpenedBySession.entries) {
                if (cutoff != null && entry.value < cutoff) {
                    evicted.add(entry.key)
                } else {
                    survivors.add(entry)
                }
            }
            if (survivors.size > safeCap) {
                survivors.sortByDescending { it.value }
                for (i in safeCap until survivors.size) {
                    evicted.add(survivors[i].key)
                }
            }
            return evicted
        }
    }
}
