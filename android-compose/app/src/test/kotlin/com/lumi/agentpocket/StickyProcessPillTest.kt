package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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

class StickyProcessPillTest {
    private val density = 3f
    private val beforePaddingPx = 300 // bottomContentPadding (reverseLayout start)
    private val afterPaddingPx = 260  // topContentPadding (reverseLayout end)
    private val viewportStartPx = -beforePaddingPx
    private val readableHeightPx = 1640 // containerHeight(2200) - 300 - 260
    private val viewportEndPx = readableHeightPx + afterPaddingPx // 1900

    private val topHideThresholdPx = StickyProcessDefaults.TOP_PILL_HIDE_THRESHOLD_DP * density // 84px
    private val minSpanHeightPx = StickyProcessDefaults.MIN_SPAN_HEIGHT_DP * density // 960px
    private val bottomToggleClearancePx = StickyProcessDefaults.BOTTOM_TOGGLE_CLEARANCE_DP * density // 108px
    private val bottomRemainingClearancePx = StickyProcessDefaults.BOTTOM_REMAINING_CLEARANCE_DP * density // 288px

    /** Builds a visible item using readable top-down Y coordinates (0 = below top bar, readableHeightPx = above composer). */
    private fun itemAtY(index: Int, topY: Int, height: Int): ReverseStreamVisibleItem {
        val bottomY = topY + height
        val offsetAxis = readableHeightPx - bottomY
        return ReverseStreamVisibleItem(index = index, offsetPx = offsetAxis, sizePx = height)
    }

    private fun resolve(
        spans: List<StickyProcessSpan>,
        visible: List<ReverseStreamVisibleItem>,
        customReadableHeightPx: Int = readableHeightPx
    ): ExpandedProcessTopBanner? = resolveActiveStickyProcessBanner(
        expandedSpans = spans,
        visibleItems = visible,
        viewportStartOffsetPx = viewportStartPx,
        viewportEndOffsetPx = customReadableHeightPx + afterPaddingPx,
        beforeContentPaddingPx = beforePaddingPx,
        afterContentPaddingPx = afterPaddingPx,
        topHideThresholdPx = topHideThresholdPx,
        minSpanHeightPx = minSpanHeightPx,
        bottomToggleClearancePx = bottomToggleClearancePx,
        bottomRemainingClearancePx = bottomRemainingClearancePx
    )

    private fun turnNode(id: String, role: String, text: String, phase: String? = null) =
        PocketModels.TurnNode().apply {
            this.id = id
            this.role = role
            this.fullText = text
            this.createdAt = ""
            this.status = "final"
            this.raw = JSONObject().apply { if (phase != null) put("phase", phase) }
        }

    @Test
    fun `unexpanded turns produce no spans and never trigger sticky process pill`() {
        val turns = listOf(
            turnNode("u1", "user", "主提问"),
            turnNode("p1", "assistant", "播报 1", "commentary"),
            turnNode("p2", "assistant", "播报 2", "commentary"),
            turnNode("p3", "assistant", "播报 3", "commentary"),
            turnNode("final1", "assistant", "终稿", "final_answer")
        )
        val projection = TurnStreamProjection(turns, tailActive = false)
        val collapsedReversed = projection.visibleTurns(emptySet()).asReversed()
        val spans = projection.expandedProcessSpans(collapsedReversed, emptySet())
        assertTrue(spans.isEmpty())

        val visible = listOf(
            itemAtY(index = 0, topY = 900, height = 740),
            itemAtY(index = 1, topY = 300, height = 560)
        )
        assertNull(resolve(spans, visible))
    }

    @Test
    fun `short expanded process with both ends on screen or compact viewport stays hidden`() {
        val span = StickyProcessSpan(
            banner = ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 2),
            finalReverseIndex = 0,
            bottomProcessReverseIndex = 1,
            topProcessReverseIndex = 2
        )
        // Both ExpandedProcessTopPill (index 2) and TurnProcessToggleBar (index 0) clearly visible
        val bothEndsVisible = listOf(
            itemAtY(index = 0, topY = 960, height = 680),
            itemAtY(index = 1, topY = 540, height = 380),
            itemAtY(index = 2, topY = 140, height = 360)
        )
        assertNull(resolve(listOf(span), bothEndsVisible))

        // Short single process bubble (280dp = 840px <= 320dp minSpanHeight) even inside a keyboard-shrunk 240dp viewport
        val compactReadablePx = 720 // 240dp
        val shortSingleSpan = StickyProcessSpan(
            banner = ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 1),
            finalReverseIndex = 0,
            bottomProcessReverseIndex = 1,
            topProcessReverseIndex = 1
        )
        val compactVisible = listOf(
            ReverseStreamVisibleItem(index = 0, offsetPx = compactReadablePx - (720 + 400), sizePx = 400), // finalTopY = 720
            ReverseStreamVisibleItem(index = 1, offsetPx = compactReadablePx - 700, sizePx = 800) // topY = -100 (< -84), span = 820 <= 960
        )
        assertNull(resolve(listOf(shortSingleSpan), compactVisible, customReadableHeightPx = compactReadablePx))
    }

    @Test
    fun `long expanded process mid-read hits exact mainId and count while both ends are off-screen or behind bars`() {
        val turns = listOf(
            turnNode("u1", "user", "长任务提问"),
            turnNode("p1", "assistant", "播报 1", "commentary"),
            turnNode("p2", "assistant", "播报 2", "commentary"),
            turnNode("p3", "assistant", "播报 3", "commentary"),
            turnNode("p4", "assistant", "播报 4", "commentary"),
            turnNode("p5", "assistant", "播报 5", "commentary"),
            turnNode("final1", "assistant", "最终答复", "final_answer"),
            turnNode("u2", "user", "后续提问"),
            turnNode("final2", "assistant", "后续答复", "final_answer")
        )
        val projection = TurnStreamProjection(turns, tailActive = false)
        val expanded = setOf("u1")
        val reversed = projection.visibleTurns(expanded).asReversed()
        val spans = projection.expandedProcessSpans(reversed, expanded)

        assertEquals(1, spans.size)
        val span = spans.single()
        assertEquals(ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 5), span.banner)
        assertEquals(2, span.finalReverseIndex)       // final1
        assertEquals(3, span.bottomProcessReverseIndex) // p5
        assertEquals(7, span.topProcessReverseIndex)    // p1

        // Case A: Mid-read deep inside p3 & p4 (p1 far above, final1 far below)
        val midVisible = listOf(
            itemAtY(index = 4, topY = 760, height = 980), // p4
            itemAtY(index = 5, topY = -200, height = 920) // p3
        )
        assertEquals(
            ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 5),
            resolve(spans, midVisible)
        )

        // Case B: Reading p5 while final1's top is still tucked behind bottomContentPadding (topY = 1660 > 1640 - 108)
        val bottomBehindComposer = listOf(
            itemAtY(index = 2, topY = 1660, height = 500), // final1 still below composer
            itemAtY(index = 3, topY = 780, height = 840),  // p5
            itemAtY(index = 4, topY = -120, height = 860)  // p4
        )
        assertEquals(span.banner, resolve(spans, bottomBehindComposer))

        // Case C: Reading p1 & p2 with p1's top pill scrolled well above top bar (topY = -140 < -84) and final1 still off-screen
        val topScrolledPastBar = listOf(
            itemAtY(index = 6, topY = 820, height = 920),  // p2
            itemAtY(index = 7, topY = -140, height = 920)  // p1 (ExpandedProcessTopPill hidden behind top bar)
        )
        assertEquals(span.banner, resolve(spans, topScrolledPastBar))
    }

    @Test
    fun `sticky process pill hides cleanly when top pill enters view, final toggle bar enters view, or reader leaves span`() {
        val span = StickyProcessSpan(
            banner = ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 5),
            finalReverseIndex = 2,
            bottomProcessReverseIndex = 3,
            topProcessReverseIndex = 7
        )
        val spans = listOf(span)

        // 1. Scrolled back to top so ExpandedProcessTopPill is comfortably visible (topY = -40 >= -84)
        val topPillVisible = listOf(
            itemAtY(index = 6, topY = 920, height = 820),
            itemAtY(index = 7, topY = -40, height = 920)
        )
        assertNull(resolve(spans, topPillVisible))

        // 2. Scrolled down so final reply's TurnProcessToggleBar enters comfortable viewport (finalTopY = 1520 <= 1640 - 108)
        val finalToggleBarVisible = listOf(
            itemAtY(index = 2, topY = 1520, height = 600),
            itemAtY(index = 3, topY = 620, height = 860),
            itemAtY(index = 4, topY = -280, height = 860)
        )
        assertNull(resolve(spans, finalToggleBarVisible))

        // 3. Scrolled completely below into newer turns (only index 0..1 visible)
        val belowSpan = listOf(
            itemAtY(index = 0, topY = 900, height = 740),
            itemAtY(index = 1, topY = 100, height = 760)
        )
        assertNull(resolve(spans, belowSpan))

        // 4. Scrolled completely above into earlier turns (only index 8..9 visible)
        val aboveSpan = listOf(
            itemAtY(index = 8, topY = 700, height = 940),
            itemAtY(index = 9, topY = -100, height = 760)
        )
        assertNull(resolve(spans, aboveSpan))
    }

    @Test
    fun `multiple expanded turns select the single turn currently being mid-read`() {
        val olderTurn = StickyProcessSpan(
            banner = ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 4),
            finalReverseIndex = 8,
            bottomProcessReverseIndex = 9,
            topProcessReverseIndex = 12
        )
        val newerTurn = StickyProcessSpan(
            banner = ExpandedProcessTopBanner(mainId = "u2", finalReplyId = "final2", count = 6),
            finalReverseIndex = 0,
            bottomProcessReverseIndex = 1,
            topProcessReverseIndex = 6
        )
        val spans = listOf(olderTurn, newerTurn)

        // Reading middle of newer turn (indices 3..4)
        val inNewer = listOf(
            itemAtY(index = 3, topY = 700, height = 1020),
            itemAtY(index = 4, topY = -240, height = 900)
        )
        assertEquals(newerTurn.banner, resolve(spans, inNewer))

        // Reading middle of older turn (indices 10..11)
        val inOlder = listOf(
            itemAtY(index = 10, topY = 680, height = 1040),
            itemAtY(index = 11, topY = -260, height = 900)
        )
        assertEquals(olderTurn.banner, resolve(spans, inOlder))

        // Sitting on u2 / final1 boundary between the two expanded spans
        val betweenTurns = listOf(
            itemAtY(index = 7, topY = 820, height = 820),
            itemAtY(index = 8, topY = 40, height = 740)
        )
        assertNull(resolve(spans, betweenTurns))
    }

    @Test
    fun `unified top slot prevents thoughts and process overlap with innermost thoughts priority`() {
        val thoughts = StickyThoughtsOverlayState(
            key = "thoughts:s1:p3",
            title = "✦ 模型思维链",
            countLabel = "829 字",
            streaming = false
        )
        val process = ExpandedProcessTopBanner(mainId = "u1", finalReplyId = "final1", count = 7)

        // Both active -> thoughts (innermost inside a single bubble) takes the single slot
        val both = resolveUnifiedStickyTopSlot(thoughtsOverlay = thoughts, processBanner = process)
        assertEquals(StickyTopSlotKind.THOUGHTS, both?.kind)
        assertEquals("✦ 模型思维链", both?.state?.title)
        assertEquals("829 字", both?.state?.countLabel)
        assertEquals("收起模型思维链", both?.state?.contentDescription)

        // Thoughts collapsed/scrolled out -> single slot smoothly yields to process pill
        val processOnly = resolveUnifiedStickyTopSlot(thoughtsOverlay = null, processBanner = process)
        assertEquals(StickyTopSlotKind.PROCESS, processOnly?.kind)
        assertEquals("✦ 过程播报", processOnly?.state?.title)
        assertEquals("7 条", processOnly?.state?.countLabel)
        assertEquals("收起过程播报", processOnly?.state?.contentDescription)
        assertEquals(process, processOnly?.processBanner)

        // Neither active -> hidden
        assertNull(resolveUnifiedStickyTopSlot(thoughtsOverlay = null, processBanner = null))
    }

    @Test
    fun `collapse top-anchor delta lands tall and history final replies cleanly below top bar`() {
        val desiredTop = 36f // 12dp

        // Short newest turn (index 0) already fits cleanly at bottom -> zero unnecessary scroll
        assertEquals(0f, computeFinalReplyTopAnchorDeltaPx(targetReverseIndex = 0, finalItemTopY = 900f, desiredTopInsetPx = desiredTop), 0.01f)

        // Tall newest turn (index 0) whose top overshot above reading top (-520px) -> positive scrollBy shifts top down to 36px
        assertEquals(556f, computeFinalReplyTopAnchorDeltaPx(targetReverseIndex = 0, finalItemTopY = -520f, desiredTopInsetPx = desiredTop), 0.01f)

        // History turn (index 4) sitting lower on screen (840px) -> negative scrollBy glides top smoothly up to 36px
        assertEquals(-804f, computeFinalReplyTopAnchorDeltaPx(targetReverseIndex = 4, finalItemTopY = 840f, desiredTopInsetPx = desiredTop), 0.01f)

        // History turn (index 4) that is tall (-300px) -> positive scrollBy shifts top down to 36px
        assertEquals(336f, computeFinalReplyTopAnchorDeltaPx(targetReverseIndex = 4, finalItemTopY = -300f, desiredTopInsetPx = desiredTop), 0.01f)
    }

    @Test
    fun `dual-skin streams wire unified sticky process pill and Paper stays strictly zero GlassProbe hits`() {
        val prev = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            // Exercise Paper Journal tokens used by PaperStickyThoughtsRibbon + pure process resolvers
            for (night in listOf(false, true)) {
                JournalPaper.stamp("mint", night)
                JournalPaper.ink(night)
                JournalPaper.inkMuted(night)
            }
            resolveUnifiedStickyTopSlot(
                thoughtsOverlay = null,
                processBanner = ExpandedProcessTopBanner("u1", "final1", 4)
            )
            assertEquals("Paper sticky process pill path must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val repoRoot = File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (File(cwd, "src/main/kotlin").isDirectory) cwd else File(cwd, "app")
        }
        val glassStream = File(repoRoot, "src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoMessageStream.kt").readText()
        val paperStream = File(repoRoot, "src/main/kotlin/com/lumi/agentpocket/feature/journal/chat/JournalMessageStream.kt").readText()
        val overlaySrc = File(repoRoot, "src/main/kotlin/com/lumi/agentpocket/feature/chat/StickyThoughtsOverlay.kt").readText()

        assertTrue("Glass stream must pass expandedProcessSpans to StickyThoughtsOverlay", glassStream.contains("expandedProcessSpans = expandedProcessSpans"))
        assertTrue("Glass stream must pass onCollapseProcess to StickyThoughtsOverlay", glassStream.contains("onCollapseProcess ="))
        assertTrue("Paper stream must pass expandedProcessSpans to StickyThoughtsOverlay", paperStream.contains("expandedProcessSpans = expandedProcessSpans"))
        assertTrue("Paper stream must pass onCollapseProcess to StickyThoughtsOverlay", paperStream.contains("onCollapseProcess ="))

        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("Paper JournalMessageStream must remain free of liquidGlass/GlassProbe calls", glassCall.containsMatchIn(paperStream))
        val paperRibbonBody = overlaySrc.substringAfter("private fun PaperStickyThoughtsRibbon(")
        assertFalse("PaperStickyThoughtsRibbon must remain free of liquidGlass/GlassProbe calls", glassCall.containsMatchIn(paperRibbonBody))
    }

    @Test
    fun `sticky thoughts capsule unifies FLOATING_GEM neutral crystal material without accent tint wash`() {
        fun linearize(c: Float): Double =
            if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        fun luminance(c: Color): Double =
            0.2126 * linearize(c.red) + 0.7152 * linearize(c.green) + 0.0722 * linearize(c.blue)
        fun contrast(fg: Color, bg: Color): Double {
            val eff = if (fg.alpha < 0.999f) fg.compositeOver(bg) else fg
            val l1 = luminance(eff)
            val l2 = luminance(bg)
            return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
        }
        fun saturation(c: Color): Float {
            val hi = max(c.red, max(c.green, c.blue))
            val lo = min(c.red, min(c.green, c.blue))
            return if (hi <= 0.0001f) 0f else (hi - lo) / hi
        }

        assertEquals(GlassMaterialTier.FLOATING_GEM, resolveStickyThoughtsGlassTier())

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val palettes = listOf("mint" to false, "sky" to false, "cream" to false, "mint" to true)
            for ((palette, night) in palettes) {
                val spec = resolveStickyThoughtsGlassSpec(night = night, palette = palette)
                assertEquals(GlassMaterialTier.FLOATING_GEM, spec.tier)
                if (!night) {
                    assertTrue(
                        "Day sticky capsule core must stay neutral pearlescent crystal (sat=${saturation(spec.surfaceCore)})",
                        saturation(spec.surfaceCore) <= 0.05f && spec.surfaceCore.alpha in 0.72f..0.84f
                    )
                } else {
                    assertTrue(
                        "Night sticky capsule core must stay smoked obsidian glass (alpha=${spec.surfaceCore.alpha})",
                        spec.surfaceCore.red < 0.08f && spec.surfaceCore.green < 0.10f && spec.surfaceCore.alpha in 0.76f..0.88f
                    )
                }
                assertTrue(
                    "Right collapse micro-chip fill must stay restrained (<= 0.16f)",
                    spec.collapseChipFill.alpha <= 0.16f
                )

                val inkMain = DreamColors.inkPrimary(night, palette)
                val inkSub = DreamColors.chatSecondary(night, palette)
                val backdrops = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()
                for (bg in backdrops) {
                    val resolvedSurface = spec.surfaceCore.compositeOver(bg)
                    assertTrue(
                        "$palette night=$night sticky capsule primary contrast >= 7.0",
                        contrast(inkMain.copy(alpha = 0.92f), resolvedSurface) >= 7.0
                    )
                    assertTrue(
                        "$palette night=$night sticky capsule secondary contrast >= 4.5",
                        contrast(inkSub.copy(alpha = 0.82f), resolvedSurface) >= 4.5
                    )
                }
            }
            assertEquals("Pure sticky material resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val repoRoot = File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (File(cwd, "src/main/kotlin").isDirectory) cwd else File(cwd, "app")
        }
        val overlaySrc = File(repoRoot, "src/main/kotlin/com/lumi/agentpocket/feature/chat/StickyThoughtsOverlay.kt").readText()
        val glassCapsuleBody = overlaySrc
            .substringAfter("private fun LiquidGlassStickyThoughtsCapsule(")
            .substringBefore("private fun PaperStickyThoughtsRibbon(")

        assertTrue(
            "LiquidGlassStickyThoughtsCapsule must migrate to unified liquidGlassTier()",
            glassCapsuleBody.contains(".liquidGlassTier(")
        )
        assertFalse(
            "LiquidGlassStickyThoughtsCapsule must not call legacy .liquidGlass(tint = accent)",
            glassCapsuleBody.contains(".liquidGlass(") || glassCapsuleBody.contains("tint = accent")
        )
    }
}
