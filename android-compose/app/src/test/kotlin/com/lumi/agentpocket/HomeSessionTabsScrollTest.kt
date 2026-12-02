package com.lumi.agentpocket

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ISS-220 regression suite:
 * 1. Unified 3-tab (`置顶` / `最近` / `运行中`) scrollable viewport & fast-scroller parity.
 * 2. Strict vertical nested-scroll and post-fling consumption inside the 3-tab card so
 *    scrolling inside any tab never moves the outer Home LazyColumn or triggers PullToRefresh,
 *    while preserving horizontal tab swipe deltas/velocities.
 * 3. Dual-skin (Liquid Glass & Paper Journal) wiring and Paper isolation redlines.
 */
class HomeSessionTabsScrollTest {

    private val commentsRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    private val glassCallRegex = Regex("""\b(liquidGlass\w*|glassInlay|drawBackdrop|GlassProbe\.hit)\s*\(""")
    private val emojiRegex = Regex("""[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF]""")

    private fun readMainSource(relativePath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relativePath")
        assertTrue("Expected source file at ${file.path}", file.exists())
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String = src.replace(commentsRegex, "")

    private fun session(
        id: String,
        timestampMs: Long,
        status: String = "idle",
        pinned: Boolean = false,
        pinnedAt: String? = null,
        turnStartedAt: String = ""
    ) = SessionProjection(
        id = id,
        agent = "codex",
        displayTitle = "Session $id",
        preview = "Preview $id",
        status = status,
        updatedAt = "2026-11-30T10:00:00.000Z",
        accountRef = "codex:default",
        runHeadline = "",
        turnStartedAt = turnStartedAt,
        sessionKind = "chat",
        modelId = "gpt-5",
        timestampMs = timestampMs,
        writable = true,
        capabilities = setOf("read", "send", "pin", "archive"),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "proj-1",
        projectName = "AgentPocket",
        pinPending = false,
        pinned = pinned,
        pinnedAt = pinnedAt,
        pinSource = if (pinned) "mobile" else "none"
    )

    @Test
    fun nestedScrollConnectionPreservesInnerPreScrollAndConsumesAllResidualVerticalScroll() {
        val connection = HomeSessionTabsNestedScrollConnection()

        // onPreScroll must never steal vertical or horizontal deltas before inner list / pager runs
        assertEquals(
            Offset.Zero,
            connection.onPreScroll(Offset(18f, -42f), NestedScrollSource.UserInput)
        )
        assertEquals(
            Offset.Zero,
            connection.onPreScroll(Offset(-12f, 64f), NestedScrollSource.SideEffect)
        )

        // onPostScroll consumes 100% of residual vertical available.y (both top and bottom overscroll,
        // or when <= 5 items fit inside viewport) while leaving horizontal available.x untouched
        val downOverscroll = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(x = 24f, y = 78.5f),
            source = NestedScrollSource.UserInput
        )
        assertEquals(0f, downOverscroll.x, 0.0001f)
        assertEquals(78.5f, downOverscroll.y, 0.0001f)

        val upOverscroll = connection.onPostScroll(
            consumed = Offset(0f, -14f),
            available = Offset(x = -30f, y = -52.25f),
            source = NestedScrollSource.UserInput
        )
        assertEquals(0f, upOverscroll.x, 0.0001f)
        assertEquals(-52.25f, upOverscroll.y, 0.0001f)

        val sideEffectOverscroll = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(x = 10f, y = 33f),
            source = NestedScrollSource.SideEffect
        )
        assertEquals(0f, sideEffectOverscroll.x, 0.0001f)
        assertEquals(33f, sideEffectOverscroll.y, 0.0001f)

        // Non-finite vertical deltas degrade safely to 0f
        val nanOverscroll = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(x = 5f, y = Float.NaN),
            source = NestedScrollSource.UserInput
        )
        assertEquals(Offset.Zero, nanOverscroll)
    }

    @Test
    fun nestedScrollConnectionPreservesInnerPreFlingAndConsumesAllResidualVerticalFling() = runBlocking {
        val connection = HomeSessionTabsNestedScrollConnection()

        // onPreFling leaves full momentum for inner LazyColumn
        assertEquals(
            Velocity.Zero,
            connection.onPreFling(Velocity(x = 640f, y = -1800f))
        )

        // onPostFling absorbs all remaining vertical velocity in both directions without touching horizontal x
        val residualDown = connection.onPostFling(
            consumed = Velocity.Zero,
            available = Velocity(x = 420f, y = 1450f)
        )
        assertEquals(0f, residualDown.x, 0.0001f)
        assertEquals(1450f, residualDown.y, 0.0001f)

        val residualUp = connection.onPostFling(
            consumed = Velocity(0f, -600f),
            available = Velocity(x = -380f, y = -920f)
        )
        assertEquals(0f, residualUp.x, 0.0001f)
        assertEquals(-920f, residualUp.y, 0.0001f)

        val infiniteGuard = connection.onPostFling(
            consumed = Velocity.Zero,
            available = Velocity(x = 120f, y = Float.POSITIVE_INFINITY)
        )
        assertEquals(Velocity.Zero, infiniteGuard)
    }

    @Test
    fun allThreeTabsShareIdenticalScrollableListProjectionViewportHeightAndFastScrollerRules() {
        val sessions = (1..15).map { idx ->
            session(
                id = "s$idx",
                timestampMs = (100 - idx).toLong(),
                status = if (idx <= 10) "running" else "idle",
                pinned = idx <= 8,
                pinnedAt = if (idx <= 8) "2026-11-30T10:%02d:00.000Z".format(60 - idx) else null,
                turnStartedAt = if (idx <= 10) "2026-11-30T09:%02d:00.000Z".format(60 - idx) else ""
            )
        }
        val projection = buildHomeSessionsTabsProjection(sessions)

        // None of the three tabs truncates at 5 when more items exist; all scroll inside the fixed 5-row viewport
        assertEquals(8, projection.visibleFor(HomeSessionsTab.PINNED).size)
        assertEquals(15, projection.visibleFor(HomeSessionsTab.RECENT).size)
        assertEquals(10, projection.visibleFor(HomeSessionsTab.RUNNING).size)

        for (tab in HomeSessionsTab.entries) {
            val visible = projection.visibleFor(tab)
            assertEquals(
                "Tab ${tab.label} visible list must match total count for internal scrolling",
                projection.countFor(tab),
                visible.size
            )
            assertTrue(
                "Tab ${tab.label} with ${visible.size} overflowing rows must enable fast scroller uniformly",
                FastScrollMath.shouldShow(visible.size, overflows = true)
            )
        }

        // All 3 tabs lock to the exact same fixed 5-row viewport height in both skins
        for (paper in listOf(false, true)) {
            val fixedHeight = resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper)
            assertTrue("Fixed viewport height must be positive", fixedHeight > 200f)
            assertEquals(
                fixedHeight,
                resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = paper, rowCount = HOME_SESSIONS_PAGE_LIMIT),
                0f
            )
        }
    }

    @Test
    fun nestedScrollIsolationThresholdUsesSingleVisibleRowLimitParameter() {
        // Default parameter HOME_SESSIONS_PAGE_LIMIT = 5: 0..5 pass through, 6+ isolate vertically
        assertEquals(5, HOME_SESSIONS_PAGE_LIMIT)
        for (count in 0..HOME_SESSIONS_PAGE_LIMIT) {
            assertFalse(
                "Count $count <= $HOME_SESSIONS_PAGE_LIMIT fits in viewport and must pass scroll through",
                shouldIsolateHomeSessionsVerticalScroll(count)
            )
        }
        assertTrue(shouldIsolateHomeSessionsVerticalScroll(HOME_SESSIONS_PAGE_LIMIT + 1))
        assertTrue(shouldIsolateHomeSessionsVerticalScroll(60))

        // Changing the single visibleRowLimit parameter dynamically shifts the threshold
        assertFalse(shouldIsolateHomeSessionsVerticalScroll(itemCount = 3, visibleRowLimit = 3))
        assertTrue(shouldIsolateHomeSessionsVerticalScroll(itemCount = 4, visibleRowLimit = 3))
        assertFalse(shouldIsolateHomeSessionsVerticalScroll(itemCount = 7, visibleRowLimit = 7))
        assertTrue(shouldIsolateHomeSessionsVerticalScroll(itemCount = 8, visibleRowLimit = 7))
        // Non-positive row limits clamp safely to 1
        assertFalse(shouldIsolateHomeSessionsVerticalScroll(itemCount = 1, visibleRowLimit = 0))
        assertTrue(shouldIsolateHomeSessionsVerticalScroll(itemCount = 2, visibleRowLimit = 0))
    }

    @Test
    fun nestedScrollConnectionPassesVerticalThroughWhenDisabledAndTogglesDynamically() = runBlocking {
        var trap = false
        val connection = HomeSessionTabsNestedScrollConnection { trap }

        // When disabled (itemCount <= visibleRowLimit), all vertical & horizontal scroll/fling passes straight through
        assertEquals(
            Offset.Zero,
            connection.onPreScroll(Offset(14f, -36f), NestedScrollSource.UserInput)
        )
        assertEquals(
            Offset.Zero,
            connection.onPostScroll(
                consumed = Offset.Zero,
                available = Offset(x = 18f, y = 92.5f),
                source = NestedScrollSource.UserInput
            )
        )
        assertEquals(
            Offset.Zero,
            connection.onPostScroll(
                consumed = Offset.Zero,
                available = Offset(x = -12f, y = -64f),
                source = NestedScrollSource.SideEffect
            )
        )
        assertEquals(
            Velocity.Zero,
            connection.onPostFling(
                consumed = Velocity.Zero,
                available = Velocity(x = 320f, y = 1280f)
            )
        )

        // Switching to a tab with > visibleRowLimit immediately enables vertical trapping on the same connection
        trap = true
        val trappedScroll = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(x = 22f, y = 55f),
            source = NestedScrollSource.UserInput
        )
        assertEquals(0f, trappedScroll.x, 0.0001f)
        assertEquals(55f, trappedScroll.y, 0.0001f)
        val trappedFling = connection.onPostFling(
            consumed = Velocity.Zero,
            available = Velocity(x = -210f, y = -840f)
        )
        assertEquals(0f, trappedFling.x, 0.0001f)
        assertEquals(-840f, trappedFling.y, 0.0001f)
    }

    @Test
    fun dualSkinHomeCardsWireNestedScrollBarrierAndKeepPaperIsolationAndAnchorsIntact() {
        val listSrc = stripComments(readMainSource("feature/workbench/directory/HomeSessionList.kt"))
        assertTrue(
            "HomeSessionList must gate internal scrolling & nestedScroll via shouldIsolateHomeSessionsVerticalScroll",
            listSrc.contains("shouldIsolateHomeSessionsVerticalScroll(") &&
                listSrc.contains("rememberHomeSessionTabsNestedScrollConnection(") &&
                listSrc.contains("userScrollEnabled = internalScrollEnabled") &&
                listSrc.contains(".nestedScroll(")
        )
        assertFalse(
            "HomeSessionList must treat all 3 tabs identically without excluding RECENT from fast scroller",
            listSrc.contains("tab != HomeSessionsTab.RECENT")
        )
        assertFalse("HomeSessionList must never use surfaceVariant", listSrc.contains("surfaceVariant"))
        assertFalse("HomeSessionList must never contain emoji", emojiRegex.containsMatchIn(listSrc))

        val glassCardRaw = readMainSource("feature/workbench/directory/HomeRecentSessionsCard.kt")
        val glassCardSrc = stripComments(glassCardRaw)
        assertTrue(
            "Liquid Glass card must wire visibleRowLimit and conditional nestedScroll to CyclicSwipeTabs",
            glassCardSrc.contains("visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT") &&
                glassCardSrc.contains("shouldIsolateHomeSessionsVerticalScroll(") &&
                glassCardSrc.contains("rememberHomeSessionTabsNestedScrollConnection(") &&
                glassCardSrc.contains(".nestedScroll(")
        )
        assertFalse(
            "Liquid Glass empty state (0 <= limit) must not trap vertical page scroll",
            glassCardSrc.contains("homeSessionTabsEmptyScrollGuard(")
        )
        assertTrue("Liquid Glass card must render all 3 tabs via HomeSessionList", glassCardSrc.contains("HomeSessionList("))
        assertFalse("Liquid Glass card must never use surfaceVariant", glassCardSrc.contains("surfaceVariant"))

        val paperCardRaw = readMainSource("feature/journal/directory/JournalDirectorySessions.kt")
        val paperCardSrc = stripComments(paperCardRaw)
        assertTrue(
            "Paper Journal card must wire visibleRowLimit and conditional nestedScroll to CyclicSwipeTabs",
            paperCardSrc.contains("visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT") &&
                paperCardSrc.contains("shouldIsolateHomeSessionsVerticalScroll(") &&
                paperCardSrc.contains("rememberHomeSessionTabsNestedScrollConnection(") &&
                paperCardSrc.contains(".nestedScroll(")
        )
        assertFalse(
            "Paper Journal empty state (0 <= limit) must not trap vertical page scroll",
            paperCardSrc.contains("homeSessionTabsEmptyScrollGuard(")
        )
        assertTrue("Paper Journal card must render all 3 tabs via HomeSessionList", paperCardSrc.contains("HomeSessionList("))
        assertFalse("Paper Journal card must stay 100% free of LiquidGlass / GlassProbe", glassCallRegex.containsMatchIn(paperCardSrc))
        assertFalse("Paper Journal card must never use surfaceVariant", paperCardSrc.contains("surfaceVariant"))
        assertFalse("Paper Journal card must never contain emoji", emojiRegex.containsMatchIn(paperCardSrc))
        assertFalse("Paper Journal card must stay 0 skin-boolean references", paperCardRaw.contains("LocalPaperJournal.current"))

        // Runtime GlassProbe trace over Paper-path projection & nested scroll barrier must remain 0 hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val conn = HomeSessionTabsNestedScrollConnection()
            conn.onPostScroll(Offset.Zero, Offset(0f, 48f), NestedScrollSource.UserInput)
            runBlocking { conn.onPostFling(Velocity.Zero, Velocity(0f, 900f)) }
            buildHomeSessionsTabsProjection(listOf(session("s1", 100L, status = "running", pinned = true)))
            resolveHomeSessionsFixedBodyHeightDp(fontScale = 1.0f, paper = true)
            shouldIsolateHomeSessionsVerticalScroll(itemCount = 4)
            assertTrue("Paper scroll isolation path must incur 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        // Preserve vc206 BrandStarburst & HomeUiLayout mount proofs in both Home screens
        val glassHome = stripComments(readMainSource("feature/workbench/PlatformWorkbenchScreen.kt"))
        val paperHome = stripComments(readMainSource("feature/journal/JournalDirectoryScreen.kt"))
        for ((name, src) in listOf("Glass Home" to glassHome, "Paper Home" to paperHome)) {
            assertTrue("$name must preserve BrandStarburstLoader", src.contains("BrandStarburstLoader("))
            assertTrue("$name must preserve BrandStarburstEmptyState", src.contains("BrandStarburstEmptyState("))
            assertTrue("$name must preserve HomeUiLayoutMountProof", src.contains("HomeUiLayoutMountProof("))
            assertTrue("$name must preserve HomeUiLayoutViewportAnchor", src.contains("HomeUiLayoutViewportAnchor("))
        }
    }

    @Test
    fun homeFastScrollerAvoidsDeadSpaceInsetAndPreventsPreviewBubbleClipping() {
        val listSrc = stripComments(readMainSource("feature/workbench/directory/HomeSessionList.kt"))
        assertFalse(
            "HomeSessionList must NOT apply WindowInsets.systemGestures inside the card (causes ~76dp right dead space)",
            listSrc.contains("systemGestures")
        )
        assertFalse(
            "HomeSessionList must NOT pad LazyColumn by full FastScrollHitWidth (use compact 10.dp end clearance)",
            listSrc.contains("FastScrollHitWidth")
        )
        assertTrue(
            "HomeSessionList must apply compact 10.dp end padding when rail is visible",
            listSrc.contains("padding(end = if (showRail) 10.dp else 0.dp)")
        )
        assertTrue(
            "HomeSessionList must mount ListFastScroller with full-width Modifier.fillMaxSize() so preview bubble is never clipped",
            listSrc.contains("modifier = Modifier.fillMaxSize()")
        )
        assertFalse(
            "HomeSessionList must NOT constrain ListFastScroller to narrow align(Alignment.CenterEnd).fillMaxHeight()",
            listSrc.contains("align(Alignment.CenterEnd)")
        )

        assertEquals(26f, FastScrollHitWidth.value, 0.001f)

        val scrollerSrc = stripComments(readMainSource("feature/workbench/ListFastScroller.kt"))
        assertTrue(
            "ListFastScroller preview bubble must sit tightly left of the 26dp rail (-30.dp)",
            scrollerSrc.contains("-30.dp.toPx()")
        )

        // All other ListFastScroller hosts must also pass full-width fillMaxSize() to prevent bubble clipping
        for (relPath in listOf(
            "feature/workbench/OutlineContents.kt",
            "feature/workbench/telemetry/SessionRoundUsageTab.kt",
            "feature/workbench/telemetry/SessionTelemetryCallsTab.kt"
        )) {
            val hostSrc = stripComments(readMainSource(relPath))
            val startIdx = hostSrc.indexOf("ListFastScroller(")
            assertTrue("$relPath must invoke ListFastScroller", startIdx >= 0)
            var depth = 0
            var endIdx = hostSrc.length
            for (i in (startIdx + "ListFastScroller".length) until hostSrc.length) {
                when (hostSrc[i]) {
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) {
                            endIdx = i + 1
                            break
                        }
                    }
                }
            }
            val callExpr = hostSrc.substring(startIdx, endIdx)
            assertTrue(
                "$relPath must pass fillMaxSize() to ListFastScroller so preview bubble stays unclipped",
                callExpr.contains("fillMaxSize()")
            )
            assertFalse(
                "$relPath must NOT constrain ListFastScroller to narrow align(Alignment.CenterEnd)",
                callExpr.contains("align(Alignment.CenterEnd)")
            )
        }
    }
}
