package com.lumi.agentpocket

import androidx.compose.runtime.Immutable

@Immutable
internal data class HomePlatformPartition(
    val heroPlatforms: List<String>,
    val idlePlatforms: List<String>,
)

/**
 * Pure policy partitioning Home platforms into:
 * - [HomePlatformPartition.heroPlatforms]: active platforms (`sessionCount > 0` OR valid quota reading),
 *   sorted with currently-running platforms first, then descending session count, preserving stable order.
 * - [HomePlatformPartition.idlePlatforms]: zero-session platforms with no quota reading, collapsed into
 *   a slim horizontal micro-strip beneath the hero row so daily drivers stay above the bottom nav.
 */
internal fun partitionHomePlatforms(
    visiblePlatforms: List<String>,
    sessionsByPlatform: Map<String, List<SessionProjection>>,
    accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
    platformCounts: Map<String, Int> = emptyMap(),
): HomePlatformPartition {
    val distinct = visiblePlatforms.distinct()
    if (distinct.isEmpty()) return HomePlatformPartition(emptyList(), emptyList())

    data class PlatformScore(
        val platform: String,
        val originalIndex: Int,
        val sessionCount: Int,
        val runningCount: Int,
        val hasQuota: Boolean,
    )

    val scored = distinct.mapIndexed { idx, platform ->
        val list = sessionsByPlatform[platform].orEmpty()
        val count = maxOf(list.size, platformCounts[platform] ?: 0)
        val running = list.count { it.status in activeStates }
        val primary = accountsByPlatform[platform].orEmpty().firstOrNull()
        val hasQuota = extractPlatformPoolGauges(primary).isNotEmpty() || primary?.billing?.amount != null
        PlatformScore(
            platform = platform,
            originalIndex = idx,
            sessionCount = count,
            runningCount = running,
            hasQuota = hasQuota,
        )
    }

    val hero = scored
        .filter { it.sessionCount > 0 || it.hasQuota }
        .sortedWith(
            compareByDescending<PlatformScore> { it.runningCount > 0 }
                .thenByDescending { it.sessionCount }
                .thenBy { it.originalIndex },
        )
        .map { it.platform }

    val idle = scored
        .filter { it.sessionCount == 0 && !it.hasQuota }
        .map { it.platform }

    // If every single platform is completely empty (e.g., brand-new install), keep them visible as hero cards
    // so the user isn't left with an empty platforms section.
    if (hero.isEmpty() && idle.isNotEmpty()) {
        return HomePlatformPartition(heroPlatforms = idle, idlePlatforms = emptyList())
    }
    return HomePlatformPartition(heroPlatforms = hero, idlePlatforms = idle)
}

/**
 * Formats a concise quota reset countdown (`1d 10h`, `4h 20m`, `35m`, `<1m`) for compact Home hero cards.
 */
internal fun formatCompactQuotaResetCountdown(
    resetAtMs: Long?,
    nowMs: Long,
): String? {
    val target = resetAtMs ?: return null
    val remainingMs = target - nowMs
    if (remainingMs <= 0L) return null
    val totalMinutes = remainingMs / 60_000L
    if (totalMinutes < 1L) return "<1m"
    val days = totalMinutes / (24L * 60L)
    val hours = (totalMinutes % (24L * 60L)) / 60L
    val mins = totalMinutes % 60L
    return when {
        days > 0L && hours > 0L -> "${days}d ${hours}h"
        days > 0L -> "${days}d"
        hours > 0L && mins > 0L -> "${hours}h ${mins}m"
        hours > 0L -> "${hours}h"
        else -> "${mins}m"
    }
}
