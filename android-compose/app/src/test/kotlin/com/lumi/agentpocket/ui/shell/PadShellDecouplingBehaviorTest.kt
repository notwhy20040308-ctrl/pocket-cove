package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

/**
 * Pure behavioral tests for Pad shell & dashboard session filtering, hot-session selection,
 * keyboard stepping, and skin-token-driven pane surface colors.
 */
class PadShellDecouplingBehaviorTest {

    private fun testSession(
        id: String,
        agent: String = "codex",
        title: String = id,
        preview: String = "",
        status: String = "idle",
        projectName: String = "",
        timestampMs: Long = 1_000L,
        pinned: Boolean = false,
        pinnedAt: String? = null,
    ): SessionProjection = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = title,
        preview = preview,
        status = status,
        updatedAt = "",
        accountRef = "",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "",
        modelId = "",
        timestampMs = timestampMs,
        writable = true,
        capabilities = emptySet(),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "",
        projectName = projectName,
        pinned = pinned,
        pinnedAt = pinnedAt,
    )

    @Test
    fun filterPadHomeSessionsMergesRemoteSearchWithoutDuplicatesAndFiltersByPlatformAndQuery() {
        val local = listOf(
            testSession("s1", agent = "codex", title = "Refactor Shell", projectName = "AgentPocket"),
            testSession("s2", agent = "lumi", title = "Daily Chat", preview = "hello"),
        )
        val remote = listOf(
            testSession("s1", agent = "codex", title = "Refactor Shell Duplicate"),
            testSession("s3", agent = "codex", title = "Shell Split Fix", projectName = "AgentPocket"),
        )

        val merged = filterPadHomeSessions(
            sortedSessions = local,
            remoteSearchResults = remote,
            platformFilter = "CODEX",
            searchQuery = "shell",
        )
        assertEquals(listOf("s1", "s3"), merged.map { it.id })

        val blankQueryIgnoresRemote = filterPadHomeSessions(
            sortedSessions = local,
            remoteSearchResults = remote,
            platformFilter = null,
            searchQuery = "   ",
        )
        assertEquals(listOf("s1", "s2"), blankQueryIgnoresRemote.map { it.id })
    }

    @Test
    fun selectPadSwitcherHotSessionsPrioritizesRunningThenPinnedThenRecency() {
        val sessions = listOf(
            testSession("idle-old", timestampMs = 100L),
            testSession("pinned-mid", pinned = true, timestampMs = 200L),
            testSession("running-old", status = "running", timestampMs = 50L),
            testSession("idle-new", timestampMs = 500L),
            testSession("streaming-new", status = "streaming", timestampMs = 400L),
        )

        val hot = selectPadSwitcherHotSessions(sessions, limit = 4)
        assertEquals(
            listOf("streaming-new", "running-old", "pinned-mid", "idle-new"),
            hot.map { it.id },
        )
    }

    @Test
    fun filterPadSwitcherSessionsAndAdjacentStepBehaveConsistently() {
        val sessions = listOf(
            testSession("s-pinned", agent = "codex", title = "Pinned Thread", pinned = true, pinnedAt = "2026-12-05T10:00:00Z", timestampMs = 100L),
            testSession("s-running", agent = "antigravity", title = "Live Build", status = "running", timestampMs = 300L),
            testSession("s-idle", agent = "lumi", title = "Notes", preview = "architecture", timestampMs = 200L),
        )

        assertEquals(
            listOf("s-running"),
            filterPadSwitcherSessions(sessions, PadSwitcherFilter.RUNNING, "").map { it.id },
        )
        assertEquals(
            listOf("s-pinned"),
            filterPadSwitcherSessions(sessions, PadSwitcherFilter.PINNED, "").map { it.id },
        )
        assertEquals(
            listOf("s-running"),
            filterPadSwitcherSessions(sessions, PadSwitcherFilter.ALL, "antigravity", includeAgentInQuery = true).map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            filterPadSwitcherSessions(sessions, PadSwitcherFilter.ALL, "antigravity", includeAgentInQuery = false).map { it.id },
        )

        // Sorted order is pinned -> newest timestamp: s-pinned, s-running, s-idle
        assertEquals("s-pinned", resolveAdjacentPadSessionId(sessions, currentSessionId = null, delta = 1))
        assertEquals("s-running", resolveAdjacentPadSessionId(sessions, currentSessionId = "s-pinned", delta = 1))
        assertEquals("s-idle", resolveAdjacentPadSessionId(sessions, currentSessionId = "s-running", delta = 1))
        assertNull(resolveAdjacentPadSessionId(sessions, currentSessionId = "s-idle", delta = 1))
        assertEquals("s-running", resolveAdjacentPadSessionId(sessions, currentSessionId = "s-idle", delta = -1))
        assertNull(resolveAdjacentPadSessionId(emptyList(), currentSessionId = null, delta = 1))
    }

    @Test
    fun adaptiveShellPaneColorsResolveFromPaperTokensWithoutHardcodedSkinDependency() {
        val paperDay = resolvePaperUiSkinTokens(night = false, palette = "mint")
        val sheetTokens = paperDay

        assertEquals(paperDay.colors.cardBg, shellPaneColor(sheetTokens, night = false, elevated = true))
        assertEquals(paperDay.colors.insetBg, shellPaneColor(sheetTokens, night = false, elevated = false))
        assertEquals(paperDay.colors.divider, shellPaneDividerColor(sheetTokens, night = false))
    }
}
