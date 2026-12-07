package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PowerPollingAndSubagentParityTest {

    private fun makeSession(
        id: String,
        status: String,
        activeSubagents: Int = 0,
        totalSubagents: Int = 0,
        turnCount: Int = 1,
        timestampMs: Long = 1_000L,
        runHeadline: String = ""
    ): PocketModels.SessionItem = PocketModels.SessionItem().apply {
        this.id = id
        this.agent = "codex"
        this.status = status
        this.activeSubagentCount = activeSubagents
        this.subagentCount = totalSubagents
        this.turnCount = turnCount
        this.timestampMs = timestampMs
        this.runHeadline = runHeadline
    }

    private fun parseSessionCounts(
        total: Int,
        active: Int? = null,
        extensionsActive: Int? = null
    ): PocketModels.SessionItem {
        val json = JSONObject().put("subagentCount", total)
        if (active != null) json.put("activeSubagentCount", active)
        if (extensionsActive != null) {
            json.put("extensions", JSONObject().put("activeSubagentCount", extensionsActive))
        }
        return PocketModels.SessionItem().also { PocketModels.parseSubagentCounts(json, it) }
    }

    @Test
    fun adaptivePollingPolicyBacksOffActiveDirectoryAndResetsOnChange() {
        assertEquals(
            3_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 0
            )
        )
        assertEquals(
            5_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 1
            )
        )
        assertEquals(
            8_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 2
            )
        )
        assertEquals(
            12_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 3
            )
        )
        assertEquals(
            12_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 99
            )
        )

        val snapA = listOf(makeSession("s-1", "running", activeSubagents = 1, totalSubagents = 2, turnCount = 3))
        val snapASame = listOf(makeSession("s-1", "running", activeSubagents = 1, totalSubagents = 2, turnCount = 3))
        val snapB = listOf(makeSession("s-1", "running", activeSubagents = 0, totalSubagents = 2, turnCount = 4))

        assertTrue(AdaptivePollingPolicy.hasActiveSession(snapA))
        assertFalse(AdaptivePollingPolicy.hasActiveSession(listOf(makeSession("s-1", "idle"))))

        val fpA = AdaptivePollingPolicy.directoryFingerprint(snapA)
        val fpASame = AdaptivePollingPolicy.directoryFingerprint(snapASame)
        val fpB = AdaptivePollingPolicy.directoryFingerprint(snapB)
        assertEquals(fpA, fpASame)
        assertTrue("Expected directory fingerprint to change on turn/subagent update", fpA != fpB)

        val s1 = AdaptivePollingPolicy.nextUnchangedStreak(fpA, fpASame, currentStreak = 0)
        val s2 = AdaptivePollingPolicy.nextUnchangedStreak(fpA, fpASame, currentStreak = s1)
        val s3 = AdaptivePollingPolicy.nextUnchangedStreak(fpA, fpASame, currentStreak = s2)
        val s4 = AdaptivePollingPolicy.nextUnchangedStreak(fpA, fpASame, currentStreak = s3)
        assertEquals(1, s1)
        assertEquals(2, s2)
        assertEquals(3, s3)
        assertEquals(3, s4)

        // Any snapshot change resets streak immediately to 0 (3_000ms)
        val reset = AdaptivePollingPolicy.nextUnchangedStreak(fpA, fpB, currentStreak = s4)
        assertEquals(0, reset)
        assertEquals(
            3_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = reset
            )
        )
    }

    @Test
    fun adaptivePollingPolicyHandlesIdleHubPauseAndHubInterval() {
        assertEquals(
            15_000L,
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = false,
                hasActiveSession = false,
                consecutiveUnchangedPolls = 0
            )
        )
        assertFalse(AdaptivePollingPolicy.shouldPollHomeDirectory(workbenchVisible = true, projectHubOpen = true))
        assertNull(
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = true,
                projectHubOpen = true,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 0
            )
        )
        assertNull(
            AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                workbenchVisible = false,
                projectHubOpen = false,
                hasActiveSession = true,
                consecutiveUnchangedPolls = 0
            )
        )
        assertEquals(15_000L, AdaptivePollingPolicy.nextEngineeringHubDelayMs())
    }

    @Test
    fun authoritativeZeroOverridesStaleRunProgressWhileMissingFieldFallsBack() {
        val staleProgress = RunProgressModels.RunProgressSnapshot(
            subagents = listOf(
                RunProgressModels.RunSubagentItem("sub-1", "Worker 1", "running"),
                RunProgressModels.RunSubagentItem("sub-2", "Worker 2", "streaming"),
                RunProgressModels.RunSubagentItem("sub-3", "Worker 3", "done"),
                RunProgressModels.RunSubagentItem("sub-4", "Worker 4", "done")
            )
        )

        // Explicit activeSubagentCount = 0 from gateway must NOT be inflated by stale runProgress (0/4, not 2/4)
        val authoritativeZero = parseSessionCounts(total = 4, active = 0)
        assertTrue(authoritativeZero.hasAuthoritativeSubagentCounts())
        assertEquals(SubagentCounts(0, 4), authoritativeZero.forTheme().subagentCounts(staleProgress))

        // Explicit activeSubagentCount = 0 via extensions is also authoritative
        val extensionsZero = parseSessionCounts(total = 4, extensionsActive = 0)
        assertTrue(extensionsZero.hasAuthoritativeSubagentCounts())
        assertEquals(SubagentCounts(0, 4), extensionsZero.forTheme().subagentCounts(staleProgress))

        // Explicit activeSubagentCount = 1 is trusted over stale progress reporting 2 active
        val authoritativeOne = parseSessionCounts(total = 4, active = 1)
        assertEquals(SubagentCounts(1, 4), authoritativeOne.forTheme().subagentCounts(staleProgress))

        // Missing activeSubagentCount field still falls back to runProgress.subagents
        val missingActive = parseSessionCounts(total = 4, active = null)
        assertFalse(missingActive.hasAuthoritativeSubagentCounts())
        assertEquals(SubagentCounts(2, 4), missingActive.forTheme().subagentCounts(staleProgress))

        // Status transition updating activeSubagentCount -> 0 marks authoritative and overrides stale progress
        val transitionedToZero = missingActive.withStatusUpdate("idle", null, false, 0, 4)
        assertTrue(transitionedToZero.hasAuthoritativeSubagentCounts())
        assertEquals(SubagentCounts(0, 4), transitionedToZero.forTheme().subagentCounts(staleProgress))

        // Subsequent plain status copy preserves authoritative flag
        val preserved = authoritativeZero.withStatus("idle")
        assertTrue(preserved.hasAuthoritativeSubagentCounts())
        assertEquals(SubagentCounts(0, 4), preserved.forTheme().subagentCounts(staleProgress))
    }

    @Test
    fun subagentSheetRefreshTriggerOnlyFiresOnObservedParentCountChanges() {
        assertFalse(shouldRefreshSubagentListOnParentCountChange(null, 0 to 4))
        assertFalse(shouldRefreshSubagentListOnParentCountChange(2 to 4, null))
        assertFalse(shouldRefreshSubagentListOnParentCountChange(2 to 4, 2 to 4))
        assertTrue(shouldRefreshSubagentListOnParentCountChange(2 to 4, 0 to 4))
        assertTrue(shouldRefreshSubagentListOnParentCountChange(1 to 4, 2 to 5))
    }

    @Test
    fun streamInstallGuardBlocksBackgroundSseInstallation() {
        assertFalse(
            SessionHistoryController.canInstallStream(
                appInForeground = false,
                expectedConnGen = 7L,
                currentConnGen = 7L,
                expectedChatGen = 3L,
                currentChatGen = 3L,
                activeSessionId = "codex:s1",
                targetSessionId = "codex:s1"
            )
        )
        assertTrue(
            SessionHistoryController.canInstallStream(
                appInForeground = true,
                expectedConnGen = 7L,
                currentConnGen = 7L,
                expectedChatGen = 3L,
                currentChatGen = 3L,
                activeSessionId = "codex:s1",
                targetSessionId = "codex:s1"
            )
        )
        assertFalse(
            SessionHistoryController.canInstallStream(
                appInForeground = true,
                expectedConnGen = 6L,
                currentConnGen = 7L,
                expectedChatGen = 3L,
                currentChatGen = 3L,
                activeSessionId = "codex:s1",
                targetSessionId = "codex:s1"
            )
        )
    }

}
