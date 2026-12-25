package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomePlatformPartitionPolicyTest {

    private fun stubSession(id: String, agent: String, status: String = "idle") = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = id,
        preview = "",
        status = status,
        updatedAt = "",
        accountRef = "",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "main",
        modelId = "",
        timestampMs = 1_000L,
        writable = true,
        capabilities = emptySet(),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "",
        projectName = "",
    )

    @Test
    fun activePlatformsRiseAboveZeroSessionIdlePlatforms() {
        val visible = listOf("codex", "lumi", "antigravity", "aistudio")
        val sessionsByPlatform = mapOf(
            "codex" to listOf(stubSession("c1", "codex", "idle")),
            "lumi" to emptyList(),
            "antigravity" to listOf(stubSession("a1", "antigravity", "running")),
            "aistudio" to emptyList(),
        )
        val counts = mapOf("codex" to 114, "lumi" to 0, "antigravity" to 114, "aistudio" to 0)

        val part = partitionHomePlatforms(
            visiblePlatforms = visible,
            sessionsByPlatform = sessionsByPlatform,
            accountsByPlatform = emptyMap(),
            platformCounts = counts,
        )

        // Running antigravity + active codex become hero tiles; 0-session lumi & aistudio collapse to idle strip.
        assertEquals(listOf("antigravity", "codex"), part.heroPlatforms)
        assertEquals(listOf("lumi", "aistudio"), part.idlePlatforms)
    }

    @Test
    fun allEmptyPlatformsStayHeroToAvoidBlankSection() {
        val visible = listOf("codex", "antigravity")
        val part = partitionHomePlatforms(
            visiblePlatforms = visible,
            sessionsByPlatform = emptyMap(),
            accountsByPlatform = emptyMap(),
            platformCounts = emptyMap(),
        )
        assertEquals(listOf("codex", "antigravity"), part.heroPlatforms)
        assertEquals(emptyList<String>(), part.idlePlatforms)
    }

    @Test
    fun formatsCompactQuotaResetCountdownCleanly() {
        val now = 1_000_000L
        assertEquals("1d 10h", formatCompactQuotaResetCountdown(now + (34L * 3600_000L), now))
        assertEquals("4h 20m", formatCompactQuotaResetCountdown(now + (4L * 3600_000L + 20L * 60_000L), now))
        assertEquals("35m", formatCompactQuotaResetCountdown(now + 35L * 60_000L, now))
        assertEquals("<1m", formatCompactQuotaResetCountdown(now + 15_000L, now))
        assertNull(formatCompactQuotaResetCountdown(now - 5_000L, now))
        assertNull(formatCompactQuotaResetCountdown(null, now))
    }

    @Test
    fun bentoRowsKeepWideMultiPoolFullWidthAndPairSingleTilesWithoutOrphanGap() {
        val leadingWide = buildPlatformBentoRows(listOf("antigravity", "codex", "aistudio")) { it == "antigravity" }
        assertEquals(
            listOf(
                PlatformBentoRow.Wide("antigravity"),
                PlatformBentoRow.PairRow("codex", "aistudio"),
            ),
            leadingWide,
        )

        val interleavedWide = buildPlatformBentoRows(listOf("codex", "antigravity", "aistudio")) { it == "antigravity" }
        assertEquals(
            listOf(
                PlatformBentoRow.PairRow("codex", "aistudio"),
                PlatformBentoRow.Wide("antigravity"),
            ),
            interleavedWide,
        )
    }
}
