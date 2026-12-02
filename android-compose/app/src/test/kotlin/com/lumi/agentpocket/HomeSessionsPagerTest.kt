package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class HomeSessionsPagerTest {

    private fun session(
        id: String,
        agent: String = "codex",
        status: String = "idle",
        timestampMs: Long = 1_000L,
        updatedAt: String = "2026-11-28T10:00:00.000Z",
        pinned: Boolean = false,
        pinnedAt: String? = null,
        pinPending: Boolean = false,
        capabilities: Set<String> = setOf("read", "send", "pin", "archive"),
        turnStartedAt: String = "",
        runHeadline: String = ""
    ) = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = "Session $id",
        preview = "Preview $id",
        status = status,
        updatedAt = updatedAt,
        accountRef = "$agent:default",
        runHeadline = runHeadline,
        turnStartedAt = turnStartedAt,
        sessionKind = "chat",
        modelId = "gpt-5",
        timestampMs = timestampMs,
        writable = true,
        capabilities = capabilities,
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "proj-1",
        projectName = "AgentPocket",
        pinPending = pinPending,
        pinned = pinned,
        pinnedAt = pinnedAt,
        pinSource = if (pinned) "mobile" else "none"
    )

    private fun pocketItem(
        id: String,
        timestampMs: Long,
        status: String = "idle",
        pinned: Boolean = false,
        pinnedAt: String? = null
    ) = PocketModels.SessionItem().apply {
        this.id = id
        agent = "codex"
        displayTitle = "Title $id"
        this.status = status
        this.timestampMs = timestampMs
        capabilities.add("read")
        capabilities.add("pin")
        capabilities.add("archive")
        raw = JSONObject()
            .put("pinned", pinned)
            .put("pinnedAt", pinnedAt ?: JSONObject.NULL)
            .put("pinSource", if (pinned) "mobile" else "none")
    }

    private fun linearize(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun compositeOver(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = (fg.red * a + bg.red * inv).coerceIn(0f, 1f),
            green = (fg.green * a + bg.green * inv).coerceIn(0f, 1f),
            blue = (fg.blue * a + bg.blue * inv).coerceIn(0f, 1f),
            alpha = 1f
        )
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val effFg = if (fg.alpha < 0.999f) compositeOver(fg, bg) else fg
        val l1 = relativeLuminance(effFg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun tabsDefaultToRecentAndPreserveCanonicalThreeTabOrder() {
        assertEquals(listOf(HomeSessionsTab.PINNED, HomeSessionsTab.RECENT, HomeSessionsTab.RUNNING), HomeSessionsTab.entries)
        assertEquals(listOf("置顶", "最近", "运行中"), HomeSessionsTab.entries.map { it.label })
        assertEquals(HomeSessionsTab.RECENT.pageIndex, HomeSessionsTab.DEFAULT_INDEX)
        assertEquals(1, HomeSessionsTab.DEFAULT_INDEX)
        assertEquals(HomeSessionsTab.PINNED, HomeSessionsTab.fromIndex(0))
        assertEquals(HomeSessionsTab.RECENT, HomeSessionsTab.fromIndex(1))
        assertEquals(HomeSessionsTab.RUNNING, HomeSessionsTab.fromIndex(2))
        assertEquals(HomeSessionsTab.RECENT, HomeSessionsTab.fromIndex(-1))
        assertEquals(HomeSessionsTab.RECENT, HomeSessionsTab.fromIndex(99))
    }

    @Test
    fun pinnedTabSortsByPinnedAtDescendingAndIncludesEveryPinnedSession() {
        val rows = listOf(
            session("unpinned", timestampMs = 9_999L, pinned = false),
            session("pin-null-old", timestampMs = 100L, pinned = true, pinnedAt = null),
            session("pin-null-new", timestampMs = 500L, pinned = true, pinnedAt = null),
            session("pin-early", timestampMs = 900L, pinned = true, pinnedAt = "2026-11-28T08:00:00.000Z"),
            session("pin-latest", timestampMs = 100L, pinned = true, pinnedAt = "2026-11-28T15:30:00.000Z"),
            session("pin-mid-b", timestampMs = 400L, pinned = true, pinnedAt = "2026-11-28T12:00:00.000Z"),
            session("pin-mid-a", timestampMs = 400L, pinned = true, pinnedAt = "2026-11-28T12:00:00.000Z")
        )
        val proj = buildHomeSessionsTabsProjection(rows)
        assertEquals(6, proj.pinnedCount)
        assertEquals("6", proj.compactTabBadge(HomeSessionsTab.PINNED))
        assertEquals(
            listOf("pin-latest", "pin-mid-a", "pin-mid-b", "pin-early", "pin-null-new", "pin-null-old"),
            proj.pinnedVisible.map { it.id }
        )
        assertTrue(proj.pinnedVisible.all { it.pinned })
        assertEquals("全部 (7) ›", proj.allButtonLabel())
    }

    @Test
    fun rollingDirectoryRetainsTheSeventhPinnedAndRunningSessionInBothCards() {
        val sessions = (1..12).map { n ->
            session("s$n", timestampMs = (13 - n).toLong(), pinned = true, status = "running")
        }
        val initial = buildHomeSessionsTabsProjection(sessions)
        for (tab in HomeSessionsTab.entries) {
            val ids = initial.visibleFor(tab).map { it.id }
            assertEquals("s7", ids[6])
            assertEquals(12, ids.size)
        }
        val previous = HomeScrollAnchor(initial.runningVisible.map { it.id }, 6, 12)
        val updated = buildHomeSessionsTabsProjection(sessions.map {
            if (it.id == "s7") it.copy(status = "done") else it
        })
        val activeIds = updated.visibleFor(HomeSessionsTab.RUNNING).map { it.id }
        assertEquals("s8", activeIds[previous.resolve(activeIds)])
        assertEquals("s7", updated.pinnedVisible[6].id)
    }

    @Test
    fun recentTabOrdersByActivityTimeWithoutLettingOldPinsCrowdOutFreshSessions() {
        val rows = listOf(
            session("old-pin-1", timestampMs = 100L, pinned = true, pinnedAt = "2026-11-28T16:00:00.000Z"),
            session("old-pin-2", timestampMs = 200L, pinned = true, pinnedAt = "2026-11-28T15:00:00.000Z"),
            session("fresh-running", timestampMs = 9_000L, status = "running", pinned = false),
            session("fresh-pinned", timestampMs = 8_000L, pinned = true, pinnedAt = "2026-11-28T09:00:00.000Z"),
            session("fresh-3", timestampMs = 7_000L),
            session("fresh-4", timestampMs = 6_000L),
            session("fresh-5", timestampMs = 5_000L),
            session("fresh-6", timestampMs = 4_000L),
            // Duplicate id should be deduplicated cleanly
            session("fresh-3", timestampMs = 1_000L)
        )
        val proj = buildHomeSessionsTabsProjection(rows)
        assertEquals(8, proj.totalCount)
        assertEquals(8, proj.recentCount)
        assertEquals("", proj.compactTabBadge(HomeSessionsTab.RECENT))
        assertEquals(
            listOf("fresh-running", "fresh-pinned", "fresh-3", "fresh-4", "fresh-5", "fresh-6", "old-pin-2", "old-pin-1"),
            proj.recentVisible.map { it.id }
        )
        // Badges on Recent rows stay intact: pinned marker + running state
        assertTrue(proj.recentVisible[0].status == "running")
        assertTrue(proj.recentVisible[1].pinned)
        // Pinned tab still keeps all 3 pinned sessions ordered by pinnedAt desc
        assertEquals(listOf("old-pin-1", "old-pin-2", "fresh-pinned"), proj.pinnedVisible.map { it.id })
    }

    @Test
    fun runningTabStrictlyFiltersActiveTasksRespectsOfflineAndFormatsElapsed() {
        val rows = listOf(
            session("r-stream", status = "STREAMING", timestampMs = 5_000L, turnStartedAt = "2026-11-28T10:00:00.000Z"),
            session("r-run", status = "running", timestampMs = 6_000L, turnStartedAt = "2026-11-28T09:53:39.000Z"),
            session("w-wait", status = "waiting", timestampMs = 9_000L),
            session("i-idle", status = "idle", timestampMs = 9_500L),
            session("d-done", status = "done", timestampMs = 9_800L),
            session("e-err", status = "error", timestampMs = 9_900L)
        )
        val liveProj = buildHomeSessionsTabsProjection(rows, offline = false, loading = false)
        assertEquals(2, liveProj.runningCount)
        assertEquals("2", liveProj.compactTabBadge(HomeSessionsTab.RUNNING))
        // ISS-193: stable sort by turnStartedAt desc (newest-started turn first), immune to live timestampMs jitter
        assertEquals(listOf("r-stream", "r-run"), liveProj.runningVisible.map { it.id })

        // Mutating timestampMs during live streaming MUST NOT reshuffle running order
        val mutatedRows = rows.map {
            if (it.id == "r-run") it.copy(timestampMs = 999_999L) else it
        }
        val afterTickProj = buildHomeSessionsTabsProjection(mutatedRows, offline = false, loading = false)
        assertEquals(listOf("r-stream", "r-run"), afterTickProj.runningVisible.map { it.id })

        // Verify exact 6m21s compact elapsed formatting used on running rows
        val nowMs = PocketModels.parseIsoMs("2026-11-28T10:00:00.000Z")
        assertEquals("6m21s", RunProgressModels.formatElapsedCompact("2026-11-28T09:53:39.000Z", nowMs))

        // Offline & loading states suppress stale running tasks cleanly
        val offlineProj = buildHomeSessionsTabsProjection(rows, offline = true, loading = false)
        assertEquals(0, offlineProj.runningCount)
        assertTrue(offlineProj.runningVisible.isEmpty())
        assertEquals("", offlineProj.compactTabBadge(HomeSessionsTab.RUNNING))

        val loadingProj = buildHomeSessionsTabsProjection(rows, offline = false, loading = true)
        assertEquals(0, loadingProj.runningCount)
        assertTrue(loadingProj.runningVisible.isEmpty())
    }

    @Test
    fun emptyStatesAndMultiTaskScalingPreserveCopyAndCaps() {
        val emptyProj = buildHomeSessionsTabsProjection(emptyList())
        assertEquals(0, emptyProj.totalCount)
        assertEquals("全部 ›", emptyProj.allButtonLabel())
        assertTrue(emptyProj.visibleFor(HomeSessionsTab.PINNED).isEmpty())
        assertTrue(emptyProj.visibleFor(HomeSessionsTab.RECENT).isEmpty())
        assertTrue(emptyProj.visibleFor(HomeSessionsTab.RUNNING).isEmpty())
        assertEquals("长按任意会话或点聊天右上角 ⋯ 即可置顶", HomeSessionsCopy.EMPTY_PINNED)
        assertEquals("暂无最近会话", HomeSessionsCopy.EMPTY_RECENT)
        assertEquals("当前无运行中任务", HomeSessionsCopy.EMPTY_RUNNING)

        val manyRunning = (1..105).map { idx ->
            session("run-$idx", status = if (idx % 2 == 0) "running" else "streaming", timestampMs = idx.toLong())
        }
        val busyProj = buildHomeSessionsTabsProjection(manyRunning)
        assertEquals(105, busyProj.runningCount)
        assertEquals(105, busyProj.runningVisible.size)
        assertEquals("99+", busyProj.compactTabBadge(HomeSessionsTab.RUNNING))
        assertEquals(listOf("run-105", "run-104", "run-103", "run-102", "run-101"), busyProj.runningVisible.take(5).map { it.id })
    }

    @Test
    fun pinToggleViaDirectoryProjectionImmediatelyUpdatesPinnedTabAndRollsBackCleanly() {
        val alpha = pocketItem("alpha", timestampMs = 500L, pinned = false)
        val beta = pocketItem("beta", timestampMs = 400L, status = "running", pinned = true, pinnedAt = "2026-11-28T11:00:00.000Z")
        val baseState = AgentPocketUiState(sessions = listOf(alpha, beta))

        val before = buildHomeSessionsTabsProjection(baseState.directoryProjection().sessions)
        assertEquals(listOf("beta"), before.pinnedVisible.map { it.id })
        assertEquals(listOf("alpha", "beta"), before.recentVisible.map { it.id })
        assertEquals(listOf("beta"), before.runningVisible.map { it.id })

        // Optimistic pin of alpha via ISS-156 pendingPins immediately surfaces alpha at top of Pinned tab
        val optimisticAlpha = pocketItem("alpha", timestampMs = 500L, pinned = true, pinnedAt = "2026-11-28T12:30:00.000Z")
        val pendingState = baseState.copy(pendingPins = mapOf("alpha" to optimisticAlpha))
        val duringPending = buildHomeSessionsTabsProjection(pendingState.directoryProjection().sessions)
        assertEquals(listOf("alpha", "beta"), duringPending.pinnedVisible.map { it.id })
        assertTrue(duringPending.pinnedVisible.first().pinPending)
        assertFalse("pin" in duringPending.pinnedVisible.first().capabilities)

        // Rollback clears pendingPins and restores Pinned tab cleanly
        val rolledBack = buildHomeSessionsTabsProjection(pendingState.copy(pendingPins = emptyMap()).directoryProjection().sessions)
        assertEquals(listOf("beta"), rolledBack.pinnedVisible.map { it.id })

        // Optimistic unpin of beta removes it from Pinned while keeping it in Recent & Running
        val unpinnedBeta = pocketItem("beta", timestampMs = 400L, status = "running", pinned = false, pinnedAt = null)
        val afterUnpin = buildHomeSessionsTabsProjection(
            baseState.copy(pendingPins = mapOf("beta" to unpinnedBeta)).directoryProjection().sessions
        )
        assertTrue(afterUnpin.pinnedVisible.isEmpty())
        assertEquals(listOf("alpha", "beta"), afterUnpin.recentVisible.map { it.id })
        assertEquals(listOf("beta"), afterUnpin.runningVisible.map { it.id })
    }

    @Test
    fun continuousTabIndicatorInterpolatesSmoothlyAcrossVariableTabWidths() {
        val bounds = mapOf(
            0 to (0f to 68f),
            1 to (70f to 60f),
            2 to (132f to 94f)
        )
        val at0 = interpolateHomeTabIndicator(bounds, currentPage = 0, currentPageOffsetFraction = 0f)!!
        assertEquals(0f, at0.left, 0.01f)
        assertEquals(68f, at0.width, 0.01f)

        val halfway01 = interpolateHomeTabIndicator(bounds, currentPage = 0, currentPageOffsetFraction = 0.5f)!!
        assertEquals(35f, halfway01.left, 0.01f)
        assertEquals(64f, halfway01.width, 0.01f)

        val at1 = interpolateHomeTabIndicator(bounds, currentPage = 1, currentPageOffsetFraction = 0f)!!
        assertEquals(70f, at1.left, 0.01f)
        assertEquals(60f, at1.width, 0.01f)

        // Negative swipe fraction from page 1 toward page 0
        val backQuarter = interpolateHomeTabIndicator(bounds, currentPage = 1, currentPageOffsetFraction = -0.25f)!!
        assertEquals(52.5f, backQuarter.left, 0.01f)
        assertEquals(62f, backQuarter.width, 0.01f)

        // Swipe from page 1 toward page 2
        val half12 = interpolateHomeTabIndicator(bounds, currentPage = 1, currentPageOffsetFraction = 0.5f)!!
        assertEquals(101f, half12.left, 0.01f)
        assertEquals(77f, half12.width, 0.01f)

        // Overscroll clamping stays safely within [0, 2]
        val clampedHigh = interpolateHomeTabIndicator(bounds, currentPage = 2, currentPageOffsetFraction = 0.4f)!!
        assertEquals(132f, clampedHigh.left, 0.01f)
        assertEquals(94f, clampedHigh.width, 0.01f)

        val clampedLow = interpolateHomeTabIndicator(bounds, currentPage = 0, currentPageOffsetFraction = -0.4f)!!
        assertEquals(0f, clampedLow.left, 0.01f)
        assertEquals(68f, clampedLow.width, 0.01f)

        assertNull(interpolateHomeTabIndicator(emptyMap(), currentPage = 1, currentPageOffsetFraction = 0f))
    }

    @Test
    fun dualSkinTabBarColorsMeetWcagContrastAcrossAllFourThemesAndPaperJournal() {
        val palettes = listOf("mint", "sky", "cream")
        for (night in listOf(false, true)) {
            for (palette in palettes) {
                // Liquid Glass over CONTENT_CARD & worst-case AGSL backdrop samples
                val glassColors = resolveHomeSessionsTabBarColors(night = night, paper = false, palette = palette)
                val cardSpec = resolveGlassMaterialSpec(GlassMaterialTier.CONTENT_CARD, night = night, palette = palette)
                val backdrops = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()
                for (bg in backdrops) {
                    val cardSurface = compositeOver(cardSpec.surfaceCore, bg)
                    val trackSurface = compositeOver(glassColors.trackBg, cardSurface)
                    val pillSurface = compositeOver(glassColors.pillBg, trackSurface)
                    val allBtnSurface = compositeOver(glassColors.allButtonBg, cardSurface)

                    val selectedContrast = contrastRatio(glassColors.selectedInk, pillSurface)
                    val unselectedContrast = contrastRatio(glassColors.unselectedInk, trackSurface)
                    val liveOnPillContrast = contrastRatio(glassColors.liveCountInk, pillSurface)
                    val liveOnTrackContrast = contrastRatio(glassColors.liveCountInk, trackSurface)
                    val allBtnContrast = contrastRatio(glassColors.allButtonInk, allBtnSurface)

                    assertTrue("Glass $palette night=$night selected ink ($selectedContrast) >= 7.0", selectedContrast >= 7.0)
                    assertTrue("Glass $palette night=$night unselected ink ($unselectedContrast) >= 4.5", unselectedContrast >= 4.5)
                    assertTrue("Glass $palette night=$night live count on pill ($liveOnPillContrast) >= 4.5", liveOnPillContrast >= 4.5)
                    assertTrue("Glass $palette night=$night live count on track ($liveOnTrackContrast) >= 4.5", liveOnTrackContrast >= 4.5)
                    assertTrue("Glass $palette night=$night all button ($allBtnContrast) >= 7.0", allBtnContrast >= 7.0)
                }

                // Paper Journal over pure cotton card stock
                val paperColors = resolveHomeSessionsTabBarColors(night = night, paper = true, palette = palette)
                val cardBg = JournalPaper.card(night)
                val activeWash = compositeOver(paperColors.pillBg, cardBg)
                assertTrue("Paper $palette night=$night selected ink >= 7.0", contrastRatio(paperColors.selectedInk, activeWash) >= 7.0)
                assertTrue("Paper $palette night=$night unselected ink >= 4.5", contrastRatio(paperColors.unselectedInk, cardBg) >= 4.5)
                assertTrue("Paper $palette night=$night live count >= 4.5", contrastRatio(paperColors.liveCountInk, activeWash) >= 4.5)
                assertTrue("Paper $palette night=$night all button >= 4.5", contrastRatio(paperColors.allButtonInk, cardBg) >= 4.5)
            }
        }
    }

    @Test
    fun fixedBodyHeightLocksFiveRowFootprintAcrossFontScalesAndPreventsPageCountJump() {
        val scales = listOf(0.85f, 1.0f, 1.15f, 1.30f, 1.50f, 2.0f)
        for (paper in listOf(false, true)) {
            var prev = 0f
            for (scale in scales) {
                val fixed = resolveHomeSessionsFixedBodyHeightDp(fontScale = scale, paper = paper)
                assertTrue("Fixed height (paper=$paper, scale=$scale) must grow monotonically ($fixed > $prev)", fixed > prev)
                prev = fixed

                val exactContent = if (paper) {
                    val row = HomeSessionsFixedHeightSpec.PAPER_VERTICAL_PADDING_DP +
                        HomeSessionsFixedHeightSpec.PAPER_ROW_GAP_DP +
                        (HomeSessionsFixedHeightSpec.PAPER_TITLE_LINE_HEIGHT_SP + HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP) * scale
                    row * HOME_SESSIONS_PAGE_LIMIT + HomeSessionsFixedHeightSpec.PAPER_DIVIDER_THICKNESS_DP * (HOME_SESSIONS_PAGE_LIMIT - 1)
                } else {
                    val row = HomeSessionsFixedHeightSpec.GLASS_VERTICAL_PADDING_DP +
                        HomeSessionsFixedHeightSpec.GLASS_ROW_GAP_DP +
                        (HomeSessionsFixedHeightSpec.GLASS_TITLE_LINE_HEIGHT_SP + HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP) * scale
                    row * HOME_SESSIONS_PAGE_LIMIT + HomeSessionsFixedHeightSpec.GLASS_DIVIDER_THICKNESS_DP * (HOME_SESSIONS_PAGE_LIMIT - 1)
                }
                assertTrue(
                    "Fixed 5-row height ($fixed dp) must strictly accommodate 5 full rows + dividers ($exactContent dp) without clipping (paper=$paper, scale=$scale)",
                    fixed >= exactContent + 10f
                )
            }

            // Regardless of tab item counts (0 running, 1 pinned, 5 recent), all 3 pager pages share the exact same fixed height (0px jump)
            val mixedProj = buildHomeSessionsTabsProjection(
                listOf(
                    session("s1", timestampMs = 5_000L, pinned = true, pinnedAt = "2026-11-28T15:00:00.000Z"),
                    session("s2", timestampMs = 4_000L),
                    session("s3", timestampMs = 3_000L),
                    session("s4", timestampMs = 2_000L),
                    session("s5", timestampMs = 1_000L)
                )
            )
            assertEquals(1, mixedProj.visibleFor(HomeSessionsTab.PINNED).size)
            assertEquals(5, mixedProj.visibleFor(HomeSessionsTab.RECENT).size)
            assertEquals(0, mixedProj.visibleFor(HomeSessionsTab.RUNNING).size)
            val hPinned = resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper)
            val hRecent = resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper)
            val hRunning = resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper)
            assertEquals(hPinned, hRecent, 0f)
            assertEquals(hRecent, hRunning, 0f)

            // Non-finite fontScale degrades safely to 1.0f baseline
            assertEquals(
                resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper),
                resolveHomeSessionsFixedBodyHeightDp(fontScale = Float.NaN, paper = paper),
                0.001f
            )
        }
    }

    @Test
    fun paperJournalHomeTabsKeepZeroGlassProbeHitsAndSourceContractsHold() {
        val prev = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    resolveHomeSessionsTabBarColors(night = night, paper = true, palette = palette)
                    resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = true)
                    Modifier.journalCard(night = night, cornerRadius = 5.dp)
                        .journalStamp(night = night, tint = JournalPaper.stamp(palette, night), selected = true)
                }
            }
            buildHomeSessionsTabsProjection(
                listOf(
                    session("p1", pinned = true, pinnedAt = "2026-11-28T10:00:00.000Z"),
                    session("r1", status = "running", timestampMs = 2_000L)
                )
            )
            assertTrue("Paper Journal Home tabs must trigger 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val workbenchSrc = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        assertFalse("Home must no longer render standalone RunningSpotlight card", workbenchSrc.contains("RunningSpotlight("))
        assertFalse("Liquid Glass Home must remove redundant top UnassignedEntry banner", workbenchSrc.contains("UnassignedEntry("))
        assertTrue("Home must host unified HomeRecentSessionsCard with rememberSaveable tab state", workbenchSrc.contains("homeSessionsTab"))

        val glassCardSrc = readCode("feature/workbench/directory/HomeRecentSessionsCard.kt")
        assertTrue("Liquid Glass Home card must reuse GlassMaterialTier.CONTENT_CARD", glassCardSrc.contains("GlassMaterialTier.CONTENT_CARD"))
        assertTrue("Liquid Glass Home card must use unified CyclicSwipeTabs", glassCardSrc.contains("CyclicSwipeTabs("))
        assertFalse("Liquid Glass Home card must lock fixed height without animateContentSize jump", glassCardSrc.contains("animateContentSize"))
        assertTrue("Liquid Glass Home card must bind resolveHomeSessionsFixedBodyHeightDp", glassCardSrc.contains("resolveHomeSessionsFixedBodyHeightDp("))
        assertTrue("Liquid Glass Home card must reuse SessionPinRow for all tabs", glassCardSrc.contains("SessionPinRow("))

        val journalScreenSrc = readCode("feature/journal/JournalDirectoryScreen.kt")
        assertFalse("Paper Journal Home must no longer render standalone JournalRunningMemo card", journalScreenSrc.contains("JournalRunningMemo("))
        assertFalse("Paper Journal Home must remove redundant top UnassignedEntry banner", journalScreenSrc.contains("UnassignedEntry("))
        assertTrue("Paper Journal Home must mount JournalHomeSessionsCard", journalScreenSrc.contains("JournalHomeSessionsCard("))

        val journalCardSrc = readCode("feature/journal/directory/JournalDirectorySessions.kt")
        assertTrue("Paper Journal Home card must use unified CyclicSwipeTabs", journalCardSrc.contains("CyclicSwipeTabs("))
        assertFalse("Paper Journal Home card must lock fixed height without animateContentSize jump", journalCardSrc.contains("animateContentSize"))
        assertTrue("Paper Journal Home card must bind resolveHomeSessionsFixedBodyHeightDp", journalCardSrc.contains("resolveHomeSessionsFixedBodyHeightDp("))
        assertTrue("Paper Journal Home card must reuse SessionPinRow", journalCardSrc.contains("SessionPinRow("))
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("Paper Journal Home card must stay 100% free of glass calls", glassCall.containsMatchIn(journalCardSrc))
        val cyclicSrc = readCode("core/designsystem/CyclicSwipeTabs.kt")
        assertTrue("Shared CyclicSwipeTabs must back paging with HorizontalPager", cyclicSrc.contains("HorizontalPager("))

        // Project pages in both skins MUST strictly preserve the UnassignedEntry ("日常闲聊 / 未归类") entry
        val glassProjectSrc = readCode("feature/bubble/LiquidBubbleScreen.kt")
        assertTrue("Liquid Glass Project page must strictly preserve UnassignedEntry", glassProjectSrc.contains("UnassignedEntry("))
        val paperProjectSrc = readCode("feature/journal/JournalProjectHomeScreen.kt")
        assertTrue("Paper Journal Project page must strictly preserve UnassignedEntry", paperProjectSrc.contains("UnassignedEntry("))
    }
}
