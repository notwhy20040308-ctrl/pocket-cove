package com.lumi.agentpocket

/**
 * Pure, JVM-testable polling cadence policy for Home Directory and Engineering Hub (ISS-247).
 *
 * Cuts foreground battery and network wakeups while keeping status transitions responsive:
 * - Suspends Home directory polling completely while Engineering Hub overlays Home (zero overlap).
 * - Progressive active-session backoff across consecutive unchanged snapshots:
 *   3_000ms -> 5_000ms -> 8_000ms -> 12_000ms, resetting immediately to 3_000ms on any change,
 *   resume, or manual refresh.
 * - Idle directory cadence: 15_000ms (4 rounds/min vs legacy 15 rounds/min).
 * - Engineering Hub refresh cadence: 15_000ms (backed off from 8_000ms).
 */
internal object AdaptivePollingPolicy {
    val ACTIVE_BACKOFF_SCHEDULE_MS: LongArray = longArrayOf(3_000L, 5_000L, 8_000L, 12_000L)
    const val IDLE_DIRECTORY_INTERVAL_MS: Long = 15_000L
    const val ENGINEERING_HUB_INTERVAL_MS: Long = 15_000L

    private val ACTIVE_STATUSES = setOf("running", "waiting", "streaming")

    fun hasActiveSession(sessions: List<PocketModels.SessionItem>): Boolean =
        sessions.any { it.status in ACTIVE_STATUSES }

    /**
     * Returns whether Home directory polling should run.
     * Suspends whenever a chat session is open or Engineering Hub covers Home.
     */
    fun shouldPollHomeDirectory(workbenchVisible: Boolean, projectHubOpen: Boolean): Boolean =
        workbenchVisible && !projectHubOpen

    /**
     * Computes the next Home directory poll delay in milliseconds, or `null` when polling
     * must be paused (chat active or Engineering Hub covering Home).
     */
    fun nextHomeDirectoryDelayMs(
        workbenchVisible: Boolean,
        projectHubOpen: Boolean,
        hasActiveSession: Boolean,
        consecutiveUnchangedPolls: Int
    ): Long? {
        if (!shouldPollHomeDirectory(workbenchVisible, projectHubOpen)) return null
        if (!hasActiveSession) return IDLE_DIRECTORY_INTERVAL_MS
        val idx = consecutiveUnchangedPolls.coerceIn(0, ACTIVE_BACKOFF_SCHEDULE_MS.lastIndex)
        return ACTIVE_BACKOFF_SCHEDULE_MS[idx]
    }

    /**
     * Computes the Engineering Hub background refresh delay in milliseconds.
     */
    fun nextEngineeringHubDelayMs(): Long = ENGINEERING_HUB_INTERVAL_MS

    /**
     * Lightweight structural fingerprint of the Home session list so active polling resets
     * immediately to 3s on any session addition, removal, status, subagent, or progress change.
     */
    fun directoryFingerprint(sessions: List<PocketModels.SessionItem>): Int {
        var h = sessions.size
        for (s in sessions) {
            h = 31 * h + (s.id?.hashCode() ?: 0)
            h = 31 * h + (s.status?.hashCode() ?: 0)
            h = 31 * h + s.activeSubagentCount
            h = 31 * h + s.subagentCount
            h = 31 * h + (if (s.backgroundActive) 1 else 0)
            h = 31 * h + s.turnCount
            h = 31 * h + (s.timestampMs xor (s.timestampMs ushr 32)).toInt()
            h = 31 * h + (s.runHeadline?.hashCode() ?: 0)
        }
        return h
    }

    /**
     * Advances or resets the consecutive-unchanged poll streak based on snapshot fingerprints.
     */
    fun nextUnchangedStreak(
        previousFingerprint: Int?,
        currentFingerprint: Int,
        currentStreak: Int
    ): Int = if (previousFingerprint == null || previousFingerprint != currentFingerprint) {
        0
    } else {
        (currentStreak + 1).coerceAtMost(ACTIVE_BACKOFF_SCHEDULE_MS.lastIndex)
    }
}
