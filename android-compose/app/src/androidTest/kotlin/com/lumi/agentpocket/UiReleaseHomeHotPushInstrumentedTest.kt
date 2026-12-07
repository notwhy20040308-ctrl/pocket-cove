package com.lumi.agentpocket

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * In-process dual-skin Compose UI verification for ISS-167 hot layout push (A -> B -> A):
 * - Verifies PlatformWorkbenchScreen (Liquid Glass) and JournalDirectoryScreen (Paper Journal)
 *   live-swap `sessions` and `platforms_quota` positions in the same process without losing
 *   selected Home tab state or triggering any GlassProbe hits in Paper Journal.
 */
class UiReleaseHomeHotPushInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private fun sampleDirectoryState(): DirectoryProjection {
        val s1 = SessionProjection(
            id = "codex:hot-1",
            agent = "codex",
            displayTitle = "置顶测试会话",
            preview = "验证热更时页签不丢",
            status = "idle",
            updatedAt = "2026-11-29T05:10:00Z",
            accountRef = "codex:default",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "chat",
            modelId = "gpt-5",
            timestampMs = 5_000L,
            writable = true,
            capabilities = setOf("read", "send", "pin"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "",
            projectName = "",
            pinPending = false,
            pinned = true,
            pinnedAt = "2026-11-29T05:10:00Z",
            pinSource = "mobile"
        )
        val s2 = s1.copy(
            id = "antigravity:hot-2",
            agent = "antigravity",
            displayTitle = "最近会话",
            pinned = false,
            pinnedAt = null,
            timestampMs = 4_000L
        )
        return DirectoryProjection(
            appUpdate = AppUpdater.AppUpdateUiState(),
            archivingSessionIds = emptySet(),
            connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
            developerArchitecture = false,
            directoryAccounts = emptyMap(),
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            nightMode = false,
            projectHub = BacklogModels.ProjectHubSummary(),
            globalChanges = emptyList(),
            projectNames = emptyMap(),
            rttMs = 12L,
            sessions = listOf(s1, s2),
            statusLine = "局域网 · 2 个会话",
            themePalette = "mint"
        )
    }

    @Test
    fun liquidGlassHomeLiveSwapsSessionsAndQuotaAndPreservesSelectedTab() {
        val dirState = sampleDirectoryState()
        var cfg by mutableStateOf(
            UiRemoteConfig(
                revision = 1L,
                uiVersion = "ui-1",
                homeSectionOrder = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
            )
        )

        compose.setContent {
            AgentPocketTheme(nightMode = false, palette = "mint") {
                CompositionLocalProvider(
                    LocalUiConfig provides cfg,
                    LocalPaperJournal provides false,
                    LocalPocketSurfaceProvider provides GlassSurfaceProvider,
                    LocalPocketSkinTokens provides resolveGlassSkinTokens(night = false, palette = "mint"),
                ) {
                    UnifiedHomeScreen(
                        state = dirState,
                        onOpenSession = {},
                        onRefresh = {},
                        onOpenSettings = {},
                        onOpenUpdate = {},
                        onDismissUpdate = {},
                        bottomNav = {}
                    )
                }
            }
        }

        // Switch Home sessions card to "置顶" tab before hot-pushing B
        compose.onNodeWithText("置顶").performClick()
        compose.waitForIdle()

        val sessionsTopA = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
        val quotaTopA = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
        assertTrue("State A: sessions ($sessionsTopA) must be above platforms_quota ($quotaTopA)", sessionsTopA < quotaTopA)

        // Hot-push B (quota-first) in the exact same process
        cfg = cfg.copy(
            revision = 2L,
            uiVersion = "ui-2",
            homeSectionOrder = listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS, HomeLayoutSection.PROJECT_HUB)
        )
        compose.waitForIdle()

        val sessionsTopB = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
        val quotaTopB = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
        assertTrue("State B: platforms_quota ($quotaTopB) must be above sessions ($sessionsTopB)", quotaTopB < sessionsTopB)
        // Selected "置顶" tab content remains visible after layout swap
        compose.onNodeWithText("置顶测试会话").assertExists()

        // Rollback A (r3, sessions-first) in the exact same process
        cfg = cfg.copy(
            revision = 3L,
            uiVersion = "ui-1",
            homeSectionOrder = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
        )
        compose.waitForIdle()

        val sessionsTopA2 = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
        val quotaTopA2 = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
        assertTrue("State A (rollback r3): sessions ($sessionsTopA2) must return above platforms_quota ($quotaTopA2)", sessionsTopA2 < quotaTopA2)
        assertTrue(
            "State A (rollback r3): sessions header ($sessionsTopA2) must stay inside top viewport near A1 ($sessionsTopA)",
            kotlin.math.abs((sessionsTopA2 - sessionsTopA).value) <= 4f
        )
        compose.onNodeWithText("置顶测试会话").assertExists()
    }

    @Test
    fun paperJournalHomeLiveSwapsWithZeroGlassProbeHits() {
        val dirState = sampleDirectoryState()
        var cfg by mutableStateOf(
            UiRemoteConfig(
                revision = 1L,
                uiVersion = "ui-1",
                homeSectionOrder = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
            )
        )
        val prevTrace = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                AgentPocketTheme(nightMode = false, palette = "mint") {
                    CompositionLocalProvider(
                        LocalUiConfig provides cfg,
                        LocalPaperJournal provides true,
                        LocalPocketSurfaceProvider provides PaperSurfaceProvider,
                        LocalPocketSkinTokens provides resolvePaperSkinTokens(night = false, palette = "mint"),
                    ) {
                        UnifiedHomeScreen(
                            state = dirState,
                            onOpenSession = {},
                            onRefresh = {},
                            onOpenSettings = {},
                            onOpenUpdate = {},
                            onDismissUpdate = {},
                            bottomNav = {}
                        )
                    }
                }
            }
            compose.waitForIdle()
            val sA = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
            val qA = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
            assertTrue("Paper A: sessions ($sA) < quota ($qA)", sA < qA)

            cfg = cfg.copy(
                revision = 2L,
                uiVersion = "ui-2",
                homeSectionOrder = listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS, HomeLayoutSection.PROJECT_HUB)
            )
            compose.waitForIdle()
            val sB = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
            val qB = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
            assertTrue("Paper B: quota ($qB) < sessions ($sB)", qB < sB)

            cfg = cfg.copy(
                revision = 3L,
                uiVersion = "ui-1",
                homeSectionOrder = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
            )
            compose.waitForIdle()
            val sA2 = compose.onNodeWithTag(HomeLayoutSection.SESSIONS.testTag).getUnclippedBoundsInRoot().top
            val qA2 = compose.onNodeWithTag(HomeLayoutSection.PLATFORMS_QUOTA.testTag).getUnclippedBoundsInRoot().top
            assertTrue("Paper A rollback: sessions ($sA2) < quota ($qA2)", sA2 < qA2)
            assertTrue("Paper Journal must keep 0 GlassProbe hits across A->B->A, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prevTrace
        }
    }
}
