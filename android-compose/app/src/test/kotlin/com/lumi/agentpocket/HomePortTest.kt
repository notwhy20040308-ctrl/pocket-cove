package com.lumi.agentpocket

import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.port.HomeRecentGroupingKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Layer 1 headless `HomePort` (`HomeHeadlessPresenter` & `HomeDirectoryDerivation`).
 */
class HomePortTest {

    private fun session(
        id: String,
        agent: String = "codex",
        status: String = "idle",
        timestampMs: Long = 1_000L,
        accountRef: String = "$agent:default",
        projectId: String = "proj-1",
        projectName: String = "AgentPocket",
        pinned: Boolean = false,
        pinnedAt: String? = null
    ) = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = "Session $id",
        preview = "Preview $id",
        status = status,
        updatedAt = "2026-12-01T08:00:00.000Z",
        accountRef = accountRef,
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "chat",
        modelId = "gpt-5",
        timestampMs = timestampMs,
        writable = true,
        capabilities = setOf("read", "send", "pin", "archive"),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = projectId,
        projectName = projectName,
        pinPending = false,
        pinned = pinned,
        pinnedAt = pinnedAt,
        pinSource = if (pinned) "mobile" else "none"
    )

    private fun account(
        accountRef: String,
        platform: String
    ) = WorkbenchModels.AccountQuotaOverview(
        accountRef = accountRef,
        platform = platform,
        status = WorkbenchModels.ObservationStatus.AVAILABLE,
        source = "live",
        observedAt = "2026-12-01T08:00:00.000Z"
    )

    private fun directoryState(
        sessions: List<SessionProjection> = emptyList(),
        online: Boolean = true,
        stale: Boolean = false,
        statusLine: String = "",
        directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview> = emptyMap(),
        fixtureScenario: WorkbenchModels.FixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
        projectNames: Map<String, String> = emptyMap()
    ) = DirectoryProjection(
        appUpdate = AppUpdater.AppUpdateUiState(),
        archivingSessionIds = emptySet(),
        connMeta = ConnectionProjection(online = online, stale = stale, via = "lan"),
        developerArchitecture = false,
        directoryAccounts = directoryAccounts,
        fixtureScenario = fixtureScenario,
        nightMode = false,
        projectHub = BacklogModels.ProjectHubSummary(),
        projectNames = projectNames,
        rttMs = 24L,
        sessions = sessions,
        statusLine = statusLine,
        themePalette = "mint"
    )

    @Test
    fun homePortHasZeroComposeOrAndroidUiRuntimeDependencies() {
        val file = File("src/main/kotlin/com/lumi/agentpocket/core/port/HomePort.kt")
        assertTrue("Expected HomePort.kt at ${file.path}", file.exists())
        val src = file.readText(Charsets.UTF_8)
        val importLines = src.lineSequence().map { it.trim() }.filter { it.startsWith("import ") }.toList()
        assertFalse(
            "HomePort.kt must have ZERO androidx.* imports, found: $importLines",
            importLines.any { it.startsWith("import androidx.") }
        )
        assertFalse(
            "HomePort.kt must have ZERO android.* imports, found: $importLines",
            importLines.any { it.startsWith("import android.") }
        )
        assertFalse(
            "HomePort.kt must not import Android R resources",
            importLines.any { it.endsWith(".R") }
        )
        assertFalse(
            "HomePort.kt must have 0 LocalPaperJournal.current references",
            src.contains("LocalPaperJournal.current")
        )
    }

    @Test
    fun sortSessionsDeduplicatesAndOrdersPinnedThenRecencyThenId() {
        val rows = listOf(
            session("u-old", timestampMs = 100L),
            session("u-new-b", timestampMs = 900L),
            session("u-new-a", timestampMs = 900L),
            session("p-null-ts", timestampMs = 500L, pinned = true, pinnedAt = null),
            session("p-early", timestampMs = 999L, pinned = true, pinnedAt = "2026-12-01T07:00:00.000Z"),
            session("p-latest-b", timestampMs = 200L, pinned = true, pinnedAt = "2026-12-01T09:00:00.000Z"),
            session("p-latest-a", timestampMs = 200L, pinned = true, pinnedAt = "2026-12-01T09:00:00.000Z"),
            // Duplicate id should be deduplicated cleanly
            session("u-new-a", timestampMs = 10L)
        )

        val sorted = HomeHeadlessPresenter.sortSessions(rows)
        assertEquals(
            listOf("p-latest-a", "p-latest-b", "p-early", "p-null-ts", "u-new-a", "u-new-b", "u-old"),
            sorted.map { it.id }
        )
    }

    @Test
    fun platformGroupingAndVisiblePlatformsKeepCoreOrderAndAppendNonEmptyExtras() {
        val rows = listOf(
            session("s-ai", agent = "aistudio", timestampMs = 500L),
            session("s-codex-1", agent = "codex", timestampMs = 400L),
            session("s-codex-2", agent = "codex", timestampMs = 300L),
            session("s-custom", agent = "gemini", timestampMs = 200L)
        )
        val sorted = HomeHeadlessPresenter.sortSessions(rows)
        val byPlatform = HomeHeadlessPresenter.groupSessionsByPlatform(sorted)
        val visible = HomeHeadlessPresenter.resolveVisiblePlatforms(byPlatform)

        // Core platforms always appear first in canonical order even when antigravity has 0 sessions
        assertEquals(listOf("codex", "antigravity", "aistudio", "gemini"), visible)
        assertEquals(listOf("s-codex-1", "s-codex-2"), byPlatform["codex"]?.map { it.id })
        assertEquals(listOf("s-ai"), byPlatform["aistudio"]?.map { it.id })

        // Empty non-core platform maps do not leak into visiblePlatforms
        val withEmptyExtra = byPlatform + ("empty_agent" to emptyList())
        assertEquals(listOf("codex", "antigravity", "aistudio", "gemini"), HomeHeadlessPresenter.resolveVisiblePlatforms(withEmptyExtra))
    }

    @Test
    fun runningExtractionFiltersActiveStatesAndSuppressesWhenOfflineOrLoading() {
        val rows = listOf(
            session("r-run", status = "running", timestampMs = 500L),
            session("r-stream", status = "STREAMING", timestampMs = 400L),
            session("r-trim", status = " running ", timestampMs = 300L),
            session("idle", status = "idle", timestampMs = 900L),
            session("done", status = "done", timestampMs = 800L),
            session("error", status = "error", timestampMs = 700L)
        )
        val sorted = HomeHeadlessPresenter.sortSessions(rows)

        assertEquals(
            listOf("r-run", "r-stream", "r-trim"),
            HomeHeadlessPresenter.filterRunningSessions(sorted, offline = false, loading = false).map { it.id }
        )
        assertTrue(HomeHeadlessPresenter.filterRunningSessions(sorted, offline = true, loading = false).isEmpty())
        assertTrue(HomeHeadlessPresenter.filterRunningSessions(sorted, offline = false, loading = true).isEmpty())
    }

    @Test
    fun loadingAndOfflineChecksProvideSingleSourceOfTruth() {
        assertFalse(HomeHeadlessPresenter.isOffline(stale = false, online = true))
        assertTrue(HomeHeadlessPresenter.isOffline(stale = true, online = true))
        assertTrue(HomeHeadlessPresenter.isOffline(stale = false, online = false))

        // Active syncing prefix triggers both syncing and empty-directory loading
        assertTrue(HomeHeadlessPresenter.isDirectorySyncing("正在同步会话…", offline = false))
        assertTrue(HomeHeadlessPresenter.isDirectorySyncing("正在连接网关…", offline = true))
        assertTrue(HomeHeadlessPresenter.isDirectoryLoading("正在同步会话…", sessionsEmpty = true, offline = false))
        assertFalse(HomeHeadlessPresenter.isDirectoryLoading("正在同步会话…", sessionsEmpty = false, offline = false))

        // Local cache status is treated as loading only while online (awaiting fresh payload)
        assertTrue(HomeHeadlessPresenter.isDirectorySyncing("本地缓存 · 4 条", offline = false))
        assertFalse(HomeHeadlessPresenter.isDirectorySyncing("本地缓存 · 4 条", offline = true))
        assertTrue(HomeHeadlessPresenter.isDirectoryLoading("本地缓存", sessionsEmpty = true, offline = false))
        assertFalse(HomeHeadlessPresenter.isDirectoryLoading("本地缓存", sessionsEmpty = true, offline = true))

        // Ready / idle / blank status is not loading
        assertFalse(HomeHeadlessPresenter.isDirectorySyncing("", offline = false))
        assertFalse(HomeHeadlessPresenter.isDirectorySyncing("已连接 · 12 条会话", offline = false))
        assertFalse(HomeHeadlessPresenter.isDirectoryLoading("", sessionsEmpty = true, offline = false))
    }

    @Test
    fun effectiveHomeSectionOrderFiltersProjectHubCleanlyWhenHubDisabled() {
        val customOrder = listOf(
            HomeLayoutSection.PLATFORMS_QUOTA,
            HomeLayoutSection.PROJECT_HUB,
            HomeLayoutSection.SESSIONS
        )
        assertEquals(
            customOrder,
            HomeHeadlessPresenter.effectiveHomeSectionOrder(customOrder, engineeringHubEnabled = true)
        )
        assertEquals(
            listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS),
            HomeHeadlessPresenter.effectiveHomeSectionOrder(customOrder, engineeringHubEnabled = false)
        )
        assertEquals(
            listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA),
            HomeHeadlessPresenter.effectiveHomeSectionOrder(HomeLayoutSection.DEFAULT_ORDER, engineeringHubEnabled = false)
        )
    }

    @Test
    fun directoryAccountsMergeSessionRefsAndPlatformEntriesAndSupportFixtures() {
        val codexPrimary = account("codex:local", "codex")
        val codexExtra = account("codex:work", "codex")
        val agByPrefix = account("antigravity:main", "other")
        val accountsMap = linkedMapOf(
            codexPrimary.accountRef to codexPrimary,
            codexExtra.accountRef to codexExtra,
            agByPrefix.accountRef to agByPrefix
        )
        val codexSessions = listOf(session("c1", agent = "codex", accountRef = "codex:work"))

        // Session's referenced account appears first, followed by remaining platform accounts, deduplicated
        val codexAccounts = HomeHeadlessPresenter.resolveDirectoryAccounts(
            directoryAccounts = accountsMap,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            platform = "codex",
            platformSessions = codexSessions
        )
        assertEquals(listOf("codex:work", "codex:local"), codexAccounts.map { it.accountRef })

        val agAccounts = HomeHeadlessPresenter.resolveDirectoryAccounts(
            directoryAccounts = accountsMap,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            platform = "antigravity",
            platformSessions = emptyList()
        )
        assertEquals(listOf("antigravity:main"), agAccounts.map { it.accountRef })

        // Non-LIVE fixture scenario always synthesizes deterministic fixture account overview
        val nonLive = WorkbenchModels.FixtureScenario.entries.first { it != WorkbenchModels.FixtureScenario.LIVE }
        val fixtureAccounts = HomeHeadlessPresenter.resolveDirectoryAccounts(
            directoryAccounts = emptyMap(),
            fixtureScenario = nonLive,
            platform = "codex",
            platformSessions = emptyList()
        )
        assertEquals(1, fixtureAccounts.size)
        assertTrue(fixtureAccounts.single().isFixture)
    }

    @Test
    fun unassignedFilterAndProjectGroupingDisambiguateDuplicateProjectNames() {
        val rows = listOf(
            session("s1", projectId = "", projectName = ""),
            session("s2", projectId = "   ", projectName = ""),
            session("s3", projectId = "p-a", projectName = "Alpha"),
            session("s4", projectId = "p-b", projectName = "Alpha"),
            session("s5", projectId = "p-c", projectName = ""),
            session("s6", projectId = "p-d", projectName = "RawDelta")
        )

        val unassigned = HomeHeadlessPresenter.filterUnassignedSessions(rows)
        assertEquals(listOf("s1", "s2"), unassigned.map { it.id })

        val grouped = HomeHeadlessPresenter.groupSessionsByProject(
            sessions = rows.filterNot { it.id == "s2" },
            projectNames = mapOf("p-d" to "MappedDelta"),
            unassignedLabel = "Unassigned"
        )
        assertEquals(listOf("s1"), grouped["Unassigned"]?.map { it.id })
        assertEquals(listOf("s3"), grouped["Alpha · p-a"]?.map { it.id })
        assertEquals(listOf("s4"), grouped["Alpha · p-b"]?.map { it.id })
        assertEquals(listOf("s5"), grouped["p-c"]?.map { it.id })
        assertEquals(listOf("s6"), grouped["MappedDelta"]?.map { it.id })
    }

    @Test
    fun groupRecentSessionsHandlesTimePlatformProjectAndPinnedHeadingCollision() {
        val nowMs = 1_764_576_000_000L // deterministic fixed epoch
        val twoDaysAgoMs = nowMs - 2L * 24L * 60L * 60L * 1000L
        val expectedOlderDate = SimpleDateFormat("M/d", Locale.getDefault()).format(Date(twoDaysAgoMs))

        val rows = listOf(
            session("pin-1", agent = "codex", timestampMs = twoDaysAgoMs, pinned = true, pinnedAt = "2026-12-01T08:00:00.000Z", projectId = "p1", projectName = "Pinned"),
            session("today-1", agent = "aistudio", timestampMs = nowMs, projectId = "p1", projectName = "Pinned"),
            session("older-1", agent = "antigravity", timestampMs = twoDaysAgoMs, projectId = "", projectName = ""),
            session("zero-ts", agent = "codex", timestampMs = 0L, projectId = "p2", projectName = "Core")
        )

        val byTime = HomeHeadlessPresenter.groupRecentSessions(
            sessions = rows,
            grouping = HomeRecentGroupingKind.TIME,
            projectNames = emptyMap(),
            pinnedLabel = "Pinned",
            unassignedLabel = "Unassigned",
            earlierLabel = "Earlier",
            todayLabel = "Today",
            nowMs = nowMs
        )
        assertEquals(listOf("Pinned", "Today", expectedOlderDate, "Earlier"), byTime.keys.toList())
        assertEquals(listOf("pin-1"), byTime["Pinned"]?.map { it.id })
        assertEquals(listOf("today-1"), byTime["Today"]?.map { it.id })
        assertEquals(listOf("older-1"), byTime[expectedOlderDate]?.map { it.id })
        assertEquals(listOf("zero-ts"), byTime["Earlier"]?.map { it.id })

        // Project named identically to pinnedLabel avoids key collision with " ·" suffix
        val byProject = HomeHeadlessPresenter.groupRecentSessions(
            sessions = rows,
            grouping = HomeRecentGroupingKind.PROJECT,
            projectNames = emptyMap(),
            pinnedLabel = "Pinned",
            unassignedLabel = "Unassigned",
            earlierLabel = "Earlier",
            todayLabel = "Today",
            nowMs = nowMs
        )
        assertEquals("Pinned ·", byProject.keys.first())
        assertEquals(listOf("pin-1"), byProject["Pinned ·"]?.map { it.id })
        assertEquals(listOf("today-1"), byProject["Pinned"]?.map { it.id })

        val byPlatform = HomeHeadlessPresenter.groupRecentSessions(
            sessions = rows,
            grouping = HomeRecentGroupingKind.PLATFORM,
            projectNames = emptyMap(),
            pinnedLabel = "Pinned",
            unassignedLabel = "Unassigned",
            earlierLabel = "Earlier",
            todayLabel = "Today",
            platformLabelOf = HomeHeadlessPresenter::platformDisplayName,
            nowMs = nowMs
        )
        assertEquals(listOf("Pinned", "AI Studio", "Antigravity", "Codex"), byPlatform.keys.toList())
    }

    @Test
    fun resolveQuickJumpSessionSelectsTopPreferredOrOptionalFallback() {
        assertNull(HomeHeadlessPresenter.resolveQuickJumpSession(emptyList()))

        val mixed = listOf(
            session("ag-top", agent = "antigravity", timestampMs = 9_000L, pinned = true),
            session("codex-old", agent = "codex", timestampMs = 1_000L),
            session("codex-new", agent = "codex", timestampMs = 5_000L),
            session("codex-pinned", agent = "codex", timestampMs = 500L, pinned = true, pinnedAt = "2026-12-01T08:00:00.000Z")
        )
        assertEquals("codex-pinned", HomeHeadlessPresenter.resolveQuickJumpSession(mixed)?.id)
        assertEquals("ag-top", HomeHeadlessPresenter.resolveQuickJumpSession(mixed, preferredAgent = "antigravity")?.id)

        val noCodex = listOf(
            session("ai-1", agent = "aistudio", timestampMs = 4_000L),
            session("ag-1", agent = "antigravity", timestampMs = 9_000L)
        )
        assertNull(HomeHeadlessPresenter.resolveQuickJumpSession(noCodex))
        assertEquals("ag-1", HomeHeadlessPresenter.resolveQuickJumpSession(noCodex, fallbackToFirst = true)?.id)
    }

    @Test
    fun deriveProducesUnifiedSnapshotForBothHomeSkins() {
        val state = directoryState(
            sessions = listOf(
                session("c1", agent = "codex", status = "running", timestampMs = 300L, projectId = "p1"),
                session("c2", agent = "codex", status = "idle", timestampMs = 100L, projectId = ""),
                session("ag1", agent = "antigravity", status = "streaming", timestampMs = 200L, pinned = true, pinnedAt = "2026-12-01T08:00:00.000Z"),
                session("ai1", agent = "aistudio", status = "idle", timestampMs = 400L, projectId = "")
            ),
            online = true,
            stale = false,
            statusLine = "已连接",
            directoryAccounts = mapOf("codex:default" to account("codex:default", "codex"))
        )

        val derived = HomeHeadlessPresenter.derive(
            state = state,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = false
        )

        assertFalse(derived.offline)
        assertFalse(derived.loading)
        assertFalse(derived.initialLoading)
        assertEquals(listOf("ag1", "ai1", "c1", "c2"), derived.sortedSessions.map { it.id })
        assertEquals(listOf("codex", "antigravity", "aistudio"), derived.visiblePlatforms)
        assertEquals(listOf("ag1", "c1"), derived.runningSessions.map { it.id })
        assertEquals(listOf("ai1", "c2"), derived.unassignedSessions.map { it.id })
        assertEquals(listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA), derived.effectiveSectionOrder)
        assertEquals("c1", derived.quickJumpSession?.id)
        assertEquals(listOf("c1", "c2"), derived.sessionsForPlatform("codex").map { it.id })
        assertEquals(listOf("codex:default"), derived.accountsForPlatform("codex").map { it.accountRef })
        assertEquals(1, derived.quickJumpSessionsForPlatform("codex", limit = 1).size)
        assertNotNull(derived.quickJumpSession)

        // Verify both dual-skin Home screens delegate to HomeHeadlessPresenter.derive(...)
        val glassHome = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/PlatformWorkbenchScreen.kt").readText(Charsets.UTF_8)
        val paperHome = File("src/main/kotlin/com/lumi/agentpocket/feature/journal/JournalDirectoryScreen.kt").readText(Charsets.UTF_8)
        assertTrue("PlatformWorkbenchScreen must call HomeHeadlessPresenter.derive", glassHome.contains("HomeHeadlessPresenter.derive("))
        assertTrue("JournalDirectoryScreen must call HomeHeadlessPresenter.derive", paperHome.contains("HomeHeadlessPresenter.derive("))
    }
}
