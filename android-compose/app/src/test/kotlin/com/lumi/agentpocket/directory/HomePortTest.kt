package com.lumi.agentpocket

import com.lumi.agentpocket.core.port.HomeEmptyStateMode
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.port.HomeRecentGroupingKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure JVM unit tests for Layer 1 headless `HomePort` (`HomeHeadlessPresenter` & `HomeDirectoryDerivation`).
 */
class HomePortTest {

    @Before
    fun setUp() {
        PocketExtensionRegistry.clearForTest()
    }

    @After
    fun tearDown() {
        PocketExtensionRegistry.clearForTest()
    }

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
        projectNames: Map<String, String> = emptyMap(),
        offlineDemoMode: Boolean = false,
        hasPairedHost: Boolean = false,
        platformDescriptors: Map<String, PlatformDescriptor> = emptyMap(),
        platformCounts: Map<String, Int> = emptyMap(),
        platformSessionsByAgent: Map<String, List<SessionProjection>> = emptyMap(),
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
        themePalette = "mint",
        offlineDemoMode = offlineDemoMode,
        platformDescriptors = platformDescriptors,
        platformCounts = platformCounts,
        platformSessionsByAgent = platformSessionsByAgent,
        hasPairedHost = hasPairedHost
    )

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
        val descriptors = PlatformDescriptor.parseCatalogue("""
            {"platforms":[{"id":"nebula","label":"Nebula Studio","iconKey":"agent","accentColor":"#5588AA",
              "quotaModel":"bucketed","accountQuota":{"accountRef":"nebula:local"},"ready":true,
              "capabilities":{"canCreate":true,"canSteer":false}}]}
        """.trimIndent())
        val visible = HomeHeadlessPresenter.resolveVisiblePlatforms(byPlatform, descriptors)

        assertEquals(listOf("nebula", "aistudio", "codex", "gemini"), visible)
        val nebula = descriptors.getValue("nebula")
        assertEquals("Nebula Studio", nebula.label)
        assertEquals("nebula:local", nebula.accountRef)
        assertEquals("bucketed", nebula.quotaModel)
        assertEquals(setOf("canCreate"), nebula.capabilities)
        assertEquals(listOf("s-codex-1", "s-codex-2"), byPlatform["codex"]?.map { it.id })
        assertEquals(listOf("s-ai"), byPlatform["aistudio"]?.map { it.id })

        // Empty non-core platform maps do not leak into visiblePlatforms
        val withEmptyExtra = byPlatform + ("empty_agent" to emptyList())
        assertEquals(visible, HomeHeadlessPresenter.resolveVisiblePlatforms(withEmptyExtra, descriptors))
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
            session("today-1", agent = "lumi", timestampMs = nowMs, projectId = "p1", projectName = "Pinned"),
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
            platformLabelOf = { id -> if (id == "lumi") "Lumi" else HomeHeadlessPresenter.platformDisplayName(id) },
            nowMs = nowMs
        )
        assertEquals(listOf("Pinned", "Lumi", "Antigravity", "Codex"), byPlatform.keys.toList())
    }

    @Test
    fun resolveQuickJumpSessionSelectsPreferredExtensionOrOptionalFallback() {
        assertNull(HomeHeadlessPresenter.resolveQuickJumpSession(emptyList()))

        val mixed = listOf(
            session("codex-top", agent = "codex", timestampMs = 9_000L, pinned = true, pinnedAt = "2026-12-02T08:00:00.000Z"),
            session("companion-old", agent = "companion", timestampMs = 1_000L),
            session("companion-new", agent = "companion", timestampMs = 5_000L),
            session("companion-pinned", agent = "companion", timestampMs = 500L, pinned = true, pinnedAt = "2026-12-01T08:00:00.000Z")
        )
        assertNull(HomeHeadlessPresenter.resolveQuickJumpSession(mixed))
        assertEquals("codex-top", HomeHeadlessPresenter.resolveQuickJumpSession(mixed, fallbackToFirst = true)?.id)

        PocketExtensionRegistry.registerChatPlatform(
            fakeRemotePlatformExtension(platformId = "companion", quickJumpPriority = 10)
        )
        assertEquals("companion-pinned", HomeHeadlessPresenter.resolveQuickJumpSession(mixed)?.id)
        assertEquals("codex-top", HomeHeadlessPresenter.resolveQuickJumpSession(mixed, preferredAgent = "codex")?.id)

        val noCompanion = listOf(
            session("codex-1", agent = "codex", timestampMs = 4_000L),
            session("ag-1", agent = "antigravity", timestampMs = 9_000L)
        )
        assertNull(HomeHeadlessPresenter.resolveQuickJumpSession(noCompanion))
        assertEquals("ag-1", HomeHeadlessPresenter.resolveQuickJumpSession(noCompanion, fallbackToFirst = true)?.id)
    }

    @Test
    fun deriveProducesUnifiedSnapshotForBothHomeSkins() {
        val state = directoryState(
            sessions = listOf(
                session("c1", agent = "codex", status = "running", timestampMs = 300L, projectId = "p1"),
                session("c2", agent = "codex", status = "idle", timestampMs = 100L, projectId = ""),
                session("l1", agent = "lumi", status = "streaming", timestampMs = 200L, pinned = true, pinnedAt = "2026-12-01T08:00:00.000Z"),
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
        assertEquals(listOf("l1", "ai1", "c1", "c2"), derived.sortedSessions.map { it.id })
        assertEquals(listOf("codex", "lumi", "aistudio"), derived.visiblePlatforms)
        assertEquals(listOf("l1", "c1"), derived.runningSessions.map { it.id })
        assertEquals(listOf("ai1", "c2"), derived.unassignedSessions.map { it.id })
        assertEquals(listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA), derived.effectiveSectionOrder)
        assertNull(derived.quickJumpSession)
        assertEquals(listOf("c1", "c2"), derived.sessionsForPlatform("codex").map { it.id })
        assertEquals(listOf("codex:default"), derived.accountsForPlatform("codex").map { it.accountRef })
        assertEquals(1, derived.quickJumpSessionsForPlatform("codex", limit = 1).size)

        PocketExtensionRegistry.registerChatPlatform(
            fakeRemotePlatformExtension(platformId = "lumi", quickJumpPriority = 10)
        )
        val derivedWithExt = HomeHeadlessPresenter.derive(
            state = state,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = false
        )
        assertEquals("l1", derivedWithExt.quickJumpSession?.id)
        assertNotNull(derivedWithExt.quickJumpSession)

    }

    @Test
    fun resolveEmptyStateModeAndSecondarySectionSuppressionHandleAllFourHomeModes() {
        // 1. Fresh unpaired (offline + 0 sessions + !offlineDemoMode + !hasPairedHost)
        //    must suppress PLATFORMS_QUOTA and PROJECT_HUB so first launch stays uncluttered.
        val unpairedState = directoryState(
            sessions = emptyList(),
            online = false,
            stale = true,
            offlineDemoMode = false,
            hasPairedHost = false
        )
        val unpairedDerived = HomeHeadlessPresenter.derive(
            state = unpairedState,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = true
        )
        assertEquals(HomeEmptyStateMode.FreshUnpaired, unpairedDerived.emptyStateMode)
        assertEquals(listOf(HomeLayoutSection.SESSIONS), unpairedDerived.effectiveSectionOrder)

        // 2. Paired host currently offline keeps secondary sections visible and enters PairedOffline
        val pairedOfflineState = directoryState(
            sessions = emptyList(),
            online = false,
            stale = true,
            offlineDemoMode = false,
            hasPairedHost = true
        )
        val pairedOfflineDerived = HomeHeadlessPresenter.derive(
            state = pairedOfflineState,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = true
        )
        assertEquals(HomeEmptyStateMode.PairedOffline, pairedOfflineDerived.emptyStateMode)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, pairedOfflineDerived.effectiveSectionOrder)

        // 3. PC connected with 0 sessions enters ConnectedEmpty (never Scan QR) and resolves first ready platform
        val descriptors = PlatformDescriptor.parseCatalogue(
            """{"platforms":[
                {"id":"antigravity","label":"Antigravity","ready":true,"capabilities":{"canCreate":true}},
                {"id":"codex","label":"Codex","ready":true,"capabilities":{"canCreate":true}}
            ]}""".trimIndent()
        )
        val connectedEmptyState = directoryState(
            sessions = emptyList(),
            online = true,
            stale = false,
            offlineDemoMode = false,
            hasPairedHost = true,
            platformDescriptors = descriptors
        )
        val connectedEmptyDerived = HomeHeadlessPresenter.derive(
            state = connectedEmptyState,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = false
        )
        assertEquals(HomeEmptyStateMode.ConnectedEmpty, connectedEmptyDerived.emptyStateMode)
        assertEquals(
            listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA),
            connectedEmptyDerived.effectiveSectionOrder
        )
        assertEquals(
            "antigravity",
            HomeHeadlessPresenter.resolveFirstReadyPlatform(
                visiblePlatforms = connectedEmptyDerived.visiblePlatforms,
                accountsByPlatform = connectedEmptyDerived.accountsByPlatform
            )
        )
        assertEquals(
            "codex",
            HomeHeadlessPresenter.resolveFirstReadyPlatform(
                visiblePlatforms = emptyList(),
                accountsByPlatform = emptyMap()
            )
        )

        // 4. Active sessions (even if offline with cached sessions) or Offline Demo -> ActiveSessions
        val cachedOfflineSessions = directoryState(
            sessions = listOf(session("cached-1")),
            online = false,
            stale = true,
            hasPairedHost = false
        )
        val activeDerived = HomeHeadlessPresenter.derive(
            state = cachedOfflineSessions,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = true
        )
        assertEquals(HomeEmptyStateMode.ActiveSessions, activeDerived.emptyStateMode)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, activeDerived.effectiveSectionOrder)

        val demoEmptyState = directoryState(
            sessions = emptyList(),
            online = false,
            stale = true,
            offlineDemoMode = true,
            hasPairedHost = false
        )
        val demoDerived = HomeHeadlessPresenter.derive(
            state = demoEmptyState,
            configuredSectionOrder = HomeLayoutSection.DEFAULT_ORDER,
            engineeringHubEnabled = true
        )
        assertEquals(HomeEmptyStateMode.ActiveSessions, demoDerived.emptyStateMode)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, demoDerived.effectiveSectionOrder)
    }

    @Test
    fun resolveHasPairedHostDistinguishesUnpairedLoopbackFromPairedAndManuallyConfiguredHosts() {
        val freshDefault = HostIndex(HostIndex.DEFAULT, listOf(HostEntry(HostIndex.DEFAULT, "", slotNumber = 1)))

        // Never paired: blank or loopback-only URL with empty app key -> unpaired
        assertFalse(resolveHasPairedHost(freshDefault))
        assertFalse(
            resolveHasPairedHost(
                hostIndex = freshDefault,
                connectionSnapshot = HostConnectionSnapshot(
                    appKey = "",
                    lanBase = "http://127.0.0.1:8899"
                )
            )
        )
        assertFalse(
            resolveHasPairedHost(
                hostIndex = freshDefault,
                connectionSnapshot = HostConnectionSnapshot(
                    appKey = "",
                    lanBase = "http://192.168.1.6:8899"
                ),
                hasExplicitSavedEndpoint = false
            )
        )

        // Real non-loopback endpoint + app key -> paired
        assertTrue(
            resolveHasPairedHost(
                hostIndex = freshDefault,
                connectionSnapshot = HostConnectionSnapshot(
                    appKey = "secret-key-123",
                    lanBase = "http://192.168.1.6:8899"
                )
            )
        )

        // Manually saved non-loopback endpoint -> paired
        assertTrue(
            resolveHasPairedHost(
                hostIndex = freshDefault,
                connectionSnapshot = HostConnectionSnapshot(
                    appKey = "",
                    tailscaleBase = "http://100.64.0.12:8899"
                ),
                hasExplicitSavedEndpoint = true
            )
        )

        // Host metadata evidence (gatewayId / lastConnectedAt / alias / multiple hosts) -> paired
        assertTrue(
            resolveHasPairedHost(
                HostIndex(HostIndex.DEFAULT, listOf(HostEntry(HostIndex.DEFAULT, "", gatewayId = "gw-abc")))
            )
        )
        assertTrue(
            resolveHasPairedHost(
                HostIndex(HostIndex.DEFAULT, listOf(HostEntry(HostIndex.DEFAULT, "", lastConnectedAt = 1_700_000_000_000L)))
            )
        )
        assertTrue(
            resolveHasPairedHost(
                HostIndex(HostIndex.DEFAULT, listOf(HostEntry(HostIndex.DEFAULT, "Home PC")))
            )
        )
        assertTrue(
            resolveHasPairedHost(
                HostIndex(
                    HostIndex.DEFAULT,
                    listOf(
                        HostEntry(HostIndex.DEFAULT, "", slotNumber = 1),
                        HostEntry("host-2", "", slotNumber = 2)
                    )
                )
            )
        )
    }

    @Test
    fun deriveUsesPlatformCountsAndMergesPerPlatformSessions() {
        val global = listOf(
            session("codex:1", agent = "codex", timestampMs = 500L),
            session("webbridge:1", agent = "webbridge", timestampMs = 200L)
        )
        val perPlatform = mapOf(
            "webbridge" to listOf(
                session("webbridge:1", agent = "webbridge", timestampMs = 200L),
                session("webbridge:2", agent = "webbridge", timestampMs = 300L),
                session("webbridge:3", agent = "webbridge", timestampMs = 100L)
            )
        )
        val derived = HomeHeadlessPresenter.derive(
            state = directoryState(
                sessions = global,
                platformCounts = mapOf("codex" to 12, "webbridge" to 4, "quiet" to 3),
                platformSessionsByAgent = perPlatform,
            )
        )
        assertEquals(12, derived.sessionCountForPlatform("codex"))
        assertEquals(4, derived.sessionCountForPlatform("webbridge"))
        assertEquals(3, derived.sessionCountForPlatform("quiet"))
        assertEquals(
            listOf("webbridge:2", "webbridge:1", "webbridge:3"),
            derived.sessionsForPlatform("webbridge").map { it.id }
        )
        assertTrue("quiet" in derived.visiblePlatforms)
        // Global recent list stays untouched by per-platform lazy fetch
        assertEquals(listOf("codex:1", "webbridge:1"), derived.sortedSessions.map { it.id })
    }
}
