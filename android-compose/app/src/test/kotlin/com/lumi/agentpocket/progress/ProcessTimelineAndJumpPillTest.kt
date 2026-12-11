package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

/**
 * Dual-skin polish verification for:
 * - P1: Unified Liquid Glass `FloatingJumpPill` & Paper Journal `PaperBookmarkJumpTab`
 * - P2: Chronological Process Timeline (`ProgressToolTimeline`, `TurnProcessPage`)
 *       and live downward tool schedule (`RunProgressActivityPreview` / `WorkbenchRunProgress`).
 */
class ProcessTimelineAndJumpPillTest {

    private val fourThemes = listOf(
        "mint" to false,
        "sky" to false,
        "cream" to false,
        "sky" to true,
    )

    @Test
    fun filterRedundantToolSubtitleStripsTautologicalEchoesAndPreservesMeaningfulDiagnostics() {
        // Blank & null
        assertNull(filterRedundantToolSubtitle(null, "returned", 0))
        assertNull(filterRedundantToolSubtitle("", "returned", 0))
        assertNull(filterRedundantToolSubtitle("   ", "failed", 1))

        // Chinese tautological status & exit-code echoes already shown on right badge
        assertNull(filterRedundantToolSubtitle("执行成功", "returned", 0))
        assertNull(filterRedundantToolSubtitle("成功", "returned", 0))
        assertNull(filterRedundantToolSubtitle("执行失败", "failed", 1))
        assertNull(filterRedundantToolSubtitle("执行失败 · 退出码 1", "failed", 1))
        assertNull(filterRedundantToolSubtitle("已返回", "returned", null))
        assertNull(filterRedundantToolSubtitle("✓ 成功 · 4.0s", "returned", 0))
        assertNull(filterRedundantToolSubtitle("✗ 退出码 1 · 3.0s", "failed", 1))
        assertNull(filterRedundantToolSubtitle("执行成功（退出码 0）", "returned", 0))

        // English tautological status & exit-code echoes
        assertNull(filterRedundantToolSubtitle("Completed", "completed", 0))
        assertNull(filterRedundantToolSubtitle("Failed", "failed", 1))
        assertNull(filterRedundantToolSubtitle("Succeeded", "returned", 0))
        assertNull(filterRedundantToolSubtitle("Returned", "returned", null))
        assertNull(filterRedundantToolSubtitle("Done", "done", 0))
        assertNull(filterRedundantToolSubtitle("Failed · Exit code 1", "failed", 1))
        assertNull(filterRedundantToolSubtitle("Completed (exit 0)", "completed", 0))

        // Meaningful diff stats, commands, and error diagnostics MUST be preserved
        assertEquals("+12 -3", filterRedundantToolSubtitle("+12 -3", "returned", 0))
        assertEquals(
            "+12 -3 · ArchipelagoStreamWidgets.kt",
            filterRedundantToolSubtitle("  +12 -3 · ArchipelagoStreamWidgets.kt  ", "returned", 0)
        )
        assertEquals(
            "gradlew.bat :app:testDebugUnitTest",
            filterRedundantToolSubtitle("gradlew.bat :app:testDebugUnitTest", "running", null)
        )
        assertEquals(
            "Permission denied: /etc/hosts",
            filterRedundantToolSubtitle("Permission denied: /etc/hosts", "failed", 1)
        )
        assertEquals(
            "执行失败 · 退出码 1 · AssertionError at line 42",
            filterRedundantToolSubtitle("执行失败 · 退出码 1 · AssertionError at line 42", "failed", 1)
        )
        // When exitCode is absent on the row, an explicit non-zero exit code in summary adds real info
        assertEquals(
            "退出码 2",
            filterRedundantToolSubtitle("退出码 2", "failed", null)
        )
        assertNull(filterRedundantToolSubtitle("退出码 2", "failed", 2))
    }

    @Test
    fun chronologicalStepsAndLivePreviewWindowPreserveTopToBottomOrder() {
        val activities = (1..7).map { i ->
            LiveToolActivity(
                id = "act-$i",
                name = "step-$i",
                state = if (i == 7) "running" else if (i == 4) "failed" else "returned",
                exitCode = if (i == 4) 1 else if (i < 7) 0 else null,
                detailSummary = "Target_$i.kt"
            )
        }

        // Full chronological indexing 1..N
        val indexed = buildChronologicalSteps(activities)
        assertEquals((1..7).toList(), indexed.map { it.stepNumber })
        assertTrue(indexed.first().isFirst)
        assertFalse(indexed.first().isLast)
        assertFalse(indexed.last().isFirst)
        assertTrue(indexed.last().isLast)
        assertEquals("act-1", indexed.first().activity.id)
        assertEquals("act-7", indexed.last().activity.id)

        // Visual state classification
        assertEquals(TimelineStepVisualState.COMPLETED, resolveTimelineStepVisualState("returned", 0, historical = true))
        assertEquals(TimelineStepVisualState.FAILED, resolveTimelineStepVisualState("failed", 1, historical = true))
        assertEquals(TimelineStepVisualState.RUNNING, resolveTimelineStepVisualState("running", null, historical = false))
        assertEquals(TimelineStepVisualState.COMPLETED, resolveTimelineStepVisualState("running", null, historical = true))

        // Live preview window shows #5 -> #7 flowing downward with active frontier (#7) at bottom
        val window = resolveLiveToolPreviewWindow(activities, maxVisible = 3)
        assertEquals(7, window.totalSteps)
        assertEquals(5, window.startStep)
        assertEquals(7, window.endStep)
        assertEquals(listOf(5, 6, 7), window.steps.map { it.stepNumber })
        assertEquals(listOf("act-5", "act-6", "act-7"), window.steps.map { it.activity.id })
        assertTrue(window.steps.first().isFirst)
        assertTrue(window.steps.last().isLast)

        // Small list (<= 3) shows #1 -> #2 without shifting
        val smallWindow = resolveLiveToolPreviewWindow(activities.take(2), maxVisible = 3)
        assertEquals(2, smallWindow.totalSteps)
        assertEquals(1, smallWindow.startStep)
        assertEquals(2, smallWindow.endStep)
        assertEquals(listOf(1, 2), smallWindow.steps.map { it.stepNumber })

        // Chronological grouping preserves 1..N numbering
        val reads = (1..5).map { i ->
            LiveToolActivity("r$i", "read", "returned", toolKind = "read", target = "File$i.kt")
        }
        val groups = buildChronologicalActivityGroups(reads)
        assertEquals(1, groups.size)
        assertEquals(1, groups.single().startStep)
        assertEquals(5, groups.single().endStep)
        assertTrue(groups.single().isFirst)
        assertTrue(groups.single().isLast)
    }

    @Test
    fun floatingJumpPillAndTimelineResolversMeetDualSkinInvariantsWithZeroGlassProbeOnPaper() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for ((palette, night) in fourThemes) {
                val jumpSpec = resolveFloatingJumpPillGlassSpec(night = night, palette = palette)
                assertEquals(GlassMaterialTier.FLOATING_ISLAND, jumpSpec.tier)
                assertEquals(if (night) 10f else 12f, jumpSpec.elevationDp, 0.001f)
                assertFalse("FloatingJumpPill must not force opaque chatPanelCore", jumpSpec.usesOpaquePanelCore)
                assertEquals(
                    "FloatingJumpPill should inherit physical DOCK LARGE_PANEL surfaceCore rather than an opaque slab",
                    androidx.compose.ui.graphics.Color.Unspecified,
                    jumpSpec.surfaceCore
                )
                assertEquals(5f, jumpSpec.horizontalPaddingDp, 0.001f)
                assertEquals(3f, jumpSpec.verticalPaddingDp, 0.001f)
                assertEquals(0.5f, jumpSpec.dividerWidthDp, 0.001f)
                assertEquals(13f, jumpSpec.dividerHeightDp, 0.001f)
                assertEquals(if (night) 0.14f else 0.12f, jumpSpec.dividerAlpha, 0.001f)
                val glassTokens = resolveGlassUiSkinTokens(night = night, palette = palette)
                assertEquals(glassTokens.colors.accent, jumpSpec.accentTint)

                val paperTokens = resolvePaperUiSkinTokens(night = night, palette = palette)
                val paperInk = paperTokens.colors.inkPrimary
                val paperMuted = paperTokens.colors.inkSecondary
                for (state in TimelineStepVisualState.entries) {
                    val paperNode = resolveTimelineNodeColors(state, paperInk, paperMuted, night, palette, paper = true)
                    val glassNode = resolveTimelineNodeColors(
                        state,
                        glassTokens.colors.inkPrimary,
                        glassTokens.colors.inkSecondary,
                        night,
                        palette,
                        paper = false
                    )
                    if (state == TimelineStepVisualState.FAILED) {
                        assertEquals(paperTokens.colors.sealAccent, paperNode.numberInk)
                        assertEquals(glassTokens.colors.danger, glassNode.numberInk)
                    }
                    if (state == TimelineStepVisualState.RUNNING) {
                        assertNotEquals(0f, paperNode.haloColor.alpha, 0.001f)
                        assertNotEquals(0f, glassNode.haloColor.alpha, 0.001f)
                    }
                }
            }
            assertEquals("Pure resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

}
