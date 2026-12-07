package com.lumi.agentpocket

import com.lumi.agentpocket.core.port.HomePresentation
import org.junit.Assert.assertEquals
import org.junit.Test

class PocketPackHomeTest {
    @Test
    fun nativeCardsAreTheDefaultForMissingAndUnknownPresets() {
        assertEquals(HomePresentation.CARDS, HomePresentation.fromPreset(null))
        assertEquals(HomePresentation.CARDS, HomePresentation.fromPreset(""))
        assertEquals(HomePresentation.CARDS, HomePresentation.fromPreset("cards"))
        assertEquals(HomePresentation.CARDS, HomePresentation.fromPreset("future-layout"))
        assertEquals(HomePresentation.INDEX, HomePresentation.fromPreset("index"))
    }

    @Test
    fun newQueryShowsLocalMatchesWhileThePreviousRemotePageIsRetained() {
        val local = session("codex:current", "Current topic")
        val previous = session("codex:old", "Previous topic")
        val currentRemote = session("antigravity:remote", "Current topic")
        val localRows = listOf(local, previous)

        assertEquals(
            listOf(local),
            HomeSessionSearchEngine.currentResults(localRows, listOf(previous), "current", loading = true)
        )
        assertEquals(
            listOf(currentRemote, local),
            HomeSessionSearchEngine.currentResults(
                localRows,
                listOf(local.copy(displayTitle = "Remote copy"), currentRemote),
                "current",
                loading = false
            )
        )
        assertEquals(
            listOf(currentRemote),
            HomeSessionSearchEngine.currentResults(
                localRows, listOf(currentRemote), "current", loading = false, platform = "Antigravity"
            )
        )
        assertEquals(
            emptyList<SessionProjection>(),
            HomeSessionSearchEngine.currentResults(localRows, listOf(currentRemote), " ", loading = false)
        )
    }

    private fun session(id: String, title: String): SessionProjection = SessionProjection(
        id = id,
        agent = id.substringBefore(':'),
        displayTitle = title,
        preview = "",
        status = "idle",
        updatedAt = "",
        accountRef = "",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "primary",
        modelId = "",
        timestampMs = 0L,
        writable = true,
        capabilities = emptySet(),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "",
        projectName = ""
    )
}
