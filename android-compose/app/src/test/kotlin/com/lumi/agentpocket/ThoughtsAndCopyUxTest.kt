package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThoughtsAndCopyUxTest {

    @Test
    fun `expand in reverseLayout returns positive scrollBy delta to keep top header anchored`() {
        val delta = ReverseStreamExpandCompensation.computeScrollDeltaPx(
            previousHeightPx = 120,
            newHeightPx = 380,
            isCompensating = true,
            expectedExpanding = true
        )
        assertEquals(260f, delta, 0.001f)
    }

    @Test
    fun `collapse in reverseLayout returns negative scrollBy delta to keep top header anchored`() {
        val delta = ReverseStreamExpandCompensation.computeScrollDeltaPx(
            previousHeightPx = 380,
            newHeightPx = 120,
            isCompensating = true,
            expectedExpanding = false
        )
        assertEquals(-260f, delta, 0.001f)
    }

    @Test
    fun `compensation ignores unarmed changes, invalid heights, zero delta, and opposite direction reflows`() {
        // Unarmed (e.g. initial mount, streaming growth)
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(120, 320, isCompensating = false, expectedExpanding = true),
            0.001f
        )
        // Initial unmeasured height
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(0, 120, isCompensating = true, expectedExpanding = true),
            0.001f
        )
        // Disposed / collapsed-to-zero outer container
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(120, 0, isCompensating = true, expectedExpanding = false),
            0.001f
        )
        // Zero delta
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(200, 200, isCompensating = true, expectedExpanding = true),
            0.001f
        )
        // Direction mismatch guards
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(300, 240, isCompensating = true, expectedExpanding = true),
            0.001f
        )
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeScrollDeltaPx(240, 300, isCompensating = true, expectedExpanding = false),
            0.001f
        )
    }

    @Test
    fun `height delta tracker round-trips multi-frame expand and collapse with zero net drift`() {
        val tracker = ReverseStreamExpandCompensation.HeightDeltaTracker()

        // Initial layout measurement while unarmed must never produce a scroll jump
        assertEquals(0f, tracker.onMeasuredHeight(108), 0.001f)
        assertEquals(108, tracker.lastHeightPx)

        // User taps expand: 4 animation frames grow card from 108px -> 468px
        tracker.beginTransition(expanding = true)
        var expandSum = 0f
        for (h in listOf(168, 260, 390, 468)) {
            expandSum += tracker.onMeasuredHeight(h)
        }
        assertEquals(360f, expandSum, 0.001f)
        tracker.endTransition()

        // Subsequent streaming/text reflow after settle must not trigger compensation
        assertEquals(0f, tracker.onMeasuredHeight(492), 0.001f)
        assertEquals(492, tracker.lastHeightPx)

        // User taps collapse: 3 animation frames shrink card from 492px -> 108px
        tracker.beginTransition(expanding = false)
        var collapseSum = 0f
        for (h in listOf(350, 200, 108)) {
            collapseSum += tracker.onMeasuredHeight(h)
        }
        assertEquals(-384f, collapseSum, 0.001f)
        tracker.endTransition()

        // Net delta across expand (360) + post-settle growth (24 ignored) + collapse (-384) matches full height return
        assertEquals(108, tracker.lastHeightPx)
    }

    @Test
    fun `height delta tracker handles mid-flight direction reversal cleanly`() {
        val tracker = ReverseStreamExpandCompensation.HeightDeltaTracker()
        tracker.onMeasuredHeight(100)

        // Expand partway: 100 -> 220
        tracker.beginTransition(expanding = true)
        val up1 = tracker.onMeasuredHeight(160)
        val up2 = tracker.onMeasuredHeight(220)
        assertEquals(120f, up1 + up2, 0.001f)

        // User immediately taps collapse mid-animation: 220 -> 100
        tracker.beginTransition(expanding = false)
        val down1 = tracker.onMeasuredHeight(150)
        val down2 = tracker.onMeasuredHeight(100)
        assertEquals(-120f, down1 + down2, 0.001f)
        assertEquals(0f, (up1 + up2) + (down1 + down2), 0.001f)

        tracker.reset()
        assertFalse(tracker.compensating)
        assertEquals(0, tracker.lastHeightPx)
    }

    @Test
    fun `bottom-pinned bubble that fits in safe viewport expands upward with zero scroll compensation`() {
        // Mirrors real screenshot: bottom user bubble near composer with ample safe headroom above
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1550f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val bottomBubble = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 980f,
            bottomPx = 1500f // 50px belowSpace <= 144px bottomSlop -> treated as bottom-flush
        )
        val ratio = ReverseStreamExpandCompensation.computeExpandCompensationRatio(
            totalGrowthPx = 560,
            cardBounds = bottomBubble,
            viewport = viewport,
            bottomSlopPx = 144f
        )
        assertEquals(0f, ratio, 0.0001f)
    }

    @Test
    fun `oversized bottom-pinned bubble splits growth so top stops at safeTop without clipping`() {
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1550f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val bottomBubble = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 1000f, // 700px upward headroom above safeTop
            bottomPx = 1500f
        )
        // Expanding by 1800px absorbs 700px upward and compensates 1100px downward
        val expandRatio = ReverseStreamExpandCompensation.computeExpandCompensationRatio(
            totalGrowthPx = 1800,
            cardBounds = bottomBubble,
            viewport = viewport,
            bottomSlopPx = 144f
        )
        assertEquals(1100f / 1800f, expandRatio, 0.0001f)

        // Immediately collapsing from the resulting state (top at safeTop=300, offset=1100) returns smoothly to offset 0
        val expandedViewport = viewport.copy(
            isPinnedAtBottom = false,
            firstVisibleItemScrollOffsetPx = 1100
        )
        val expandedBubble = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 300f,
            bottomPx = 2600f
        )
        val collapseRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 1800,
            cardBounds = expandedBubble,
            viewport = expandedViewport
        )
        assertEquals(1100f / 1800f, collapseRatio, 0.0001f)
    }

    @Test
    fun `upper card with space below or any history card expands 100 percent top-anchored`() {
        // Case 1: pinned at bottom, expanding a thoughts card on the upper message with ample space below
        val bottomViewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1550f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val upperCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 420f,
            bottomPx = 520f // 1030px space below > 400px growth
        )
        assertEquals(
            1f,
            ReverseStreamExpandCompensation.computeExpandCompensationRatio(
                totalGrowthPx = 400,
                cardBounds = upperCard,
                viewport = bottomViewport,
                bottomSlopPx = 144f
            ),
            0.0001f
        )

        // Case 2: scrolled up reading history -> always 100% top-anchored regardless of card position
        val historyViewport = bottomViewport.copy(
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 4,
            firstVisibleItemScrollOffsetPx = 220
        )
        val lowerHistoryCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 1100f,
            bottomPx = 1500f
        )
        assertEquals(
            1f,
            ReverseStreamExpandCompensation.computeExpandCompensationRatio(
                totalGrowthPx = 600,
                cardBounds = lowerHistoryCard,
                viewport = historyViewport,
                bottomSlopPx = 144f
            ),
            0.0001f
        )
    }

    @Test
    fun `collapsing an oversized card whose top scrolled off screen absorbs hidden top first`() {
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1550f,
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 2,
            firstVisibleItemScrollOffsetPx = 400
        )
        // Top of card is 1500px above safeTop (at -1200px); shrinking 1800px only needs 300px scroll back
        val scrolledPastCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -1200f,
            bottomPx = 800f
        )
        val collapseRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 1800,
            cardBounds = scrolledPastCard,
            viewport = viewport
        )
        assertEquals(300f / 1800f, collapseRatio, 0.0001f)
    }

    @Test
    fun `cumulative frame scroll delta has zero net drift across fractional ratios`() {
        val ratio = 1100f / 1800f
        var applied = 0
        for (step in listOf(120, 310, 640, 1020, 1450, 1800)) {
            val frameDelta = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
                cumulativeHeightDeltaPx = step,
                compensationRatio = ratio,
                appliedScrollPx = applied
            )
            applied += frameDelta
        }
        assertEquals(1100, applied)

        // Collapse round-trip with negative cumulative deltas
        var appliedBack = 0
        for (step in listOf(-250, -700, -1250, -1800)) {
            val frameDelta = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
                cumulativeHeightDeltaPx = step,
                compensationRatio = ratio,
                appliedScrollPx = appliedBack
            )
            appliedBack += frameDelta
        }
        assertEquals(-1100, appliedBack)
        assertEquals(0, applied + appliedBack)
    }

    @Test
    fun `jump pill stays hidden on suppressed bottom expand but surfaces on hidden updates, index gt 0, or drag`() {
        // Bottom-most bubble expanded with scroll compensation -> suppressed so it does not cover text
        assertFalse(
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = false,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 640,
                suppressBottomOffsetOnly = true
            )
        )
        // New incoming/hidden message immediately overrides suppression
        assertTrue(
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = true,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 640,
                suppressBottomOffsetOnly = true
            )
        )
        // Scrolled past item 0 always shows pill
        assertTrue(
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = false,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffsetPx = 0,
                suppressBottomOffsetOnly = true
            )
        )
        // After user drag clears suppression, normal 160px threshold applies
        assertFalse(
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = false,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 160,
                suppressBottomOffsetOnly = false
            )
        )
        assertTrue(
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = false,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 161,
                suppressBottomOffsetOnly = false
            )
        )
    }

    @Test
    fun `parseThoughtBlocks separates prose paragraphs and fenced code blocks including streaming fences`() {
        assertTrue(parseThoughtBlocks("   \n  ").isEmpty())

        val input = """
            **第一步：理解意图**
            用户希望展开思维链时标题固定不动。

            ```kotlin
            val delta = newH - prevH
            listState.scrollBy(delta.toFloat())
            ```

            接着验证收起方向。
        """.trimIndent()
        val blocks = parseThoughtBlocks(input)
        assertEquals(3, blocks.size)
        assertEquals(
            ThoughtBlock.Prose("**第一步：理解意图**\n用户希望展开思维链时标题固定不动。"),
            blocks[0]
        )
        assertEquals(
            ThoughtBlock.Code("kotlin", "val delta = newH - prevH\nlistState.scrollBy(delta.toFloat())"),
            blocks[1]
        )
        assertEquals(ThoughtBlock.Prose("接着验证收起方向。"), blocks[2])

        // Unclosed code fence while streaming thoughts
        val streamingBlocks = parseThoughtBlocks("思考片段\n```python\nprint(1)")
        assertEquals(2, streamingBlocks.size)
        assertEquals(ThoughtBlock.Prose("思考片段"), streamingBlocks[0])
        assertEquals(ThoughtBlock.Code("python", "print(1)"), streamingBlocks[1])
    }

    @Test
    fun `ai studio user-facing copy avoids internal pipeline jargon`() {
        assertEquals("正在重新生成", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.RERUN))
        assertEquals("已删除该轮", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.DELETE))
        assertEquals("已更新内容", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.EDIT))

        assertEquals("重新生成失败：网络超时", AiStudioCopy.turnActionFailed(AiStudioTurnAction.RERUN, "网络超时"))
        assertEquals("删除失败：无权限", AiStudioCopy.turnActionFailed(AiStudioTurnAction.DELETE, "无权限"))
        assertEquals("更新内容失败：连接断开", AiStudioCopy.turnActionFailed(AiStudioTurnAction.EDIT, "连接断开"))

        assertEquals("设置已保存", AiStudioCopy.CONFIG_SAVED)
        assertEquals("电脑端网页暂未在线，稍后再试", AiStudioCopy.OFFLINE_NOT_WRITABLE)
        assertEquals("暂无法读取页面设置：服务不可用", AiStudioCopy.fetchConfigFailed("服务不可用"))
        assertEquals("保存设置失败：超时", AiStudioCopy.saveConfigFailed("超时"))

        val allCopy = listOf(
            AiStudioCopy.OFFLINE_NOT_WRITABLE,
            AiStudioCopy.CONFIG_UNCHANGED,
            AiStudioCopy.CONFIG_SAVED,
            AiStudioCopy.INVALID_TURN,
            AiStudioCopy.EMPTY_EDIT_CONTENT,
            AiStudioCopy.fetchConfigFailed("err"),
            AiStudioCopy.saveConfigFailed("err"),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.RERUN),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.DELETE),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.EDIT),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.RERUN, "err"),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.DELETE, "err"),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.EDIT, "err")
        )
        val forbiddenTerms = listOf("下发", "桥接", "同步到 AI Studio", "标签页")
        for (copy in allCopy) {
            for (term in forbiddenTerms) {
                assertFalse("Copy '$copy' should not expose internal term '$term'", copy.contains(term))
            }
        }
    }

    @Test
    fun `bottom collapse micro-pill shows only on meaningfully long thoughts`() {
        val density = 3f
        // Short thoughts stay clean with zero redundant bottom pill
        assertFalse(shouldShowThoughtsBottomCollapse(charCount = 0, lineCount = 0, expandedHeightPx = 0, density = density))
        assertFalse(shouldShowThoughtsBottomCollapse(charCount = 120, lineCount = 3, expandedHeightPx = 360, density = density))
        assertFalse(shouldShowThoughtsBottomCollapse(charCount = 259, lineCount = 9, expandedHeightPx = 840, density = density)) // exactly 280dp -> false

        // Trigger 1: char count >= 260
        assertTrue(shouldShowThoughtsBottomCollapse(charCount = 260, lineCount = 2, expandedHeightPx = 300, density = density))
        // Trigger 2: line count >= 10 (e.g. short bullet list)
        assertTrue(shouldShowThoughtsBottomCollapse(charCount = 140, lineCount = 10, expandedHeightPx = 450, density = density))
        // Trigger 3: measured expanded height > 280dp (e.g. tall code block with fewer chars)
        assertTrue(shouldShowThoughtsBottomCollapse(charCount = 180, lineCount = 5, expandedHeightPx = 841, density = density))
    }

    @Test
    fun `sticky thoughts overlay visibility enforces height, scrolled header, and zero dual-button overlap`() {
        val density = 3f
        val viewportTop = 260f
        val viewportBottom = 1900f
        val headerClearance = StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP * density // 84px
        val minCardHeight = StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP * density // 960px
        val bottomClearance = StickyThoughtsDefaults.BOTTOM_CLEARANCE_DP * density // 420px
        val bottomPillGuard = StickyThoughtsDefaults.BOTTOM_PILL_OVERLAP_GUARD_DP * density // 24px

        // Case 1: Top header still visible inside reading area -> hidden
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = 300f,
                cardBottomPx = 2400f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 2: Top header barely above reading top (within 28dp tolerance) -> still hidden
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = viewportTop - 40f,
                cardBottomPx = 2400f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 3: Card too short (<= 320dp) -> hidden even when scrolled past top
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = viewportTop - 120f,
                cardBottomPx = viewportTop - 120f + 900f, // 300dp < 320dp
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 4: Mid-read spanning viewport (top scrolled well above, bottom pill still off-screen below) -> visible!
        assertTrue(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -900f,
                cardBottomPx = 2300f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 5a: Bottom pill just entered the visible viewport (cardBottomPx <= viewportBottomPx + guard) -> hidden immediately!
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -1200f,
                cardBottomPx = viewportBottom + bottomPillGuard,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 5b: Screenshot regression — bottom pill visible mid-screen (~55% down) -> sticky top pill MUST be hidden!
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -1100f,
                cardBottomPx = 1150f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 5c: Card without a bottom collapse pill still uses top-zone clearance while reading tail
        assertTrue(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -1200f,
                cardBottomPx = viewportTop + bottomClearance + 20f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = false,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 6: Near bottom tail (<= 140dp below reading top) -> hidden even without bottom pill
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -1200f,
                cardBottomPx = viewportTop + bottomClearance,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = false,
                bottomPillGuardPx = bottomPillGuard
            )
        )

        // Case 7: Completely scrolled above viewport -> hidden
        assertFalse(
            evaluateStickyThoughtsOverlay(
                cardTopPx = -2400f,
                cardBottomPx = -200f,
                viewportTopPx = viewportTop,
                viewportBottomPx = viewportBottom,
                headerClearancePx = headerClearance,
                minCardHeightPx = minCardHeight,
                bottomClearancePx = bottomClearance,
                hasBottomCollapsePill = true,
                bottomPillGuardPx = bottomPillGuard
            )
        )
    }

    @Test
    fun `sticky thoughts selector picks the card currently spanning reading top and clears when bottom pill enters view`() {
        val density = 3f
        val viewportTop = 260f
        val viewportBottom = 1900f
        val headerClearance = StickyThoughtsDefaults.HEADER_HIDE_THRESHOLD_DP * density
        val minCardHeight = StickyThoughtsDefaults.MIN_CARD_HEIGHT_DP * density
        val bottomClearance = StickyThoughtsDefaults.BOTTOM_CLEARANCE_DP * density
        val bottomPillGuard = StickyThoughtsDefaults.BOTTOM_PILL_OVERLAP_GUARD_DP * density

        val olderAbove = StickyThoughtsCandidate(
            key = "thoughts:turn1",
            title = "✦ 模型思维链",
            countLabel = "920 字",
            streaming = false,
            cardTopPx = -2800f,
            cardBottomPx = -400f,
            hasBottomCollapsePill = true
        )
        val activeSpanning = StickyThoughtsCandidate(
            key = "thoughts:turn2",
            title = "✦ 模型思维链",
            countLabel = "1480 字",
            streaming = false,
            cardTopPx = -600f,
            cardBottomPx = 2250f, // bottom pill still off-screen below viewportBottom (1900px)
            hasBottomCollapsePill = true
        )
        val newerBelow = StickyThoughtsCandidate(
            key = "thoughts:turn3",
            title = "✦ 模型思维链",
            countLabel = "810 字",
            streaming = false,
            cardTopPx = 2600f,
            cardBottomPx = 4000f,
            hasBottomCollapsePill = true
        )

        val picked = selectActiveStickyThoughtsCandidate(
            candidates = listOf(olderAbove, activeSpanning, newerBelow),
            viewportTopPx = viewportTop,
            viewportBottomPx = viewportBottom,
            headerClearancePx = headerClearance,
            minCardHeightPx = minCardHeight,
            bottomClearancePx = bottomClearance,
            bottomPillGuardPx = bottomPillGuard
        )
        assertEquals("thoughts:turn2", picked?.key)

        // Once the user scrolls down so turn2's bottom pill enters the visible viewport (1850 <= 1900 + guard),
        // the sticky overlay MUST clear immediately so only the bottom micro-pill is shown!
        val bottomPillVisible = activeSpanning.copy(cardTopPx = -1000f, cardBottomPx = 1850f)
        val whenBottomVisible = selectActiveStickyThoughtsCandidate(
            candidates = listOf(olderAbove, bottomPillVisible, newerBelow),
            viewportTopPx = viewportTop,
            viewportBottomPx = viewportBottom,
            headerClearancePx = headerClearance,
            minCardHeightPx = minCardHeight,
            bottomClearancePx = bottomClearance,
            bottomPillGuardPx = bottomPillGuard
        )
        assertNull(whenBottomVisible)

        // After the active card collapses/unregisters, no sticky bar should remain
        val afterCollapse = selectActiveStickyThoughtsCandidate(
            candidates = listOf(olderAbove, newerBelow),
            viewportTopPx = viewportTop,
            viewportBottomPx = viewportBottom,
            headerClearancePx = headerClearance,
            minCardHeightPx = minCardHeight,
            bottomClearancePx = bottomClearance,
            bottomPillGuardPx = bottomPillGuard
        )
        assertNull(afterCollapse)
    }

    @Test
    fun `unified upward collapse keeps header pinned in view, lands scrolled-off entries at safeTop, and caps at stream bottom`() {
        val historyViewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1800f,
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 2,
            firstVisibleItemScrollOffsetPx = 600
        )

        // Case 1: Header visible inside viewport -> 100% upward collapse (ratio = 1f), top edge moves 0px, bottom rolls upward
        val inViewCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 420f,
            bottomPx = 1420f // H_exp = 1000, H_col = 120, shrink = 880
        )
        val inViewRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 880,
            cardBounds = inViewCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        assertEquals(1f, inViewRatio, 0.0001f)
        // Top stays fixed at 420px (0px shift); bottom rolls cleanly upward to 540px (exact expand round-trip)
        assertEquals(420f, inViewCard.topPx + (1f - inViewRatio) * 880f, 0.01f)
        assertEquals(540f, inViewCard.bottomPx - inViewRatio * 880f, 0.01f)

        // Case 2a: Header scrolled off top (mid-read sticky bar entry) -> lands collapsed header precisely at safeTopPx (300f)
        val stickyMidReadCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -1400f,
            bottomPx = 2900f // H_exp = 4300, H_col = 115, shrink = 4185
        )
        val stickyRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 4185,
            cardBounds = stickyMidReadCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        assertEquals(2485f / 4185f, stickyRatio, 0.0001f)
        assertEquals(300f, stickyMidReadCard.topPx + (1f - stickyRatio) * 4185f, 0.1f)
        assertEquals(415f, stickyMidReadCard.bottomPx - stickyRatio * 4185f, 0.1f)

        // Case 2b: Header far off top (bottom micro-pill entry) -> identical safeTopPx (300f) landing as sticky bar!
        val bottomPillCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -2600f,
            bottomPx = 1700f // Same H_exp = 4300, H_col = 115, shrink = 4185
        )
        val bottomPillRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 4185,
            cardBounds = bottomPillCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        // hiddenTop = 2900 <= 4185 => compensate = 1285 => top lands at 300f, bottom at 415f
        assertEquals(1285f / 4185f, bottomPillRatio, 0.0001f)
        assertEquals(300f, bottomPillCard.topPx + (1f - bottomPillRatio) * 4185f, 0.1f)
        assertEquals(415f, bottomPillCard.bottomPx - bottomPillRatio * 4185f, 0.1f)

        // Case 3: Extreme scroll past card tail (hiddenTop > shrinkF, bottom already above safeTop + header) -> 0f without pulling backward
        val scrolledAlmostPastCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -3950f,
            bottomPx = 350f // safeTop(300) + header(115) = 415 > 350 => hiddenTop = 4250 > shrink = 4185
        )
        val pastRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 4185,
            cardBounds = scrolledAlmostPastCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        assertEquals(0f, pastRatio, 0.0001f)

        // Case 4: Bottom-most turn (index == 0) with limited scrollOffset -> caps at firstVisibleItemScrollOffsetPx (zero overscroll!)
        val nearBottomViewport = historyViewport.copy(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 200
        )
        val cappedRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 880,
            cardBounds = inViewCard,
            viewport = nearBottomViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        assertEquals(200f / 880f, cappedRatio, 0.0001f)

        // Case 5: Pinned at absolute stream bottom (index == 0, offset == 0) -> 0f scroll compensation
        val pinnedBottomViewport = historyViewport.copy(
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        assertEquals(
            0f,
            ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
                totalShrinkPx = 880,
                cardBounds = inViewCard,
                viewport = pinnedBottomViewport,
                anchorMode = CollapseAnchorMode.KEEP_TOP
            ),
            0.0001f
        )

        // Case 6: Visual child placement offset stays strictly 0 (top-aligned content rolling upward)
        assertEquals(
            0,
            ReverseStreamExpandCompensation.computeCollapseContentOffsetYPx(
                naturalHeightPx = 1000,
                currentHeightPx = 400,
                anchorMode = CollapseAnchorMode.KEEP_TOP
            )
        )
        assertEquals(
            0,
            ReverseStreamExpandCompensation.computeCollapseContentOffsetYPx(
                naturalHeightPx = 1000,
                currentHeightPx = 1000,
                anchorMode = CollapseAnchorMode.KEEP_TOP
            )
        )
        assertEquals(
            0,
            ReverseStreamExpandCompensation.computeCollapseContentOffsetYPx(
                naturalHeightPx = 1000,
                currentHeightPx = 400,
                anchorMode = null
            )
        )
    }

    @Test
    fun `bottom-pinned thoughts card expand then immediate KEEP_TOP collapse returns to exact original coordinates`() {
        // Real scenario: latest AI turn pinned at bottom (idx=0, off=0) with collapsed thoughts card above a long reply
        val initialViewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1550f,
            isPinnedAtBottom = true,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0
        )
        val initialCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = 600f,
            bottomPx = 715f
        )
        val bodyHeightPx = 1200

        // Expand: aboveSpace = 300, belowSpace = 835, overflowBelow = 365 => upwardAbsorb = 300, compensate = 900
        val expandRatio = ReverseStreamExpandCompensation.computeExpandCompensationRatio(
            totalGrowthPx = bodyHeightPx,
            cardBounds = initialCard,
            viewport = initialViewport,
            bottomSlopPx = 144f
        )
        assertEquals(900f / 1200f, expandRatio, 0.0001f)
        val expandScrollPx = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
            cumulativeHeightDeltaPx = bodyHeightPx,
            compensationRatio = expandRatio,
            appliedScrollPx = 0
        )
        assertEquals(900, expandScrollPx)

        // Resulting state after expand: top at safeTop (300), bottom at 1615, scrollOffset = 900
        val expandedViewport = initialViewport.copy(
            isPinnedAtBottom = false,
            firstVisibleItemScrollOffsetPx = expandScrollPx
        )
        val expandedCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = initialCard.topPx - (bodyHeightPx - expandScrollPx),
            bottomPx = initialCard.bottomPx + expandScrollPx
        )
        assertEquals(300f, expandedCard.topPx, 0.01f)
        assertEquals(1615f, expandedCard.bottomPx, 0.01f)

        // Immediate collapse with unified KEEP_TOP: capped cleanly at scrollOffset = 900 -> 0px net drift!
        val collapseRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = bodyHeightPx,
            cardBounds = expandedCard,
            viewport = expandedViewport,
            anchorMode = CollapseAnchorMode.KEEP_TOP
        )
        assertEquals(900f / 1200f, collapseRatio, 0.0001f)
        val collapseScrollPx = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
            cumulativeHeightDeltaPx = -bodyHeightPx,
            compensationRatio = collapseRatio,
            appliedScrollPx = 0
        )
        assertEquals(-900, collapseScrollPx)
        assertEquals(0, expandScrollPx + collapseScrollPx)
        assertEquals(initialCard.topPx, expandedCard.topPx + bodyHeightPx + collapseScrollPx, 0.01f)
        assertEquals(initialCard.bottomPx, expandedCard.bottomPx + collapseScrollPx, 0.01f)
    }

    @Test
    fun `bottom-pill collapse keeps bottom edge and reply start anchored while sticky mid-read collapse lands cleanly at safeTop`() {
        val historyViewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1800f,
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 2,
            firstVisibleItemScrollOffsetPx = 540
        )

        // Scenario A: User finished reading long thoughts in history (top=-1300, bottom=1700) and taps Bottom Collapse Micro-Pill
        // Ratio MUST be 0f so reverseLayout holds bottom edge & reply line 1 pixel-stationary!
        val bottomReadCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -1300f,
            bottomPx = 1700f
        )
        val bottomCollapseRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = 2885,
            cardBounds = bottomReadCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.KEEP_BOTTOM
        )
        assertEquals(0f, bottomCollapseRatio, 0.0001f)

        // Scenario B: User is halfway through a 4300px thoughts card (top=-1400, bottom=2900 off-screen below)
        // and taps the Sticky Collapse Bar -> collapses smoothly to land header right at safeTop (300px) with reply below!
        val midReadCard = ReverseStreamExpandCompensation.CardBoundsInViewport(
            topPx = -1400f,
            bottomPx = 2900f
        )
        val totalShrink = 4185 // 4300 - 115 header
        val stickyCollapseRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = totalShrink,
            cardBounds = midReadCard,
            viewport = historyViewport,
            anchorMode = CollapseAnchorMode.STICKY_MID_READ
        )
        val expectedCompensate = 4185f - (300f - (-1400f)) // 2485px
        assertEquals(expectedCompensate / totalShrink.toFloat(), stickyCollapseRatio, 0.0001f)
        // Verify landing coordinates: T_final = T_0 + totalShrink - C == safeTopPx (300f)
        val landedTopPx = midReadCard.topPx + totalShrink - (totalShrink * stickyCollapseRatio)
        val landedBottomPx = midReadCard.bottomPx - (totalShrink * stickyCollapseRatio)
        assertEquals(300f, landedTopPx, 0.5f)
        assertEquals(415f, landedBottomPx, 0.5f)

        // Scenario C: Mid-read sticky collapse on bottom-most turn (index == 0) with short reply below (scrollOffset=420px)
        // Must cap compensation to scrollOffset so it lands smoothly at bottom-pin (offset 0) with zero overscroll
        val bottomTurnViewport = ReverseStreamExpandCompensation.ViewportMetrics(
            viewportHeightPx = 2200f,
            safeTopPx = 300f,
            safeBottomPx = 1800f,
            isPinnedAtBottom = false,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 420
        )
        val cappedStickyRatio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            totalShrinkPx = totalShrink,
            cardBounds = midReadCard,
            viewport = bottomTurnViewport,
            anchorMode = CollapseAnchorMode.STICKY_MID_READ
        )
        assertEquals(420f / totalShrink.toFloat(), cappedStickyRatio, 0.0001f)
    }
}
