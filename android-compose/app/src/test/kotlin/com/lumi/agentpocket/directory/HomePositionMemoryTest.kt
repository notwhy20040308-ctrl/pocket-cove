package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HomePositionMemoryTest {
    private val saved = mutableMapOf<String, String>()
    private fun open(gateway: String) = HomePositionMemory(gateway, saved::get) { key, value -> saved[key] = value }
    private val ids = (1..12).map { "session-$it" }

    @Test fun aNewSkinOrProcessRestoresTabSeventhSessionAndOffsetByIdentity() {
        val first = open("gateway-a")
        assertEquals(HomeSessionsTab.RECENT, first.tab)
        first.tab = HomeSessionsTab.RUNNING
        first.save("RUNNING", HomeScrollAnchor(ids, 6, 13))
        first.save("PINNED", HomeScrollAnchor(ids.reversed(), 8, 7))
        val reopened = open("gateway-a")
        assertEquals(HomeSessionsTab.RUNNING, reopened.tab)
        val anchor = reopened.anchor("RUNNING")!!
        val reordered = listOf("new-session") + ids
        assertEquals("session-7", reordered[anchor.resolve(reordered)])
        assertEquals(13, anchor.offset)
        assertEquals(7, reopened.anchor("PINNED")!!.offset)
        assertEquals(HomeSessionsTab.RECENT, open("gateway-b").tab)
        assertNull(open("gateway-b").anchor("RUNNING"))
    }

    @Test fun whenMultipleRunningSessionsFinishChooseClosestSurvivingFormerNeighbor() {
        val anchor = HomeScrollAnchor(ids, 6, 9)
        val remaining = listOf(ids[11], ids[3], ids[8], ids[0])
        assertEquals(ids[8], remaining[anchor.resolve(remaining)])
        assertEquals(0, anchor.resolve(emptyList()))
        assertEquals(1, anchor.resolve(listOf("x", "y")))
    }

    @Test fun sectionAnchorFollowsHotLayoutOrderAndOptionalUpdateBanner() {
        val first = open("a")
        val sections = listOf("sessions", "quota", "projects")
        first.save("sections", HomeScrollAnchor(sections, 1, 53))
        val order = listOf("update", "projects", "sessions", "quota")
        val anchor = open("a").anchor("sections")!!
        assertEquals("quota", order[anchor.resolve(order)])
        assertEquals(53, anchor.offset)
    }

    @Test fun logicalSectionKeysCoverPaginatedLoadMoreOfflineDemoAndSearchStates() {
        val defaultOrder = listOf(
            HomeLayoutSection.SESSIONS,
            HomeLayoutSection.PLATFORMS_QUOTA,
            HomeLayoutSection.PROJECT_HUB
        )
        val plainHome = buildHomeLogicalSectionKeys(
            homeSectionOrder = defaultOrder,
            hasUpdateBanner = false,
            hasMoreSessions = true
        )
        val homeWithBanners = buildHomeLogicalSectionKeys(
            homeSectionOrder = defaultOrder,
            hasUpdateBanner = true,
            hasPendingBanner = true,
            hasOfflineDemoPill = true,
            hasMoreSessions = true
        )
        assertEquals(listOf("sessions", "platforms_quota", "project_hub", "load_more_sessions"), plainHome)
        assertEquals(
            listOf("offline_demo", "pending", "update", "sessions", "platforms_quota", "project_hub", "load_more_sessions"),
            homeWithBanners
        )

        val beforeSearchIndex = homeWithBanners.indexOf("load_more_sessions")
        assertEquals(
            HomeViewportTarget(index = beforeSearchIndex, scrollOffset = 19),
            resolveHomeAnchorBetweenKeys(homeWithBanners, beforeSearchIndex, 19, homeWithBanners)
        )
        assertEquals(
            HomeViewportTarget(index = plainHome.indexOf("load_more_sessions"), scrollOffset = 19),
            resolveHomeAnchorBetweenKeys(homeWithBanners, beforeSearchIndex, 19, plainHome)
        )

    }

    @Test fun directoryResultsReplaceTheHomeListOnlyForAnOpenNonblankSearch() {
        fun showingResults(expanded: Boolean, query: String): Boolean = HomeDirectorySearch(
            expanded = expanded,
            query = query,
            loading = false,
            focusOnOpen = false,
            onFocusRequested = {},
            toggle = {},
            close = {},
            changeQuery = {}
        ).showingResults

        assertFalse(showingResults(expanded = false, query = "saved query"))
        assertFalse(showingResults(expanded = true, query = ""))
        assertFalse(showingResults(expanded = true, query = "  "))
        assertTrue(showingResults(expanded = true, query = "gateway"))
    }

    @Test fun returnFromChatResetsOffsetWhenAnchoredBannerVanishesAndPreservesExactPositionOtherwise() {
        val withPending = listOf("pending", "sessions", "platforms_quota", "project_hub", "load_more_sessions")
        val withoutPending = listOf("sessions", "platforms_quota", "project_hub", "load_more_sessions")

        // Anchored directly inside a vanished banner: must land cleanly at (0, 0) on "sessions", never carry stale banner offset.
        assertEquals(
            HomeViewportTarget(index = 0, scrollOffset = 0),
            resolveHomeAnchorBetweenKeys(
                previousKeys = withPending,
                previousIndex = 0,
                previousOffset = 180,
                nextKeys = withoutPending
            )
        )

        // Anchored on "sessions" while banner existed: banner disappears -> shifts index 1 -> 0 and keeps exact offset.
        assertEquals(
            HomeViewportTarget(index = 0, scrollOffset = 64),
            resolveHomeAnchorBetweenKeys(
                previousKeys = withPending,
                previousIndex = 1,
                previousOffset = 64,
                nextKeys = withoutPending
            )
        )

        // Same keys at top (0, 0): stays at (0, 0).
        assertEquals(
            HomeViewportTarget(index = 0, scrollOffset = 0),
            resolveHomeAnchorBetweenKeys(
                previousKeys = withoutPending,
                previousIndex = 0,
                previousOffset = 0,
                nextKeys = withoutPending
            )
        )
    }

    @Test fun quotaRingProportionsBalanceAntigravityDualAndCodexSingle() {
        val agDual = HomeQuotaRingMetrics.POOL_DUAL_RING_DIAMETER_DP
        val codexSingle = HomeQuotaRingMetrics.COMPACT_SINGLE_RING_DIAMETER_DP
        val ratio = agDual.toFloat() / codexSingle.toFloat()
        assertTrue("Antigravity dual-ring ($agDual dp) should be expanded to fill tile header (>= 38dp)", agDual >= 38)
        assertTrue("Antigravity ($agDual dp) and Codex ($codexSingle dp) rings should be visually balanced (ratio=$ratio)", ratio in 0.85f..1.05f)
        val innerCenterDiameter = agDual - 2f * (
            HomeQuotaRingMetrics.DUAL_OUTER_STROKE_DP +
                HomeQuotaRingMetrics.DUAL_RING_GAP_DP +
                HomeQuotaRingMetrics.DUAL_INNER_STROKE_DP * 0.5f
            )
        assertTrue("Inner concentric ring diameter ($innerCenterDiameter dp) must stay clearly readable (>= 20dp)", innerCenterDiameter >= 20f)
    }
}
